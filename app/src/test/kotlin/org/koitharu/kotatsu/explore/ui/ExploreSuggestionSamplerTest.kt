package org.koitharu.kotatsu.explore.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.suggestions.domain.SuggestionCandidate
import kotlin.random.Random

class ExploreSuggestionSamplerTest {

	@Test
	fun `personal matches get priority without locking out the rest of the list`() {
		val rows = (1L..32L).map { candidate(it, if (it > 24) 1f else 0f) }
		val samples = List(128) { seed ->
			ExploreSuggestionSampler(Random(seed)).select(rows).map { it.id }.toSet()
		}
		assertTrue(samples.all { it.size == 8 && it.count { id -> id > 24 } >= 4 })
		assertEquals((1L..32L).toSet(), samples.flatten().toSet())
		assertTrue(samples.reduce { a, b -> a intersect b }.isEmpty())
	}

	@Test
	fun `equal scores do not reserve slots for the first database rows`() {
		val rows = (1L..32L).map { candidate(it, 0f) }
		val samples = List(64) { seed -> ExploreSuggestionSampler(Random(seed)).select(rows) }
		assertTrue(samples.any { sample -> sample.count { it.id <= 8 } < 4 })
	}

	@Test
	fun `same membership keeps order and refreshes metadata while exclusions remove sampled titles`() {
		val sampler = ExploreSuggestionSampler(Random(1058))
		val rows = (1L..20L).map { candidate(it, it / 20f) }
		val initial = sampler.select(rows)
		val updated = rows.reversed().map { it.copy(manga = it.manga.copy(title = "Updated")) }
		val refreshed = sampler.select(updated)
		assertEquals(initial.map { it.id }, refreshed.map { it.id })
		assertTrue(refreshed.all { it.title == "Updated" })

		val remaining = updated.filterNot { it.manga.id == initial.first().id }
		val next = sampler.select(remaining)
		assertEquals(8, next.size)
		assertTrue(next.none { it.id == initial.first().id })
		for (size in 8 downTo 0) {
			val visible = remaining.take(size)
			assertEquals(visible.map { it.manga.id }.sorted(), sampler.select(visible).map { it.id }.sorted())
		}
	}

	private fun candidate(id: Long, relevance: Float) = SuggestionCandidate(
		manga = Manga(
			id = id,
			title = "Story $id",
			altTitles = emptySet(),
			url = "/$id",
			publicUrl = "https://fixture.invalid/$id",
			rating = 1f - relevance,
			contentRating = null,
			coverUrl = null,
			tags = emptySet(),
			state = null,
			authors = emptySet(),
			source = object : MangaSource { override val name = "TEST" },
		),
		inNormalLibrary = false,
		relevance = relevance,
	)
}
