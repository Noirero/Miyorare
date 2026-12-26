package org.koitharu.kotatsu.reader.ui.epub.translation

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.R

class NovelTranslationConnectionTest {
	private val key = "fake-credential-42"
	private val base = "http://127.0.0.1:20128/v1"
	private val draft = NovelAiTranslationConfiguration(NovelAiProvider.CUSTOM, "manual-model", "$base///", true)

	// The application interceptor terminates every request before a socket can be opened.
	private fun probe(code: Int, body: String = key, retry: String = key): Result<List<String>> {
		val client = OkHttpClient.Builder().addInterceptor { chain ->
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
		assertEquals(emptyList<String>(), probe(200, """{"data":[]}""").getOrThrow())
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
}
