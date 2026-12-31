package org.koitharu.kotatsu.favourites.ui.container

import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import androidx.core.view.MenuProvider
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

class FavouritesContainerMenuProvider(
	private val router: AppRouter,
	private val favouriteSpace: FavouriteSpace,
	private val isAllFavouritesSelected: () -> Boolean,
	private val totalTitle: () -> String,
	private val onGoToTop: () -> Unit,
	private val onGoToBottom: () -> Unit,
	private val isSimilarTitleScanVisible: () -> Boolean,
	private val onScanSimilarTitles: () -> Unit,
	private val onRefresh: (settings: Boolean) -> Unit,
) : MenuProvider {

	override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
		menuInflater.inflate(R.menu.opt_favourites_container, menu)
	}

	override fun onPrepareMenu(menu: Menu) {
		val visible = isAllFavouritesSelected()
		menu.findItem(R.id.action_favourites_total)?.apply {
			isVisible = visible
			title = totalTitle()
		}
		menu.findItem(R.id.action_favourites_to_top)?.isVisible = visible
		menu.findItem(R.id.action_favourites_to_bottom)?.isVisible = visible
		menu.findItem(R.id.action_scan_similar_titles)?.isVisible = isSimilarTitleScanVisible()
		menu.findItem(R.id.action_manage)?.setTitle(
			if (favouriteSpace == FavouriteSpace.PRIVATE) R.string.edit_category else R.string.favourites_categories,
		)
	}

	override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
		when (menuItem.itemId) {
			R.id.action_category_refresh -> onRefresh(false)
			R.id.action_category_refresh_settings -> onRefresh(true)
			R.id.action_favourites_to_top -> onGoToTop()
			R.id.action_favourites_to_bottom -> onGoToBottom()
			R.id.action_manage -> router.openFavoriteCategories(favouriteSpace)
			R.id.action_scan_similar_titles -> onScanSimilarTitles()
			else -> return false
		}
		return true
	}
}
