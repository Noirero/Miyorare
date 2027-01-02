package org.koitharu.kotatsu.settings

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.viewModels
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePaddingRelative
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentFactory
import androidx.fragment.app.commit
import androidx.fragment.app.commitNow
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.MiyorareHeaderShapeDrawable
import org.koitharu.kotatsu.core.ui.prepareNavigationBackground
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.isPowerSaveMode
import org.koitharu.kotatsu.core.ui.miyorareViewPalette
import org.koitharu.kotatsu.core.util.ext.bindExpandedSearchTitle
import org.koitharu.kotatsu.core.util.ext.buildBundle
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.start
import org.koitharu.kotatsu.core.util.ext.textAndVisible
import org.koitharu.kotatsu.databinding.ActivitySettingsBinding
import org.koitharu.kotatsu.main.ui.owners.AppBarOwner
import org.koitharu.kotatsu.settings.about.AboutSettingsFragment
import org.koitharu.kotatsu.settings.about.whatsnew.FeatureDestination
import org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewDestinationRouter
import org.koitharu.kotatsu.settings.discord.DiscordSettingsFragment
import org.koitharu.kotatsu.settings.fonts.FontSettingsFragment
import org.koitharu.kotatsu.settings.search.SettingsItem
import org.koitharu.kotatsu.settings.search.SettingsSearchFragment
import org.koitharu.kotatsu.settings.search.SettingsSearchViewModel
import org.koitharu.kotatsu.settings.sources.ExtensionsSettingsFragment
import org.koitharu.kotatsu.settings.sources.SourceSettingsFragment
import org.koitharu.kotatsu.settings.appearance.MangaDetailsStylesFragment
import org.koitharu.kotatsu.settings.sources.migration.BrokenSourcesMigrationFragment
import org.koitharu.kotatsu.settings.tracker.TrackerSettingsFragment
import org.koitharu.kotatsu.sync.ui.SyncSettingsFragment
import javax.inject.Inject

