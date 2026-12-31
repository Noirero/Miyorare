package org.koitharu.kotatsu.tracker.ui.feed

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.view.ActionMode
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.core.ui.BaseFragment
import org.koitharu.kotatsu.core.ui.miyorareViewPalette
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.ui.list.PaginationScrollListener
import org.koitharu.kotatsu.core.ui.list.RecyclerScrollKeeper
import org.koitharu.kotatsu.core.ui.util.RecyclerViewOwner
import org.koitharu.kotatsu.core.ui.util.ReversibleActionObserver
import org.koitharu.kotatsu.core.ui.widgets.TipView
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.consumeAll
import org.koitharu.kotatsu.core.util.ext.findAppCompatDelegate
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.databinding.FragmentListBinding
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.ui.adapter.MangaListListener
import org.koitharu.kotatsu.list.ui.adapter.TypedListSpacingDecoration
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.model.QuickFilter
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.tracker.ui.feed.adapter.FeedAdapter
import org.koitharu.kotatsu.tracker.ui.feed.adapter.FeedSwipeDecision
import org.koitharu.kotatsu.tracker.ui.feed.adapter.resolveFeedSwipeDecision
import org.koitharu.kotatsu.tracker.ui.feed.adapter.FeedSwipeCallback
import org.koitharu.kotatsu.tracker.ui.feed.model.FeedItem
import javax.inject.Inject

