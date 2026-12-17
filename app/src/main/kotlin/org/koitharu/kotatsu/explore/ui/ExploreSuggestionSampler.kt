package org.koitharu.kotatsu.explore.ui

import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.suggestions.domain.SuggestionCandidate
import kotlin.random.Random

internal class ExploreSuggestionSampler(private val random: Random = Random.Default) {

	private var previousIds = emptySet<Long>()
	private var sampledIds = emptyList<Long>()

	fun select(visible: List<SuggestionCandidate>): List<Manga> {
		val byId = visible.associateBy { it.manga.id }
		if (byId.keys != previousIds) {
			previousIds = byId.keys.toSet()
			sampledIds = sample(byId.values)
		}
		// Preserve the selection across unrelated revisions, but always use fresh records.
		return sampledIds.map { byId.getValue(it).manga }
	}

	private fun sample(candidates: Collection<SuggestionCandidate>): List<Long> {
		val shuffled = candidates.shuffled(random)
		if (shuffled.size <= COUNT) return shuffled.map { it.manga.id }

		// Shuffle before the stable sort so tied scores don't favour database order.
		val preferred = shuffled.sortedByDescending { it.relevance }
			.take(COUNT)
			.shuffled(random)
			.take(COUNT / 2)
		// Fill the other half from all remaining titles, then mix both groups on screen.
		return (preferred + shuffled).asSequence()
			.map { it.manga.id }
			.distinct()
			.take(COUNT)
			.toList()
			.shuffled(random)
	}

	private companion object {
		const val COUNT = 8
	}
}
