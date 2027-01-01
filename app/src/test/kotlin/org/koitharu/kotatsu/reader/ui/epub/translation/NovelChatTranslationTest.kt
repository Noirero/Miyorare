package org.koitharu.kotatsu.reader.ui.epub.translation

import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.R

class NovelChatTranslationTest {
	private val key = "fixture-credential"
	private val source = "fixture-source"
	private val output = "fixture-output"
	private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build().aiTranslationClient()

	private fun post(body: String, type: String = "application/json", status: Int = 200): Result<String> = runBlocking {
		ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
			server.soTimeout = 5000
			val response = async(Dispatchers.IO) {
				server.accept().use { socket ->
					socket.soTimeout = 5000
					val input = socket.source().buffer()
					check(input.readUtf8LineStrict() == "POST /v1/chat/completions HTTP/1.1")
					val headers = generateSequence { input.readUtf8LineStrict() }.takeWhile { it.isNotEmpty() }
						.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
					check(headers["authorization"] == "Bearer $key")
					check(headers["accept"] == "application/json")
					val payload = Json.parseToJsonElement(input.readUtf8(headers.getValue("content-length").toLong())).jsonObject
					check(payload["stream"].toString() == "false")
					check(payload.getValue("model").jsonPrimitive.content == "fixture/model")
					val bytes = body.toByteArray()
					socket.getOutputStream().apply {
						write("HTTP/1.1 $status Fixture\r\nContent-Type: $type\r\n".toByteArray())
						write("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
						write(bytes)
						flush()
					}
				}
			}
			val url = "http://127.0.0.1:${server.localPort}/v1"
			val result = runCatching { client.requestChatTranslation(url, key, "fixture/model", "translate", source) }
			response.await()
			result
		}
	}

	@Test fun acceptsPlainChatContentWithExtraFields() {
		val json = """{"choices":[{"message":{"reasoning":"hidden","content":"$output","extra":{}}}],"extra":[1]}"""
		assertEquals(output, post(json).getOrThrow())
	}

	@Test fun acceptsMixedTextPartsAndIgnoresReasoningAndOtherChoices() {
		val body = """{"choices":[{"message":{"content":[
			{"type":"reasoning","text":"hidden"},{"type":"text","text":"Halo"},
			" ",{"type":"output_text","text":"dunia"},{"type":"unknown","text":"skip"}
		]}},{"message":{"content":"skip"}}]}"""
		assertEquals("Halo dunia", post(body).getOrThrow())
	}

	@Test fun rejectsReflectedCredentialBeforeReturningText() {
		val body = """{"choices":[{"message":{"content":"prefix $key suffix"}}]}"""
		val error = checkNotNull(post(body).exceptionOrNull())
		assertEquals(NovelTranslationFailureCategory.INVALID_RESPONSE, error.toNovelTranslationFailure().category)
		assertFalse(error.stackTraceToString().contains(key))
	}

	@Test fun mergesMultilineEventsWithoutReturningReasoningOrLosingSpaces() {
		val body = listOf(
			": heartbeat", "", "event: message", "id: 1",
			"""data: {"choices":[{"delta":{"role":"assistant","reasoning_content":"hidden"}}]}""", "",
			"""data: {"choices":[""", """data: {"delta":{"content":"Satu "}}]}""", "",
			"""data:{"choices":[{"index":0,"delta":{"content":[{"type":"text","text":"dua"}]}}]}""", "",
			"""data: {"choices":[{"delta":{"content":"\n三"}}]}""", "",
			"""data: {"choices":[],"usage":{}}""", "", "data: [DONE]", "", "data: ignored", "",
		).joinToString("\r\n")
		assertEquals("Satu dua\n三", post(body, "text/event-stream; charset=utf-8").getOrThrow())
	}

	@Test fun detectsSseEvenWhenLabelledJson() {
		val data = """data: {"choices":[{"delta":{"content":"$output"},"finish_reason":"stop"}]}"""
		assertEquals(output, post(data + "\n\n").getOrThrow())
	}

