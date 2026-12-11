package org.koitharu.kotatsu.local.data.output

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import java.io.File
import java.nio.file.Files

class LocalMangaOutputPathTest {

	@Test
	fun `language folder codes remain stable and dynamic`() {
		assertEquals("NHentai (EN)", LocalMangaOutput.mihonSourceDirectoryName("NHentai", "en"))
		assertEquals("SourceABC (PT-BR)", LocalMangaOutput.mihonSourceDirectoryName("SourceABC", "pt-BR"))
		assertEquals("SourceABC (ZH-HANT)", LocalMangaOutput.mihonSourceDirectoryName("SourceABC", "zh_Hant"))
		assertEquals("SourceABC (EO)", LocalMangaOutput.mihonSourceDirectoryName("SourceABC", "eo"))
	}

	@Test
	fun `external source folders use the same layout across runtimes`() {
		assertEquals("BatCave (EN)", LocalMangaOutput.externalSourceDirectoryName("BatCave", "en"))
		assertEquals("Aqua Manga (EN)", LocalMangaOutput.externalSourceDirectoryName("Aqua Manga", "en"))
	}

	@Test
	fun `pseudo languages and missing metadata remain available`() {
		assertEquals("NHentai (ALL)", LocalMangaOutput.mihonSourceDirectoryName("NHentai", "all"))
		assertEquals("NHentai (OTHER)", LocalMangaOutput.mihonSourceDirectoryName("NHentai", "other"))
		assertEquals("NHentai (OTHER)", LocalMangaOutput.mihonSourceDirectoryName("NHentai", ""))
	}

	@Test
	fun `existing language suffix is not duplicated`() {
		assertEquals("NHentai (EN)", LocalMangaOutput.mihonSourceDirectoryName("NHentai EN", "en"))
		assertEquals("NHentai (PT-BR)", LocalMangaOutput.mihonSourceDirectoryName("NHentai (pt-BR)", "pt-BR"))
		assertEquals("NHentai (PT-BR)", LocalMangaOutput.mihonSourceDirectoryName("NHentai (PT_BR)", "pt-BR"))
	}

	@Test
	fun `very long titles are plainly truncated to the byte budget`() {
		val title = "[STANKY (Kaedeko, yozo)] Kendoubu Shushou de Osananajimi no Bijin de Tsuyoi " +
			"Boku no Kanojo ga, Charao ni Assari Otosareru Wake ga Nai\uFF5CThere's No Way My " +
			"Childhood Friend, Who's Both My Girlfriend and a Gorgeous, Strong Kendo Captain, " +
			"Would Fall So Easily for Some Fuckboy [English] [Crystallized] [Digital]"
		val name = with(LocalMangaOutput) { title.toReadableFileName() }
		assertTrue(name.toByteArray(Charsets.UTF_8).size <= LocalMangaOutput.MAX_CONTAINER_NAME_BYTES)
		assertTrue(title.startsWith(name))
		// The full pre-bound form remains available as a read-only legacy candidate.
		val legacy = with(LocalMangaOutput) { title.toLegacyReadableFileName() }
		assertTrue(legacy.toByteArray(Charsets.UTF_8).size > 255)
	}

	@Test
	fun `multibyte titles are truncated on a character boundary`() {
		val name = with(LocalMangaOutput) { "\u30BF".repeat(200).toReadableFileName() }
		assertEquals(80, name.length)
		assertEquals(240, name.toByteArray(Charsets.UTF_8).size)
	}

	@Test
	fun `new container names never start with a dot`() {
		assertEquals("hack__SIGN", with(LocalMangaOutput) { ".hack//SIGN".toReadableFileName() })
		assertEquals(".hack__SIGN", with(LocalMangaOutput) { ".hack//SIGN".toLegacyReadableFileName() })
		assertEquals("Untitled", with(LocalMangaOutput) { "...".toReadableFileName() })
	}

	@Test
	fun `very long exhentai titles resolve candidates without overlong names`() {
		val title = "[STANKY (Kaedeko, yozo)] Kendoubu Shushou de Osananajimi no Bijin de Tsuyoi " +
			"Boku no Kanojo ga, Charao ni Assari Otosareru Wake ga Nai\uFF5CThere's No Way My " +
			"Childhood Friend, Who's Both My Girlfriend and a Gorgeous, Strong Kendo Captain, " +
			"Would Fall So Easily for Some Fuckboy [English] [Crystallized] [Digital]"
		val manga = Manga(
			id = 1L,
			title = title,
			altTitles = emptySet(),
			url = "/g/4356502/f39df6eb92",
			publicUrl = "https://e-hentai.org/g/4356502/f39df6eb92",
			rating = 0f,
			contentRating = null,
			coverUrl = null,
			tags = emptySet(),
			state = null,
			authors = emptySet(),
			source = MangaSource(EhentaiSourceFamily.OFFICIAL_SOURCE_NAME),
		)
		val root = Files.createTempDirectory("miyorare-long-title-test").toFile()
		try {
			val bounded = with(LocalMangaOutput) { title.toReadableFileName() }
			assertTrue(bounded.toByteArray(Charsets.UTF_8).size <= 240)
			// Nothing downloaded yet: resolving candidates on Details open must
			// not touch the overlong legacy name and must simply find nothing.
			assertTrue(LocalMangaOutput.exhentaiReadCandidates(root, manga).isEmpty())
			assertTrue(LocalMangaOutput.exhentaiReadCandidates(root, manga, preferFullTitle = true).isEmpty())
			// Maintenance protection hints must never carry a name that cannot
			// exist on disk, while the bounded container stays protected.
			val expected = LocalMangaOutput.expectedDownloadContainerPaths(root, manga)
			assertTrue(expected.isNotEmpty())
			assertTrue(expected.all { it.name.toByteArray(Charsets.UTF_8).size <= 255 })
			assertTrue(expected.any { it.name == bounded })
			// A downloaded bounded folder is still recognised by its full title.
			val downloaded = File(root, "downloads/$bounded")
			check(downloaded.mkdirs())
			val candidates = LocalMangaOutput.exhentaiReadCandidates(root, manga)
			assertTrue(candidates.any { it.canonicalFile == downloaded.canonicalFile })
		} finally {
			root.deleteRecursively()
		}
	}
}
