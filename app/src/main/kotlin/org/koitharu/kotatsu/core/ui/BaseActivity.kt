package org.koitharu.kotatsu.core.ui

import android.app.assist.AssistContent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.annotation.CallSuper
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.view.ActionMode
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.Toolbar
import androidx.core.app.ActivityCompat
import androidx.core.view.OnApplyWindowInsetsListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.viewbinding.ViewBinding
import com.google.android.material.appbar.CollapsingToolbarLayout
import dagger.hilt.android.EntryPointAccessors
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.fonts.AppFontContextWrapper
import org.koitharu.kotatsu.core.fonts.AppFontHolder
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.util.ActionModeDelegate
import org.koitharu.kotatsu.core.ui.util.ActivityRecreationHandle
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.isPowerSaveMode
import org.koitharu.kotatsu.core.ui.util.applyTonalTopBarStyle
import org.koitharu.kotatsu.core.util.ext.adjustPopupMenuIcons
import org.koitharu.kotatsu.core.util.ext.isWebViewUnavailable
import org.koitharu.kotatsu.core.util.ext.setOptionalIconsVisibleCompat
import org.koitharu.kotatsu.main.ui.protect.ScreenshotPolicyHelper
import org.koitharu.kotatsu.reader.ui.ReaderActivity
import org.koitharu.kotatsu.reader.ui.colorfilter.ColorFilterConfigActivity
import org.koitharu.kotatsu.settings.reader.ReaderTapGridConfigActivity

import org.koitharu.kotatsu.download.ui.floating.FloatingDownloadHost
import org.koitharu.kotatsu.download.ui.list.DownloadsActivity

