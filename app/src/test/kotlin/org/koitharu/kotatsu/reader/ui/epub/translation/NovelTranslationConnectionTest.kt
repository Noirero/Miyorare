package org.koitharu.kotatsu.reader.ui.epub.translation

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownServiceException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Cache
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.network.GZipInterceptor
import org.koitharu.kotatsu.core.network.RateLimitInterceptor

class NovelTranslationConnectionTest {
	@get:Rule val folder = TemporaryFolder()
	private val key = "fake-credential-42"
	private val base = "http://127.0.0.1:20128/v1"
	private val draft = NovelAiTranslationConfiguration(NovelAiProvider.CUSTOM, "manual-model", "$base///", true)

	// The application interceptor terminates every request before a socket can be opened.
	private fun probe(code: Int, body: String = key, retry: String = key): Result<List<String>> {
		val client = OkHttpClient.Builder().build().aiTranslationClient().newBuilder().addInterceptor { chain ->
			val request = chain.request()
			check(request.method == "GET" && request.body == null)
			check(request.url.toString() == "$base/models")
			check(request.header("Authorization") == "Bearer $key")
			Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
				.code(code).message("fixture").header("Retry-After", retry)
				.body(body.toResponseBody()).build()
		}.build()
		return runBlocking { runCatching { client.fetchTranslationModels(draft.modelsUrl(), key) } }
	}

	@Test fun acceptsLoopbackAndRejectsCredentialsInTheAddress() {
		assertEquals(base, "  $base//// ".normalizedTranslationBase())
		assertEquals(base, "$base///".translationBase().toString())
		assertNull("https://user:$key@example.org/v1".translationBase())
		assertNull("$base?key=$key".translationBase())
		assertNull("$base#$key".translationBase())
		assertNull("not a URL".translationBase())
	}

	@Test fun rejectsSecretsInFieldsThatWouldBeDisplayedOrSaved() {
		assertTrue(draft.copy(model = key).exposesKey(key))
		assertTrue(draft.copy(baseUrlOverride = "$base/$key").exposesKey(key))
		assertTrue(draft.copy(baseUrlOverride = "$base/fake%2Dcredential%2D42").exposesKey(key))
		assertFalse(draft.exposesKey("a"))
	}

	@Test fun distinguishesReachableEmptyAndInvalidCatalogs() {
		assertEquals(listOf("demo"), probe(200, """{"data":[{"id":"demo"}]}""").getOrThrow())
		val empty = probe(200, """{"data":[]}""")
		assertEquals(emptyList<String>(), empty.getOrThrow())
		assertEquals(R.string.novel_translation_catalog_empty, empty.catalogFeedback(testOnly = true)?.messageId)
		for (body in listOf("{}", "not json", """{"data":[{"id":"$key"}]}""")) {
			val failure = checkNotNull(probe(200, body).exceptionOrNull())
			assertEquals(R.string.novel_translation_invalid_reply, failure.translationFeedback().messageId)
			assertFalse(failure.toString().contains(key))
		}
	}

	@Test fun reportsSafeStatusForBothDiscoveryAndTranslation() {
		for ((code, resource) in mapOf(
			401 to R.string.novel_translation_bad_key,
			403 to R.string.novel_translation_forbidden,
			404 to R.string.novel_translation_not_found,
			408 to R.string.novel_translation_timeout,
			429 to R.string.novel_translation_limit,
		)) {
			val failure = checkNotNull(probe(code).exceptionOrNull())
			assertFalse(failure.toString().contains(key))
			assertEquals(TranslationFeedback(resource), failure.translationFeedback())
			assertEquals(TranslationFeedback(resource), failure.toNovelTranslationFailure().translationFeedback())
		}
		val limited = checkNotNull(probe(429, retry = "45").exceptionOrNull())
		assertEquals(TranslationFeedback(R.string.novel_translation_retry_seconds, 45L), limited.translationFeedback())
	}

	@Test fun networkAndTimeoutDoNotEchoExceptionText() {
		assertEquals(TranslationFeedback(R.string.novel_translation_network), IOException(key).translationFeedback())
		assertEquals(TranslationFeedback(R.string.novel_translation_timeout), SocketTimeoutException(key).translationFeedback())
	}