	private fun assertProblem(result: Result<String>, kind: ChatBody, reason: ChatProblem) {
		val failure = checkNotNull(result.exceptionOrNull()) as ChatReplyFailure
		assertEquals(kind, failure.kind)
		assertEquals(reason, failure.reason)
		assertNull(failure.cause)
		val typed = failure.toNovelTranslationFailure()
		assertEquals(NovelTranslationFailureCategory.INVALID_RESPONSE, typed.category)
		assertEquals(TranslationFeedback(reason.messageId, 200L, kind), typed.translationFeedback())
		for (privateValue in listOf(key, source, output)) {
			assertFalse(typed.stackTraceToString().contains(privateValue))
		}
	}

	@Test fun streamWithOnlyReasoningOrDoneDoesNotYieldATranslation() {
		val data = """data: {"choices":[{"delta":{"reasoning":"$output"}}]}"""
		for (events in listOf("", data + "\n\n")) {
			assertProblem(post(events + "data: [DONE]\n\n", "text/event-stream"), ChatBody.SSE, ChatProblem.NO_TEXT)
		}
	}

	@Test fun rejectsTruncatedStreamsAndErrorEventsWithoutExposingPartialText() {
		val data = """data: {"choices":[{"delta":{"content":"$output"}}]}""" + "\n\n"
		assertProblem(post(data), ChatBody.SSE, ChatProblem.INCOMPLETE)
		assertProblem(post(data + "event: error\ndata: $key\n\n"), ChatBody.SSE, ChatProblem.PROVIDER_ERROR)
		assertProblem(post(data + "data: {$source\n\n"), ChatBody.SSE, ChatProblem.MALFORMED)
	}

	@Test fun rejectsPartialCompletionsEvenWithDoneMarker() {
		for (reason in listOf("length", "content_filter")) {
			val json = """{"choices":[{"message":{"content":"$output"},"finish_reason":"$reason"}]}"""
			assertProblem(post(json), ChatBody.JSON, ChatProblem.INCOMPLETE)
			val events = "data: " + json.replace("message", "delta") + "\n\ndata: [DONE]\n\n"
			assertProblem(post(events), ChatBody.SSE, ChatProblem.INCOMPLETE)
		}
		assertProblem(post("""{"error":"$key"}"""), ChatBody.JSON, ChatProblem.PROVIDER_ERROR)
	}

	@Test fun parseErrorsIdentifyBodyAndReasonWithoutRawText() {
		assertProblem(post("""{"choices":[$key,$source,$output"""), ChatBody.JSON, ChatProblem.MALFORMED)
		assertProblem(post("""{"choices":[]}"""), ChatBody.JSON, ChatProblem.MISSING_CHOICE)
		assertProblem(post("""{"choices":[{"message":{"content":null}}]}"""), ChatBody.JSON, ChatProblem.NO_TEXT)
		assertProblem(post("<html>$source</html>", "text/html"), ChatBody.HTML, ChatProblem.MALFORMED)
		assertProblem(post(""), ChatBody.EMPTY, ChatProblem.NO_TEXT)
	}

	@Test fun httpErrorsTakePriorityOverParsing() {
		val failure = checkNotNull(post("$key $source $output", status = 401).exceptionOrNull())
		assertEquals(TranslationFeedback(R.string.novel_translation_bad_key), failure.translationFeedback())
		assertFalse(failure.stackTraceToString().contains(key))
	}