@AndroidEntryPoint
class FeedFragment :
	BaseFragment<FragmentListBinding>(),
	PaginationScrollListener.Callback,
	RecyclerViewOwner,
	MangaListListener,
	SwipeRefreshLayout.OnRefreshListener,
	ListSelectionController.Callback {

	@Inject
	lateinit var coil: ImageLoader
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var effects: VisualEffectPreferences

	private val viewModel by viewModels<FeedViewModel>()
	private var selectionController: ListSelectionController? = null
	private var itemTouchHelper: ItemTouchHelper? = null
	private var isSwipeEnabled = true

	override val recyclerView: RecyclerView?
		get() = viewBinding?.recyclerView

	override fun onCreateViewBinding(
		inflater: LayoutInflater,
		container: ViewGroup?,
	) = FragmentListBinding.inflate(inflater, container, false)

	override fun onViewBindingCreated(binding: FragmentListBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		selectionController = ListSelectionController(
			appCompatDelegate = checkNotNull(findAppCompatDelegate()),
			decoration = FeedSelectionDecoration(binding.root.context),
			registryOwner = this,
			callback = this,
		)
		val feedAdapter = FeedAdapter(
			listener = this,
			feedClickListener = object : OnListItemClickListener<FeedItem> {
				override fun onItemClick(item: FeedItem, view: View) {
					if (selectionController?.onItemClick(item.id) != true) {
						router.openDetails(item.toMangaWithOverride())
					}
				}

				override fun onItemLongClick(item: FeedItem, view: View): Boolean {
					return selectionController?.onItemLongClick(view, item.id) == true
				}
			},
			onTipClose = { viewModel.dismissGesturesTip() },
			onExpandClick = { item ->
				val controller = selectionController
				if (controller != null && controller.count > 0) {
					controller.onItemClick(item.id)
				} else {
					viewModel.toggleExpanded(item)
				}
			},
		)
		feedAdapter.addListListener { _, current ->
			// A read notification can disappear while Unread is selected. Keep only visible
			// selections after the adapter has committed the new query result.
			if (current.any { it is QuickFilter }) {
				selectionController?.let { controller ->
					val selected = controller.snapshot()
					val visible = current.filterIsInstance<FeedItem>().mapTo(HashSet()) { it.id }
					val retained = selected.intersect(visible)
					if (retained != selected) controller.replaceAll(retained)
				}
			}
		}
		val touchHelper = ItemTouchHelper(
			FeedSwipeCallback(binding.recyclerView.context) { item, isToggle ->
				when (resolveFeedSwipeDecision(isToggle, item.isUnread)) {
					FeedSwipeDecision.MARK_READ -> viewModel.markAsRead(item)
					FeedSwipeDecision.MARK_UNREAD -> viewModel.markAsUnread(item)
					FeedSwipeDecision.DELETE -> {
						feedAdapter.setItems(feedAdapter.items.filterNot { it is FeedItem && it.id == item.id })
						viewModel.remove(item)
					}
				}
			},
		)
		with(binding.recyclerView) {
			val paddingVertical = resources.getDimensionPixelSize(R.dimen.list_spacing_normal)
			setPadding(0, paddingVertical, 0, paddingVertical)
			layoutManager = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
			adapter = feedAdapter
			setHasFixedSize(true)
			addOnScrollListener(PaginationScrollListener(4, this@FeedFragment))
			addItemDecoration(TypedListSpacingDecoration(context, true))
			RecyclerScrollKeeper(this).attach()
			selectionController?.attachToRecyclerView(this)
		}
		itemTouchHelper = touchHelper
		viewModel.isSwipeGesturesEnabled.observe(viewLifecycleOwner) { isEnabled ->
			isSwipeEnabled = isEnabled
			updateSwipeAttachment()
		}
		binding.swipeRefreshLayout.setOnRefreshListener(this)
		addMenuProvider(FeedMenuProvider(binding.recyclerView, viewModel, router) {
			requireContext().miyorareViewPalette(settings, effects.level.value)
		})

		viewModel.content.observe(viewLifecycleOwner, feedAdapter)
		viewModel.onError.observeEvent(viewLifecycleOwner, SnackbarErrorObserver(binding.recyclerView, this))
		viewModel.onActionDone.observeEvent(viewLifecycleOwner, ReversibleActionObserver(binding.recyclerView))
		viewModel.isRunning.observe(viewLifecycleOwner, this::onIsTrackerRunningChanged)
	}

	override fun onPause() {
		super.onPause()
		viewModel.collapseAll()
	}

	override fun onDestroyView() {
		super.onDestroyView()
		selectionController = null
		itemTouchHelper = null
	}

	override fun onSelectionChanged(controller: ListSelectionController, count: Int) {
		viewBinding?.recyclerView?.invalidateItemDecorations()
		updateSwipeAttachment()
	}

	override fun onCreateActionMode(
		controller: ListSelectionController,
		menuInflater: MenuInflater,
		menu: Menu,
	): Boolean {
		menuInflater.inflate(R.menu.mode_feed, menu)
		return true
	}

	override fun onActionItemClicked(
		controller: ListSelectionController,
		mode: ActionMode?,
		item: MenuItem,
	): Boolean = when (item.itemId) {
		R.id.action_mark_read -> {
			viewModel.markAsRead(visibleSelection(controller))
			mode?.finish()
			true
		}
		R.id.action_mark_unread -> {
			viewModel.markAsUnread(visibleSelection(controller))
			mode?.finish()
			true
		}
		R.id.action_remove -> {
			viewModel.remove(visibleSelection(controller))
			mode?.finish()
			true
		}
		R.id.action_select_all -> {
			val ids = viewModel.content.value.mapNotNull { (it as? FeedItem)?.id }
			controller.replaceAll(ids)
			true
		}
		else -> false
	}

	private fun visibleSelection(controller: ListSelectionController): Set<Long> =
		controller.snapshot().intersect(viewModel.content.value.filterIsInstance<FeedItem>().mapTo(HashSet()) { it.id })

	private fun updateSwipeAttachment() {
		val attach = isSwipeEnabled && (selectionController?.count ?: 0) == 0
		itemTouchHelper?.attachToRecyclerView(if (attach) viewBinding?.recyclerView else null)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		val barsInsets = insets.getInsets(typeMask)
		val paddingVertical = resources.getDimensionPixelSize(R.dimen.list_spacing_normal)
		viewBinding?.recyclerView?.setPadding(
			left = barsInsets.left,
			top = paddingVertical,
			right = barsInsets.right,
			bottom = barsInsets.bottom + paddingVertical,
		)
		return insets.consumeAll(typeMask)
	}

	override fun onRefresh() {
		if (isPrivateWorkspace()) {
			viewBinding?.swipeRefreshLayout?.isRefreshing = false
		} else {
			viewModel.update()
		}
	}

	private fun isPrivateWorkspace(): Boolean = viewModel.favouriteSpace == FavouriteSpace.PRIVATE

	override fun onFilterOptionClick(option: ListFilterOption) {
		// Changing the result set must not carry a previous bulk-action selection into it.
		if (option == ListFilterOption.Macro.FEED_UNREAD) selectionController?.clear()
		viewModel.toggleFilterOption(option)
	}
	override fun onRetryClick(error: Throwable) = Unit
	override fun onFilterClick(view: View?) = Unit
	override fun onEmptyActionClick() = Unit
	override fun onPrimaryButtonClick(tipView: TipView) = Unit
	override fun onSecondaryButtonClick(tipView: TipView) = Unit

	override fun onListHeaderClick(item: ListHeader, view: View) {
		// Normal's feed header jumps to the global tracker surface. Private stays inside the
		// authenticated workspace instead of accidentally opening a Normal-only destination.
		if (!isPrivateWorkspace()) router.openMangaUpdates()
	}

	private fun onIsTrackerRunningChanged(isRunning: Boolean) {
		requireViewBinding().swipeRefreshLayout.isRefreshing = isRunning
		requireActivity().invalidateMenu()
	}

	override fun onScrolledToEnd() {
		viewModel.requestMoreItems()
	}

	override fun onItemClick(item: MangaListModel, view: View) {
		router.openDetails(item.toMangaWithOverride())
	}

	override fun onReadClick(manga: Manga, view: View) {
		router.openReader(manga, view)
	}

	override fun onTagClick(manga: Manga, tag: MangaTag, view: View) = Unit
}
