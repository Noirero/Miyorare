package org.koitharu.kotatsu.local.data.output

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
