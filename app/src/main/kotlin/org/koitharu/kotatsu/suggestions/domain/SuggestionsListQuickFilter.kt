package org.koitharu.kotatsu.suggestions.domain

import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.list.ui.model.QuickFilter
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.MangaListQuickFilter
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import javax.inject.Inject

class SuggestionsListQuickFilter @Inject constructor(
	private val settings: AppSettings,
	private val suggestionRepository: SuggestionRepository,
	private val mihonExtensionManager: MihonExtensionManager,
) : MangaListQuickFilter(settings) {

	// A presentation option, not a DAO filter: the persistent Suggestions preference owns it.
	private val hideOption get() = ListFilterOption.NOT_FAVORITE

	override fun toggleFilterOption(option: ListFilterOption) {
		if (option == hideOption) settings.isSuggestionsHideLibrary = !settings.isSuggestionsHideLibrary
		else super.toggleFilterOption(option)
	}

	override fun setFilterOption(option: ListFilterOption, isApplied: Boolean) {
		if (option == hideOption) settings.isSuggestionsHideLibrary = isApplied
		else super.setFilterOption(option, isApplied)
	}

	suspend fun filterItem(selectedOptions: Set<ListFilterOption>, hideLibrary: Boolean): QuickFilter? {
		val original = super.filterItem(selectedOptions) ?: return null
		val chips = original.items.toMutableList()
		val afterStatus = chips.indexOfFirst { it.data is ListFilterOption.State } + 1
		chips.add(afterStatus, ChipsView.ChipModel(
			titleResId = R.string.search_filter_hide_library,
			icon = R.drawable.ic_heart_off,
			isChecked = hideLibrary,
			data = hideOption,
			isAlwaysCheckable = true,
		))
		return QuickFilter(chips)
	}

	override suspend fun getAvailableFilterOptions(): List<ListFilterOption> = buildList(6) {
		suggestionRepository.getTopTags(5).mapTo(this) {
			ListFilterOption.Tag(it)
		}
		if (!settings.isNsfwContentDisabled && !settings.isSuggestionsExcludeNsfw) {
			add(ListFilterOption.Macro.NSFW)
			add(ListFilterOption.SFW)
		}
		mihonExtensionManager.ensureReady()
		suggestionRepository.getTopSources(3).mapTo(this) {
			ListFilterOption.Source(it)
		}
	}
}
