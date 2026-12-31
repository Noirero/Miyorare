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
		val a = PrivateOcrCache { true }
		val b = normalOcrCache(folder.root)
		assertTrue(a.write(page.key, reply))
		assertTrue(folder.root.listFiles().orEmpty().isEmpty())
		assertNull(b.read(page.key))
		assertTrue(b.write(normal.key, reply))
		b.clear()
		assertNull(b.read(normal.key))
		assertEquals(reply, a.read(page.key))
		assertTrue(b.write(normal.key, reply))
		a.clear()
		assertNull(a.read(page.key))
		assertEquals(reply, b.read(normal.key))
	}

	@Test fun revokedCacheRejectsLateResultsAndHasNoPersistentState() = runBlocking {
		var unlocked = true
		val cache = PrivateOcrCache { unlocked }
		repeat(10) { assertTrue(cache.write(NovelTranslationSemanticKey("fixture-$it"), reply)) }
		assertEquals(8, cache.size)
		unlocked = false
		assertNull(cache.read(NovelTranslationSemanticKey("fixture-9")))
		assertEquals(0, cache.size)
		unlocked = true
		assertFalse(cache.write(page.key, reply))
		assertNull(PrivateOcrCache { true }.read(page.key))
	}

	@Test fun discardEarlierPrivateFilesWithoutAffectingNormal() = runBlocking {
		val old = File(folder.root, "ocr-private")
		val normal = normalOcrCache(folder.root)
		assertTrue(normal.write(page.key, reply))
		assertTrue(NovelTranslationSemanticCache(old).write(page.key, reply))
		File(old, "fixture.partial").writeText("fixture")
		removeOldPrivateResults(folder.root)
		assertTrue(old.listFiles().orEmpty().isEmpty())
		assertEquals(reply, normal.read(page.key))
	}

	@Test fun nativeOcrRequiresArm64Process() {
		assertTrue(supportsPageOcr("arm64-v8a", true))
		assertFalse(supportsPageOcr("arm64-v8a", false))
		for (abi in listOf("armeabi-v7a", "x86", "x86_64", null)) {
			assertFalse(supportsPageOcr(abi, true))
			assertFalse(supportsPageOcr(abi, false))
		}
	}

	@Test fun rotateOnlyTheSelectedTallColumnCounterclockwise() {
		val pixels = ByteArray(24) { it.toByte() }
		val column = Block(1, 1, 3, 5, "")
		assertTrue(column.isTallColumn())
		assertFalse(column.copy(bottom = 4).isTallColumn())
		assertArrayEquals(byteArrayOf(6, 10, 14, 18, 5, 9, 13, 17), rotateColumn(pixels, 4, column))
		assertArrayEquals(ByteArray(24) { it.toByte() }, pixels)
	}

	@Test fun numberedRowsKeepDirectionAndLowerPanelsLast() {
		val lower = first.copy(top = 200, bottom = 240)
		val shuffled = listOf(second, lower, first)
		assertEquals(listOf(first, second, lower), readingOrder(shuffled, true))
		assertEquals(listOf(second, first, lower), readingOrder(shuffled, false))
	}

	@Test fun separateCaptionsDoNotJoinAcrossAnIllustration() {
		val gray = ByteArray(400 * 120) { -1 }
		assertTrue(textRegions(gray, 400, 120, false).isEmpty())
		for (x in 3..390 step 11) for (y in 80..105) gray[y * 400 + x] = 0
		assertTrue(textRegions(gray, 400, 120, false).isEmpty())
		for (left in listOf(20, 85)) {
			for (x in left..left + 62) for (y in 10..60) {
				if (x == left || x == left + 62 || y == 10 || y == 60 ||
					y in 20..39 && (x - left) in 5..58 && (x - left) % 10 < 3 + (x - left) / 20) gray[y * 400 + x] = 0
			}
		}
		val original = gray.clone()
		val regions = textRegions(gray, 400, 120, false)
		assertEquals(2, regions.size)
		assertTrue(regions[0].right < regions[1].left)
		assertTrue(regions.all { it.bottom < 60 })
		assertArrayEquals(original, gray)
	}

	@Test fun invalidImageDimensionsFailBeforeAllocatingLabels() {
		assertThrows(IllegalArgumentException::class.java) { textRegions(ByteArray(1), 2049, 2049, false) }
	}

	@Test fun enclosedSeamsAreNotCaptionsAndVerticalInkStaysInItsColumn() {
		val gray = ByteArray(400 * 400) { -1 }
		for (y in 50..320) for (x in 40..260) {
			if (x == 40 || x == 260 || y == 50 || y == 320 ||
				y in 90..105 && x in 60..235 && x % 12 < 4) gray[y * 400 + x] = 0
		}
		assertTrue(textRegions(gray, 400, 400, false).isEmpty())
		for (y in 150..261) for (x in 160..179) {
			if (y % 30 < 18 && x < 166 + (y / 30 - 5) * 2) gray[y * 400 + x] = 0
		}
		val column = textRegions(gray, 400, 400, true).single()
		assertTrue(column.isTallColumn())
		assertTrue(column.left > 140 && column.right < 200 && column.top > 120)
	}
}
