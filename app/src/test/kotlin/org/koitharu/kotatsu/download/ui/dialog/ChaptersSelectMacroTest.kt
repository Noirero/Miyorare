package org.koitharu.kotatsu.download.ui.dialog

import androidx.collection.MutableLongLongMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaSource

class ChaptersSelectMacroTest {

	private val source = object : MangaSource {
		override val name = "TEST"
	}
	private val a = manga(1, chapter(11, "ID"), chapter(12, "ID"))
	private val b = manga(2, chapter(21, "EN"), chapter(22, "EN"), chapter(23, "EN"))
	private val batch = listOf(a, b)

	@Test
	fun `a translation queues matching titles only`() {
		val branch = ChaptersSelectMacro.WholeBranch(mapOf("ID" to 2, "EN" to 3), "ID")
		assertEquals(listOf(a to setOf(11L, 12L)), branch.selectForDownload(batch))
		assertTrue(branch.copy("FR").selectForDownload(batch).isEmpty())

		val bilingual = b.copy(chapters = b.chapters.orEmpty() + chapter(24, "ID"))
		assertEquals(
			listOf(a to setOf(11L, 12L), bilingual to setOf(24L)),
			branch.selectForDownload(listOf(a, bilingual)),
		)
	}

	@Test
	fun `whole manga requests keep both titles with unrestricted chapters`() {
		assertEquals(listOf(a to null, b to null), ChaptersSelectMacro.WholeManga(5).selectForDownload(batch))
	}

	@Test
	fun `next unread skips the real anchor but includes the first chapter without history`() {
		val unread = ChaptersSelectMacro.UnreadChapters(1, 3, MutableLongLongMap().apply { put(a.id, 11L) })
		assertEquals(listOf(a to setOf(12L), b to setOf(21L)), unread.selectForDownload(batch))

		val mixedBranches = b.copy(chapters = listOf(chapter(21, null), chapter(22, "ID"), chapter(23, null)))
		assertEquals(
			listOf(a to setOf(12L), mixedBranches to setOf(21L, 23L)),
			unread.copy(Int.MAX_VALUE).selectForDownload(listOf(a, mixedBranches)),
		)
	}

	@Test
	fun `finished titles missing anchors and empty chapter lists do not fall back to whole manga`() {
		val history = MutableLongLongMap().apply {
			put(a.id, 12L)
			put(b.id, 999L)
		}
		val unread = ChaptersSelectMacro.UnreadChapters(1, 3, history)
		assertTrue(unread.selectForDownload(batch + manga(3)).isEmpty())
	}

	private fun manga(id: Long, vararg chapters: MangaChapter) = Manga(
		id = id, title = "Title $id", altTitles = emptySet(), state = null, rating = 0f,
		contentRating = null, url = "/$id", publicUrl = "https://example.invalid/$id",
		coverUrl = null, largeCoverUrl = null, authors = emptySet(), description = null,
		source = source, tags = emptySet(), chapters = chapters.toList(),
	)

	private fun chapter(id: Long, branch: String?) = MangaChapter(
		id = id, title = "Chapter $id", number = id.toFloat(), volume = 0, url = "/chapter/$id",
		scanlator = null, uploadDate = 0L, branch = branch, source = source,
	)
}