abstract class BaseActivity<B : ViewBinding> :
	AppCompatActivity(),
	OnApplyWindowInsetsListener,
	ScreenshotPolicyHelper.ContentContainer {

	private var floatingDownloadHost: FloatingDownloadHost? = null
	protected open fun showFloatingDownloadOnPage(): Boolean = true

	private var isAmoledTheme = false
	private var normalChoices: Lazy<MiyorareViewPalette?>? = null

	lateinit var viewBinding: B
		private set

	protected lateinit var exceptionResolver: ExceptionResolver
		private set

	@JvmField
	val actionModeDelegate = ActionModeDelegate()

	protected lateinit var entryPoint: BaseActivityEntryPoint

	private val statusBarPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
		if (key == AppSettings.KEY_HIDE_STATUS_BAR) {
			applyStatusBarVisibility(entryPoint.settings.isStatusBarHidden)
			ViewCompat.requestApplyInsets(window.decorView)
		}
	}

	override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
		val handled = super.dispatchTouchEvent(ev)
		if (PerformanceDiagnostics.enabled) PerformanceDiagnostics.input(this, ev.actionMasked, ev.eventTime)
		return handled
	}

	override fun onEnterAnimationComplete() {
		super.onEnterAnimationComplete()
		PerformanceDiagnostics.milestone(this, "enter_animation_complete")
	}

	override fun attachBaseContext(newBase: Context) {
		entryPoint = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(newBase.applicationContext)
		// Built-in fonts and icons need no install-directory scan. Active packs
		// still populate their holders before inflation; Preview keeps its existing path.
		val settings = entryPoint.settings
		if (BuildConfig.BUILD_TYPE == "preview" || settings.appFontPackId != null) entryPoint.fontPackRepository
		if (BuildConfig.BUILD_TYPE == "preview" || settings.appIconPackId != null) entryPoint.iconPackRepository
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
			AppCompatDelegate.setApplicationLocales(settings.appLocales)
		}
		super.attachBaseContext(
			AppFontContextWrapper.wrap(newBase.withUiScale(settings.uiScalePercent)),
		)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		// Register before super restores fragments, so created events are observable on API 26+.
		PerformanceDiagnostics.registerFragments(this)
		val settings = entryPoint.settings
		// The platform remembers this override for the next cold-start splash (API 31+).
		SplashThemeController.sync(this, settings.theme)
		isAmoledTheme = settings.isAmoledTheme
		setTheme(settings.colorScheme.styleResId)
		if (settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN) {
			setTheme(R.style.ThemeOverlay_MiyorareModern)
		}
		if (isAmoledTheme) {
			setTheme(R.style.ThemeOverlay_Kotatsu_Amoled)
		}
		putDataToExtras(intent)
		if (settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN && !isPrivateFavouritesHost()) {
			theme.applyStyle(R.style.ThemeOverlay_MiyorareNormalChoices, true)
			// Resolve once per themed Activity, not once per row in a long list of sources.
			normalChoices = lazy(LazyThreadSafetyMode.NONE) { miyorareViewPaletteFromPreferences() }
		}
		exceptionResolver = entryPoint.exceptionResolverFactory.create(this)
		enableEdgeToEdge()
		super.onCreate(savedInstanceState)
		maybePlayRecreateFadeIn()
		settings.subscribe(statusBarPrefListener)
		applyStatusBarVisibility(settings.isStatusBarHidden)
	}

	override fun onDestroy() {
		floatingDownloadHost?.dispose()
		floatingDownloadHost = null
		if (::entryPoint.isInitialized) {
			entryPoint.settings.unsubscribe(statusBarPrefListener)
		}
		super.onDestroy()
	}

	// Reader and Detail can resolve Private content after launch. Recheck when resolving colors.
	internal fun isPrivateThemeHost(): Boolean =
		isPrivateFavouritesHost() || entryPoint.screenshotPolicyHelper.isPrivateContent(this)

	// Shared dialogs and theme recreation must respect the same host boundary.
	internal fun supportsSurfaceStyles(): Boolean =
		this !is ReaderActivity && this !is ColorFilterConfigActivity && this !is ReaderTapGridConfigActivity &&
			normalChoices != null && !isPrivateThemeHost()

	internal val surfaceStyles by lazy(LazyThreadSafetyMode.NONE) { readSurfaceStyles() }

	/** Only opt in on Normal detail/settings routes. Protected windows keep their own transition. */
	@Suppress("DEPRECATION")
	protected fun applyNavigationTransition(opening: Boolean) {
		if (isPrivateThemeHost()) return
		val animate = isAnimationsEnabled && !isPowerSaveMode() && !surfaceStyles.minimalNavigationMotion
		val enter = if (!animate) 0 else if (opening) R.anim.navigation_slide_enter_right else R.anim.navigation_slide_enter_left
		val exit = if (!animate) 0 else if (opening) R.anim.navigation_slide_exit_left else R.anim.navigation_slide_exit_right
		if (Build.VERSION.SDK_INT >= 34) {
			overrideActivityTransition(if (opening) OVERRIDE_TRANSITION_OPEN else OVERRIDE_TRANSITION_CLOSE, enter, exit)
		} else {
			overridePendingTransition(enter, exit)
		}
	}

	internal fun normalChoicePalette(): MiyorareViewPalette? {
		val choices = normalChoices ?: return null
		if (isPrivateThemeHost()) return null
		return choices.value
	}

	override fun onWindowFocusChanged(hasFocus: Boolean) {
		super.onWindowFocusChanged(hasFocus)
		if (hasFocus) {
			applyStatusBarVisibility(entryPoint.settings.isStatusBarHidden)
		}
	}

	/**
	 * Screenshot permission and OS metadata disclosure are separate boundaries. Private may
	 * deliberately relax FLAG_SECURE while authenticated, but AssistContent must remain scrubbed.
	 */
	override fun onProvideAssistContent(outContent: AssistContent) {
		super.onProvideAssistContent(outContent)
		if (
			window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 ||
			entryPoint.screenshotPolicyHelper.isPrivateContent(this)
		) {
			outContent.webUri = null
			outContent.structuredData = null
		}
	}

	private fun applyStatusBarVisibility(hidden: Boolean) {
		if (this is BaseFullscreenActivity<*>) {
			return
		}
		val controller = WindowCompat.getInsetsController(window, window.decorView)
		if (hidden) {
			controller.hide(WindowInsetsCompat.Type.statusBars())
			controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
		} else {
			controller.show(WindowInsetsCompat.Type.statusBars())
		}
	}

	/**
	 * When this activity is being recreated in place by a theme/colour-scheme change there is no
	 * enter transition, so the freshly-inflated toolbar visibly settles (the back button and title
	 * reflow into place). Fade the whole window in briefly to mask that one-off jank. Normal
	 * navigation and configuration changes (rotation) don't set the flag, so they're unaffected.
	 */
	private fun maybePlayRecreateFadeIn() {
		if (!ActivityRecreationHandle.isAnimatedRecreateInProgress ||
			(supportsSurfaceStyles() && surfaceStyles.reduceMotion)) {
			return
		}
		val decor = window.decorView
		decor.alpha = 0.4f
		decor.animate()
			.alpha(1f)
			.setDuration(RECREATE_FADE_DURATION_MS)
			.withEndAction { decor.alpha = 1f }
			.start()
	}

	override fun onPostCreate(savedInstanceState: Bundle?) {
		super.onPostCreate(savedInstanceState)
		onBackPressedDispatcher.addCallback(actionModeDelegate)
	}

	override fun onNewIntent(intent: Intent) {
		putDataToExtras(intent)
		super.onNewIntent(intent)
	}

	@Deprecated("Use ViewBinding", level = DeprecationLevel.ERROR)
	override fun setContentView(layoutResID: Int) = throw UnsupportedOperationException()

	@Deprecated("Use ViewBinding", level = DeprecationLevel.ERROR)
	override fun setContentView(view: View?) = throw UnsupportedOperationException()

	protected fun setContentView(binding: B) {
		floatingDownloadHost?.dispose()
		this.viewBinding = binding
		super.setContentView(binding.root)
		if (this !is DownloadsActivity) {
			floatingDownloadHost = FloatingDownloadHost(
				this, binding.root, entryPoint.settings, entryPoint.floatingDownloads.badge, ::showFloatingDownloadOnPage,
			)
		}
		ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
			val modifiedInsets = if (entryPoint.settings.isStatusBarHidden) {
				val statusBarInsets = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
				val systemBarsInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
				val newSystemBars = androidx.core.graphics.Insets.of(
					systemBarsInsets.left,
					maxOf(systemBarsInsets.top, statusBarInsets.top),
					systemBarsInsets.right,
					systemBarsInsets.bottom
				)
				WindowInsetsCompat.Builder(insets)
					.setInsets(WindowInsetsCompat.Type.systemBars(), newSystemBars)
					.build()
			} else {
				insets
			}
			onApplyWindowInsets(v, modifiedInsets)
		}
		val toolbar = (binding.root.findViewById<View>(R.id.toolbar) as? Toolbar)
		toolbar?.let {
			setSupportActionBar(it)
			it.applyTonalTopBarStyle()
			takeOverToolbarBackHandling(it)
		}
		applyAppFontToCollapsingToolbar(binding.root)
	}

	/**
	 * A [CollapsingToolbarLayout] draws its title and subtitle with its own text
	 * helper instead of real TextViews, so the inflater wrapper never sees them
	 * and they would keep the built-in font while the rest of the screen follows
	 * the active Font Pack. Hand the layout the pack version of each state's
	 * current typeface (weight and slant preserved). Without an active pack —
	 * or on screens without a collapsing toolbar — nothing changes.
	 */
	private fun applyAppFontToCollapsingToolbar(root: View) {
		val ctl = root.findViewById<CollapsingToolbarLayout>(R.id.collapsingToolbarLayout) ?: return
		AppFontHolder.styledLike(ctl.collapsedTitleTypeface)?.let { ctl.setCollapsedTitleTypeface(it) }
		AppFontHolder.styledLike(ctl.expandedTitleTypeface)?.let { ctl.setExpandedTitleTypeface(it) }
		AppFontHolder.styledLike(ctl.collapsedSubtitleTypeface)?.let { ctl.setCollapsedSubtitleTypeface(it) }
		AppFontHolder.styledLike(ctl.expandedSubtitleTypeface)?.let { ctl.setExpandedSubtitleTypeface(it) }
	}

	/**
	 * Toolbar registers its own back callback at PRIORITY_OVERLAY, which outranks the keyboard's:
	 * with an expanded search action view, the first back gesture collapsed the search instead of
	 * only hiding the IME. Opting out and collapsing from the ordinary back dispatcher restores the
	 * expected order — back hides the keyboard first, the next one closes the search.
	 */
	private fun takeOverToolbarBackHandling(toolbar: Toolbar) {
		toolbar.setBackInvokedCallbackEnabled(false)
		val callback = object : OnBackPressedCallback(toolbar.hasExpandedActionView()) {
			override fun handleOnBackPressed() {
				if (toolbar.hasExpandedActionView()) {
					toolbar.collapseActionView()
				} else {
					// Nothing to collapse — step aside and let whoever is next handle it.
					isEnabled = false
					onBackPressedDispatcher.onBackPressed()
				}
			}
		}
		onBackPressedDispatcher.addCallback(this, callback)
		toolbar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
			callback.isEnabled = toolbar.hasExpandedActionView()
		}
	}

	protected fun setDisplayHomeAsUp(isEnabled: Boolean, showUpAsClose: Boolean) {
		supportActionBar?.run {
			setDisplayHomeAsUpEnabled(isEnabled)
			if (showUpAsClose) {
				setHomeAsUpIndicator(R.drawable.ic_close)
			}
		}
		(findViewById<View>(R.id.toolbar) as? Toolbar)?.applyTonalTopBarStyle()
	}

	override fun onPostResume() {
		super.onPostResume()
		(findViewById<View>(R.id.toolbar) as? Toolbar)?.applyTonalTopBarStyle()
	}

	override fun onSupportNavigateUp(): Boolean {
		val fm = supportFragmentManager
		if (fm.isStateSaved) {
			return false
		}
		if (fm.backStackEntryCount > 0) {
			fm.popBackStack()
		} else {
			dispatchNavigateUp()
		}
		return true
	}

	override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
		if (BuildConfig.DEBUG) {
			if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
				ActivityCompat.recreate(this)
				return true
			} else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
				throw RuntimeException("Test crash")
			}
		}
		return super.onKeyDown(keyCode, event)
	}

	override fun onPreparePanel(featureId: Int, view: View?, menu: Menu): Boolean {
		menu.setOptionalIconsVisibleCompat(true)
		menu.adjustPopupMenuIcons(
			resources = resources,
			shouldSkip = { it.requiresActionButtonCompat() },
			iconSizeProvider = {
				if (it.itemId == R.id.action_manage && it.title == getString(R.string.extension_management)) {
					resources.getDimensionPixelSize(R.dimen.explore_extension_menu_icon_size)
				} else {
					resources.getDimensionPixelSize(R.dimen.menu_popup_icon_size)
				}
			},
		)
		return super.onPreparePanel(featureId, view, menu)
	}

	private fun MenuItem.requiresActionButtonCompat(): Boolean {
		return runCatching {
			javaClass.getMethod("requiresActionButton").invoke(this) as? Boolean
		}.getOrNull() == true
	}



	@CallSuper
	override fun onSupportActionModeStarted(mode: ActionMode) {
		super.onSupportActionModeStarted(mode)
		actionModeDelegate.onSupportActionModeStarted(mode, window)
	}

	@CallSuper
	override fun onSupportActionModeFinished(mode: ActionMode) {
		super.onSupportActionModeFinished(mode)
		actionModeDelegate.onSupportActionModeFinished(mode, window)
	}

	protected open fun dispatchNavigateUp() {
		val upIntent = parentActivityIntent
		if (upIntent != null) {
			if (!navigateUpTo(upIntent)) {
				startActivity(upIntent)
			}
		} else {
			finishAfterTransition()
		}
	}

	override fun isNsfwContent(): Flow<Boolean> = flowOf(false)

	private fun putDataToExtras(intent: Intent?) {
		intent?.putExtra(AppRouter.KEY_DATA, intent.data)
	}

	protected fun setContentViewWebViewSafe(viewBindingProducer: () -> B): Boolean {
		return try {
			setContentView(viewBindingProducer())
			true
		} catch (e: Exception) {
			if (e.isWebViewUnavailable()) {
				Toast.makeText(this, R.string.web_view_unavailable, Toast.LENGTH_LONG).show()
				finishAfterTransition()
				false
			} else {
				throw e
			}
		}
	}

	protected fun hasViewBinding() = ::viewBinding.isInitialized

	private companion object {

		private const val RECREATE_FADE_DURATION_MS = 100L
	}
}

