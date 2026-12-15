package org.koitharu.kotatsu.suggestions.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.util.ext.onFirst
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.domain.QuickFilterListener
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.suggestions.domain.SuggestionRepository
import org.koitharu.kotatsu.suggestions.domain.SuggestionsListQuickFilter
import javax.inject.Inject
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import kotlinx.coroutines.flow.SharedFlow

@HiltViewModel
class SuggestionsViewModel @Inject constructor(
	repository: SuggestionRepository,
	private val settings: AppSettings,
	private val mangaListMapper: MangaListMapper,
	private val quickFilter: SuggestionsListQuickFilter,
	private val suggestionsScheduler: SuggestionsWorker.Scheduler,
	mangaDataRepository: MangaDataRepository,
	@LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>,
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges), QuickFilterListener by quickFilter {

	override val listMode = settings.observeAsFlow(AppSettings.KEY_LIST_MODE_SUGGESTIONS) { suggestionsListMode }
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, settings.suggestionsListMode)

	private val filterGeneration = java.util.concurrent.atomic.AtomicLong()

	override val content: StateFlow<List<ListModel>> = combine(
		combine(
			quickFilter.appliedOptions,
			settings.observeAsFlow(AppSettings.KEY_DISABLE_NSFW) { isNsfwContentDisabled },
		) { filters, skipNsfw -> filters to skipNsfw }
			.flatMapLatest { (selected, skipNsfw) ->
				val generation = filterGeneration.incrementAndGet()
				val effective = if (skipNsfw) selected + ListFilterOption.SFW else selected
				repository.observeDiscovery(effective).map { Triple(selected, skipNsfw, generation to it) }
			},
		settings.observeAsFlow(AppSettings.KEY_SUGGESTIONS_HIDE_LIBRARY) { isSuggestionsHideLibrary },
		observeListModeWithTriggers(normalDiscovery = true),
	) { (filters, skipNsfw, projection), hideLibrary, mode ->
		val (generation, candidates) = projection
		if (candidates == null || !candidates.isCurrent) return@combine listOf(LoadingState)
		val libraryIds = candidates.rows.filter { it.inNormalLibrary }.mapTo(HashSet()) { it.manga.id }
		// Resolve eligibility/metadata before counting hidden rows. Never disclose Private-only rows.
		val eligible = mangaListMapper.toNormalDiscoveryModels(candidates.rows.map { it.manga }, mode)
		val visible = if (hideLibrary) eligible.filterNot { it.id in libraryIds } else eligible
		val hidden = eligible.size - visible.size
		val items = buildList<ListModel> {
			quickFilter.filterItem(filters, hideLibrary)?.let(::add)
			if (hidden > 0) add(ListHeader(
				textRes = R.plurals.discovery_library_hidden,
				quantity = hidden,
				buttonTextRes = R.string.show,
				payload = SHOW_LIBRARY,
				itemKey = SHOW_LIBRARY,
			))
			if (visible.isEmpty() && hidden == 0) add(EmptyState(
				icon = R.drawable.ic_empty_common,
				textPrimary = R.string.nothing_found,
				textSecondary = if (filters.isEmpty()) R.string.text_suggestion_holder else R.string.text_empty_holder_secondary_filtered,
				actionStringRes = 0,
			))
			addAll(visible)
		}
		val snapshot = DiscoveryVisibilityList(candidates.revision, items, generation, candidates.edit, hideLibrary) {
			filters == quickFilter.appliedOptions.value &&
				skipNsfw == settings.isNsfwContentDisabled &&
				hideLibrary == settings.isSuggestionsHideLibrary
		}
		if (!snapshot.visibilityValid) return@combine listOf(LoadingState)
		snapshot.takeIf { it.isCurrent }
	}.filterNotNull().onStart {
		loadingCounter.increment()
	}.onFirst {
		loadingCounter.decrement()
	}.catch {
		emit(listOf(it.toErrorState(canRetry = false)))
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState))

	override fun onRefresh() = Unit

	override fun onRetry() = Unit

	fun showLibrary() {
		settings.isSuggestionsHideLibrary = false
	}

	internal companion object {
		const val SHOW_LIBRARY = "suggestions_show_library"
	}

	val updateFailed = MutableEventFlow<Unit>()
	private var updateJob: kotlinx.coroutines.Job? = null

	fun updateSuggestions() {
		if (updateJob?.isActive == true) return
		updateJob = launchJob(Dispatchers.Default) {
			if (suggestionsScheduler.updateFailed()) updateFailed.call(Unit)
		}
	}
}
