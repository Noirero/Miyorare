package org.koitharu.kotatsu.favourites.ui.list

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.text.InputType
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.ActionMode
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.ancestors
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.viewModels
import androidx.lifecycle.withResumed
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Size
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.core.ui.MiyorareFavouritesVisualSpec
import org.koitharu.kotatsu.core.ui.MiyorareHeaderShapeDrawable
import org.koitharu.kotatsu.core.ui.MiyorareMenuEntry
import org.koitharu.kotatsu.core.ui.MiyorarePopupPlacement
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.dialog.setChoiceHeading
import org.koitharu.kotatsu.core.ui.showMiyorareGlassMenu
import org.koitharu.kotatsu.core.ui.list.FitHeightGridLayoutManager
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.miyorareViewPalette
import org.koitharu.kotatsu.core.ui.neonGlass
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.mangaExtra
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.stableMangaCoverKey
import org.koitharu.kotatsu.core.util.ext.viewLifecycleScope
import org.koitharu.kotatsu.core.util.ext.withArgs
import org.koitharu.kotatsu.databinding.FragmentListBinding
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.favourites.domain.DOWNLOADED_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.NormalTransferDestination
import org.koitharu.kotatsu.favourites.domain.TransferResult
import org.koitharu.kotatsu.favourites.domain.PrivateTransferDestination
import org.koitharu.kotatsu.favourites.domain.TransferSessionExpired
import org.koitharu.kotatsu.favourites.domain.TransferFavouritesToPrivateUseCase
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupCoverActions
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupManageAdapter
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupManageItem
import org.koitharu.kotatsu.favourites.groups.ui.libraryGroupAD
import org.koitharu.kotatsu.favourites.groups.ui.libraryGroupGridAD
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.ui.MangaListFragment
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.adapter.configureCoverGlow
import org.koitharu.kotatsu.list.ui.model.ModernCoverContext
import org.koitharu.kotatsu.list.ui.adapter.MangaListAdapter
import org.koitharu.kotatsu.list.ui.config.ListConfigSection
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.GridMetadataChange
import androidx.core.view.doOnNextLayout
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.favourites.groups.ui.GroupScrollMemory
import org.koitharu.kotatsu.favourites.groups.ui.ScrollAnchor
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupUiModel
import org.koitharu.kotatsu.list.ui.size.DynamicItemSizeResolver
import org.koitharu.kotatsu.local.domain.DeleteLocalMangaUseCase
import org.koitharu.kotatsu.main.ui.protect.ProtectActivity
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject
import kotlin.math.roundToInt
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

internal fun AlertDialog.applyTransferPalette(palette: org.koitharu.kotatsu.core.ui.MiyorareViewPalette) {
	findViewById<android.widget.TextView>(appcompatR.id.alertTitle)?.setTextColor(palette.onSurface)
	findViewById<android.widget.TextView>(android.R.id.message)?.setTextColor(palette.onSurface)
	for (which in listOf(DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE)) {
		getButton(which)?.apply {
			setTextColor(palette.primary)
			(background as? android.graphics.drawable.RippleDrawable)?.setColor(ColorStateList.valueOf(palette.surfaceContainerHigh))
		}
	}
	listView?.apply {
		setSelector(android.graphics.drawable.ColorDrawable(palette.surfaceContainerHigh))
		addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
			for (i in 0 until childCount) {
				val label = getChildAt(i) as? android.widget.TextView ?: continue
				label.setTextColor(palette.onSurface)
				(label as? android.widget.CheckedTextView)?.checkMarkTintList = ColorStateList.valueOf(palette.primary)
			}
		}
	}
}

@AndroidEntryPoint
class FavouritesListFragment : MangaListFragment() {
	override val personalRatingSpace: FavouriteSpace?
		get() = viewModel.favouriteSpace.takeIf { space ->
			arguments?.getInt(EXTRA_FAVOURITE_SPACE, -1) == space.dbValue
		}

	@Inject lateinit var visualEffectPreferences: VisualEffectPreferences
	@Inject lateinit var transferSession: PrivateFavouritesSession
	@Inject lateinit var transferFavouritesToPrivateUseCase: TransferFavouritesToPrivateUseCase
	@Inject lateinit var deleteLocalMangaUseCase: DeleteLocalMangaUseCase

	override val viewModel by viewModels<FavouritesListViewModel>()

	override val offersContinueReadingInSelection: Boolean
		get() = viewModel.favouriteSpace == FavouriteSpace.NORMAL

	override val isSwipeRefreshEnabled get() = parentFragment is FavouritesContainerFragment

	internal suspend fun categoryRefreshIds() = viewModel.categoryRefreshIds()
	internal fun refreshBadges() = viewModel.onRefresh()

	override fun onRefresh() {
		requireViewBinding().swipeRefreshLayout.isRefreshing = false
		(parentFragment as? FavouritesContainerFragment)?.requestCategoryRefresh(this)
	}
	override val preserveGridRowAtTopPadding: Boolean
		get() = viewModel.favouriteSpace == FavouriteSpace.NORMAL &&
			settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN

	// Start loading the next adaptive chunk before a fast fling reaches the current adapter tail.
	override val paginationOffset = 0

	private val coverPrefetchSemaphore = Semaphore(2)
	private val coverPrefetchHistory = CoverPrefetchHistory(MAX_REMEMBERED_COVERS, SystemClock::elapsedRealtime)
	private var coverPrefetchJob: Job? = null
	private var pendingCoverPrefetchItems: List<ListModel>? = null
	private val coverPrefetchRunnable = Runnable {
		val recyclerView = viewBinding?.recyclerView ?: return@Runnable
		if (isResumed && workActive && recyclerView.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
			pendingCoverPrefetchItems?.let(::prefetchCovers)
		}
	}
	private var restoreScroll = false

	private fun rememberScroll() {
		if (!workActive || restoreScroll) return
		val scope = viewModel.scrollScope() ?: return
		val list = viewBinding?.recyclerView ?: return
		val layout = list.layoutManager as? LinearLayoutManager ?: return
		val first = layout.findFirstVisibleItemPosition()
		val row = layout.findViewByPosition(first) ?: return
		val offset = layout.getDecoratedTop(row) - list.paddingTop
		GroupScrollMemory.session.save(scope, ScrollAnchor(first, offset))
	}

	private fun prefetchPage(list: RecyclerView) {
		if (!workActive || list.hasPendingAdapterUpdates() || viewModel.isSimilarTitleScanActive) return
		val layout = list.layoutManager as? LinearLayoutManager ?: return
		if (restoreScroll) {
			val items = (list.adapter as? MangaListAdapter)?.items ?: return
			if (items.none { it is MangaListModel || it is LibraryGroupUiModel }) return
			val anchor = viewModel.scrollScope()?.let(GroupScrollMemory.session::read)
			val footer = items.lastOrNull()
			if (footer is LoadingFooter) return
			if (footer is ButtonFooter) {
				layout.scrollToPosition(items.lastIndex)
				return
			}
			if (anchor != null && anchor.index >= items.size && viewModel.hasNextPage) {
				viewModel.requestMoreItems()
				return
			}
			restoreScroll = false
			if (anchor != null) {
				list.post {
					if (viewBinding?.recyclerView === list) {
						layout.scrollToPositionWithOffset(anchor.index.coerceAtMost(layout.itemCount - 1), anchor.offset)
					}
				}
				return
			}
		}
		val first = layout.findFirstVisibleItemPosition()
		val last = layout.findLastVisibleItemPosition()
		val size = layout.itemCount
		val nearEdge = if (viewModel.pagingFromBottom) {
			first >= 0 && last < size && nearPageEnd(size - 1 - last, size - 1 - first, size)
		} else nearPageEnd(first, last, size)
		if (nearEdge) {
			viewModel.requestMoreItems()
		}
	}

	private val coverPrefetchScrollListener = object : RecyclerView.OnScrollListener() {
		override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
			if (workActive) updateVisibleCards(recyclerView, force = false)
			prefetchPage(recyclerView)
		}