private var isUiScaleLogged = false

/**
 * Scale the whole UI by overriding the display density, mirroring the system "Display size" setting:
 * every dp, sp and image across the app shrinks or grows with it. [scalePercent] is the Appearance >
 * UI scale slider and applies on top of [autoUiScale], so its default of 100 means "looks like the
 * reference device" on every screen rather than "no scaling".
 */
private fun Context.withUiScale(scalePercent: Int): Context {
	val current = resources.configuration
	val scale = autoUiScale(current.smallestScreenWidthDp) * scalePercent / 100f
	val densityDpi = (current.densityDpi * scale).roundToInt().coerceAtLeast(1)
	if (!isUiScaleLogged) {
		// Sizing reports are the one thing a screenshot can't diagnose - this line names the canvas.
		isUiScaleLogged = true
		Log.i(
			"UiScale",
			"sw=${current.smallestScreenWidthDp}dp dpi=${current.densityDpi} " +
				"slider=$scalePercent% -> scale=$scale dpi=$densityDpi",
		)
	}
	if (densityDpi == current.densityDpi) return this
	// The dp measurements have to follow the density, or resource qualifiers (sw600dp, w840dp) and
	// Compose's LocalConfiguration keep reporting the pre-scale canvas.
	val dpRatio = current.densityDpi / densityDpi.toFloat()
	val config = Configuration(current)
	config.densityDpi = densityDpi
	config.screenWidthDp = (current.screenWidthDp * dpRatio).roundToInt()
	config.screenHeightDp = (current.screenHeightDp * dpRatio).roundToInt()
	config.smallestScreenWidthDp = (current.smallestScreenWidthDp * dpRatio).roundToInt()
	return createConfigurationContext(config)
}
