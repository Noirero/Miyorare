package org.koitharu.kotatsu.search.ui.suggestion

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.SearchSuggestionType
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.prefs.observeAsStateFlow
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.search.domain.MangaSearchRepository
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.ui.suggestion.model.SearchSuggestionItem
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.mihon.MihonNovelIdentitySnapshot
import org.koitharu.kotatsu.search.domain.SearchCachePolicy
import org.koitharu.kotatsu.search.domain.SearchResultCache
import javax.inject.Inject

private const val DEBOUNCE_TIMEOUT = 300L
private const val MAX_MANGA_ITEMS = 12
private const val MAX_QUERY_ITEMS = 16
private const val MAX_HINTS_ITEMS = 3
private const val MAX_AUTHORS_ITEMS = 2
private const val MAX_TAGS_ITEMS = 8
private const val MAX_SOURCES_ITEMS = 6
private const val MAX_SOURCES_TIPS_ITEMS = 2
private const val TITLE_CANDIDATE_MULTIPLIER = 4

@HiltViewModel
class SearchSuggestionViewModel @Inject constructor(
	private val repository: MangaSearchRepository,
	private val favouritesRepository: FavouritesRepository,
	private val settings: AppSettings,
	private val contentTypeStore: FavouriteContentTypeStore,
	private val sources: MangaSourcesRepository,
	private val searchCache: SearchResultCache,
) : BaseViewModel() {

	internal data class Input(val text: String = "", val generation: Long = 0)
	internal data class Visibility(
		val isolation: PrivateFavouritesIsolation.SearchRevision,
		val policy: SearchCachePolicy,
		val identity: MihonNovelIdentitySnapshot,
		val mihon: Long,
		val ln: Long,
		val kotatsu: Long,
		val tsuki: Long,
	)
	internal data class Request(
		val input: Input,
		val types: Set<SearchSuggestionType>,
		val quickFilter: Boolean,
		val favouritesOnly: Boolean,
		val isNovelScope: Boolean,
		val generation: Int,
		val visibility: Visibility,
	)
	internal class Snapshot(val request: Request, val items: List<SearchSuggestionItem>)

	private val input = MutableStateFlow(Input())
	private val invalidationTrigger = MutableStateFlow(0)

	val isIncognitoModeEnabled = settings.observeAsStateFlow(
		scope = viewModelScope + Dispatchers.Default,
		key = AppSettings.KEY_INCOGNITO_MODE,
		valueProducer = { isIncognitoModeEnabled },
	)

	val isFavouritesSearchScope: Boolean
		get() = FavouritesContainerFragment.searchScopeActive.value

	private fun captureVisibility() = Visibility(
		PrivateFavouritesIsolation.searchRevision.value, searchCache.capturePolicy(),
		MihonExtensionManager.novelIdentityState.value,
		sources.captureMihonSearchRevision(), sources.captureLnSearchRevision(),
		sources.captureKotatsuSearchRevision(), sources.captureTsukiSearchRevision(),
	)

	private val visibilityChanges = combine(
		combine(searchCache.policies, PrivateFavouritesIsolation.searchRevision,
			MihonExtensionManager.novelIdentityState) { _, _, _ -> Unit },
		sources.mihonSearchRevision, sources.lnSearchRevision,
		sources.kotatsuSearchRevision, sources.tsukiSearchRevision,
	) { _, _, _, _, _ -> captureVisibility() }

	private val modeInvalidation = combine(
		invalidationTrigger, FavouritesContainerFragment.searchScopeActive,
		contentTypeStore.selectedType(FavouriteSpace.NORMAL),
	) { generation, favouritesOnly, type -> Triple(generation, favouritesOnly, type) }

	// Debounce only the typed input. Revision guards retire old rows before the next query completes.
	internal val suggestion: Flow<Snapshot?> = combine(
		input.debounce(DEBOUNCE_TIMEOUT),
		settings.observeAsFlow(AppSettings.KEY_SEARCH_SUGGESTION_TYPES) { searchSuggestionTypes },
		settings.observeAsFlow(AppSettings.KEY_QUICK_FILTER) { isQuickFilterEnabled },
		modeInvalidation, visibilityChanges,
	) { draft, types, quickFilter, (generation, favouritesOnly, favouriteType), visibility ->
		Request(draft, types, quickFilter, favouritesOnly,
			favouriteType == FavouriteContentType.NOVEL, generation, visibility)
	}.transformLatest { request ->
		emit(null)
		if (request.visibility.policy.mutations == 0 && request.visibility.isolation.mutations == 0) {
			val snapshot = Snapshot(request, buildSearchSuggestion(request))
			if (isCurrent(snapshot)) emit(snapshot)
		}
	}.withErrorHandling().flowOn(Dispatchers.Default)

	private fun requestIsCurrent(request: Request): Boolean =
		input.value == request.input && invalidationTrigger.value == request.generation &&
			isFavouritesSearchScope == request.favouritesOnly &&
			(!request.favouritesOnly || (contentTypeStore.selectedType(FavouriteSpace.NORMAL).value ==
				FavouriteContentType.NOVEL) == request.isNovelScope) &&
			settings.searchSuggestionTypes == request.types && settings.isQuickFilterEnabled == request.quickFilter

	internal fun isCurrent(snapshot: Snapshot): Boolean = dispatchIfCurrent(snapshot) {}

	// Provider -> identity -> policy -> isolation, matching the result publication boundary.
	internal fun dispatchIfCurrent(snapshot: Snapshot, action: () -> Unit): Boolean {
		val request = snapshot.request
		if (!requestIsCurrent(request)) return false
		val visibility = request.visibility
		var accepted = false
		sources.publishIfMihonSearchRevisionCurrent(visibility.mihon) {
			sources.publishIfLnSearchRevisionCurrent(visibility.ln) {
				sources.publishIfKotatsuSearchRevisionCurrent(visibility.kotatsu) {
					sources.publishIfTsukiSearchRevisionCurrent(visibility.tsuki) {
						MihonExtensionManager.publishIfNovelIdentityCurrent(visibility.identity) {
							searchCache.publishIfCurrent(visibility.policy) {
								PrivateFavouritesIsolation.publishIfCurrent(visibility.isolation) {
									if (requestIsCurrent(request)) {
										action()
										accepted = true
									}
								}
							}
						}
					}
				}
			}
		}
		return accepted
	}

	internal suspend fun authorizeManga(snapshot: Snapshot, manga: Manga): Boolean {
		if (!isCurrent(snapshot) || snapshot.items.filterIsInstance<SearchSuggestionItem.MangaList>()
				.none { row -> row.items.any { it === manga } }) return false
		if (manga.source == LocalMangaSource &&
			repository.filterNormalSuggestionManga(listOf(manga), snapshot.request.visibility.policy.nsfwDisabled).isEmpty()) {
			return false
		}
		return isCurrent(snapshot)
	}

	fun onQueryChanged(newQuery: String) {
		input.update { if (it.text == newQuery) it else Input(newQuery, it.generation + 1) }
	}

	internal fun refresh() {
		invalidationTrigger.update { it + 1 }
	}

	fun saveQuery(query: String) {
		if (!settings.isIncognitoModeEnabled) {
			repository.saveSearchQuery(query)
			refresh()
		}
	}

	fun clearSearchHistory() {
		launchJob(Dispatchers.Default) {
			repository.clearSearchHistory()
			refresh()
		}
	}

	fun deleteQuery(query: String) {
		launchJob(Dispatchers.Default) {
			repository.deleteSearchQuery(query)
			refresh()
		}
	}

	private suspend fun buildSearchSuggestion(request: Request): List<SearchSuggestionItem> = coroutineScope {
		val query = request.input.text
		val hideNsfw = request.visibility.policy.nsfwDisabled
		if (request.favouritesOnly) {
			return@coroutineScope safe {
				if (query.isBlank()) return@safe emptyList()
				val manga = favouritesRepository.search(query.trim(), SearchKind.SIMPLE, Int.MAX_VALUE)
					.filter { it.isNovelContent == request.isNovelScope }
				mangaRows(repository.filterNormalSuggestionManga(manga, hideNsfw), showContentType = false)
			}
		}
		listOfNotNull(
			if (request.quickFilter && SearchSuggestionType.GENRES in request.types) async {
				safe {
					val tags = repository.getGlobalTagsSuggestion(query, MAX_TAGS_ITEMS, hideNsfw)
					if (tags.isEmpty()) emptyList() else listOf(SearchSuggestionItem.Tags(tags.map {
						ChipsView.ChipModel(title = it.title, data = it)
					}))
				}
			} else null,
			if (SearchSuggestionType.MANGA in request.types) async {
				safe { mangaRows(repository.getGlobalMangaSuggestion(query,
					MAX_MANGA_ITEMS * TITLE_CANDIDATE_MULTIPLIER, hideNsfw).take(MAX_MANGA_ITEMS)) }
			} else null,
			if (SearchSuggestionType.QUERIES_RECENT in request.types) async {
				safe { repository.getQuerySuggestion(query, MAX_QUERY_ITEMS).take(MAX_QUERY_ITEMS)
					.map { SearchSuggestionItem.RecentQuery(it) } }
			} else null,
			if (SearchSuggestionType.QUERIES_SUGGEST in request.types) async {
				safe { repository.getGlobalHintSuggestion(query, MAX_HINTS_ITEMS, hideNsfw)
					.map { SearchSuggestionItem.Hint(it) } }
			} else null,
			if (SearchSuggestionType.SOURCES in request.types) async {
				safe { repository.getSourcesSuggestion(query, Int.MAX_VALUE)
					.filterNot { hideNsfw && it.isNsfw() }.take(MAX_SOURCES_ITEMS)
					.map { SearchSuggestionItem.Source(it) } }
			} else null,
			if (SearchSuggestionType.RECENT_SOURCES in request.types && query.isEmpty()) async {
				safe { repository.getSourcesSuggestion(Int.MAX_VALUE)
					.filterNot { hideNsfw && it.isNsfw() }.take(MAX_SOURCES_TIPS_ITEMS)
					.map { SearchSuggestionItem.SourceTip(it) } }
			} else null,
			if (SearchSuggestionType.AUTHORS in request.types) async {
				safe { repository.getGlobalAuthorsSuggestion(query, MAX_AUTHORS_ITEMS, hideNsfw)
					.map { SearchSuggestionItem.Author(it) } }
			} else null,
		).flatMap { it.await() }
	}

	private suspend fun safe(block: suspend () -> List<SearchSuggestionItem>): List<SearchSuggestionItem> =
		runCatchingCancellable { block() }.getOrElse { listOf(SearchSuggestionItem.Text(R.string.error, null)) }

	private fun mangaRows(manga: List<Manga>, showContentType: Boolean = true): List<SearchSuggestionItem> =
		if (manga.isEmpty()) emptyList() else listOf(SearchSuggestionItem.MangaList(manga, showContentType))
}
