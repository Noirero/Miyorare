package org.koitharu.kotatsu.search.ui.multi

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.activity.viewModels
import androidx.appcompat.view.ActionMode
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.badge.BadgeDrawable
import com.google.android.material.badge.BadgeUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.core.ui.applyNormalInputColors
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.ui.util.StatusBarScrim
import org.koitharu.kotatsu.core.ui.widgets.TipView
import org.koitharu.kotatsu.core.util.ShareHelper
import org.koitharu.kotatsu.core.util.ext.consumeAllSystemBarsInsets
import org.koitharu.kotatsu.core.util.ext.invalidateNestedItemDecorations
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.systemBarsInsets
import org.koitharu.kotatsu.databinding.ActivitySearchBinding
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.ui.MangaSelectionDecoration
import org.koitharu.kotatsu.list.ui.adapter.MangaListListener
import org.koitharu.kotatsu.list.ui.adapter.TypedListSpacingDecoration
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.size.DynamicItemSizeResolver
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.SearchSourceMode
import org.koitharu.kotatsu.search.ui.multi.adapter.SearchAdapter
import org.koitharu.kotatsu.remotelist.ui.CatalogViewport
import javax.inject.Inject
import kotlin.math.roundToInt

@AndroidEntryPoint
class SearchActivity :
	BaseActivity<ActivitySearchBinding>(),
	MangaListListener,
	ListSelectionController.Callback {

	@Inject
	lateinit var settings: AppSettings

	private val viewModel by viewModels<SearchViewModel>()
	private lateinit var selectionController: ListSelectionController
	private val chrome by lazy(LazyThreadSafetyMode.NONE) { GlobalSearchChrome(viewBinding.root) }
	private var filterBadge: BadgeDrawable? = null
	internal val filterBadgeColor: Int? get() = filterBadge?.backgroundColor
	private val refreshFilter = Runnable { applyFilterBadge(viewModel.hasActiveFilters.value) }
	private var actionJob: Job? = null
	private var viewport: CatalogViewport? = null
	private var committed: SearchViewModel.RenderSnapshot? = null
	private var submittedRenderEpoch: Long? = null
	private var submittedSnapshot: SearchViewModel.RenderSnapshot? = null
	private var visibilityPreDraw: ViewTreeObserver.OnPreDrawListener? = null
	internal var isReplacingSearch = false
		private set
	// SelectionController deliberately tracks logical IDs. Search must retain the exact selected
	// representation as well; a restored ID alone is not a physical/action authorization.
	private val selectedActionTargets = LinkedHashMap<Long, MangaListModel>()
	private var contextActionTarget: MangaListModel? = null
	private var actionEdit = PrivateFavouritesIsolation.normalEdits.value

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivitySearchBinding.inflate(layoutInflater))
		applySearchChrome()
		title = when (viewModel.kind) {
			SearchKind.SIMPLE,
			SearchKind.TITLE -> viewModel.query
			SearchKind.AUTHOR -> getString(R.string.inline_preference_pattern, getString(R.string.author), viewModel.query)
			SearchKind.TAG -> getString(R.string.inline_preference_pattern, getString(R.string.genre), viewModel.query)
		}

		val itemClickListener = OnListItemClickListener<SearchResultsListModel> { item, _ ->
			actionJob?.cancel()
			actionJob = lifecycleScope.launch {
				val current = viewModel.authorizeActionGroup(item) ?: return@launch
				if (!canDispatchAction()) return@launch
				viewModel.dispatchCurrentGroup(current) {
					if (current.source == LocalMangaSource) {
						current.listFilter?.let { router.openLocalSearchResults(viewModel.query, viewModel.kind, viewModel.isNovelScope, it, current.sortOrder) }
					} else {
						router.openRemoteSearchResults(current.source, viewModel.query, current.listFilter,
							current.sortOrder, viewModel.hideLibrary.value)
					}
				}
			}
		}
		val sizeResolver = DynamicItemSizeResolver(resources, this, settings, adjustWidth = true)
		val selectionDecoration = MangaSelectionDecoration(this)
		selectionController = ListSelectionController(
			appCompatDelegate = delegate,
			decoration = selectionDecoration,
			registryOwner = this,
			callback = this,
		)
		val adapter = SearchAdapter(
			listener = this,
			itemClickListener = itemClickListener,
			sizeResolver = sizeResolver,
			selectionDecoration = selectionDecoration,
		)
		with(viewBinding.recyclerView) {
			this.adapter = adapter
			setHasFixedSize(true)
			// Never animate a disappearing row across a scope/policy boundary.
			itemAnimator = null
			addItemDecoration(TypedListSpacingDecoration(this@SearchActivity, true))
			addItemDecoration(selectionDecoration)
		}

		if (!viewModel.isLocalMore) {
			viewport = CatalogViewport(viewBinding.recyclerView) { row ->
				(row as? SearchResultsListModel)?.let { CatalogViewport.Group(it.source.name to it.titleResId, it.list) }
			}
		}
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		supportActionBar?.setSubtitle(if (viewModel.isLocalMore) R.string.local_files else R.string.search_results)
		if (viewModel.isLocalMore) {
			(viewBinding.searchFilterChips.parent as View).isVisible = false
		} else addMenuProvider(SearchMenuProvider(this, viewModel))
		viewBinding.statusBarScrim.background = StatusBarScrim.drawable(this)
		if (!viewModel.isLocalMore) viewBinding.toolbar.setOnClickListener { if (!isReplacingSearch) showSearchQueryDialog() }
		bindContentType()

		viewBinding.chipSearchMode.setOnClickListener { showSourceModeDialog() }
		viewBinding.chipHasResults.setOnCheckedChangeListener { _, checked -> viewModel.setHasResultsOnly(checked) }
		viewBinding.chipFlatView.setOnCheckedChangeListener { _, checked -> viewModel.setFlatView(checked) }
		viewBinding.chipHideLibrary.setOnCheckedChangeListener { _, checked -> viewModel.setHideLibrary(checked) }
		viewBinding.chipResetFilters.setOnClickListener { viewModel.resetFilters() }

		viewModel.sourceMode.observe(this, ::updateSourceModeChip)
		viewModel.hasResultsOnly.observe(this) { viewBinding.chipHasResults.isChecked = it }
		viewModel.flatView.observe(this) {
			viewBinding.chipFlatView.isChecked = it
			updateSearchSummary(viewModel.list.value)
		}
		viewModel.hideLibrary.observe(this) { viewBinding.chipHideLibrary.isChecked = it }
		viewModel.hasActiveFilters.observe(this) { refreshFilterBadge() }
		visibilityPreDraw = ViewTreeObserver.OnPreDrawListener {
			val old = submittedSnapshot
			if (old == null) true else if (viewModel.isVisibilitySnapshotCurrent(old)) {
				if (committed?.items !== old.items || old.isolation.mutations != 0 ||
					!viewModel.isRenderEpochCurrent(old.epoch)) true
				else viewport?.beforeDraw(old.items, old.epoch, old.loading) {
					viewModel.isVisibilitySnapshotCurrent(old)
				} ?: true
			} else {
				val now = viewModel.currentRenderSnapshot()
				if (!viewModel.isRenderEpochCurrent(now.epoch)) true else {
					render(now)
					false
				}
			}
		}.also(viewBinding.recyclerView.viewTreeObserver::addOnPreDrawListener)
		viewModel.renderSnapshots.observe(this, ::render)
		PrivateFavouritesIsolation.normalEdits.observe(this) { edit ->
			if (actionEdit != edit) {
				actionEdit = edit
				actionJob?.cancel()
				contextActionTarget = null
				selectionController.clear()
			}
		}
		viewModel.onError.observeEvent(this, SnackbarErrorObserver(viewBinding.recyclerView, null))
	}

	private fun render(value: SearchViewModel.RenderSnapshot) {
		val snapshot = viewModel.currentRenderSnapshot(value)
		if (!viewModel.isRenderEpochCurrent(snapshot.epoch)) return
		val adapter = viewBinding.recyclerView.adapter as SearchAdapter
		val previous = submittedSnapshot
		val sameListing = previous != null && previous.epoch == snapshot.epoch &&
			previous.flat == snapshot.flat && previous.hasResultsOnly == snapshot.hasResultsOnly
		if (!sameListing) viewport?.cancel()
		val clearing = submittedRenderEpoch != snapshot.epoch ||
			(previous != null && (!viewModel.isVisibilitySnapshotCurrent(previous) ||
				previous.hideLibrary != snapshot.hideLibrary ||
				(previous.hideLibrary && previous.membership != snapshot.membership)) &&
				(previous.items != snapshot.items || adapter.items != snapshot.items))
		if (clearing) {
			if (sameListing) committed?.let { viewport?.capture(it.items, it.epoch) }
			committed = null
			// Replace invalidated rows in the same main-thread update; never hide the screen.
			selectionController.clear()
			adapter.clearForRenderEpoch()
		}
		submittedRenderEpoch = snapshot.epoch
		submittedSnapshot = snapshot
		if (clearing || previous?.items !== snapshot.items) {
			adapter.setItems(snapshot.items) {
				if (submittedSnapshot?.items === snapshot.items) committed = snapshot
			}
		}
		updateSearchSummary(snapshot.items)
		updateProgress(snapshot)
	}

	private fun bindContentType() {
		with(viewBinding.searchContentType) {
			isVisible = !viewModel.isLocalMore
			check(if (viewModel.isNovelScope) R.id.button_search_novel else R.id.button_search_manga)
			addOnButtonCheckedListener { _, checkedId, checked ->
				if (!checked || isReplacingSearch || viewModel.isLocalMore) return@addOnButtonCheckedListener
				val novel = checkedId == R.id.button_search_novel
				if (novel == viewModel.isNovelScope) return@addOnButtonCheckedListener
				selectionController.clear()
				viewport?.cancel()
				committed = null
				(viewBinding.recyclerView.adapter as SearchAdapter).clearForRenderEpoch()
				viewModel.setNovelScope(novel)
			}
		}
	}

	// Query/kind changes still open a new immutable search session. The process-wide execution
	// owner serializes the actual requests; UI navigation never waits for coroutine cleanup.
	internal fun replaceSearch(
		query: String,
		kind: SearchKind,
		novelScope: Boolean,
		afterLaunch: () -> Unit = { finish() },
	) {
		if (isReplacingSearch || isFinishing) return
		isReplacingSearch = true
		viewModel.setSearchActive(false)
		try {
			router.openSearch(query, kind, novelScope)
			afterLaunch()
		} catch (error: Exception) {
			isReplacingSearch = false
			viewModel.setSearchActive(true)
			throw error
		}
	}

	private fun applySearchChrome() {
		with(viewBinding) {
			chrome.styleSegments(searchContentType)
			toolbar.background = chrome.toolbarBackground()
			toolbar.setTitleTextColor(chrome.onSurface)
			toolbar.setSubtitleTextColor(chrome.muted)
			chrome.styleChip(chipSearchMode)
			chrome.styleChip(chipHasResults)
			chrome.styleChip(chipFlatView)
			chrome.styleChip(chipHideLibrary)
			chrome.styleChip(chipResetFilters)
			textViewSearchSummary.setTextColor(chrome.onSurface)
			textViewSearchSummary.compoundDrawableTintList = ColorStateList.valueOf(chrome.primary)
			textViewSearchProgress.setTextColor(chrome.muted)
			progressSearch.setIndicatorColor(chrome.primary)
		}
	}

	private fun updateSearchSummary(items: List<ListModel>) {
		viewBinding.textViewSearchSummary.isVisible =
			!viewModel.flatView.value && items.any { it is SearchResultsListModel }
	}

	private fun showSearchQueryDialog() {
		val editText = TextInputEditText(this).apply {
			applyNormalInputColors()
			setText(viewModel.query)
			setSelection(text?.length ?: 0)
			setSingleLine(true)
			inputType = InputType.TYPE_CLASS_TEXT
			imeOptions = EditorInfo.IME_ACTION_SEARCH
			setHint(R.string.search)
		}
		val padding = resources.getDimensionPixelOffset(R.dimen.margin_normal)
		val container = FrameLayout(this).apply {
			setPadding(padding, padding / 2, padding, 0)
			addView(
				editText,
				FrameLayout.LayoutParams(
					FrameLayout.LayoutParams.MATCH_PARENT,
					FrameLayout.LayoutParams.WRAP_CONTENT,
				),
			)
		}
		val dialog = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.search)
			.setView(container)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.search) { _, _ -> submitSearchQuery(editText.text) }
			.create()
		editText.setOnEditorActionListener { _, actionId, _ ->
			if (actionId == EditorInfo.IME_ACTION_SEARCH) {
				if (submitSearchQuery(editText.text)) dialog.dismiss()
				true
			} else {
				false
			}
		}
		dialog.setOnShowListener {
			editText.requestFocus()
			dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
		}
		dialog.show()
	}

	private fun submitSearchQuery(value: CharSequence?): Boolean {
		val query = value?.toString()?.trim().orEmpty()
		if (query.isEmpty()) return false
		if (query == viewModel.query) return true
		replaceSearch(query, viewModel.kind, viewModel.isNovelScope)
		return true
	}

	private fun showSourceModeDialog() {
		val modes = listOf(SearchSourceMode.ALL_SOURCES, SearchSourceMode.PINNED_ONLY)
		val labels = modes.map { mode -> getString(mode.labelRes()) }.toTypedArray()
		val checked = modes.indexOf(viewModel.sourceMode.value)
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.search_source_mode)
			.setSingleChoiceItems(labels, checked) { dialog, which ->
				viewModel.setSourceMode(modes[which])
				dialog.dismiss()
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun updateSourceModeChip(mode: SearchSourceMode) {
		viewBinding.chipSearchMode.setText(mode.labelRes())
		viewBinding.chipSearchMode.chipIcon = ContextCompat.getDrawable(this, when (mode) {
			SearchSourceMode.PINNED_ONLY -> R.drawable.ic_pin
			else -> R.drawable.ic_stacks
		})
	}

	private fun updateProgress(snapshot: SearchViewModel.RenderSnapshot) {
		val current = viewModel.isRenderEpochCurrent(snapshot.epoch)
		val progress = snapshot.progress
		val searching = current && snapshot.loading
		viewBinding.textViewSearchProgress.isVisible = searching && progress.total > 0
		viewBinding.textViewSearchProgress.text = getString(
			R.string.global_search_progress_count, progress.completed, progress.total,
		)
		with(viewBinding.progressSearch) {
			val indeterminate = progress.total == 0 || progress.completed == progress.total
			if (isIndeterminate != indeterminate) {
				isVisible = false
				isIndeterminate = indeterminate
			}
			isVisible = searching
			if (!indeterminate) {
				max = progress.total
				setProgressCompat(progress.completed, true)
			}
		}
	}

	private fun SearchSourceMode.labelRes(): Int = when (this) {
		SearchSourceMode.PINNED_ONLY -> R.string.search_mode_pinned
		else -> R.string.search_mode_all_sources
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val barsInsets = insets.systemBarsInsets
		viewBinding.toolbar.updatePadding(top = barsInsets.top, left = barsInsets.left, right = barsInsets.right)
		viewBinding.statusBarScrim.updateLayoutParams {
			height = if (settings.isStatusBarHidden) 0 else (barsInsets.top * StatusBarScrim.HEIGHT_FACTOR).roundToInt()
		}
		viewBinding.recyclerView.setPadding(
			barsInsets.left,
			0,
			barsInsets.right,
			barsInsets.bottom,
		)
		return insets.consumeAllSystemBarsInsets()
	}

	internal fun refreshFilterBadge() {
		// The action view is recreated on menu invalidation even when filters have not changed.
		viewBinding.toolbar.removeCallbacks(refreshFilter)
		viewBinding.toolbar.post(refreshFilter)
	}

	private fun applyFilterBadge(hasFilters: Boolean) {
		val item = viewBinding.toolbar.menu.findItem(R.id.action_search_kind) ?: return
		filterBadge?.let { BadgeUtils.detachBadgeDrawable(it, viewBinding.toolbar, R.id.action_search_kind) }
		filterBadge = if (hasFilters) {
			BadgeDrawable.createFromResource(this, R.xml.badge_search_filter).also {
				BadgeUtils.attachBadgeDrawable(it, viewBinding.toolbar, R.id.action_search_kind, viewBinding.toolbarContainer)
			}
		} else null
		chrome.styleFilter(item.icon, filterBadge, item.isEnabled)
	}

	private fun canDispatchAction(): Boolean = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
		actionEdit.mutations == 0 && actionEdit == PrivateFavouritesIsolation.normalEdits.value &&
		(submittedSnapshot?.membership?.edit ?: actionEdit) == actionEdit &&
		submittedRenderEpoch?.let(viewModel::isRenderEpochCurrent) == true

	private fun withAuthorizedItem(item: MangaListModel, view: View, action: (MangaListModel) -> Unit) {
		actionJob?.cancel()
		actionJob = lifecycleScope.launch {
			val current = viewModel.authorizeActionItems(listOf(item)).firstOrNull() ?: return@launch
			if (!canDispatchAction() || !view.isAttachedToWindow) return@launch
			viewModel.dispatchCurrentItems(listOf(current)) { action(current) }
		}
	}

	private fun selectOrDispatch(item: MangaListModel, action: () -> Unit) {
		selectedActionTargets[item.id] = item
		if (!selectionController.onItemClick(item.id)) {
			selectedActionTargets.remove(item.id)
			action()
		}
	}

	override fun onItemClick(item: MangaListModel, view: View) {
		withAuthorizedItem(item, view) { current ->
			selectOrDispatch(current) {
				val group = committed?.items?.filterIsInstance<SearchResultsListModel>()
					?.firstOrNull { result -> result.list.any { it === item } }
				viewport?.opening(current.id, group?.let { it.source.name to it.titleResId })
				router.openDetails(current.toMangaWithOverride())
			}
		}
	}

	override fun onItemLongClick(item: MangaListModel, view: View): Boolean {
		withAuthorizedItem(item, view) { current ->
			if (selectionController.useActionMode) selectedActionTargets[current.id] = current
			else contextActionTarget = current
			selectionController.onItemLongClick(view, current.id)
		}
		return true
	}

	override fun onItemContextClick(item: MangaListModel, view: View): Boolean {
		withAuthorizedItem(item, view) { current ->
			contextActionTarget = current
			selectionController.onItemContextClick(view, current.id)
		}
		return true
	}

	override fun onReadModelClick(item: MangaListModel, view: View) {
		withAuthorizedItem(item, view) { current ->
			selectOrDispatch(current) { router.openReader(current.toMangaWithOverride()) }
		}
	}

	override fun onReadClick(manga: Manga, view: View) {
		viewModel.findUnambiguousActionItem(manga)?.let { onReadModelClick(it, view) }
	}

	override fun onTagClick(manga: Manga, tag: MangaTag, view: View) {
		val item = viewModel.findUnambiguousActionItem(manga) ?: return
		withAuthorizedItem(item, view) { current ->
			// Never leave the scoped destination through an unscoped Local tag catalog.
			if (viewModel.isLocalMore && tag.source == LocalMangaSource) return@withAuthorizedItem
			selectOrDispatch(current) { router.openList(tag) }
		}
	}

	override fun onResume() {
		super.onResume()
		isReplacingSearch = false
		viewModel.setSearchActive(true)
		render(viewModel.currentRenderSnapshot())
	}

	override fun onDestroy() {
		visibilityPreDraw?.let { listener ->
			viewBinding.recyclerView.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
		}
		viewport?.detach()
		viewport = null
		committed = null
		visibilityPreDraw = null
		super.onDestroy()
	}

	override fun onPause() {
		actionJob?.cancel()
		contextActionTarget = null
		selectionController.clear()
		// Details, Reader and configuration changes do not end the search session.
		// Keep the selected scope's execution and committed frame, as on ordinary
		// navigation. Actual replacement/finish and ViewModel cleanup retire it.
		if (isFinishing || isReplacingSearch) {
			viewModel.setSearchActive(false)
		}
		super.onPause()
	}

	override fun onRetryClick(error: Throwable) = viewModel.retry()
	override fun onFilterOptionClick(option: ListFilterOption) = Unit
	override fun onFilterClick(view: View?) = Unit
	override fun onEmptyActionClick() = Unit
	override fun onListHeaderClick(item: ListHeader, view: View) {
		if (item.payload != SearchViewModel.SHOW_LIBRARY || !canDispatchAction()) return
		val snapshot = submittedSnapshot ?: return
		if (snapshot.hideLibrary && viewModel.isVisibilitySnapshotCurrent(snapshot) &&
			snapshot.items.any { it == item }) viewModel.setHideLibrary(false)
	}
	override fun onFooterButtonClick() {
		if (canDispatchAction()) viewModel.loadMoreLocal()
	}
	override fun onPrimaryButtonClick(tipView: TipView) = Unit
	override fun onSecondaryButtonClick(tipView: TipView) = Unit

	override fun onSelectionChanged(controller: ListSelectionController, count: Int) {
		val ids = controller.snapshot()
		selectedActionTargets.keys.retainAll(ids)
		if (count > 0 && ids.any { it !in selectedActionTargets }) {
			// An ID-only restored selection has lost its result/physical provenance.
			controller.clear()
			return
		}
		viewBinding.recyclerView.invalidateNestedItemDecorations()
	}

	override fun onCreateActionMode(
		controller: ListSelectionController,
		menuInflater: MenuInflater,
		menu: Menu,
	): Boolean {
		menuInflater.inflate(R.menu.mode_remote, menu)
		return true
	}

	override fun onPrepareActionMode(
		controller: ListSelectionController,
		mode: ActionMode?,
		menu: Menu,
	): Boolean {
		mode?.title = controller.count.toString()
		menu.findItem(R.id.action_open_browser)?.isEnabled = controller.count == 1
		return true
	}

	override fun onActionItemClicked(controller: ListSelectionController, mode: ActionMode?, item: MenuItem): Boolean {
		val action = item.itemId
		if (action != R.id.action_share && action != R.id.action_favourite &&
			action != R.id.action_save && action != R.id.action_open_browser) return false
		val ids = controller.snapshot()
		val captured = if (mode == null) {
			listOfNotNull(contextActionTarget?.takeIf { it.id in ids })
		} else {
			ids.mapNotNull { selectedActionTargets[it] }
		}
		contextActionTarget = null
		mode?.finish()
		actionJob?.cancel()
		actionJob = lifecycleScope.launch {
			val authorized = viewModel.authorizeActionItems(captured).filter(viewModel::isCurrentActionItem)
			if (!canDispatchAction() || authorized.isEmpty()) return@launch
			val mangas = authorized.mapTo(LinkedHashSet()) { it.manga }
			viewModel.dispatchCurrentItems(authorized) {
				when (action) {
					R.id.action_share -> ShareHelper(this@SearchActivity).shareMangaLinks(mangas)
					R.id.action_favourite -> router.showFavoriteDialog(mangas)
					R.id.action_save -> router.showDownloadDialog(mangas, viewBinding.recyclerView)
					R.id.action_open_browser -> mangas.singleOrNull()?.let(router::openBrowser)
				}
			}
		}
		return true
	}

}
