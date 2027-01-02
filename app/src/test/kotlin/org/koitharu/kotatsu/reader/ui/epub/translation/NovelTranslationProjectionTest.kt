package org.koitharu.kotatsu.reader.ui.epub.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.bookmarks.domain.epubHighlightUrl
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.reader.ui.ReaderState
import java.time.Instant

class NovelTranslationProjectionTest {

	private val original = "Hello world!"
	private val segments = listOf(
		NovelTranslationDisplaySegment(0, 5, "Halo"),
		NovelTranslationDisplaySegment(6, 11, "dunia"),
	)

	@Test
	fun `long and short translations end on their own source page in both modes`() {
		for (translation in listOf("A", "Dialog terakhir. ".repeat(100).trim())) {
			val items = NovelTranslationProjection.forPages(
				listOf(NovelTranslationDisplaySegment(0, 5, translation)), listOf(5, original.length),
			)
			for (mode in listOf(NovelTranslationDisplayMode.TRANSLATED_ONLY, NovelTranslationDisplayMode.BILINGUAL)) {
				val display = NovelTranslationProjection.displayText(original, items, mode)
				val edge = NovelTranslationProjection.sourceToDisplayOffset(original.length, items, mode, 5, afterBoundary = true)
				val first = if (mode == NovelTranslationDisplayMode.BILINGUAL) "Hello\n$translation\n" else translation
				assertEquals(first, display.substring(0, edge))
				assertEquals(" world!", display.substring(edge))
				assertEquals(5, NovelTranslationProjection.displayToSourceOffset(original.length, items, mode, edge))
			}
		}
	}

	@Test
	fun `chapter segments partition once across different page sizes without splitting a surrogate`() {
		val translation = "Satu dua tiga empat lima enam tujuh delapan."
		val cached = listOf(NovelTranslationDisplaySegment(0, original.length, translation))
		for (ends in listOf(listOf(6, 12), listOf(3, 6, 9, 12), listOf(12))) {
			val split = NovelTranslationProjection.forPages(cached, ends)
			assertEquals(ends, split.map { it.end })
			assertEquals(translation, split.joinToString("") { it.translatedText })
			val pairs = NovelTranslationProjection.bilingualPairRanges(original.length, split)
			val display = NovelTranslationProjection.displayText(original, split, NovelTranslationDisplayMode.BILINGUAL)
			assertEquals(original, pairs.joinToString("") { display.substring(it.originalStart, it.originalEnd) })
			assertEquals(translation, pairs.joinToString(" ") { display.substring(it.translationStart, it.translationEnd) })
		}
		assertEquals(translation, cached.single().translatedText)
		val emoji = NovelTranslationDisplaySegment(0, 4, "a😀b")
		val parts = NovelTranslationProjection.forPages(listOf(emoji), listOf(2, 4))
		assertEquals(listOf("a😀", "b"), parts.map { it.translatedText })
	}

	@Test
	fun `ordinary bookmark and highlight restore the same source character after repagination`() {
		val manga = Manga(
			id = 42L, title = "Novel", altTitles = emptySet(), url = "/42", publicUrl = "https://fixture.invalid/42",
			rating = 0f, contentRating = null, coverUrl = null, tags = emptySet(), state = null,
			authors = emptySet(), source = MangaSource("NOVEL"),
		)
		val mark = Bookmark(manga, 1L, 2L, 1, ReaderState.encodeEpubOffset(6), "", Instant.EPOCH, 0f, access = org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess.normal)
		val highlight = mark.copy(page = 6, scroll = 500, imageUrl = epubHighlightUrl(11, "world"))
		for (bookmark in listOf(mark, highlight)) {
			val offset = checkNotNull(ReaderState.decodeEpubOffset(ReaderState.fromBookmark(bookmark).scroll))
			assertEquals(6, offset)
			for (ends in listOf(listOf(6, 12), listOf(3, 6, 9, 12))) {
				val items = NovelTranslationProjection.forPages(segments, ends)
				for (mode in NovelTranslationDisplayMode.entries) {
					val display = NovelTranslationProjection.sourceToDisplayOffset(12, items, mode, offset, true)
					assertEquals(6, NovelTranslationProjection.displayToSourceOffset(12, items, mode, display))
				}
			}
		}
	}

	@Test
	fun `original projection is canonical text with identity mapping`() {
		assertEquals(original, NovelTranslationProjection.displayText(original, segments, NovelTranslationDisplayMode.ORIGINAL))
		assertEquals(7, NovelTranslationProjection.sourceToDisplayOffset(original.length, segments, NovelTranslationDisplayMode.ORIGINAL, 7))
		assertEquals(7, NovelTranslationProjection.displayToSourceOffset(original.length, segments, NovelTranslationDisplayMode.ORIGINAL, 7))
	}