	@Test fun geminiCatalogAndTranslationReportIndependent404s() = runBlocking {
		val config = NovelAiTranslationConfiguration(NovelAiProvider.GEMINI, " models/gemini-2.5-flash ", "", true)
		val base = "https://generativelanguage.googleapis.com/v1beta/openai"
		for (catalogMissing in listOf(true, false)) {
			val paths = mutableListOf<String>()
			val fixture = client.newBuilder().addInterceptor { chain ->
				val request = chain.request()
				paths += "${request.method} ${request.url}"
				val catalog = request.method == "GET"
				if (catalog) {
					check(request.body == null)
				} else {
					val body = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
					check(Json.parseToJsonElement(body).jsonObject.getValue("model").jsonPrimitive.content == "gemini-2.5-flash")
				}
				val missing = catalogMissing == catalog
				val text = when {
					missing -> "$source $key"
					catalog -> """{"data":[{"id":"gemini-2.5-flash"}]}"""
					else -> """{"choices":[{"message":{"content":"ok"}}]}"""
				}
				Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
					.code(if (missing) 404 else 200).message("fixture").body(text.toResponseBody()).build()
			}.build()
			val models = runCatching { fixture.fetchTranslationModels(config.modelsUrl(), key) }
			val translated = runCatching {
				fixture.requestChatTranslation(config.requireBase().toString(), key, config.requireModel(), "translate", source)
			}
			assertEquals(listOf("GET $base/models", "POST $base/chat/completions"), paths)
			if (catalogMissing) {
				for (testOnly in listOf(false, true)) {
					assertEquals(TranslationFeedback(R.string.novel_translation_catalog_not_found), models.catalogFeedback(testOnly))
				}
				assertEquals("ok", translated.getOrThrow())
			} else {
				assertEquals(TranslationFeedback(R.string.novel_translation_catalog_ok), models.catalogFeedback(true))
				val failure = checkNotNull(translated.exceptionOrNull()).toNovelTranslationFailure()
				assertEquals(TranslationFeedback(R.string.novel_translation_not_found), failure.translationFeedback())
				assertFalse(failure.stackTraceToString().contains(key))
			}
		}
	}

	@Test fun rejectsOperationUrlsButKeepsTenantPathsAndProviderDefaults() {
		val custom = NovelAiTranslationConfiguration(NovelAiProvider.CUSTOM, "vendor/model:free", "", true)
		assertNull(custom.validatedBase())
		for (provider in NovelAiProvider.entries - NovelAiProvider.CUSTOM) {
			val config = custom.copy(provider = provider)
			assertEquals(provider.defaultBaseUrl, config.requireBase().toString())
		}
		val base = "https://example.invalid/tenant/models/v1"
		assertEquals("$base/models", custom.copy(baseUrlOverride = " $base/// ").modelsUrl().toString())
		for (url in listOf("$base/chat/completions/", "$base/models", "$base/%6dodels", "$base?x=1",
			"$base#x", "https:example.invalid", "https:///example.invalid", "https://$base", "$base/bad path")) {
			val failure = checkNotNull(runCatching { custom.copy(baseUrlOverride = url).modelsUrl() }.exceptionOrNull())
			assertEquals(TranslationFeedback(R.string.novel_translation_base_url_required), failure.translationFeedback())
		}
		assertNull(custom.copy(provider = NovelAiProvider.CLAUDE, baseUrlOverride = "$base/messages").validatedBase())
		assertNull(custom.copy(provider = NovelAiProvider.DEEPL, baseUrlOverride = "$base/translate").validatedBase())
		assertNull(custom.copy(provider = NovelAiProvider.GEMINI, baseUrlOverride = "$base/models/id:generateContent").validatedBase())
	}

	@Test fun validatesManualIdsWithoutRequiringACatalogMatch() {
		val config = NovelAiTranslationConfiguration(NovelAiProvider.GEMINI, "models/gemini-new", "", true)
		assertEquals("gemini-new", config.requireModel())
		assertEquals("gemini-new", config.copy(model = " gemini-new ").requireModel())
		assertEquals("vendor/model:free", NovelAiProvider.CUSTOM.normalizedTranslationModel("vendor/model:free"))
		for (id in listOf(" ", "models/", "models/models/gemini-new", "bad name", "a\nb", "https://host/model", "a?x", "a#b")) {
			assertFalse(config.copy(model = id).hasRequiredModel())
		}
		assertFalse(config.copy(provider = NovelAiProvider.CUSTOM, model = "vendor//model").hasRequiredModel())
		assertFalse(config.copy(model = "models/id:generateContent").hasRequiredModel())
		assertTrue(config.copy(provider = NovelAiProvider.DEEPL, model = "").hasRequiredModel())
	}
}
