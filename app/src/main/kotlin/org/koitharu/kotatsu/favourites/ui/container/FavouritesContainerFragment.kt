package org.koitharu.kotatsu.favourites.ui.container

import org.koitharu.kotatsu.core.prefs.SurfacePart
import org.koitharu.kotatsu.core.ui.StyledSurface
import org.koitharu.kotatsu.core.ui.surfaceMaterial
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.PopupMenu
import androidx.core.graphics.ColorUtils
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.databinding.FragmentListBinding
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.ChangeBounds
import androidx.transition.Fade
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import androidx.transition.doOnEnd
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.search.SearchBar
import com.google.android.material.search.SearchView
import com.google.android.material.tabs.TabLayoutMediator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.setEmptyStateIcon
import org.koitharu.kotatsu.favourites.ui.systemFavouriteCategoryLabel
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.core.ui.BaseFragment
import org.koitharu.kotatsu.core.ui.readSurfaceStyles
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.isPowerSaveMode
import org.koitharu.kotatsu.favourites.ui.list.RecentFavouritePages
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.miyorareViewPalette
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.favouritesControlFill
import org.koitharu.kotatsu.core.ui.favouritesControlForeground
import org.koitharu.kotatsu.core.ui.util.ActionModeListener
import org.koitharu.kotatsu.core.ui.util.RecyclerViewOwner
import org.koitharu.kotatsu.core.ui.util.ReversibleActionObserver
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.centerContentOnDisplay
import org.koitharu.kotatsu.core.util.ext.findCurrentPagerFragment
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.recyclerView
import org.koitharu.kotatsu.core.util.ext.setTabsEnabled
import org.koitharu.kotatsu.core.util.ext.setTextAndVisible
import org.koitharu.kotatsu.databinding.FragmentFavouritesContainerBinding
import org.koitharu.kotatsu.databinding.ItemEmptyStateBinding
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.domain.FavouriteCategoryNavigationMode
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.domain.FavouriteDisplayPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfFilter
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfQueries
import org.koitharu.kotatsu.favourites.ui.list.emptyShelfMessage
import org.koitharu.kotatsu.favourites.domain.FavouriteHeaderScrollMode
import org.koitharu.kotatsu.favourites.domain.FavouriteHeadingPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleLoop
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleMotion
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleVisit
import org.koitharu.kotatsu.favourites.domain.DOWNLOADED_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.LOCAL_FAVOURITES_CATEGORY_ID
import kotlinx.coroutines.flow.filterNotNull
import org.koitharu.kotatsu.favourites.ui.list.FavouritePageWindow
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListFragment
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListWorkOwner
import org.koitharu.kotatsu.favourites.ui.list.LocalFavouritesListFragment
import org.koitharu.kotatsu.list.ui.MangaListFragment
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.main.ui.installSharedSearchBarOwner
import org.koitharu.kotatsu.main.ui.releaseSharedSearchBarOwner
import org.koitharu.kotatsu.main.ui.ownsSharedSearchBar
import org.koitharu.kotatsu.main.ui.updateSharedSearchBarHint
import org.koitharu.kotatsu.main.ui.protect.ProtectActivity
import org.koitharu.kotatsu.main.ui.owners.AppBarOwner
import javax.inject.Inject
import kotlin.math.roundToInt
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