	@Test
	fun `bilingual projection inserts derived text without changing source mapping`() {
		val mode = NovelTranslationDisplayMode.BILINGUAL
		assertEquals("Hello\nHalo\n world\ndunia\n!", NovelTranslationProjection.displayText(original, segments, mode))
		assertEquals(5, NovelTranslationProjection.sourceToDisplayOffset(original.length, segments, mode, 5))
		assertEquals(11, NovelTranslationProjection.sourceToDisplayOffset(original.length, segments, mode, 5, afterBoundary = true))
		assertEquals(5, NovelTranslationProjection.displayToSourceOffset(original.length, segments, mode, 8))
		assertTrue(NovelTranslationProjection.displayRangeTouchesUnmappedTranslation(original.length, segments, mode, 6, 10))
		assertEquals(
			listOf(0 to 5, 11 to 17),
			NovelTranslationProjection.sourceRangeToDisplaySegments(original.length, segments, mode, 0, 11),
		)
	}


	@Test
	fun `bilingual pairs expose exact half-open source and translation ranges without new text`() {
		val mode = NovelTranslationDisplayMode.BILINGUAL
		val text = NovelTranslationProjection.displayText(original, segments, mode)
		val pairs = NovelTranslationProjection.bilingualPairRanges(original.length, segments)
		assertEquals(2, pairs.size)
		assertEquals("Hello", text.substring(pairs[0].originalStart, pairs[0].originalEnd))
		assertEquals("Halo", text.substring(pairs[0].translationStart, pairs[0].translationEnd))
		assertEquals("world", text.substring(pairs[1].originalStart, pairs[1].originalEnd))
		assertEquals("dunia", text.substring(pairs[1].translationStart, pairs[1].translationEnd))
		assertEquals(5, NovelTranslationProjection.displayToSourceOffset(original.length, segments, mode, pairs[0].translationStart))
		assertEquals(11, NovelTranslationProjection.sourceToDisplayOffset(original.length, segments, mode, 5, afterBoundary = true))
	}

	@Test
	fun `translated only projection replaces source ranges and maps variable lengths`() {
		val mode = NovelTranslationDisplayMode.TRANSLATED_ONLY
		assertEquals("Halo dunia!", NovelTranslationProjection.displayText(original, segments, mode))
		assertEquals(4, NovelTranslationProjection.sourceToDisplayOffset(original.length, segments, mode, 5))
		assertEquals(5, NovelTranslationProjection.sourceToDisplayOffset(original.length, segments, mode, 6))
		assertEquals(5, NovelTranslationProjection.displayToSourceOffset(original.length, segments, mode, 4))
		assertEquals(6, NovelTranslationProjection.displayToSourceOffset(original.length, segments, mode, 5))
		assertFalse(NovelTranslationProjection.displayRangeTouchesUnmappedTranslation(original.length, segments, mode, 0, 4))
	}

	@Test
	fun `translated only source boundaries remain stable across shorter and longer replacements`() {
		val mode = NovelTranslationDisplayMode.TRANSLATED_ONLY
		val variable = listOf(
			NovelTranslationDisplaySegment(0, 2, "A"),
			NovelTranslationDisplaySegment(2, 4, "LONG"),
		)
		val source = "abcd"
		assertEquals("ALONG", NovelTranslationProjection.displayText(source, variable, mode))
		assertEquals(0, NovelTranslationProjection.sourceToDisplayOffset(source.length, variable, mode, 0))
		assertEquals(1, NovelTranslationProjection.sourceToDisplayOffset(source.length, variable, mode, 2))
		assertEquals(5, NovelTranslationProjection.sourceToDisplayOffset(source.length, variable, mode, 4))
		assertEquals(0, NovelTranslationProjection.displayToSourceOffset(source.length, variable, mode, 0))
		assertEquals(2, NovelTranslationProjection.displayToSourceOffset(source.length, variable, mode, 1))
		assertEquals(4, NovelTranslationProjection.displayToSourceOffset(source.length, variable, mode, 5))
	}

	@Test
	fun `translated only preserves whitespace between adjacent translated chunks`() {
		val source = "alpha\n\nbeta"
		val chunks = listOf(
			NovelTranslationDisplaySegment(0, 7, "satu\n\n"),
			NovelTranslationDisplaySegment(7, 11, "dua"),
		)

		assertEquals(
			"satu\n\ndua",
			NovelTranslationProjection.displayText(source, chunks, NovelTranslationDisplayMode.TRANSLATED_ONLY),
		)
	}

	@Test
	fun `invalid or overlapping display segments cannot escape source bounds`() {
		val mode = NovelTranslationDisplayMode.TRANSLATED_ONLY
		val malformed = listOf(
			NovelTranslationDisplaySegment(-5, 2, "one"),
			NovelTranslationDisplaySegment(1, 100, "two"),
		)
		val display = NovelTranslationProjection.displayText("abcd", malformed, mode)
		assertTrue(display.isNotEmpty())
		assertTrue(NovelTranslationProjection.sourceToDisplayOffset(4, malformed, mode, 100) in 0..display.length)
		assertTrue(NovelTranslationProjection.displayToSourceOffset(4, malformed, mode, 100) in 0..4)
	}
}
