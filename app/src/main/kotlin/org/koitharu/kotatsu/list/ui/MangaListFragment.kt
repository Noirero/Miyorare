package org.koitharu.kotatsu.list.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import androidx.annotation.CallSuper
import androidx.appcompat.view.ActionMode
import androidx.collection.ArraySet
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.alternatives.ui.AutoFixService
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.ui.BaseFragment
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.list.FitHeightGridLayoutManager
import org.koitharu.kotatsu.core.ui.list.FitHeightLinearLayoutManager
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.ui.list.PaginationScrollListener
import org.koitharu.kotatsu.core.ui.list.fastscroll.FastScroller
import org.koitharu.kotatsu.core.ui.util.RecyclerViewOwner
import org.koitharu.kotatsu.core.ui.util.ReversibleActionObserver
import org.koitharu.kotatsu.core.ui.widgets.TipView
import org.koitharu.kotatsu.core.util.ShareHelper
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.consumeAll
import org.koitharu.kotatsu.core.util.ext.findAppCompatDelegate
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.viewLifecycleScope
import org.koitharu.kotatsu.databinding.FragmentListBinding
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.QuickFilterListener
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.adapter.MangaListAdapter
import org.koitharu.kotatsu.list.ui.adapter.MangaListListener
import org.koitharu.kotatsu.list.ui.adapter.TypedListSpacingDecoration
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupUiModel
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ErrorState
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.ModernCoverContext
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.size.DynamicItemSizeResolver
import org.koitharu.kotatsu.main.ui.owners.AppBarOwner
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.search.ui.MangaListActivity
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import javax.inject.Inject

