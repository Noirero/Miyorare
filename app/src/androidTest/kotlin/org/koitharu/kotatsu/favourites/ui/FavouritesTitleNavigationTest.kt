package org.koitharu.kotatsu.favourites.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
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
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteHeadingPreferences
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.main.ui.protect.ProtectActivity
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
					title.performClick()
				}
				assertTrue(instrumentation.checkMonitorHit(monitor, 1))
			}
		} finally {
			instrumentation.removeMonitor(monitor)
		}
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
