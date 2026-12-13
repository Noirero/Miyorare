package org.koitharu.kotatsu.details.domain

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Contextual recommendations are deliberately independent from Related Titles.
 *
 * Related Titles keeps the legacy title/alt-title keyword behaviour. This use case only feeds the
 * genre/context recommendation lane and is called lazily while that lane is visible.
 */
@Singleton
class ContextualRecommendationUseCase @Inject constructor(
	private val mangaRepositoryFactory: MangaRepository.Factory,
) {

	/**
	 * Outcome of a genre-lane load. The lane UI must be able to tell "the source failed" apart
	 * from "the source answered and there is simply nothing to recommend": both used to collapse
	 * into the same empty list, so failures rendered exactly like an empty lane.
	 */
	sealed interface Outcome {
		data class Loaded(val items: List<Manga>) : Outcome
		data object Failed : Outcome
	}

	suspend operator fun invoke(seed: Manga): List<Manga> =
		(loadOutcome(seed) as? Outcome.Loaded)?.items.orEmpty()

	suspend fun loadOutcome(seed: Manga): Outcome = runCatchingCancellable {
		load(seed)
	}.onFailure {
		it.printStackTraceDebug()
	}.getOrElse { return Outcome.Failed }

	private suspend fun load(seed: Manga): Outcome {
		if (seed.source == LocalMangaSource) return Outcome.Loaded(emptyList())
		val repository = mangaRepositoryFactory.create(seed.source)
		val candidates = LinkedHashMap<Long, Manga>()
		var attemptedCalls = 0
		var failedCalls = 0

		val relatedResult = withTimeoutOrNull(NATIVE_RELATED_TIMEOUT_MS) {
			runCatchingCancellable { repository.getRelated(seed) }.getOrNull()
		}
		attemptedCalls++
		if (relatedResult == null) failedCalls++
		relatedResult.orEmpty().forEach { manga ->
			if (manga.id != seed.id) candidates.putIfAbsent(manga.id, manga)
		}

		var ranked = ContextualRecommendationPolicy.rank(seed, candidates.values.toList())
		if (ranked.size >= PREFERRED_RESULT_COUNT) {
			return Outcome.Loaded(ranked.take(MAX_RESULTS))
		}

		val order = SortOrder.RELEVANCE.takeIf { it in repository.sortOrders } ?: repository.defaultSortOrder
		for (keyword in ContextualRecommendationPolicy.tagKeywords(seed).take(MAX_CONTEXT_QUERIES)) {
			val searchResult = withTimeoutOrNull(CONTEXT_SEARCH_TIMEOUT_MS) {
				runCatchingCancellable {
					repository.getList(
						offset = 0,
						order = order,
						filter = MangaListFilter(query = keyword.value),
					)
				}.getOrNull()
			}
			attemptedCalls++
			if (searchResult == null) failedCalls++
			searchResult.orEmpty().forEach { manga ->
				if (manga.id != seed.id) candidates.putIfAbsent(manga.id, manga)
			}
			ranked = ContextualRecommendationPolicy.rank(seed, candidates.values.toList())
			if (ranked.size >= MAX_RESULTS) break
		}

		if (ranked.size < PREFERRED_RESULT_COUNT) {
			enrichSparseCandidates(repository, candidates, seed)
			ranked = ContextualRecommendationPolicy.rank(seed, candidates.values.toList())
		}
		// Every attempted source call failed or timed out: that is a failure, not an empty lane.
		if (attemptedCalls > 0 && failedCalls == attemptedCalls && candidates.isEmpty()) {
			return Outcome.Failed
		}
		return Outcome.Loaded(ranked.take(MAX_RESULTS))
	}

	/**
	 * List/related endpoints on some sources intentionally return summary Manga objects without
	 * tags, while getDetails() carries the authoritative genres. Enrich only those sparse summaries;
	 * candidates that already have canonical genre evidence stay under the strict policy unchanged.
	 *
	 * Work is scheduled in pairs rather than launching every request eagerly. The repository may
	 * share an already-started details request process-wide, so the overall deadline stops scheduling
	 * new work without pretending that cancellation necessarily aborts a shared underlying request.
	 */
	private suspend fun enrichSparseCandidates(
		repository: MangaRepository,
		candidates: LinkedHashMap<Long, Manga>,
		seed: Manga,
	) {
		val sparse = candidates.values
			.asSequence()
			.filterNot(ContextualRecommendationPolicy::hasCanonicalGenreEvidence)
			.take(MAX_ENRICHMENT_CANDIDATES)
			.toList()
		if (sparse.isEmpty()) return

		withTimeoutOrNull(ENRICHMENT_BUDGET_MS) {
			for (batch in sparse.chunked(MAX_PARALLEL_ENRICHMENTS)) {
				val enriched = coroutineScope {
					batch.map { candidate ->
						async {
							candidate.id to withTimeoutOrNull(DETAIL_ENRICHMENT_TIMEOUT_MS) {
								runCatchingCancellable { repository.getDetails(candidate) }.getOrNull()
							}
						}
					}.awaitAll()
				}
				enriched.forEach { (id, details) ->
					if (details != null && details.id != seed.id) candidates[id] = details
				}
				if (ContextualRecommendationPolicy.rank(seed, candidates.values.toList()).size >= PREFERRED_RESULT_COUNT) {
					break
				}
			}
		}
	}

	private companion object {
		const val MAX_RESULTS = 12
		const val PREFERRED_RESULT_COUNT = 6
		const val MAX_CONTEXT_QUERIES = 2
		const val MAX_ENRICHMENT_CANDIDATES = 12
		const val MAX_PARALLEL_ENRICHMENTS = 2
		const val NATIVE_RELATED_TIMEOUT_MS = 8_000L
		const val CONTEXT_SEARCH_TIMEOUT_MS = 8_000L
		const val DETAIL_ENRICHMENT_TIMEOUT_MS = 4_000L
		const val ENRICHMENT_BUDGET_MS = 8_000L
	}
}
