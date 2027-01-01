package org.koitharu.kotatsu.explore.ui

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.ui.applyNormalFieldColors
import org.koitharu.kotatsu.core.ui.applyNormalInputColors
import org.koitharu.kotatsu.explore.ui.model.RecommendationsItem
import org.koitharu.kotatsu.explore.ui.model.ExploreButtons
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.ui.model.ListModel
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.badge.BadgeDrawable
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.search.SearchBar
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.tabs.TabLayoutMediator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.core.ui.BaseFragment
import org.koitharu.kotatsu.core.ui.MiyorareViewPalette
import org.koitharu.kotatsu.core.ui.explicitPrivateViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.dialog.BigButtonsAlertDialog
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.ui.util.ActionModeListener
import org.koitharu.kotatsu.core.ui.util.ReversibleActionObserver
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.consumeAllSystemBarsInsets
import org.koitharu.kotatsu.core.util.ext.findAppCompatDelegate
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.recyclerView
import org.koitharu.kotatsu.core.util.ext.setTabsEnabled
import org.koitharu.kotatsu.core.util.ext.systemBarsInsets
import org.koitharu.kotatsu.databinding.FragmentExploreBinding
import org.koitharu.kotatsu.explore.data.ExploreContentClass
import org.koitharu.kotatsu.explore.data.ExploreContentFilter
import org.koitharu.kotatsu.explore.data.MihonSourceFilterEntry
import org.koitharu.kotatsu.explore.ui.adapter.ExploreAdapter
import org.koitharu.kotatsu.explore.ui.adapter.ExploreListEventListener
import org.koitharu.kotatsu.explore.ui.model.MangaSourceItem
import org.koitharu.kotatsu.extensions.runtime.getExternalExtensionLangCode
import org.koitharu.kotatsu.extensions.runtime.getExternalExtensionLanguageDisplayName
import org.koitharu.kotatsu.list.ui.adapter.TypedListSpacingDecoration
import org.koitharu.kotatsu.list.ui.adapter.bindBadge
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.main.ui.installSharedSearchBarOwner
import org.koitharu.kotatsu.main.ui.ownsSharedSearchBar
import org.koitharu.kotatsu.main.ui.releaseSharedSearchBarOwner
import org.koitharu.kotatsu.parsers.model.Manga
import java.util.Locale
import javax.inject.Inject
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

