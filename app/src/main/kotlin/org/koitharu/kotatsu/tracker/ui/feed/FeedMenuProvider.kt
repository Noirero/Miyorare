package org.koitharu.kotatsu.tracker.ui.feed

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.ImageView
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.MiyorareViewPalette
import org.koitharu.kotatsu.core.ui.choiceTints
import org.koitharu.kotatsu.core.ui.dialog.RememberCheckListener
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.dialog.setCheckbox
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.ui.list.applyTransferPalette

class FeedMenuProvider(
	private val snackbarHost: View,
	private val viewModel: FeedViewModel,
	private val router: AppRouter,
	private val palette: () -> MiyorareViewPalette,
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
					showClearFeedDialog(context, palette()) { reset ->
						if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
							viewModel.clearFeed(action, reset)
						}
					}
				}
			}
			true
		}

		else -> false
	}
}

internal fun showClearFeedDialog(context: Context, palette: MiyorareViewPalette, clear: (Boolean) -> Unit): androidx.appcompat.app.AlertDialog {
	val checkListener = RememberCheckListener(true)
	val dialog = buildAlertDialog(context, isCentered = true) {
		background?.mutate()?.setTint(palette.surface)
		setIcon(R.drawable.ic_clear_all)
		setTitle(R.string.clear_updates_feed)
		setMessage(R.string.text_clear_updates_feed_prompt)
		setNegativeButton(android.R.string.cancel, null)
		setCheckbox(R.string.clear_new_chapters_counters, true, checkListener)
		setPositiveButton(R.string.clear) { _, _ -> clear(checkListener.isChecked) }
	}
	dialog.show()
	dialog.applyTransferPalette(palette)
	dialog.findViewById<ImageView>(android.R.id.icon)?.imageTintList = ColorStateList.valueOf(palette.primary)
	dialog.findViewById<MaterialCheckBox>(R.id.checkbox)?.apply {
		setTextColor(palette.onSurface)
		buttonTintList = choiceTints(palette.primary, palette.onSurfaceVariant, palette.onSurface)
		buttonIconTintList = ColorStateList.valueOf(palette.onPrimary)
		(background?.mutate() as? RippleDrawable)?.setColor(ColorStateList.valueOf(palette.surfaceContainerHigh))
	}
	return dialog
}
