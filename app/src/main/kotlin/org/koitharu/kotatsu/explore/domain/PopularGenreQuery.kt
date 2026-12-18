package org.koitharu.kotatsu.explore.domain

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.mihon.MihonFilterHost
import org.koitharu.kotatsu.mihon.MihonFilterMapper
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder

// A synchronous third-party parser may not return immediately after cancellation. Cancel
// its job but do not keep the screen waiting for that parser or accept its late answer.
internal suspend fun <T> pickSourceRequest(query: suspend () -> T): T = suspendCancellableCoroutine { caller ->
	val request = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) {
		caller.resumeWith(runCatching { query() })
	}
	caller.invokeOnCancellation { request.cancel() }
	request.start()
}

internal suspend fun MangaRepository.popularGenre(genre: ShowcaseGenre, offset: Int): List<Manga> {
	// Cold parsers may advertise fallback sort orders. Resolve the real catalogue first.
	if (SortOrder.POPULARITY !in resolveCatalogSortOrders()) return emptyList()
	currentCoroutineContext().ensureActive()
	val tags = if (this is MihonFilterHost && supportsDynamicFilters) {
		// The unfiltered Popular endpoint cannot carry a genre. Require a real sort control
		// in the same filter form that will carry the genre to the search endpoint.
		popularFilterTags(source, genre, loadDefaultFilterList(), loadDefaultFilterList())
	} else {
		val match = getFilterOptions().availableTags.firstOrNull { genre.matches(it.title) }
		setOfNotNull(match)
	}
	currentCoroutineContext().ensureActive()
	if (tags.isEmpty()) return emptyList()
	return getList(offset, SortOrder.POPULARITY, MangaListFilter(tags = tags))
}

private fun ShowcaseGenre.matches(text: String) = this == ShowcaseGenre.fromTag(text) ||
	text.trim().replace('-', ' ').equals(name.replace('_', ' '), ignoreCase = true)

private val popularNames = setOf("popularity", "popular", "most popular", "popularitas", "populer", "terpopuler")
private val genreNames = setOf("genre", "genres", "tags", "tag", "tema")

internal fun popularFilterTags(
	source: MangaSource,
	genre: ShowcaseGenre,
	working: FilterList,
	defaults: FilterList,
): Set<MangaTag> {
	when (val sort = MihonFilterMapper.findSortFilter(working)) {
		is MihonFilterMapper.SortRef.OfSort -> {
			val index = sort.filter.values.indexOfFirst { pickTitle(it) in popularNames }
			if (index < 0) return emptySet()
			sort.filter.state = Filter.Sort.Selection(index, false)
		}
		is MihonFilterMapper.SortRef.OfSelect -> {
			val index = sort.filter.values.indexOfFirst { pickTitle(it.toString()) in popularNames }
			if (index < 0) return emptySet()
			sort.filter.state = index
		}
		null -> return emptySet()
	}
	for (control in working) {
		if (pickTitle(control.name).trimEnd(':') !in genreNames) continue
		when (control) {
			is Filter.Group<*> -> {
				val tag = control.state.filterIsInstance<Filter<*>>().firstOrNull { genre.matches(it.name) } ?: continue
				when (tag) {
					is Filter.CheckBox -> tag.state = true
					is Filter.TriState -> tag.state = Filter.TriState.STATE_INCLUDE
					else -> continue
				}
			}
			is Filter.Select<*> -> {
				val index = control.values.indexOfFirst { genre.matches(it.toString()) }
				if (index < 0) continue
				control.state = index
			}
			else -> continue
		}
		val encoded = MihonFilterMapper.encode(working, defaults, source)
		return encoded.takeIf { tags -> tags.any { !it.key.startsWith(MihonFilterMapper.SORT_KEY_PREFIX) } }.orEmpty()
	}
	return emptySet()
}