	@Test fun discoveryFailureLeavesManualModelEligibleForSave() {
		assertTrue(probe(404).isFailure)
		assertEquals("manual-model", draft.model)
		assertTrue(draft.hasRequiredModel())
		assertFalse(draft.exposesKey(key))
		assertFalse(draft.copy(model = " ").hasRequiredModel())
	}
	@Test fun bothDialogActionsCanRead42ModelsOffTheCallingThread() = Cache(folder.newFolder(), 1024L * 1024).use { cache ->
		checkCatalog(cache)
		assertEquals(0, cache.writeSuccessCount())
		assertFalse(cache.directory.walkTopDown().filter { it.isFile }.any { it.readText().contains(key) })
	}

	private fun checkCatalog(cache: Cache) = runBlocking {
		val caller = Thread.currentThread()
		val readingThread = AtomicReference<Thread>()
		val client = OkHttpClient.Builder()
			.proxy(Proxy.NO_PROXY)
			.cache(cache)
			.addInterceptor(GZipInterceptor())
			.addInterceptor(RateLimitInterceptor())
			.eventListener(object : EventListener() {
				override fun responseBodyStart(call: Call) {
					readingThread.set(Thread.currentThread())
				}
			})
			.build().aiTranslationClient()
		val expected = (1..42).map { "fixture-$it" }
		val json = expected.joinToString(
			prefix = """{"extra":{"field":true},"data":[""",
			postfix = """,null,{},{"id":null},{"id":123},{"id":" "}]}""",
		) { """{"id":"$it","owned_by":"local","metadata":{"other":[1,2]}}""" }
		val bytes = json.toByteArray()
		ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
			server.soTimeout = 5000
			val serving = async(Dispatchers.IO) {
				repeat(2) {
					server.accept().use { socket ->
						socket.soTimeout = 5000
						val reader = socket.getInputStream().bufferedReader()
						check(reader.readLine() == "GET /v1/models HTTP/1.1")
						val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
						check(headers.any { it.equals("Authorization: Bearer $key", ignoreCase = true) })
						check(headers.none { it.startsWith("Content-Encoding:", ignoreCase = true) })
						socket.getOutputStream().apply {
							write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n".toByteArray())
							write("Cache-Control: max-age=3600\r\nVary: Authorization\r\n".toByteArray())
							write("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
							write(bytes)
							flush()
						}
					}
				}
			}
			for (host in listOf("127.0.0.1", "localhost")) {
				val config = draft.copy(baseUrlOverride = "http://$host:${server.localPort}/v1///")
				readingThread.set(null)
				val models = client.fetchTranslationModels(config.modelsUrl(), key)
				assertEquals(expected, models)
				val result = Result.success(models)
				assertNull(result.catalogFeedback(testOnly = false))
				assertEquals(R.string.novel_translation_catalog_ok, result.catalogFeedback(testOnly = true)?.messageId)
				assertTrue(readingThread.get() != null && readingThread.get() !== caller)
			}
			serving.await()
		}
	}

	@Test fun onlyExplicitLoopbackNamesMayUseHttp() = runBlocking {
		val client = OkHttpClient.Builder().build().aiTranslationClient().newBuilder()
			.addInterceptor { throw IOException("Should have rejected before sending") }.build()
		for (host in listOf("example.org", "127.0.0.2", "localhost.example.org", "192.168.1.2", "[::1]")) {
			val url = "http://$host/v1/models".toHttpUrl()
			assertFalse(url.allowedForTranslation)
			val error = checkNotNull(runCatching { client.fetchTranslationModels(url, key) }.exceptionOrNull())
			assertTrue(error is TranslationCleartextDenied)
			assertEquals(R.string.novel_translation_cleartext, error.translationFeedback().messageId)
			assertEquals(R.string.novel_translation_cleartext, error.toNovelTranslationFailure().translationFeedback().messageId)
		}
		assertTrue("https://example.org/v1".toHttpUrl().allowedForTranslation)
		assertFalse(client.followRedirects)
		assertEquals(R.string.novel_translation_cleartext,
			UnknownServiceException("CLEARTEXT communication not permitted").translationFeedback().messageId)
	}

	@Test fun acceptsArrayCataloguesAndSkipsEntriesWithInvalidIds() {
		val json = """[{"id":" a "},{"id":{}},{"id":"b","created":null},{"id":"c\nd"}]"""
		assertEquals(listOf("a", "b"), probe(200, json).getOrThrow())
	}
}
