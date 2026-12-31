package org.koitharu.kotatsu.favourites.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration as DisplayConfiguration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.preference.PreferenceManager
import com.google.android.material.button.MaterialButtonToggleGroup
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.core.ui.FavouritesTitleView
import org.koitharu.kotatsu.core.ui.MekarExit
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.titleClusters
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteHeadingPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleMotion
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupListModel
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.list.ui.isLaunchContentAt
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ErrorState
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.main.ui.protect.ProtectActivity
import org.koitharu.kotatsu.settings.appearance.FavouritesTitlePicker
import java.io.File
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidTest
class FavouritesTitleNavigationTest {

	@get:Rule val hilt = HiltAndroidRule(this)
	@Inject lateinit var settings: AppSettings
	// Resolve the real singleton off-main before MainActivity creates its ViewModel.
	@Inject @BaseHttpClient lateinit var prewarmedBaseHttpClient: OkHttpClient
	@Inject lateinit var privateSessionProvider: Provider<PrivateFavouritesSession>
	@Inject lateinit var privateSecurity: PrivateFavouritesSecurityStore

	private val instrumentation = InstrumentationRegistry.getInstrumentation()
	private val context get() = instrumentation.targetContext

	private var originalHeadingCollapsed: Boolean? = null
	private val headingPrefs get() = PreferenceManager.getDefaultSharedPreferences(context)

	@Before fun setUp() {
		check(Looper.myLooper() != Looper.getMainLooper()) {
			"HTTP client test setup must run off the UI thread"
		}
		hilt.inject()
		check(::prewarmedBaseHttpClient.isInitialized)
		instrumentation.runOnMainSync {
			if (!WorkManager.isInitialized()) {
				WorkManager.initialize(context, Configuration.Builder().build())
			}
		}
		originalHeadingCollapsed = if (headingPrefs.contains(FavouriteHeadingPreferences.KEY_COLLAPSED)) {
			headingPrefs.getBoolean(FavouriteHeadingPreferences.KEY_COLLAPSED, false)
		} else null
		check(headingPrefs.edit().putBoolean(FavouriteHeadingPreferences.KEY_COLLAPSED, false).commit())
		settings.isOnboardingCompleted = true
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		// The Normal library is not the default tab: returning from Private must select it.
		settings.mainNavItems = listOf(NavItem.HISTORY, NavItem.FAVORITES, NavItem.EXPLORE, NavItem.UPDATED)
	}

	@After fun restoreHeadingPreference() {
		val edit = headingPrefs.edit()
		val previous = originalHeadingCollapsed
		if (previous == null) edit.remove(FavouriteHeadingPreferences.KEY_COLLAPSED)
		else edit.putBoolean(FavouriteHeadingPreferences.KEY_COLLAPSED, previous)
		check(edit.commit())
	}