@AndroidEntryPoint
class SettingsActivity :
	BaseActivity<ActivitySettingsBinding>(),
	PreferenceFragmentCompat.OnPreferenceStartFragmentCallback,
	AppBarOwner {

	@Inject lateinit var settings: AppSettings
	@Inject lateinit var visualEffectPreferences: VisualEffectPreferences

	override val appBar: AppBarLayout
		get() = viewBinding.appbar

	private val isMasterDetails
		get() = viewBinding.containerMaster != null

	private val isPrivateSettings: Boolean
		get() = intent?.action == AppRouter.ACTION_PRIVATE_EXTENSIONS_SETTINGS

	private val viewModel: SettingsSearchViewModel by viewModels()

	override fun setTitle(title: CharSequence?) {
		super.setTitle(title)
		findViewById<CollapsingToolbarLayout>(R.id.collapsingToolbarLayout)?.title = title
	}

	override fun setTitle(titleId: Int) {
		setTitle(getText(titleId))
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		if (isPrivateSettings) {
			window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
		}
		super.onCreate(savedInstanceState)
		if (!isPrivateSettings && savedInstanceState == null) applyNavigationTransition(opening = true)
		setContentView(ActivitySettingsBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		if (settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN) {
			visualEffectPreferences.level.observe(this, ::applyModernSettingsChrome)
		}
		val fm = supportFragmentManager
		val currentFragment = fm.findFragmentById(R.id.container)
		if (currentFragment == null || (isMasterDetails && currentFragment is RootSettingsFragment)) {
			openDefaultFragment()
		}
		if (isMasterDetails && fm.findFragmentById(R.id.container_master) == null) {
			supportFragmentManager.commit {
				setReorderingAllowed(true)
				replace(R.id.container_master, RootSettingsFragment())
			}
		}
		viewBinding.buttonJourneyModel?.setOnClickListener { onJourneyModelButtonClick?.invoke() }
		viewModel.isSearchActive.observe(this, ::toggleSearchMode)
		viewModel.onNavigateToPreference.observeEvent(this, ::navigateToPreference)
		observeFoldHinge()
	}

	override fun isPrivateVaultContent(): Flow<Boolean> = flowOf(isPrivateSettings)

	override fun finish() {
		if (!isPrivateSettings && android.os.Build.VERSION.SDK_INT >= 34) applyNavigationTransition(opening = false)
		super.finish()
		if (!isPrivateSettings && android.os.Build.VERSION.SDK_INT < 34) applyNavigationTransition(opening = false)
	}

	private var backgroundJob: kotlinx.coroutines.Job? = null

	/** Normal Modern Settings shares the blurred Favourites wallpaper; Private keeps its own surface. */
	private fun applyModernSettingsChrome(level: VisualEffectLevel) {
		backgroundJob?.cancel()
		val palette = miyorareViewPalette(settings, level)
		if (isPrivateSettings) {
			viewBinding.root.setBackgroundColor(palette.background)
		} else {
			backgroundJob = prepareNavigationBackground(viewBinding.root, palette, MiyorareHeaderShapeDrawable.Variant.APP_BACKGROUND)
		}
		val chromeSurface = if (isPrivateSettings) {
			palette.surface
		} else {
			ColorUtils.setAlphaComponent(palette.surface, if (ColorUtils.calculateLuminance(palette.background) >= 0.5) 204 else 218)
		}
		viewBinding.appbar.apply {
			setBackgroundColor(if (isPrivateSettings) chromeSurface else Color.TRANSPARENT)
			elevation = 0f
		}
		viewBinding.collapsingToolbarLayout?.apply {
			setContentScrimColor(chromeSurface)
			setStatusBarScrimColor(chromeSurface)
			setCollapsedTitleTextColor(palette.onSurface)
			setExpandedTitleColor(palette.onSurface)
		}
		viewBinding.toolbar.apply {
			setBackgroundColor(Color.TRANSPARENT)
			setTitleTextColor(palette.onSurface)
			navigationIcon?.setTint(palette.onSurface)
			overflowIcon?.setTint(palette.onSurfaceVariant)
		}
		viewBinding.textViewHeader?.setTextColor(palette.onSurface)
		findViewById<TextView>(R.id.text_title_search)?.setTextColor(palette.onSurface)
		viewBinding.buttonJourneyModel?.apply {
			imageTintList = android.content.res.ColorStateList.valueOf(palette.onSurface)
			background = android.graphics.drawable.GradientDrawable().apply {
				shape = android.graphics.drawable.GradientDrawable.OVAL
				setColor(palette.surface)
			}
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		systemBarsBottomPx = bars.bottom
		val isTablet = viewBinding.containerMaster != null
		viewBinding.appbar.updatePaddingRelative(
			start = bars.start(v),
			top = bars.top,
			end = if (isTablet) 0 else bars.end(v),
		)
		viewBinding.textViewHeader?.updateLayoutParams<ViewGroup.MarginLayoutParams> {
			marginEnd = bars.end(v)
			topMargin = bars.top
		}
		return insets
	}

	/**
	 * While the search action view is expanded, Toolbar hides the CollapsingToolbarLayout's title
	 * anchor, so the CTL cannot draw the title even in the expanded position. Swap in a real
	 * TextView at the expanded title's exact position for the duration of the search.
	 */
	private fun applySearchTitleOverlay(isSearchActive: Boolean) {
		val ctl = findViewById<CollapsingToolbarLayout>(R.id.collapsingToolbarLayout) ?: return
		findViewById<TextView>(R.id.text_title_search)?.bindExpandedSearchTitle(ctl, ctl.title, isSearchActive)
	}

	override fun onPreferenceStartFragment(
		caller: PreferenceFragmentCompat,
		pref: Preference,
	): Boolean {
		val fragmentName = pref.fragment ?: return false
		openFragment(
			fragmentClass = FragmentFactory.loadFragmentClass(classLoader, fragmentName),
			args = pref.peekExtras(),
			isFromRoot = false,
		)
		return true
	}

	/** Latest system bars bottom inset in pixels, for Compose content hosted here. */
	var systemBarsBottomPx: Int = 0
		private set

	/** Click handler for the header's Journey panel model button, owned by RootSettingsFragment. */
	var onJourneyModelButtonClick: (() -> Unit)? = null

	/** Shows or hides the Journey panel model button at the end of the header title row. */
	fun setJourneyModelButtonVisible(visible: Boolean) {
		viewBinding.buttonJourneyModel?.isVisible = visible
	}

	fun setSectionTitle(title: CharSequence?) {
		viewBinding.textViewHeader?.apply {
			textAndVisible = title
		} ?: setTitle(title ?: getString(R.string.settings))
	}

    override fun onSupportNavigateUp(): Boolean {
        val current = supportFragmentManager.findFragmentById(R.id.container)
        if (current is MangaDetailsStylesFragment && !supportFragmentManager.isStateSaved) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        if ((current as? BrokenSourcesMigrationFragment)?.navigateBackWithinSource() == true) return true
        return super.onSupportNavigateUp()
    }

	fun openFragment(fragmentClass: Class<out Fragment>, args: Bundle?, isFromRoot: Boolean) {
		if (fragmentClass == PrivateFavouritesSettingsFragment::class.java) return
		viewModel.discardSearch()
		val fm = supportFragmentManager
		val current = fm.findFragmentById(R.id.container)
		val hasFragment = current != null
		current?.apply {
			exitTransition = settingsTransition(forward = true)
			reenterTransition = settingsTransition(forward = false)
		}
		val fragment = fm.fragmentFactory.instantiate(classLoader, fragmentClass.name).apply {
			arguments = args
			enterTransition = settingsTransition(forward = true)
			returnTransition = settingsTransition(forward = false)
		}
		fm.commit {
			setReorderingAllowed(true)
			replace(R.id.container, fragment)
			if (!isMasterDetails || (hasFragment && !isFromRoot)) {
				addToBackStack(null)
			}
		}
	}

	private fun settingsTransition(forward: Boolean): MaterialSharedAxis? {
		if (!isPrivateSettings && (!isAnimationsEnabled || isPowerSaveMode() || surfaceStyles.minimalNavigationMotion)) return null
		return MaterialSharedAxis(MaterialSharedAxis.X, forward).apply {
			duration = if (isPrivateSettings) SETTINGS_NAV_TRANSITION_DURATION_MS
				else resources.getInteger(R.integer.navigation_slide_duration).toLong()
		}
	}

	private fun toggleSearchMode(isEnabled: Boolean) {
		applySearchTitleOverlay(isEnabled)
		if (isEnabled &&
			supportFragmentManager.findFragmentById(R.id.container_search) == null
		) {
			supportFragmentManager.commitNow {
				setReorderingAllowed(true)
				add(R.id.container_search, SettingsSearchFragment::class.java, null)
			}
		}
		viewBinding.containerSearch.isVisible = isEnabled
		if (!isEnabled) {
			invalidateOptionsMenu()
		}
	}

	private fun openDefaultFragment() {
		val fragment = when (intent?.action) {
			WhatsNewDestinationRouter.ACTION_OPEN -> FeatureDestination.parse(
				intent.getStringExtra(WhatsNewDestinationRouter.EXTRA_DESTINATION),
			)?.let(WhatsNewDestinationRouter::settingsFragment)
			AppRouter.ACTION_PRIVATE_EXTENSIONS_SETTINGS -> ExtensionsSettingsFragment()
			AppRouter.ACTION_APP_FONT_SETTINGS -> FontSettingsFragment()
			AppRouter.ACTION_READER -> ReaderSettingsFragment()
			AppRouter.ACTION_SUGGESTIONS -> SuggestionsSettingsFragment()
			AppRouter.ACTION_TRACKER -> TrackerSettingsFragment()
			AppRouter.ACTION_SYNC -> SyncSettingsFragment()
			AppRouter.ACTION_MIGRATION_REVIEW -> org.koitharu.kotatsu.settings.sources.migration.SourceMangaListFragment().apply {
				val mangaId = intent.getLongExtra(AppRouter.KEY_ID, 0L)
				arguments = org.koitharu.kotatsu.settings.sources.migration.SourceMangaListFragment.argsForMangaIds(
					listOf(mangaId),
					getString(R.string.manga_migration),
				)
			}
			AppRouter.ACTION_MIGRATION -> org.koitharu.kotatsu.settings.sources.migration.BrokenSourcesMigrationFragment()
			AppRouter.ACTION_SOURCES -> ExtensionsSettingsFragment()
			AppRouter.ACTION_MANAGE_DISCORD -> DiscordSettingsFragment()
			org.koitharu.kotatsu.core.network.vpn.OPEN_VPN -> VpnSettingsFragment()
			AppRouter.ACTION_PROXY -> ProxySettingsFragment()
			AppRouter.ACTION_MANAGE_DOWNLOADS -> DownloadsSettingsFragment()
			AppRouter.ACTION_SOURCE -> SourceSettingsFragment.newInstance(
				MangaSource(intent.getStringExtra(AppRouter.KEY_SOURCE)),
				intent.getBooleanExtra(AppRouter.KEY_SCROLL_TO_LANGUAGE, false),
			)

			Intent.ACTION_VIEW -> {
				when (intent.data?.host) {
					HOST_ABOUT -> AboutSettingsFragment()
					else -> null
				}
			}

			else -> null
		} ?: if (isMasterDetails) AppearanceSettingsFragment() else RootSettingsFragment()
		supportFragmentManager.commit {
			setReorderingAllowed(true)
			replace(R.id.container, fragment)
		}
	}

	private fun navigateToPreference(item: SettingsItem) {
		val appearance = item.fragmentClass == AppearanceSettingsFragment::class.java
		val args = buildBundle(2) {
			putString(ARG_PREF_KEY, item.key)
			if (appearance) putInt(AppearanceSettingsFragment.ARG_CONTROL, item.titleRes)
		}
		openFragment(item.fragmentClass, args, true)
		org.koitharu.kotatsu.settings.compose.SettingsSearchHighlight.request(
			if (appearance || item.fragmentClass == org.koitharu.kotatsu.settings.appearance.SurfaceStylesFragment::class.java) {
				null
			} else item.title.toString(),
		)
	}

	private fun observeFoldHinge() {
		val spacer = viewBinding.foldHingeSpacer ?: return
		lifecycleScope.launch {
			WindowInfoTracker.getOrCreate(this@SettingsActivity)
				.windowLayoutInfo(this@SettingsActivity)
				.collect { layoutInfo ->
					val hingeWidth = layoutInfo.displayFeatures
						.filterIsInstance<FoldingFeature>()
						.firstOrNull { it.isSeparating && it.orientation == FoldingFeature.Orientation.VERTICAL }
						?.bounds
						?.width()
						?: 0
					spacer.isVisible = hingeWidth > 0
					spacer.updateLayoutParams {
						width = hingeWidth
					}
				}
			}
	}

	companion object {
		private const val HOST_ABOUT = "about"
		private const val SETTINGS_NAV_TRANSITION_DURATION_MS = 120L
		const val ARG_PREF_KEY = "pref_key"
	}
}