		override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
			if (newState == RecyclerView.SCROLL_STATE_DRAGGING) pendingScrollPosition = null
			recyclerView.removeCallbacks(coverPrefetchRunnable)
			if (newState == RecyclerView.SCROLL_STATE_IDLE) {
				prefetchPage(recyclerView)
				recyclerView.postDelayed(coverPrefetchRunnable, COVER_PREFETCH_IDLE_DELAY_MS)
				if (PerformanceDiagnostics.enabled && diagnosticScrollSettles < 5) {
					diagnosticScrollSettles++
					logListGeometry("scroll_idle", recyclerView)
				}
			}
		}
	}
	private var diagnosticLayoutSamples = 0
	private var diagnosticScrollSettles = 0
	private var diagnosticContentEmissions = 0
	private val diagnosticLayoutListener = View.OnLayoutChangeListener {
		view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
		if (PerformanceDiagnostics.enabled && diagnosticLayoutSamples < 24 &&
			(right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)
		) {
			diagnosticLayoutSamples++
			logListGeometry("viewport_layout", view as RecyclerView)
		}
	}

	private fun logListGeometry(event: String, recyclerView: RecyclerView) {
		if (!PerformanceDiagnostics.enabled || viewModel.favouriteSpace != FavouriteSpace.NORMAL) return
		val pager = recyclerView.ancestors.filterIsInstance<ViewPager2>().firstOrNull()
		// ViewPager2 itself can remain full width while its internal RecyclerView or
		// FragmentStateAdapter page holder is measured narrowly. Record each layer to
		// locate the first bad measurement before changing the production layout.
		val pagerRecyclerView = pager?.getChildAt(0) as? RecyclerView
		val pageHolder = pagerRecyclerView?.findContainingItemView(recyclerView)
		val layout = recyclerView.layoutManager as? LinearLayoutManager
		val orientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) "landscape" else "portrait"
		val dimensions =
			"fragment=${System.identityHashCode(this)} orientation=$orientation " +
				"viewport_width=${recyclerView.width} viewport_height=${recyclerView.height} " +
				"pager_width=${pager?.measuredWidth ?: -1} pager_w=${pager?.width ?: -1} " +
				"inner_w=${pagerRecyclerView?.width ?: -1} " +
				"inner_m=${pagerRecyclerView?.measuredWidth ?: -1} " +
				"page_w=${pageHolder?.width ?: -1} page_m=${pageHolder?.measuredWidth ?: -1} " +
				"span=${(layout as? GridLayoutManager)?.spanCount ?: -1} " +
				"first_visible=${layout?.findFirstVisibleItemPosition() ?: -1} " +
				"scroll_y=${recyclerView.computeVerticalScrollOffset()} " +
				"adapter_count=${recyclerView.adapter?.itemCount ?: -1}"
		Log.i("FavouritesLayout", "trace=${PerformanceDiagnostics.ownerTrace(this)?.id ?: "none"} event=$event $dimensions")
		PerformanceDiagnostics.captureDiagnostic("FavouritesLayout", event, dimensions)
	}
	private var pendingScrollPosition: PendingScroll? = null
	private var modernSurfaceDecoration: ModernLibrarySurfaceDecoration? = null
	private var modernChildAttachListener: RecyclerView.OnChildAttachStateChangeListener? = null
	private var selectAllJob: Job? = null
	private var modernSelectionPopupItems: List<MenuItem> = emptyList()
	private val listWorkOwner = FavouritesListWorkOwner()
	private var workActive = false
	private var displayedVisibility: PrivateFavouritesIsolation.SearchRevision? = null
	private var visibilityGuard: android.view.ViewTreeObserver.OnPreDrawListener? = null
	private var previewKey: RecentFavouritePages.Key? = null
	private var clearPagePreview: (() -> Unit)? = null
	private var firstVisible = RecyclerView.NO_POSITION
	private var lastVisible = RecyclerView.NO_POSITION

	val categoryId
		get() = viewModel.categoryId

	val isSimilarTitleScanAvailable: Boolean
		get() = viewModel.isSimilarTitleScanAvailable
	private fun currentPageKey() = (parentFragment as? FavouritesContainerFragment)?.activePageSet
		?.let(viewModel::recentPageKey)

	override suspend fun onListChanged(list: List<ListModel>) {
		val host = parentFragment as? FavouritesContainerFragment
		val live = list as? DiscoveryVisibilityList
		if (live?.visibilityValid == false) return
		val key = currentPageKey()
		val grid = recyclerView
		if (host != null && grid != null && key != null && key.isCurrent()) {
			val preview = if (list.singleOrNull() === LoadingState) host.recentPages.read(key) else null
			if (preview != null) {
				// The snapshot is visual only until the live query commits. Retire it before
				// drawing if a transfer or a filter change overtakes the asynchronous diff.
				val accessibility = grid.importantForAccessibility
				val touchGuard = object : RecyclerView.SimpleOnItemTouchListener() {
					override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent) = true
				}
				grid.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
				grid.addOnItemTouchListener(touchGuard)
				displayedVisibility = key.visibility
				previewKey = key
				clearPagePreview = {
					grid.importantForAccessibility = accessibility
					grid.removeOnItemTouchListener(touchGuard)
					previewKey = null
					clearPagePreview = null
				}
				super.onListChanged(preview)
				return
			}
			if (live != null && live.revision == key.visibility && live.edit == key.edits) host.recentPages.save(key, list)
		}
		super.onListChanged(list)
		if (grid === recyclerView) {
			clearPagePreview?.invoke()
			displayedVisibility = live?.revision
			if (live?.visibilityValid != false && visibilityGuard != null) grid?.visibility = View.VISIBLE
		}
	}

	override fun onViewBindingCreated(binding: FragmentListBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		if (viewModel.favouriteSpace == FavouriteSpace.NORMAL && categoryId >= NO_ID) {
			val grid = binding.recyclerView
			grid.itemAnimator = null // Disappearing holders must not outlive their visibility proof.
			visibilityGuard = android.view.ViewTreeObserver.OnPreDrawListener {
				val revision = displayedVisibility
				val preview = previewKey
				if ((revision != null && revision != PrivateFavouritesIsolation.searchRevision.value) ||
					(preview != null && (!preview.isCurrent() || preview != currentPageKey()))) {
					if (grid.visibility == View.VISIBLE) {
						grid.visibility = View.INVISIBLE
						clearListSelection()
					}
				}
				true
			}.also(grid.viewTreeObserver::addOnPreDrawListener)
		}
		restoreScroll = savedInstanceState == null && viewModel.scrollScope()?.let(GroupScrollMemory.session::read) != null
		binding.recyclerView.isVP2BugWorkaroundEnabled = true
		(parentFragment as? FavouritesContainerFragment)?.bindCategoryPull(binding)
		binding.recyclerView.addOnScrollListener(coverPrefetchScrollListener)
		binding.recyclerView.addOnLayoutChangeListener(diagnosticLayoutListener)
		logListGeometry("view_created", binding.recyclerView)
		if (viewModel.isContextSearchExpired) {
			modernChildAttachListener = object : RecyclerView.OnChildAttachStateChangeListener {
				override fun onChildViewAttachedToWindow(view: View) {
					if (view.id != R.id.empty_view) return
					val palette = view.context.miyorareViewPalette(settings, visualEffectPreferences.level.value)
					view.setBackgroundColor(palette.surface)
					view.findViewById<android.widget.TextView>(R.id.textPrimary).setTextColor(palette.onSurface)
					view.findViewById<MaterialButton>(R.id.button_retry).apply {
						backgroundTintList = ColorStateList.valueOf(palette.primary)
						setTextColor(palette.onPrimary)
					}
				}

				override fun onChildViewDetachedFromWindow(view: View) = Unit
			}.also(binding.recyclerView::addOnChildAttachStateChangeListener)
			return
		}
		if (settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN) {
			if (viewModel.favouriteSpace == FavouriteSpace.NORMAL) {
				binding.recyclerView.adapter?.registerAdapterDataObserver(GridMetadataObserver(binding.recyclerView))
			}
			modernSurfaceDecoration = ModernLibrarySurfaceDecoration().also { decoration ->
				binding.recyclerView.addItemDecoration(decoration, 0)
			}
			modernChildAttachListener = object : RecyclerView.OnChildAttachStateChangeListener {
				override fun onChildViewAttachedToWindow(view: View) = compactModernEmptyState(view)

				override fun onChildViewDetachedFromWindow(view: View) = Unit
			}.also(binding.recyclerView::addOnChildAttachStateChangeListener)
			visualEffectPreferences.level.observe(viewLifecycleOwner) { level ->
				applyModernLibraryVisuals(binding, level)
			}
		}
		viewModel.gridScale.observe(viewLifecycleOwner) {
			val adapter = binding.recyclerView.adapter ?: return@observe
			if (adapter.itemCount > 0) {
				// Mark the full adapter range changed so attached, cached, and recycled holders cannot
				// retain geometry from the previous Custom cover size. RecyclerView only rebinds
				// holders as needed; this also fixes off-screen stale cards after returning to a preset.
				adapter.notifyItemRangeChanged(0, adapter.itemCount)
			}
		}
		viewModel.selectionContextChanges.drop(1).observe(viewLifecycleOwner) {
			pendingScrollPosition = null
			selectAllJob?.cancel()
			clearListSelection()
		}
		viewModel.content.observe(viewLifecycleOwner) { items ->
			if (PerformanceDiagnostics.enabled) {
				diagnosticContentEmissions++
				if (diagnosticContentEmissions <= 3 || diagnosticContentEmissions % 20 == 0) {
					logListGeometry("content_emit_$diagnosticContentEmissions", binding.recyclerView)
				}
			}
			scheduleCoverPrefetch(items)
		}
	}

	override fun onDestroyView() {
		clearPagePreview?.invoke()
		visibilityGuard?.let { guard ->
			recyclerView?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(guard)
		}
		visibilityGuard = null
		displayedVisibility = null
		pendingScrollPosition = null
		pendingTransfer = null
		privateChooser?.dismiss()
		listWorkOwner.onDestroyView()
		updateWorkActivity()
		viewBinding?.recyclerView?.let { recyclerView ->
			logListGeometry("view_destroyed", recyclerView)
			recyclerView.removeCallbacks(coverPrefetchRunnable)
			recyclerView.removeOnScrollListener(coverPrefetchScrollListener)
			recyclerView.removeOnLayoutChangeListener(diagnosticLayoutListener)
			modernChildAttachListener?.let(recyclerView::removeOnChildAttachStateChangeListener)
			modernSurfaceDecoration?.let(recyclerView::removeItemDecoration)
		}
		coverPrefetchJob?.cancel()
		coverPrefetchJob = null
		pendingCoverPrefetchItems = null
		modernChildAttachListener = null
		modernSurfaceDecoration = null
		super.onDestroyView()
	}

	override fun onStart() {
		super.onStart()
		listWorkOwner.onStart()
		updateWorkActivity()
	}

	override fun onStop() {
		privateChooser?.dismiss()
		chooserLoad?.cancel()
		listWorkOwner.onStop()
		updateWorkActivity()
		super.onStop()
	}

	override fun onHiddenChanged(hidden: Boolean) {
		super.onHiddenChanged(hidden)
		updateWorkActivity()
	}

	internal val isListWorkActive: Boolean
		get() {
			// ViewPager2 pages inherit isHidden from their parent, even during a view-only preview.
			// Standalone Favorites lists keep their existing lifecycle and hidden checks.
			val container = parentFragment as? FavouritesContainerFragment
			if (view == null || (container != null && !container.isPageExposed(categoryId))) return false
			return listWorkOwner.isActive(
				hasView = view != null,
				hidden = isHidden,
				containerActive = container?.isListWorkActive,
				previewVisible = container?.let { it.isTabPreviewVisible && it.isListWorkActive } == true,
			)
		}

	internal fun updateWorkActivity() {
		val recycler = viewBinding?.recyclerView ?: return
		val active = isListWorkActive
		if (active == workActive) return
		if (!active && viewModel.favouriteSpace == FavouriteSpace.NORMAL) rememberScroll()
		workActive = active
		if (active) {
			updateVisibleCards(recycler)
			recycler.post { if (viewBinding?.recyclerView === recycler) prefetchPage(recycler) }
		} else {
			recycler.removeCallbacks(coverPrefetchRunnable)
			coverPrefetchJob?.cancel()
			coverPrefetchJob = null
		}
		viewModel.setWorkActive(active)
	}

	private fun updateVisibleCards(recycler: RecyclerView, force: Boolean = true) {
		val layout = recycler.layoutManager as? LinearLayoutManager ?: return
		val first = layout.findFirstVisibleItemPosition()
		val last = layout.findLastVisibleItemPosition()
		if (!force && firstVisible == first && lastVisible == last) return
		val items = (recycler.adapter as? MangaListAdapter)?.items ?: return
		firstVisible = first
		lastVisible = last
		val ids = if (first < 0 || last < first) emptyList() else (first..last).mapNotNull {
			(items.getOrNull(it) as? MangaListModel)?.manga?.id
		}
		viewModel.updateVisibleCards(ids)
	}

	override fun onResume() {
		super.onResume()
		listWorkOwner.onResume()
		updateWorkActivity()
		scheduleCoverPrefetch(viewModel.content.value)
	}

	override fun onPause() {
		rememberScroll()
		selectAllJob?.cancel()
		listWorkOwner.onPause()
		updateWorkActivity()
		super.onPause()
	}

	private fun compactModernEmptyState(view: View) {
		if (view.id != R.id.empty_view) return
		val icon = view.findViewById<View>(R.id.icon) ?: return
		val size = (MODERN_EMPTY_STATE_ICON_DP * view.resources.displayMetrics.density).toInt()
		val params = icon.layoutParams ?: return
		if (params.width == size && params.height == size) return
		params.width = size
		params.height = size
		icon.layoutParams = params
	}

	private fun applyModernLibraryVisuals(binding: FragmentListBinding, level: VisualEffectLevel) {
		val context = binding.root.context
		if (viewModel.favouriteSpace == FavouriteSpace.PRIVATE) {
			// Private Favourites is intentionally frozen at the pre-reskin presentation.
			val surface = context.getThemeColor(materialR.attr.colorSurface, Color.TRANSPARENT)
			val primary = context.getThemeColor(appcompatR.attr.colorPrimary, surface)
			val tertiary = context.getThemeColor(materialR.attr.colorTertiary, primary)
			val (topFraction, bottomFraction) = when (level) {
				VisualEffectLevel.LIGHT -> 0.015f to 0f
				VisualEffectLevel.BALANCED -> 0.055f to 0.035f
				VisualEffectLevel.FULL -> 0.095f to 0.065f
			}
			binding.root.background = GradientDrawable(
				GradientDrawable.Orientation.TOP_BOTTOM,
				intArrayOf(
					ColorUtils.blendARGB(surface, primary, topFraction),
					ColorUtils.blendARGB(surface, tertiary, bottomFraction),
					surface,
				),
			)
			modernSurfaceDecoration?.update(level, surface, primary, tertiary)
			binding.recyclerView.invalidateItemDecorations()
			return
		}

		val palette = context.miyorareViewPalette(settings, level)
		val sharedNormalBackdrop = activity?.findViewById<View>(R.id.app_background) != null
		if (sharedNormalBackdrop) {
			// MainActivity owns the sharp Normal-Favourites wallpaper once, behind both AppBar and list.
			// Keeping this root transparent avoids a second independently clipped/scaled bitmap owner.
			binding.root.setBackgroundColor(Color.TRANSPARENT)
		} else {
			// Standalone Normal Favourites keeps the established local renderer as a compatibility fallback.
			binding.root.background = MiyorareHeaderShapeDrawable(
				palette = palette,
				variant = MiyorareHeaderShapeDrawable.Variant.FAVOURITES_BODY,
				density = resources.displayMetrics.density,
				extendFavouritesArtwork = true,
			)
		}
		applyNormalFavouritesGridPadding(binding)
		binding.recyclerView.clipToPadding = false
		binding.recyclerView.setBackgroundColor(Color.TRANSPARENT)
		modernSurfaceDecoration?.updateNormal(level, palette, settings.miyorareFavouritesCardBorderStyle)
		binding.recyclerView.invalidateItemDecorations()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val consumed = super.onApplyWindowInsets(v, insets)
		if (
			settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN &&
			viewModel.favouriteSpace == FavouriteSpace.NORMAL
		) {
			viewBinding?.let(::applyNormalFavouritesGridPadding)
		}
		return consumed
	}

	private fun applyNormalFavouritesGridPadding(binding: FragmentListBinding) {
		val recyclerView = binding.recyclerView
		val horizontalGridPadding =
			(MiyorareFavouritesVisualSpec.GRID_RECYCLER_HORIZONTAL_PADDING_DP * resources.displayMetrics.density)
				.roundToInt()
		val bars = ViewCompat.getRootWindowInsets(recyclerView)
			?.getInsets(WindowInsetsCompat.Type.systemBars())
		recyclerView.setPadding(
			horizontalGridPadding + (bars?.left ?: 0),
			recyclerView.paddingTop,
			horizontalGridPadding + (bars?.right ?: 0),
			recyclerView.paddingBottom,
		)
	}

	private fun scheduleCoverPrefetch(items: List<ListModel>) {
		pendingCoverPrefetchItems = items
		val recyclerView = viewBinding?.recyclerView ?: return
		recyclerView.removeCallbacks(coverPrefetchRunnable)
		if (isResumed && workActive && recyclerView.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
			recyclerView.postDelayed(coverPrefetchRunnable, COVER_PREFETCH_IDLE_DELAY_MS)
		}
	}

	private fun prefetchCovers(items: List<ListModel>) {
		if (!isResumed) return
		val recyclerView = viewBinding?.recyclerView ?: return
		val columns = (recyclerView.layoutManager as? GridLayoutManager)?.spanCount
			?: viewModel.gridColumns.value ?: 2
		// Include only the list viewport, not the navigation rail / full display width.
		val availableWidth = (recyclerView.width - recyclerView.paddingStart - recyclerView.paddingEnd)
			.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
		val width = (availableWidth / columns.coerceAtLeast(1)).coerceAtLeast(120)
		val firstVisible = (recyclerView.layoutManager as? LinearLayoutManager)
			?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
		val adapterSnapshot = (recyclerView.adapter as? MangaListAdapter)?.items
		val start = preferredCoverPrefetchStart(firstVisible, adapterSnapshot, items)
		val referenceCardSizing =
			settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN &&
				viewModel.favouriteSpace == FavouriteSpace.NORMAL
		val size = Size(
			width,
			if (referenceCardSizing) {
				(width / MiyorareFavouritesVisualSpec.MANGA_CARD_ASPECT_RATIO).roundToInt()
			} else {
				width * 18 / 13
			},
		)
		val candidates = items.drop(start).filterIsInstance<MangaListModel>()
			.take(COVER_PREFETCH_BATCH)
			.mapNotNull { item ->
				val coverUrl = item.coverUrl ?: return@mapNotNull null
				CoverPrefetchCandidate(item, coverUrl, "${item.id}:$coverUrl")
			}

		// Keep only the viewport-local batch queued. A semaphore alone limits active requests but leaves
		// older off-screen pagination batches suspended behind it, which can accumulate stale jobs
		// during a fast scroll through a large library.
		coverPrefetchJob?.cancel()
		coverPrefetchJob = viewLifecycleScope.launch {
			coroutineScope {
				for (candidate in candidates) {
					launch {
						coverPrefetchSemaphore.withPermit {
							coverPrefetchHistory.attempt(candidate.key) {
								val request = ImageRequest.Builder(requireContext())
									.data(candidate.coverUrl)
									.size(size)
									.mangaExtra(candidate.item.manga)
									.stableMangaCoverKey(candidate.item.manga, candidate.coverUrl)
									.build()
								runCatchingCancellable { coil.execute(request) }.getOrNull() is SuccessResult
							}
						}
					}
				}
			}
		}
	}

	override fun onCreateAdapter(): MangaListAdapter {
		val sizeResolver = DynamicItemSizeResolver(resources, viewLifecycleOwner, settings, adjustWidth = false)
		val covers = LibraryGroupCoverActions(
			style = settings.miyorareDesignStyle,
			space = viewModel.favouriteSpace,
			selecting = { selectedItemsIds.isNotEmpty() },
			openMember = { mangaId -> router.openDetails(mangaId, ratingSpace = personalRatingSpace) },
		)
		return MangaListAdapter(
			listener = this,
			coverContext = ModernCoverContext.COLLECTION,
			sizeResolver = sizeResolver,
			titleTapToRead = settings.isTitleTapToReadEnabled,
			onTipClose = { viewModel.dismissScalingTip() },
			gridVisualScaleProvider = { viewModel.gridScale.value },
			normalFavouritesCardBorder = viewModel.favouriteSpace == FavouriteSpace.NORMAL,
			favouritesSpace = viewModel.favouriteSpace,
		).apply {
			// Sorting and pinning can replace the visible IDs without moving either endpoint.
			addListListener { _, rows ->
				val recycler = viewBinding?.recyclerView
				if (workActive && recycler != null && recycler.adapter === this) {
					// Wait for the adapter commit, including any automatic expansion of a short group page.
					val target = pendingScrollPosition
					if (target != null && rows.isNotEmpty() && rows.last() !is LoadingFooter && rows == viewModel.content.value) {
						pendingScrollPosition = null
						recycler.scrollToPosition(if (target == PendingScroll.BOTTOM) rows.lastIndex else 0)
					}
					updateVisibleCards(recycler)
					recycler.doOnNextLayout {
						if (viewBinding?.recyclerView === recycler) prefetchPage(recycler)
					}
				}
			}
			addDelegate(
				ListItemType.LIBRARY_GROUP,
				libraryGroupAD(::onLibraryGroupManage, ::onLibraryGroupLongClick, covers),
			)
			addDelegate(
				ListItemType.LIBRARY_GROUP_GRID,
				libraryGroupGridAD(sizeResolver, ::onLibraryGroupManage, ::onLibraryGroupLongClick, covers),
			)
		}
	}

	private fun onLibraryGroupManage(group: LibraryGroup, @Suppress("UNUSED_PARAMETER") view: View) {
		showLibraryGroupOverview(group.id)
	}

	private fun onLibraryGroupLongClick(group: LibraryGroup, @Suppress("UNUSED_PARAMETER") view: View): Boolean {
		showLibraryGroupActions(group)
		return true
	}

	override fun onScrolledToEnd() {
		viewBinding?.recyclerView?.let(::prefetchPage)
	}

	override fun onFooterButtonClick(item: ButtonFooter) {
		if (!viewModel.isSimilarTitleScanActive) viewModel.retryPage(item)
	}

	override fun onEmptyActionClick(item: EmptyState) {
		if (viewModel.isContextSearchExpired) {
			if (item in viewModel.content.value) requireActivity().finish()
		} else {
			viewModel.onEmptyActionClick(item)
		}
	}

	override fun onListHeaderClick(item: ListHeader, view: View) {
		if (item.payload === SimilarTitleScanHeaderPayload) {
			viewModel.exitSimilarTitleScanMode()
			viewBinding?.recyclerView?.scrollToPosition(0)
		} else {
			super.onListHeaderClick(item, view)
		}
	}

	override fun onFilterClick(view: View?) {
		router.showListSortSheet(ListConfigSection.Favorites(categoryId, viewModel.favouriteSpace))
	}

	fun showSimilarTitleScanner() {
		if (!viewModel.isSimilarTitleScanAvailable || !isAdded) return
		val progress = MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.library_scan_similar_titles)
			.setMessage(R.string.library_scan_scanning)
			.setCancelable(false)
			.create()
		progress.show()
		viewLifecycleScope.launch {
			val result = runCatchingCancellable { viewModel.enterSimilarTitleScanMode() }
			if (progress.isShowing) progress.dismiss()
			if (!isAdded) return@launch
			result.onSuccess {
				viewBinding?.recyclerView?.post {
					viewBinding?.recyclerView?.scrollToPosition(0)
				}
			}.onFailure { error ->
				Toast.makeText(
					requireContext(),
					error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.library_scan_error),
					Toast.LENGTH_LONG,
				).show()
			}
		}
	}

	fun scrollToTop() {
		restoreScroll = false
		if (viewModel.requestTopPage()) {
			pendingScrollPosition = PendingScroll.TOP
		}
		// As with Bottom, identical rows produce no adapter commit to finish the jump.
		(viewBinding?.recyclerView?.layoutManager as? LinearLayoutManager)
			?.scrollToPositionWithOffset(0, 0)
	}

	fun scrollToBottom() {
		restoreScroll = false
		if (viewModel.requestBottomPage()) {
			pendingScrollPosition = PendingScroll.BOTTOM
		}
		// A short list may be identical in both directions and never issue a diff.
		val recyclerView = viewBinding?.recyclerView ?: return
		val last = (recyclerView.adapter?.itemCount ?: 0) - 1
		if (last >= 0) recyclerView.scrollToPosition(last)
	}

	override fun onCreateActionMode(
		controller: ListSelectionController,
		menuInflater: MenuInflater,
		menu: Menu
	): Boolean {
		menuInflater.inflate(R.menu.mode_favourites, menu)
		if (
			settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN &&
			viewModel.favouriteSpace == FavouriteSpace.NORMAL
		) {
			menu.add(Menu.NONE, MODERN_SELECTION_MORE_ID, MODERN_SELECTION_MORE_ORDER, R.string.more).apply {
				setIcon(R.drawable.ic_more_vert)
				setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
			}
		}
		return super.onCreateActionMode(controller, menuInflater, menu)
	}

	override fun onPrepareActionMode(controller: ListSelectionController, mode: ActionMode?, menu: Menu): Boolean {
		val useModernPopup =
			settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN &&
				viewModel.favouriteSpace == FavouriteSpace.NORMAL
		if (useModernPopup) {
			for (index in 0 until menu.size()) {
				val item = menu.getItem(index)
				if (item.itemId != MODERN_SELECTION_MORE_ID) item.isVisible = true
			}
		}
		val pinned = viewModel.pinnedIds.value
		val ids = selectedItemsIds
		menu.findItem(R.id.action_pin)?.isVisible = ids.isNotEmpty() && ids.none { it in pinned }
		menu.findItem(R.id.action_unpin)?.isVisible = ids.isNotEmpty() && ids.all { it in pinned }
		val groupItems = selectedItems
		menu.findItem(R.id.action_group)?.isVisible =
			viewModel.isLibraryGroupingAvailable &&
				groupItems.isNotEmpty() &&
				groupItems.none { it.source.isNovelSource } &&
				(ids.size >= 2 || viewModel.hasLibraryGroups)
		menu.findItem(R.id.action_move_private)?.isVisible =
			viewModel.favouriteSpace == FavouriteSpace.NORMAL &&
				categoryId != DOWNLOADED_FAVOURITES_CATEGORY_ID &&
				ids.isNotEmpty()
		menu.findItem(R.id.action_move_normal)?.isVisible =
			viewModel.favouriteSpace == FavouriteSpace.PRIVATE && ids.isNotEmpty()
		// Downloaded is a virtual file-backed shelf and may contain titles that were never favourited.
		// Category membership is managed through action_favourite; a generic remove action would be a
		// misleading no-op for those downloaded-only items.
		menu.findItem(R.id.action_remove)?.isVisible = categoryId != DOWNLOADED_FAVOURITES_CATEGORY_ID
		val prepared = super.onPrepareActionMode(controller, mode, menu)
		if (useModernPopup) {
			modernSelectionPopupItems = buildList {
				for (index in 0 until menu.size()) {
					val item = menu.getItem(index)
					if (item.itemId != MODERN_SELECTION_MORE_ID && item.isVisible) add(item)
				}
			}
			modernSelectionPopupItems.forEach { it.isVisible = false }
			menu.findItem(MODERN_SELECTION_MORE_ID)?.isVisible = modernSelectionPopupItems.isNotEmpty()
		}
		return prepared
	}

	override fun onActionItemClicked(controller: ListSelectionController, mode: ActionMode?, item: MenuItem): Boolean {
		if (item.itemId == MODERN_SELECTION_MORE_ID) {
			val entries = modernSelectionPopupItems.map { menuItem ->
				MiyorareMenuEntry(
					title = menuItem.title ?: "",
					icon = menuItem.icon,
					enabled = menuItem.isEnabled,
					checkable = menuItem.isCheckable,
					checked = menuItem.isChecked,
					onClick = { onActionItemClicked(controller, mode, menuItem) },
				)
			}
			requireView().showMiyorareGlassMenu(entries, MiyorarePopupPlacement.TOP_END)
			return true
		}
		return when (item.itemId) {
			R.id.action_select_all -> {
				selectAllJob?.cancel()
				selectAllJob = viewLifecycleScope.launch {
					val ids = runCatchingCancellable { viewModel.getAllSelectableIds() }
						.getOrElse {
							Toast.makeText(requireContext(), R.string.favourites_selection_unavailable, Toast.LENGTH_SHORT).show()
							return@launch
						} ?: return@launch
					if (isResumed && !isHidden) {
						controller.replaceAll(ids)
					} else if (isAdded) {
						Toast.makeText(requireContext(), R.string.favourites_selection_unavailable, Toast.LENGTH_SHORT).show()
					}
				}
				true
			}

			R.id.action_pin -> {
				viewModel.setPinned(selectedItemsIds, true)
				mode?.finish()
				true
			}

			R.id.action_unpin -> {
				viewModel.setPinned(selectedItemsIds, false)
				mode?.finish()
				true
			}

			R.id.action_group -> {
				showLibraryGroupActionDialog(selectedItemsIds.toList(), mode)
				true
			}

			R.id.action_move_private -> {
				showMoveToPrivateDialog(selectedItemsIds.toSet(), mode)
				true
			}

			R.id.action_move_normal -> {
				showMoveToNormalDialog(selectedItemsIds.toSet(), mode)
				true
			}

			R.id.action_remove -> {
				showRemoveMangaDialog(selectedItemsIds.toSet(), mode)
				true
			}

			R.id.action_mark_current -> {
				withSelectedManga { items ->
					MaterialAlertDialogBuilder(requireContext())
						.setTitle(item.title)
						.setMessage(R.string.mark_as_completed_prompt)
						.setNegativeButton(android.R.string.cancel, null)
						.setPositiveButton(android.R.string.ok) { _, _ ->
							viewModel.markAsRead(items)
							mode?.finish()
						}.show()
				}
				true
			}

			else -> super.onActionItemClicked(controller, mode, item)
		}
	}

	override fun onDestroyActionMode(controller: ListSelectionController, mode: ActionMode) {
		selectAllJob?.cancel()
		super.onDestroyActionMode(controller, mode)
	}

	override fun onMangaSelectionAction(actionId: Int, mode: ActionMode?): Boolean {
		withSelectedManga { items -> performMangaSelectionAction(actionId, mode, items) }
		return true
	}

	private fun withSelectedManga(action: (Set<Manga>) -> Unit) {
		val ids = selectedItemsIds
		if (ids.isEmpty()) return
		val loaded = selectedItems
		if (loaded.size == ids.size) {
			action(loaded)
			return
		}
		viewLifecycleScope.launch {
			val result = runCatchingCancellable { viewModel.resolveSelectedManga(ids, loaded) }
			if (!isResumed || isHidden || selectedItemsIds != ids) {
				// The guard still drops the stale action, but the user must be told their tap did
				// not take effect instead of the action vanishing without a trace.
				if (isAdded) {
					Toast.makeText(requireContext(), R.string.favourites_selection_unavailable, Toast.LENGTH_SHORT).show()
				}
				return@launch
			}
			val items = result.getOrNull()
			if (items == null) {
				Toast.makeText(requireContext(), R.string.favourites_selection_unavailable, Toast.LENGTH_SHORT).show()
			} else {
				action(items)
			}
		}
	}

	private fun showMoveToPrivateDialog(ids: Set<Long>, mode: ActionMode?) {
		if (ids.isEmpty()) return
		transferDialog()
			.setTitle(R.string.private_transfer_title)
			.setMessage(R.string.private_transfer_storage_note)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string._continue) { _, _ ->
				showPrivateTransferDestinationDialog(ids, mode)
			}
			.showWithPalette()
	}

	private fun showPrivateTransferDestinationDialog(ids: Set<Long>, mode: ActionMode?) {
		transferDialog()
			.setTitle(R.string.private_transfer_title)
			.setItems(
				arrayOf(
					getString(R.string.private_transfer_preserve_categories),
					getString(R.string.private_transfer_choose_categories),
				),
			) { _, which ->
				requestTransferAccess {
					if (which == 0) {
						mode?.finish()
						startPrivateTransfer(ids, PrivateTransferDestination.PreserveCategories)
					} else showPrivateCategoryChooser(ids, mode)
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.showWithPalette()
	}

	private var pendingTransfer: (() -> Unit)? = null
	private var privateChooser: AlertDialog? = null
	private var chooserLoad: Job? = null
	private val unlockTransfer = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
		val pending = pendingTransfer
		pendingTransfer = null
		if (pending != null && result.resultCode == Activity.RESULT_OK) {
			viewLifecycleScope.launch {
				viewLifecycleOwner.lifecycle.withResumed {
					if (transferSession.Access().isValid()) pending()
				}
			}
		}
	}

	private fun requestTransferAccess(action: () -> Unit) {
		if (transferSession.Access().isValid()) return action()
		pendingTransfer = action
		unlockTransfer.launch(
			Intent(requireContext(), ProtectActivity::class.java)
				.putExtra(ProtectActivity.EXTRA_PRIVATE_FAVOURITES, true)
				.putExtra(ProtectActivity.EXTRA_OPEN_PRIVATE_ON_SUCCESS, false),
		)
	}

	private fun showPrivateCategoryChooser(ids: Set<Long>, mode: ActionMode?) {
		val access = transferSession.Access()
		chooserLoad?.cancel()
		chooserLoad = viewLifecycleScope.launch {
			if (!viewLifecycleOwner.lifecycle.withResumed { access.isValid() }) return@launch
			val categoriesResult = runCatchingCancellable { transferFavouritesToPrivateUseCase.getPrivateCategories(viewModel.transferType) }
			if (!isResumed || !access.isValid()) return@launch
			val categories = categoriesResult.getOrElse {
				showPrivateOperationError(it, R.string.private_transfer_error)
				return@launch
			}
			if (categories.isEmpty()) {
				Toast.makeText(requireContext(), R.string.private_transfer_no_private_categories, Toast.LENGTH_LONG).show()
				return@launch
			}
			val selected = BooleanArray(categories.size)
			val dialog = transferDialog()
				.setTitle(R.string.private_transfer_choose_category_title)
				.setMultiChoiceItems(categories.map { it.title }.toTypedArray(), selected) { _, which, checked ->
					selected[which] = checked
				}
				.setNegativeButton(android.R.string.cancel, null)
				.setPositiveButton(android.R.string.ok) { _, _ ->
					val targetIds = categories.mapIndexedNotNullTo(LinkedHashSet()) { index, category ->
						category.id.takeIf { selected[index] }
					}
					if (!isResumed || !access.isValid()) return@setPositiveButton
					if (targetIds.isEmpty()) {
						Toast.makeText(requireContext(), R.string.private_transfer_select_category, Toast.LENGTH_SHORT).show()
					} else {
						mode?.finish()
						startPrivateTransfer(ids, PrivateTransferDestination.PrivateCategories(targetIds, categories))
					}
				}
				.create()
			showTransferDialog(dialog, access)
		}
	}

	private fun transferPalette() = requireContext().miyorareViewPalette(settings, visualEffectPreferences.level.value)

	private fun transferDialog() = MaterialAlertDialogBuilder(requireContext()).apply {
		background?.mutate()?.setTint(transferPalette().surface)
	}

	private fun AlertDialog.Builder.showWithPalette() = create().also {
		it.show()
		it.applyTransferPalette(transferPalette())
	}

	private fun showTransferDialog(dialog: AlertDialog, access: PrivateFavouritesSession.Access) {
		if (!isResumed || !access.isValid()) return
		dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
		privateChooser = dialog
		val lockWatch = viewLifecycleScope.launch {
			access.awaitRevocation()
			dialog.dismiss()
		}
		dialog.setOnDismissListener {
			lockWatch.cancel()
			if (privateChooser === dialog) privateChooser = null
		}
		dialog.show()
		dialog.applyTransferPalette(transferPalette())
	}

	private fun startPrivateTransfer(ids: Set<Long>, destination: PrivateTransferDestination) {
		val access = transferSession.Access()
		val progressDialog = transferDialog()
			.setTitle(R.string.private_transfer_title)
			.setMessage(getString(R.string.private_transfer_preparing, ids.size))
			.setCancelable(false)
			.create()
		showTransferDialog(progressDialog, access)
		viewLifecycleScope.launch {
			val result = runCatchingCancellable {
				transferFavouritesToPrivateUseCase.transfer(ids, destination) { progress ->
					view?.post {
						if (progressDialog.isShowing) {
							progressDialog.setMessage(
								getString(R.string.private_transfer_progress, progress.processed, progress.total),
							)
						}
					}
				}
			}
			if (progressDialog.isShowing) progressDialog.dismiss()
			result.onSuccess { copy ->
				viewLifecycleOwner.lifecycle.withResumed {
					if (access.isValid()) showPrivateTransferResult(ids, copy, access)
					else showPrivateOperationError(TransferSessionExpired(copy.sourceCount, ids.size), R.string.private_transfer_error)
				}
			}
				.onFailure { showPrivateOperationError(it, R.string.private_transfer_error) }
		}
	}

	private fun showPrivateTransferResult(ids: Set<Long>, result: TransferResult, access: PrivateFavouritesSession.Access) {
		val builder = transferDialog()
			.setTitle(R.string.private_transfer_title)
			.setNegativeButton(R.string.close, null)
		if (result.isComplete) {
			builder
				.setMessage(getString(R.string.private_transfer_success, result.verifiedCount, result.sourceCount))
				.setPositiveButton(R.string.private_transfer_remove_normal) { _, _ ->
					if (access.isValid()) showRemoveMangaDialog(ids, mode = null, transferAccess = access, transfer = result)
				}
		} else {
			builder.setMessage(getString(R.string.private_transfer_partial, result.verifiedCount, result.requestedCount))
		}
		showTransferDialog(builder.create(), access)
	}

	private fun showMoveToNormalDialog(ids: Set<Long>, mode: ActionMode?) {
		if (ids.isEmpty()) return
		transferDialog()
			.setTitle(R.string.normal_transfer_title)
			.setMessage(R.string.normal_transfer_exposure_warning)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string._continue) { _, _ ->
				showNormalTransferDestinationDialog(ids, mode)
			}
			.showWithPalette()
	}

	private fun showNormalTransferDestinationDialog(ids: Set<Long>, mode: ActionMode?) {
		transferDialog()
			.setTitle(R.string.normal_transfer_title)
			.setItems(
				arrayOf(
					getString(R.string.normal_transfer_preserve_categories),
					getString(R.string.normal_transfer_choose_categories),
				),
			) { _, which ->
				requestTransferAccess {
					if (which == 0) {
						mode?.finish()
						startNormalTransfer(ids, NormalTransferDestination.PreserveCategories)
					} else showNormalCategoryChooser(ids, mode)
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.showWithPalette()
	}

	private fun showNormalCategoryChooser(ids: Set<Long>, mode: ActionMode?) {
		val access = transferSession.Access()
		chooserLoad?.cancel()
		chooserLoad = viewLifecycleScope.launch {
			val categoriesResult = runCatchingCancellable { transferFavouritesToPrivateUseCase.getNormalCategories(viewModel.transferType) }
			if (!isResumed || !access.isValid()) return@launch
			val categories = categoriesResult.getOrElse {
				showPrivateOperationError(it, R.string.normal_transfer_error)
				return@launch
			}
			if (categories.isEmpty()) {
				Toast.makeText(requireContext(), R.string.normal_transfer_no_normal_categories, Toast.LENGTH_LONG).show()
				return@launch
			}
			val selected = BooleanArray(categories.size)
			val dialog = transferDialog()
				.setTitle(R.string.normal_transfer_choose_category_title)
				.setMultiChoiceItems(categories.map { it.title }.toTypedArray(), selected) { _, which, checked ->
					selected[which] = checked
				}
				.setNegativeButton(android.R.string.cancel, null)
				.setPositiveButton(android.R.string.ok) { _, _ ->
					if (!isResumed || !access.isValid()) return@setPositiveButton
					val targetIds = categories.mapIndexedNotNullTo(LinkedHashSet()) { index, category ->
						category.id.takeIf { selected[index] }
					}
					if (targetIds.isEmpty()) {
						Toast.makeText(requireContext(), R.string.normal_transfer_select_category, Toast.LENGTH_SHORT).show()
					} else {
						mode?.finish()
						startNormalTransfer(ids, NormalTransferDestination.NormalCategories(targetIds, categories))
					}
				}
				.create()
			showTransferDialog(dialog, access)
		}
	}

	private fun startNormalTransfer(ids: Set<Long>, destination: NormalTransferDestination) {
		val access = transferSession.Access()
		val progressDialog = transferDialog()
			.setTitle(R.string.normal_transfer_title)
			.setMessage(getString(R.string.normal_transfer_preparing, ids.size))
			.setCancelable(false)
			.create()
		showTransferDialog(progressDialog, access)
		viewLifecycleScope.launch {
			val result = runCatchingCancellable {
				transferFavouritesToPrivateUseCase.transferToNormal(ids, destination) { progress ->
					view?.post {
						if (progressDialog.isShowing) {
							progressDialog.setMessage(
								getString(R.string.normal_transfer_progress, progress.processed, progress.total),
							)
						}
					}
				}
			}
			if (progressDialog.isShowing) progressDialog.dismiss()
			result.onSuccess { copy ->
				viewLifecycleOwner.lifecycle.withResumed {
					if (access.isValid()) showNormalTransferResult(copy, access)
					else showPrivateOperationError(TransferSessionExpired(copy.sourceCount, ids.size), R.string.normal_transfer_error)
				}
			}
				.onFailure { showPrivateOperationError(it, R.string.normal_transfer_error) }
		}
	}

	private fun showNormalTransferResult(result: TransferResult, access: PrivateFavouritesSession.Access) {
		val builder = transferDialog()
			.setTitle(R.string.normal_transfer_title)
			.setNegativeButton(R.string.close, null)
		if (result.isComplete) {
			builder
				.setMessage(getString(R.string.normal_transfer_success, result.verifiedCount, result.sourceCount))
				.setPositiveButton(R.string.normal_transfer_remove_private) { _, _ ->
					if (!access.isValid()) return@setPositiveButton
					viewLifecycleScope.launch {
						runCatchingCancellable { result.removeSource() }
							.onSuccess {
								viewModel.onRefresh()
								Toast.makeText(requireContext(), R.string.normal_transfer_removed_private, Toast.LENGTH_SHORT).show()
							}
							.onFailure { showPrivateOperationError(it, R.string.normal_transfer_error) }
					}
				}
		} else {
			builder.setMessage(getString(R.string.normal_transfer_partial, result.verifiedCount, result.requestedCount))
		}
		showTransferDialog(builder.create(), access)
	}

	private fun showRemoveMangaDialog(
		ids: Set<Long>,
		mode: ActionMode?,
		transferAccess: PrivateFavouritesSession.Access? = null,
		transfer: TransferResult? = null,
	) {
		if (ids.isEmpty()) return
		val dialog = transferDialog()
			.setTitle(R.string.private_remove_title)
			.setMessage(
				resources.getQuantityString(R.plurals.favourites_remove_selected_count, ids.size, ids.size) +
					"\n\n" + getString(R.string.private_remove_shared_download_warning),
			)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.delete) { _, _ ->
				showRemoveMangaOptionsDialog(ids, mode, transferAccess, transfer)
			}
			.create()
		if (transferAccess == null) {
			dialog.show()
			dialog.applyTransferPalette(transferPalette())
		} else showTransferDialog(dialog, transferAccess)
	}

	private fun showRemoveMangaOptionsDialog(
		ids: Set<Long>,
		mode: ActionMode?,
		transferAccess: PrivateFavouritesSession.Access?,
		transfer: TransferResult?,
	) {
		val dialog = transferDialog()
			.setTitle(R.string.private_remove_title)
			.setItems(
				arrayOf(
					getString(R.string.private_remove_only),
					getString(R.string.private_remove_with_downloads),
				),
			) { _, which ->
				if (transferAccess?.isValid() == false) return@setItems
				mode?.finish()
				when (which) {
					0 -> removeFavouritesOnly(ids, transfer)
					1 -> removeFavouritesWithDownloads(ids, transfer)
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.create()
		if (transferAccess == null) {
			dialog.show()
			dialog.applyTransferPalette(transferPalette())
		} else showTransferDialog(dialog, transferAccess)
	}

	private fun removeFavouritesOnly(ids: Set<Long>, transfer: TransferResult?) {
		if (transfer == null) {
			viewModel.removeFromFavourites(ids)
			return
		}
		viewLifecycleScope.launch {
			runCatchingCancellable { transfer.removeSource() }
				.onSuccess {
					Toast.makeText(requireContext(), R.string.removed_from_favourites, Toast.LENGTH_SHORT).show()
				}
				.onFailure { showPrivateOperationError(it, R.string.private_remove_error) }
		}
	}

	private fun removeFavouritesWithDownloads(ids: Set<Long>, transfer: TransferResult?) {
		Toast.makeText(requireContext(), R.string.private_remove_downloads_progress, Toast.LENGTH_SHORT).show()
		viewLifecycleScope.launch {
			val result = runCatchingCancellable {
				if (transfer != null) {
					transfer.removeSource { id, verify ->
						deleteLocalMangaUseCase(setOf(id), FavouriteSpace.NORMAL, beforeDelete = verify)
					}
				} else withContext(NonCancellable) {
					val removedDownloads = deleteLocalMangaUseCase(ids, viewModel.favouriteSpace)
					viewModel.removeFromFavouritesAndWait(ids)
					removedDownloads
				}
			}
			if (!isAdded) return@launch
			result.onSuccess { removedDownloads ->
				Toast.makeText(
					requireContext(),
					getString(R.string.private_remove_downloads_done, removedDownloads),
					Toast.LENGTH_LONG,
				).show()
			}.onFailure { showPrivateOperationError(it, R.string.private_remove_error) }
		}
	}

	private fun showPrivateOperationError(error: Throwable, fallback: Int) {
		if (!isAdded) return
		if (error is TransferSessionExpired) {
			val message = getString(R.string.private_transfer_interrupted, error.processed, error.requested)
			viewLifecycleScope.launch {
				viewLifecycleOwner.lifecycle.withResumed {
					Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
				}
			}
			return
		}
		Toast.makeText(
			requireContext(),
			getString(fallback),
			Toast.LENGTH_LONG,
		).show()
	}

	/** One theme-aware selection surface instead of nested create/add action dialogs. */
	private fun showLibraryGroupActionDialog(mangaIds: List<Long>, mode: ActionMode?) {
		if (mangaIds.isEmpty()) return
		val groups = viewModel.getLibraryGroupsForAdd()
		val canCreate = mangaIds.size >= 2
		if (!canCreate && groups.isEmpty()) return

		val content = layoutInflater.inflate(R.layout.sheet_library_group_action, null, false)
		val sheet = BottomSheetDialog(requireContext())
		val palette = requireContext().miyorareViewPaletteFromPreferences(
			privateFavourites = viewModel.favouriteSpace == FavouriteSpace.PRIVATE,
		)
		val summary = content.findViewById<android.widget.TextView>(R.id.group_action_summary)
		val create = content.findViewById<MaterialButton>(R.id.group_action_create)
		val createForm = content.findViewById<View>(R.id.group_action_create_form)
		val titleInput = content.findViewById<TextInputEditText>(R.id.group_action_title_input)
		val save = content.findViewById<MaterialButton>(R.id.group_action_create_save)
		val availableTitle = content.findViewById<View>(R.id.group_action_available_title)
		val searchBox = content.findViewById<View>(R.id.group_action_search)
		val search = content.findViewById<TextInputEditText>(R.id.group_action_search_input)
		val groupList = content.findViewById<LinearLayout>(R.id.group_action_list)
		val noResults = content.findViewById<android.widget.TextView>(R.id.group_action_no_results)
		palette?.let { colors ->
			content.setBackgroundColor(colors.surface)
			content.findViewById<android.widget.TextView>(R.id.group_action_title).setTextColor(colors.onSurface)
			summary.setTextColor(colors.onSurfaceVariant)
			noResults.setTextColor(colors.onSurfaceVariant)
			content.findViewById<android.widget.TextView>(R.id.group_action_available_title).setTextColor(colors.onSurface)
			titleInput.setTextColor(colors.onSurface)
			search.setTextColor(colors.onSurface)
			for (fieldId in listOf(R.id.group_action_title_field, R.id.group_action_search)) {
				content.findViewById<TextInputLayout>(fieldId).apply {
					boxStrokeColor = colors.primary
					defaultHintTextColor = ColorStateList.valueOf(colors.onSurfaceVariant)
				}
			}
			create.backgroundTintList = ColorStateList.valueOf(colors.surfaceContainerHigh)
			create.setTextColor(colors.primary)
			create.strokeColor = ColorStateList.valueOf(colors.outlineVariant)
			save.backgroundTintList = ColorStateList.valueOf(colors.button)
			save.setTextColor(colors.onButton)
		}
		val count = mangaIds.size
		summary.text = resources.getQuantityString(R.plurals.library_group_selected_manga, count, count)

		val groupRows = groups.map { group ->
			MaterialButton(requireContext()).apply {
				isAllCaps = false
				palette?.let { colors ->
					backgroundTintList = ColorStateList.valueOf(colors.surfaceContainerHigh)
					setTextColor(colors.onSurface)
				}
				text = "${group.title} · " + resources.getQuantityString(
					R.plurals.library_group_members, group.members.size, group.members.size,
				)
				setOnClickListener {
					sheet.dismiss()
					handleLibraryGroupTarget(group, mangaIds, mode)
				}
			}.also { groupList.addView(it) }
		}
		searchBox.isVisible = groups.size > 4
		availableTitle.isVisible = groups.isNotEmpty()
		search.doAfterTextChanged { value ->
			val query = value?.toString()?.trim().orEmpty()
			var matches = 0
			groups.forEachIndexed { index, group ->
				val visible = query.isEmpty() || group.title.contains(query, ignoreCase = true)
				groupRows[index].isVisible = visible
				if (visible) matches++
			}
			noResults.isVisible = matches == 0 && groups.isNotEmpty()
		}
		create.isVisible = canCreate
		create.setOnClickListener {
			create.isVisible = false
			createForm.isVisible = true
			availableTitle.isVisible = false
			searchBox.isVisible = false
			groupList.isVisible = false
			noResults.isVisible = false
			titleInput.requestFocus()
			titleInput.selectAll()
		}
		save.setOnClickListener {
			val title = titleInput.text?.toString()?.trim().orEmpty()
			if (title.isEmpty()) {
				titleInput.error = getString(R.string.library_group_title_hint)
				return@setOnClickListener
			}
			save.isEnabled = false
			viewLifecycleScope.launch {
				runCatching { viewModel.createLibraryGroup(title, mangaIds) }
					.onSuccess { groupId ->
						sheet.dismiss()
						mode?.finish()
						view?.let { root ->
							Snackbar.make(root, R.string.library_group_created, Snackbar.LENGTH_LONG)
								.setAction(R.string.library_group_view_group) {
									startActivity(
										org.koitharu.kotatsu.core.nav.RatingRoute.attach(Intent(requireContext(), FavouritesActivity::class.java)
											.putExtra(FavouritesActivity.EXTRA_LIBRARY_GROUP_ID, groupId)
											.putExtra(EXTRA_FAVOURITE_SPACE, viewModel.favouriteSpace.dbValue), personalRatingSpace),
									)
								}.also { bar -> palette?.let { bar.setActionTextColor(it.primary) } }.show()
						}
					}
					.onFailure {
						save.isEnabled = true
						showLibraryGroupError(it)
					}
			}
		}
		if (groups.isEmpty()) create.performClick()
		// Some edge-to-edge devices do not resize the sheet window when the keyboard opens.
		// Add only the IME area not already reserved for the navigation bar to the
		// scrollable sheet's height; this lifts the editable form above the keyboard.
		val originalBottomPadding = content.paddingBottom
		ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
			val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
			val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
			val extra = (imeBottom - navBottom).coerceAtLeast(0)
			view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, originalBottomPadding + extra)
			insets
		}
		sheet.setContentView(content)
		sheet.show()
		sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
		sheet.behavior.apply {
			skipCollapsed = true
			state = BottomSheetBehavior.STATE_EXPANDED
		}
		ViewCompat.requestApplyInsets(content)
	}

	private fun handleLibraryGroupTarget(target: LibraryGroup, mangaIds: List<Long>, mode: ActionMode?) {
		val conflicts = viewModel.getLibraryGroupConflicts(target.id, mangaIds.toSet())
		if (conflicts.isEmpty()) {
			startAddToLibraryGroup(target, mangaIds, moveFromExistingGroups = false, mode = mode)
			return
		}
		val sourceNames = conflicts.joinToString(", ") { it.title }
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.library_group_move_title)
			.setMessage(getString(R.string.library_group_move_existing_confirm, sourceNames, target.title))
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string._continue) { _, _ ->
				startAddToLibraryGroup(target, mangaIds, moveFromExistingGroups = true, mode = mode)
			}
			.show()
	}

	private fun startAddToLibraryGroup(
		target: LibraryGroup,
		mangaIds: List<Long>,
		moveFromExistingGroups: Boolean,
		mode: ActionMode?,
	) {
		viewLifecycleScope.launch {
			runCatching {
				viewModel.addToLibraryGroup(target.id, mangaIds, moveFromExistingGroups)
			}.onSuccess { result ->
				val message = if (result.addedCount == 0) {
					getString(R.string.library_group_already_member)
				} else {
					getString(
						R.string.library_group_add_result,
						result.addedCount,
						result.movedCount,
						result.dissolvedGroupCount,
					)
				}
				Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
				mode?.finish()
			}.onFailure(::showLibraryGroupError)
		}
	}

	private fun showLibraryGroupActions(group: LibraryGroup) {
		val isPinned = viewModel.isLibraryGroupPinned(group.id)
		val actions = arrayOf(
			getString(if (isPinned) R.string.unpin else R.string.pin),
			getString(R.string.library_group_placement),
			getString(R.string.library_group_edit),
			getString(R.string.library_group_manage_order),
			getString(R.string.library_group_delete),
		)
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(group.title)
			.setItems(actions) { _, which ->
				when (which) {
					0 -> viewModel.setLibraryGroupPinned(group.id, !isPinned)
					1 -> showLibraryGroupCategoryChooser(group)
					2 -> showEditLibraryGroupDialog(group)
					3 -> showLibraryGroupOrderDialog(group.id)
					4 -> confirmDeleteLibraryGroup(group.id, group.title)
				}
			}
			.setNegativeButton(R.string.close, null)
			.show()
	}

	private fun showLibraryGroupCategoryChooser(group: LibraryGroup) {
		viewLifecycleScope.launch {
			val categories = runCatching { viewModel.getLibraryGroupPlacementCategories() }
				.onFailure(::showLibraryGroupError)
				.getOrNull() ?: return@launch
			if (categories.isEmpty()) {
				Toast.makeText(requireContext(), R.string.library_group_placement_empty, Toast.LENGTH_SHORT).show()
				return@launch
			}
			val checked = BooleanArray(categories.size) { index -> categories[index].id in group.categoryIds }
			MaterialAlertDialogBuilder(requireContext())
				.setChoiceHeading(getString(R.string.library_group_placement), R.string.library_group_placement_summary)
				.setMultiChoiceItems(
					categories.map { it.title }.toTypedArray(),
					checked,
				) { _, which, isChecked ->
					if (which in checked.indices) checked[which] = isChecked
				}
				.setNegativeButton(android.R.string.cancel, null)
				.setPositiveButton(android.R.string.ok) { _, _ ->
					val selectedIds = categories.indices
						.filter { checked[it] }
						.map { categories[it].id }
					viewLifecycleScope.launch {
						runCatching { viewModel.setLibraryGroupCategories(group.id, selectedIds) }
							.onSuccess {
								Toast.makeText(
									requireContext(),
									R.string.library_group_placement_saved,
									Toast.LENGTH_SHORT,
								).show()
							}
							.onFailure(::showLibraryGroupError)
					}
				}
				.show()
		}
	}

	private fun showLibraryGroupOverview(groupId: Long) {
		viewLifecycleScope.launch {
			val loaded = runCatching { viewModel.getLibraryGroupManageItems(groupId) }
				.onFailure(::showLibraryGroupError)
				.getOrNull() ?: return@launch
			val (group, members) = loaded
			if (members.isEmpty()) return@launch
			MaterialAlertDialogBuilder(requireContext())
				.setTitle(group.title)
				.setItems(members.map { it.member.displayTitle }.toTypedArray()) { _, which ->
					members.getOrNull(which)?.let { showLibraryGroupMemberActions(group, it) }
				}
				.setNegativeButton(R.string.close, null)
				.setNeutralButton(R.string.library_group_edit) { _, _ -> showEditLibraryGroupDialog(group) }
				.setPositiveButton(R.string.library_group_manage_order) { _, _ -> showLibraryGroupOrderDialog(group.id) }
				.show()
		}
	}

	private fun showLibraryGroupMemberActions(group: LibraryGroup, item: LibraryGroupManageItem) {
		val actions = arrayOf(
			getString(R.string.library_group_open_member),
			getString(R.string.library_group_edit_member),
			getString(R.string.library_group_remove_member),
		)
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(item.member.displayTitle)
			.setItems(actions) { _, which ->
				when (which) {
					0 -> router.openDetails(item.manga, ratingSpace = personalRatingSpace)
					1 -> router.openMangaOverrideConfig(item.manga)
					2 -> confirmRemoveLibraryGroupMember(group, item)
				}
			}.show()
	}

	private fun confirmRemoveLibraryGroupMember(group: LibraryGroup, item: LibraryGroupManageItem) {
		val message = if (group.members.size <= 2) {
			R.string.library_group_remove_member_dissolve_confirm
		} else {
			R.string.library_group_remove_member_confirm
		}
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.library_group_remove_member)
			.setMessage(message)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.remove) { _, _ ->
				viewLifecycleScope.launch {
					runCatching { viewModel.removeLibraryGroupMember(group.id, item.member.mangaId) }
						.onSuccess {
							Toast.makeText(requireContext(), R.string.library_group_removed, Toast.LENGTH_SHORT).show()
						}
						.onFailure(::showLibraryGroupError)
				}
			}.show()
	}

	private fun showEditLibraryGroupDialog(group: LibraryGroup) {
		val density = resources.displayMetrics.density
		val padding = (20f * density).toInt()
		val container = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(padding, padding / 2, padding, 0)
		}
		val titleInput = EditText(requireContext()).apply {
			hint = getString(R.string.library_group_title_hint)
			setText(group.title)
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
		}
		val coverInput = EditText(requireContext()).apply {
			hint = getString(R.string.library_group_cover_hint)
			setText(group.coverUrl.orEmpty())
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
		}
		container.addView(titleInput)
		container.addView(coverInput)
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.library_group_edit)
			.setView(container)
			.setNegativeButton(R.string.close, null)
			.setNeutralButton(R.string.library_group_delete) { _, _ -> confirmDeleteLibraryGroup(group.id, group.title) }
			.setPositiveButton(android.R.string.ok) { _, _ ->
				viewLifecycleScope.launch {
					runCatching {
						viewModel.updateLibraryGroup(
							group.id,
							titleInput.text?.toString().orEmpty(),
							coverInput.text?.toString(),
						)
					}.onSuccess {
						Toast.makeText(requireContext(), R.string.library_group_updated, Toast.LENGTH_SHORT).show()
					}.onFailure(::showLibraryGroupError)
				}
			}.show()
	}

	private fun confirmDeleteLibraryGroup(groupId: Long, title: String) {
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(title)
			.setMessage(R.string.library_group_delete_confirm)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.library_group_delete) { _, _ ->
				viewLifecycleScope.launch {
					runCatching { viewModel.deleteLibraryGroup(groupId) }
						.onFailure(::showLibraryGroupError)
				}
			}.show()
	}

	private fun showLibraryGroupOrderDialog(groupId: Long) {
		viewLifecycleScope.launch {
			val loaded = runCatching { viewModel.getLibraryGroupManageItems(groupId) }
				.onFailure(::showLibraryGroupError)
				.getOrNull() ?: return@launch
			val (group, members) = loaded
			if (members.size < 2) return@launch
			val adapter = LibraryGroupManageAdapter(members) { member ->
				showLibraryGroupMemberActions(group, member)
			}
			val recyclerView = RecyclerView(requireContext()).apply {
				layoutManager = LinearLayoutManager(requireContext())
				this.adapter = adapter
				setPadding(0, resources.getDimensionPixelOffset(R.dimen.margin_small), 0, 0)
			}
			ItemTouchHelper(
				object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
					override fun onMove(
						recyclerView: RecyclerView,
						viewHolder: RecyclerView.ViewHolder,
						target: RecyclerView.ViewHolder,
					): Boolean = adapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)

					override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
				},
			).attachToRecyclerView(recyclerView)

			val dialog = MaterialAlertDialogBuilder(requireContext())
				.setTitle(R.string.library_group_manage_order)
				.setMessage(R.string.library_group_drag_hint)
				.setView(recyclerView)
				.setNegativeButton(R.string.close, null)
				.setNeutralButton(R.string.library_group_natural_sort, null)
				.setPositiveButton(R.string.library_group_save_order, null)
				.show()
			dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
				adapter.naturalSort()
			}
			dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
				viewLifecycleScope.launch {
					runCatching { viewModel.reorderLibraryGroup(group.id, adapter.snapshotIds()) }
						.onSuccess { dialog.dismiss() }
						.onFailure(::showLibraryGroupError)
				}
			}
		}
	}

	private fun showLibraryGroupError(error: Throwable) {
		if (!isAdded) return
		Toast.makeText(
			requireContext(),
			error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.library_group_error),
			Toast.LENGTH_LONG,
		).show()
	}

	private inner class ModernLibrarySurfaceDecoration : RecyclerView.ItemDecoration() {
		private val density = resources.displayMetrics.density
		private val fillInset = density
		private val glowInset = density * 0.35f
		private val strokeInset = density * 1.5f
		private val minCardHeight = MIN_CARD_HEIGHT_DP * density
		private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
		private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
		private val midGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
		private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
		private val bounds = RectF()
		private var radius = MiyorareVisualTokens.RADIUS_CARD_DP * density
		private var shouldDrawFill = true
		private var shouldDrawStroke = true
		private var shouldDrawGlow = false
		private var otherRowsGlow = false

		fun update(level: VisualEffectLevel, surface: Int, primary: Int, tertiary: Int) {
			val fillFraction = when (level) {
				VisualEffectLevel.LIGHT -> 0.035f
				VisualEffectLevel.BALANCED -> 0.10f
				VisualEffectLevel.FULL -> 0.16f
			}
			val accent = ColorUtils.blendARGB(primary, tertiary, 0.30f)
			fillPaint.color = ColorUtils.blendARGB(surface, accent, fillFraction)
			strokePaint.color = ColorUtils.setAlphaComponent(
				accent,
				when (level) {
					VisualEffectLevel.LIGHT -> 24
					VisualEffectLevel.BALANCED -> 62
					VisualEffectLevel.FULL -> 96
				},
			)
			strokePaint.strokeWidth = density
			shouldDrawFill = true
			shouldDrawStroke = level != VisualEffectLevel.LIGHT
			shouldDrawGlow = false
			otherRowsGlow = false
			radius = MiyorareVisualTokens.RADIUS_CARD_DP * density
		}

		fun updateNormal(
			level: VisualEffectLevel,
			palette: org.koitharu.kotatsu.core.ui.MiyorareViewPalette,
			borderStyle: MiyorareFavouritesCardBorderStyle,
		) {
			val glass = palette.neonGlass()
			configureCoverGlow(glowPaint, midGlowPaint, glass, level, density)
			// MangaGridItemAD owns the crisp cover border. The RecyclerView decoration contributes
			// only the soft halo, avoiding a second fill + stroke pass over every visible card.
			shouldDrawFill = false
			shouldDrawStroke = false
			shouldDrawGlow = borderStyle.hasGlow
			otherRowsGlow = borderStyle.outsideBookGrid.hasGlow
			radius = MiyorareFavouritesVisualSpec.MANGA_CARD_RADIUS_DP * density
		}

		override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
			if (!shouldDrawFill) return
			for (index in 0 until parent.childCount) {
				val child = parent.getChildAt(index)
				// The quick-filter row is not a manga card. Decorating its full RecyclerView child
				// created a dark horizontal strip above the chips once glass alpha was reduced.
				if (
					child.id == R.id.empty_view ||
					child.height < minCardHeight ||
					child.findViewById<View>(R.id.chips_tags) != null
				) continue
				bounds.set(
					child.left + fillInset + child.translationX,
					child.top + fillInset + child.translationY,
					child.right - fillInset + child.translationX,
					child.bottom - fillInset + child.translationY,
				)
				canvas.drawRoundRect(bounds, radius, radius, fillPaint)
			}
		}

		override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
			if (!shouldDrawStroke && !shouldDrawGlow && !otherRowsGlow) return
			for (index in 0 until parent.childCount) {
				val child = parent.getChildAt(index)
				if (child.id == R.id.empty_view || child.height < minCardHeight) continue
				val viewType = parent.getChildViewHolder(child).itemViewType
				val glow = when (viewType) {
					ListItemType.MANGA_GRID.ordinal, ListItemType.LIBRARY_GROUP_GRID.ordinal -> shouldDrawGlow
					else -> otherRowsGlow
				}
				if (!glow && !shouldDrawStroke) continue
				if (child.findViewById<View>(R.id.chips_tags) != null) continue
				if (glow) {
					if (viewType == ListItemType.STATE_LOADING.ordinal ||
						viewType == ListItemType.FOOTER_LOADING.ordinal ||
						child.getTag(R.id.tag_favourites_cover_pending) == true
					) continue
					bounds.set(
						child.left + glowInset + child.translationX,
						child.top + glowInset + child.translationY,
						child.right - glowInset + child.translationX,
						child.bottom - glowInset + child.translationY,
					)
					canvas.drawRoundRect(bounds, radius, radius, glowPaint)
					canvas.drawRoundRect(bounds, radius, radius, midGlowPaint)
				}
				if (shouldDrawStroke) {
					bounds.set(
						child.left + strokeInset + child.translationX,
						child.top + strokeInset + child.translationY,
						child.right - strokeInset + child.translationX,
						child.bottom - strokeInset + child.translationY,
					)
					canvas.drawRoundRect(bounds, radius, radius, strokePaint)
				}
			}
		}
	}

	private data class CoverPrefetchCandidate(
		val item: MangaListModel,
		val coverUrl: String,
		val key: String,
	)

	private enum class PendingScroll { TOP, BOTTOM }

	companion object {

		const val NO_ID = 0L
		private const val COVER_PREFETCH_BATCH = 12
		private const val MAX_REMEMBERED_COVERS = 256
		private const val COVER_PREFETCH_IDLE_DELAY_MS = 450L
		private const val MIN_CARD_HEIGHT_DP = 56f
		private const val MODERN_EMPTY_STATE_ICON_DP = 220f
		private const val MODERN_SELECTION_MORE_ID = 0x6D6979
		// High 16 bits are reserved for AppCompat's category; keep them zero and maximize user order only.
		private const val MODERN_SELECTION_MORE_ORDER = 0xFFFF

		fun newInstance(categoryId: Long) = FavouritesListFragment().withArgs(1) {
			putLong(AppRouter.KEY_ID, categoryId)
		}
	}
}

internal class GridMetadataObserver(private val grid: RecyclerView) : RecyclerView.AdapterDataObserver() {
	private fun record(metadata: Boolean) {
		(grid.layoutManager as? FitHeightGridLayoutManager)?.recordGridUpdate(metadata)
	}

	override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) =
		record(payload is GridMetadataChange)

	override fun onChanged() = record(false)
	override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = record(false)
	override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = record(false)
	override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = record(false)
}

/** Equal list lengths do not prove the visible adapter item belongs to the incoming Set. */
internal fun preferredCoverPrefetchStart(
	firstVisible: Int,
	adapterItems: List<ListModel>?,
	incomingItems: List<ListModel>,
): Int {
	val current = adapterItems ?: return 0
	if (current.size != incomingItems.size || firstVisible !in incomingItems.indices) return 0
	return if (current[firstVisible].areItemsTheSame(incomingItems[firstVisible])) firstVisible else 0
}