@AndroidEntryPoint
class ExploreFragment :
	BaseFragment<FragmentExploreBinding>(),
	ActionModeListener,
	ExploreListEventListener,
	OnListItemClickListener<MangaSourceItem>, ListSelectionController.Callback {

	@Inject lateinit var settings: AppSettings
	@Inject lateinit var visualEffectPreferences: VisualEffectPreferences
	@Inject lateinit var imageLoader: coil3.ImageLoader

	private var showcase: ShowcasePanel? = null
	private lateinit var showcaseNavigation: ShowcaseNavigation

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		showcaseNavigation = ShowcaseNavigation(savedInstanceState?.getBundle("explore.showcase"))
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		outState.putBundle("explore.showcase", showcaseNavigation.save())
	}

	private val viewModel by viewModels<ExploreViewModel>()

	internal val globalSearchNovelScope: Boolean?
		get() = viewBinding?.pager?.currentItem?.let { it == 1 }
	private var sourceSelectionController: ListSelectionController? = null
	private var manageBadge: BadgeDrawable? = null
	private var tabsMediator: TabLayoutMediator? = null
	private var pageChangeCallback: ViewPager2.OnPageChangeCallback? = null
	private var sourceFilterDialogOpenPending = false
	private var sourceSearchField: AppCompatEditText? = null
	private var sourceSearchBackCallback: OnBackPressedCallback? = null
	private var recommendationPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null

	/** Query of the live source-search session, or null when no session is active. The session
	 * survives leaving Explore (e.g. opening a source's list) and ends only when the user closes
	 * the search; [sourceSearchField] is merely its currently installed input row. */
	private var sourceSearchSessionQuery: String? = null

	/** Page lists, indexed by page position. Both are created up-front by the pager. */
	private val pages = arrayOfNulls<RecyclerView>(2)
	private var barsInsets: Insets = Insets.NONE

	private data class SourceFilterState(
		val sourceStates: Map<Long, Boolean>,
		val languageStates: Map<String, Boolean>,
	)

	private data class SourceFilterRow(
		val sourceId: Long,
		val label: String,
		val normalizedName: String,
	)

	private class SourceFilterAdapter(
		private val sourceStates: MutableMap<Long, Boolean>,
		private val rowPadding: Int,
		private val palette: MiyorareViewPalette?,
		private val onStateChanged: () -> Unit,
	) : RecyclerView.Adapter<SourceFilterAdapter.Holder>() {

		private var items: List<SourceFilterRow> = emptyList()

		fun submitList(value: List<SourceFilterRow>) {
			items = value
			notifyDataSetChanged()
		}

		fun refreshChecks() {
			notifyItemRangeChanged(0, itemCount)
		}

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
			val toggle = SwitchMaterial(parent.context).apply {
				applySourceFilterModernColors(palette)
				layoutParams = RecyclerView.LayoutParams(
					ViewGroup.LayoutParams.MATCH_PARENT,
					ViewGroup.LayoutParams.WRAP_CONTENT,
				)
				setPadding(0, rowPadding / 2, 0, rowPadding / 2)
			}
			return Holder(toggle)
		}

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val item = items[position]
			holder.toggle.setOnCheckedChangeListener(null)
			holder.toggle.text = item.label
			holder.toggle.isChecked = sourceStates[item.sourceId] != false
			holder.toggle.jumpDrawablesToCurrentState()
			holder.toggle.setOnCheckedChangeListener { _, checked ->
				if (sourceStates[item.sourceId] != checked) {
					sourceStates[item.sourceId] = checked
					onStateChanged()
				}
			}
		}

		override fun getItemCount(): Int = items.size

		class Holder(val toggle: SwitchMaterial) : RecyclerView.ViewHolder(toggle)
	}

	override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?): FragmentExploreBinding {
		return FragmentExploreBinding.inflate(inflater, container, false)
	}

	override fun onViewBindingCreated(binding: FragmentExploreBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		sourceSelectionController = ListSelectionController(
			appCompatDelegate = checkNotNull(findAppCompatDelegate()),
			decoration = SourceSelectionDecoration(binding.root.context),
			registryOwner = this,
			callback = this,
		)
		val header = binding.header
		if (arguments?.getInt(EXTRA_FAVOURITE_SPACE) != FavouriteSpace.PRIVATE.dbValue) {
			header.bindContinue(
				viewLifecycleOwner, viewModel.continueShelf, viewModel::isCurrentContinue, settings,
			) { router.openDetails(it) }
			showcase = ShowcasePanel(
				binding, viewLifecycleOwner, viewModel.showcaseData, viewModel::isCurrentShowcase,
				imageLoader, requireActivity().onBackPressedDispatcher, showcaseNavigation,
				onEntered = {
					viewModel.preferredPicksLanguage.value =
						(pages[binding.pager.currentItem]?.adapter as? ExploreAdapter)?.selectedLanguage
					if (sourceSearchSessionQuery?.isBlank() == true) closeSourceSearch()
				},
				onActiveChanged = { active -> (activity as? MainActivity)?.setShowcaseActive(active) },
				onSettings = { router.openSettings() },
				onOverflow = { anchor -> (activity as? MainActivity)?.showMainOverflowMenu(anchor) },
			) {
				router.openDetails(it)
			}
		}
		val headerAdapter = ExploreAdapter(
			this,
			this,
			mangaClickListener = { manga, _ -> viewModel.resolveSuggestion(manga)?.let { router.openDetails(it) } },
			onTipClose = { viewModel.dismissLanguageTip() },
		)
		with(header.recyclerViewHeader) {
			adapter = headerAdapter
			layoutManager = LinearLayoutManager(context)
			addItemDecoration(TypedListSpacingDecoration(context, false))
		}
		header.buttonManage.setOnClickListener { router.openSourcesCatalog(isExternalOnly = true) }
		header.buttonContentFilterNsfw.isVisible = viewModel.isNsfwVisible.value
		header.toggleContentFilter.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if (!isChecked) return@addOnButtonCheckedListener
			val filter = when (checkedId) {
				R.id.button_content_filter_sfw -> ExploreContentFilter.SFW
				R.id.button_content_filter_nsfw -> ExploreContentFilter.NSFW
				else -> ExploreContentFilter.ALL
			}
			if (viewModel.contentFilter.value != filter) {
				viewModel.setContentFilter(filter)
			}
		}

		binding.pager.adapter = ExploreSourcesPagerAdapter(::onPageCreated)
		binding.pager.offscreenPageLimit = 1
		pageChangeCallback = object : ViewPager2.OnPageChangeCallback() {
			override fun onPageSelected(position: Int) {
				updateStickyLanguageHeader(pages.getOrNull(position))
			}
		}.also(binding.pager::registerOnPageChangeCallback)
		// The pager's internal RecyclerView only handles horizontal paging and does not need to join the
		// vertical nested-scroll chain. The page RecyclerViews below remain nested-scrolling children so
		// the outer Explore header can move away first and the source list can continue scrolling lazily.
		binding.pager.recyclerView?.isNestedScrollingEnabled = false
		// Bound the pager to the real host viewport, not the physical display. Root height follows
		// split-screen, landscape, freeform windows and IME resize, while still preventing an
		// UNSPECIFIED-height RecyclerView from inflating the complete source list.
		// The page scrolls below a second, collapsible AppBarLayout. Its bottom can extend
		// past the fragment independently of the main navigation inset.
		binding.exploreAppBar.addOnOffsetChangedListener(AppBarLayout.OnOffsetChangedListener { _, _ ->
			binding.pagerContainer.post {
				if (viewBinding === binding) pages.forEach { it?.let(::applyExplorePageInsets) }
			}
		})
		binding.root.doOnLayout { viewport ->
			val viewportHeight = viewport.height.coerceAtLeast(1)
			if (binding.pager.layoutParams.height != viewportHeight) {
				binding.pager.updateLayoutParams { height = viewportHeight }
			}
			pages.forEach { page -> page?.post { applyExplorePageInsets(page) } }
		}
		tabsMediator = TabLayoutMediator(header.tabsKind, binding.pager) { tab, position ->
			tab.setText(if (position == 1) R.string.store_kind_novel else R.string.store_kind_manga)
		}.also { it.attach() }
		actionModeDelegate.addListener(this)
		sourceSearchBackCallback = object : OnBackPressedCallback(false) {
			override fun handleOnBackPressed() = closeSourceSearch()
		}.also { requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, it) }
		addMenuProvider(ExploreMenuProvider(router, viewModel, ::toggleSourceSearch, ::showSourceFilterDialog) {
			showcaseNavigation.opened
		})
		// Guard both the displayed and pending header diff. Preserve the quick actions.
		var submitted: List<ListModel> = emptyList()
		fun isCurrent(rows: List<ListModel>) =
			rows.filterIsInstance<RecommendationsItem>().all(viewModel::isCurrentRecommendation)
		fun renderHeader(rows: List<ListModel>) {
			if (!isCurrent(submitted) || !isCurrent(headerAdapter.items)) {
				headerAdapter.clearForDiscoveryRevision()
			}
			submitted = if (isCurrent(rows)) rows else listOf(ExploreButtons)
			headerAdapter.items = submitted
		}
		binding.header.recyclerViewHeader.itemAnimator = null
		recommendationPreDrawListener = ViewTreeObserver.OnPreDrawListener {
			if (isCurrent(submitted) && isCurrent(headerAdapter.items)) true else {
				renderHeader(viewModel.headerContent.value)
				false
			}
		}.also(binding.header.recyclerViewHeader.viewTreeObserver::addOnPreDrawListener)
		PrivateFavouritesIsolation.searchRevision.observe(viewLifecycleOwner) {
			if (!isCurrent(submitted) || !isCurrent(headerAdapter.items)) renderHeader(viewModel.headerContent.value)
		}
		viewModel.headerContent.observe(viewLifecycleOwner, ::renderHeader)
		viewModel.contentFilter.observe(viewLifecycleOwner) { filter ->
			val checkedId = when (filter) {
				ExploreContentFilter.SFW -> R.id.button_content_filter_sfw
				ExploreContentFilter.NSFW -> R.id.button_content_filter_nsfw
				ExploreContentFilter.ALL -> R.id.button_content_filter_all
			}
			if (header.toggleContentFilter.checkedButtonId != checkedId) {
				header.toggleContentFilter.check(checkedId)
			}
		}
		viewModel.isNsfwVisible.observe(viewLifecycleOwner) { isVisible ->
			header.buttonContentFilterNsfw.isVisible = isVisible
			if (!isVisible && header.toggleContentFilter.checkedButtonId == R.id.button_content_filter_nsfw) {
				header.toggleContentFilter.check(R.id.button_content_filter_all)
			}
		}
		viewModel.contentState.observe(viewLifecycleOwner) {
			resetSourcePageScrollPositions()
		}
		viewModel.hasExtensionUpdates.observe(viewLifecycleOwner) { hasUpdates ->
			manageBadge = header.buttonManage.bindBadge(manageBadge, if (hasUpdates) "" else null)
		}
		viewModel.onError.observeEvent(viewLifecycleOwner, SnackbarErrorObserver(binding.pager, this))
		viewModel.onOpenManga.observeEvent(viewLifecycleOwner, ::onOpenManga)
		viewModel.onActionDone.observeEvent(viewLifecycleOwner, ReversibleActionObserver(binding.pager))
		viewModel.onShowSuggestionsTip.observeEvent(viewLifecycleOwner) {
			showSuggestionsTip()
		}
		if (settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN) {
			visualEffectPreferences.level.observe(viewLifecycleOwner) { level ->
				applyModernExploreVisuals(binding, level)
			}
		}
	}

	private fun onPageCreated(recyclerView: RecyclerView, isNovel: Boolean) {
		val pageIndex = if (isNovel) 1 else 0
		val adapter = ExploreAdapter(
			this,
			this,
			mangaClickListener = { manga, _ -> router.openDetails(manga) },
			bindRail = showcase?.let { it::bindEntry },
			onTipClose = { viewModel.dismissLanguageTip() },
		)
		with(recyclerView) {
			this.adapter = adapter
			addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
				val manager = layoutManager as? GridLayoutManager ?: return@addOnLayoutChangeListener
				val columns = resolveExploreGridColumns() ?: return@addOnLayoutChangeListener
				if (manager.spanCount != columns) {
					manager.spanCount = columns
					manager.spanSizeLookup.invalidateSpanGroupIndexCache()
				}
			}
			addItemDecoration(TypedListSpacingDecoration(context, false))
			checkNotNull(sourceSelectionController).attachToRecyclerView(this)
			isNestedScrollingEnabled = true
			applyLayoutManager(viewModel.sourceMode.value.usesGrid)
			applyExplorePageInsets(this)
			addOnScrollListener(object : RecyclerView.OnScrollListener() {
				override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
					if (viewBinding?.pager?.currentItem == pageIndex) {
						updateStickyLanguageHeader(recyclerView)
					}
				}
			})
		}
		pages[pageIndex] = recyclerView
		adapter.onSourceItemsCommitted = {
			recyclerView.post {
				if (pages[pageIndex] === recyclerView) {
					applyExplorePageInsets(recyclerView)
					if (viewBinding?.pager?.currentItem == pageIndex) {
						updateStickyLanguageHeader(recyclerView)
					}
				}
			}
		}
		adapter.sourcesExpanded = settings.isExploreSourcesExpanded
		adapter.setSourceQuery(sourceSearchSessionQuery.orEmpty())
		viewModel.sourceMode.observe(viewLifecycleOwner) { mode ->
			adapter.sourceMode = mode
			recyclerView.applyLayoutManager(mode.usesGrid)
		}
		viewModel.sources.observe(viewLifecycleOwner) { content ->
			adapter.submitSourceItems(content[isNovel])
		}
	}

	internal fun toggleSourceSearch() {
		if (showcaseNavigation.opened) return
		if (sourceSearchSessionQuery != null) {
			closeSourceSearch()
			return
		}
		openSourceSearch(initialQuery = "", showKeyboard = true)
	}

	private fun openSourceSearch(initialQuery: String, showKeyboard: Boolean) {
		if (isHidden || !isResumed) return
		val host = activity as? MainActivity
		val bar = host?.findViewById<SearchBar>(R.id.search_bar)
		// Private Explore has its own app bar and no shared MainActivity search slot.
		val parent = when {
			bar != null -> bar.parent as? LinearLayout
			arguments?.getInt(EXTRA_FAVOURITE_SPACE) == FavouriteSpace.PRIVATE.dbValue -> viewBinding?.exploreAppBar
			else -> null
		} ?: return
		val context = bar?.context ?: parent.context
		val density = context.resources.displayMetrics.density
		val palette = if (bar == null) context.miyorareViewPaletteFromPreferences(privateFavourites = true) else null
		val inputColor = bar?.textView?.currentTextColor ?: palette?.onSurface
			?: context.getThemeColor(materialR.attr.colorOnSurface)
		val field = AppCompatEditText(context).apply {
			layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
			hint = getString(R.string.explore_search_sources)
			setTextColor(inputColor)
			if (bar != null) {
				setHintTextColor(bar.textView.currentHintTextColor)
				setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, bar.textView.textSize)
			} else {
				isSaveEnabled = false
				importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
				imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
				setHintTextColor(palette?.onSurfaceVariant ?: context.getThemeColor(materialR.attr.colorOnSurfaceVariant))
				compoundDrawableTintList = hintTextColors
				val accent = palette?.primary ?: context.getThemeColor(appcompatR.attr.colorPrimary)
				highlightColor = ColorUtils.setAlphaComponent(accent, 56)
				if (android.os.Build.VERSION.SDK_INT >= 29) {
					textCursorDrawable = textCursorDrawable?.mutate()?.apply { setTint(accent) }
				}
			}
			setSingleLine(true)
			background = null
			setPadding(0, 0, 0, 0)
			setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
			compoundDrawablePadding = resources.getDimensionPixelOffset(R.dimen.margin_small)
		}
		val clearButton = AppCompatImageButton(context).apply {
			val size = (48 * density).toInt()
			layoutParams = LinearLayout.LayoutParams(size, size)
			background = null
			setImageResource(R.drawable.ic_close)
			imageTintList = ColorStateList.valueOf(inputColor)
			contentDescription = getString(R.string.clear)
			isVisible = false
			setOnClickListener { field.text?.clear() }
		}
		val searchRow = LinearLayout(context).apply {
			if (bar != null) {
				layoutParams = LinearLayout.LayoutParams(bar.layoutParams as LinearLayout.LayoutParams)
				background = bar.background?.constantState?.newDrawable(resources)?.mutate()
			} else {
				layoutParams = AppBarLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
					.apply { scrollFlags = 0 }
				setBackgroundColor(palette?.surfaceContainerLow ?: context.getThemeColor(materialR.attr.colorSurface))
			}
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = (bar?.height ?: 0).coerceAtLeast((48 * density).toInt())
			setPaddingRelative((16 * density).toInt(), 0, 0, 0)
			addView(field)
			addView(clearButton)
		}
		field.doAfterTextChanged { text ->
			if (sourceSearchField === field) {
				clearButton.isVisible = !text.isNullOrEmpty()
				if (sourceSearchSessionQuery != null) {
					sourceSearchSessionQuery = text?.toString().orEmpty()
				}
				applySourceQuery(text?.toString().orEmpty())
			}
		}
		host?.installSharedSearchBarOwner(this, getString(R.string.explore_search_sources)) { focusSourceSearch() }
		sourceSearchField = field
		sourceSearchSessionQuery = initialQuery
		if (initialQuery.isNotEmpty()) {
			field.setText(initialQuery)
			field.setSelection(initialQuery.length)
		}
		parent.addView(searchRow, if (bar == null) parent.childCount else parent.indexOfChild(bar) + 1)
		bar?.isVisible = false
		sourceSearchBackCallback?.isEnabled = true
		activity?.findViewById<AppBarLayout>(R.id.appbar)?.setExpanded(true, false)
		viewBinding?.exploreAppBar?.setExpanded(true, false)
		resetSourcePageScrollPositions()
		if (showKeyboard) focusSourceSearch()
	}

	internal fun focusSourceSearch(): Boolean {
		val field = sourceSearchField ?: return false
		field.requestFocus()
		field.post {
			if (sourceSearchField === field && field.isShown && field.hasFocus()) {
				(field.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
					?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
			}
		}
		return true
	}

	/** Ends the search session: the input row is removed and the source filter is cleared. */
	private fun closeSourceSearch() {
		if (sourceSearchSessionQuery == null) return
		sourceSearchSessionQuery = null
		suspendSourceSearch()
		applySourceQuery("")
	}

	/** Removes the input row without ending the session; the row is reinstalled with its
	 * query when Explore becomes visible again, so the search survives trips into a
	 * source's list or another tab. */
	private fun suspendSourceSearch() {
		val field = sourceSearchField ?: return
		sourceSearchField = null
		sourceSearchBackCallback?.isEnabled = false
		(field.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
			?.hideSoftInputFromWindow(field.windowToken, 0)
		val searchRow = field.parent as? View
		(searchRow?.parent as? ViewGroup)?.removeView(searchRow)
		val host = activity as? MainActivity
		if (host != null && host.ownsSharedSearchBar(this)) {
			host.findViewById<SearchBar>(R.id.search_bar)?.isVisible = true
			host.releaseSharedSearchBarOwner(this)
		}
	}

	private fun restoreSourceSearch() {
		val query = sourceSearchSessionQuery ?: return
		if (sourceSearchField != null) return
		view?.post {
			if (sourceSearchSessionQuery == query && sourceSearchField == null && !isHidden && isResumed) {
				openSourceSearch(initialQuery = query, showKeyboard = false)
			}
		}
	}

	private fun applySourceQuery(query: String) {
		pages.forEach { page ->
			(page?.adapter as? ExploreAdapter)?.setSourceQuery(query)
			page?.scrollToPosition(0)
		}
	}

	override fun onPause() {
		suspendSourceSearch()
		super.onPause()
	}

	override fun onResume() {
		super.onResume()
		restoreSourceSearch()
	}

	override fun onHiddenChanged(hidden: Boolean) {
		super.onHiddenChanged(hidden)
		if (hidden) {
			suspendSourceSearch()
		} else {
			restoreSourceSearch()
		}
	}

	private fun resetSourcePageScrollPositions() {
		pages.forEach { recyclerView ->
			recyclerView?.postOnAnimation {
				recyclerView.resetPageScrollPosition()
			}
		}
	}

	private fun RecyclerView.resolveExploreGridColumns(): Int? {
		val configuration = resources.configuration
		return exploreGridColumns(
			widthPx = width - paddingLeft - paddingRight,
			targetWidthPx = resources.getDimensionPixelSize(R.dimen.explore_grid_width),
			compactLandscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
				configuration.smallestScreenWidthDp < 600,
		)
	}

	private fun RecyclerView.applyLayoutManager(isGrid: Boolean) {
		val adapter = adapter as? ExploreAdapter ?: return
		val currentManager = layoutManager
		if (currentManager != null && (currentManager is GridLayoutManager) == isGrid) return
		layoutManager = if (isGrid) {
			GridLayoutManager(context, resolveExploreGridColumns() ?: 4).also { lm ->
				lm.spanSizeLookup = ExploreGridSpanSizeLookup(adapter, lm)
			}
		} else {
			LinearLayoutManager(context)
		}
		resetPageScrollPosition()
	}

	private fun RecyclerView.resetPageScrollPosition() {
		stopScroll()
		(layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
		if (viewBinding?.pager?.currentItem == pages.indexOf(this)) {
			updateStickyLanguageHeader(this)
		}
	}

	private fun applyExplorePageInsets(recyclerView: RecyclerView) {
		val safeGap = resources.getDimensionPixelOffset(R.dimen.list_spacing_large)
		val binding = viewBinding ?: return
		val pageBottom = binding.pagerContainer.top + binding.pager.bottom
		val bottom = explorePageClearance(barsInsets.bottom, binding.root.height, pageBottom, safeGap)
		// AppBarLayout also reports its offset during layout. RecyclerView requests another
		// layout even for an unchanged clipToPadding value after its first layout.
		if (recyclerView.clipToPadding) recyclerView.clipToPadding = false
		if (recyclerView.paddingBottom != bottom) {
			recyclerView.setPadding(recyclerView.paddingLeft, recyclerView.paddingTop, recyclerView.paddingRight, bottom)
		}
	}

	private fun updateStickyLanguageHeader(recyclerView: RecyclerView?) {
		val binding = viewBinding ?: return
		val layoutManager = recyclerView?.layoutManager as? LinearLayoutManager
		val adapter = recyclerView?.adapter as? ExploreAdapter
		val firstVisiblePosition = layoutManager?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
		val title = adapter?.getStickyLanguageTitle(firstVisiblePosition)
		if (binding.stickyLanguageHeader.text != title) {
			binding.stickyLanguageHeader.text = title
		}
		val visible = !title.isNullOrBlank()
		if (binding.stickyLanguageHeader.isVisible != visible) {
			binding.stickyLanguageHeader.isVisible = visible
		}
	}

	private fun applyModernExploreVisuals(binding: FragmentExploreBinding, level: VisualEffectLevel) {
		// MainActivity owns the blurred Favourites wallpaper for non-library destinations. Keep the
		// Explore root transparent so it does not replace that shared backdrop with an opaque surface.
		binding.root.setBackgroundColor(Color.TRANSPARENT)
		binding.header.root.background = null
		binding.header.root.elevation = level.headerElevationDp * resources.displayMetrics.density
		binding.root.context.explicitPrivateViewPaletteFromPreferences()?.let { palette ->
			binding.stickyLanguageHeader.setTextColor(palette.onSurface)
			(binding.stickyLanguageHeader.background?.mutate() as? android.graphics.drawable.GradientDrawable)?.apply {
				setColor(palette.surfaceContainerLow)
				setStroke(resources.displayMetrics.density.toInt().coerceAtLeast(1), palette.outlineVariant)
			}
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		barsInsets = insets.systemBarsInsets
		val basePadding = v.resources.getDimensionPixelOffset(R.dimen.list_spacing_normal)
		showcase?.applyInsets(barsInsets)
		viewBinding?.layoutContent?.setPadding(
			/* left = */ barsInsets.left + basePadding,
			/* top = */ basePadding,
			/* right = */ barsInsets.right + basePadding,
			/* bottom = */ 0,
		)
		// Reapply when ViewPager2 attaches pages after initial inset dispatch.
		pages.forEach { page ->
			page?.let(::applyExplorePageInsets)
			page?.post { applyExplorePageInsets(page) }
		}
		return insets.consumeAllSystemBarsInsets()
	}

	override fun onDestroyView() {
		showcase = null
		recommendationPreDrawListener?.let { listener ->
			viewBinding?.header?.recyclerViewHeader?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
		}
		recommendationPreDrawListener = null
		closeSourceSearch()
		sourceSearchBackCallback = null
		actionModeDelegate.removeListener(this)
		tabsMediator?.detach()
		tabsMediator = null
		pageChangeCallback?.let { callback -> viewBinding?.pager?.unregisterOnPageChangeCallback(callback) }
		pageChangeCallback = null
		viewBinding?.pager?.adapter = null
		pages.fill(null)
		manageBadge = null
		sourceSelectionController = null
		sourceFilterDialogOpenPending = false
		super.onDestroyView()
	}

	override fun onActionModeStarted(mode: ActionMode) {
		viewBinding?.pager?.isUserInputEnabled = false
		viewBinding?.header?.tabsKind?.setTabsEnabled(false)
		pages.forEach { (it?.adapter as? ExploreAdapter)?.modeEnabled = false }
		viewBinding?.header?.toggleContentFilter?.isEnabled = false
	}

	override fun onActionModeFinished(mode: ActionMode) {
		viewBinding?.pager?.isUserInputEnabled = true
		viewBinding?.header?.tabsKind?.setTabsEnabled(true)
		pages.forEach { (it?.adapter as? ExploreAdapter)?.modeEnabled = true }
		viewBinding?.header?.toggleContentFilter?.isEnabled = true
	}

	override fun onListHeaderClick(item: ListHeader, view: View) {
		when (item.payload) {
			R.id.nav_suggestions -> router.openSuggestions()
			ExploreViewModel.HEADER_CONTENT_CLASSIFICATION -> Unit
			ExploreViewModel.HEADER_LANGUAGE_GROUP -> Unit
			else -> router.openSourcesCatalog(isExternalOnly = true)
		}
	}

	private fun showSourceFilterDialog() {
		val entries = viewModel.sourceFilters.value
		if (entries.isEmpty() && viewModel.isSourceFilterLoading.value) {
			// A tap while extension discovery is running must not open a permanently stale "Loading"
			// dialog. Give immediate feedback, keep one pending request, then open the real dialog as
			// soon as the manager finishes. viewLifecycleOwner cancels the waiter with this screen.
			if (sourceFilterDialogOpenPending) return
			sourceFilterDialogOpenPending = true
			Toast.makeText(requireContext(), R.string.loading_, Toast.LENGTH_SHORT).show()
			viewLifecycleOwner.lifecycleScope.launch {
				viewModel.isSourceFilterLoading.first { !it }
				sourceFilterDialogOpenPending = false
				if (isAdded && view != null) {
					showSourceFilterDialog()
				}
			}
			return
		}
		sourceFilterDialogOpenPending = false
		val context = requireContext()
		val privatePalette = context.explicitPrivateViewPaletteFromPreferences()
		val palette = privatePalette ?: context.miyorareViewPaletteFromPreferences()
		val padding = (20 * resources.displayMetrics.density).toInt()
		val rowPadding = (12 * resources.displayMetrics.density).toInt()
		val content = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(padding, rowPadding, padding, rowPadding)
		}
		content.addView(TextView(context).apply {
			palette?.let { setTextColor(it.onSurfaceVariant) }
			setText(R.string.source_filter_summary)
			setPadding(0, 0, 0, rowPadding)
		})
		val stateProvider = if (entries.isEmpty()) {
			content.addView(TextView(context).apply {
				palette?.let { setTextColor(it.onSurfaceVariant) }
				setText(R.string.no_external_source_installed)
			})
			null
		} else {
			addSourceFilterControls(content, entries)
		}
		val scroll = ScrollView(context).apply { addView(content) }
		val builder = MaterialAlertDialogBuilder(context)
			.setTitle(R.string.source_filter)
			.setView(scroll)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				stateProvider?.invoke()?.let { state ->
					val sourceChanged = entries.any { entry ->
						state.sourceStates[entry.source.sourceId] != entry.isSourceEnabled
					}
					val languageChanged = entries.any { entry ->
						val language = normalizeSourceLanguage(entry.source.language)
						state.languageStates[language] != entry.isLanguageEnabled
					}
					if (sourceChanged || languageChanged) {
						viewModel.applyMihonSourceFilter(state.sourceStates, state.languageStates)
						resetSourcePageScrollPositions()
					}
				}
			}
		// Preserve Material's shape/insets, only replace the outdated XML surface tone.
		palette?.let { (builder.background as? MaterialShapeDrawable)?.setFillColor(ColorStateList.valueOf(it.surface)) }
		val dialog = builder.create()
		palette?.let { active ->
			dialog.setOnShowListener {
				dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setTextColor(active.primary)
				privatePalette?.let { dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(it.onSurface) }
			}
		}
		dialog.show()
	}

	private fun addSourceFilterControls(
		container: LinearLayout,
		entries: List<MihonSourceFilterEntry>,
	): () -> SourceFilterState {
		val context = container.context
		val palette = context.explicitPrivateViewPaletteFromPreferences() ?: context.miyorareViewPaletteFromPreferences()
		val density = resources.displayMetrics.density
		val rowPadding = (12 * density).toInt()
		fun header(text: CharSequence) {
			container.addView(TextView(context).apply {
				this.text = text
				setPadding(0, rowPadding, 0, rowPadding / 2)
				setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
				palette?.let { setTextColor(it.onSurface) }
			})
		}
		fun allLabel(section: String): String {
			val all = getExternalExtensionLanguageDisplayName("all")
			return "$all ${section.replaceFirstChar { it.lowercase() }}"
		}

		val byLanguage = entries.groupBy { normalizeSourceLanguage(it.source.language) }
		val languageStates = linkedMapOf<String, Boolean>()
		byLanguage.forEach { (language, languageEntries) ->
			languageStates[language] = languageEntries.firstOrNull()?.isLanguageEnabled != false
		}
		val sourceStates = linkedMapOf<Long, Boolean>()
		entries.forEach { entry -> sourceStates[entry.source.sourceId] = entry.isSourceEnabled }

		val languageSwitches = linkedMapOf<String, SwitchMaterial>()
		var languageAllSwitch: SwitchMaterial? = null
		var sourceAllSwitch: SwitchMaterial? = null
		var updating = false

		fun setSwitchesCheckedFast(switches: Collection<SwitchMaterial>, checked: Boolean) {
			val wasUpdating = updating
			updating = true
			for (toggle in switches) {
				if (toggle.isChecked == checked) continue
				toggle.isChecked = checked
				toggle.jumpDrawablesToCurrentState()
			}
			updating = wasUpdating
		}

		fun updateLanguageAllSwitch() {
			val wasUpdating = updating
			updating = true
			languageAllSwitch?.isChecked = languageStates.isNotEmpty() && languageStates.values.all { it }
			updating = wasUpdating
		}

		fun updateSourceAllSwitch() {
			val wasUpdating = updating
			updating = true
			sourceAllSwitch?.isChecked = sourceStates.isNotEmpty() && sourceStates.values.all { it }
			updating = wasUpdating
		}

		header(getString(R.string.source_filter_languages))
		languageAllSwitch = SwitchMaterial(context).apply {
			applySourceFilterModernColors(palette)
			text = allLabel(getString(R.string.source_filter_languages))
			isChecked = languageStates.isNotEmpty() && languageStates.values.all { it }
			setPadding(0, rowPadding / 2, 0, rowPadding / 2)
			setOnCheckedChangeListener { _, checked ->
				if (updating) return@setOnCheckedChangeListener
				languageStates.keys.toList().forEach { languageStates[it] = checked }
				setSwitchesCheckedFast(languageSwitches.values, checked)
			}
		}
		container.addView(languageAllSwitch)

		byLanguage.entries
			.sortedBy { getExternalExtensionLanguageDisplayName(it.key) }
			.forEach { (language, languageEntries) ->
				val toggle = SwitchMaterial(context).apply {
					applySourceFilterModernColors(palette)
					text = getExternalExtensionLanguageDisplayName(language)
					isChecked = languageEntries.firstOrNull()?.isLanguageEnabled != false
					setPadding(0, rowPadding / 2, 0, rowPadding / 2)
					setOnCheckedChangeListener { _, checked ->
						if (updating) return@setOnCheckedChangeListener
						languageStates[language] = checked
						updateLanguageAllSwitch()
					}
				}
				languageSwitches[language] = toggle
				container.addView(toggle)
			}

		header(getString(R.string.source_filter_individual))
		val sourceRows = entries.sortedWith(
			compareBy<MihonSourceFilterEntry> { getExternalExtensionLanguageDisplayName(it.source.language) }
				.thenBy { it.source.displayName.lowercase(Locale.ROOT) },
		).map { entry ->
			SourceFilterRow(
				sourceId = entry.source.sourceId,
				label = "${entry.source.displayName} — ${entry.source.languageDisplayName}",
				normalizedName = entry.source.displayName.trim().lowercase(Locale.ROOT),
			)
		}

		lateinit var sourceAdapter: SourceFilterAdapter
		sourceAllSwitch = SwitchMaterial(context).apply {
			applySourceFilterModernColors(palette)
			text = allLabel(getString(R.string.source_filter_individual))
			isChecked = sourceStates.isNotEmpty() && sourceStates.values.all { it }
			setPadding(0, rowPadding / 2, 0, rowPadding / 2)
			setOnCheckedChangeListener { _, checked ->
				if (updating) return@setOnCheckedChangeListener
				sourceStates.keys.toList().forEach { sourceStates[it] = checked }
				sourceAdapter.refreshChecks()
			}
		}
		container.addView(sourceAllSwitch)

		val searchInput = TextInputEditText(context).apply {
			applyNormalInputColors()
			palette?.let { setTextColor(it.onSurface) }
			isSingleLine = true
			setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
		}
		container.addView(
			TextInputLayout(context).apply {
				applyNormalFieldColors()
				hint = getString(R.string.search_extensions)
				setStartIconDrawable(R.drawable.ic_search)
				endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
				isHintEnabled = true
				palette?.let {
					boxStrokeColor = it.primary
					setHintTextColor(ColorStateList.valueOf(it.primary))
					setDefaultHintTextColor(ColorStateList.valueOf(it.onSurfaceVariant))
					setStartIconTintList(ColorStateList.valueOf(it.onSurfaceVariant))
					setEndIconTintList(ColorStateList.valueOf(it.onSurfaceVariant))
				}
				addView(
					searchInput,
					LinearLayout.LayoutParams(
						LinearLayout.LayoutParams.MATCH_PARENT,
						LinearLayout.LayoutParams.WRAP_CONTENT,
					),
				)
			},
			LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply { topMargin = rowPadding / 2 },
		)

		val alphabetGroup = ChipGroup(context).apply {
			isSingleSelection = true
			isSelectionRequired = true
			isSingleLine = true
		}
		container.addView(
			HorizontalScrollView(context).apply {
				isHorizontalScrollBarEnabled = false
				addView(alphabetGroup)
			},
			LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply { topMargin = rowPadding / 2 },
		)

		val noMatches = TextView(context).apply {
			palette?.let { setTextColor(it.onSurfaceVariant) }
			setText(R.string.no_matching_extensions)
			setPadding(0, rowPadding, 0, rowPadding)
			isVisible = false
		}
		container.addView(noMatches)

		sourceAdapter = SourceFilterAdapter(sourceStates, rowPadding, palette, ::updateSourceAllSwitch)
		val sourceListHeight = (sourceRows.size.coerceIn(1, 6) * 56f * density).toInt()
		val sourceList = RecyclerView(context).apply {
			layoutManager = LinearLayoutManager(context)
			adapter = sourceAdapter
			itemAnimator = null
			isNestedScrollingEnabled = true
		}
		container.addView(
			sourceList,
			LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				sourceListHeight,
			).apply { topMargin = rowPadding / 2 },
		)

		var selectedInitial: Char? = null
		var searchText = ""

		fun updateVisibleSources() {
			val filtered = sourceRows.filter { row ->
				val matchesSearch = searchText.isBlank() || searchText in row.normalizedName
				val matchesInitial = selectedInitial == null ||
					row.normalizedName.firstOrNull()?.uppercaseChar() == selectedInitial
				matchesSearch && matchesInitial
			}
			sourceAdapter.submitList(filtered)
			noMatches.isVisible = filtered.isEmpty()
			sourceList.isVisible = filtered.isNotEmpty()
		}

		fun addInitialChip(label: String, initial: Char?, enabled: Boolean = true): Chip {
			return Chip(context).apply {
				palette?.let { active ->
					val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
					chipBackgroundColor = ColorStateList(states, intArrayOf(active.primaryContainer, active.surfaceContainerHigh))
					setTextColor(ColorStateList(states, intArrayOf(active.onPrimaryContainer, active.onSurface)))
					chipStrokeColor = ColorStateList.valueOf(active.outlineVariant)
				}
				id = View.generateViewId()
				text = label
				isCheckable = true
				isEnabled = enabled
				setOnClickListener {
					selectedInitial = initial
					updateVisibleSources()
				}
				alphabetGroup.addView(this)
			}
		}

		val allInitialsChip = addInitialChip(getString(R.string.all_short), null)
		val availableInitials = sourceRows.mapNotNullTo(HashSet()) {
			it.normalizedName.firstOrNull()?.uppercaseChar()?.takeIf { char -> char in 'A'..'Z' }
		}
		for (initial in 'A'..'Z') {
			addInitialChip(initial.toString(), initial, initial in availableInitials)
		}
		alphabetGroup.check(allInitialsChip.id)
		searchInput.doAfterTextChanged {
			searchText = it?.toString().orEmpty().trim().lowercase(Locale.ROOT)
			updateVisibleSources()
		}
		updateVisibleSources()

		return {
			SourceFilterState(
				sourceStates = sourceStates.toMap(),
				languageStates = languageStates.toMap(),
			)
		}
	}

	private fun normalizeSourceLanguage(language: String): String {
		return getExternalExtensionLangCode(language).ifBlank { "other" }.lowercase(Locale.ROOT)
	}

	override fun onSourceModeSelected(mode: ListMode) {
		settings.exploreSourceMode = mode
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.textView_title -> {
				val expanded = !settings.isExploreSourcesExpanded
				settings.isExploreSourcesExpanded = expanded
				pages.forEach { (it?.adapter as? ExploreAdapter)?.sourcesExpanded = expanded }
			}
			R.id.button_local -> router.openList(LocalMangaSource, null, null)
			R.id.button_bookmarks -> router.openBookmarks()
			R.id.button_downloads -> router.openDownloads()
		}
	}

	override fun onItemClick(item: MangaSourceItem, view: View) {
		if (sourceSelectionController?.onItemClick(item.id) == true) {
			return
		}
		router.openSourceOverview(item.source)
	}

	override fun onItemLongClick(item: MangaSourceItem, view: View): Boolean {
		return sourceSelectionController?.onItemLongClick(view, item.id) == true
	}

	override fun onItemContextClick(item: MangaSourceItem, view: View): Boolean {
		return sourceSelectionController?.onItemContextClick(view, item.id) == true
	}

	override fun onRetryClick(error: Throwable) = Unit

	override fun onEmptyActionClick() {
		router.openSourcesCatalog(isExternalOnly = true)
	}

	override fun onSelectionChanged(controller: ListSelectionController, count: Int) {
		pages.forEach { it?.invalidateItemDecorations() }
	}

	override fun onCreateActionMode(
		controller: ListSelectionController,
		menuInflater: MenuInflater,
		menu: Menu,
	): Boolean {
		menuInflater.inflate(R.menu.mode_source, menu)
		return true
	}

	override fun onPrepareActionMode(controller: ListSelectionController, mode: ActionMode?, menu: Menu): Boolean {
		val selectedSources = viewModel.sourcesSnapshot(controller.peekCheckedIds())
		val isSingleSelection = selectedSources.size == 1
		menu.findItem(R.id.action_settings)?.isVisible = isSingleSelection
		menu.findItem(R.id.action_shortcut)?.isVisible = isSingleSelection
		menu.findItem(R.id.action_pin)?.isVisible = selectedSources.all { !it.isPinned }
		menu.findItem(R.id.action_unpin)?.isVisible = selectedSources.all { it.isPinned }
		menu.findItem(R.id.action_mark_sfw)?.isVisible = selectedSources.isNotEmpty()
		menu.findItem(R.id.action_mark_nsfw)?.isVisible = selectedSources.isNotEmpty()
		menu.findItem(R.id.action_reset_content_classification)?.isVisible =
			viewModel.hasManualContentClassification(selectedSources)
		menu.findItem(R.id.action_disable)?.isVisible = false
		menu.findItem(R.id.action_delete)?.isVisible = false
		return super.onPrepareActionMode(controller, mode, menu)
	}

	override fun onActionItemClicked(controller: ListSelectionController, mode: ActionMode?, item: MenuItem): Boolean {
		val selectedSources = viewModel.sourcesSnapshot(controller.peekCheckedIds())
		if (selectedSources.isEmpty()) {
			return false
		}
		when (item.itemId) {
			R.id.action_settings -> {
				val source = selectedSources.singleOrNull() ?: return false
				router.openSourceSettings(source)
				mode?.finish()
			}

			R.id.action_shortcut -> {
				val source = selectedSources.singleOrNull() ?: return false
				viewModel.requestPinShortcut(source)
				mode?.finish()
			}

			R.id.action_pin -> {
				viewModel.setSourcesPinned(selectedSources, isPinned = true)
				mode?.finish()
			}

			R.id.action_unpin -> {
				viewModel.setSourcesPinned(selectedSources, isPinned = false)
				mode?.finish()
			}

			R.id.action_mark_sfw -> {
				viewModel.setContentClassification(selectedSources, ExploreContentClass.SFW)
				mode?.finish()
			}

			R.id.action_mark_nsfw -> {
				viewModel.setContentClassification(selectedSources, ExploreContentClass.NSFW)
				mode?.finish()
			}

			R.id.action_reset_content_classification -> {
				viewModel.setContentClassification(selectedSources, null)
				mode?.finish()
			}

			R.id.action_hide -> {
				viewModel.hideSources(selectedSources)
				mode?.finish()
			}

			else -> return false
		}
		return true
	}

	private fun onOpenManga(manga: Manga) {
		router.openDetails(manga)
	}

	private fun showSuggestionsTip() {
		val listener = DialogInterface.OnClickListener { _, which ->
			viewModel.respondSuggestionTip(which == DialogInterface.BUTTON_POSITIVE)
		}
		BigButtonsAlertDialog.Builder(requireContext())
			.setIcon(R.drawable.ic_suggestion)
			.setTitle(R.string.suggestions_enable_prompt)
			.setPositiveButton(R.string.enable, listener)
			.setNegativeButton(R.string.no_thanks, listener)
			.create()
			.show()
	}
}

/** Source-filter switches are created programmatically and never run through the View theme bridge. */
private fun SwitchMaterial.applySourceFilterModernColors(palette: MiyorareViewPalette?) {
	if (palette == null) return
	val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
	trackTintList = ColorStateList(states, intArrayOf(palette.primary, palette.surfaceContainerHigh))
	thumbTintList = ColorStateList(states, intArrayOf(palette.onPrimary, palette.onSurfaceVariant))
	setTextColor(palette.onSurface)
}

internal fun explorePageClearance(inset: Int, rootHeight: Int, pageBottom: Int, gap: Int): Int {
	if (rootHeight <= 0 || pageBottom <= 0) return inset + gap
	return (pageBottom - (rootHeight - inset)).coerceAtLeast(0) + gap
}
