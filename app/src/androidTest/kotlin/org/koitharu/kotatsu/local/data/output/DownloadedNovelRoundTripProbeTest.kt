package org.koitharu.kotatsu.local.data.output

import androidx.core.net.toUri
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.local.data.LocalShelfEntry
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfFilter
import org.koitharu.kotatsu.local.data.toShelfEntry
import org.koitharu.kotatsu.local.data.visibleLocalItems
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

/**
 * Android integration probe for the exact downloaded-novel boundary:
 * source HTML -> LocalNovelEpubOutput -> LocalMangaParser -> file+zip URL -> reader-style HTML parse.
 */
class DownloadedNovelRoundTripProbeTest {

	@Test
	fun extensionlessLocalEpubFolderRetainsItsTypeWithoutLoadingChapters() = runTest {
		val root = Files.createTempDirectory("local-shelf").toFile()
		try {
			val folder = File(root, "Lokal/Judul").apply { check(mkdirs()) }
			val html = File(root, "source.html").apply { writeText("<p>First chapter</p>") }
			val chapter = chapter()
			val output = LocalNovelEpubOutput(File(folder, "01.epub"), manga(chapter))
			try {
				output.addPage(IndexedValue(0, chapter), html, 0, null)
				output.finish()
			} finally {
				output.close()
			}
			val local = requireNotNull(LocalMangaParser.getOrNull(folder)).getManga(withDetails = false)
			assertEquals(folder, local.file)
			assertTrue(local.manga.chapters.isNullOrEmpty())
			val details = LocalMangaParser(folder).getManga(withDetails = true).manga
			assertTrue(details.isNovelContent)
			assertEquals(local.manga.id, details.id)
			assertEquals(folder.toUri().toString(), details.url)
			val restored = local.manga.toEntity().toManga(emptySet(), null)
			assertTrue(restored.isNovelContent)
			assertTrue(LocalShelfEntry(restored).isNovel)
			assertFalse(restored.copy(publicUrl = restored.url).isNovelContent)
			val entries = listOf(local.toShelfEntry())
			for (filter in FavouriteShelfFilter.entries) {
				val expected = if (filter == FavouriteShelfFilter.MANGA) emptyList() else listOf(local.manga)
				assertEquals(expected, entries.visibleLocalItems(filter, hideNsfw = false))
			}
			val adult = local.manga.copy(contentRating = org.koitharu.kotatsu.parsers.model.ContentRating.ADULT)
			val restricted = listOf(local.copy(manga = adult).toShelfEntry())
			assertTrue(restricted.visibleLocalItems(FavouriteShelfFilter.BOTH, hideNsfw = true).isEmpty())
		} finally {
			root.deleteRecursively()
		}
	}


	@Test
	fun downloadedNovelXhtmlSurvivesEpubLocalParserAndReaderParse() = runTest {
		val dir = Files.createTempDirectory("miyorare-novel-roundtrip").toFile()
		try {
			val epub = File(dir, "Chapter 1.epub")
			val htmlFile = File(dir, "source.html").apply {
				writeText("<article><h1>Chapter 1</h1><p>Round trip sentinel &amp; readable text.</p></article>")
			}
			val chapter = chapter()
			val output = LocalNovelEpubOutput(epub, manga(chapter))
			try {
				output.addPage(IndexedValue(0, chapter), htmlFile, 0, null)
				output.finish()
			} finally {
				output.close()
			}

			assertTrue("producer must finalize a readable EPUB", epub.isFile && epub.length() > 0L)
			val local = LocalMangaParser(epub).getManga(withDetails = true).manga
			val localChapter = local.chapters?.singleOrNull()
			assertNotNull("Local parser must recover the downloaded chapter", localChapter)
			val chapterUrl = requireNotNull(localChapter).url
			assertTrue("downloaded chapter must point back into its EPUB", chapterUrl.startsWith("file+zip://"))

			// Match the Reader's decoded archive and entry, including escaped spaces.
			val uri = chapterUrl.toUri()
			val archive = File(uri.schemeSpecificPart)
			assertEquals(epub.canonicalFile, archive.canonicalFile)
			val entryName = requireNotNull(uri.fragment)
			assertTrue("chapter URL must preserve the generated XHTML entry", entryName.endsWith(".xhtml"))
			val xhtml = ZipFile(archive).use { zip ->
				val entry = zip.getEntry(entryName)
				assertNotNull("chapter URL must resolve to a real EPUB entry", entry)
				zip.getInputStream(requireNotNull(entry)).bufferedReader().use { it.readText() }
			}
			assertTrue("reader must receive nonblank XHTML", xhtml.isNotBlank())

			val document = Jsoup.parse(xhtml)
			document.select("script,style,noscript").remove()
			val body = document.body()
			assertNotNull("reader parse must expose an HTML body", body)
			val parsedText = requireNotNull(body).text()
			assertFalse("reader parse must not collapse the downloaded chapter to blank", parsedText.isBlank())
			assertEquals("Chapter 1 Round trip sentinel & readable text.", parsedText)
		} finally {
			dir.deleteRecursively()
		}
	}

	private fun manga(chapter: MangaChapter) = Manga(
		id = 1001L,
		title = "Round Trip Novel",
		altTitles = emptySet(),
		state = null,
		rating = 0f,
		contentRating = null,
		url = "/novel",
		publicUrl = "https://example.invalid/novel",
		coverUrl = null,
		largeCoverUrl = null,
		authors = setOf("Probe Author"),
		description = null,
		source = SOURCE,
		tags = emptySet(),
		chapters = listOf(chapter),
	)

	private fun chapter() = MangaChapter(
		id = 2001L,
		title = "Chapter 1",
		number = 1f,
		volume = 0,
		url = "/novel/chapter-1",
		scanlator = null,
		uploadDate = 0L,
		branch = null,
		source = SOURCE,
	)

	private companion object {
		val SOURCE = MangaSource("MIHON_1")
	}
}
