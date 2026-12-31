package org.koitharu.kotatsu.favourites.ui.container

import android.content.Context
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.MiyorareViewPalette
import org.koitharu.kotatsu.core.ui.choiceTints
import org.koitharu.kotatsu.core.ui.miyorareViewPalette
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.RefreshMode
import org.koitharu.kotatsu.favourites.domain.DownloadScanMode
import org.koitharu.kotatsu.favourites.domain.RefreshCounts
import org.koitharu.kotatsu.favourites.ui.list.applyTransferPalette
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable

internal class CategoryRefreshUi(
	private val host: FavouritesContainerFragment,
	private val model: CategoryRefreshViewModel,
	private val space: FavouriteSpace,
) {
	private val context = host.requireContext()
	private val scope = host.viewLifecycleOwner.lifecycleScope
	private val store = RefreshChoices(context, space)
	private val palette get() = context.miyorareViewPalette(host.settings, host.visualEffectPreferences.level.value)
	private var dialog: AlertDialog? = null
	private var preparing: Job? = null
	private var observingLock: Job? = null
	private var progressVisible = false

	fun request(category: Long, setId: Long, settings: Boolean, current: () -> Boolean, select: suspend () -> Set<Long>?) {
		if (dialog != null || preparing?.isActive == true || !model.open(space)) return
		preparing = scope.launch {
			val ids = if (settings) emptySet() else runCatchingCancellable { select() }.getOrNull()
			val choice = withContext(Dispatchers.IO) { store.read() }
			if (!current() || !model.valid()) return@launch
			when {
				ids == null -> message(R.string.category_refresh_error)
				!settings && ids.isEmpty() -> message(R.string.category_refresh_empty)
				!settings && choice.skipPrompt -> model.start(ids, space, category, choice.mode, setId, choice.scanMode)
				else -> show(refreshChoiceDialog(context, palette, ids.size, choice, settings) { selected ->
					if (current() && model.valid()) {
						preparing = scope.launch {
							val saved = runCatchingCancellable { withContext(Dispatchers.IO) { store.save(selected) } }
							if (current() && model.valid()) {
								if (saved.isFailure) message(R.string.category_refresh_error)
								else if (!settings) model.start(ids, space, category, selected.mode, setId, selected.scanMode)
							}
						}
					}
				})
			}
		}
	}

	fun render(status: RefreshStatus?) {
		if (!model.valid()) {
			close()
			model.dismiss()
			return
		}
		if (status == null) return
		val counts = status.counts
		val terminal = status.terminalMessage
		if (terminal == null) {
			val text = counts.progressText(context)
			if (progressVisible && dialog != null) {
				dialog?.setMessage(text)
				return
			}
			progressVisible = true
			show(builder().setTitle(R.string.category_refresh).setMessage(text)
				.setCancelable(false).setNegativeButton(android.R.string.cancel) { _, _ -> model.cancel() }.create())
		} else {
			progressVisible = false
			val text = counts.summaryText(context)
			show(builder().setTitle(terminal).setMessage(text)
				.setPositiveButton(android.R.string.ok) { _, _ -> model.dismiss() }
				.setOnCancelListener { model.dismiss() }.create())
		}
	}

	private fun builder() = MaterialAlertDialogBuilder(context).apply { background?.mutate()?.setTint(palette.surface) }

	private fun message(res: Int) = show(builder().setMessage(res).setPositiveButton(android.R.string.ok, null).create())

	private fun show(next: AlertDialog) {
		dialog?.dismiss()
		dialog = next
		observingLock?.cancel()
		if (space == FavouriteSpace.PRIVATE) {
			next.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
			observingLock = scope.launch {
				model.watchLock()
				next.dismiss()
				model.dismiss()
			}
		}
		next.setOnDismissListener {
			if (dialog === next) {
				observingLock?.cancel()
				dialog = null
			}
		}
		next.show()
		next.applyTransferPalette(palette)
	}

	fun close() {
		preparing?.cancel()
		observingLock?.cancel()
		dialog?.dismiss()
		dialog = null
		progressVisible = false
	}
}

