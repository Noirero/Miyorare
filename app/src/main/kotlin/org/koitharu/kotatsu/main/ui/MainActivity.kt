package org.koitharu.kotatsu.main.ui

import org.koitharu.kotatsu.core.network.vpn.installVpnIndicator
import android.content.Intent
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.widget.LinearLayout
import androidx.activity.viewModels
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.PopupMenu
import androidx.core.graphics.Insets
import androidx.core.view.GravityCompat
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import androidx.recyclerview.widget.ItemTouchHelper
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_NO_SCROLL
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SNAP
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.search.SearchView
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.KotatsuApp
import org.koitharu.kotatsu.core.ui.EXTRA_MEKAR_LAUNCH
import org.koitharu.kotatsu.core.ui.MekarHandoff
import org.koitharu.kotatsu.core.ui.installMekarSplash
import org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewCoordinator
import org.koitharu.kotatsu.settings.about.whatsnew.traceWhatsNew
import org.koitharu.kotatsu.main.ui.protect.AppProtectHelper
import org.koitharu.kotatsu.browser.AdListUpdateService
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.BottomNavLayout
import org.koitharu.kotatsu.core.ui.MiyorareHeaderShapeDrawable
import org.koitharu.kotatsu.core.ui.prepareNavigationBackground
import org.koitharu.kotatsu.core.ui.MiyorareMenuEntry
import org.koitharu.kotatsu.core.ui.showMiyorareGlassMenu
import org.koitharu.kotatsu.core.ui.applyMiyorareSharedMainChrome
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.util.FadingAppbarMediator
import org.koitharu.kotatsu.core.ui.util.StatusBarScrim
import org.koitharu.kotatsu.core.ui.widgets.SlidingBottomNavigationView
import org.koitharu.kotatsu.core.util.ext.HapticEffect
import org.koitharu.kotatsu.core.util.ext.applySystemAnimatorScale
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.hapticFeedback
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.setOptionalIconsVisibleCompat
import org.koitharu.kotatsu.core.util.ext.start
import org.koitharu.kotatsu.databinding.ActivityMainBinding
import org.koitharu.kotatsu.details.service.MangaPrefetchService
import org.koitharu.kotatsu.favourites.domain.FavouriteHeaderScrollMode
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.explore.ui.ExploreFragment
import org.koitharu.kotatsu.history.ui.HistoryListFragment
import org.koitharu.kotatsu.local.ui.LocalStorageCleanupWorker
import org.koitharu.kotatsu.main.ui.owners.AppBarOwner
import org.koitharu.kotatsu.main.ui.owners.BottomNavOwner
import org.koitharu.kotatsu.main.ui.welcome.OnboardingActivity
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.remotelist.ui.MangaSearchMenuProvider
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionItemCallback
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionListenerImpl
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionMenuProvider
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionViewModel
import org.koitharu.kotatsu.search.ui.suggestion.adapter.SearchSuggestionAdapter
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : BaseActivity<ActivityMainBinding>(), AppBarOwner, BottomNavOwner,
	View.OnClickListener,
	SearchSuggestionItemCallback.SuggestionItemListener,
	MainNavigationDelegate.OnFragmentChangedListener,
	SearchView.TransitionListener {

	@Inject
	lateinit var settings: AppSettings

	@Inject lateinit var whatsNewCoordinator: WhatsNewCoordinator
	@Inject lateinit var appProtectHelper: AppProtectHelper

	private val viewModel by viewModels<MainViewModel>()
	private val searchSuggestionViewModel by viewModels<SearchSuggestionViewModel>()
	private lateinit var navigationDelegate: MainNavigationDelegate
	private var pendingNormalFavouritesNavigation = false
	private lateinit var fadingAppbarMediator: FadingAppbarMediator
	private var showcaseActive = false
	private val overflowMenuProviders = mutableListOf<OverflowMenuProviderEntry>()
	private var isSearchFullyShown = false
	private var mainFabModeKey: String? = null
	private val shrinkFabRunnable = Runnable { viewBinding.fab?.shrink() }
	private var exploreWarmupStarted = false
	private var backgroundWarmupStarted = false
	private var appBackgroundKey: String? = null
	private var backgroundJob: kotlinx.coroutines.Job? = null
	private var launchHandoff: MekarHandoff? = null
	private var defaultLandscapeSearchBottomPadding = 0
	private val exploreWarmupRunnable = Runnable { runExploreWarmupIfIdle() }
	private val backgroundWarmupRunnable = Runnable { runBackgroundWarmupIfIdle() }


	override val appBar: AppBarLayout
		get() = viewBinding.appbar

	override val bottomNav: SlidingBottomNavigationView?
		get() = viewBinding.bottomNav

	internal fun navigationCovers(): android.view.ViewGroup? {
		if (!::navigationDelegate.isInitialized || !supportsSurfaceStyles()) return null
		return (navigationDelegate.primaryFragment as? FavouritesContainerFragment)?.navigationCovers()
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		// Activity.onCreate notifies the application's lifecycle callbacks inside super.
		val firstActivity = (application as? KotatsuApp)?.hasCreatedActivity == false
		super.onCreate(savedInstanceState)
		val showMekar = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && BuildConfig.BUILD_TYPE != "preview" &&
			savedInstanceState == null && intent?.action == Intent.ACTION_MAIN &&
			(isTaskRoot || intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true) &&
			android.animation.ValueAnimator.areAnimatorsEnabled() &&
			!(supportsSurfaceStyles() && surfaceStyles.reduceMotion)
		if (!settings.isOnboardingCompleted) {
			startActivity(Intent(this, OnboardingActivity::class.java).putExtra(EXTRA_MEKAR_LAUNCH, showMekar))
			finish()
			return
		}
		if (showMekar && !settings.isAppProtectionEnabled && intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true) {
			launchHandoff = MekarHandoff.forLaunch(
				firstActivity = firstActivity,
				directLauncher = intent.data == null && !intent.hasExtra(EXTRA_OPEN_WHATS_NEW_DISCOVERY) &&
					!intent.hasExtra(EXTRA_OPEN_NORMAL_FAVOURITES),
				startsInFavourites = settings.mainNavItems.firstOrNull() == NavItem.FAVORITES,
			)
			installMekarSplash(launchHandoff)
			// Submit the small launch window first. Inflate the actual screen behind the
			// running surface on the next main-loop turn, without waiting for the bloom.
			window.decorView.doOnPreDraw { launchMainContent() }
			return
		}
		createMainContent(savedInstanceState)
		if (showMekar) installMekarSplash()
	}

	private fun launchMainContent() {
		lifecycleScope.launch(Dispatchers.Main) {
			lifecycle.withResumed {
				if (isFinishing) return@withResumed
				createMainContent(null)
				ViewCompat.requestApplyInsets(viewBinding.root)
				// The first resume and focus callbacks may have preceded navigation setup.
				deliverPendingNormalFavouritesNavigation()
				deliverDiscoveryRequest()
				requestWhatsNew()
			}
		}
	}

	private fun createMainContent(savedInstanceState: Bundle?) {
		setContentView(ActivityMainBinding.inflate(layoutInflater))
		// Wire global search before destination fragments install inline handlers.
		// SearchView.Behavior binds the anchored bar during layout only when it is
		// not yet set up; early setup prevents it from replacing an inline owner.
		viewBinding.searchView.setupWithSearchBar(viewBinding.searchBar)
		setSupportActionBar(viewBinding.searchBar)
		installVpnIndicator()
		viewBinding.root.applyMiyorareSharedMainChrome()
		// Preserve the effective shared-chrome spacing when restoring non-Explore tabs.
		defaultLandscapeSearchBottomPadding = viewBinding.layoutSearch.paddingBottom
		bindModernUpdatePromptColors()
		// Place the search icon inline, right before the hint, and centre the whole group.
		viewBinding.searchBar.textView.apply {
			gravity = android.view.Gravity.CENTER
			includeFontPadding = false
			setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
			compoundDrawablePadding = resources.getDimensionPixelOffset(R.dimen.margin_small)
		}

		viewBinding.statusBarScrim.background = StatusBarScrim.drawable(this)

		viewBinding.fab?.setOnClickListener(this)
		viewBinding.navRail?.headerView?.findViewById<View>(R.id.railFab)?.setOnClickListener(this)
		viewBinding.bottomNav?.setOnContinueClickListener { viewModel.openLastReader() }
		viewBinding.bottomNav?.setOnContinueLongClickListener { viewModel.openLastDetails() }
		viewBinding.bottomNav?.setContinueButtonOnLeft(settings.isContinueButtonOnLeft)
		viewBinding.buttonOverflow.setOnClickListener(this::showMainOverflowMenu)
		restoreMainUtilityButton()
		viewBinding.buttonUpdate.setOnClickListener { router.openAppUpdate(autoDownload = true) }
		viewBinding.buttonUpdateDismiss.setOnClickListener {
			viewModel.appUpdate.value?.let { settings.dismissedUpdateVersion = it.name }
			viewBinding.layoutUpdatePrompt.isVisible = false
		}
		fadingAppbarMediator =
			FadingAppbarMediator(viewBinding.appbar, viewBinding.layoutSearch)

		navigationDelegate = MainNavigationDelegate(
			navBar = checkNotNull(bottomNav ?: viewBinding.navRail),
			fragmentManager = supportFragmentManager,
			settings = settings,
		)
		navigationDelegate.addOnFragmentChangedListener(this)
		navigationDelegate.onExploreReselected = exploreReselected@{
			if ((navigationDelegate.primaryFragment as? ExploreFragment)?.focusSourceSearch() == true) {
				return@exploreReselected
			}
			if (isSearchFullyShown) {
				viewBinding.searchView.hide()
			} else if (!viewBinding.searchView.isShowing) {
				viewBinding.searchView.show()
			}
		}
		navigationDelegate.onCreate(this, savedInstanceState)
		openNormalFavouritesIfRequested(intent)
		updateAppBackground(navigationDelegate.primaryFragment)
		viewBinding.textViewTitle?.let { tv ->
			navigationDelegate.observeTitle().observe(this) { tv.text = it }
		}
		updateLandscapeHeaderTitle(navigationDelegate.primaryFragment)

		addMainOverflowMenuProvider(MainMenuProvider(viewModel))

		val exitCallback = ExitCallback(this, viewBinding.container)
		onBackPressedDispatcher.addCallback(exitCallback)
		onBackPressedDispatcher.addCallback(navigationDelegate)

		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !resources.getBoolean(R.bool.is_predictive_back_enabled)) {
			val legacySearchCallback = SearchViewLegacyBackCallback(viewBinding.searchView)
			viewBinding.searchView.addTransitionListener(legacySearchCallback)
			onBackPressedDispatcher.addCallback(legacySearchCallback)
		}

		if (savedInstanceState == null) {
			onFirstStart()
		}

		viewModel.onOpenReader.observeEvent(this, this::onOpenReader)
		viewModel.onOpenLastDetails.observeEvent(this) { router.openDetails(it) }
		viewModel.onError.observeEvent(this, SnackbarErrorObserver(viewBinding.container, null))
		viewModel.isLoading.observe(this, this::onLoadingStateChanged)
		viewModel.isResumeEnabled.observe(this, this::onResumeEnabledChanged)
		settings.observe(AppSettings.KEY_NAV_LEGACY, AppSettings.KEY_NORMAL_NAV_LAYOUT).observe(this) { adjustFabVisibility() }
		settings.observe(AppSettings.KEY_NAV_CONTINUE_POSITION).observe(this) {
			viewBinding.bottomNav?.setContinueButtonOnLeft(settings.isContinueButtonOnLeft)
		}
		viewModel.feedCounter.observe(this, ::onFeedCounterChanged)
		viewModel.hasExtensionUpdates.observe(this) { hasUpdates ->
			navigationDelegate.setCounter(NavItem.EXPLORE, if (hasUpdates) -1 else 0)
		}
		viewModel.appUpdate.observe(this) { update ->
			// The dot stays for as long as the update does; only the bubble honours the dismissal.
			viewBinding.badgeSettingsUpdate.visibility = if (update != null) View.VISIBLE else View.GONE
			viewBinding.layoutUpdatePrompt.isVisible =
				!showcaseActive && update != null && update.name != settings.dismissedUpdateVersion
		}
		viewModel.isBottomNavPinned.observe(this, ::setNavbarPinned)
		searchSuggestionViewModel.isIncognitoModeEnabled.observe(this, this::onIncognitoModeChanged)
		setupContainerInsetsListener()
		viewBinding.searchView.addTransitionListener(this)
		viewBinding.searchView.addTransitionListener(exitCallback)
		observeFoldHinge()
		initSearch()
	}

	/** B22: the update bubble is native XML; its Material tokens predate the selected Modern preset. */
	private fun bindModernUpdatePromptColors() {
		val palette = miyorareViewPaletteFromPreferences() ?: return
		viewBinding.cardUpdatePrompt?.setCardBackgroundColor(palette.primaryContainer)
		viewBinding.imageUpdatePromptTail?.imageTintList = ColorStateList.valueOf(palette.primaryContainer)
		viewBinding.textUpdatePrompt?.setTextColor(palette.onPrimaryContainer)
		viewBinding.buttonUpdate.backgroundTintList = ColorStateList.valueOf(palette.primary)
		viewBinding.buttonUpdate.setTextColor(palette.onPrimary)
		viewBinding.buttonUpdateDismiss.iconTint = ColorStateList.valueOf(palette.onPrimaryContainer)
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		if (launchHandoff?.waiting == true) {
			launchHandoff?.cancelWait()
			window.decorView.invalidate()
		}
		setIntent(intent)
		openNormalFavouritesIfRequested(intent)
		deliverDiscoveryRequest()
	}

	override fun onResumeFragments() {
		super.onResumeFragments()
		deliverPendingNormalFavouritesNavigation()
		deliverDiscoveryRequest()
		requestWhatsNew()
	}

	override fun onWindowFocusChanged(hasFocus: Boolean) {
		super.onWindowFocusChanged(hasFocus)
		traceWhatsNew("host focus host=${System.identityHashCode(this)} focused=$hasFocus lifecycle=${lifecycle.currentState}")
		if (hasFocus) {
			deliverDiscoveryRequest()
			requestWhatsNew()
		}
	}

	internal fun whatsNewPresentationBlocker(): String? = when {
		!::navigationDelegate.isInitialized -> "navigation_uninitialized"
		!settings.isOnboardingCompleted -> "onboarding"
		!appProtectHelper.isUnlockedFlow.value -> "locked"
		isFinishing || isDestroyed -> "host_gone"
		!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) -> "not_resumed"
		supportFragmentManager.isStateSaved -> "state_saved"
		!hasWindowFocus() -> "no_window_focus"
		window.decorView.visibility != View.VISIBLE -> "not_visible"
		else -> null
	}

	internal fun canPresentWhatsNew(): Boolean = whatsNewPresentationBlocker() == null

	internal fun requestWhatsNew() {
		val reason = whatsNewPresentationBlocker()
		if (reason == null) {
			whatsNewCoordinator.request(this)
		} else {
			traceWhatsNew("host request blocked host=${System.identityHashCode(this)} reason=$reason")
		}
	}

	internal fun openWhatsNewDiscovery(): Boolean {
		if (!::navigationDelegate.isInitialized || supportFragmentManager.isStateSaved ||
			!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !appProtectHelper.isUnlockedFlow.value ||
			isFinishing || isDestroyed) return false
		return navigationDelegate.showDiscoveryHub()
	}

	private fun deliverDiscoveryRequest() {
		if (intent.getBooleanExtra(EXTRA_OPEN_WHATS_NEW_DISCOVERY, false) && openWhatsNewDiscovery()) {
			intent.removeExtra(EXTRA_OPEN_WHATS_NEW_DISCOVERY)
		}
	}

	private fun openNormalFavouritesIfRequested(intent: Intent?) {
		if (intent?.getBooleanExtra(EXTRA_OPEN_NORMAL_FAVOURITES, false) != true) return
		intent.removeExtra(EXTRA_OPEN_NORMAL_FAVOURITES)
		pendingNormalFavouritesNavigation = true
		if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
			deliverPendingNormalFavouritesNavigation()
		}
	}

	private fun deliverPendingNormalFavouritesNavigation() {
		if (!pendingNormalFavouritesNavigation || !::navigationDelegate.isInitialized ||
			supportFragmentManager.isStateSaved
		) return
		pendingNormalFavouritesNavigation = false
		navigationDelegate.showNormalFavourites()
	}

	override fun onUserInteraction() {
		super.onUserInteraction()
		scheduleColdStartWarmups()
	}

	// A fresh touch must not reach an outgoing visual-only page. Complete only
	// the custom settlement; the navbar still owns its original gesture stream.
	override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
		if (ev.actionMasked == MotionEvent.ACTION_DOWN && ::navigationDelegate.isInitialized) {
			navigationDelegate.finishCustomTransitionOnTouch()
		}
		return super.dispatchTouchEvent(ev)
	}

	override fun onPause() {
		if (::navigationDelegate.isInitialized) {
			navigationDelegate.commitPendingTap()
			navigationDelegate.cancelTabDrag()
		}
		super.onPause()
	}

	override fun onSaveInstanceState(outState: Bundle) {
		if (::navigationDelegate.isInitialized) {
			navigationDelegate.commitPendingTap()
			navigationDelegate.cancelTabDrag()
		}
		super.onSaveInstanceState(outState)
	}

	override fun onDestroy() {
		if (::navigationDelegate.isInitialized) {
			viewBinding.container.removeCallbacks(exploreWarmupRunnable)
			viewBinding.container.removeCallbacks(backgroundWarmupRunnable)
		}
		super.onDestroy()
	}

	override fun onRestoreInstanceState(savedInstanceState: Bundle) {
		super.onRestoreInstanceState(savedInstanceState)
		isSearchFullyShown = viewBinding.searchView.isShowing
		adjustSearchUI(viewBinding.searchView.isShowing)
		navigationDelegate.syncSelectedItem()
	}

	override fun onFragmentChanged(fragment: Fragment, fromUser: Boolean) {
		launchHandoff?.takeIf { it.waiting }?.let { handoff ->
			if (fragment is FavouritesContainerFragment && fragment.isNormalLaunchPage) {
				handoff.bind {
					navigationDelegate.primaryFragment === fragment && fragment.isLaunchPageReady()
				}
			} else {
				handoff.cancelWait()
			}
		}
		if ((fragment is FavouritesContainerFragment || fragment is HistoryListFragment) &&
			viewBinding.searchView.isShowing
		) {
			viewBinding.searchView.hide()
		}
		adjustFabVisibility(topFragment = fragment)
		adjustAppbar(topFragment = fragment)
		updateLandscapeHeaderTitle(fragment)
		updateAppBackground(fragment)
		if (settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN) {
			// Favourites may restore its original toolbar state while detaching. Re-apply the approved
			// shared glass chrome after that lifecycle hand-off so every normal tab keeps one shape.
			viewBinding.root.post {
				viewBinding.root.applyMiyorareSharedMainChrome()
				updateLandscapeHeaderTitle(navigationDelegate.primaryFragment)
			}
		}
		if (fromUser) {
			actionModeDelegate.finishActionMode()
			viewBinding.appbar.setExpanded(true)
		}
	}

	override fun onSupportNavigateUp(): Boolean {
		when (val destination = navigationDelegate.primaryFragment) {
			is ExploreFragment -> if (destination.focusSourceSearch()) return true
			is FavouritesContainerFragment -> {
				destination.openInlineSearch()
				return true
			}
			is HistoryListFragment -> {
				destination.openInlineSearch()
				return true
			}
		}
		if (!viewBinding.searchView.isShowing) viewBinding.searchView.show()
		return true
	}

	override fun addMenuProvider(provider: MenuProvider, owner: LifecycleOwner, state: Lifecycle.State) {
		if (provider !is MangaSearchMenuProvider) { // do not duplicate search menu item
			addMainOverflowMenuProvider(provider, owner, state)
		}
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.fab, R.id.railFab -> {
				v.hapticFeedback(HapticEffect.CONFIRM)
				viewModel.openLastReader()
			}
		}
	}

	private fun addMainOverflowMenuProvider(
		provider: MenuProvider,
		owner: LifecycleOwner? = null,
		state: Lifecycle.State = Lifecycle.State.CREATED,
	) {
		val entry = OverflowMenuProviderEntry(provider, owner, state)
		overflowMenuProviders += entry
		owner?.lifecycle?.addObserver(
			LifecycleEventObserver { _, event ->
				if (event == Lifecycle.Event.ON_DESTROY) {
					overflowMenuProviders -= entry
				}
			},
		)
	}

	internal fun setShowcaseActive(active: Boolean) {
		if (showcaseActive == active) return
		showcaseActive = active
		// Leave the status inset in the app bar. Search ownership stays with the destination.
		viewBinding.layoutSearch.isVisible = !active
		val update = viewModel.appUpdate.value
		viewBinding.layoutUpdatePrompt.isVisible = !active && update != null && update.name != settings.dismissedUpdateVersion
		viewBinding.appbar.setExpanded(true, false)
		setNavbarPinned(settings.isNavBarPinned)
		if (active) bottomNav?.show()
	}

	internal fun showMainOverflowMenu(anchor: View) {
		val providers = overflowMenuProviders
			.filter { it.isActive }
			.map { it.provider }
		val popup = PopupMenu(anchor.context, anchor, GravityCompat.END)
		val menu = popup.menu
		providers.forEach { it.onCreateMenu(menu, popup.menuInflater) }
		providers.forEach { it.onPrepareMenu(menu) }
		if (!menu.hasVisibleItems()) {
			return
		}
		if (settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN) {
			val entries = buildList {
				for (index in 0 until menu.size()) {
					val item = menu.getItem(index)
					if (!item.isVisible) continue
					add(
						MiyorareMenuEntry(
							title = item.title ?: "",
							icon = item.icon,
							enabled = item.isEnabled,
							checkable = item.isCheckable,
							checked = item.isChecked,
							onClick = { providers.any { it.onMenuItemSelected(item) } },
						),
					)
				}
			}
			anchor.showMiyorareGlassMenu(entries) {
				providers.forEach { it.onMenuClosed(menu) }
			}
			return
		}
		menu.setOptionalIconsVisibleCompat(true)
		popup.setForceShowIcon(true)
		popup.setOnMenuItemClickListener { item ->
			providers.any { it.onMenuItemSelected(item) }
		}
		popup.setOnDismissListener {
			providers.forEach { it.onMenuClosed(menu) }
		}
		popup.show()
	}

	/** Restores the shared header action after Favorites temporarily uses it as search Back. */
	fun restoreMainUtilityButton() {
		viewBinding.buttonSettings.apply {
			setIconResource(R.drawable.ic_settings)
			contentDescription = getString(R.string.settings)
			setOnClickListener { router.openSettings() }
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		val barsInsets = insets.getInsets(typeMask)
		val searchBarDefaultMargin = resources.getDimensionPixelOffset(R.dimen.search_bar_margin_horizontal)
		viewBinding.layoutSearch.updateLayoutParams<MarginLayoutParams> {
			marginEnd = searchBarDefaultMargin + barsInsets.end(v)
			marginStart = if (viewBinding.navRail != null) {
				searchBarDefaultMargin
			} else {
				searchBarDefaultMargin + barsInsets.start(v)
			}
		}
		viewBinding.bottomNav?.updatePadding(
			left = barsInsets.left,
			right = barsInsets.right,
			bottom = barsInsets.bottom,
		)
		viewBinding.navRail?.updateLayoutParams<MarginLayoutParams> {
			marginStart = barsInsets.start(v)
			topMargin = barsInsets.top
			bottomMargin = barsInsets.bottom
		}
		viewBinding.statusBarScrim.updateLayoutParams {
			// No status bar to protect when it is hidden (the inset can still be non-zero on
			// cutout devices), so the scrim would just be a stray band at the top.
			height = if (settings.isStatusBarHidden) {
				0
			} else {
				(barsInsets.top * StatusBarScrim.HEIGHT_FACTOR).roundToInt()
			}
		}
		updateContainerBottomMargin()
		return insets.consume(v, typeMask, start = viewBinding.navRail != null).also {
			handleSearchSuggestionsInsets(it)
		}
	}

	override fun onStateChanged(
		searchView: SearchView,
		previousState: SearchView.TransitionState,
		newState: SearchView.TransitionState,
	) {
		val wasOpened = previousState >= SearchView.TransitionState.SHOWING
		val isOpened = newState >= SearchView.TransitionState.SHOWING
		if (isOpened != wasOpened) {
			adjustSearchUI(isOpened)
		}
		isSearchFullyShown = (newState == SearchView.TransitionState.SHOWN)
	}

	override fun onRemoveQuery(query: String) {
		searchSuggestionViewModel.deleteQuery(query)
	}

	override fun onSupportActionModeStarted(mode: ActionMode) {
		super.onSupportActionModeStarted(mode)
		adjustFabVisibility()
		bottomNav?.hide()
		viewBinding.layoutSearch.fadeOutForActionMode()
		updateContainerBottomMargin()
	}

	override fun onSupportActionModeFinished(mode: ActionMode) {
		super.onSupportActionModeFinished(mode)
		adjustFabVisibility()
		bottomNav?.show()
		actionModeDelegate.runAfterActionModeExit {
			viewBinding.layoutSearch.fadeInAfterActionMode()
			updateContainerBottomMargin()
		}
	}

	private fun onOpenReader(manga: Manga) {
		val fab = viewBinding.fab ?: viewBinding.navRail?.headerView
		router.openReader(manga, fab)
	}

	private fun onFeedCounterChanged(counter: Int) {
		navigationDelegate.setCounter(NavItem.FEED, counter)
	}

	private fun onIncognitoModeChanged(isIncognito: Boolean) {
		var options = viewBinding.searchView.getEditText().imeOptions
		options = if (isIncognito) {
			options or EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING
		} else {
			options and EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING.inv()
		}
		viewBinding.searchView.getEditText().imeOptions = options
		invalidateOptionsMenu()
	}

	private fun onLoadingStateChanged(isLoading: Boolean) {
		adjustFabVisibility()
	}

	private fun onResumeEnabledChanged(isEnabled: Boolean) {
		adjustFabVisibility(isResumeEnabled = isEnabled)
	}

	private fun onFirstStart() {
		lifecycleScope.launch(Dispatchers.Main) { // not a default `Main.immediate` dispatcher
			withContext(Dispatchers.Default) {
				LocalStorageCleanupWorker.enqueue(applicationContext)
			}
			withResumed {
				// Do not race first render/first scroll with extension class loading, page prefetch, or AdBlock IO.
				scheduleColdStartWarmups()
			}
		}
	}

	private fun scheduleColdStartWarmups() {
		if (!::navigationDelegate.isInitialized) return
		val container = viewBinding.container
		if (!exploreWarmupStarted) {
			container.removeCallbacks(exploreWarmupRunnable)
			container.postDelayed(exploreWarmupRunnable, EXPLORE_WARMUP_IDLE_DELAY_MS)
		}
		if (!backgroundWarmupStarted) {
			container.removeCallbacks(backgroundWarmupRunnable)
			container.postDelayed(backgroundWarmupRunnable, BACKGROUND_WARMUP_IDLE_DELAY_MS)
		}
	}

	private fun runExploreWarmupIfIdle() {
		if (exploreWarmupStarted) return
		if (!canRunColdStartWarmup()) {
			scheduleColdStartWarmups()
			return
		}
		exploreWarmupStarted = true
		viewModel.warmExploreSources()
	}

	private fun runBackgroundWarmupIfIdle() {
		if (backgroundWarmupStarted) return
		if (!canRunColdStartWarmup()) {
			scheduleColdStartWarmups()
			return
		}
		backgroundWarmupStarted = true
		try {
			MangaPrefetchService.prefetchLast(this)
			if (settings.isAdBlockEnabled) {
				startService(Intent(this, AdListUpdateService::class.java))
			}
		} catch (e: IllegalStateException) {
			// BackgroundServiceStartNotAllowedException if AMS hasn't completed process state transition.
			e.printStackTraceDebug()
		}
	}

	private fun canRunColdStartWarmup(): Boolean =
		lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && hasWindowFocus()

	/**
	 * MainActivity owns one wallpaper layer for every Modern destination.
	 *
	 * Normal Favourites uses the exact sharp authored portrait on this full-screen layer. Its AppBar,
	 * category header and list stay transparent over the same bitmap, removing the old TOP/BODY/list
	 * overlap that could expose a hard visual boundary. Other destinations reuse the cached blurred
	 * APP_BACKGROUND renderer. Private Favourites lives in FavouritesActivity and is intentionally
	 * unaffected.
	 */
	private fun updateAppBackground(topFragment: Fragment?) {
		val backgroundView = viewBinding.appBackground
		val fragment = if (topFragment?.isAdded == true) {
			topFragment
		} else {
			navigationDelegate.primaryFragment
		}
		if (settings.miyorareDesignStyle != MiyorareDesignStyle.MODERN || fragment == null) {
			backgroundJob?.cancel()
			appBackgroundKey = null
			backgroundView.isVisible = false
			return
		}

		val palette = miyorareViewPaletteFromPreferences() ?: run {
			backgroundView.isVisible = false
			return
		}
		val isFavourites = fragment is FavouritesContainerFragment
		val variant = if (isFavourites) {
			MiyorareHeaderShapeDrawable.Variant.FAVOURITES_TOP
		} else {
			MiyorareHeaderShapeDrawable.Variant.APP_BACKGROUND
		}
		val key = buildString {
			append(if (isFavourites) "favourites-sharp" else "shared-blur")
			append(':')
			append(palette.preset.name)
			append(':')
			append(palette.background)
			append(':')
			append(palette.primary)
			append(':')
			append(palette.accent)
			append(':')
			append(palette.customBackgroundRevision)
		}
		if (appBackgroundKey != key) {
			backgroundJob?.cancel()
			appBackgroundKey = key
			backgroundJob = prepareNavigationBackground(backgroundView, palette, variant)
		}
		backgroundView.isVisible = true
	}

	// The appbar keeps fitsSystemWindows=false on every tab: the WindowInsetHolder child provides the
	// status bar clearance. Toggling fitsSystemWindows per-tab (as Favourites used to) left AppBarLayout
	// with a stale pinned-inset region and scroll range after switching, randomly locking it expanded.
	/** Only modern landscape uses a condensed toolbar/title arrangement. */
	private fun updateLandscapeHeaderTitle(fragment: Fragment?) {
		val isModernLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
			viewBinding.navRail != null && settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN
		val isFavourites = isModernLandscape && fragment is FavouritesContainerFragment
		val isExplore = isModernLandscape && fragment is ExploreFragment
		viewBinding.textViewTitle?.isVisible = !isFavourites && !isExplore
		viewBinding.root.findViewById<View>(R.id.landscape_favourites_heading)?.isVisible = isFavourites
		// Explore has no leading hero title, so reclaim the toolbar's bottom gap for its tab rail.
		if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
			viewBinding.navRail != null && !isFavourites
		) {
			viewBinding.layoutSearch.apply {
				val bottomPadding = if (isExplore) 0 else defaultLandscapeSearchBottomPadding
				if (paddingBottom != bottomPadding) {
					setPaddingRelative(paddingStart, paddingTop, paddingEnd, bottomPadding)
				}
			}
		}
	}

	private fun adjustAppbar(topFragment: Fragment) {
		if (topFragment is FavouritesContainerFragment) {
			fadingAppbarMediator.bind()
			topFragment.attachTabsToAppBar()
		} else {
			fadingAppbarMediator.unbind()
			val favourites = supportFragmentManager
				.findFragmentByTag(FavouritesContainerFragment::class.java.name)
			(favourites as? FavouritesContainerFragment)?.detachTabsFromAppBar()
		}
	}

	private fun adjustFabVisibility(
		isResumeEnabled: Boolean = viewModel.isResumeEnabled.value,
		topFragment: Fragment? = navigationDelegate.primaryFragment,
		isSearchOpened: Boolean = viewBinding.searchView.isShowing,
	) {
		val fragment = if (topFragment?.isAdded == true) {
			topFragment
		} else {
			navigationDelegate.primaryFragment
		}
		// When the modern floating bar is shown, the "continue reading" action lives on it as a
		// standalone circular button (handled below), so it must never appear as a FAB. In legacy
		// navigation mode — or on the tablet nav rail, which has no floating bar — it keeps the old
		// behaviour of a FAB shown only inside the history tab.
		val useFloatingContinue = viewBinding.bottomNav?.let { it.layoutFor(settings) != BottomNavLayout.LEGACY } == true
		if (!useFloatingContinue && isResumeEnabled && !actionModeDelegate.isActionModeStarted &&
			!isSearchOpened && fragment is HistoryListFragment
		) {
			showMainFab("continue", ::configureContinueFab)
		} else {
			hideMainFab()
		}
		viewBinding.bottomNav?.setContinueVisible(useFloatingContinue && isResumeEnabled)
	}

	private fun showMainFab(
		modeKey: String,
		configure: (ExtendedFloatingActionButton) -> Unit,
	) {
		navigationDelegate.navRailHeader?.railFab?.let { railFab ->
			configure(railFab)
			railFab.isVisible = true
		}
		val fab = viewBinding.fab ?: run {
			mainFabModeKey = modeKey
			return
		}
		configure(fab)
		val isModeChanged = mainFabModeKey != modeKey
		mainFabModeKey = modeKey
		if (!fab.isVisible || isModeChanged) {
			// Show the full label, then collapse to just the icon after a short delay every time the
			// owning page is (re)opened.
			fab.extend()
			fab.show()
			fab.removeCallbacks(shrinkFabRunnable)
			fab.postDelayed(shrinkFabRunnable, FAB_SHRINK_DELAY_MS)
		}
	}

	private fun hideMainFab() {
		navigationDelegate.navRailHeader?.railFab?.isVisible = false
		mainFabModeKey = null
		val fab = viewBinding.fab ?: return
		if (fab.isVisible) {
			fab.removeCallbacks(shrinkFabRunnable)
			fab.hide()
		}
	}

	private fun configureContinueFab(fab: ExtendedFloatingActionButton) {
		fab.setText(R.string._continue)
		fab.setIconResource(R.drawable.ic_read)
		fab.isEnabled = !viewModel.isLoading.value
	}

	private fun adjustSearchUI(isOpened: Boolean) {
		val appBarScrollFlags = if (isOpened) {
			SCROLL_FLAG_NO_SCROLL
		} else {
			SCROLL_FLAG_SCROLL or SCROLL_FLAG_ENTER_ALWAYS or SCROLL_FLAG_SNAP
		}
		viewBinding.insetsHolder.updateLayoutParams<AppBarLayout.LayoutParams> {
			scrollFlags = appBarScrollFlags
		}
		adjustFabVisibility(isSearchOpened = isOpened)
		bottomNav?.showOrHide(!isOpened)
		updateContainerBottomMargin()
	}

	private fun handleSearchSuggestionsInsets(insets: WindowInsetsCompat) {
		val typeMask = WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.systemBars()
		val barsInsets = insets.getInsets(typeMask)
		// Add a gap between the active search field and the content below it (filter chips / suggestions).
		val topGap = resources.getDimensionPixelOffset(R.dimen.list_spacing_large)
		viewBinding.recyclerViewSearch.setPadding(barsInsets.left, topGap, barsInsets.right, barsInsets.bottom)
	}

	private fun initialGlobalSearchScope(): Boolean? =
		(navigationDelegate.primaryFragment as? ExploreFragment)?.globalSearchNovelScope

	private fun initSearch() {
		val listener = SearchSuggestionListenerImpl(
			router, viewBinding.searchView, searchSuggestionViewModel, ::initialGlobalSearchScope,
		)
		val adapter = SearchSuggestionAdapter(listener)
		viewBinding.searchView.toolbar.addMenuProvider(
			SearchSuggestionMenuProvider(this, searchSuggestionViewModel),
		)
		viewBinding.searchView.editText.addTextChangedListener(listener)
		viewBinding.recyclerViewSearch.adapter = adapter
		viewBinding.searchView.editText.setOnEditorActionListener(listener)
		viewBinding.searchView.hint = getString(R.string.search)

		viewBinding.searchView.observeState()
			.map { it >= SearchView.TransitionState.SHOWING }
			.distinctUntilChanged()
			.flatMapLatest { isShowing ->
				if (isShowing) {
					searchSuggestionViewModel.setOriginScope(initialGlobalSearchScope())
					searchSuggestionViewModel.suggestion
				} else {
					searchSuggestionViewModel.setOriginScope(null)
					emptyFlow()
				}
			}.observe(this, adapter)
		searchSuggestionViewModel.onError.observeEvent(
			this,
			SnackbarErrorObserver(viewBinding.recyclerViewSearch, null),
		)
		ItemTouchHelper(SearchSuggestionItemCallback(this))
			.attachToRecyclerView(viewBinding.recyclerViewSearch)
	}

	private fun setNavbarPinned(isPinned: Boolean) {
		val bottomNavBar = viewBinding.bottomNav
		bottomNavBar?.isPinned = isPinned
		// The bottom-bar preference can emit after Favorites has attached its header.
		// Unpinning the bar must not undo the independently pinned Favorites header.
		val favouritesHeaderPinned = navigationDelegate.primaryFragment is FavouritesContainerFragment &&
			FavouriteHeaderScrollMode.current(this) == FavouriteHeaderScrollMode.PINNED
		for (view in viewBinding.appbar.children) {
			val lp = view.layoutParams as? AppBarLayout.LayoutParams ?: continue
			val scrollFlags = if (isPinned || favouritesHeaderPinned || showcaseActive) {
				lp.scrollFlags and SCROLL_FLAG_SCROLL.inv()
			} else {
				lp.scrollFlags or SCROLL_FLAG_SCROLL
			}
			if (scrollFlags != lp.scrollFlags) {
				lp.scrollFlags = scrollFlags
				view.layoutParams = lp
			}
		}
		updateContainerBottomMargin()
		// Re-dispatch window insets so child fragments update their RecyclerView bottom padding.
		ViewCompat.requestApplyInsets(viewBinding.container)
	}

	private fun setupContainerInsetsListener() {
		val container = viewBinding.container
		val host = container.parent as View
		val bar = viewBinding.bottomNav
		val bars = WindowInsetsCompat.Type.systemBars()
		var original: WindowInsetsCompat? = null
		var applied = -1
		var previous = -1
		fun clearance(system: Int) = mainContentClearance(
			system, host.height, container.bottom,
			bar?.takeIf { it.visibility == View.VISIBLE && it.height > 0 }?.y?.toInt(),
		)

		ViewCompat.setOnApplyWindowInsetsListener(container) { _, insets ->
			original = insets
			val current = insets.getInsets(bars)
			applied = clearance(current.bottom)
			if (applied == current.bottom) insets else WindowInsetsCompat.Builder(insets)
				.setInsets(bars, Insets.of(current.left, current.top, current.right, applied))
				.build()
		}
		// AppBarLayout can offset the container past the window. Both bottom bar styles
		// also translate without a layout pass. Redispatch only once the geometry settles,
		// so scrolling does not continuously lay out every retained tab.
		container.viewTreeObserver.addOnPreDrawListener {
			val source = original
			if (source != null) {
				val now = clearance(source.getInsets(bars).bottom)
				if (now != applied) {
					if (now == previous) ViewCompat.dispatchApplyWindowInsets(container, source)
					else container.postInvalidateOnAnimation()
				}
				previous = now
			}
			true
		}
	}

	private fun updateContainerBottomMargin() {
		// The bottom navigation bar is a floating pill. Content fills the full height *behind* it
		// so the bar looks floating — the container never gets a bottom margin for the nav bar.
		// Extra scrollable space is handled by augmenting window insets dispatched to
		// child fragments (see the container insets listener set up in onCreate).
		with(viewBinding.container) {
			val params = layoutParams as MarginLayoutParams
			if (params.bottomMargin != 0) {
				params.bottomMargin = 0
				layoutParams = params
			}
		}
	}

	private fun View.fadeOutForActionMode() {
		animate().cancel()
		isInvisible = false
		animate()
			.alpha(0f)
			.setDuration(ACTION_MODE_TOP_BAR_FADE_DURATION_MS)
			.applySystemAnimatorScale(context)
			.withEndAction {
				isInvisible = true
				alpha = 0f
			}
			.start()
	}

	private fun View.fadeInAfterActionMode() {
		animate().cancel()
		val targetAlpha = fadingAppbarMediator.targetAlpha
		alpha = 0f
		isInvisible = false
		animate()
			.alpha(targetAlpha)
			.setDuration(ACTION_MODE_TOP_BAR_FADE_DURATION_MS)
			.applySystemAnimatorScale(context)
			.withEndAction {
				alpha = targetAlpha
			}
			.start()
	}

	private fun observeFoldHinge() {
		val spacer = viewBinding.foldHingeSpacer ?: return
		lifecycleScope.launch {
			WindowInfoTracker.getOrCreate(this@MainActivity)
				.windowLayoutInfo(this@MainActivity)
				.collect { layoutInfo ->
					val hingeWidth = layoutInfo.displayFeatures
						.filterIsInstance<FoldingFeature>()
						.firstOrNull { it.isSeparating && it.orientation == FoldingFeature.Orientation.VERTICAL }
						?.bounds
						?.width()
						?: 0
					spacer.isVisible = hingeWidth > 0
					spacer.updateLayoutParams<LinearLayout.LayoutParams> {
						width = hingeWidth
					}
				}
		}
	}

	private fun SearchView.observeState() = callbackFlow {
		val listener = SearchView.TransitionListener { _, _, state ->
			trySendBlocking(state)
		}
		addTransitionListener(listener)
		awaitClose { removeTransitionListener(listener) }
	}

	companion object {
		const val EXTRA_OPEN_NORMAL_FAVOURITES = "open_normal_favourites"
		internal const val EXTRA_OPEN_WHATS_NEW_DISCOVERY = "open_whats_new_discovery"

		private const val FAB_SHRINK_DELAY_MS = 1500L
		private const val ACTION_MODE_TOP_BAR_FADE_DURATION_MS = 150L
		private const val EXPLORE_WARMUP_IDLE_DELAY_MS = 900L
		private const val BACKGROUND_WARMUP_IDLE_DELAY_MS = 2500L
	}
}

private data class OverflowMenuProviderEntry(
	val provider: MenuProvider,
	val owner: LifecycleOwner?,
	val minState: Lifecycle.State,
) {

	val isActive: Boolean
		get() = owner?.lifecycle?.currentState?.isAtLeast(minState) ?: true
}

/** All coordinates are relative to the same CoordinatorLayout. The bottom bar includes system padding. */
internal fun mainContentClearance(system: Int, windowBottom: Int, contentBottom: Int, barTop: Int?): Int {
	if (windowBottom <= 0 || contentBottom <= 0) return system
	val safeBottom = minOf(windowBottom - system, barTop ?: windowBottom)
	return (contentBottom - safeBottom).coerceAtLeast(0)
}