@AndroidEntryPoint
abstract class MangaListFragment :
	BaseFragment<FragmentListBinding>(),
	PaginationScrollListener.Callback,
	MangaListListener,
	RecyclerViewOwner,
	SwipeRefreshLayout.OnRefreshListener,
	ListSelectionController.Callback,
	FastScroller.FastScrollListener {

	@Inject
	lateinit var coil: ImageLoader

	@Inject
	lateinit var settings: AppSettings

	private var listAdapter: MangaListAdapter? = null
	private var lastExhentaiFullTitle: Boolean? = null
	private var paginationListener: PaginationScrollListener? = null
	private var selectionController: ListSelectionController? = null
	private var spanResolver: GridSpanResolver? = null
	private val spanSizeLookup = SpanSizeLookup()
	open val isSwipeRefreshEnabled = true
	protected open val paginationOffset = 4
	protected open val preserveGridRowAtTopPadding = false
	protected open val offersContinueReadingInSelection = false
	protected open val guardsDiscoveryVisibility = false
	private var submittedDiscoverySnapshot: DiscoveryVisibilityList? = null
	private var displayedDiscoverySnapshot: DiscoveryVisibilityList? = null
	private var discoveryPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null

	protected fun isDiscoveryActionCurrent(): Boolean =
		!guardsDiscoveryVisibility || displayedDiscoverySnapshot?.let {
			it.isCurrent && viewModel.content.value === it
		} == true

	private fun Manga.matchesDiscoveryIdentity(other: Manga): Boolean =
		id == other.id && source.name == other.source.name && url == other.url

	private fun currentDiscoveryRow(item: MangaListModel): MangaListModel? {
		if (!guardsDiscoveryVisibility) return item
		if (!isDiscoveryActionCurrent()) return null
		return displayedDiscoverySnapshot?.filterIsInstance<MangaListModel>()?.singleOrNull {
			it == item && it.manga.matchesDiscoveryIdentity(item.manga)
		}
	}

	protected fun isDiscoveryRowCurrent(item: MangaListModel): Boolean = currentDiscoveryRow(item) != null

	private fun currentDiscoveryManga(manga: Manga): Manga? {
		if (!guardsDiscoveryVisibility) return manga
		if (!isDiscoveryActionCurrent()) return null
		return displayedDiscoverySnapshot?.filterIsInstance<MangaListModel>()?.singleOrNull {
			it.manga.matchesDiscoveryIdentity(manga) || it.toMangaWithOverride().matchesDiscoveryIdentity(manga)
		}?.toMangaWithOverride()
	}

	internal open fun beforeDiscoveryClear(rows: DiscoveryVisibilityList) = Unit

	internal open fun beforeDiscoveryDraw(rows: DiscoveryVisibilityList): Boolean = true

	private fun clearStaleDiscoverySnapshot(): Boolean {
		if (submittedDiscoverySnapshot?.visibilityValid != false && displayedDiscoverySnapshot?.visibilityValid != false) return false
		displayedDiscoverySnapshot?.let(::beforeDiscoveryClear)
		submittedDiscoverySnapshot = null
		displayedDiscoverySnapshot = null
		selectionController?.clear()
		listAdapter?.clearForDiscoveryRevision()
		return true
	}

	protected abstract val viewModel: MangaListViewModel

	protected val selectedItemsIds: Set<Long>
		get() = selectionController?.snapshot().orEmpty()

	protected val selectedItems: Set<Manga>
		get() = collectSelectedItems()

	/** The content identity changes when a Manga/Novel tab is switched; checked rows must not leak. */
	protected fun clearListSelection() {
		selectionController?.clear()
	}

	override val recyclerView: RecyclerView?
		get() = viewBinding?.recyclerView

	override fun onCreateViewBinding(
		inflater: LayoutInflater,
		container: ViewGroup?,
	) = FragmentListBinding.inflate(inflater, container, false)

	override fun onViewBindingCreated(binding: FragmentListBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		listAdapter = onCreateAdapter()
		spanResolver = GridSpanResolver(binding.root.resources)
		selectionController = ListSelectionController(
			appCompatDelegate = checkNotNull(findAppCompatDelegate()),
			decoration = MangaSelectionDecoration(binding.root.context),
			registryOwner = this,
			callback = this,
		)
		paginationListener = PaginationScrollListener(paginationOffset, this)
		with(binding.recyclerView) {
			setHasFixedSize(true)
			adapter = listAdapter
			checkNotNull(selectionController).attachToRecyclerView(this)
			addItemDecoration(TypedListSpacingDecoration(context, false))
			addOnScrollListener(checkNotNull(paginationListener))
			fastScroller.setFastScrollListener(this@MangaListFragment)
		}
		with(binding.swipeRefreshLayout) {
			setOnRefreshListener(this@MangaListFragment)
			isEnabled = isSwipeRefreshEnabled
		}
		addMenuProvider(MangaListMenuProvider(this))

		viewModel.listMode.observe(viewLifecycleOwner, ::onListModeChanged)
		viewModel.gridScale.observe(viewLifecycleOwner, ::onGridScaleChanged)
		viewModel.gridColumns.observe(viewLifecycleOwner, ::onGridColumnsChanged)
		viewModel.isLoading.observe(viewLifecycleOwner, ::onLoadingStateChanged)
		if (guardsDiscoveryVisibility) {
			binding.recyclerView.itemAnimator = null
			PrivateFavouritesIsolation.searchRevision.observe(viewLifecycleOwner) {
				if (clearStaleDiscoverySnapshot()) submitDiscoveryContent(viewModel.content.value)
			}
			PrivateFavouritesIsolation.normalEdits.observe(viewLifecycleOwner) { edit ->
				if (displayedDiscoverySnapshot?.edit != edit) selectionController?.clear()
			}
			discoveryPreDrawListener = ViewTreeObserver.OnPreDrawListener {
				if (clearStaleDiscoverySnapshot()) {
					submitDiscoveryContent(viewModel.content.value)
					false
				} else {
					val rows = displayedDiscoverySnapshot
					// A filtered grid must not draw a newly hidden row while its diff is pending.
					if (rows?.hideLibrary == true && !rows.isCurrent && binding.recyclerView.isShown) false
					else rows == null || rows !== viewModel.content.value || beforeDiscoveryDraw(rows)
				}
			}.also(binding.recyclerView.viewTreeObserver::addOnPreDrawListener)
		}
		viewModel.content.observe(viewLifecycleOwner, ::onListChanged)
		viewModel.onError.observeEvent(viewLifecycleOwner, SnackbarErrorObserver(binding.recyclerView, this))
		viewModel.onActionDone.observeEvent(viewLifecycleOwner, ReversibleActionObserver(binding.recyclerView))
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		val barsInsets = insets.getInsets(typeMask)
		val basePadding = v.resources.getDimensionPixelOffset(R.dimen.list_spacing_normal)
		viewBinding?.recyclerView?.setPadding(
			left = barsInsets.left + basePadding,
			top = basePadding,
			right = barsInsets.right + basePadding,
			bottom = barsInsets.bottom + basePadding,
		)
		return insets.consumeAll(typeMask)
	}

	override fun onDestroyView() {
		discoveryPreDrawListener?.let { listener ->
			viewBinding?.recyclerView?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
		}
		discoveryPreDrawListener = null
		submittedDiscoverySnapshot = null
		displayedDiscoverySnapshot = null
		listAdapter = null
		paginationListener = null
		selectionController = null
		spanResolver = null
		spanSizeLookup.invalidateCache()
		super.onDestroyView()
	}

	protected open val personalRatingSpace: org.koitharu.kotatsu.favourites.data.FavouriteSpace? get() = null

	override fun onItemClick(item: MangaListModel, view: View) {
		val current = currentDiscoveryRow(item) ?: return
		if (selectionController?.onItemClick(current.id) != true) {
			val manga = current.toMangaWithOverride()
			if ((activity as? MangaListActivity)?.showPreview(manga) != true) {
				router.openDetails(manga, ratingSpace = personalRatingSpace)
			}
		}
	}

	override fun onItemLongClick(item: MangaListModel, view: View): Boolean {
		if (!isDiscoveryRowCurrent(item)) return false
		return selectionController?.onItemLongClick(view, item.id) == true
	}

	override fun onItemContextClick(item: MangaListModel, view: View): Boolean {
		if (!isDiscoveryRowCurrent(item)) return false
		return selectionController?.onItemContextClick(view, item.id) == true
	}

	override fun onReadClick(manga: Manga, view: View) {
		val current = currentDiscoveryManga(manga) ?: return
		if (selectionController?.onItemClick(current.id) != true) {
			router.openReader(current, ratingSpace = personalRatingSpace)
		}
	}

	override fun onTagClick(manga: Manga, tag: MangaTag, view: View) {
		val current = currentDiscoveryManga(manga) ?: return
		if (guardsDiscoveryVisibility && tag !in current.tags) return
		if (selectionController?.onItemClick(current.id) != true) {
			router.showTagDialog(tag)
		}
	}

	@CallSuper
	override fun onRefresh() {
		requireViewBinding().swipeRefreshLayout.isRefreshing = true
		viewModel.onRefresh()
	}

	private fun submitDiscoveryContent(list: List<ListModel>) {
		clearStaleDiscoverySnapshot()
		val adapter = listAdapter ?: return
		val snapshot = list as? DiscoveryVisibilityList
		if (snapshot?.isCurrent == false || viewModel.content.value !== list) return
		if (snapshot == null) {
			displayedDiscoverySnapshot?.let(::beforeDiscoveryClear)
			displayedDiscoverySnapshot = null
			selectionController?.clear()
			adapter.clearForDiscoveryRevision()
		} else if (displayedDiscoverySnapshot?.let { old ->
			!old.isCurrent || old.filterIsInstance<MangaListModel>().any { row ->
				row.id in selectedItemsIds && snapshot.none { it == row }
			}
		} == true) selectionController?.clear()
		submittedDiscoverySnapshot = snapshot
		adapter.setItems(list) {
			if (listAdapter !== adapter || submittedDiscoverySnapshot !== snapshot) return@setItems
			if (clearStaleDiscoverySnapshot()) {
				submitDiscoveryContent(viewModel.content.value)
			} else {
				displayedDiscoverySnapshot = snapshot
				onListCommitted(list)
			}
		}
	}

	protected open suspend fun onListChanged(list: List<ListModel>) {
		if (guardsDiscoveryVisibility) {
			submitDiscoveryContent(list)
			return
		}
		PerformanceDiagnostics.measure("render", "adapter_emit", PerformanceDiagnostics.ownerTrace(this)) { listAdapter?.emit(list) }
		onListCommitted(list)
	}

	private fun onListCommitted(list: List<ListModel>) {
		PerformanceDiagnostics.milestone(this, "adapter_ready")
		if (offersContinueReadingInSelection && selectionController?.count == 1) {
			selectionController?.invalidateActionMode()
		}
		spanSizeLookup.invalidateCache()
		viewBinding?.recyclerView?.let {
			paginationListener?.postInvalidate(it)
			if (PerformanceDiagnostics.enabled && list.hasMeaningfulContent()) PerformanceDiagnostics.drawn(this, it, meaningful = true)
		}
	}

	private fun List<ListModel>.hasMeaningfulContent() = any {
		it is MangaListModel || it is LibraryGroupUiModel || it is EmptyState
	}

	internal fun hasDrawableLaunchContent(): Boolean {
		val list = recyclerView ?: return false
		val adapter = listAdapter ?: return false
		if (!list.isShown || !list.isLaidOut || list.adapter !== adapter || list.hasPendingAdapterUpdates()) return false
		val rows = adapter.items
		val latest = viewModel.content.value
		if (rows.size != latest.size) return false
		var drawable = false
		for (i in 0 until list.childCount) {
			val child = list.getChildAt(i)
			if (!child.isShown || child.width == 0 || child.height == 0 || child.bottom <= 0 || child.top >= list.height) continue
			val position = list.getChildAdapterPosition(child)
			val row = rows.getOrNull(position) ?: continue
			if (row !== latest[position] && !row.areItemsTheSame(latest[position])) return false
			if (rows.isLaunchContentAt(position, latest)) drawable = true
		}
		return drawable
	}

	override fun onResume() {
		super.onResume()
		if (recheckPendingPage) recyclerView?.let { paginationListener?.postInvalidate(it) }
		val fullTitle = settings.exhentaiFullTitle
		if (lastExhentaiFullTitle?.let { it != fullTitle } == true) {
			listAdapter?.let { adapter ->
				adapter.items.forEachIndexed { index, item ->
					if (item is MangaListModel && EhentaiSourceFamily.isOfficialSource(item.source.name)) adapter.notifyItemChanged(index)
				}
			}
		}
		lastExhentaiFullTitle = fullTitle
		if (PerformanceDiagnostics.enabled && listAdapter?.items?.hasMeaningfulContent() == true) {
			PerformanceDiagnostics.milestone(this, "adapter_ready")
			viewBinding?.recyclerView?.let { PerformanceDiagnostics.drawn(this, it, meaningful = true) }
		}
	}

	private fun resolveException(e: Throwable) {
		if (ExceptionResolver.canResolve(e)) {
			viewLifecycleScope.launch {
				if (exceptionResolver.resolve(e)) {
					viewModel.onRetry()
				}
			}
		} else {
			viewModel.onRetry()
		}
	}

	@CallSuper
	protected open fun onLoadingStateChanged(isLoading: Boolean) {
		requireViewBinding().swipeRefreshLayout.isEnabled = requireViewBinding().swipeRefreshLayout.isRefreshing ||
			isSwipeRefreshEnabled && !isLoading
		if (!isLoading) {
			PerformanceDiagnostics.milestone(this, "loading_finished")
			requireViewBinding().swipeRefreshLayout.isRefreshing = false
		}
	}

	protected open val coverContext = ModernCoverContext.BROWSING

	protected open fun onCreateAdapter(): MangaListAdapter {
		return MangaListAdapter(
			listener = this,
			coverContext = coverContext,
			sizeResolver = DynamicItemSizeResolver(resources, viewLifecycleOwner, settings, adjustWidth = false),
		)
	}

	override fun onFilterOptionClick(option: ListFilterOption) {
		selectionController?.clear()
		(viewModel as? QuickFilterListener)?.toggleFilterOption(option)
	}

	override fun onFilterOptionChanged(option: ListFilterOption, isApplied: Boolean) {
		selectionController?.clear()
		(viewModel as? QuickFilterListener)?.setFilterOption(option, isApplied)
	}

	override fun onFilterOptionsCleared(options: Collection<ListFilterOption>) {
		selectionController?.clear()
		val filter = viewModel as? QuickFilterListener ?: return
		for (option in options) {
			filter.setFilterOption(option, false)
		}
	}

	override fun onFilterClick(view: View?) = Unit

	override fun onEmptyActionClick() = Unit

	override fun onListHeaderClick(item: ListHeader, view: View) = Unit

	override fun onPrimaryButtonClick(tipView: TipView) = Unit

	override fun onSecondaryButtonClick(tipView: TipView) = Unit

	override fun onRetryClick(error: Throwable) {
		resolveException(error)
	}

	private fun onGridScaleChanged(scale: Float) {
		spanSizeLookup.invalidateCache()
		spanResolver?.setGridSize(scale, requireViewBinding().recyclerView)
	}

	private fun onGridColumnsChanged(columns: Int?) {
		spanSizeLookup.invalidateCache()
		spanResolver?.setFixedSpanCount(columns, requireViewBinding().recyclerView)
	}

	private fun onListModeChanged(mode: ListMode) {
		spanSizeLookup.invalidateCache()
		with(requireViewBinding().recyclerView) {
			removeOnLayoutChangeListener(spanResolver)
			when (mode) {
				ListMode.LIST -> {
					layoutManager = FitHeightLinearLayoutManager(context)
				}

				ListMode.DETAILED_LIST -> {
					layoutManager = FitHeightLinearLayoutManager(context)
				}

				ListMode.COVER_ONLY, ListMode.GRID -> {
					layoutManager = FitHeightGridLayoutManager(context, checkNotNull(spanResolver).spanCount).also {
						it.preserveRowAtTopPadding = preserveGridRowAtTopPadding
						it.spanSizeLookup = spanSizeLookup
					}
					addOnLayoutChangeListener(spanResolver)
				}
			}
		}
	}

	@CallSuper
	override fun onPrepareActionMode(controller: ListSelectionController, mode: ActionMode?, menu: Menu): Boolean {
		val hasNoLocal = selectedItems.none { it.isLocal }
		val isSingleSelection = controller.count == 1
		menu.findItem(R.id.action_save)?.isVisible = hasNoLocal
		menu.findItem(R.id.action_fix)?.isVisible = hasNoLocal
		menu.findItem(R.id.action_edit_override)?.isVisible = isSingleSelection
		menu.findItem(R.id.action_continue_reading)?.isVisible = selectedTitleToContinue() != null
		return super.onPrepareActionMode(controller, mode, menu)
	}

	override fun onCreateActionMode(
		controller: ListSelectionController,
		menuInflater: MenuInflater,
		menu: Menu
	): Boolean {
		return menu.hasVisibleItems()
	}

	override fun onActionItemClicked(controller: ListSelectionController, mode: ActionMode?, item: MenuItem): Boolean {
		if (!isDiscoveryActionCurrent()) return false
		return when (item.itemId) {
			R.id.action_select_all -> {
				val ids = listAdapter?.items?.mapNotNull {
					(it as? MangaListModel)?.id
				} ?: return false
				selectionController?.addAll(ids)
				true
			}

			R.id.action_share, R.id.action_favourite, R.id.action_save, R.id.action_edit_override ->
				onMangaSelectionAction(item.itemId, mode)

			R.id.action_continue_reading -> {
				val title = selectedTitleToContinue() ?: return false
				mode?.finish()
				router.openReader(title.toMangaWithOverride(), ratingSpace = personalRatingSpace)
				true
			}

			R.id.action_fix -> {
				val itemsSnapshot = selectedItemsIds
				buildAlertDialog(context ?: return false, isCentered = true) {
					setTitle(item.title)
					setIcon(item.icon)
					setMessage(R.string.migration_fix_entry_prompt)
					setNegativeButton(android.R.string.cancel, null)
					setPositiveButton(R.string.fix) { _, _ ->
						AutoFixService.start(context, itemsSnapshot)
						mode?.finish()
					}
				}.show()
				true
			}

			else -> false
		}
	}

	private fun selectedTitleToContinue(): MangaGridModel? {
		if (!offersContinueReadingInSelection || settings.miyorareDesignStyle != MiyorareDesignStyle.MODERN) return null
		val id = selectedItemsIds.singleOrNull() ?: return null
		val item = listAdapter?.items?.firstOrNull { it is MangaGridModel && it.id == id } as? MangaGridModel
		return item?.takeIf { it.showContinueReading }
	}

	protected open fun onMangaSelectionAction(actionId: Int, mode: ActionMode?): Boolean =
		performMangaSelectionAction(actionId, mode, selectedItems)

	protected fun performMangaSelectionAction(actionId: Int, mode: ActionMode?, items: Set<Manga>): Boolean {
		return when (actionId) {
			R.id.action_share -> {
				ShareHelper(requireContext()).shareMangaLinks(items)
				mode?.finish()
				true
			}

			R.id.action_favourite -> {
				router.showFavoriteDialog(items)
				mode?.finish()
				true
			}

			R.id.action_save -> {
				router.showDownloadDialog(items, viewBinding?.recyclerView)
				mode?.finish()
				true
			}

			R.id.action_edit_override -> {
				router.openMangaOverrideConfig(items.singleOrNull() ?: return false)
				mode?.finish()
				true
			}

			else -> false
		}
	}

	override fun onSelectionChanged(controller: ListSelectionController, count: Int) {
		viewBinding?.recyclerView?.invalidateItemDecorations()
	}

	override fun onFastScrollStart(fastScroller: FastScroller) {
		(activity as? AppBarOwner)?.appBar?.setExpanded(false, true)
		requireViewBinding().swipeRefreshLayout.isEnabled = false
	}

	override fun onFastScrollStop(fastScroller: FastScroller) {
		with(requireViewBinding().swipeRefreshLayout) {
			isEnabled = isRefreshing || isSwipeRefreshEnabled && viewModel.isLoading.value != true
		}
		// FastScroller can reposition the LayoutManager without producing the same scroll callback
		// sequence as a finger fling. Re-evaluate the bounds once it settles so paginated lists do not
		// stop at the current adapter tail.
		recyclerView?.let { paginationListener?.postInvalidate(it) }
	}

	private fun collectSelectedItems(): Set<Manga> {
		val checkedIds = selectionController?.peekCheckedIds() ?: return emptySet()
		val items = listAdapter?.items ?: return emptySet()
		val result = ArraySet<Manga>(checkedIds.size)
		for (item in items) {
			if (item is MangaListModel && item.id in checkedIds) {
				result.add(item.manga)
			}
		}
		return result
	}

	private inner class SpanSizeLookup : GridLayoutManager.SpanSizeLookup() {

		init {
			isSpanIndexCacheEnabled = true
			isSpanGroupIndexCacheEnabled = true
		}

		override fun getSpanSize(position: Int): Int {
			val total = (viewBinding?.recyclerView?.layoutManager as? GridLayoutManager)?.spanCount ?: return 1
			val adapter = listAdapter ?: return total
			// RecyclerView pre-layout may still query positions from the previous list after
			// AsyncListDiffer has committed a shorter snapshot. Adapter delegates index directly
			// into the current items list, so never forward a stale position to getItemViewType().
			if (position !in adapter.items.indices) return total
			return when (adapter.getItemViewType(position)) {
				ListItemType.MANGA_GRID.ordinal,
				ListItemType.LIBRARY_GROUP_GRID.ordinal,
				-> 1
				else -> total
			}
		}

		fun invalidateCache() {
			invalidateSpanGroupIndexCache()
			invalidateSpanIndexCache()
		}
	}
}

internal fun List<ListModel>.isLaunchContentAt(position: Int, latest: List<ListModel>): Boolean {
	val current = latest.getOrNull(position) ?: return false
	return when (val row = getOrNull(position)) {
		is MangaListModel, is LibraryGroupUiModel -> row.areItemsTheSame(current)
		is ErrorState -> row == current
		is EmptyState -> row == current && lastOrNull() !is LoadingFooter && latest.lastOrNull() !is LoadingFooter
		else -> false
	}
}