@AndroidEntryPoint
class FavouritesContainerFragment : BaseFragment<FragmentFavouritesContainerBinding>(),
	ActionModeListener,
	RecyclerViewOwner,
	ViewStub.OnInflateListener,
	View.OnClickListener {

	@Inject lateinit var contentTypeStore: FavouriteContentTypeStore
	@Inject lateinit var displayPreferences: FavouriteDisplayPreferences
	@Inject lateinit var visualEffectPreferences: VisualEffectPreferences
	@Inject lateinit var settings: AppSettings

	private val viewModel: FavouritesContainerViewModel by viewModels()
	internal val recentPages = RecentFavouritePages()
	internal val activePageSet: Long?
		get() = lastCommittedTabs?.takeIf {
			viewModel.favouriteSpace == FavouriteSpace.NORMAL && it.type == shelfType.value &&
				it.setId == viewModel.activeSet.value?.setId
		}?.setId
	private val refreshModel by viewModels<CategoryRefreshViewModel>()
	private var refreshUi: CategoryRefreshUi? = null

	internal fun bindCategoryPull(binding: FragmentListBinding) {
		binding.swipeRefreshLayout.setIndicatorColor(binding.root.context.miyorareViewPalette(settings, visualEffectPreferences.level.value).primary)
		binding.swipeRefreshLayout.categoryPullAllowed = {
			!isActionModeActive && viewBinding?.pager?.scrollState == ViewPager2.SCROLL_STATE_IDLE
		}
	}

	internal fun requestCategoryRefresh(page: Fragment? = findCurrentFragment(), preferences: Boolean = false) {
		if (!isResumed || isHidden || isActionModeActive || page == null || !page.isResumed ||
			page !== findCurrentFragment() || viewBinding?.pager?.scrollState != ViewPager2.SCROLL_STATE_IDLE) return
		val type = shelfType.value
		val category = currentCategory()?.id ?: return
		val setId = lastCommittedTabs?.setId ?: return
		if (setId != viewModel.activeSet.value?.setId) return
		refreshUi?.request(category, setId, preferences, current = {
			isResumed && !isHidden && page.isResumed && page === findCurrentFragment() &&
				setId == viewModel.activeSet.value?.setId && setId == lastCommittedTabs?.setId &&
				currentCategory()?.id == category && shelfType.value == type
		}) {
			when (page) {
				is FavouritesListFragment -> page.categoryRefreshIds()
				is LocalFavouritesListFragment -> page.categoryRefreshIds()
				else -> null
			}
		}
	}
	private var inlineSearchEdit: AppCompatEditText? = null
	private var inlineSearchActive = false
	private var searchBackCallback: OnBackPressedCallback? = null
	private var pagerAdapter: FavouritesContainerAdapter? = null
	private var categories: List<FavouriteTabModel> = emptyList()
	private var isEmptyState = false
	private var isActionModeActive = false
	private val spaceQuery get() = queryFor(viewModel.favouriteSpace)
	private val shelfType get() = contentTypeStore.selectedType(viewModel.favouriteSpace)
	private val shelfLayout get() = displayPreferences.current(shelfType.value, viewModel.favouriteSpace)
	internal var openLocalOnAttach = false
	private var displayedContentType: FavouriteContentType? = null
	private var pendingCategoryRestore: PendingCategoryRestore? = null
	private var observedSetId: Long? = null
	private var deletedCategoryIds = emptySet<Long>()
	private var lastCommittedTabs: FavouriteTabs? = null
	private var programmaticPageChangeDepth = 0
	private var titlePreDraw: OneShotPreDrawListener? = null
	private var stopTitleLoop: (() -> Unit)? = null
	private var titleTransitioning: (() -> Boolean)? = null
	private val listWorkOwner = FavouritesListWorkOwner()
	internal var isTabPreviewVisible = false
		private set
	private var diagnosticPageSelections = 0
	private var diagnosticPagerLayouts = 0
	// Android 16 landscape can transiently report a zero measured width for ViewPager2's
	// internal RecyclerView even while the pager remains full width. FragmentStateAdapter
	// then measures page holders at 150–212px and churns unrelated category fragments.
	// Make the *pager's internal viewport* exact-width after the first real layout, rather
	// than trying to resize the manga grid or page holders downstream. Keep the normal
	// MATCH_PARENT contract on portrait / older Android versions.
	private val pagerViewportWidthListener = View.OnLayoutChangeListener { view, left, _, right, _, _, _, _, _ ->
		val pager = view as ViewPager2
		val internal = pager.recyclerView ?: return@OnLayoutChangeListener
		val availableWidth = right - left - pager.paddingLeft - pager.paddingRight
		if (availableWidth <= 0) return@OnLayoutChangeListener
		val exactLandscape = Build.VERSION.SDK_INT >= 36 &&
			resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
		val desiredWidth = if (exactLandscape) availableWidth else ViewGroup.LayoutParams.MATCH_PARENT
		val params = internal.layoutParams
		if (params.width != desiredWidth) {
			val previous = params.width
			// Idempotent: request another measure only when the actual pager width changes.
			params.width = desiredWidth
			internal.layoutParams = params
			if (PerformanceDiagnostics.enabled) {
				logPagerDiagnostic(
					"inner_width_constraint",
					"pager_w=$availableWidth inner_w=${internal.width} inner_m=${internal.measuredWidth} " +
						"old_lp=$previous new_lp=$desiredWidth android=${Build.VERSION.SDK_INT}",
				)
			}
		}
	}

	private val diagnosticPagerLayoutListener = View.OnLayoutChangeListener {
		view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
		if (PerformanceDiagnostics.enabled && diagnosticPagerLayouts < 20 &&
			(right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)
		) {
			diagnosticPagerLayouts++
			val pager = view as ViewPager2
			val orientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) "landscape" else "portrait"
			logPagerDiagnostic(
				"pager_layout",
				"orientation=$orientation pager_width=${pager.width} pager_height=${pager.height} " +
					"page=${pager.currentItem} tabs=${categories.size} " +
					"created=${pagerAdapter?.diagnosticCreationCount ?: 0}",
			)
		}
	}

	private fun logPagerDiagnostic(event: String, details: String) {
		if (!PerformanceDiagnostics.enabled || viewModel.favouriteSpace != FavouriteSpace.NORMAL) return
		Log.i("FavouritesPager", "trace=${PerformanceDiagnostics.ownerTrace(this)?.id ?: "none"} event=$event $details")
		PerformanceDiagnostics.captureDiagnostic("FavouritesPager", event, details)
	}

	internal val isListWorkActive: Boolean
		get() = listWorkOwner.isActive(
			hasView = view != null, hidden = isHidden, previewVisible = isTabPreviewVisible,
		)

	/** Preview needs the list producer, not RESUMED lifecycle or shared chrome ownership. */
	internal fun setTabPreviewVisible(visible: Boolean) {
		if (isTabPreviewVisible == visible) return
		isTabPreviewVisible = visible
		updateListWorkActivity()
	}

	private val workPages = FavouritePageWindow()

	internal fun isPageExposed(categoryId: Long) = categoryId in workPages

	internal val isNormalLaunchPage: Boolean
		get() = (arguments?.getInt(EXTRA_FAVOURITE_SPACE) ?: FavouriteSpace.NORMAL.dbValue) == FavouriteSpace.NORMAL.dbValue

	/** Sample the current pager at window pre-draw; never retain a signal from a neighbouring page. */
	internal fun isLaunchPageReady(): Boolean {
		if (!isNormalLaunchPage || !isResumed || !isVisible || viewModel.favouriteSpace != FavouriteSpace.NORMAL) return false
		val binding = viewBinding ?: return false
		val pager = binding.pager
		val tabs = lastCommittedTabs ?: return false
		val type = shelfType.value
		if (pager.scrollState != ViewPager2.SCROLL_STATE_IDLE || displayedContentType != type) return false
		if (!tabs.matchesLaunchPage(
				viewModel.categories.value, viewModel.activeSet.value?.setId, type, pager.currentItem, pendingCategoryRestore,
			)
		) return false
		if (tabs.items.isEmpty()) return isEmptyState && !pager.isVisible && binding.root.isLaidOut && !binding.root.isLayoutRequested
		val category = currentCategory()?.id ?: return false
		if (!isPageExposed(category) || pager.adapter?.getItemId(pager.currentItem) != category) return false
		val page = findCurrentFragment() as? MangaListFragment ?: return false
		if (!page.isVisible || !page.isResumed ||
			page.arguments?.getInt(EXTRA_FAVOURITE_SPACE, -1) != FavouriteSpace.NORMAL.dbValue
		) return false
		when (page) {
			is FavouritesListFragment -> if (page.categoryId != category || !page.isListWorkActive) return false
			is LocalFavouritesListFragment -> if (category != LOCAL_FAVOURITES_CATEGORY_ID) return false
			else -> return false
		}
		return page.hasDrawableLaunchContent()
	}

	private fun updateWorkPages(position: Int, betweenPages: Boolean = false) {
		val adapter = pagerAdapter ?: return
		fun id(index: Int) = if (index in 0 until adapter.itemCount) adapter.getItemId(index) else null
		if (workPages.update(id(position), if (betweenPages) id(position + 1) else null)) {
			updateListWorkActivity()
		}
	}

	private val pageChangeCallback = object : ViewPager2.OnPageChangeCallback() {
		override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
			updateWorkPages(position, positionOffsetPixels > 0)
		}

		override fun onPageSelected(position: Int) {
			// A settling selection can precede the last frames of the outgoing page.
			if (viewBinding?.pager?.scrollState == ViewPager2.SCROLL_STATE_IDLE) updateWorkPages(position)
			if (PerformanceDiagnostics.enabled) {
				diagnosticPageSelections++
				if (diagnosticPageSelections <= 3 || diagnosticPageSelections % 10 == 0) {
					logPagerDiagnostic(
						"page_selected",
						"position=$position selected_events=$diagnosticPageSelections " +
							"scroll_state=${viewBinding?.pager?.scrollState ?: -1} " +
							"created=${pagerAdapter?.diagnosticCreationCount ?: 0}",
					)
				}
			}
			if (programmaticPageChangeDepth > 0) return
			if (lastCommittedTabs?.setId != viewModel.activeSet.value?.setId) return
			if (pendingCategoryRestore.isCancelledByPageSelection(programmatic = false)) {
				// The user chose a category on the fallback page of a Set without the
				// remembered one: that choice wins over the retained restore.
				pendingCategoryRestore = null
			}
			if (pendingCategoryRestore == null) {
				rememberCurrentCategory()
			}
			updateCategoryPickerLabel()
			activity?.invalidateOptionsMenu()
		}

		override fun onPageScrollStateChanged(state: Int) {
			if (state == ViewPager2.SCROLL_STATE_IDLE) viewBinding?.pager?.let { updateWorkPages(it.currentItem) }
			if (PerformanceDiagnostics.enabled) {
				logPagerDiagnostic(
					"page_scroll_state",
					"state=$state page=${viewBinding?.pager?.currentItem ?: -1} " +
						"selected_events=$diagnosticPageSelections " +
						"created=${pagerAdapter?.diagnosticCreationCount ?: 0} " +
						"child_fragments=${childFragmentManager.fragments.size}",
				)
			}
		}
	}

	internal fun navigationCovers(): RecyclerView? {
		if (!isResumed || !isVisible || viewModel.favouriteSpace != FavouriteSpace.NORMAL) return null
		return currentFavouritesList()?.takeIf { it.isVisible && it.isResumed }?.recyclerView
	}

	override val recyclerView: RecyclerView?
		get() = (findCurrentFragment() as? RecyclerViewOwner)?.recyclerView

	override fun onCreateViewBinding(
		inflater: LayoutInflater,
		container: ViewGroup?,
	) = FragmentFavouritesContainerBinding.inflate(inflater, container, false)

	override fun onViewBindingCreated(binding: FragmentFavouritesContainerBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		refreshUi = CategoryRefreshUi(this, refreshModel, viewModel.favouriteSpace).also { ui ->
			viewLifecycleOwner.lifecycleScope.launch {
				viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
					try {
						refreshModel.status.collect {
							if (!isHidden) {
								if (it?.terminalMessage != null && it.counts.done > 0) currentFavouritesList()?.refreshBadges()
								ui.render(it)
							}
						}
					} finally {
						ui.close()
					}
				}
			}
		}
		val shouldRestoreInlineSearch = savedInstanceState?.getBoolean(STATE_INLINE_SEARCH_ACTIVE)
			?: searchSessionActive.value
		if (viewModel.favouriteSpace == FavouriteSpace.NORMAL) {
			savedInstanceState?.getString(STATE_SEARCH_QUERY)?.let { spaceQuery.value = it }
		}
		searchScopeActive.value = !isHidden
		val adapter = FavouritesContainerAdapter(
			fragment = this,
			showCategoryCounts = {
				shelfLayout.showCategoryCounts
			},
			onListCommitted = ::onCategoriesCommitted,
			runProgrammaticPageChange = ::runProgrammaticPageChange,
		)
		pagerAdapter = adapter
		binding.pager.adapter = adapter
		binding.pager.offscreenPageLimit = 1
		val normal = viewModel.favouriteSpace == FavouriteSpace.NORMAL
		val animate = normal && requireContext().isAnimationsEnabled && !requireContext().isPowerSaveMode() &&
			!requireContext().readSurfaceStyles().minimalNavigationMotion
		binding.pager.recyclerView?.apply {
			isNestedScrollingEnabled = false
			itemAnimator = null
		}
		binding.pager.registerOnPageChangeCallback(pageChangeCallback)
		binding.pager.addOnLayoutChangeListener(pagerViewportWidthListener)
		binding.pager.addOnLayoutChangeListener(diagnosticPagerLayoutListener)
		TabLayoutMediator(
			binding.tabs,
			binding.pager,
			true,
			!normal,
			FavouritesTabConfigurationStrategy(
				adapter = adapter,
				viewModel = viewModel,
				router = router,
				modern = settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN,
			),
		).attach()
		if (animate) {
			// Jump directly to a tapped category instead of scrolling through intermediate pages.
			// A finger-driven swipe already supplies its own continuous motion.
			binding.pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
				private var last = binding.pager.currentItem
				override fun onPageSelected(position: Int) {
					val direction = position.compareTo(last)
					last = position
					val pager = binding.pager
					if (direction == 0 || !pager.isLaidOut || !pager.isShown || programmaticPageChangeDepth != 0 ||
						pager.scrollState != ViewPager2.SCROLL_STATE_IDLE || !pager.context.isAnimationsEnabled ||
						pager.context.isPowerSaveMode()) return
					pager.animate().cancel()
					pager.translationX = pager.width * (if (pager.layoutDirection == View.LAYOUT_DIRECTION_RTL) -0.05f else 0.05f) * direction
					pager.alpha = 0.85f
					pager.animate().translationX(0f).alpha(1f).setDuration(resources.getInteger(R.integer.navigation_slide_duration).toLong()).start()
				}
			})
		}
		binding.buttonCategoryPicker.setOnClickListener { showCategoryPicker() }
		binding.buttonCategorySet.setOnClickListener { anchor ->
			org.koitharu.kotatsu.favourites.ui.sets.showCategorySetMenu(anchor, childFragmentManager, viewModel.sets.value, viewModel.activeSet.value?.setId, viewModel.favouriteSpace) { set ->
				rememberCurrentCategory()
				if (viewModel.activeSet.value?.setId != set.setId) {
					// Existing repository/list/render spans can now be correlated to one Set switch.
					// No Set name, content, or ID is included in diagnostic labels.
					PerformanceDiagnostics.navigation("favourites", "favourites_set_switch", this)
					if (PerformanceDiagnostics.enabled) {
						diagnosticPageSelections = 0
						logPagerDiagnostic(
							"set_switch_requested",
							"pager_index=${binding.pager.currentItem} tabs=${binding.tabs.tabCount} " +
								"created=${pagerAdapter?.diagnosticCreationCount ?: 0}",
						)
					}
					// A pure Set switch restores like a type switch: rememberCurrentCategory()
					// above saved the current category (or a retained restore already
					// preserved it), and the pending restore is bound to the target Set
					// with a snapshot of that category, so a late tab list from the Set
					// being left cannot consume it and the fallback page of a Set without
					// the category cannot overwrite it.
					val type = shelfType.value
					// No remembered category yet means there is nothing to restore
					// or protect, so no pending restore is started.
					pendingCategoryRestore = contentTypeStore
						.getLastCategoryId(type, viewModel.favouriteSpace)
						?.let { categoryId ->
							PendingCategoryRestore(
								type = type,
								setId = set.setId,
								categoryId = categoryId,
							)
						}
					viewModel.selectSet(set)
				}
			}
		}
		if (openLocalOnAttach) {
			viewModel.showLocalShortcut.value = LocalShortcut(shelfType.value)
			openLocalOnAttach = false
		}
		// Bind presentation to the fragment's immutable workspace, never the active-space facade.
		val space = viewModel.favouriteSpace
		if (space == FavouriteSpace.NORMAL) binding.categoryNavigationRow.applyCompactNormalSetGeometry()
		val menuSetCollapsed = displayPreferences.menuSetCollapsed(space)
		binding.buttonCategorySetCollapse.isVisible = true
		binding.categoryNavigationRow.setMenuSetCollapsed(menuSetCollapsed.value)
		binding.buttonCategorySetCollapse.setOnClickListener {
			displayPreferences.setMenuSetCollapsed(space, !menuSetCollapsed.value)
		}
		menuSetCollapsed.observe(viewLifecycleOwner) { collapsed ->
			binding.categoryNavigationRow.setMenuSetCollapsed(collapsed, animate = true)
		}
		viewModel.activeSet.observe(viewLifecycleOwner) { set ->
			binding.categoryNavigationRow.setActiveSetTitle(set?.title.orEmpty())
			set?.setId?.let { setId ->
				val changed = observedSetId != setId
				observeSetIdentity(setId)
				lastCommittedTabs?.takeIf { changed && it.setId == setId }
					?.let(::onCategoriesCommitted)
			}
		}
		viewModel.deletedCategoryIds.observe(viewLifecycleOwner) { ids ->
			deletedCategoryIds = ids
			contentTypeStore.forgetDeletedCategories(viewModel.favouriteSpace, ids)
			if (pendingCategoryRestore?.categoryId in ids) {
				pendingCategoryRestore = null
				rememberCurrentCategory()
			}
		}

		setupPrivateHub(binding)
		binding.textFavouritesTitle.setOnClickListener { switchFavouritesSpace() }
		binding.stubEmpty.setOnInflateListener(this)
		val filter = contentTypeStore.shelfFilter(space)
		// Both -> Manga only can leave the selected type unchanged. Observe the shelf itself.
		filter.observe(viewLifecycleOwner) { binding.showShelfTabs(it) }
		binding.toggleContentType.addOnButtonCheckedListener { group, checkedId, isChecked ->
			val rail = group.parent as? View
			if (rail?.background is StyledSurface) rail.invalidate()
			if (!isChecked || filter.value != FavouriteShelfFilter.BOTH) return@addOnButtonCheckedListener
			val type = when (checkedId) {
				R.id.button_content_novel -> FavouriteContentType.NOVEL
				else -> FavouriteContentType.MANGA
			}
			if (shelfType.value != type) {
				rememberCurrentCategory()
				contentTypeStore.setSelectedType(type, space)
			}
		}
		onContentTypeChanged(shelfType.value)
		if (!isHidden) {
			attachTabsToAppBar()
			installFavouriteSearchHandler()
		}
		actionModeDelegate.addListener(this)
		viewModel.categories.filterNotNull().observe(viewLifecycleOwner, adapter)
		viewModel.isEmpty.observe(viewLifecycleOwner, ::onEmptyStateChanged)
		shelfType.observe(viewLifecycleOwner, ::onContentTypeChanged)
		displayPreferences.state(space).observe(viewLifecycleOwner) {
			applyCategoryNavigation(shelfLayout)
		}
		viewModel.categoryNavigationMode.observe(viewLifecycleOwner) {
			applyCategoryNavigation(shelfLayout)
		}
		visualEffectPreferences.level.observe(viewLifecycleOwner, ::applyVisualFoundation)
		addMenuProvider(
			FavouritesContainerMenuProvider(
				router = router,
				favouriteSpace = viewModel.favouriteSpace,
				isAllFavouritesSelected = { currentCategory()?.id == FavouritesListFragment.NO_ID },
				totalTitle = {
					getString(R.string.favourites_total_format, currentCategory()?.count ?: 0)
				},
				onGoToTop = { currentFavouritesList()?.scrollToTop() },
				onGoToBottom = { currentFavouritesList()?.scrollToBottom() },
				isSimilarTitleScanVisible = ::isSimilarTitleScanVisible,
				onScanSimilarTitles = ::launchSimilarTitleScanner,
				onRefresh = { requestCategoryRefresh(preferences = it) },
			),
		)
		viewModel.onActionDone.observeEvent(viewLifecycleOwner, ReversibleActionObserver(binding.pager))

		searchBackCallback = object : OnBackPressedCallback(false) {
			override fun handleOnBackPressed() = exitInlineSearch()
		}.also { requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, it) }

		if (shouldRestoreInlineSearch && !isHidden) {
			enterInlineSearch()
		}
	}

	private fun switchFavouritesSpace() {
		if (viewModel.favouriteSpace == FavouriteSpace.PRIVATE) {
			// Return to the Normal library even if Private was opened from a different main tab.
			startActivity(
				Intent(requireContext(), MainActivity::class.java)
					.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
					.putExtra(MainActivity.EXTRA_OPEN_NORMAL_FAVOURITES, true),
			)
			requireActivity().finish()
		} else {
			// Reuse the authenticated entry point behind the existing Favourites long-press.
			startActivity(
				Intent(requireContext(), ProtectActivity::class.java)
					.putExtra(ProtectActivity.EXTRA_PRIVATE_FAVOURITES, true),
			)
		}
	}

	private fun setupPrivateHub(binding: FragmentFavouritesContainerBinding) {
		val isPrivate = viewModel.favouriteSpace == FavouriteSpace.PRIVATE
		binding.privateHubContainer.isVisible = isPrivate
		if (!isPrivate) return

		binding.privateSearch.apply {
			isSaveEnabled = false
			setText(spaceQuery.value)
			setSelection(text?.length ?: 0)
			doAfterTextChanged { value -> spaceQuery.value = value?.toString().orEmpty() }
		}
	}

	override fun onSaveInstanceState(outState: Bundle) {
		outState.putBoolean(STATE_INLINE_SEARCH_ACTIVE, searchSessionActive.value)
		if (viewModel.favouriteSpace == FavouriteSpace.NORMAL) {
			outState.putString(STATE_SEARCH_QUERY, spaceQuery.value)
		}
		super.onSaveInstanceState(outState)
	}

	override fun onDestroyView() {
		recentPages.clear()
		viewBinding?.pager?.animate()?.cancel()
		refreshUi?.close()
		refreshUi = null
		stopTitleMotion()
		titleTransitioning = null
		isTabPreviewVisible = false
		workPages.update(null)
		listWorkOwner.onDestroyView()
		updateListWorkActivity()
		rememberCurrentCategory()
		viewBinding?.pager?.unregisterOnPageChangeCallback(pageChangeCallback)
		viewBinding?.pager?.removeOnLayoutChangeListener(pagerViewportWidthListener)
		viewBinding?.pager?.removeOnLayoutChangeListener(diagnosticPagerLayoutListener)
		exitInlineSearch(clearQuery = false, endSession = false)
		restoreGlobalSearchHandler()
		inlineSearchEdit?.let { edit -> (edit.parent as? ViewGroup)?.removeView(edit) }
		inlineSearchEdit = null
		searchBackCallback = null
		pagerAdapter = null
		categories = emptyList()
		lastCommittedTabs = null
		if (isDetached) viewModel.showLocalShortcut.value = null
		displayedContentType = null
		isActionModeActive = false
		searchScopeActive.value = false
		detachTabsFromAppBar()
		actionModeDelegate.removeListener(this)
		super.onDestroyView()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat = insets

	override fun onStart() {
		super.onStart()
		listWorkOwner.onStart()
		updateListWorkActivity()
	}

	override fun onStop() {
		listWorkOwner.onStop()
		updateListWorkActivity()
		super.onStop()
	}

	private fun updateListWorkActivity() {
		childFragmentManager.fragments.filterIsInstance<FavouritesListFragment>().forEach {
			it.updateWorkActivity()
		}
	}

	override fun onResume() {
		super.onResume()
		listWorkOwner.onResume()
		updateListWorkActivity()
		if (isHidden) return
		searchScopeActive.value = true
		attachTabsToAppBar()
		startTitleLoop()
		installFavouriteSearchHandler()
		onContentTypeChanged(shelfType.value)
		if (searchSessionActive.value) {
			enterInlineSearch()
		}
	}

	override fun onPause() {
		stopTitleMotion()
		listWorkOwner.onPause()
		updateListWorkActivity()
		super.onPause()
	}

	override fun onHiddenChanged(hidden: Boolean) {
		super.onHiddenChanged(hidden)
		if (hidden) refreshUi?.close() else if (isResumed) refreshUi?.render(refreshModel.status.value)
		updateListWorkActivity()
		searchScopeActive.value = !hidden
		if (hidden) {
			stopTitleMotion()
			exitInlineSearch(clearQuery = false, endSession = false)
			restoreGlobalSearchHandler()
		} else {
			attachTabsToAppBar()
			startTitleLoop()
			installFavouriteSearchHandler()
			onContentTypeChanged(shelfType.value)
			if (searchSessionActive.value) {
				enterInlineSearch()
			}
		}
	}

	override fun onActionModeStarted(mode: ActionMode) {
		isActionModeActive = true
		applyCategoryInteraction()
		viewBinding?.run {
			buttonContentManga.isEnabled = false
			buttonContentNovel.isEnabled = false
			// The locks themselves stay (a selection is only valid within one list), but the user
			// must be told why the category and Manga/Novel controls stopped responding.
			Snackbar.make(root, R.string.favourites_selection_navigation_paused, Snackbar.LENGTH_LONG).show()
		}
	}

	override fun onActionModeFinished(mode: ActionMode) {
		isActionModeActive = false
		applyCategoryInteraction()
		viewBinding?.run {
			buttonContentManga.isEnabled = true
			buttonContentNovel.isEnabled = true
		}
	}

	override fun onInflate(stub: ViewStub?, inflated: View) {
		val stubBinding = ItemEmptyStateBinding.bind(inflated)
		inflated.centerContentOnDisplay()
		stubBinding.icon.setEmptyStateIcon(R.drawable.ic_empty_favourites)
		stubBinding.textPrimary.setText(R.string.text_empty_holder_primary)
		contentTypeStore.shelfFilter(viewModel.favouriteSpace).observe(viewLifecycleOwner) { filter ->
			stubBinding.textSecondary.setTextAndVisible(
				if (filter == FavouriteShelfFilter.BOTH) R.string.empty_favourite_categories else filter.emptyShelfMessage(),
			)
		}
		stubBinding.buttonRetry.setTextAndVisible(R.string.manage)
		stubBinding.buttonRetry.setOnClickListener(this)
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.button_retry -> router.openFavoriteCategories(viewModel.favouriteSpace)
		}
	}

	private fun FragmentFavouritesContainerBinding.showShelfTabs(filter: FavouriteShelfFilter) {
		val manga = filter != FavouriteShelfFilter.NOVEL
		val novel = filter != FavouriteShelfFilter.MANGA
		// Animate only the weighted buttons. The heading and its reveal target own their geometry.
		if (toggleContentType.isLaidOut) TransitionManager.endTransitions(toggleContentType)
		if (toggleContentType.isLaidOut && toggleContentType.isShown) {
			val transition = TransitionSet().addTransition(ChangeBounds()).addTransition(Fade()).apply {
				duration = 160L
				// The styled rail draws selection from the checked button's final bounds.
				doOnEnd { favouritesContentControls.invalidate() }
			}
			TransitionManager.beginDelayedTransition(toggleContentType, transition)
		}
		buttonContentManga.isVisible = manga
		buttonContentNovel.isVisible = novel
		buttonContentManga.contentDescription = if (novel) null else getString(R.string.favourites_tab_manga)
		buttonContentNovel.contentDescription = if (manga) null else getString(R.string.favourites_tab_novel)
		favouritesContentControls.invalidate()
	}

	internal fun onContentTypeChanged(type: FavouriteContentType) {
		if (displayedContentType != type) {
			displayedContentType = type
			// Keep the Set an in-flight restore is already heading to: the active Set
			// may still be the previous one while its selection propagates, and an
			// intermediate tab list (new type, previous Set) must not consume the
			// restore. Without one, bind to the active Set; before the first
			// selection is known the first committed tab list is the target.
			// A type with no remembered category yet has nothing to restore or
			// protect, so no pending restore is started for it.
			pendingCategoryRestore = contentTypeStore
				.getLastCategoryId(type, viewModel.favouriteSpace)
				?.let { categoryId ->
					PendingCategoryRestore(
						type = type,
						setId = pendingCategoryRestore?.setId ?: viewModel.activeSet.value?.setId,
						categoryId = categoryId,
					)
				}
		}
		val checkedId = if (type == FavouriteContentType.NOVEL) {
			R.id.button_content_novel
		} else {
			R.id.button_content_manga
		}
		viewBinding?.toggleContentType?.let { toggle ->
			if (toggle.checkedButtonId != checkedId) toggle.check(checkedId)
		}
		val hint = if (type == FavouriteContentType.NOVEL) {
			getString(R.string.search_novel)
		} else {
			getString(R.string.search_manga)
		}
		inlineSearchEdit?.hint = hint
		viewBinding?.privateSearch?.hint = hint
		if (!isHidden) {
			(activity as? MainActivity)?.updateSharedSearchBarHint(this, hint)
			if (activity !is MainActivity) activity?.findViewById<SearchBar>(R.id.search_bar)?.hint = hint
		}
		applyCategoryNavigation(displayPreferences.current(type, viewModel.favouriteSpace))
	}

	private fun runProgrammaticPageChange(block: () -> Unit) {
		programmaticPageChangeDepth++
		try {
			block()
		} finally {
			programmaticPageChangeDepth--
		}
	}

	private fun clampPagerIntoRange(
		binding: FragmentFavouritesContainerBinding,
		value: List<FavouriteTabModel>,
	) {
		if (value.isNotEmpty() && binding.pager.currentItem >= value.size) {
			runProgrammaticPageChange { binding.pager.setCurrentItem(0, false) }
		}
	}

	private fun observeSetIdentity(setId: Long) {
		val previous = observedSetId
		if (previous == setId) return
		observedSetId = setId
		val type = shelfType.value
		val pending = pendingCategoryRestore
		if (pending != null && pending.type == type) {
			pendingCategoryRestore = pending.retargetedTo(setId)
		} else if (previous != null) {
			pendingCategoryRestore = contentTypeStore.getLastCategoryId(type, viewModel.favouriteSpace)
				?.let { PendingCategoryRestore(type, setId, it) }
		}
	}

	private fun onCategoriesCommitted(tabs: FavouriteTabs) {
		val binding = viewBinding ?: return
		if (tabs.type != shelfType.value) {
			lastCommittedTabs = null
			return
		}
		if (displayedContentType != tabs.type) onContentTypeChanged(tabs.type)
		val value = tabs.items
		categories = value
		lastCommittedTabs = tabs
		activity?.invalidateOptionsMenu()
		val activeId = viewModel.activeSet.value?.setId ?: return
		observeSetIdentity(activeId)
		if (tabs.setId != activeId) return
		val pending = pendingCategoryRestore
		when (val decision = resolveCategoryRestore(pending, tabs)) {
			is CategoryRestoreDecision.Restore -> if (value.isNotEmpty()) {
				runProgrammaticPageChange { binding.pager.setCurrentItem(decision.index, false) }
				contentTypeStore.setLastCategoryId(tabs.type, value[decision.index].id, viewModel.favouriteSpace)
				pendingCategoryRestore = null
			}
			is CategoryRestoreDecision.KeepPendingOnFallback -> {
				// The target Set has no snapshot category: stay on the fallback page
				// and keep the restore (and the remembered category) for a return to
				// a Set that contains it.
				pendingCategoryRestore = decision.pending
				val allIndex = value.indexOfFirst { it.id == FavouritesListFragment.NO_ID }
				if (pending?.targetCommitted == false && allIndex >= 0) {
					runProgrammaticPageChange { binding.pager.setCurrentItem(allIndex, false) }
				} else {
					clampPagerIntoRange(binding, value)
				}
			}
			CategoryRestoreDecision.KeepPending -> {
				// A tab list from another Set (or type) committed late: it must not
				// consume the restore or overwrite the remembered category. Only
				// keep the pager visually in range.
				clampPagerIntoRange(binding, value)
			}
			CategoryRestoreDecision.RememberCurrent -> if (value.isNotEmpty()) {
				clampPagerIntoRange(binding, value)
				rememberCurrentCategory()
			}
		}
		if (binding.pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) updateWorkPages(binding.pager.currentItem)
		applyCategoryNavigation(shelfLayout)
		PerformanceDiagnostics.milestone(this, "favourites_set_tabs_committed")
		if (PerformanceDiagnostics.enabled) {
			logPagerDiagnostic(
				"categories_applied",
				"category_count=${value.size} pager_index=${binding.pager.currentItem} " +
					"tabs=${binding.tabs.tabCount} restored_type=${pending != null} " +
					"created=${pagerAdapter?.diagnosticCreationCount ?: 0} " +
					"child_fragments=${childFragmentManager.fragments.size}",
			)
		}
	}

	private fun onEmptyStateChanged(isEmpty: Boolean) {
		isEmptyState = isEmpty
		viewBinding?.run {
			val isPrivate = viewModel.favouriteSpace == FavouriteSpace.PRIVATE
			// Private system shelves must remain navigable even when every shelf currently has zero items.
			pager.isGone = isEmpty && !isPrivate
			stubEmpty.isVisible = isEmpty && !isPrivate
			toggleContentType.isVisible = true
			privateHubContainer.isVisible = isPrivate
		}
		applyCategoryNavigation(shelfLayout)
	}

	private fun applyCategoryNavigation(options: FavouriteDisplayPreferences.Options) {
		val binding = viewBinding ?: return
		val hasCategories = categories.isNotEmpty()
		val hasMultipleCategories = categories.size > 1
		binding.tabs.isVisible = hasMultipleCategories && !isEmptyState && options.showCategoryTabs
		binding.buttonCategoryPicker.isVisible = !isEmptyState && hasCategories && !options.showCategoryTabs
		for (index in 0 until binding.tabs.tabCount) {
			val item = categories.getOrNull(index) ?: continue
			val tab = binding.tabs.getTabAt(index) ?: continue
			updateFavouriteTabBadge(
				tab = tab,
				count = item.count,
				isVisible = options.showCategoryCounts && item.count > 0,
			)
		}
		applyCategoryInteraction()
		updateCategoryPickerLabel(options)
	}

	private fun applyCategoryInteraction() {
		val binding = viewBinding ?: return
		val navigationMode = viewModel.categoryNavigationMode.value
		val canTap = !isActionModeActive && navigationMode.allowsTap
		val canSwipe = !isActionModeActive && navigationMode.allowsSwipe

		binding.pager.isUserInputEnabled = canSwipe
		binding.tabs.setTabsEnabled(!isActionModeActive)
		for (index in 0 until binding.tabs.tabCount) {
			binding.tabs.getTabAt(index)?.view?.apply {
				isClickable = canTap
				isFocusable = canTap
			}
		}
		binding.buttonCategoryPicker.isEnabled = !isActionModeActive
		binding.buttonCategorySet.isEnabled = !isActionModeActive
		binding.buttonCategorySetCollapse.isEnabled = !isActionModeActive
		binding.buttonCategoryPicker.isClickable = canTap
		binding.buttonCategoryPicker.isFocusable = canTap
	}

	private fun applyVisualFoundation(level: VisualEffectLevel) {
		if (settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN) {
			applyModernVisualFoundation(level)
		} else {
			applyClassicVisualFoundation(level)
		}
	}

	/** Preserve the exact pre-pass appearance for Classic while Modern evolves independently. */
	private fun applyClassicVisualFoundation(level: VisualEffectLevel) {
		val binding = viewBinding ?: return
		val context = binding.root.context
		val density = resources.displayMetrics.density
		val surface = context.getThemeColor(materialR.attr.colorSurface, Color.TRANSPARENT)
		val primary = context.getThemeColor(appcompatR.attr.colorPrimary, surface)
		val headerColor = ColorUtils.blendARGB(surface, primary, level.surfaceTintFraction)
		val outlineColor = ColorUtils.blendARGB(surface, primary, 0.55f)
		val surfaceRadius = MiyorareVisualTokens.RADIUS_SURFACE_DP * density
		val headerBackground = GradientDrawable().apply {
			setColor(headerColor)
			cornerRadii = floatArrayOf(
				0f, 0f,
				0f, 0f,
				surfaceRadius, surfaceRadius,
				surfaceRadius, surfaceRadius,
			)
			if (level.outlineAlpha > 0) {
				setStroke(
					(1f * density).roundToInt().coerceAtLeast(1),
					ColorUtils.setAlphaComponent(outlineColor, level.outlineAlpha),
				)
			}
		}
		binding.layoutCategoryHeader.background = headerBackground
		binding.layoutCategoryHeader.elevation = level.headerElevationDp * density
		binding.tabs.setSelectedTabIndicatorColor(Color.TRANSPARENT)

		val controlRadius = (MiyorareVisualTokens.RADIUS_CONTROL_DP * density).roundToInt()
		binding.buttonCategoryPicker.cornerRadius = controlRadius
		binding.buttonCategoryPicker.strokeWidth = (1f * density).roundToInt().coerceAtLeast(1)
		binding.buttonCategoryPicker.strokeColor = ColorStateList.valueOf(
			ColorUtils.setAlphaComponent(outlineColor, level.outlineAlpha.coerceAtLeast(48)),
		)
		binding.buttonCategoryPicker.iconTint = ColorStateList.valueOf(primary)
	}

	private fun applyModernVisualFoundation(level: VisualEffectLevel) {
		if (viewModel.favouriteSpace == FavouriteSpace.PRIVATE) {
			applyLegacyModernVisualFoundation(level)
			return
		}
		// Normal Favourites has exactly one visual owner: MiyorareFavouritesHeaderLayout.
		// The fragment only forwards visual-effect changes; it never rebuilds glass drawables itself.
		viewBinding?.layoutCategoryHeader?.refreshModernPresentation()
	}

	/**
	 * Private Manga/Novel deliberately retains the exact Modern styling that existed before the
	 * Normal Favourites neon-glass reskin.
	 */
	private fun applyLegacyModernVisualFoundation(level: VisualEffectLevel) {
		val binding = viewBinding ?: return
		val density = resources.displayMetrics.density
		fun dp(value: Float) = (value * density).roundToInt()

		// Use the same semantic Modern palette as Compose and all other Modern header paths.
		// This keeps preset, Custom accent, AMOLED, and visual-effect changes consistent before
		// MiyorareFavouritesHeaderLayout performs its final Decorative presentation pass.
		val palette = binding.root.context.miyorareViewPalette(settings, level)
		val surface = palette.surface
		val surfaceContainer = palette.surfaceContainer
		val primary = palette.primary
		val primaryContainer = palette.primaryContainer
		val onPrimaryContainer = palette.onPrimaryContainer
		val onSurfaceVariant = palette.onSurfaceVariant
		val tertiary = palette.accent
		val strength = when (level) {
			VisualEffectLevel.LIGHT -> MiyorareVisualTokens.GRADIENT_STRENGTH_LIGHT
			VisualEffectLevel.BALANCED -> MiyorareVisualTokens.GRADIENT_STRENGTH_BALANCED * 0.68f
			VisualEffectLevel.FULL -> MiyorareVisualTokens.GRADIENT_STRENGTH_FULL * 0.68f
		}
		val surfaceRadius = MiyorareVisualTokens.RADIUS_SURFACE_DP * density
		val outlineColor = ColorUtils.blendARGB(surface, primary, 0.52f)
		val headerBackground = GradientDrawable(
			GradientDrawable.Orientation.TL_BR,
			intArrayOf(
				ColorUtils.blendARGB(surface, primary, strength * 0.94f),
				ColorUtils.blendARGB(surfaceContainer, tertiary, strength * 0.50f),
				ColorUtils.blendARGB(surface, primary, strength * 0.16f),
			),
		).apply {
			cornerRadii = floatArrayOf(
				0f, 0f,
				0f, 0f,
				surfaceRadius, surfaceRadius,
				surfaceRadius, surfaceRadius,
			)
			setStroke(
				dp(0.75f).coerceAtLeast(1),
				ColorUtils.setAlphaComponent(outlineColor, (level.outlineAlpha * 0.50f).roundToInt()),
			)
		}
		binding.layoutCategoryHeader.background = headerBackground
		binding.layoutCategoryHeader.elevation = when (level) {
			VisualEffectLevel.LIGHT -> 0f
			VisualEffectLevel.BALANCED -> 1f * density
			VisualEffectLevel.FULL -> 1.5f * density
		}
		binding.layoutCategoryHeader.setPadding(0, dp(2f), 0, dp(2f))
		binding.tabs.setSelectedTabIndicatorColor(Color.TRANSPARENT)
		binding.tabs.setTabTextColors(onSurfaceVariant, primary)
		binding.tabs.setTabRippleColor(ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 24)))

		binding.toggleContentType.setPadding(dp(1f), dp(1f), dp(1f), dp(1f))
		(binding.toggleContentType.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
			params.marginStart = dp(MiyorareVisualTokens.SPACING_L_DP)
			params.marginEnd = dp(MiyorareVisualTokens.SPACING_L_DP)
			params.topMargin = dp(3f)
			params.bottomMargin = dp(2f)
			binding.toggleContentType.layoutParams = params
		}
		(binding.tabs.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
			params.topMargin = dp(2f)
			params.bottomMargin = 0
			binding.tabs.layoutParams = params
		}

		val groupRadius = MiyorareVisualTokens.RADIUS_SURFACE_DP * density
		binding.toggleContentType.background = GradientDrawable(
			GradientDrawable.Orientation.LEFT_RIGHT,
			intArrayOf(
				ColorUtils.blendARGB(surfaceContainer, primary, strength * 0.26f),
				ColorUtils.blendARGB(surfaceContainer, tertiary, strength * 0.16f),
				ColorUtils.blendARGB(surfaceContainer, primary, strength * 0.08f),
			),
		).apply {
			cornerRadius = groupRadius
			setStroke(
				dp(0.75f).coerceAtLeast(1),
				ColorUtils.setAlphaComponent(outlineColor, (level.outlineAlpha * 0.36f).roundToInt()),
			)
		}

		val buttonStates = arrayOf(
			intArrayOf(android.R.attr.state_checked, android.R.attr.state_enabled),
			intArrayOf(-android.R.attr.state_enabled),
			intArrayOf(),
		)
		val selectedFill = ColorUtils.blendARGB(surfaceContainer, primaryContainer, 0.68f)
		val disabledFill = ColorUtils.blendARGB(surfaceContainer, onSurfaceVariant, 0.06f)
		val buttonBackgrounds = ColorStateList(
			buttonStates,
			intArrayOf(selectedFill, disabledFill, Color.TRANSPARENT),
		)
		val buttonTextColors = ColorStateList(
			buttonStates,
			intArrayOf(
				onPrimaryContainer,
				ColorUtils.setAlphaComponent(onSurfaceVariant, 112),
				onSurfaceVariant,
			),
		)
		val selectedStroke = ColorUtils.setAlphaComponent(
			primary,
			(MiyorareVisualTokens.BORDER_ALPHA_BALANCED * 0.72f * 255f).roundToInt().coerceIn(0, 255),
		)
		val idleStroke = ColorUtils.setAlphaComponent(
			outlineColor,
			(MiyorareVisualTokens.BORDER_ALPHA_LIGHT * 0.45f * 255f).roundToInt().coerceIn(0, 255),
		)
		val buttonStrokeColors = ColorStateList(
			buttonStates,
			intArrayOf(selectedStroke, ColorUtils.setAlphaComponent(onSurfaceVariant, 32), idleStroke),
		)
		val controlRadius = dp(MiyorareVisualTokens.RADIUS_CONTROL_DP)
		for (button in arrayOf(binding.buttonContentManga, binding.buttonContentNovel)) {
			button.backgroundTintList = buttonBackgrounds
			button.setTextColor(buttonTextColors)
			button.cornerRadius = controlRadius
			button.strokeColor = buttonStrokeColors
			button.strokeWidth = dp(0.5f).coerceAtLeast(1)
			button.minimumHeight = dp(32f)
		}

		binding.buttonCategoryPicker.cornerRadius = controlRadius
		binding.buttonCategoryPicker.strokeWidth = dp(0.75f).coerceAtLeast(1)
		binding.buttonCategoryPicker.strokeColor = ColorStateList.valueOf(
			ColorUtils.setAlphaComponent(outlineColor, (level.outlineAlpha * 0.60f).roundToInt().coerceAtLeast(32)),
		)
		binding.buttonCategoryPicker.backgroundTintList = ColorStateList.valueOf(
			ColorUtils.blendARGB(surfaceContainer, primary, strength * 0.26f),
		)
		binding.buttonCategoryPicker.iconTint = ColorStateList.valueOf(primary)
	}

	private fun updateCategoryPickerLabel(
		options: FavouriteDisplayPreferences.Options = shelfLayout,
	) {
		val binding = viewBinding ?: return
		val item = categories.getOrNull(binding.pager.currentItem) ?: categories.firstOrNull() ?: return
		val title = requireContext().systemFavouriteCategoryLabel(item.id) ?: item.title ?: getString(R.string.all_favourites)
		binding.buttonCategoryPicker.text = if (options.showCategoryCounts) {
			getString(
				R.string.favourites_category_selector_with_count,
				title,
				item.count.coerceAtMost(MAX_CATEGORY_BADGE_COUNT),
			)
		} else {
			getString(R.string.favourites_category_selector, title)
		}
	}

	private fun showCategoryPicker() {
		if (!viewModel.categoryNavigationMode.value.allowsTap) return
		val binding = viewBinding ?: return
		val options = shelfLayout
		val menuTabs = lastCommittedTabs ?: return
		PopupMenu(requireContext(), binding.buttonCategoryPicker).apply {
			categories.forEachIndexed { index, item ->
				val title = requireContext().systemFavouriteCategoryLabel(item.id) ?: item.title ?: getString(R.string.all_favourites)
				val label = if (options.showCategoryCounts) {
					"$title • ${item.count.coerceAtMost(MAX_CATEGORY_BADGE_COUNT)}"
				} else {
					title
				}
				menu.add(Menu.NONE, index + MENU_CATEGORY_ID_OFFSET, index, label).isCheckable = true
			}
			menu.findItem(binding.pager.currentItem + MENU_CATEGORY_ID_OFFSET)?.isChecked = true
			setOnMenuItemClickListener { menuItem ->
				val index = menuItem.itemId - MENU_CATEGORY_ID_OFFSET
				val item = menuTabs.items.getOrNull(index) ?: return@setOnMenuItemClickListener false
				if (menuTabs.setId != viewModel.activeSet.value?.setId ||
					menuTabs.type != shelfType.value ||
					lastCommittedTabs?.setId != menuTabs.setId || lastCommittedTabs?.type != menuTabs.type ||
					categories.getOrNull(index)?.id != item.id || item.id in deletedCategoryIds ||
					pendingCategoryRestore?.let { it.setId != menuTabs.setId || it.type != menuTabs.type } == true
				) return@setOnMenuItemClickListener false
				pendingCategoryRestore = null
				contentTypeStore.setLastCategoryId(menuTabs.type, item.id, viewModel.favouriteSpace)
				binding.pager.setCurrentItem(index, false)
				updateCategoryPickerLabel(options)
				true
			}
			show()
		}
	}

	private fun findCurrentFragment(): Fragment? {
		return childFragmentManager.findCurrentPagerFragment(
			viewBinding?.pager ?: return null,
		)
	}

	private fun currentCategory(): FavouriteTabModel? {
		val position = viewBinding?.pager?.currentItem ?: return null
		return categories.getOrNull(position)
	}

	private fun isSimilarTitleScanVisible(): Boolean {
		val category = currentCategory() ?: return false
		return shelfType.value == FavouriteContentType.MANGA &&
			(category.id == FavouritesListFragment.NO_ID || category.id > 0L) &&
			category.count >= 2
	}

	private fun launchSimilarTitleScanner() {
		currentFavouritesList()?.let {
			it.showSimilarTitleScanner()
			return
		}
		// Menu preparation can happen before ViewPager2 attaches the selected page. The menu's
		// visibility no longer depends on that timing; if the user taps immediately, retry after
		// the pager has completed its pending fragment transaction.
		viewBinding?.pager?.post {
			currentFavouritesList()?.showSimilarTitleScanner()
		}
	}

	internal fun rememberCurrentCategory() {
		if (pendingCategoryRestore != null) return
		val tabs = lastCommittedTabs ?: return
		if (tabs.type != displayedContentType || tabs.type != shelfType.value ||
			tabs.setId != viewModel.activeSet.value?.setId
		) return
		val position = viewBinding?.pager?.currentItem ?: return
		val category = tabs.items.getOrNull(position) ?: return
		if (category.id in deletedCategoryIds) return
		contentTypeStore.setLastCategoryId(tabs.type, category.id, viewModel.favouriteSpace)
	}

	private fun currentFavouritesList(): FavouritesListFragment? =
		findCurrentFragment() as? FavouritesListFragment

	private fun installFavouriteSearchHandler() {
		val hint = getString(if (shelfType.value == FavouriteContentType.NOVEL) {
			R.string.search_novel
		} else {
			R.string.search_manga
		})
		val host = activity
		if (host is MainActivity) {
			host.installSharedSearchBarOwner(this, hint, ::enterInlineSearch)
		} else {
			host?.findViewById<SearchBar>(R.id.search_bar)?.setOnClickListener { enterInlineSearch() }
		}
	}

	private fun restoreGlobalSearchHandler() {
		val host = activity ?: return
		if (host is MainActivity) {
			host.releaseSharedSearchBarOwner(this)
			return
		}
		val searchBar = host.findViewById<SearchBar>(R.id.search_bar) ?: return
		val searchView = host.findViewById<SearchView>(R.id.search_view) ?: return
		searchBar.hint = getString(R.string.search_manga)
		searchBar.setOnClickListener { searchView.show() }
	}

	fun openInlineSearch() = enterInlineSearch()

	private fun enterInlineSearch() {
		if (inlineSearchActive) return
		val host = activity ?: return
		val searchBar = host.findViewById<SearchBar>(R.id.search_bar) ?: return
		val edit = inlineSearchEdit ?: createInlineSearchEdit(searchBar) ?: return
		searchSessionActive.value = true
		inlineSearchActive = true
		searchBar.isGone = true
		edit.isVisible = true
		searchBackCallback?.isEnabled = true
		host.findViewById<MaterialButton>(R.id.button_settings)?.apply {
			setIconResource(R.drawable.ic_arrow_back)
			contentDescription = getString(R.string.close)
			setOnClickListener { exitInlineSearch() }
		}
		edit.requestFocus()
		edit.setSelection(edit.text?.length ?: 0)
		edit.post {
			(context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
				?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
		}
	}

	private fun exitInlineSearch(clearQuery: Boolean = true, endSession: Boolean = true) {
		val wasActive = inlineSearchActive
		inlineSearchActive = false
		searchBackCallback?.isEnabled = false
		if (endSession) {
			searchSessionActive.value = false
		}
		if (clearQuery) {
			spaceQuery.value = ""
		}
		val host = activity ?: return
		val searchBar = host.findViewById<SearchBar>(R.id.search_bar) ?: return
		val edit = inlineSearchEdit
		edit?.apply {
			if (clearQuery) setText("")
			clearFocus()
			isGone = true
		}
		val ownsSearchBar = host !is MainActivity || host.ownsSharedSearchBar(this)
		if (ownsSearchBar) searchBar.isVisible = true
		if (host is MainActivity) {
			if (wasActive && ownsSearchBar) host.restoreMainUtilityButton()
		} else if (wasActive) {
			host.findViewById<MaterialButton>(R.id.button_settings)?.apply {
				setIconResource(R.drawable.ic_settings)
				contentDescription = getString(R.string.settings)
				setOnClickListener { router.openSettings() }
			}
		}
		if (edit != null) {
			(host.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
				?.hideSoftInputFromWindow(edit.windowToken, 0)
		}
	}

	private fun createInlineSearchEdit(searchBar: SearchBar): AppCompatEditText? {
		val parent = searchBar.parent as? LinearLayout ?: return null
		val density = resources.displayMetrics.density
		val searchBarParams = searchBar.layoutParams as? LinearLayout.LayoutParams
		val edit = AppCompatEditText(requireContext()).apply {
			layoutParams = LinearLayout.LayoutParams(
				0,
				searchBarParams?.height ?: LinearLayout.LayoutParams.WRAP_CONTENT,
				1f,
			).apply {
				if (searchBarParams != null) {
					marginStart = searchBarParams.marginStart
					marginEnd = searchBarParams.marginEnd
					topMargin = searchBarParams.topMargin
					bottomMargin = searchBarParams.bottomMargin
					gravity = searchBarParams.gravity
				}
			}
			background = searchBar.background?.constantState?.newDrawable(resources)?.mutate()
			hint = if (shelfType.value == FavouriteContentType.NOVEL) {
				getString(R.string.search_novel)
			} else {
				getString(R.string.search_manga)
			}
			setTextColor(searchBar.textView.currentTextColor)
			setHintTextColor(searchBar.textView.currentHintTextColor)
			textSize = searchBar.textView.textSize / resources.displayMetrics.scaledDensity
			gravity = Gravity.CENTER_VERTICAL
			isSingleLine = true
			maxLines = 1
			minimumHeight = (56f * density).toInt()
			setPadding((20f * density).toInt(), 0, (20f * density).toInt(), 0)
			setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
			compoundDrawablePadding = resources.getDimensionPixelOffset(R.dimen.margin_small)
			context.miyorareViewPaletteFromPreferences(viewModel.favouriteSpace == FavouriteSpace.PRIVATE)?.let { palette ->
				val fill = palette.favouritesControlFill(viewModel.favouriteSpace == FavouriteSpace.PRIVATE)
				val search = if (viewModel.favouriteSpace == FavouriteSpace.NORMAL) surfaceMaterial(SurfacePart.SEARCH, palette) else null
				val foreground = search?.ink ?: favouritesControlForeground(fill)
				if (search != null) {
					backgroundTintList = null
					background = StyledSurface(this, search, 28f * density)
				} else backgroundTintList = ColorStateList.valueOf(fill)
				setTextColor(foreground)
				setHintTextColor(foreground)
				compoundDrawableTintList = ColorStateList.valueOf(foreground)
			}
			isGone = true
			setText(spaceQuery.value)
			doAfterTextChanged { spaceQuery.value = it?.toString().orEmpty() }
		}
		parent.addView(edit, parent.indexOfChild(searchBar) + 1)
		inlineSearchEdit = edit
		return edit
	}

	private fun startTitleLoop() {
		if (stopTitleLoop != null || !isResumed || isHidden) return
		val binding = viewBinding ?: return
		val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
		val repeat = FavouriteTitleLoop.requested(
			enabled = prefs.getBoolean(FavouriteTitleMotion.REPEAT_KEY, false),
			space = viewModel.favouriteSpace,
			modern = settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN,
		)
		if (!repeat) return
		stopTitleLoop = binding.layoutCategoryHeader.repeatTitleWhileVisible(viewLifecycleOwner.lifecycleScope) {
			isResumed && !isHidden && !isTabPreviewVisible && titleTransitioning?.invoke() != true &&
				binding.root.animation?.hasEnded() != false
		}
	}

	internal fun onTitleVisit(visit: FavouriteTitleVisit, transitioning: () -> Boolean) {
		titleTransitioning = transitioning
		if (stopTitleLoop != null) return
		// The first transaction may commit before this fragment has a view. Use the host
		// tree, which also contains the reparented AppBar and the landscape title.
		val host = (activity as? AppBarOwner)?.appBar ?: return
		titlePreDraw?.removeListener()
		if (FavouriteHeadingPreferences.isCollapsed(host.context)) return
		titlePreDraw = host.doOnPreDraw {
			titlePreDraw = null
			val binding = viewBinding ?: return@doOnPreDraw
			if (stopTitleLoop != null || isHidden || isTabPreviewVisible) return@doOnPreDraw
			val header = binding.layoutCategoryHeader
			if (!isResumed || !host.hasWindowFocus()) {
				// Focus posts the final Modern presentation on cold start. Wait for its
				// next draw without scheduling frames behind another window.
				onTitleVisit(visit, transitioning)
			} else if (transitioning() || binding.root.animation?.hasEnded() == false || header.awaitingPresentation) {
				onTitleVisit(visit, transitioning)
				host.postInvalidateOnAnimation()
			} else {
				header.playTitleOnEntry(visit, viewModel.favouriteSpace)
			}
		}
	}

	private fun stopTitleMotion() {
		stopTitleLoop?.invoke()
		stopTitleLoop = null
		titlePreDraw?.removeListener()
		titlePreDraw = null
		viewBinding?.layoutCategoryHeader?.stopTitleMotion()
	}

	fun attachTabsToAppBar() {
		val header = viewBinding?.layoutCategoryHeader ?: return
		val appBar = (activity as? AppBarOwner)?.appBar ?: return
		if (header.parent !== appBar) {
			(header.parent as? ViewGroup)?.removeView(header)
			appBar.addView(
				header,
				AppBarLayout.LayoutParams(
					AppBarLayout.LayoutParams.MATCH_PARENT,
					AppBarLayout.LayoutParams.WRAP_CONTENT,
				),
			)
		}
		// The Modern landscape heading lives in MainActivity, unlike the inline title.
		// Keep its existing Private Favourites entry point while this fragment owns the app bar.
		appBar.findViewById<View>(R.id.text_landscape_favourites_title)
			?.setOnClickListener { switchFavouritesSpace() }
		applyHeaderScrollMode(appBar, header)
	}

	private fun applyHeaderScrollMode(appBar: AppBarLayout, header: View) {
		val pinned = FavouriteHeaderScrollMode.current(requireContext()) == FavouriteHeaderScrollMode.PINNED
		val flags = if (pinned) 0 else DEFAULT_APP_BAR_SCROLL_FLAGS
		val host = activity
		for (view in arrayOf(
			host?.findViewById<View>(R.id.insetsHolder),
			host?.findViewById<View>(R.id.layout_search),
			host?.findViewById<View>(R.id.layout_update_prompt),
			header,
		)) {
			(view?.layoutParams as? AppBarLayout.LayoutParams)?.let { params ->
				if (params.scrollFlags != flags) {
					params.scrollFlags = flags
					view.layoutParams = params
				}
			}
		}
		if (pinned) appBar.setExpanded(true, false)
		appBar.requestLayout()
	}

	private fun restoreHostAppBarScrollMode() {
		val host = activity ?: return
		for (id in intArrayOf(R.id.insetsHolder, R.id.layout_search, R.id.layout_update_prompt)) {
			val view = host.findViewById<View>(id) ?: continue
			(view.layoutParams as? AppBarLayout.LayoutParams)?.let { params ->
				if (params.scrollFlags != DEFAULT_APP_BAR_SCROLL_FLAGS) {
					params.scrollFlags = DEFAULT_APP_BAR_SCROLL_FLAGS
					view.layoutParams = params
				}
			}
		}
	}

	fun detachTabsFromAppBar() {
		val binding = viewBinding ?: return
		(activity as? AppBarOwner)?.appBar?.findViewById<View>(R.id.text_landscape_favourites_title)
			?.setOnClickListener(null)
		restoreHostAppBarScrollMode()
		val header = binding.layoutCategoryHeader
		if (header.parent === binding.layoutContent) return
		(header.parent as? ViewGroup)?.removeView(header)
		binding.layoutContent.addView(header, 0)
	}

	companion object {
		private const val STATE_INLINE_SEARCH_ACTIVE = "favourites_inline_search_active"
		private const val STATE_SEARCH_QUERY = "favourites_search_query"
		private const val MAX_CATEGORY_BADGE_COUNT = 99_999
		private const val MENU_CATEGORY_ID_OFFSET = 1
		private const val DEFAULT_APP_BAR_SCROLL_FLAGS = AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or
			AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS or AppBarLayout.LayoutParams.SCROLL_FLAG_SNAP
		internal val searchScopeActive = MutableStateFlow(false)
		internal val searchSessionActive = MutableStateFlow(false)
		private val queries = FavouriteShelfQueries()
		internal fun queryFor(space: FavouriteSpace) = queries.forSpace(space)
		internal val searchQuery get() = queryFor(FavouriteSpace.NORMAL)
	}
}
