package org.koitharu.kotatsu.search.ui.multi

import android.content.Intent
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.google.android.material.badge.BadgeDrawable
import com.google.android.material.badge.BadgeUtils
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.AppRouter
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
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.size.DynamicItemSizeResolver
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.search.domain.LANGUAGE_OTHER
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.SearchSourceMode
import org.koitharu.kotatsu.search.ui.multi.adapter.SearchAdapter
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

@AndroidEntryPoint
class SearchActivity :
	BaseActivity<ActivitySearchBinding>(),
	MangaListListener,
	ListSelectionController.Callback {

	@Inject
	lateinit var settings: AppSettings

	private val viewModel by viewModels<SearchViewModel>()
	private lateinit var selectionController: ListSelectionController
	private var filterBadge: BadgeDrawable? = null
	private var actionJob: Job? = null
	private var renderGuard: ViewTreeObserver.OnPreDrawListener? = null
	private var visibleRenderEpoch: Long? = null
	private var committedRenderEpoch: Long? = null
	private var restoreScroll = true
	// SelectionController deliberately tracks logical IDs. Search must retain the exact selected
	// representation as well; a restored ID alone is not a physical/action authorization.
	private val selectedActionTargets = LinkedHashMap<Long, MangaListModel>()
	private var contextActionTarget: MangaListModel? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivitySearchBinding.inflate(layoutInflater))
		applySearchChrome()
		// A derived suggestion is not an explicit draft. Do not return its text to
		// an input that may no longer be authorized after a visibility change.
		intent.getStringExtra(AppRouter.KEY_GLOBAL_SEARCH_INPUT_SESSION)?.let { session ->
			setResult(RESULT_OK, Intent().putExtra(AppRouter.KEY_GLOBAL_SEARCH_INPUT_SESSION, session).apply {
				if (intent.getBooleanExtra(AppRouter.KEY_GLOBAL_SEARCH_EXPLICIT_INPUT, false)) {
					putExtra(AppRouter.KEY_QUERY, viewModel.query)
				}
			})
		}
		title = when (viewModel.kind) {
			SearchKind.SIMPLE,
			SearchKind.TITLE -> viewModel.query
			SearchKind.AUTHOR -> getString(R.string.inline_preference_pattern, getString(R.string.author), viewModel.query)
			SearchKind.TAG -> getString(R.string.inline_preference_pattern, getString(R.string.genre), viewModel.query)
		}

		val itemClickListener = OnListItemClickListener<SearchResultsListModel> { item, _ ->
			actionJob?.cancel()
			actionJob = lifecycleScope.launch {
				if (!viewModel.authorizeActionGroup(item)) return@launch
				if (!canDispatchAction()) return@launch
				viewModel.dispatchCurrentGroup(item) {
					if (item.source == LocalMangaSource) {
						item.listFilter?.let { router.openLocalSearchResults(viewModel.query, viewModel.kind, viewModel.isNovelScope, it, item.sortOrder) }
					} else if (item.listFilter == null) {
						router.openSearch(item.source, viewModel.query)
					} else {
						router.openList(item.source, item.listFilter, item.sortOrder)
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
			addItemDecoration(TypedListSpacingDecoration(this@SearchActivity, true))
			addItemDecoration(selectionDecoration)
			if (!viewModel.isLocalMore) {
				// The ViewModel keeps only in-memory logical anchors, not a persisted result list.
				isSaveEnabled = false
				addOnScrollListener(object : RecyclerView.OnScrollListener() {
					override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
						if (newState == RecyclerView.SCROLL_STATE_DRAGGING) restoreScroll = false
					}
				})
			}
		}
		installContentTabs()

		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		supportActionBar?.setSubtitle(if (viewModel.isLocalMore) R.string.local_files else R.string.search_results)
		if (viewModel.isLocalMore) {
			(viewBinding.searchFilterChips.parent as View).isVisible = false
		} else addMenuProvider(SearchMenuProvider(this, viewModel))
		viewBinding.statusBarScrim.background = StatusBarScrim.drawable(this)
		if (!viewModel.isLocalMore) viewBinding.toolbar.setOnClickListener { showSearchQueryDialog() }

		viewBinding.chipSearchMode.setOnClickListener { showSourceModeDialog() }
		viewBinding.chipLanguage.setOnClickListener { showLanguageDialog() }
		viewBinding.chipHasResults.setOnCheckedChangeListener { _, checked -> viewModel.setHasResultsOnly(checked) }
		viewBinding.chipFlatView.setOnCheckedChangeListener { _, checked -> viewModel.setFlatView(checked) }
		viewBinding.chipHideLibrary.setOnCheckedChangeListener { _, checked -> viewModel.setHideLibrary(checked) }
		viewBinding.chipResetFilters.setOnClickListener { viewModel.resetFilters() }

		viewModel.sourceMode.observe(this, ::updateSourceModeChip)
		viewModel.preferredLanguages.observe(this) { updateLanguageChip(it) }
		viewModel.hasResultsOnly.observe(this) { viewBinding.chipHasResults.isChecked = it }
		viewModel.flatView.observe(this) {
			viewBinding.chipFlatView.isChecked = it
			updateSearchSummary(viewModel.renderSnapshots.value)
		}
		viewModel.hideLibrary.observe(this) { viewBinding.chipHideLibrary.isChecked = it }
		viewModel.searchProgress.observe(this, ::updateProgress)
		viewModel.hasActiveFilters.observe(this, ::onActiveFiltersChanged)
		installRenderGuard(adapter)
		viewModel.renderSnapshots.observe(this) { snapshot ->
			val epoch = viewModel.renderEpochFor(snapshot.items)
			if (epoch == null || epoch != snapshot.epoch) {
				viewBinding.recyclerView.invalidate()
				return@observe
			}
			adapter.setItems(snapshot.items, Runnable {
				if (viewModel.isRenderEpochCurrent(epoch)) {
					// Equal-looking rows in a new epoch carry new authorization identities.
					// DiffUtil may skip their binds; require a fresh holder before the render
					// guard makes the new epoch actionable (including nested source rows).
					if (committedRenderEpoch != epoch && adapter.items.any { it is MangaListModel || it is SearchResultsListModel }) {
						adapter.notifyItemRangeChanged(0, adapter.itemCount)
					}
					restoreSectionScroll(adapter)
					committedRenderEpoch = epoch
					viewBinding.recyclerView.invalidate()
				}
			})
			updateSearchSummary(snapshot)
		}
		viewModel.onError.observeEvent(this, SnackbarErrorObserver(viewBinding.recyclerView, null))
	}

	private fun installContentTabs() {
		with(viewBinding.searchContentTabs) {
			isVisible = !viewModel.isLocalMore
			if (viewModel.isLocalMore) return
			addTab(newTab().setText(R.string.content_type_manga))
			addTab(newTab().setText(R.string.content_type_novel))
			getTabAt(if (viewModel.isNovelScope) 1 else 0)?.select()
			addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
				override fun onTabSelected(tab: TabLayout.Tab) {
					val novel = tab.position == 1
					if (novel == viewModel.isNovelScope) return
					rememberSectionScroll()
					restoreScroll = true
					actionJob?.cancel()
					contextActionTarget = null
					selectedActionTargets.clear()
					selectionController.clear()
					viewModel.selectScope(novel)
					viewBinding.recyclerView.invalidate()
				}

				override fun onTabUnselected(tab: TabLayout.Tab) = Unit
				override fun onTabReselected(tab: TabLayout.Tab) = Unit
			})
			viewModel.activeScope.observe(this@SearchActivity) { novel ->
				if (novel != viewModel.isNovelScope) return@observe
				val position = if (novel) 1 else 0
				if (selectedTabPosition != position) getTabAt(position)?.select()
			}
		}
	}

	private fun rememberSectionScroll() {
		if (viewModel.isLocalMore || restoreScroll || visibleRenderEpoch?.let(viewModel::isRenderEpochCurrent) != true) return
		val recycler = viewBinding.recyclerView
		val manager = recycler.layoutManager as? LinearLayoutManager ?: return
		val adapter = recycler.adapter as? SearchAdapter ?: return
		if (viewModel.renderEpochFor(adapter.items) != visibleRenderEpoch) return
		val position = manager.findFirstVisibleItemPosition()
		val row = manager.findViewByPosition(position) ?: return
		val item = adapter.items.getOrNull(position) ?: return
		viewModel.rememberScroll(SearchScrollAnchor(
			item.searchScrollKey(), position, manager.getDecoratedTop(row) - recycler.paddingTop,
		))
	}

	private fun restoreSectionScroll(adapter: SearchAdapter) {
		if (viewModel.isLocalMore || !restoreScroll) return
		val manager = viewBinding.recyclerView.layoutManager as? LinearLayoutManager ?: return
		val anchor = viewModel.scrollAnchor()
		if (anchor == null) {
			manager.scrollToPositionWithOffset(0, 0)
			restoreScroll = false
			return
		}
		val items = adapter.items
		val exact = if (anchor.key == null) -1 else items.indexOfFirst { it.searchScrollKey() == anchor.key }
		if (exact >= 0) {
			manager.scrollToPositionWithOffset(exact, anchor.offset)
			restoreScroll = false
		} else if (items.none { it is org.koitharu.kotatsu.list.ui.model.LoadingState ||
				it is org.koitharu.kotatsu.list.ui.model.LoadingFooter ||
				(it is SearchResultsListModel && it.isLoading) }) {
			// A removed or no-longer-authorized row cannot be restored. Anchor only to the
			// newly projected list, with the nearest surviving logical row or the top.
			val fallback = items.indices.filter { items[it].searchScrollKey() != null }
				.minByOrNull { kotlin.math.abs(it - anchor.position) } ?: 0
			manager.scrollToPositionWithOffset(fallback, 0)
			restoreScroll = false
		}
	}

	private fun installRenderGuard(adapter: SearchAdapter) {
		val recycler = viewBinding.recyclerView
		val transitionLoading = viewBinding.root.findViewById<View>(R.id.search_transition_loading)
		val originalAccessibility = recycler.importantForAccessibility
		fun conceal() {
			if (visibleRenderEpoch != null) {
				visibleRenderEpoch = null
				actionJob?.cancel()
				contextActionTarget = null
				selectionController.clear()
				recycler.itemAnimator?.endAnimations()
			}
			recycler.visibility = View.INVISIBLE
			recycler.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
			viewBinding.textViewSearchSummary.isVisible = false
			viewBinding.textViewSearchProgress.isVisible = false
			viewBinding.progressSearch.isVisible = false
			// A quarantined list cannot provide its own loading row. Keep a neutral,
			// already-laid-out loading surface visible without admitting any old content.
			transitionLoading.visibility = View.VISIBLE
		}
		conceal()
		renderGuard = ViewTreeObserver.OnPreDrawListener {
			val epoch = committedRenderEpoch
			val current = epoch != null && viewModel.isRenderEpochCurrent(epoch)
			if (!current || visibleRenderEpoch != epoch) {
				conceal()
				if (epoch != null && current && !recycler.hasPendingAdapterUpdates() &&
					viewModel.renderEpochFor(adapter.items) == epoch) {
					// Diff completion alone is not a render boundary. Drain disappearing holders
					// and wait until the new list has actually reached the layout.
					recycler.itemAnimator?.endAnimations()
					visibleRenderEpoch = epoch
					recycler.importantForAccessibility = originalAccessibility
					recycler.visibility = View.VISIBLE
					transitionLoading.visibility = View.INVISIBLE
					updateProgress(viewModel.searchProgress.value)
					updateSearchSummary(viewModel.renderSnapshots.value)
				}
			}
			true
		}.also { viewBinding.root.viewTreeObserver.addOnPreDrawListener(it) }
	}

	override fun onDestroy() {
		renderGuard?.let { guard ->
			viewBinding.root.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(guard)
		}
		renderGuard = null
		super.onDestroy()
	}

	private fun applySearchChrome() {
		val chrome = GlobalSearchChrome(viewBinding.root)
		with(viewBinding) {
			toolbar.background = chrome.toolbarBackground()
			toolbar.setTitleTextColor(chrome.onSurface)
			toolbar.setSubtitleTextColor(chrome.muted)
			searchContentTabs.setSelectedTabIndicatorColor(chrome.primary)
			searchContentTabs.setTabTextColors(chrome.muted, chrome.primary)
			chrome.styleChip(chipSearchMode)
			chrome.styleChip(chipLanguage, emphasized = true)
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

	private fun updateSearchSummary(snapshot: SearchViewModel.RenderSnapshot) {
		with(viewBinding.textViewSearchSummary) {
			setText(if (snapshot.allRemoteFailed) R.string.global_search_all_remote_failed else R.string.global_search_by_source)
			isVisible = visibleRenderEpoch == snapshot.epoch && viewModel.isRenderEpochCurrent(snapshot.epoch) &&
				(snapshot.allRemoteFailed || (!viewModel.flatView.value && snapshot.items.any { it is SearchResultsListModel }))
		}
	}

	private fun showSearchQueryDialog() {
		val editText = TextInputEditText(this).apply {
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
		replaceSearchSession(query, viewModel.kind, explicitInput = true)
		finish()
		return true
	}

	internal fun replaceSearchSession(
		query: String, kind: SearchKind,
		explicitInput: Boolean = intent.getBooleanExtra(AppRouter.KEY_GLOBAL_SEARCH_EXPLICIT_INPUT, false),
	) {
		val session = intent.getStringExtra(AppRouter.KEY_GLOBAL_SEARCH_INPUT_SESSION)
		router.openGlobalSearchSession(query, kind, viewModel.isNovelScope, session, explicitInput, forwardResult = session != null)
	}

	private fun showSourceModeDialog() {
		val modes = SearchSourceMode.entries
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

	private fun showLanguageDialog() {
		val languages = (viewModel.availableLanguages.value + viewModel.preferredLanguages.value)
			.distinct()
			.sorted()
		if (languages.isEmpty()) return
		val selected = viewModel.preferredLanguages.value.toMutableSet()
		val labels = languages.map(::languageLabel).toTypedArray()
		val checked = BooleanArray(languages.size) { languages[it] in selected }
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.search_filter_language)
			.setMultiChoiceItems(labels, checked) { _, which, isChecked ->
				if (isChecked) selected += languages[which] else selected -= languages[which]
			}
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(android.R.string.ok) { _, _ -> viewModel.setPreferredLanguages(selected) }
			.show()
	}

	private fun updateSourceModeChip(mode: SearchSourceMode) {
		viewBinding.chipSearchMode.setText(mode.labelRes())
		viewBinding.chipSearchMode.chipIcon = ContextCompat.getDrawable(this, when (mode) {
			SearchSourceMode.PINNED_ONLY -> R.drawable.ic_pin
			SearchSourceMode.PREFERRED_LANGUAGES -> R.drawable.ic_language
			SearchSourceMode.ALL_SOURCES -> R.drawable.ic_stacks
		})
	}

	private fun updateLanguageChip(languages: Set<String>) {
		val value = languages.sorted().joinToString(", ") { code ->
			if (code == LANGUAGE_OTHER) getString(R.string.search_language_other) else code.uppercase(Locale.ROOT)
		}
		viewBinding.chipLanguage.text = getString(R.string.search_filter_language_value, value)
	}

	private fun languageLabel(code: String): String {
		if (code == LANGUAGE_OTHER) return getString(R.string.search_language_other)
		val locale = Locale.forLanguageTag(code)
		val name = locale.getDisplayLanguage(Locale.getDefault()).ifBlank { code.uppercase(Locale.ROOT) }
		return "$name (${code.uppercase(Locale.ROOT)})"
	}

	private fun updateProgress(progress: GlobalSearchProgress) {
		val searching = visibleRenderEpoch?.let(viewModel::isRenderEpochCurrent) == true &&
			progress.total > 0 && progress.completed < progress.total
		viewBinding.textViewSearchProgress.isVisible = searching
		viewBinding.textViewSearchProgress.text = getString(
			R.string.global_search_progress_count, progress.completed, progress.total,
		)
		with(viewBinding.progressSearch) {
			isVisible = searching
			max = progress.total.coerceAtLeast(1)
			setProgressCompat(progress.completed, true)
		}
	}

	private fun SearchSourceMode.labelRes(): Int = when (this) {
		SearchSourceMode.PINNED_ONLY -> R.string.search_mode_pinned
		SearchSourceMode.PREFERRED_LANGUAGES -> R.string.search_mode_preferred_languages
		SearchSourceMode.ALL_SOURCES -> R.string.search_mode_all_sources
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

	private fun onActiveFiltersChanged(hasFilters: Boolean) {
		viewBinding.toolbar.post { applyFilterBadge(hasFilters) }
	}

	private fun applyFilterBadge(hasFilters: Boolean) {
		val item = viewBinding.toolbar.menu.findItem(R.id.action_search_kind) ?: return
		filterBadge?.let { BadgeUtils.detachBadgeDrawable(it, viewBinding.toolbar, R.id.action_search_kind) }
		filterBadge = if (hasFilters) {
			BadgeDrawable.createFromResource(this, R.xml.badge_search_filter).also {
				BadgeUtils.attachBadgeDrawable(it, viewBinding.toolbar, R.id.action_search_kind, viewBinding.toolbarContainer)
			}
		} else null
		item.icon?.mutate()?.setTint(
			MaterialColors.getColor(
				viewBinding.toolbar,
				if (hasFilters) appcompatR.attr.colorPrimary else materialR.attr.colorOnSurfaceVariant,
			),
		)
	}

	private fun canDispatchAction(): Boolean = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
		visibleRenderEpoch?.let(viewModel::isRenderEpochCurrent) == true

	private fun withAuthorizedItem(item: MangaListModel, view: View, action: () -> Unit) {
		actionJob?.cancel()
		actionJob = lifecycleScope.launch {
			if (viewModel.authorizeActionItems(listOf(item)).none { it === item }) return@launch
			if (!canDispatchAction() || !view.isAttachedToWindow) return@launch
			viewModel.dispatchCurrentItems(listOf(item), action)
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
		withAuthorizedItem(item, view) {
			selectOrDispatch(item) { router.openDetails(item.toMangaWithOverride()) }
		}
	}

	override fun onItemLongClick(item: MangaListModel, view: View): Boolean {
		withAuthorizedItem(item, view) {
			if (selectionController.useActionMode) selectedActionTargets[item.id] = item
			else contextActionTarget = item
			selectionController.onItemLongClick(view, item.id)
		}
		return true
	}

	override fun onItemContextClick(item: MangaListModel, view: View): Boolean {
		withAuthorizedItem(item, view) {
			contextActionTarget = item
			selectionController.onItemContextClick(view, item.id)
		}
		return true
	}

	override fun onReadModelClick(item: MangaListModel, view: View) {
		withAuthorizedItem(item, view) {
			selectOrDispatch(item) { router.openReader(item.toMangaWithOverride()) }
		}
	}

	override fun onReadClick(manga: Manga, view: View) {
		viewModel.findUnambiguousActionItem(manga)?.let { onReadModelClick(it, view) }
	}

	override fun onTagClick(manga: Manga, tag: MangaTag, view: View) {
		val item = viewModel.findUnambiguousActionItem(manga) ?: return
		withAuthorizedItem(item, view) {
			// Never leave the scoped destination through an unscoped Local tag catalog.
			if (viewModel.isLocalMore && tag.source == LocalMangaSource) return@withAuthorizedItem
			selectOrDispatch(item) { router.openList(tag) }
		}
	}

	override fun onResume() {
		super.onResume()
		viewModel.setSearchActive(true)
	}

	override fun onPause() {
		rememberSectionScroll()
		restoreScroll = true
		actionJob?.cancel()
		contextActionTarget = null
		viewModel.setSearchActive(false)
		super.onPause()
	}

	override fun onRetryClick(error: Throwable) = viewModel.retry()
	override fun onFilterOptionClick(option: ListFilterOption) = Unit
	override fun onFilterClick(view: View?) = Unit
	override fun onEmptyActionClick() = Unit
	override fun onListHeaderClick(item: ListHeader, view: View) = Unit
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
