package org.koitharu.kotatsu.tracker.ui.feed

import android.content.Context
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.dialog.RememberCheckListener
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.dialog.setCheckbox
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

class FeedMenuProvider(
	private val snackbarHost: View,
	private val viewModel: FeedViewModel,
	private val router: AppRouter,
) : MenuProvider {

	private val context: Context
		get() = snackbarHost.context

	override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
		menuInflater.inflate(R.menu.opt_feed, menu)
		if (viewModel.favouriteSpace == FavouriteSpace.PRIVATE) {
			menu.removeItem(R.id.action_update)
			menu.removeItem(R.id.action_tracker_debug)
		}
	}

	override fun onPrepareMenu(menu: Menu) {
		menu.findItem(R.id.action_update)?.setTitle(
			if (viewModel.isRunning.value) R.string.stop_update else R.string.update,
		)
	}

	override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
		R.id.action_update -> {
			if (viewModel.isRunning.value) {
				viewModel.stopUpdate()
			} else {
				viewModel.update()
			}
			true
		}

		R.id.action_tracker_debug -> {
			if (viewModel.favouriteSpace == FavouriteSpace.NORMAL) router.openTrackerDebug()
			true
		}

		R.id.action_clear_feed -> {
			snackbarHost.findViewTreeLifecycleOwner()?.let { owner ->
				owner.lifecycleScope.launch {
					val action = viewModel.captureAction()
					if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
					val checkListener = RememberCheckListener(true)
					buildAlertDialog(context, isCentered = true) {
						setIcon(R.drawable.ic_clear_all)
						setTitle(R.string.clear_updates_feed)
						setMessage(R.string.text_clear_updates_feed_prompt)
						setNegativeButton(android.R.string.cancel, null)
						setCheckbox(R.string.clear_new_chapters_counters, true, checkListener)
						setPositiveButton(R.string.clear) { _, _ ->
							if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
								viewModel.clearFeed(action, checkListener.isChecked)
							}
						}
					}.show()
				}
			}
			true
		}

		else -> false
	}
}
