package org.koitharu.kotatsu.reader.ui.epub.translation

import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.time.Instant
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.source
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

class NovelTranslationUsageTest {
	@get:Rule val folder = TemporaryFolder()
	private val normal by lazy { NovelTranslationUsage(folder.root, FavouriteSpace.NORMAL) { true } }
	private val config = NovelAiTranslationConfiguration(NovelAiProvider.GEMINI, "fixture", "", true, "rev")
	private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

	@Test fun everyProviderAndSpaceHasIndependentNumericTotals() {
		for (provider in NovelAiProvider.entries) {
			val selected = config.copy(provider = provider)
			assertEquals(0L, normal.read(selected)!!.requests)
			TranslationMeter(normal, selected).sent()
		}
		val privateStore = NovelTranslationUsage(folder.root, FavouriteSpace.PRIVATE) { false }
		TranslationMeter(privateStore, config).apply { sent(); sent() }
		assertEquals(2L, privateStore.read(config)!!.requests)
		assertEquals(1L, normal.read(config)!!.requests)
		assertEquals(0L, normal.read(config.copy(model = "other"))!!.requests)
		assertEquals(0L, normal.read(config.copy(credentialVersion = "new"))!!.requests)
		assertEquals(0L, normal.read(config.copy(baseUrlOverride = "https://example.invalid"))!!.requests)
		val hidden = NovelTranslationUsage(folder.root, FavouriteSpace.NORMAL) { false }
		hidden.remember(config, ProviderQuota(Long.MAX_VALUE, requests = 2))
		assertNull(hidden.quota(config))
		for (file in folder.root.listFiles().orEmpty()) {
			assertFalse(file.name.contains("fixture"))
			assertTrue(json(file.readText()).values.all { it.toString().toLongOrNull() != null })
		}
	}

	@Test fun personalLimitSurvivesPacificMidnightAndLateResponsesDoNotResetToday() {
		for (midnight in listOf("2026-12-01T08:00:00Z", "2026-06-01T07:00:00Z").sorted()) {
			val now = Instant.parse(midnight)
			val before = now.minusSeconds(1)
			val old = TranslationMeter(normal, config)
			normal.update(config, before) { it.copy(limit = 10, requests = 8) }
			old.sent(before)
			assertTrue(normal.read(config, before)!!.low)
			assertEquals(10L, normal.read(config, now)!!.remaining)
			TranslationMeter(normal, config).sent(now)
			old.report(json("""{"usage":{"prompt_tokens":4,"completion_tokens":1}}"""))
			val today = normal.read(config, now)!!
			assertEquals(1L, today.requests)
			assertEquals(0L, today.input)
			assertFalse(today.low)
		}
	}

	@Test fun countsReportedTokensAndCharactersOnceAndLeavesMissingDataUnknown() {
		val claude = config.copy(provider = NovelAiProvider.CLAUDE)
		val meter = TranslationMeter(normal, claude)
		val reply = json("""{"usage":{"input_tokens":3,"cache_creation_input_tokens":4,"cache_read_input_tokens":5,"output_tokens":6}}""")
		meter.sent()
		meter.report(reply)
		meter.report(reply)
		TranslationMeter(normal, claude).apply { sent(); report(json("""{"usage":{}}""")) }
		val totals = normal.read(claude)!!
		assertEquals(2L, totals.requests)
		assertEquals(1L, totals.reports)
		assertEquals(12L, totals.input)
		assertEquals(6L, totals.output)
		val deepL = config.copy(provider = NovelAiProvider.DEEPL)
		val batch = TranslationMeter(normal, deepL)
		batch.sent()
		parseDeepLBatch("""{"translations":[{"text":"a","billed_characters":8},{"text":"b","billed_characters":2}]}""",
			2, "fixture-key", batch)
		assertEquals(10L, normal.read(deepL)!!.characters)
		assertEquals(1L, normal.read(deepL)!!.requests)
	}

