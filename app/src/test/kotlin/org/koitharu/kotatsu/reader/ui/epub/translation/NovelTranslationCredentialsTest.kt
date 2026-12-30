package org.koitharu.kotatsu.reader.ui.epub.translation

import kotlinx.coroutines.runBlocking
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Proxy
import java.security.cert.CertificateException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

class NovelTranslationCredentialsTest {
	@get:Rule val folder = TemporaryFolder()
	private val aes = KeyGenerator.getInstance("AES").generateKey()
	private val file get() = File(folder.root, "keys.properties")
	private fun store() = NovelTranslationSecrets(file) { aes }
	private val first = NovelAiTranslationConfiguration(
		NovelAiProvider.CUSTOM, "fixture", "https://a.invalid/v1", true, "revision-1",
	)
	private val second = first.copy(baseUrlOverride = "https://b.invalid/v1", credentialVersion = "revision-2")

	@Test fun aiRestoresPlatformTrustAndHostnameChecksWithoutChangingSourceRouting() {
		val certificate = HeldCertificate.Builder().commonName("fixture.invalid").build().certificate
		val extraTrust = HandshakeCertificates.Builder().addTrustedCertificate(certificate).build()
		Cache(folder.newFolder(), 1024L * 1024).use { cache ->
			val source = OkHttpClient.Builder()
				.sslSocketFactory(extraTrust.sslSocketFactory(), extraTrust.trustManager)
				.hostnameVerifier { _, _ -> true }
				.proxy(Proxy.NO_PROXY)
				.cache(cache)
				.build()
			val ai = source.aiTranslationClient()
			assertSame(OkHttpClient().hostnameVerifier, ai.hostnameVerifier)
			assertNotSame(source.sslSocketFactory, ai.sslSocketFactory)
			assertThrows(CertificateException::class.java) {
				checkNotNull(ai.x509TrustManager).checkServerTrusted(arrayOf(certificate), "ECDSA")
			}
			assertNull(ai.cache)
			assertSame(cache, source.cache)
			assertSame(source.proxy, ai.proxy)
			assertSame(source.dns, ai.dns)
			assertFalse(ai.followRedirects)
		}
	}

	@Test fun authenticatedBindingIncludesProviderPortPathAndKeyRevision() {
		store().put(first, "synthetic-first")
		assertFalse(file.readText().contains("synthetic-first"))
		assertEquals("synthetic-first", store().get(first.copy(baseUrlOverride = "https://A.invalid:443/v1/")))
		for (other in listOf(
			first.copy(provider = NovelAiProvider.OPENAI),
			first.copy(baseUrlOverride = "https://a.invalid:9443/v1"),
			first.copy(baseUrlOverride = "https://a.invalid/tenant"),
			first.copy(credentialVersion = ""),
			first.copy(credentialVersion = "revision-2"),
			second.copy(credentialVersion = first.credentialVersion),
		)) {
			assertNotEquals(first.credentialBinding(), other.credentialBinding())
			assertNull(store().get(other))
		}
		val free = first.copy(provider = NovelAiProvider.DEEPL, baseUrlOverride = "")
		store().put(free, "synthetic-free")
		assertNull(store().get(free.copy(deeplFreeApi = false)))
	}

	@Test fun staleOperationsCannotBorrowAReplacementKeyOrFollowANewEndpoint() = runBlocking {
		val requests = mutableListOf<String>()
		val client = OkHttpClient.Builder().addInterceptor { chain ->
			val request = chain.request()
			requests.add("${request.url} ${request.header("Authorization")}")
			Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
				.body("""{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}""".toResponseBody())
				.build()
		}.build()
		val request = NovelTranslationRequest("fixture", "en", "id")
		val old = NovelAiTranslationEngine(client, store(), first)
		store().put(first, "synthetic-first")
		assertEquals("ok", old.translate(request))
		store().put(second, "synthetic-second")
		assertTrue(runCatching { old.translate(request) }.exceptionOrNull() is NovelTranslationException.Configuration)
		assertTrue(runCatching { old.listModels() }.exceptionOrNull() is NovelTranslationException.Configuration)
		val current = NovelAiTranslationEngine(client, store(), second)
		assertEquals("ok", current.translate(request))
		store().put(second.copy(credentialVersion = "revision-3"), "synthetic-rotated")
		assertTrue(runCatching { current.translate(request) }.exceptionOrNull() is NovelTranslationException.Configuration)
		assertEquals(listOf(
			"https://a.invalid/v1/chat/completions Bearer synthetic-first",
			"https://b.invalid/v1/chat/completions Bearer synthetic-second",
		), requests)
	}

	@Test fun clearVerifiesRemovalAndPreservesOtherProvidersAcrossInstances() {
		val other = first.copy(provider = NovelAiProvider.GEMINI, baseUrlOverride = "")
		store().put(first, "synthetic-first")
		store().put(other, "synthetic-other")
		assertTrue(store().clear(first.provider))
		assertNull(store().get(first))
		assertFalse(file.readLines().any { it.startsWith("${first.provider.id}=") })
		assertEquals("synthetic-other", store().get(other))
		assertTrue(store().clear(other.provider))
		assertFalse(file.exists())
		assertTrue(store().clear(other.provider))
	}

	@Test fun unboundLegacyKeyCannotBeAdoptedByNewPreferencesButCanStillBeDeleted() {
		val cipher = Cipher.getInstance("AES/GCM/NoPadding")
		cipher.init(Cipher.ENCRYPT_MODE, aes)
		val legacy = Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal("synthetic-legacy".toByteArray()))
		file.writeText("${first.provider.id}=$legacy")
		assertNull(store().get(first.copy(credentialVersion = "")))
		assertNull(store().get(first))
		assertTrue(store().clear(first.provider))
		assertFalse(file.exists())
	}

	@Test fun deletingDeepLKeyStopsLaterBatchesBeforeDispatch() = runBlocking {
		val config = first.copy(provider = NovelAiProvider.DEEPL, baseUrlOverride = "")
		val client = OkHttpClient.Builder().addInterceptor { error("Unexpected request") }.build()
		store().put(config, "synthetic-free")
		val engine = NovelAiTranslationEngine(client, store(), config)
		assertTrue(store().clear(config.provider))
		val request = NovelTranslationRequest("fixture", "en", "id")
		val error = runCatching { engine.translateBatch(listOf(request)) }.exceptionOrNull()
		assertTrue(error is NovelTranslationException.Configuration)
	}

	@Test fun failedRemovalAndUnreadableRecordsNeverReportSuccess() {
		store().put(first, "synthetic-first")
		// A nonempty directory blocks cleanup of the staging file, even on privileged test hosts.
		val blocked = folder.newFolder("${file.name}.tmp")
		File(blocked, "block").writeText("fixture")
		assertFalse(store().clear(first.provider))
		assertEquals("synthetic-first", store().get(first))
		file.writeText("custom=\\uZZZZ")
		assertFalse(store().clear(first.provider))
		assertTrue(runCatching { store().put(second, "synthetic-second") }.isFailure)
		assertEquals("custom=\\uZZZZ", file.readText())
	}
}
