package org.koitharu.kotatsu.download.ui.list

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.activity.viewModels
import androidx.appcompat.view.ActionMode
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.work.WorkInfo
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.download.domain.DownloadObservation
import com.google.android.material.button.MaterialButtonToggleGroup
import org.koitharu.kotatsu.core.model.MangaNovelSection
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.MiyorareHeaderShapeDrawable
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.ui.list.RecyclerScrollKeeper
import org.koitharu.kotatsu.core.ui.miyorareViewPalette
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.applyMangaNovelTogglePalette
import org.koitharu.kotatsu.core.ui.util.MenuInvalidator
import org.koitharu.kotatsu.core.ui.util.ReversibleActionObserver
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.databinding.ActivityDownloadsBinding
import org.koitharu.kotatsu.download.ui.worker.DownloadPerformanceSettings
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.ui.adapter.TypedListSpacingDecoration
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import javax.inject.Inject
import kotlin.math.roundToInt

@AndroidEntryPoint
class DownloadsActivity : BaseActivity<ActivityDownloadsBinding>(), DownloadItemListener, ListSelectionController.Callback {

	@Inject lateinit var coil: ImageLoader
	@Inject lateinit var scheduler: DownloadWorker.Scheduler
	@Inject lateinit var performanceSettings: DownloadPerformanceSettings
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var visualEffectPreferences: VisualEffectPreferences