	@Test fun providerWindowsAndAccountLimitsStaySeparate() {
		val headers = headersOf("x-ratelimit-remaining-requests", "3", "x-ratelimit-limit-requests", "60",
			"x-ratelimit-reset-requests", "1.5s", "x-ratelimit-remaining-tokens", "45")
		val window = headerQuota(headers, 1000L)!!
		assertEquals(2500L, window.expires)
		assertTrue(window.low)
		assertEquals(45L, window.tokens)
		assertNull(headerQuota(headersOf("x-ratelimit-remaining-requests", "-1"), 0))
		val claude = headerQuota(headersOf("anthropic-ratelimit-requests-remaining", "10",
			"anthropic-ratelimit-input-tokens-remaining", "1000",
			"anthropic-ratelimit-input-tokens-reset", "1970-01-01T00:00:04Z"), 0)!!
		assertEquals(4000L, claude.expires)
		assertEquals(1000L, claude.input)
		val quota = accountQuota(NovelAiProvider.DEEPL, json("""{"character_count":1,"character_limit":1000,
			"api_key_character_count":99,"api_key_character_limit":100}"""), 0)!!
		assertEquals(1L, quota.characters)
		assertTrue(quota.low)
		assertNull(accountQuota(NovelAiProvider.DEEPL, json("""{"character_limit":1000000000000,"character_count":0}"""), 0))
		assertEquals(1.25, accountQuota(NovelAiProvider.KIMI, json("""{"data":{"available_balance":1.25}}"""), 0)!!.balance)
		for (provider in NovelAiProvider.entries) {
			val selected = config.copy(provider = provider)
			assertEquals(provider == NovelAiProvider.KIMI || provider == NovelAiProvider.DEEPL, selected.canQueryQuota())
			assertFalse(selected.copy(baseUrlOverride = "https://other.invalid/v1").canQueryQuota())
		}
	}

	@Test fun terminalErrorsHaveSafeFeedbackAndDoNotEnterTemporaryBackoff() {
		fun check(provider: NovelAiProvider, code: Int, error: String, expected: Int) {
			val response = Response.Builder().request(Request.Builder().url("https://example.invalid").build())
				.protocol(Protocol.HTTP_1_1).code(code).message("fixture")
				.body("""{"error":{"code":"$error","message":"private"}}""".toResponseBody()).build()
			val failure = assertThrows(NovelTranslationFailure::class.java) { response.checkTranslationBudget(provider) }
			assertEquals(NovelTranslationFailureCategory.REQUEST_REJECTED, failure.category)
			assertEquals(expected, failure.translationFeedback().messageId)
			assertFalse(failure.stackTraceToString().contains("private"))
		}
		check(NovelAiProvider.DEEPL, 456, "", R.string.translation_quota_exhausted)
		check(NovelAiProvider.OPENAI, 429, "insufficient_quota", R.string.translation_quota_exhausted)
		check(NovelAiProvider.KIMI, 429, "exceeded_current_quota_error", R.string.translation_balance_exhausted)
		assertEquals(R.string.novel_translation_retry_seconds, NovelTranslationException.RateLimited(5).translationFeedback().messageId)
	}

	@Test fun onlyPostsThatReachTheWireCountIncludingRetries() = runBlocking {
		ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
			server.soTimeout = 5000
			val endpoint = config.copy(provider = NovelAiProvider.CUSTOM, baseUrlOverride = "http://127.0.0.1:${server.localPort}/v1")
			val aes = KeyGenerator.getInstance("AES").generateKey()
			val secrets = NovelTranslationSecrets(File(folder.root, "fixture.properties")) { aes }
			secrets.put(endpoint, "synthetic-key")
			val engine = NovelAiTranslationEngine(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(), secrets, endpoint, normal)
			val responder = async(Dispatchers.IO) {
				for (code in listOf(503, 200)) server.accept().use { socket ->
					socket.soTimeout = 5000
					val source = socket.source().buffer()
					val headers = generateSequence { source.readUtf8LineStrict() }.takeWhile { it.isNotEmpty() }.toList()
					val length = headers.single { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toLong()
					source.skip(length)
					val body = """{"choices":[{"message":{"content":"ok"}}],"usage":{"prompt_tokens":32,"completion_tokens":8}}"""
					socket.getOutputStream().write(("HTTP/1.1 $code Fixture\r\nContent-Type: application/json\r\n" +
						"X-RateLimit-Remaining-Requests: 8\r\nConnection: close\r\nContent-Length: ${body.length}\r\n\r\n$body").toByteArray())
				}
			}
			assertEquals("", engine.translate(NovelTranslationRequest("", "en", "id")))
			val request = NovelTranslationRequest("text", "en", "id")
			assertTrue(runCatching { engine.translate(request) }.isFailure)
			assertEquals("ok", engine.translate(request))
			responder.await()
			val totals = normal.read(endpoint)!!
			assertEquals(2L, totals.requests)
			assertEquals(32L, totals.input)
			assertEquals(8L, totals.output)
			assertEquals(8L, normal.quota(endpoint)!!.requests)
		}
	}
}
