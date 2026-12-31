package org.koitharu.kotatsu.reader.ui.ocr

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.reader.ui.epub.translation.*
import java.io.File
import javax.crypto.KeyGenerator

class OcrPageTest {
	@get:Rule val folder = TemporaryFolder()
	private val config = NovelAiTranslationConfiguration(NovelAiProvider.CUSTOM, "fixture", "https://ocr.invalid/v1", true, "one")
	private val selection = NovelTranslationSelection(NovelTranslationEngineKind.AI, "auto", "id",
		NovelTranslationStyle.LITERAL, false, aiConfiguration = config)
	private val consent = PageConsent(true, "private-page-identity", selection)
	private val first = Block(200, 10, 230, 120, "WAIT")
	private val second = Block(10, 12, 50, 140, "GO")
	private val blocks = listOf(first, second)
	private val page = OcrPage(blocks, consent)
	private val reply = """[["b2","B"],["b1","A"]]"""

	@Test fun oneTextOnlyRequestWithReorderedIdsAndExplicitPrivateConsent() = runBlocking {
		val sent = mutableListOf<String>()
		val client = OkHttpClient.Builder().addInterceptor { chain ->
			val request = chain.request()
			val buffer = Buffer()
			requireNotNull(request.body).writeTo(buffer)
			sent.add(buffer.readUtf8())
			Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
				.body("""{"choices":[{"message":{"content":"[[\"b2\",\"B\"],[\"b1\",\"A\"]]"},"finish_reason":"stop"}]}""".toResponseBody())
				.build()
		}.build()
		val key = KeyGenerator.getInstance("AES").generateKey()
		val secrets = NovelTranslationSecrets(File(folder.root, "store")) { key }
		secrets.put(config, "synthetic-fixture")
		val engine = NovelAiTranslationEngine(client, secrets, config)
		for (wrong in listOf(null, consent.copy(privateSpace = false), consent.copy(page = "other"),
			consent.copy(selection = selection.copy(targetLanguage = "de")))) {
			assertTrue(runCatching { page.translate(wrong, engine) }.exceptionOrNull() is IllegalArgumentException)
		}
		assertTrue(sent.isEmpty())
		val oversized = OcrPage(listOf(first.copy(text = "a".repeat(8000))), consent)
		assertFalse(oversized.fitsRequest)
		assertTrue(runCatching { oversized.translate(consent, engine) }.exceptionOrNull() is IllegalArgumentException)
		assertTrue(sent.isEmpty())
		val output = page.decode(page.translate(consent, engine))
		assertEquals(listOf(first.copy(text = "A"), second.copy(text = "B")), output)
		val body = sent.single()
		for (word in listOf("WAIT", "GO", "literal", "b1", "b2")) assertTrue(word in body)
		for (word in listOf("image_url", "base64", consent.page, "synthetic-fixture")) assertFalse(word in body)
		assertFalse(NovelTranslationRequest("x", "auto", "id").numberedPage)
	}

	@Test fun incompleteDuplicateUnknownOrExtraRowsFailClosed() {
		for (bad in listOf("[]", """[["b1","A"]]""", """[["b1","A"],["b1","B"]]""",
			"""[["b1","A"],["b3","B"]]""", """[["b1","A"],["b2","B"],["b3","C"]]""",
			"""[["b1","A"],["b2"," "]]""", "not json")) {
			assertThrows(NovelTranslationException.InvalidResponse::class.java) { page.decode(bad) }
		}
	}

	@Test fun separateCachesAndScopedClear() = runBlocking {
		val normal = OcrPage(blocks, consent.copy(privateSpace = false))
		assertNotEquals(page.key, normal.key)
		assertNotEquals(page.key, OcrPage(blocks.reversed(), consent).key)
		val a = NovelTranslationSemanticCache(ocrCacheDirectory(folder.root, true))
		val b = NovelTranslationSemanticCache(ocrCacheDirectory(folder.root, false))
		assertTrue(a.write(page.key, reply))
		assertNull(b.read(page.key))
		assertTrue(b.write(normal.key, reply))
		a.clear()
		assertNull(a.read(page.key))
		assertEquals(reply, b.read(normal.key))
	}

	@Test fun numberedRowsKeepDirectionAndLowerPanelsLast() {
		val lower = first.copy(top = 200, bottom = 240)
		val shuffled = listOf(second, lower, first)
		assertEquals(listOf(first, second, lower), readingOrder(shuffled, true))
		assertEquals(listOf(second, first, lower), readingOrder(shuffled, false))
		val gray = ByteArray(400 * 120) { -1 }
		assertTrue(textRegions(gray, 400, 120, false).isEmpty())
		for (x in listOf(15, 30, 200, 215)) for (y in 20..39) gray[y * 400 + x] = 0
		assertEquals(2, textRegions(gray, 400, 120, false).size)
	}
}