	private val viewModel by viewModels<DownloadsViewModel>()
	private lateinit var selectionController: ListSelectionController
	private var isModernDownloads = false
	private val isPrivateDownloads: Boolean
		get() = intent?.getIntExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue) == FavouriteSpace.PRIVATE.dbValue

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityDownloadsBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		isModernDownloads = settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN
		setupModernDownloadsHeader()
		val typeToggle = viewBinding.root.findViewById<MaterialButtonToggleGroup>(R.id.manga_novel_toggle)
		if (isModernDownloads) {
			miyorareViewPaletteFromPreferences()?.let(typeToggle::applyMangaNovelTogglePalette)
		}
		typeToggle.check(if (viewModel.selectedSection.value == MangaNovelSection.NOVEL) {
			R.id.button_section_novel
		} else R.id.button_section_manga)
		typeToggle.addOnButtonCheckedListener { _, checkedId, checked ->
			if (!checked) return@addOnButtonCheckedListener
			val section = if (checkedId == R.id.button_section_novel) MangaNovelSection.NOVEL
				else MangaNovelSection.MANGA
			if (section != viewModel.selectedSection.value) {
				selectionController.clear()
				viewModel.selectSection(section)
				viewBinding.recyclerView.scrollToPosition(0)
			}
		}
		val downloadsAdapter = DownloadsAdapter(this, this, isModernDownloads)
		val decoration = TypedListSpacingDecoration(this, false)
		selectionController = ListSelectionController(delegate, DownloadsSelectionDecoration(this), this, this)
		with(viewBinding.recyclerView) {
			setHasFixedSize(true)
			itemAnimator = null
			addItemDecoration(decoration)
			adapter = downloadsAdapter
			selectionController.attachToRecyclerView(this)
			RecyclerScrollKeeper(this).attach()
		}
		addMenuProvider(DownloadsMenuProvider(this, viewModel, isModernDownloads))
		viewModel.items.observe(this, downloadsAdapter)
		if (DownloadObservation.enabled) {
			viewModel.items.observe(this) { traceDownloadRows("activity_observed", it) }
		}
		if (isModernDownloads) {
			visualEffectPreferences.level.observe(this, ::applyModernDownloadsVisuals)
			viewModel.items.observe(this) { renderModernDownloadsHeader(it) }
		}
		viewModel.onActionDone.observeEvent(this, ReversibleActionObserver(viewBinding.recyclerView))
		viewModel.onRemovalDone.observeEvent(this) { result ->
			val message = buildList {
				if (result.removed == 0) {
					add(getString(R.string.downloads_remove_none))
				} else {
					val summary = if (result.deleteFiles) R.string.downloads_remove_count_with_files
					else R.string.downloads_remove_count_list
					add(getString(summary, result.removed))
				}
				if (result.active > 0) add(getString(R.string.downloads_remove_skipped_active, result.active))
				if (result.unavailable > 0) add(getString(R.string.downloads_remove_skipped_unavailable, result.unavailable))
				if (result.ambiguous > 0) add(getString(R.string.downloads_remove_unverified, result.ambiguous))
				if (result.keptShared > 0) add(getString(R.string.downloads_remove_kept_shared, result.keptShared))
				if (result.keptOutsideDestination > 0) add(getString(R.string.downloads_remove_kept_outside, result.keptOutsideDestination))
				if (result.keptNotRecorded > 0) add(getString(R.string.downloads_remove_kept_unrecorded, result.keptNotRecorded))
				if (result.missing > 0) add(getString(R.string.downloads_remove_missing_file, result.missing))
				if (result.failed > 0) add(getString(R.string.downloads_remove_failed, result.failed))
				if (result.notAttempted > 0) add(getString(R.string.downloads_remove_not_attempted, result.notAttempted))
			}.joinToString("\n")
			Snackbar.make(viewBinding.recyclerView, message, Snackbar.LENGTH_LONG).apply {
				view.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text)?.maxLines = 10
			}.show()
		}
		viewModel.onError.observeEvent(this, SnackbarErrorObserver(viewBinding.recyclerView, null))
		val menuInvalidator = MenuInvalidator(this)
		viewModel.hasActiveWorks.observe(this, menuInvalidator)
		viewModel.hasPausedWorks.observe(this, menuInvalidator)
		viewModel.hasCancellableWorks.observe(this, menuInvalidator)
	}

	private fun setupModernDownloadsHeader() {
		viewBinding.modernDownloadsSummary.isVisible = isModernDownloads
		if (!isModernDownloads) return
		viewBinding.buttonPauseAll.setOnClickListener { viewModel.pauseAll() }
		viewBinding.buttonResumeAll.setOnClickListener { viewModel.resumeAll() }
	}

	private fun applyModernDownloadsVisuals(level: VisualEffectLevel) {
		val palette = miyorareViewPalette(settings, level)
		viewBinding.root.findViewById<MaterialButtonToggleGroup>(R.id.manga_novel_toggle)
			.applyMangaNovelTogglePalette(palette)
		val density = resources.displayMetrics.density
		val cardRadius = MiyorareVisualTokens.RADIUS_SURFACE_DP * density
		val controlRadius = (MiyorareVisualTokens.RADIUS_CONTROL_DP * density).roundToInt()
		if (isPrivateDownloads) {
			viewBinding.root.setBackgroundColor(palette.background)
		} else {
			viewBinding.root.background = MiyorareHeaderShapeDrawable(palette, MiyorareHeaderShapeDrawable.Variant.APP_BACKGROUND, density)
		}
		val lightMode = ColorUtils.calculateLuminance(palette.background) >= 0.5
		val chromeSurface = if (isPrivateDownloads) palette.surface else ColorUtils.setAlphaComponent(palette.surface, if (lightMode) 204 else 218)
		viewBinding.appbar.apply { setBackgroundColor(if (isPrivateDownloads) chromeSurface else Color.TRANSPARENT); elevation = 0f }
		viewBinding.collapsingToolbarLayout.apply {
			setContentScrimColor(chromeSurface); setStatusBarScrimColor(chromeSurface)
			setCollapsedTitleTextColor(palette.onSurface); setExpandedTitleColor(palette.onSurface)
		}
		viewBinding.toolbar.apply {
			setBackgroundColor(Color.TRANSPARENT); setTitleTextColor(palette.onSurface)
			navigationIcon?.setTint(palette.onSurface); overflowIcon?.setTint(palette.onSurfaceVariant)
		}
		viewBinding.modernDownloadsSummary.apply {
			setCardBackgroundColor(if (lightMode) ColorUtils.setAlphaComponent(palette.surfaceContainer, 218) else palette.surfaceContainer)
			radius = cardRadius; cardElevation = 0f; strokeWidth = density.roundToInt().coerceAtLeast(1); strokeColor = palette.borderHighlight
		}
		viewBinding.modernDownloadsStatus.setTextColor(palette.onSurface)
		viewBinding.modernDownloadsIcon.imageTintList = ColorStateList.valueOf(palette.primary)
		viewBinding.modernDownloadsIconContainer.setCardBackgroundColor(palette.surfaceContainerHighest)
		viewBinding.modernDownloadsProgress.apply { setIndicatorColor(palette.primary); trackColor = ColorUtils.setAlphaComponent(palette.outline, 36) }
		for (button in arrayOf(viewBinding.buttonPauseAll, viewBinding.buttonResumeAll)) {
			button.backgroundTintList = ColorStateList.valueOf(palette.selectedSurface)
			button.setTextColor(palette.primary); button.iconTint = ColorStateList.valueOf(palette.primary)
			button.cornerRadius = controlRadius; button.strokeWidth = 0
		}
	}

	private fun renderModernDownloadsHeader(models: List<ListModel>) {
		if (models.any { it is LoadingState } || models.none { it is DownloadItemModel }) {
			// Nothing to summarise: the list's own empty state already says there are
			// no downloads; showing the summary card too would repeat the same sentence.
			viewBinding.modernDownloadsSummary.isVisible = false
			return
		}
		viewBinding.modernDownloadsSummary.isVisible = true
		val downloads = models.filterIsInstance<DownloadItemModel>()
		var active = 0; var paused = 0; var queued = 0; var completed = 0; var failed = 0; var cancelled = 0
		val activeItems = ArrayList<DownloadItemModel>()
		for (item in downloads) {
			when (item.workState) {
				WorkInfo.State.RUNNING -> if (item.isPaused) paused++ else { active++; activeItems += item }
				WorkInfo.State.BLOCKED, WorkInfo.State.ENQUEUED -> queued++
				WorkInfo.State.SUCCEEDED -> completed++
				WorkInfo.State.FAILED -> failed++
				WorkInfo.State.CANCELLED -> cancelled++
			}
		}
		val statusParts = ArrayList<String>(6)
		if (active > 0) statusParts += "${getString(R.string.in_progress)} $active"
		if (paused > 0) statusParts += "${getString(R.string.paused)} $paused"
		if (queued > 0) statusParts += "${getString(R.string.queued)} $queued"
		if (completed > 0) statusParts += "${getString(R.string.download_complete)} $completed"
		if (failed > 0) statusParts += "${getString(R.string.error_occurred)} $failed"
		if (cancelled > 0) statusParts += "${getString(R.string.canceled)} $cancelled"
		viewBinding.modernDownloadsStatus.text = statusParts.joinToString("  •  ").ifEmpty { getString(R.string.text_downloads_list_holder) }
		with(viewBinding.modernDownloadsProgress) {
			isVisible = activeItems.isNotEmpty()
			if (activeItems.isNotEmpty()) {
				val measurableItems = activeItems.filter { !it.isIndeterminate && it.max > 0 }
				val indeterminate = measurableItems.isEmpty(); isIndeterminate = indeterminate
				if (!indeterminate) {
					val totalMax = measurableItems.sumOf { it.max.toLong() }
					val totalProgress = measurableItems.sumOf { it.progress.coerceAtMost(it.max).toLong() }
					val percent = if (totalMax > 0L) ((totalProgress * 100L) / totalMax).toInt().coerceIn(0, 100) else 0
					max = 100; setProgressCompat(percent, true)
				}
			}
		}
		viewBinding.buttonPauseAll.isVisible = downloads.any { it.canPause }
		viewBinding.buttonResumeAll.isVisible = downloads.any { it.canResume }
		viewBinding.modernDownloadsControls.isVisible = viewBinding.buttonPauseAll.isVisible || viewBinding.buttonResumeAll.isVisible
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.recyclerView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		viewBinding.appbar.updatePadding(left = bars.left, right = bars.right, top = bars.top)
		return WindowInsetsCompat.Builder(insets).setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE).build()
	}

	override fun onItemClick(item: DownloadItemModel, view: View) {
		if (selectionController.onItemClick(item.selectionId)) return
		router.openDetails(item.manga ?: return)
	}
	override fun onItemLongClick(item: DownloadItemModel, view: View) = selectionController.onItemLongClick(view, item.selectionId)
	override fun onItemContextClick(item: DownloadItemModel, view: View) = selectionController.onItemContextClick(view, item.selectionId)
	override fun onExpandClick(item: DownloadItemModel) { if (!selectionController.onItemClick(item.selectionId)) viewModel.expandCollapse(item) }
	override fun onCancelClick(item: DownloadItemModel) = viewModel.cancel(item)
	override fun onPauseClick(item: DownloadItemModel) = viewModel.pause(item)
	override fun onResumeClick(item: DownloadItemModel) = viewModel.resume(item)
	override fun onRetryClick(item: DownloadItemModel) {
		router.askForDownloadOverMeteredNetwork(isRetry = true) { allowMetered ->
			viewModel.retry(item, allowMetered)
		}
	}

	override fun onChaptersRetryClick(item: DownloadItemModel) = viewModel.retryChapters(item)

	override fun onQueueInfoClick(item: DownloadItemModel) {
		val builder = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.download_queue_reason_title)
			.setPositiveButton(R.string.download_queue_understood, null)
		when (item.queueReason) {
			DownloadQueueReason.WAITING_FOR_WIFI -> builder
				.setMessage(R.string.download_queue_reason_wifi)
				.setNegativeButton(R.string.download_queue_open_settings) { _, _ ->
					router.openDownloadsSetting()
				}
			DownloadQueueReason.WAITING_FOR_SLOT -> builder
				.setMessage(getString(R.string.download_queue_reason_slot, performanceSettings.parallelSourceLimit))
			else -> builder.setMessage(R.string.download_queue_reason_generic)
		}
		builder.show()
	}
	override fun onSkipClick(item: DownloadItemModel) { item.workIds.forEach(scheduler::skip) }
	override fun onSkipAllClick(item: DownloadItemModel) { item.workIds.forEach(scheduler::skipAll) }
	override fun onSelectionChanged(controller: ListSelectionController, count: Int) { viewBinding.recyclerView.invalidateItemDecorations() }

	override fun onCreateActionMode(controller: ListSelectionController, menuInflater: MenuInflater, menu: Menu): Boolean {
		menuInflater.inflate(R.menu.mode_downloads, menu); return true
	}

	override fun onActionItemClicked(controller: ListSelectionController, mode: ActionMode?, item: MenuItem): Boolean = when (item.itemId) {
		R.id.action_resume -> { viewModel.resume(controller.snapshot()); mode?.finish(); true }
		R.id.action_pause -> { viewModel.pause(controller.snapshot()); mode?.finish(); true }
		R.id.action_cancel -> { viewModel.cancel(controller.snapshot()); mode?.finish(); true }
		R.id.action_remove -> { showRemovalChoices(controller.snapshot(), mode); true }
		R.id.action_select_all -> { controller.addAll(viewModel.allIds()); true }
		else -> false
	}

	private fun showRemovalChoices(selectedIds: Set<Long>, mode: ActionMode?) {
		if (selectedIds.isEmpty()) return
		val content = layoutInflater.inflate(R.layout.dialog_download_remove, null)
		val dialog = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.downloads_remove_dialog_title)
			.setView(content)
			.setNegativeButton(android.R.string.cancel, null)
			.create()
		content.findViewById<View>(R.id.downloads_remove_list_only).setOnClickListener {
			dialog.dismiss()
			viewModel.remove(selectedIds)
			mode?.finish()
		}
		content.findViewById<View>(R.id.downloads_remove_with_files).setOnClickListener {
			dialog.dismiss()
			MaterialAlertDialogBuilder(this)
				.setTitle(R.string.downloads_remove_files_confirm_title)
				.setMessage(R.string.downloads_remove_files_confirm_message)
				.setNegativeButton(android.R.string.cancel, null)
				.setPositiveButton(R.string.delete) { _, _ ->
					viewModel.remove(selectedIds, deleteFiles = true)
					mode?.finish()
				}
				.show()
		}
		dialog.show()
	}

	override fun onPrepareActionMode(controller: ListSelectionController, mode: ActionMode?, menu: Menu): Boolean {
		val snapshot = viewModel.snapshot(controller.peekCheckedIds())
		var canPause = true; var canResume = true; var canCancel = true
		for (item in snapshot) {
			canPause = canPause and item.canPause; canResume = canResume and item.canResume
			canCancel = canCancel and item.canCancel
		}
		menu.findItem(R.id.action_pause)?.isVisible = canPause
		menu.findItem(R.id.action_resume)?.isVisible = canResume
		menu.findItem(R.id.action_cancel)?.isVisible = canCancel
		menu.findItem(R.id.action_remove)?.isVisible = snapshot.isNotEmpty()
		return super.onPrepareActionMode(controller, mode, menu)
	}
}