	@Test fun onlyTheActiveNormalPageCanSupplyLaunchContent() {
		val privatePage = FavouritesContainerFragment().apply {
			arguments = android.os.Bundle().apply { putInt(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue) }
		}
		assertFalse(privatePage.isNormalLaunchPage)
		assertFalse(privatePage.isLaunchPageReady())
		val empty = EmptyState(0, R.string.you_have_not_favourites_yet, 0, 0)
		val error = ErrorState(IllegalStateException(), 0, true, R.string.try_again, 0)
		val group = LibraryGroupListModel(LibraryGroup(42, "Group", null, emptyList(), 0))
		for (row in listOf(empty, error, group)) {
			assertTrue(listOf(row).isLaunchContentAt(0, listOf(row)))
			assertFalse(listOf(LoadingState).isLaunchContentAt(0, listOf(row)))
			assertFalse(listOf(row).isLaunchContentAt(0, listOf(LoadingState)))
		}
		assertFalse(listOf(empty, LoadingFooter()).isLaunchContentAt(0, listOf(empty)))
		ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
			val ready = java.util.concurrent.CountDownLatch(1)
			scenario.onActivity { activity ->
				val root = activity.window.decorView
				root.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
					override fun onPreDraw(): Boolean {
						val page = activity.supportFragmentManager.findFragmentByTag(FavouritesContainerFragment::class.java.name)
						if ((page as? FavouritesContainerFragment)?.isLaunchPageReady() == true) {
							root.viewTreeObserver.removeOnPreDrawListener(this)
							ready.countDown()
						}
						return true
					}
				})
				root.invalidate()
			}
			assertTrue("No drawable Normal page", ready.await(15, java.util.concurrent.TimeUnit.SECONDS))
		}
	}

	@Test fun launchRevealsGridAndListWithTheCurrentPalette() {
		val keys = listOf(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
			MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareAppearance.KEY_CUSTOM_ACCENT)
		val saved = keys.associateWith { headingPrefs.getString(it, null) }
		val sync = MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC
		val oldSync = if (headingPrefs.contains(sync)) headingPrefs.getBoolean(sync, true) else null
		val grid = MangaGridModel(SampleData.manga, null, 0, null, false, false, readingMetadataPending = true)
		val list = MangaCompactListModel(SampleData.manga, null, "", 0)
		try {
			for (style in listOf(MiyorareDesignStyle.CLASSIC, MiyorareDesignStyle.MODERN)) {
				for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
					headingPrefs.edit().putString(keys[0], style.name).putString(keys[1], preset.name)
						.putString(keys[2], MiyorareModernPaletteSource.MATCH_THEME.name)
						.putString(keys[3], "#FF0000").putBoolean(sync, false).apply()
					for (night in listOf(DisplayConfiguration.UI_MODE_NIGHT_NO, DisplayConfiguration.UI_MODE_NIGHT_YES)) {
						val config = DisplayConfiguration(context.resources.configuration)
						config.uiMode = (config.uiMode and DisplayConfiguration.UI_MODE_NIGHT_MASK.inv()) or night
						val host = context.createConfigurationContext(config)
						val palette = host.miyorareViewPaletteFromPreferences()
						if (style == MiyorareDesignStyle.CLASSIC) assertEquals(null, palette) else {
							assertEquals(preset, palette?.preset)
							if (preset == MiyorareThemePreset.CUSTOM) assertEquals(Color.RED, palette?.customAccentIdentity)
						}
						val color = palette?.background ?: host.getColor(R.color.kotatsu_background)
						val page = FrameLayout(host).apply { setBackgroundColor(color) }
						val splash = host.getColor(R.color.miyorare_splash_background)
						val overlay = FrameLayout(host).apply { setBackgroundColor(splash) }
						val logo = android.widget.ImageView(host)
						page.addView(overlay)
						overlay.addView(logo)
						val spec = View.MeasureSpec.makeMeasureSpec(8, View.MeasureSpec.EXACTLY)
						page.measure(spec, spec)
						page.layout(0, 0, 8, 8)
						val frame = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
						val canvas = Canvas(frame)
						for (row in listOf(grid, list)) {
							assertTrue(listOf(row).isLaunchContentAt(0, listOf(row)))
							MekarExit.applyFrame(0f, overlay, logo)
							page.draw(canvas)
							assertEquals(splash, frame.getPixel(4, 4))
							MekarExit.applyFrame(1f, overlay, logo)
							page.draw(canvas)
							assertEquals(color, frame.getPixel(4, 4))
						}
					}
				}
			}
		} finally {
			val edit = headingPrefs.edit()
			saved.forEach { (key, value) -> edit.putString(key, value) }
			if (oldSync == null) edit.remove(sync) else edit.putBoolean(sync, oldSync)
			edit.apply()
		}
	}

	@Test fun headingCollapsePersistsAndChevronDoesNotSelectContent() {
		ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
			// Off-main onActivity waits for the entire queue to idle. The chevron can auto-hide
			// in that interval, so observe and act on the same frame of the current activity.
			fun await(
				message: String,
				ready: (MainActivity) -> Boolean,
				act: (MainActivity) -> Unit = {},
			) = runBlocking {
				val reached = withTimeoutOrNull(8_000) {
					withContext(Dispatchers.Main) {
						var done = false
						while (!done) {
							awaitFrame()
							scenario.onActivity { activity ->
								if (activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
									activity.hasWindowFocus() && ready(activity)
								) {
									act(activity)
									done = true
								}
							}
						}
						true
					}
				}
				check(reached == true) { message }
			}
			fun MainActivity.controlReady(id: Int, description: Int, faded: Boolean = false): Boolean {
				val button = findViewById<View>(id) ?: return false
				return button.isShown && button.isEnabled && button.hasOnClickListeners() &&
					button.isLaidOut && button.width > 0 && button.getGlobalVisibleRect(Rect()) &&
					button.contentDescription == getString(description) &&
					(if (faded) button.alpha == 0f else button.alpha > .99f)
			}
			fun MainActivity.expanded(): Boolean {
				val copy = findViewById<View>(R.id.favourites_heading_copy) ?: return false
				return copy.isShown && copy.alpha > .99f && copy.height > 0 &&
					copy.layoutParams.height == ViewGroup.LayoutParams.WRAP_CONTENT &&
					controlReady(R.id.button_favourites_heading_hide, R.string.favourites_heading_hide)
			}
			var selected = false
			await("Expanded control must be visible", { activity ->
				val nav = activity.bottomNav ?: return@await false
				if (!selected && nav.isLaidOut) {
					nav.selectedItemId = R.id.nav_favorites
					activity.supportFragmentManager.executePendingTransactions()
					selected = true
				}
				selected && nav.selectedItemId == R.id.nav_favorites && activity.expanded()
			}) { activity ->
				assertTrue(activity.findViewById<View>(R.id.button_favourites_heading_hide).performClick())
			}
			await("Collapsed heading and visible reveal control", {
				!it.findViewById<View>(R.id.favourites_heading_copy).isShown &&
					it.controlReady(R.id.button_favourites_heading_show, R.string.favourites_heading_show)
			}) { activity ->
				assertTrue(FavouriteHeadingPreferences.isCollapsed(activity))
				val group = activity.findViewById<MaterialButtonToggleGroup>(R.id.toggle_content_type)
				val show = activity.findViewById<View>(R.id.button_favourites_heading_show)
				val novel = activity.findViewById<View>(R.id.button_content_novel)
				val manga = activity.findViewById<View>(R.id.button_content_manga)
				val showRect = Rect()
				val novelRect = Rect()
				val mangaRect = Rect()
				assertTrue(show.getGlobalVisibleRect(showRect))
				assertTrue(novel.getGlobalVisibleRect(novelRect))
				assertTrue(manga.getGlobalVisibleRect(mangaRect))
				assertFalse(Rect.intersects(showRect, novelRect))
				assertFalse(Rect.intersects(showRect, mangaRect))
				assertEquals(2, group.childCount)
				novel.performClick()
				assertEquals(R.id.button_content_novel, group.checkedButtonId)
				assertTrue(FavouriteHeadingPreferences.isCollapsed(activity))
				manga.performClick()
				assertEquals(R.id.button_content_manga, group.checkedButtonId)
				assertTrue(FavouriteHeadingPreferences.isCollapsed(activity))
			}
			await("Chevron must fade without removing its touch target", {
				it.controlReady(R.id.button_favourites_heading_show, R.string.favourites_heading_reveal_control, faded = true)
			}) { activity ->
				val control = activity.findViewById<View>(R.id.button_favourites_heading_show)
				assertTrue(control.performClick())
				assertTrue(FavouriteHeadingPreferences.isCollapsed(activity))
			}
			await("First click reveals only", {
				it.controlReady(R.id.button_favourites_heading_show, R.string.favourites_heading_show)
			}) { activity ->
				assertTrue(FavouriteHeadingPreferences.isCollapsed(activity))
				assertTrue(activity.findViewById<View>(R.id.button_favourites_heading_show).performClick())
			}
			await("Second click expands the heading", { it.expanded() }) { activity ->
				assertFalse(FavouriteHeadingPreferences.isCollapsed(activity))
				assertTrue(activity.findViewById<View>(R.id.button_favourites_heading_hide).performClick())
			}
			await("Collapsed before recreation", {
				!it.findViewById<View>(R.id.favourites_heading_copy).isShown && FavouriteHeadingPreferences.isCollapsed(it)
			})
			scenario.recreate()
			await("Collapsed preference survives recreation", {
				it.findViewById<View>(R.id.favourites_heading_copy)?.isShown == false &&
					it.findViewById<View>(R.id.button_favourites_heading_show)?.isShown == true &&
					FavouriteHeadingPreferences.isCollapsed(it)
			})
		}
	}

	@Test fun normalTitleUsesExistingPrivateAuthentication() {
		val monitor = instrumentation.addMonitor(ProtectActivity::class.java.name, null, true)
		try {
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
				scenario.onActivity { activity ->
					activity.bottomNav?.selectedItemId = R.id.nav_favorites
					activity.supportFragmentManager.executePendingTransactions()
					val title = activity.findViewById<TextView>(R.id.text_favourites_title)
					assertTrue(title.isShown)
					assertTrue(title is FavouritesTitleView)
					assertTitleFrames(activity)
					title.performClick()
				}
				assertTrue(instrumentation.checkMonitorHit(monitor, 1))
			}
		} finally {
			instrumentation.removeMonitor(monitor)
		}
		assertTitlePickerPersistence()
	}

	@OptIn(ExperimentalTestApi::class)
	private fun assertTitlePickerPersistence() {
		val app = context
		val name = "test_favourites_title_picker"
		val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
		val motion = FavouriteTitleMotion.KEY
		val repeat = FavouriteTitleMotion.REPEAT_KEY
		try {
			// Existing installation with a saved variant and no repeat preference.
			check(prefs.edit().clear().putString(motion, "02").commit())
			runComposeUiTest {
				val open = mutableStateOf(true)
				setContent {
					MaterialTheme {
						if (open.value) FavouritesTitlePicker(prefs) { open.value = false }
					}
				}
				fun switch() = onNodeWithText(app.getString(R.string.favourites_title_repeat)).assertIsDisplayed()
				fun option(label: Int) = onNode(hasText(app.getString(label)) and isSelectable())
				fun dismiss(label: Int) {
					onNodeWithText(app.getString(label)).assertIsDisplayed()
						.performSemanticsAction(SemanticsActions.OnClick)
					waitForIdle()
					check(!open.value)
				}
				switch().assertIsOff().performSemanticsAction(SemanticsActions.OnClick)
				option(R.string.favourites_title_trace).performSemanticsAction(SemanticsActions.OnClick)
				switch().assertIsOn()
				dismiss(android.R.string.cancel)
				check(!prefs.contains(repeat) && prefs.getString(motion, null) == "02")

				runOnIdle { open.value = true }
				switch().assertIsOff().performSemanticsAction(SemanticsActions.OnClick)
				option(R.string.favourites_title_glitch).assertIsSelected()
				option(R.string.favourites_title_trace).performSemanticsAction(SemanticsActions.OnClick)
				dismiss(R.string.favourites_title_apply)
				check(prefs.getBoolean(repeat, false) && prefs.getString(motion, null) == "03")

				runOnIdle { open.value = true }
				switch().assertIsOn().performSemanticsAction(SemanticsActions.OnClick)
				option(R.string.favourites_title_trace).assertIsSelected()
				dismiss(android.R.string.cancel)
				check(prefs.getBoolean(repeat, false))
			}
			// Drain pending apply() writes and inspect disk independently of the in-process cache.
			check(prefs.edit().commit())
			val xml = File(app.dataDir, "shared_prefs/$name.xml").readText()
			check("<boolean name=\"$repeat\" value=\"true\"" in xml)
			check("""<string name="$motion">03</string>""" in xml)
		} finally {
			app.deleteSharedPreferences(name)
		}
	}

	/** Exercise the real renderer independently of emulator animation scale and wall-clock timing. */
	private fun assertTitleFrames(activity: MainActivity) {
		val stage = FrameLayout(activity)
		val title = FavouritesTitleView(activity).apply {
			text = "Favourites"
			setTextColor(Color.WHITE)
			textSize = 24f
			bindFavouritesHeart(Color.MAGENTA)
		}
		stage.addView(title, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
		fun measure() {
			val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
			stage.measure(spec, spec)
			stage.layout(0, 0, stage.measuredWidth, stage.measuredHeight)
		}
		measure()
		val first = Bitmap.createBitmap(stage.width, stage.height, Bitmap.Config.ARGB_8888)
		val sample = Bitmap.createBitmap(stage.width, stage.height, Bitmap.Config.ARGB_8888)
		val peaks = listOf(610f, 555f, 380f, 440f, 410f, 215f, 163f, 685f, 580f, 370f)
		for ((i, option) in FavouriteTitleMotion.entries.filter { it != FavouriteTitleMotion.OFF }.withIndex()) {
			title.motion = option
			val frame = checkNotNull(title.frame(stage))
			first.eraseColor(Color.TRANSPARENT)
			sample.eraseColor(Color.TRANSPARENT)
			frame.draw(Canvas(first))
			frame.ms = peaks[i]
			frame.draw(Canvas(sample))
			assertFalse("Variant ${option.id} did not change at ${peaks[i]} ms", first.sameAs(sample))
			assertTrue(title.paint.shader == null)
			assertEquals(first.width, title.width)
			assertEquals(first.height, title.height)
		}
		first.eraseColor(Color.TRANSPARENT)
		sample.eraseColor(Color.TRANSPARENT)
		title.motion = FavouriteTitleMotion.OFF
		title.draw(Canvas(first))
		title.motion = FavouriteTitleMotion.UNDERLINE
		title.draw(Canvas(sample))
		assertFalse("Static 04 must retain its underline", first.sameAs(sample))
		title.text = "A\u0301B"
		measure()
		assertEquals(2, titleClusters(checkNotNull(title.layout)).size)
		title.text = "אבג"
		measure()
		val rtl = titleClusters(checkNotNull(title.layout))
		assertEquals(3, rtl.size)
		assertTrue(rtl.zipWithNext().all { (a, b) -> a.left < b.left })
	}

	@Test fun privateTitleReturnsToNormalFavouritesNotPreviousMainTab() {
		fun <T> onMain(block: () -> T): T {
			var result: Result<T>? = null
			instrumentation.runOnMainSync { result = runCatching(block) }
			return checkNotNull(result).getOrThrow()
		}
		fun await(message: String, timeoutMs: Long, condition: () -> Boolean) {
			val deadline = SystemClock.uptimeMillis() + timeoutMs
			do {
				if (onMain(condition)) return
				SystemClock.sleep(40)
			} while (SystemClock.uptimeMillis() < deadline)
			onMain { assertTrue(message, condition()) }
		}
		val lifecycle = ProcessLifecycleOwner.get().lifecycle
		val monitor = ActivityLifecycleMonitorRegistry.getInstance()
		val launched = mutableSetOf<Activity>()
		val callback = ActivityLifecycleCallback { activity, stage ->
			if (stage == Stage.PRE_ON_CREATE && (activity is FavouritesActivity || activity is ProtectActivity)) {
				launched.add(activity)
			}
		}
		val session = onMain { privateSessionProvider.get() }
		try {
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { host ->
				try {
					host.onActivity { activity ->
						activity.bottomNav?.selectedItemId = R.id.nav_history
						activity.supportFragmentManager.executePendingTransactions()
						assertEquals(R.id.nav_history, activity.bottomNav?.selectedItemId)
						assertEquals(Lifecycle.State.RESUMED, lifecycle.currentState)
						assertTrue("Private protection must remain enabled", privateSecurity.protection != PrivateFavouritesProtection.NONE)
						// Unlock only after the process is foreground. Launch from the host, not a new cleared task.
						monitor.addLifecycleCallback(callback)
						session.unlock()
						assertTrue(session.isUnlocked.value)
						activity.startActivity(Intent(activity, FavouritesActivity::class.java)
							.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue))
					}
					await("Private Favorites should resume without an authentication redirect", 8_000) {
						monitor.getActivitiesInStage(Stage.RESUMED).any { it is FavouritesActivity && it in launched }
					}
					onMain {
						val activity = monitor.getActivitiesInStage(Stage.RESUMED)
							.filterIsInstance<FavouritesActivity>().single { it in launched }
						assertTrue(activity.privateSession === session)
						assertTrue(session.isUnlocked.value)
						assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
						activity.supportFragmentManager.executePendingTransactions()
						val workspace = activity.supportFragmentManager.fragments
							.filterIsInstance<PrivateWorkspaceFragment>().first()
						workspace.childFragmentManager.executePendingTransactions()
						val title = activity.findViewById<TextView>(R.id.text_favourites_title)
						assertTrue(title.isShown)
						assertTrue("Private title must keep its original paint", title.paint.shader == null)
						assertTrue("Private title must not acquire the Normal heart", title.compoundDrawablesRelative[2] == null)
						assertTrue(title.performClick())
					}
					await("Private title should return to Normal Favourites", 4_000) {
						monitor.getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>()
							.any { it.bottomNav?.selectedItemId == R.id.nav_favorites }
					}
					onMain {
						assertTrue("Unexpected authentication redirect", launched.none { it is ProtectActivity })
						assertTrue(session.isUnlocked.value)
					}
				} finally {
					onMain {
						monitor.removeLifecycleCallback(callback)
						launched.filterNot { it.isFinishing || it.isDestroyed }.forEach { it.finish() }
					}
				}
			}
		} finally {
			onMain {
				session.lock()
				lifecycle.removeObserver(session)
			}
		}
	}
}