internal fun RefreshCounts.progressText(context: Context): String =
	if (total == 0) context.getString(R.string.download_maintenance_preparing)
	else context.getString(R.string.category_refresh_progress, if (done > 0 && percent == 0) "<1" else percent.toString(), done, total)

internal fun RefreshCounts.summaryText(context: Context): String =
	context.getString(R.string.category_refresh_summary, updated, checked, failed, skipped, remaining) +
		if (unverifiedFiles > 0) "\n" + context.getString(R.string.category_scan_unverified, unverifiedFiles) else ""

internal fun refreshChoiceDialog(
	context: Context,
	palette: MiyorareViewPalette,
	count: Int,
	choice: RefreshChoice,
	settings: Boolean,
	confirm: (RefreshChoice) -> Unit,
): AlertDialog {
	val padding = (24 * context.resources.displayMetrics.density).toInt()
	val panel = LinearLayout(context).apply {
		orientation = LinearLayout.VERTICAL
		setPadding(padding, padding / 2, padding, 0)
	}
	val estimate = TextView(context).apply { setTextColor(palette.onSurface) }
	panel.addView(estimate)
	val modes = RadioGroup(context)
	val labels = listOf(R.string.category_refresh_chapters, R.string.category_refresh_downloads, R.string.category_refresh_both)
	val tint = choiceTints(palette.primary, palette.onSurfaceVariant, palette.onSurface)
	fun option(label: Int) = RadioButton(context).apply {
			id = View.generateViewId()
			setText(label)
			setTextColor(palette.onSurface)
			buttonTintList = tint
			(background?.mutate() as? android.graphics.drawable.RippleDrawable)
				?.setColor(android.content.res.ColorStateList.valueOf(palette.surfaceContainerHigh))
			minimumHeight = padding * 2
	}
	for (mode in RefreshMode.entries) {
		val button = option(labels[mode.ordinal])
		modes.addView(button)
		if (mode == choice.mode) modes.check(button.id)
	}
	panel.addView(modes)
	val scans = RadioGroup(context)
	for (label in listOf(R.string.category_scan_fast, R.string.category_scan_balanced, R.string.category_scan_thorough)) {
		scans.addView(option(label))
	}
	scans.check(scans.getChildAt(choice.scanMode.ordinal).id)
	panel.addView(scans)
	fun selected() = RefreshMode.entries[modes.indexOfChild(modes.findViewById(modes.checkedRadioButtonId))]
	fun updateEstimate() {
		scans.visibility = if (selected().downloads) View.VISIBLE else View.GONE
		estimate.text = if (settings) context.getString(R.string.category_refresh_default) else {
			val mode = selected()
			context.getString(R.string.category_refresh_load, count, if (mode.chapters) count else 0, if (mode.downloads) count else 0)
		}
	}
	modes.setOnCheckedChangeListener { _, _ -> updateEstimate() }
	updateEstimate()
	val skip = SwitchCompat(context).apply {
		setText(R.string.category_refresh_skip)
		setTextColor(palette.onSurface)
		thumbTintList = choiceTints(palette.onPrimary, palette.onSurfaceVariant, palette.onSurface)
		trackTintList = choiceTints(palette.primary, palette.surfaceContainerHigh, palette.onSurface)
		isChecked = choice.skipPrompt
		minimumHeight = padding * 2
	}
	panel.addView(skip)
	return MaterialAlertDialogBuilder(context).apply { background?.mutate()?.setTint(palette.surface) }
		.setTitle(if (settings) R.string.category_refresh_settings else R.string.category_refresh)
		.setView(ScrollView(context).apply { addView(panel) })
		.setNegativeButton(android.R.string.cancel, null)
		.setPositiveButton(if (settings) R.string.save else R.string.category_refresh_start) { _, _ ->
			val scan = DownloadScanMode.entries[scans.indexOfChild(scans.findViewById(scans.checkedRadioButtonId))]
			confirm(RefreshChoice(selected(), skip.isChecked, scan))
		}.create()
}
