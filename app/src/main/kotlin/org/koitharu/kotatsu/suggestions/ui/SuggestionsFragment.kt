package org.koitharu.kotatsu.suggestions.ui

import android.os.Bundle
import org.koitharu.kotatsu.core.ui.list.fastscroll.FastScroller
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.remotelist.ui.CatalogViewport
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import org.koitharu.kotatsu.list.ui.model.ListHeader
import androidx.core.view.MenuProvider
import androidx.fragment.app.viewModels
import com.google.android.material.snackbar.Snackbar
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.databinding.FragmentListBinding
import org.koitharu.kotatsu.list.ui.MangaListFragment

class SuggestionsFragment : MangaListFragment() {

	override val viewModel by viewModels<SuggestionsViewModel>()
	override val isSwipeRefreshEnabled = false
	override val guardsDiscoveryVisibility = true

	private var viewport: CatalogViewport? = null

	internal override fun beforeDiscoveryClear(rows: DiscoveryVisibilityList) {
		viewport?.capture(rows)
	}

	internal override fun beforeDiscoveryDraw(rows: DiscoveryVisibilityList) =
		viewport?.beforeDraw(rows) ?: true

	override fun onFastScrollStart(fastScroller: FastScroller) {
		viewport?.cancel()
		super.onFastScrollStart(fastScroller)
	}

	override fun onItemClick(item: MangaListModel, view: View) {
		if (!isDiscoveryRowCurrent(item)) return
		viewport?.opening(item.id)
		super.onItemClick(item, view)
	}

	override fun onDestroyView() {
		viewport?.detach()
		viewport = null
		super.onDestroyView()
	}

	override fun onListHeaderClick(item: ListHeader, view: View) {
		if (item.payload == SuggestionsViewModel.SHOW_LIBRARY && isDiscoveryActionCurrent() && viewModel.content.value.any { it == item }) {
			viewModel.showLibrary()
		}
	}

	override fun onViewBindingCreated(binding: FragmentListBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		viewport = CatalogViewport(binding.recyclerView)
		addMenuProvider(SuggestionMenuProvider())
		viewModel.updateFailed.observeEvent(viewLifecycleOwner) {
			Snackbar.make(binding.recyclerView, R.string.suggestions_update_failed, Snackbar.LENGTH_LONG)
				.setAction(R.string.retry) { viewModel.updateSuggestions() }.show()
		}
	}

	override fun onScrolledToEnd() = Unit

	override fun onCreateActionMode(
		controller: ListSelectionController,
		menuInflater: MenuInflater,
		menu: Menu,
	): Boolean {
		menuInflater.inflate(R.menu.mode_remote, menu)
		return super.onCreateActionMode(controller, menuInflater, menu)
	}

	private inner class SuggestionMenuProvider : MenuProvider {

		override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
			menuInflater.inflate(R.menu.opt_suggestions, menu)
		}

		override fun onPrepareMenu(menu: Menu) {
			super.onPrepareMenu(menu)
			menu.findItem(R.id.action_settings_suggestions)?.isVisible =
				menu.findItem(R.id.action_settings) == null
		}

		override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
			R.id.action_update -> {
				viewModel.updateSuggestions()
				Snackbar.make(
					requireViewBinding().recyclerView,
					R.string.suggestions_updating,
					Snackbar.LENGTH_LONG,
				).show()
				true
			}

			R.id.action_settings_suggestions -> {
				router.openSuggestionsSettings()
				true
			}

			else -> false
		}
	}
}
