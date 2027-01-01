package org.koitharu.kotatsu.discovery

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration as AndroidConfiguration
import org.koitharu.kotatsu.core.ui.widgets.DragNavigationRailView
import org.koitharu.kotatsu.core.ui.widgets.NavigationTabDrag
import org.koitharu.kotatsu.core.ui.widgets.FloatingBottomNavigationView
import org.koitharu.kotatsu.core.ui.widgets.DirectionalSlide
import org.koitharu.kotatsu.core.ui.widgets.DirectionalSlidePresentation
import org.koitharu.kotatsu.core.ui.widgets.InteractiveTabSlidePresentation
import org.koitharu.kotatsu.core.ui.widgets.TabSlideFrame
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.loadingindicator.LoadingIndicator
import androidx.compose.ui.geometry.Rect as SlotRect
import android.graphics.Rect
import android.os.SystemClock
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import androidx.compose.ui.platform.ComposeView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.model.SmartLocalSummaryModel
import org.koitharu.kotatsu.local.library.LocalContentType
import org.koitharu.kotatsu.local.library.LocalLibrarySort
import org.koitharu.kotatsu.local.ui.LocalListFragment
import org.koitharu.kotatsu.local.ui.LocalListViewModel
import org.koitharu.kotatsu.list.ui.model.SmartLocalPanelModel
import org.koitharu.kotatsu.list.ui.model.SmartLocalCollectionHeaderModel
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListFragment
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.android.testing.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.restoreDefaultNightMode
import org.koitharu.kotatsu.core.prefs.*
import org.koitharu.kotatsu.core.ui.readableActionText
import org.koitharu.kotatsu.discovery.data.*
import org.koitharu.kotatsu.discovery.domain.*
import org.koitharu.kotatsu.discovery.ui.DiscoveryHubFragment
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.main.ui.nav.FloatingNavBar
import org.koitharu.kotatsu.main.ui.nav.FloatingNavBarColors
import org.koitharu.kotatsu.main.ui.nav.FloatingNavBarItem
import org.koitharu.kotatsu.main.ui.nav.LegacyGlowNavBar
import org.koitharu.kotatsu.settings.AppearanceAdvancedSettingsFragment
import org.koitharu.kotatsu.settings.compose.MiyorareTheme
import org.koitharu.kotatsu.settings.compose.MiyorareThemePreview
import org.koitharu.kotatsu.settings.SettingsActivity
import org.koitharu.kotatsu.settings.AppearanceSettingsFragment
import org.koitharu.kotatsu.settings.nav.NavigationTransitionPreview
import org.koitharu.kotatsu.settings.nav.NavigationTransitionSettingsFragment
import org.koitharu.kotatsu.settings.search.SettingsSearchHelper
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService as Service
import javax.inject.Inject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@HiltAndroidTest
@UninstallModules(DiscoveryCatalogModule::class)
class DiscoveryNavigationRuntimeTest {
	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var alternatives: org.koitharu.kotatsu.alternatives.domain.AlternativesUseCase
	@Inject lateinit var sources: org.koitharu.kotatsu.explore.data.MangaSourcesRepository
	@Inject lateinit var searchPreferences: org.koitharu.kotatsu.search.domain.SearchSourcePreferences
	private val calls = AtomicInteger()
	private var knownForDetails: List<Manga>? = null
	private val provider = object : TrackerCatalogProvider {
		override val catalogService = Service.ANILIST
		override val catalogCapabilities = CatalogCapability.entries.toSet()
		override suspend fun home(filter: CatalogFilter, allowAdult: Boolean): TrackerCatalogHome {
			calls.incrementAndGet()
			return TrackerCatalogHome(filter.kinds.flatMap { kind -> listOf(CatalogSectionType.TRENDING, CatalogSectionType.POPULAR, CatalogSectionType.TOP_RATED).map { type ->
				TrackerCatalogSection(CatalogSectionKey(Service.ANILIST, kind, type), (1..12).map { TrackerCatalogItem(TrackerCatalogKey(Service.ANILIST, kind, it.toString()), "Fixture $kind $it", adult = false) })
			} })
		}
		override suspend fun search(query: String, filter: CatalogFilter, allowAdult: Boolean, page: Int) = TrackerCatalogPage(emptyList())
		override suspend fun details(key: TrackerCatalogKey, allowAdult: Boolean) = TrackerCatalogDetails(TrackerCatalogItem(key, "Metadata title", adult = false))
		override suspend fun browseSection(key: CatalogSectionKey, allowAdult: Boolean, page: Int) = TrackerCatalogPage(emptyList())
	}
	@BindValue @JvmField val repository = TrackerCatalogRepository(setOf(provider), object : CatalogSnapshotStore {
		override fun read(key: CatalogHomeRequest, now: Long): TrackerCatalogHome? = null
		override fun write(key: CatalogHomeRequest, home: TrackerCatalogHome) = true
	})
	@BindValue @JvmField val sourceResolution: CatalogSourceResolution = object : CatalogSourceResolution {
		override suspend fun known(key: TrackerCatalogKey): List<Manga> = checkNotNull(knownForDetails) { "Home must not resolve sources" }
		override suspend fun availableSources(kind: CatalogMediaKind) = emptyList<org.koitharu.kotatsu.discovery.domain.CatalogReadingSource>()
		override suspend fun search(details: TrackerCatalogDetails, scope: org.koitharu.kotatsu.discovery.domain.CatalogSearchScope): org.koitharu.kotatsu.discovery.domain.CatalogReadingSearch {
			checkNotNull(knownForDetails) { "Home must not search sources" }
			return org.koitharu.kotatsu.discovery.domain.CatalogReadingSearch(kotlinx.coroutines.flow.emptyFlow(), canExpand = false)
		}
		override suspend fun canOpen(manga: Manga, kind: CatalogMediaKind) = manga in knownForDetails.orEmpty()
	}
	private val app = InstrumentationRegistry.getInstrumentation().targetContext
	private var previous: Map<String, *> = emptyMap<String, Any>()
	@Before fun setup() {
		hilt.inject()
		previous = PreferenceManager.getDefaultSharedPreferences(app).all
		runCatching { WorkManager.getInstance(app) }.getOrElse { WorkManager.initialize(app, Configuration.Builder().build()) }
		settings.isOnboardingCompleted = true
		settings.mainNavItems = listOf(NavItem.HISTORY, NavItem.EXPLORE, NavItem.LOCAL)
		settings.discoveryProvider = Service.ANILIST.name; settings.discoveryFilter = CatalogFilter.ALL.name
		PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(AppSettings.KEY_TRACKER_ENABLED, true).commit()
	}
	@After fun cleanup() {
		val prefs = PreferenceManager.getDefaultSharedPreferences(app)
		val edit = prefs.edit().clear()
		for ((key, value) in previous) when (value) {
			is String -> edit.putString(key, value); is Boolean -> edit.putBoolean(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value); is Float -> edit.putFloat(key, value)
			is Set<*> -> { @Suppress("UNCHECKED_CAST") edit.putStringSet(key, value as Set<String>) }
		}
		assertTrue(edit.commit())
		val appearance = setOf(
			MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
			MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareAppearance.KEY_CUSTOM_ACCENT,
			MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC, AppSettings.KEY_NORMAL_NAV_LAYOUT,
		)
		assertEquals(previous.filterKeys { it in appearance }, prefs.all.filterKeys { it in appearance })
	}
	private fun launch() = ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java))
	private fun showHub(scenario: ActivityScenario<MainActivity>) {
		scenario.onActivity { it.bottomNav!!.selectedItemId = R.id.nav_discovery_hub }
		compose.waitUntil(10000) { compose.onAllNodesWithTag("catalog_spotlight").fetchSemanticsNodes().isNotEmpty() }
	}
	// Matched pre-feature experiment: compare measurements only with the same harness revision.
	// Observed settle after a fixed dwell is not input-to-photon latency or exact animation duration.
	@Test fun matchedPreFeatureHubTapFrames() = matchedPreFeatureTapFrames(NavItem.DISCOVERY_HUB, "hub")
	@Test fun matchedPreFeatureLocalTapFrames() = matchedPreFeatureTapFrames(NavItem.LOCAL, "local")

	private fun matchedPreFeatureTapFrames(destination: NavItem, route: String) {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
			instrumentation.uiAutomation.executeShellCommand(command),
		).bufferedReader().use { it.readText().trim() }
		val scaleKeys = listOf("animator_duration_scale", "transition_animation_scale", "window_animation_scale")
		val previousScales = scaleKeys.associateWith { shell("settings get global $it") }
		val previousNight = androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode()
		try {
			for (key in scaleKeys) {
				shell("settings put global $key 1")
				assertEquals(1f, android.provider.Settings.Global.getFloat(app.contentResolver, key, -1f), 0.01f)
			}
			instrumentation.runOnMainSync {
				androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES)
			}
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
			// Identical fixture keys; the pre-feature build does not consume the two new preferences.
			assertTrue(PreferenceManager.getDefaultSharedPreferences(app).edit()
				.putBoolean(AppSettings.KEY_NAV_LEGACY, false)
				.putBoolean(AppSettings.KEY_NAV_LABELS, true)
				.putString("navigation_motion", "classic_glide")
				.putString("screen_transition", "directional_slide").commit())
			launch().use { scenario ->
				compose.waitForIdle()
				lateinit var window: Window
				var refreshHz = 0f
				var actualNight = 0
				scenario.onActivity { activity ->
					window = activity.window
					val decor = window.decorView
					refreshHz = decor.display?.refreshRate ?: 0f
					actualNight = activity.resources.configuration.uiMode and AndroidConfiguration.UI_MODE_NIGHT_MASK
				}
				assertTrue("A measured display refresh rate is required", refreshHz > 0f)
				assertEquals(AndroidConfiguration.UI_MODE_NIGHT_YES, actualNight)
				val prefix = "motion=classic_glide actual_night=$actualNight refresh_hz=$refreshHz scale=1 scenario=matched_pre_feature_${route}_tap"
				Log.i("MiyorareNavMatched", "$prefix harness=3 animator=1 transition=1 window=1 dwell_ms=750 readiness=window_focus")
				// Resolve fresh geometry because the selected label changes floating-tab widths.
				fun center(item: NavItem, step: String): Offset {
					val bounds = compose.onNodeWithContentDescription(app.getString(item.navTitle))
						.fetchSemanticsNode().boundsInWindow
					assertTrue("Empty tab bounds: $step", bounds.width > 0f && bounds.height > 0f)
					var point = Offset.Zero
					scenario.onActivity { activity ->
						val decor = activity.window.decorView
						val screen = IntArray(2).also { decor.getLocationOnScreen(it) }
						val inWindow = IntArray(2).also { decor.getLocationInWindow(it) }
						point = bounds.center + Offset((screen[0] - inWindow[0]).toFloat(), (screen[1] - inWindow[1]).toFloat())
						val bar = checkNotNull(activity.bottomNav)
						val origin = IntArray(2).also { bar.getLocationOnScreen(it) }
						assertTrue("Tap outside current navbar: $step point=$point",
							point.x >= origin[0] && point.x < origin[0] + bar.width &&
								point.y >= origin[1] && point.y < origin[1] + bar.height)
						Log.i("MiyorareNavMatched", "$prefix step=$step target=${item.name} before_id=${bar.selectedItemId} bounds=$bounds point=$point")
					}
					return point
				}
				fun inject(action: Int, down: Long, eventTime: Long, point: Offset) {
					val event = MotionEvent.obtain(down, eventTime, action, point.x, point.y, 0)
					event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
					try {
						assertTrue("Touch injection failed: action=$action route=$route",
							instrumentation.uiAutomation.injectInputEvent(event, true))
					} finally { event.recycle() }
				}
				fun tap(item: NavItem, step: String): Triple<Long, Long, Long> {
					val point = center(item, step)
					val down = SystemClock.uptimeMillis()
					var released = false
					try {
						inject(MotionEvent.ACTION_DOWN, down, down, point)
						SystemClock.sleep(32)
						val up = SystemClock.uptimeMillis()
						inject(MotionEvent.ACTION_UP, down, up, point)
						released = true
						return Triple(down, up, SystemClock.uptimeMillis())
					} finally {
						if (!released) runCatching { inject(MotionEvent.ACTION_CANCEL, down, SystemClock.uptimeMillis(), point) }
					}
				}
				fun observedSettled(item: NavItem, step: String): Long {
					var observed = 0L
					scenario.onActivity { activity ->
						val fm = activity.supportFragmentManager
						val actual = activity.bottomNav!!.selectedItemId
						Log.i("MiyorareNavMatched", "$prefix step=$step expected_id=${item.id} actual_id=$actual observed_ms=${SystemClock.uptimeMillis()}")
						assertEquals("Selection mismatch: $step", item.id, actual)
						assertEquals(0, fm.backStackEntryCount)
						val active = fm.fragments.filter { it.id == R.id.container && it.isAdded && !it.isHidden }
						assertEquals(1, active.size)
						val selected = active.single()
						assertEquals(Lifecycle.State.RESUMED, selected.lifecycle.currentState)
						assertEquals(View.VISIBLE, selected.requireView().visibility)
						assertEquals(0f, selected.requireView().translationX, 0.1f)
						assertTrue(when (item) {
							NavItem.FAVORITES -> selected is FavouritesContainerFragment
							NavItem.LOCAL -> selected is LocalListFragment
							NavItem.DISCOVERY_HUB -> selected is DiscoveryHubFragment
							else -> false
						})
						observed = SystemClock.uptimeMillis()
					}
					return observed
				}
				fun warm(item: NavItem, step: String) {
					tap(item, step)
					SystemClock.sleep(750)
					compose.waitForIdle()
					observedSettled(item, step)
				}
				// Compose idle and ActivityScenario RESUMED do not imply input-window focus.
				// Wait once, outside the measured interval, before injecting the first physical tap.
				// Observe focus only during readiness, never during the measured taps.
				val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
					Log.i("DiscoveryFocusDiag", "route=$route focus_callback=$focused uptime_ms=${SystemClock.uptimeMillis()}")
				}
				var focusObserver: ViewTreeObserver? = null
				runCatching {
					scenario.onActivity { activity ->
						val decor = activity.window.decorView
						focusObserver = decor.viewTreeObserver.also { it.addOnWindowFocusChangeListener(focusListener) }
						Log.i("DiscoveryFocusDiag", "route=$route readiness_initial_focus=${activity.hasWindowFocus()} " +
							"token=${decor.windowToken} uptime_ms=${SystemClock.uptimeMillis()}")
					}
				}.onFailure { Log.w("DiscoveryFocusDiag", "route=$route focus observer unavailable", it) }
				val readinessStart = SystemClock.uptimeMillis()
				var readinessState = "not_sampled"
				var inputReady = false
				var focusRecoveryAttempted = false
				try {
					compose.waitUntil(10_000) {
						scenario.onActivity { activity ->
							val decor = activity.window.decorView
							val bar = activity.bottomNav
							val focused = activity.hasWindowFocus()
							val resumed = activity.lifecycle.currentState == Lifecycle.State.RESUMED
							val attached = decor.isAttachedToWindow && decor.windowToken != null
							val visible = decor.isShown && bar?.isShown == true && bar.isLaidOut &&
								bar.width > 0 && bar.height > 0
							inputReady = focused && resumed && attached && visible
							readinessState = "focus=$focused resumed=$resumed attached=$attached visible=$visible"
							// Local uses the plain readiness gate; leave the existing Hub path unchanged.
							if (route != "local" && !inputReady && !focusRecoveryAttempted && !focused && resumed && attached && visible &&
								SystemClock.uptimeMillis() - readinessStart >= 2_000) {
								focusRecoveryAttempted = true
								Log.i("DiscoveryFocusDiag", "route=$route focus_recovery_attempt $readinessState " +
									"uptime_ms=${SystemClock.uptimeMillis()}")
								runCatching {
									activity.getSystemService(android.app.ActivityManager::class.java)
										?.moveTaskToFront(activity.taskId, 0)
								}.onFailure { Log.w("DiscoveryFocusDiag", "route=$route focus recovery unavailable", it) }
							}
						}
						inputReady
					}
				} catch (timeout: ComposeTimeoutException) {
					// Identify this pre-tap gate, not arbitrary Compose or navigation assertions.
					Log.i("DiscoveryFocusDiag", "route=$route readiness_timeout=true input_ready=$inputReady $readinessState")
					throw timeout
				} finally {
					Log.i("MiyorareNavMatched", "$prefix input_ready=$inputReady $readinessState wait_ms=${SystemClock.uptimeMillis() - readinessStart}")
					Log.i("DiscoveryFocusDiag", "route=$route focus_recovery attempted=$focusRecoveryAttempted input_ready=$inputReady $readinessState")
					try {
						// Preserve the original timeout/exception. Collect while ActivityScenario still owns the window.
						if (!inputReady) runCatching {
							captureMatchedFocusFailure(scenario, route, ::shell)
						}.onFailure { Log.w("DiscoveryFocusDiag", "route=$route failure capture unavailable", it) }
					} finally {
						runCatching {
							instrumentation.runOnMainSync {
								focusObserver?.let { if (it.isAlive) it.removeOnWindowFocusChangeListener(focusListener) }
							}
						}.onFailure { Log.w("DiscoveryFocusDiag", "route=$route focus observer cleanup unavailable", it) }
					}
				}
				// Keep Hub and Local as separate test cases: baseline B01 must remain a real failure,
				// not prevent the independent Hub experiment from running.
				warm(NavItem.FAVORITES, "warm_start")
				warm(destination, "warm_destination")
				when (destination) {
					NavItem.LOCAL -> assertLocalContentReady(scenario)
					NavItem.DISCOVERY_HUB -> compose.waitUntil(10000) {
						compose.onAllNodesWithTag("catalog_spotlight").fetchSemanticsNodes().isNotEmpty()
					}
					else -> error("Unexpected route")
				}
				warm(NavItem.FAVORITES, "warm_return")
				val budgetNs = (1_000_000_000.0 / refreshHz).toLong()
				repeat(5) { repeatIndex ->
					val label = "$prefix repeat=${repeatIndex + 1}"
					val timestamps = mutableListOf<String>()
					fun sampleTap(item: NavItem, index: Int) {
						val step = "repeat_${repeatIndex + 1}_tap_$index"
						val (down, up, injectionDone) = tap(item, step)
						SystemClock.sleep(750)
						val settled = observedSettled(item, step)
						timestamps += "$label tap=$index destination=${item.name} down_ms=$down up_ms=$up injection_done_ms=$injectionDone observed_settled_ms=$settled"
					}
					try {
						measureNavigationFrames(scenario, window, budgetNs, label) {
							repeat(3) { roundtrip ->
								sampleTap(destination, roundtrip * 2 + 1)
								sampleTap(NavItem.FAVORITES, roundtrip * 2 + 2)
							}
						}
					} finally {
						timestamps.forEach { Log.i("MiyorareNavMatched", it) }
					}
					compose.waitForIdle()
				}
			}
		} finally {
			try {
				instrumentation.restoreDefaultNightMode(previousNight)
			} finally {
				for ((key, value) in previousScales) {
					if (value == "null" || value.isBlank()) shell("settings delete global $key")
					else shell("settings put global $key $value")
				}
			}
		}
	}

	/** Failure-only synthetic CI evidence, collected before the scenario closes its Activity. */
	private fun captureMatchedFocusFailure(
		scenario: ActivityScenario<MainActivity>,
		route: String,
		shell: (String) -> String,
	) {
		val tag = "DiscoveryFocusDiag"
		val name = "matched-$route-${SystemClock.uptimeMillis()}"
		Log.i(tag, "capture=$name start uptime_ms=${SystemClock.uptimeMillis()}")
		runCatching {
			scenario.onActivity { activity ->
				val window = activity.window
				val decor = window.decorView
				val attrs = window.attributes
				Log.i(tag, "capture=$name activity=${activity.javaClass.name} task=${activity.taskId} " +
					"lifecycle=${activity.lifecycle.currentState} finishing=${activity.isFinishing} destroyed=${activity.isDestroyed} " +
					"activityFocus=${activity.hasWindowFocus()} decorFocus=${decor.hasWindowFocus()} " +
					"attached=${decor.isAttachedToWindow} shown=${decor.isShown} display=${decor.display?.displayId} " +
					"flags=0x${Integer.toHexString(attrs.flags)} type=${attrs.type} softInputMode=${attrs.softInputMode} " +
					"windowToken=${decor.windowToken} applicationToken=${decor.applicationWindowToken} " +
					"currentFocus=${activity.currentFocus?.javaClass?.name} uptime_ms=${SystemClock.uptimeMillis()}")
			}
		}.onFailure { Log.w(tag, "capture=$name activity snapshot unavailable", it) }

		// Take the window snapshot first; each dump is time-bounded and timestamped independently.
		fun dump(suffix: String, command: String) {
			runCatching {
				val started = SystemClock.uptimeMillis()
				val output = shell(command)
				val finished = SystemClock.uptimeMillis()
				val file = "$name-$suffix.txt"
				Log.i(tag, "capture=$name command=$command start_ms=$started end_ms=$finished chars=${output.length}")
				// Also retain the focus summary in the streamed log if a file cannot be pulled.
				output.lineSequence().filter {
					it.contains("mCurrentFocus") || it.contains("mFocusedApp") ||
					it.contains("FocusedWindow") || it.contains("FocusedApplication") ||
					it.contains("topResumedActivity") || it.contains("mResumedActivity") ||
					it.contains("DUMP TIMEOUT")
				}.take(20).forEach { Log.i(tag, "capture=$name $suffix ${it.trim().take(1500)}") }
				writeMatchedFocusEvidence(file, "text/plain") {
					it.write("command=$command start_ms=$started end_ms=$finished\n".toByteArray(Charsets.UTF_8))
					it.write(output.toByteArray(Charsets.UTF_8))
				}
				Log.i(tag, "capture=$name saved=$file")
			}.onFailure { Log.w(tag, "capture=$name $suffix unavailable", it) }
		}
		dump("window", "dumpsys -t 3 window")
		runCatching {
			val captured = SystemClock.uptimeMillis()
			val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
			try {
				val file = "$name-screen.png"
				writeMatchedFocusEvidence(file, "image/png") {
					check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
				}
				Log.i(tag, "capture=$name saved=$file screenshot_request_ms=$captured")
			} finally { bitmap.recycle() }
		}.onFailure { Log.w(tag, "capture=$name screenshot unavailable", it) }
		dump("input", "dumpsys -t 3 input")
		dump("activities", "dumpsys -t 3 activity activities")
		Log.i(tag, "capture=$name complete uptime_ms=${SystemClock.uptimeMillis()}")
	}

	private fun writeMatchedFocusEvidence(name: String, mime: String, write: (java.io.OutputStream) -> Unit) {
		check(Build.VERSION.SDK_INT >= 29) { "Focus evidence requires MediaStore Downloads" }
		val resolver = app.contentResolver
		val values = android.content.ContentValues().apply {
			put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
			put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
			// Reuse the existing collector, which pulls this Downloads tree after AGP uninstall.
			put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/miyorare-navigation-motion/window-focus/")
		}
		val uri = checkNotNull(resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
		try {
			checkNotNull(resolver.openOutputStream(uri, "w")).use(write)
		} catch (failure: Throwable) {
			runCatching { resolver.delete(uri, null, null) }
			throw failure
		}
	}

	@Test fun modernRootKeepsHubViewAndScrollAcrossTabSwitchAndSettingsRoundTrip() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(AppSettings.KEY_NAV_LEGACY, false).commit()
		launch().use { scenario ->
			showHub(scenario)
			compose.onNodeWithTag("catalog_home_list").performScrollToNode(hasTestTag("catalog_section_NOVEL_TOP_RATED"))
			compose.onNodeWithTag("catalog_section_NOVEL_TOP_RATED").assertIsDisplayed()
			var fragment: DiscoveryHubFragment? = null
			scenario.onActivity { activity ->
				fragment = activity.supportFragmentManager.findFragmentByTag(DiscoveryHubFragment::class.java.name) as DiscoveryHubFragment
				assertEquals(5, activity.bottomNav!!.menu.size())
				assertEquals(R.id.nav_favorites, activity.bottomNav!!.menu.getItem(0).itemId)
				assertEquals(R.id.nav_discovery_hub, activity.bottomNav!!.menu.getItem(2).itemId)
				activity.bottomNav!!.selectedItemId = R.id.nav_history
			}
			compose.waitForIdle(); scenario.onActivity { it.bottomNav!!.selectedItemId = R.id.nav_discovery_hub }; compose.waitForIdle()
			val instrumentation = InstrumentationRegistry.getInstrumentation()
			val monitor = instrumentation.addMonitor(SettingsActivity::class.java.name, null, false)
			try {
				scenario.onActivity { activity ->
					assertSame(fragment, activity.supportFragmentManager.findFragmentByTag(DiscoveryHubFragment::class.java.name))
					activity.viewBinding.buttonSettings.performClick()
				}
				val opened = instrumentation.waitForMonitorWithTimeout(monitor, 5000)
				assertNotNull("Gear must open Settings directly", opened)
				instrumentation.runOnMainSync { opened.finish() }
				compose.waitForIdle()
				scenario.onActivity { activity ->
					assertNull(activity.supportFragmentManager.findFragmentByTag("main_utilities"))
					assertEquals(R.id.nav_discovery_hub, activity.bottomNav!!.selectedItemId)
				}
			} finally { instrumentation.removeMonitor(monitor) }
			compose.onNodeWithTag("catalog_section_NOVEL_TOP_RATED").assertIsDisplayed(); assertEquals(1, calls.get())
		}
	}
	@Test fun fullLocalPreviewUsesSameVerticalViewportAsCommittedLocal() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
		assertTrue(PreferenceManager.getDefaultSharedPreferences(app).edit()
			.putBoolean(AppSettings.KEY_NAV_LEGACY, false)
			.putString("favourites_header_scroll_mode", "SCROLL_AWAY").commit())
		launch().use { scenario ->
			fun selectExpanded(id: Int) {
				scenario.onActivity { activity ->
					activity.bottomNav!!.selectedItemId = id
					activity.supportFragmentManager.executePendingTransactions()
					activity.appBar.setExpanded(true, false)
				}
				compose.waitForIdle()
			}
			fun windowY(view: View): Int = IntArray(2).also { view.getLocationInWindow(it) }[1]
			fun geometry(stage: String): Int {
				var gap = Int.MIN_VALUE
				scenario.onActivity { activity ->
					val local = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
					val root = local.requireView()
					val search = activity.findViewById<View>(R.id.layout_search)
					val header = activity.appBar.findViewById<View>(R.id.layout_category_header)
					assertEquals("$stage local root must be visible", View.VISIBLE, root.visibility)
					assertTrue("$stage local root must be laid out", root.isLaidOut && root.height > 0)
					gap = windowY(root) - (windowY(search) + search.height)
					Log.i("MiyorareNavGeometry", "$stage gap=$gap rootY=${windowY(root)} " +
						"rootHeight=${root.height} appBarBottom=${activity.appBar.bottom} " +
						"scrollRange=${activity.appBar.totalScrollRange} headerHeight=${header?.height} " +
						"headerVisibility=${header?.visibility} selected=${activity.bottomNav!!.selectedItemId}")
				}
				return gap
			}
			selectExpanded(R.id.nav_local)
			val reference = geometry("committed-reference")
			selectExpanded(R.id.nav_favorites)
			scenario.onActivity { activity ->
				val header = checkNotNull(activity.appBar.findViewById<View>(R.id.layout_category_header))
				assertTrue("Fixture requires expanded Favourites header", header.isShown && header.height > 0)
			}
			val from = compose.onNodeWithContentDescription(app.getString(NavItem.FAVORITES.navTitle))
				.fetchSemanticsNode().boundsInWindow.center
			val to = compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle))
				.fetchSemanticsNode().boundsInWindow.center
			var down = SystemClock.uptimeMillis()
			fun send(action: Int, position: Offset, elapsed: Long) = scenario.onActivity { activity ->
				val bar = checkNotNull(activity.bottomNav)
				val origin = IntArray(2).also { bar.getLocationInWindow(it) }
				val event = MotionEvent.obtain(down, down + elapsed, action,
					position.x - origin[0], position.y - origin[1], 0)
				try { bar.dispatchTouchEvent(event) } finally { event.recycle() }
			}
			fun preview(): Int {
				down = SystemClock.uptimeMillis()
				send(MotionEvent.ACTION_DOWN, from, 0)
				send(MotionEvent.ACTION_MOVE, to, 32)
				compose.waitForIdle()
				scenario.onActivity { activity ->
					val local = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
					assertTrue("Preview must not commit navigation", local.isHidden)
					assertEquals(Lifecycle.State.STARTED, local.lifecycle.currentState)
					assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
					assertEquals("At target center Local must fill the horizontal viewport",
						0f, local.requireView().translationX, 2f)
				}
				return geometry("full-local-preview")
			}
			val cancelledPreview = try {
				preview()
			} finally {
				send(MotionEvent.ACTION_CANCEL, to, 64)
			}
			compose.waitForIdle()
			scenario.onActivity { activity ->
				val header = checkNotNull(activity.appBar.findViewById<View>(R.id.layout_category_header))
				assertTrue("Cancel must restore Favourites header", header.isShown)
				assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
				val local = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
				assertEquals(View.GONE, local.requireView().visibility)
			}
			var released = false
			val committedPreview = try {
				val gap = preview()
				send(MotionEvent.ACTION_UP, to, 64)
				released = true
				gap
			} finally {
				if (!released) send(MotionEvent.ACTION_CANCEL, to, 64)
			}
			compose.waitForIdle()
			scenario.onActivity { activity ->
				assertEquals(R.id.nav_local, activity.bottomNav!!.selectedItemId)
				val local = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
				assertEquals(Lifecycle.State.RESUMED, local.lifecycle.currentState)
			}
			val committed = geometry("committed-after-drag")
			assertTrue("Local committed viewport changed: before=$reference after=$committed",
				kotlin.math.abs(reference - committed) <= 2)
			assertTrue("Unexpected vertical gap during full Local preview: reference=$reference " +
				"cancelledPreview=$cancelledPreview committedPreview=$committedPreview committed=$committed",
				kotlin.math.abs(reference - cancelledPreview) <= 2 &&
					kotlin.math.abs(reference - committedPreview) <= 2)
		}
	}

	@Test fun expandedFavouritesPreviewKeepsHeaderWithPageAndRestoresOnReverse() =
		assertFavouritesPreviewHeaderRestored(collapsed = false, pinned = false)

	@Test fun collapsedFavouritesPreviewRestoresAppBarScrollOnCancel() =
		assertFavouritesPreviewHeaderRestored(collapsed = true, pinned = false)

	@Test fun pinnedFavouritesPreviewRestoresHeaderAndScrollRange() =
		assertFavouritesPreviewHeaderRestored(collapsed = false, pinned = true)

	// CI disables system animations by default. A fractional two-page frame requires
	// animations enabled, unlike the full-slot preview covered by the original regression.
	private fun withFractionalTabPreview(block: () -> Unit) {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
			instrumentation.uiAutomation.executeShellCommand(command),
		).bufferedReader().use { it.readText().trim() }
		val previousScale = shell("settings get global animator_duration_scale")
		try {
			shell("settings put global animator_duration_scale 1")
			assertEquals(1f, android.provider.Settings.Global.getFloat(app.contentResolver,
				android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f), 0.01f)
			block()
		} finally {
			if (previousScale == "null" || previousScale.isBlank()) shell("settings delete global animator_duration_scale")
			else shell("settings put global animator_duration_scale $previousScale")
		}
	}

	private fun assertFavouritesPreviewHeaderRestored(collapsed: Boolean, pinned: Boolean) = withFractionalTabPreview {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
		assertTrue(PreferenceManager.getDefaultSharedPreferences(app).edit()
			.putBoolean(AppSettings.KEY_NAV_LEGACY, false)
			.putBoolean(AppSettings.KEY_NAV_PINNED, false)
			.putString("favourites_header_scroll_mode", if (pinned) "PINNED" else "SCROLL_AWAY").commit())
		launch().use { scenario ->
			compose.waitForIdle()
			scenario.onActivity { it.appBar.setExpanded(!collapsed, false) }
			compose.waitForIdle()
			var initialTop = 0
			var initialRange = 0
			var initialPagerY = 0
			lateinit var header: View
			fun y(view: View) = IntArray(2).also { view.getLocationInWindow(it) }[1]
			scenario.onActivity { activity ->
				val favourites = activity.supportFragmentManager.fragments.filterIsInstance<FavouritesContainerFragment>().single()
				header = checkNotNull(activity.appBar.findViewById<View>(R.id.layout_category_header))
				initialTop = activity.appBar.top
				initialRange = activity.appBar.totalScrollRange
				initialPagerY = y(favourites.requireView().findViewById<View>(R.id.pager))
				if (collapsed) assertTrue("Fixture must be collapsed", initialTop < 0)
				Log.i("MiyorareNavGeometry", "initial-header collapsed=$collapsed pinned=$pinned " +
					"appBarTop=$initialTop scrollRange=$initialRange pagerY=$initialPagerY")
				if (pinned) assertEquals("Pinned Favorites header must remain pinned with unpinned bottom bar", 0, initialRange)
			}
			val from = compose.onNodeWithContentDescription(app.getString(NavItem.FAVORITES.navTitle))
				.fetchSemanticsNode().boundsInWindow.center
			val to = compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle))
				.fetchSemanticsNode().boundsInWindow.center
			val midpoint = Offset(from.x + (to.x - from.x) * 0.6f, from.y)
			var down = SystemClock.uptimeMillis()
			fun send(action: Int, point: Offset, elapsed: Long) = scenario.onActivity { activity ->
				val bar = checkNotNull(activity.bottomNav)
				val origin = IntArray(2).also { bar.getLocationInWindow(it) }
				val event = MotionEvent.obtain(down, down + elapsed, action, point.x - origin[0], point.y - origin[1], 0)
				try { bar.dispatchTouchEvent(event) } finally { event.recycle() }
			}
			fun assertRestored() = scenario.onActivity { activity ->
				assertSame(header, activity.appBar.findViewById<View>(R.id.layout_category_header))
				assertSame(activity.appBar, header.parent)
				assertEquals(View.VISIBLE, header.visibility)
				assertEquals(initialTop, activity.appBar.top)
				assertEquals(initialRange, activity.appBar.totalScrollRange)
				assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
			}
			try {
				send(MotionEvent.ACTION_DOWN, from, 0)
				send(MotionEvent.ACTION_MOVE, midpoint, 32)
				compose.waitForIdle()
				scenario.onActivity { activity ->
					val favourites = activity.supportFragmentManager.fragments.filterIsInstance<FavouritesContainerFragment>().single()
					val local = checkNotNull(activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().singleOrNull()) {
						"Fractional preview must instantiate the Local page"
					}
					val favouritesRoot = favourites.requireView()
					val localRoot = local.requireView()
					assertEquals(View.VISIBLE, favouritesRoot.visibility)
					assertEquals(View.VISIBLE, localRoot.visibility)
					assertTrue("Fixture must render two fractional page offsets",
						kotlin.math.abs(favouritesRoot.translationX) > 0f &&
							kotlin.math.abs(favouritesRoot.translationX) < favouritesRoot.width &&
							kotlin.math.abs(localRoot.translationX) > 0f &&
							kotlin.math.abs(localRoot.translationX) < localRoot.width)
					Log.i("MiyorareNavGeometry", "fractional-preview collapsed=$collapsed pinned=$pinned " +
						"initialAppBarTop=$initialTop appBarTop=${activity.appBar.top} " +
						"initialPagerY=$initialPagerY pagerY=${y(favouritesRoot.findViewById<View>(R.id.pager))} " +
						"favouritesX=${favouritesRoot.translationX} localX=${localRoot.translationX}")
					assertSame(favouritesRoot, header.parent)
					assertEquals(View.VISIBLE, header.visibility)
					assertNull(activity.appBar.findViewById<View>(R.id.layout_category_header))
					assertEquals(Lifecycle.State.RESUMED, favourites.lifecycle.currentState)
					assertEquals(Lifecycle.State.STARTED, local.lifecycle.currentState)
					assertTrue("Favorites pager anchor shifted during preview",
						kotlin.math.abs(initialPagerY - y(favourites.requireView().findViewById<View>(R.id.pager))) <= 2)
				}
				send(MotionEvent.ACTION_MOVE, from, 64)
				compose.waitForIdle()
				assertRestored()
				send(MotionEvent.ACTION_MOVE, to, 96)
				compose.waitForIdle()
			} finally {
				send(MotionEvent.ACTION_CANCEL, to, 128)
			}
			compose.waitForIdle()
			assertRestored()
		}
	}

	@Test fun floatingDragPreviewsCustomTabAndHomeBeforeRelease() {
		assertTabDragPreviewsCustomTabAndHome(legacy = false)
	}

	@Test fun legacyDragPreviewsCustomTabAndHomeBeforeRelease() {
		assertTabDragPreviewsCustomTabAndHome(legacy = true)
	}

	@Test fun elasticFloatingDragPreservesPreviewAndCommitLifecycle() {
		NavigationTransitionPreferences(app).setMotion(NavigationMotion.ELASTIC_GLIDE)
		assertTabDragPreviewsCustomTabAndHome(legacy = false)
	}

	@Test fun fluidLegacyDragPreservesPreviewAndCommitLifecycle() {
		NavigationTransitionPreferences(app).setMotion(NavigationMotion.FLUID_LENS)
		assertTabDragPreviewsCustomTabAndHome(legacy = true)
	}

	@Test fun tapSelectsBeforeInflationAndOnlyLastColdDestinationIsCreated() = withFractionalTabPreview {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
		val prefs = PreferenceManager.getDefaultSharedPreferences(app)
		assertTrue(prefs.edit().putString(SurfaceStyles.KEY, SurfaceStyles().encode()).commit())
		NavigationTransitionPreferences(app).setTransition(ScreenTransition.CUBE_3D)
		launch().use { scenario ->
			compose.waitForIdle()
			scenario.onActivity { activity ->
				val bar = checkNotNull(activity.bottomNav as? FloatingBottomNavigationView)
				val fm = activity.supportFragmentManager
				assertEquals(200, activity.resources.getInteger(R.integer.navigation_slide_duration))
				for (effect in ScreenTransition.entries) {
					val duration = activity.resources.getInteger(DirectionalSlide.durationResource(effect))
					assertEquals(effect.name, if (effect == ScreenTransition.CUBE_3D) 240 else 200, duration)
				}
				assertEquals(R.id.nav_favorites, bar.selectedItemId)
				bar.selectFromUser(R.id.nav_local)
				assertEquals(R.id.nav_local, bar.selectedItemId)
				bar.selectFromUser(R.id.nav_history)
				bar.selectFromUser(R.id.nav_discovery_hub)
				assertEquals(R.id.nav_discovery_hub, bar.selectedItemId)
				assertTrue(fm.fragments.single { it.id == R.id.container && !it.isHidden } is FavouritesContainerFragment)
			}
			compose.waitUntil(10000) { compose.onAllNodesWithTag("catalog_spotlight").fetchSemanticsNodes().isNotEmpty() }
			compose.waitForIdle()
			scenario.onActivity { activity ->
				val fm = activity.supportFragmentManager
				val pages = fm.fragments.filter { it.id == R.id.container }
				assertTrue(pages.none { it is LocalListFragment || it is org.koitharu.kotatsu.history.ui.HistoryListFragment })
				assertTrue(pages.single { !it.isHidden } is DiscoveryHubFragment)
				assertEquals(0, fm.backStackEntryCount)
				assertEquals(1, calls.get())
			}
		}
	}

	@Test fun rapidUserTabSelectionsKeepLastDestinationWithoutExtraBackStack() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
		launch().use { scenario ->
			compose.waitForIdle()
			scenario.onActivity { activity ->
				val bar = checkNotNull(activity.bottomNav as? FloatingBottomNavigationView)
				bar.selectFromUser(R.id.nav_discovery_hub)
				bar.selectFromUser(R.id.nav_local)
				bar.selectFromUser(R.id.nav_favorites)
				bar.selectFromUser(R.id.nav_discovery_hub)
			}
			compose.waitForIdle()
			scenario.onActivity { activity ->
				val fm = activity.supportFragmentManager
				val active = fm.fragments.filter { it.id == R.id.container && it.isAdded && !it.isHidden }
				assertEquals(1, active.size)
				assertTrue(active.single() is DiscoveryHubFragment)
				assertEquals(Lifecycle.State.RESUMED, active.single().lifecycle.currentState)
				assertEquals(R.id.nav_discovery_hub, activity.bottomNav!!.selectedItemId)
				assertEquals(0, fm.backStackEntryCount)
			}
		}
	}

	@Test fun navigationBackgroundSettingUpdatesPreviewAndPersistsWithoutChangingSelection() {
		val raw = PreferenceManager.getDefaultSharedPreferences(app)
		assertTrue(raw.edit().remove(AppSettings.KEY_NAV_SOLID_BACKGROUND)
			.putBoolean(AppSettings.KEY_NAV_LEGACY, false).commit())
		assertFalse(settings.isNavBackgroundSolid)
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		fun findBar(view: View): FloatingBottomNavigationView? {
			if (view is FloatingBottomNavigationView) return view
			if (view is ViewGroup) for (i in 0 until view.childCount) {
				findBar(view.getChildAt(i))?.let { return it }
			}
			return null
		}
		ActivityScenario.launch<SettingsActivity>(Intent(app, SettingsActivity::class.java)).use { scenario ->
			scenario.onActivity { it.openFragment(AppearanceSettingsFragment::class.java, null, false) }
			val topic = app.getString(R.string.appearance_topic_home)
			compose.waitUntil(10000) { compose.onAllNodesWithText(topic).fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithText(topic).performScrollTo().performClick()
			val title = app.getString(R.string.navigation_bar_background)
			compose.waitUntil(10000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithText(title).performScrollTo().performClick()
			compose.onNodeWithText(app.getString(R.string.navigation_bar_background_solid)).performClick()
			compose.waitUntil(5000) { settings.isNavBackgroundSolid }
			compose.waitForIdle()
			scenario.onActivity { activity ->
				assertTrue(checkNotNull(findBar(activity.window.decorView)).solidBackground)
			}
		}
		launch().use { scenario ->
			lateinit var bar: FloatingBottomNavigationView
			var selected = 0
			scenario.onActivity { activity ->
				bar = checkNotNull(activity.bottomNav as? FloatingBottomNavigationView)
				selected = bar.selectedItemId
				assertTrue(bar.solidBackground)
			}
			for (legacy in listOf(false, true)) {
				assertTrue(raw.edit().putBoolean(AppSettings.KEY_NAV_LEGACY, legacy).commit())
				compose.waitForIdle()
				for (solid in listOf(false, true)) {
					assertTrue(raw.edit().putBoolean(AppSettings.KEY_NAV_SOLID_BACKGROUND, solid).commit())
					compose.waitUntil(5000) { bar.solidBackground == solid }
					compose.waitForIdle()
					scenario.onActivity { assertEquals(selected, bar.selectedItemId) }
				}
			}
			scenario.recreate()
			compose.waitForIdle()
			scenario.onActivity { activity ->
				assertTrue(checkNotNull(activity.bottomNav as? FloatingBottomNavigationView).solidBackground)
				assertEquals(selected, activity.bottomNav!!.selectedItemId)
			}
		}
	}

	@Test fun normalLayoutPickerPreservesSharedPreferenceAndUpdatesTheRealBar() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		val raw = PreferenceManager.getDefaultSharedPreferences(app)
		assertTrue(raw.edit().putBoolean(AppSettings.KEY_NAV_LEGACY, true)
			.putBoolean(AppSettings.KEY_NAV_LABELS, false).putInt(AppSettings.KEY_NORMAL_NAV_LAYOUT, 7).commit())
		assertEquals(BottomNavLayout.LEGACY, settings.bottomNavLayout(true))
		ActivityScenario.launch<SettingsActivity>(Intent(app, SettingsActivity::class.java)).use { scenario ->
			scenario.onActivity { it.openFragment(AppearanceAdvancedSettingsFragment::class.java, null, false) }
			val legacy = app.getString(R.string.nav_layout_legacy)
			compose.waitUntil(10000) { compose.onAllNodesWithContentDescription(legacy).fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithContentDescription(legacy).assertIsSelected()
			assertEquals(7, raw.getInt(AppSettings.KEY_NORMAL_NAV_LAYOUT, -1))
			for (layout in listOf(BottomNavLayout.SIDE, BottomNavLayout.LEGACY, BottomNavLayout.BELOW)) {
				val option = compose.onNodeWithContentDescription(app.getString(layout.title))
				option.performScrollTo().performClick()
				compose.waitUntil(5000) { settings.bottomNavLayout(true) == layout }
				option.assertIsSelected()
				assertEquals(BottomNavLayout.LEGACY, settings.bottomNavLayout(false))
				assertFalse(settings.isNavLabelsVisible)
			}
			writeNavigationCapture("layout-picker")
			scenario.onActivity { activity ->
				fun samples(view: View): List<FloatingBottomNavigationView> = when (view) {
					is FloatingBottomNavigationView -> listOf(view)
					is ViewGroup -> (0 until view.childCount).flatMap { samples(view.getChildAt(it)) }
					else -> emptyList()
				}
				val previews = samples(activity.window.decorView)
				assertEquals(3, previews.size)
				for (bar in previews) {
					assertTrue("Preview clips stacked labels", bar.height >= 86 * bar.resources.displayMetrics.density)
				}
			}
			compose.onNodeWithText(app.getString(R.string.nav_layout_restore)).performScrollTo().performClick()
			compose.waitUntil(5000) { !raw.contains(AppSettings.KEY_NORMAL_NAV_LAYOUT) }
			assertEquals(BottomNavLayout.LEGACY, settings.bottomNavLayout(true))
			assertFalse(settings.isNavLabelsVisible)
			compose.onNodeWithContentDescription(app.getString(R.string.nav_layout_below)).performScrollTo().performClick()
			compose.waitUntil(5000) { settings.bottomNavLayout(true) == BottomNavLayout.BELOW }
		}
		launch().use { scenario ->
			compose.waitForIdle()
			val tab = compose.onNodeWithContentDescription(app.getString(NavItem.HISTORY.navTitle))
			tab.assertTextContains(app.getString(NavItem.HISTORY.navTitle)).performClick()
			compose.waitForIdle()
			scenario.onActivity { activity ->
				val bar = checkNotNull(activity.bottomNav)
				assertEquals(NavItem.HISTORY.id, bar.selectedItemId)
				val history = activity.supportFragmentManager.fragments
					.filterIsInstance<org.koitharu.kotatsu.history.ui.HistoryListFragment>().single()
				val list = checkNotNull(history.requireView().findViewById<RecyclerView>(R.id.recyclerView))
				assertTrue("History needs bottom clearance", list.paddingBottom >= bar.height && bar.height > 0)
			}
			for (layout in BottomNavLayout.entries) {
				assertTrue(raw.edit().putString(AppSettings.KEY_NORMAL_NAV_LAYOUT, layout.name).commit())
				compose.waitForIdle()
				tab.assertIsSelected()
			}
		}
	}

	@Test fun reducedMotionKeepsNormalLayoutTapsStaticWithSystemAnimationsEnabled() = withFractionalTabPreview {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		val raw = PreferenceManager.getDefaultSharedPreferences(app)
		assertTrue(raw.edit().putString(SurfaceStyles.KEY, SurfaceStyles(reduceMotion = true).encode()).commit())
		NavigationTransitionPreferences(app).setTransition(ScreenTransition.CROSSFADE)
		launch().use { scenario ->
			for (layout in BottomNavLayout.entries) {
				assertTrue(raw.edit().putString(AppSettings.KEY_NORMAL_NAV_LAYOUT, layout.name).commit())
				compose.waitForIdle()
				scenario.onActivity { activity ->
					val bar = checkNotNull(activity.bottomNav as? FloatingBottomNavigationView)
					assertTrue(bar.reduceMotion)
					bar.selectFromUser(R.id.nav_favorites)
					bar.selectFromUser(R.id.nav_history)
					val pages = activity.supportFragmentManager.fragments.filter { it.id == R.id.container && it.isAdded }
					val history = pages.single { !it.isHidden }.requireView()
					assertEquals(R.id.nav_history, bar.selectedItemId)
					assertEquals(View.VISIBLE, history.visibility)
					assertEquals(1f, history.alpha, 0f)
					assertEquals(0f, history.translationX, 0f)
					assertNull(history.animation)
					assertTrue(pages.filter { it.isHidden }.none { it.view?.visibility == View.VISIBLE })
				}
				captureSelectedTab(scenario, NavItem.HISTORY, "layout-static-${layout.name}")
			}
		}
	}

	@Test fun navigationLayoutsKeepExploreDotAndSlotsOnNarrowCustomRedAndEmeraldBars() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
		assertTrue(settings.setMiyorareCustomAccent("#FC0000"))
		settings.isMiyorareCustomBackgroundColorSync = false
		assertTrue(PreferenceManager.getDefaultSharedPreferences(app).edit()
			.putString(AppSettings.KEY_NORMAL_NAV_LAYOUT, BottomNavLayout.BELOW.name).commit())
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val previousNight = AppCompatDelegate.getDefaultNightMode()
		val previousUiMode = app.resources.configuration.uiMode
		try {
			for (dark in listOf(false, true)) {
				instrumentation.runOnMainSync {
					AppCompatDelegate.setDefaultNightMode(if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO)
				}
				checkLayoutColors(dark)
			}
		} finally {
			instrumentation.restoreDefaultNightMode(previousNight)
			assertEquals(previousUiMode, app.resources.configuration.uiMode)
		}
	}

	private fun checkLayoutColors(dark: Boolean) {
		val tabs = listOf(NavItem.FAVORITES, NavItem.HISTORY, NavItem.DISCOVERY_HUB, NavItem.LOCAL, NavItem.EXPLORE)
		val items = tabs.map { FloatingNavBarItem(it.id, it.navTitle, it.icon, if (it == NavItem.EXPLORE) -1 else 0) }
		for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
			settings.setMiyorareThemePreset(preset)
			val mode = if (dark) "dark" else "light"
			var selected = 0
			var inactive = 0
			ActivityScenario.launch<SettingsActivity>(Intent(app, SettingsActivity::class.java)).use { scenario ->
				val scale = androidx.compose.runtime.mutableStateOf(1f)
				val slots = mutableMapOf<Int, SlotRect>()
				var primary = 0
				var pill = 0
				var surface = 0
				scenario.onActivity { host ->
					host.addContentView(ComposeView(host).apply {
						setContent {
							MiyorareThemePreview(dark) {
								val cs = MaterialTheme.colorScheme
								primary = cs.primary.toArgb()
								pill = cs.primaryContainer.toArgb()
								surface = cs.surface.toArgb()
								selected = readableActionText(primary, cs.onPrimaryContainer.toArgb(), pill)
								inactive = cs.onSurface.toArgb()
								val colors = FloatingNavBarColors(cs.surface.toArgb(), cs.primaryContainer.toArgb(),
									cs.onPrimaryContainer.toArgb(), cs.onSurface.toArgb())
								val backdrop = if (scale.value == 1f) Modifier.background(cs.background)
								else Modifier.background(Brush.linearGradient(List(25) {
									if (it % 2 == 0) cs.surface else cs.inverseSurface
								}))
								CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale.value)) {
									Column(Modifier.fillMaxSize().then(backdrop), Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
										Alignment.CenterHorizontally) {
										// Reference paths followed by the three choices, with identical sample data.
										for (normal in listOf(false, true)) {
											LegacyGlowNavBar(items, tabs.first().id, true, colors, {}, {}, Modifier.width(284.dp),
												emphasizeFavourites = true, normalModern = normal, reduceMotion = normal)
											FloatingNavBar(items, tabs.first().id, true, colors, {}, {},
												Modifier.width(if (normal) 320.dp else 284.dp), showContinue = true,
												continueOnLeft = dark, emphasizeFavourites = true, normalModern = normal, reduceMotion = normal)
										}
										FloatingNavBar(items, tabs.first().id, true, colors, {}, {}, Modifier.width(320.dp),
											showContinue = true, continueOnLeft = dark, emphasizeFavourites = true,
											normalModern = true, labelsBelow = true, reduceMotion = true,
											onTabBounds = { id, bounds -> slots[id] = bounds })
									}
								}
							}
						}
					}, ViewGroup.LayoutParams(-1, -1))
				}
				compose.waitForIdle()
				val initial = compose.runOnIdle { tabs.map { slots.getValue(it.id) } }
				for (ink in listOf(primary, selected)) {
					val red = android.graphics.Color.red(ink)
					val green = android.graphics.Color.green(ink)
					assertTrue("$preset $mode: ${ink.toUInt().toString(16)}",
						if (preset == MiyorareThemePreset.EMERALD) green > red else red > green)
				}
				assertTrue(ColorUtils.calculateContrast(selected, pill) >= 4.5)
				assertTrue(ColorUtils.calculateContrast(selected, surface) >= 4.5)
				assertTrue(ColorUtils.calculateContrast(inactive, surface) >= 4.5)
				assertTrue(initial.all { it.width > 0 && it.height > 0 })
				assertTrue(initial.zipWithNext().all { (a, b) -> a.right <= b.left })
				for (font in listOf(1f, 2f)) {
					compose.runOnIdle { scale.value = font }
					compose.waitForIdle()
					compose.onAllNodesWithTag("navigation-dot", useUnmergedTree = true).assertCountEquals(3)
					for (i in 0..2) compose.onAllNodesWithTag("navigation-dot", useUnmergedTree = true)[i].assertIsDisplayed()
					assertEquals(initial, compose.runOnIdle { tabs.map { slots.getValue(it.id) } })
					writeNavigationCapture("layouts-$preset-$mode-$font") { bitmap ->
						assertTabInk(bitmap, initial[0], selected)
						assertTabInk(bitmap, initial[1], inactive)
					}
				}
			}
			ActivityScenario.launch<SettingsActivity>(Intent(app, SettingsActivity::class.java)).use { scenario ->
				scenario.onActivity {
					assertEquals(dark, (it.resources.configuration.uiMode and AndroidConfiguration.UI_MODE_NIGHT_MASK) ==
						AndroidConfiguration.UI_MODE_NIGHT_YES)
					it.openFragment(AppearanceAdvancedSettingsFragment::class.java, null, false)
				}
				val option = app.getString(R.string.nav_layout_below)
				compose.waitUntil(10000) { compose.onAllNodesWithContentDescription(option).fetchSemanticsNodes().isNotEmpty() }
				compose.onNodeWithText(app.getString(R.string.nav_layout_restore)).performScrollTo()
				val choice = compose.onNodeWithContentDescription(option).assertIsSelected()
				lateinit var window: Window
				scenario.onActivity { window = it.window }
				val name = "layout-picker-$preset-$mode"
				val position = settledPickerPosition(window, choice)
				writeNavigationCapture(name, window) { bitmap ->
					val after = pickerPosition(window, choice)
					Log.i("NavigationPicker", "$name before=$position after=$after size=${bitmap.width}x${bitmap.height}")
					assertEquals("Picker moved during $name", position, after)
					val row = position.row
					// The 60 dp tabs are centered inside the 88 dp preview at the bottom of the option.
					val density = app.resources.displayMetrics.density
					val top = row.bottom - 74 * density
					val bottom = row.bottom - 14 * density
					assertTabInk(bitmap, SlotRect(row.left, top, row.left + row.width / 3, bottom), selected)
					assertTabInk(bitmap, SlotRect(row.left + row.width / 3, top, row.right - row.width / 3, bottom), inactive)
				}
			}
		}
	}

	private data class PickerPosition(val scroll: Float, val row: SlotRect)

	private fun pickerPosition(window: Window, choice: SemanticsNodeInteraction): PickerPosition {
		val node = choice.assertIsDisplayed().fetchSemanticsNode()
		return compose.runOnIdle {
			val range = generateSequence(node.parent) { it.parent }.firstNotNullOf {
				it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
			}
			val row = node.boundsInWindow
			// Older Android versions capture the entire display, including the window offset.
			val bounds = if (Build.VERSION.SDK_INT >= 34) row else {
				val decor = window.decorView
				val screen = IntArray(2).also(decor::getLocationOnScreen)
				val local = IntArray(2).also(decor::getLocationInWindow)
				row.translate((screen[0] - local[0]).toFloat(), (screen[1] - local[1]).toFloat())
			}
			PickerPosition(range.value(), bounds)
		}
	}

	private fun settledPickerPosition(window: Window, choice: SemanticsNodeInteraction): PickerPosition {
		if (Build.VERSION.SDK_INT < 29) return pickerPosition(window, choice)
		var position: PickerPosition? = null
		// Compare two committed frames: the app bar can move the row even at a fixed scroll value.
		compose.waitUntil(10_000) {
			val committed = CountDownLatch(1)
			compose.runOnIdle {
				val decor = window.decorView
				check(decor.isHardwareAccelerated && decor.isAttachedToWindow)
				decor.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
				decor.invalidate()
			}
			assertTrue("No committed Settings frame at $position", committed.await(10, TimeUnit.SECONDS))
			val before = position
			position = pickerPosition(window, choice)
			position == before
		}
		return checkNotNull(position)
	}

	private fun assertTabInk(bitmap: android.graphics.Bitmap, slot: SlotRect, ink: Int) {
		// Check the actual icon and label separately, excluding the pill outline and badge.
		val inset = (slot.width * .12f).toInt()
		var icon = 0
		var label = 0
		for (y in slot.top.toInt() + 1 until slot.bottom.toInt() - 1) {
			for (x in slot.left.toInt() + inset until slot.right.toInt() - inset) {
				val pixel = bitmap.getPixel(x, y)
				if (kotlin.math.abs(android.graphics.Color.red(pixel) - android.graphics.Color.red(ink)) > 3 ||
					kotlin.math.abs(android.graphics.Color.green(pixel) - android.graphics.Color.green(ink)) > 3 ||
					kotlin.math.abs(android.graphics.Color.blue(pixel) - android.graphics.Color.blue(ink)) > 3) continue
				if (y < slot.center.y) icon++ else label++
			}
		}
		assertTrue("Missing ${ink.toUInt().toString(16)}: icon=$icon label=$label", icon >= 10 && label >= 10)
	}

	@Test fun navigationPreferenceFallbackAndResetAreIsolated() {
		val raw = PreferenceManager.getDefaultSharedPreferences(app)
		val prefs = NavigationTransitionPreferences(app)
		val originalLabels = raw.getBoolean(AppSettings.KEY_NAV_LABELS, true)
		raw.edit().putInt(NavigationTransitionPreferences.KEY_MOTION, 42)
			.putString(NavigationTransitionPreferences.KEY_TRANSITION, "unsupported").commit()
		assertEquals(NavigationMotion.CLASSIC_GLIDE, prefs.motion)
		assertEquals(ScreenTransition.DIRECTIONAL_SLIDE, prefs.transition)
		prefs.setMotion(NavigationMotion.FLUID_LENS)
		assertEquals(NavigationMotion.FLUID_LENS, NavigationTransitionPreferences(app).motion)
		prefs.reset()
		assertEquals(NavigationMotion.CLASSIC_GLIDE, prefs.motion)
		assertEquals(ScreenTransition.DIRECTIONAL_SLIDE, prefs.transition)
		assertEquals(originalLabels, raw.getBoolean(AppSettings.KEY_NAV_LABELS, true))
	}

	@Test fun directionalPresentationCleanupRestoresOriginalTranslationsAndVisibility() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			val parent = FrameLayout(app)
			val first = View(app).apply { translationX = 3f }
			val second = View(app).apply { translationX = 5f; visibility = View.INVISIBLE }
			val third = View(app).apply { translationX = 7f; visibility = View.INVISIBLE }
			for (child in listOf(first, second, third)) parent.addView(child, FrameLayout.LayoutParams(300, 100))
			parent.layout(0, 0, 300, 100)
			val presentation = DirectionalSlidePresentation()
			presentation.start(first, second, 1, View.INVISIBLE)
			presentation.start(second, third, 1, View.INVISIBLE)
			presentation.finish()
			assertEquals(View.INVISIBLE, first.visibility)
			assertEquals(View.INVISIBLE, second.visibility)
			assertEquals(View.VISIBLE, third.visibility)
			assertEquals(3f, first.translationX, 0.01f)
			assertEquals(5f, second.translationX, 0.01f)
			assertEquals(7f, third.translationX, 0.01f)
		}
	}

	@Test fun interactiveSlideFollowsProgressAndReversalWithoutTimeDrivenAnimation() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			val parent = FrameLayout(app)
			val first = View(app).apply { translationX = 3f }
			val second = View(app).apply { translationX = 5f; visibility = View.GONE }
			val third = View(app).apply { translationX = 7f; visibility = View.GONE }
			val pages = mapOf(1 to first, 2 to second, 3 to third)
			for (child in pages.values) parent.addView(child, FrameLayout.LayoutParams(300, 100))
			parent.layout(0, 0, 300, 100)
			val slide = InteractiveTabSlidePresentation()
			fun seek(frame: TabSlideFrame) = assertTrue(slide.seek(frame, 1, first) { pages[it] })
			seek(TabSlideFrame(1, 2, 0.25f))
			assertEquals(-72f, first.translationX, 0.01f)
			assertEquals(230f, second.translationX, 0.01f)
			seek(TabSlideFrame(1, 2, 0.75f))
			assertEquals(-222f, first.translationX, 0.01f)
			seek(TabSlideFrame(1, 2, 0.25f))
			assertEquals(-72f, first.translationX, 0.01f)
			val back = checkNotNull(slide.captureHandoff(1))
			assertEquals(-75f, back.incomingOffset, 0.01f)
			assertEquals(-300f, back.distance, 0.01f)
			seek(TabSlideFrame.single(2))
			assertEquals(5f, second.translationX, 0.01f)
			seek(TabSlideFrame(2, 3, 0.4f))
			assertEquals(View.INVISIBLE, first.visibility)
			assertEquals(-115f, second.translationX, 0.01f)
			assertEquals(187f, third.translationX, 0.01f)
			slide.finish()
			assertEquals(View.VISIBLE, first.visibility)
			assertEquals(View.GONE, second.visibility)
			assertEquals(View.GONE, third.visibility)
			assertEquals(3f, first.translationX, 0.01f)
			assertEquals(5f, second.translationX, 0.01f)
			assertEquals(7f, third.translationX, 0.01f)
		}
	}

	@Test fun customTransitionFramesReverseAndRestoreRootProperties() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			for (effect in ScreenTransition.entries.filter { it != ScreenTransition.DIRECTIONAL_SLIDE }) {
				val parent = FrameLayout(app)
				val first = View(app).apply { translationX = 3f; alpha = 0.8f; scaleX = 0.9f; pivotX = 17f }
				val second = View(app).apply { translationY = 5f; visibility = View.GONE; clipBounds = Rect(2, 3, 290, 98) }
				val third = View(app).apply { visibility = View.GONE }
				val pages = mapOf(1 to first, 2 to second, 3 to third)
				for (child in pages.values) parent.addView(child, FrameLayout.LayoutParams(300, 100))
				parent.layout(0, 0, 300, 100)
				val camera = first.cameraDistance
				val z = second.translationZ
				val a11y = second.importantForAccessibility
				val slide = InteractiveTabSlidePresentation()
				fun seek(fraction: Float) = assertTrue(slide.seek(TabSlideFrame(1, 2, fraction), 1, first, effect) { pages[it] })
				fun visual() = listOf(first, second).map { listOf(it.translationX, it.translationY, it.rotationY,
					it.scaleX, it.scaleY, it.alpha, it.pivotX, it.pivotY, it.translationZ, it.visibility.toFloat(), it.clipBounds) }
				seek(0.25f)
				if (effect == ScreenTransition.CUBE_3D) {
					assertEquals(-22.5f, first.rotationY, 0.01f)
					assertEquals(67.5f, second.rotationY, 0.01f)
					assertEquals(-72f, first.translationX, 0.01f)
					assertEquals(225f, second.translationX, 0.01f)
					assertEquals(300f, first.pivotX, 0.01f)
					assertEquals(0f, second.pivotX, 0.01f)
					assertEquals(1200f, first.cameraDistance, 0.01f)
					assertEquals(0.8f, first.alpha, 0.01f)
					assertEquals(1f, second.alpha, 0.01f)
				}
				val initial = visual()
				seek(0.75f)
				assertNotEquals(effect.name, initial, visual())
				seek(0.25f)
				assertEquals(effect.name, initial, visual())
				val handoff = checkNotNull(slide.captureHandoff(2))
				assertEquals(effect, handoff.effect)
				assertEquals(225f, handoff.incomingOffset, 0.01f)
				assertTrue(slide.seek(TabSlideFrame(2, 3, 0.4f), 1, first, effect) { pages[it] })
				assertEquals(View.INVISIBLE, first.visibility)
				if (effect == ScreenTransition.CARD_STACK) {
					assertEquals(0f, second.translationX, 0.01f)
					assertEquals(z, second.translationZ, 0.01f)
				}
				if (effect == ScreenTransition.CURTAIN_REVEAL) assertEquals(Rect(2, 3, 290, 98), second.clipBounds)
				seek(0.25f)
				assertEquals("Role change must restore the original frame: ${effect.name}", initial, visual())
				slide.finish()
				assertEquals(View.VISIBLE, first.visibility)
				assertEquals(View.GONE, second.visibility)
				assertEquals(View.GONE, third.visibility)
				assertEquals(3f, first.translationX, 0.01f)
				assertEquals(0.8f, first.alpha, 0.01f)
				assertEquals(0.9f, first.scaleX, 0.01f)
				assertEquals(0f, first.rotationY, 0.01f)
				assertEquals(17f, first.pivotX, 0.01f)
				assertEquals(camera, first.cameraDistance, 0.01f)
				assertEquals(5f, second.translationY, 0.01f)
				assertEquals(z, second.translationZ, 0.01f)
				assertEquals(Rect(2, 3, 290, 98), second.clipBounds)
				assertEquals(a11y, second.importantForAccessibility)
			}
		}
	}

	@Test fun flipPreviewKeepsFullLocalViewportAndRestoresFavoritesHeader() = withFractionalTabPreview {
		NavigationTransitionPreferences(app).setTransition(ScreenTransition.FLIP_3D)
		fullLocalPreviewUsesSameVerticalViewportAsCommittedLocal()
	}

	@Test fun customTransitionsRapidTapRetainsOnlyLastCommittedPage() = withFractionalTabPreview {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
		val prefs = NavigationTransitionPreferences(app)
		launch().use { scenario ->
			for (effect in ScreenTransition.entries.filter { it != ScreenTransition.DIRECTIONAL_SLIDE }) {
				prefs.setTransition(effect)
				compose.waitForIdle()
				scenario.onActivity { activity ->
					val bar = checkNotNull(activity.bottomNav as? FloatingBottomNavigationView)
					bar.selectFromUser(R.id.nav_local)
					bar.selectFromUser(R.id.nav_favorites)
					bar.selectFromUser(R.id.nav_history)
					bar.selectFromUser(R.id.nav_local)
				}
				// Force the same lifecycle cleanup used on a real pause.
				scenario.moveToState(Lifecycle.State.STARTED)
				scenario.moveToState(Lifecycle.State.RESUMED)
				compose.waitForIdle()
				scenario.onActivity { activity ->
					val fm = activity.supportFragmentManager
					val pages = fm.fragments.filter { it.id == R.id.container && it.isAdded }
					val active = pages.single { !it.isHidden }
					assertTrue(effect.name, active is LocalListFragment)
					assertEquals(Lifecycle.State.RESUMED, active.lifecycle.currentState)
					assertEquals(R.id.nav_local, activity.bottomNav!!.selectedItemId)
					assertEquals(0, fm.backStackEntryCount)
					for (page in pages.filter { it.isHidden }) {
						assertEquals(Lifecycle.State.STARTED, page.lifecycle.currentState)
						page.view?.let { assertNotEquals(effect.name, View.VISIBLE, it.visibility) }
					}
					assertEquals(View.VISIBLE, active.requireView().visibility)
					assertEquals(0f, active.requireView().rotationY, 0.01f)
					assertEquals(1f, active.requireView().scaleX, 0.01f)
					assertEquals(1f, active.requireView().alpha, 0.01f)
				}
				assertEquals(effect, NavigationTransitionPreferences(app).transition)
			}
		}
	}

	/**
	 * The general emulator workflow disables animations. Exercise the real enabled path
	 * explicitly and restore the setting before the next test. Screenshots contain only
	 * CI fixture data and are collected by the existing runtime evidence artifact.
	 */
	@Test fun animationEnabledGestureFramesAndOwnerVisualEvidence() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
			instrumentation.uiAutomation.executeShellCommand(command),
		).bufferedReader().use { it.readText().trim() }
		val previousScale = shell("settings get global animator_duration_scale")
		val previousNight = androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode()
		try {
			shell("settings put global animator_duration_scale 1")
			assertEquals(1f, android.provider.Settings.Global.getFloat(app.contentResolver,
				android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f), 0.01f)
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
			PreferenceManager.getDefaultSharedPreferences(app).edit()
				.putBoolean(AppSettings.KEY_NAV_LEGACY, false)
				.putBoolean(AppSettings.KEY_NAV_LABELS, true).commit()
			for (night in listOf(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES,
				androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO)) {
				instrumentation.runOnMainSync { androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(night) }
				for (motion in NavigationMotion.entries) {
					NavigationTransitionPreferences(app).setMotion(motion)
					captureNavigationGesture(motion, night)
				}
			}
		} finally {
			try {
				instrumentation.restoreDefaultNightMode(previousNight)
			} finally {
				if (previousScale == "null" || previousScale.isBlank()) shell("settings delete global animator_duration_scale")
				else shell("settings put global animator_duration_scale $previousScale")
			}
		}
	}

	private fun LocalListFragment.localContentModel(): LocalListViewModel =
		ViewModelProvider(this)[LocalListViewModel::class.java]

	// A retained STARTED/RESUMED fragment alone does not prove its content collector survived.
	private fun assertLocalContentReady(scenario: ActivityScenario<MainActivity>, query: String = "") {
		compose.waitUntil(10000) {
			var ready = false
			scenario.onActivity { activity ->
				val local = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().singleOrNull()
				val model = local?.localContentModel() ?: return@onActivity
				val content = model.content.value
				ready = model.library.state.value.initialized &&
					content.any { it is SmartLocalPanelModel && it.query == query } &&
					content.any { it is SmartLocalCollectionHeaderModel }
			}
			ready
		}
	}

	@Test fun localCollectionKeepsControlsAcrossPagesAndRoutesTheSelectedBook() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.listMode = ListMode.GRID
		PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(AppSettings.KEY_NAV_LEGACY, false).commit()
		launch().use { scenario ->
			compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle)).performClick()
			assertLocalContentReady(scenario)
			fun withLocal(block: (LocalListFragment) -> Unit) {
				scenario.onActivity { activity ->
					block(activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single())
				}
			}
			fun awaitList(id: Int, ready: (RecyclerView) -> Boolean) {
				compose.waitUntil(10_000) {
					var found = false
					withLocal { local ->
						val list = local.recyclerView
						found = list != null && list.id == id && list.isLaidOut && ready(list)
					}
					found
				}
			}
			fun assertIdleIndicator(list: RecyclerView) {
				val refresh = list.parent as ViewGroup
				val indicator = (0 until refresh.childCount).map { refresh.getChildAt(it) }
					.filterIsInstance<LoadingIndicator>().single()
				assertEquals(View.INVISIBLE, indicator.visibility)
			}
			fun showOverview() {
				awaitList(R.id.smart_local_overview_list) { it.findViewById<View>(R.id.button_manage_folders) != null }
				withLocal { local ->
					assertIdleIndicator(local.recyclerView!!)
					val overview = local.localContentModel().overview.value
					assertTrue(overview.first() is SmartLocalSummaryModel)
					assertTrue(overview.none { it is SmartLocalPanelModel || it is SmartLocalCollectionHeaderModel ||
						it is MangaListModel })
					for (id in listOf(R.id.chip_all, R.id.chip_manga, R.id.chip_novel, R.id.editText_search,
						R.id.button_filter, R.id.button_sort, R.id.button_grid, R.id.button_list)) {
						assertNull(local.recyclerView!!.findViewById<View>(id))
					}
				}
			}
			fun openPanel() {
				withLocal { local ->
					val list = local.recyclerView!!
					val card = list.findViewById<View>(R.id.local_summary_card)
					val files = list.findViewById<MaterialButton>(R.id.button_manage_files)
					val folders = list.findViewById<MaterialButton>(R.id.button_manage_folders)
					val collection = list.findViewById<MaterialButton>(R.id.button_open_collection)
					fun top(view: View) = IntArray(2).also { view.getLocationInWindow(it) }[1]
					assertTrue(top(card) + card.height <= top(files))
					assertTrue(top(files) + files.height <= top(folders))
					assertEquals(top(folders), top(collection))
					assertTrue(folders.right <= collection.left || collection.right <= folders.left)
					assertEquals(app.getString(R.string.smart_local_open_collection), collection.text.toString())
					assertTrue(collection.performClick())
				}
				awaitList(R.id.recyclerView) { it.findViewById<View>(R.id.editText_search) != null }
				withLocal { assertIdleIndicator(it.recyclerView!!) }
			}
			showOverview()
			val pager = compose.onNodeWithTag("local_files_pager")
			pager.performTouchInput { swipeLeft() }
			awaitList(R.id.recyclerView) { it.findViewById<View>(R.id.editText_search) != null }
			pager.performTouchInput { swipeRight() }
			showOverview()
			openPanel()
			val query = "Local panel fixture"
			lateinit var model: LocalListViewModel
			withLocal { local ->
				model = local.localContentModel()
				val rows = model.content.value
				assertTrue(rows[0] is SmartLocalPanelModel)
				assertTrue(rows[1] is SmartLocalCollectionHeaderModel)
				assertTrue(rows.none { it is SmartLocalSummaryModel })
				val controls = local.recyclerView!!.findViewHolderForAdapterPosition(0)!!.itemView
				assertNull(controls.findViewById<View>(R.id.button_manage_folders))
				assertNotNull(controls.findViewById<View>(R.id.chip_all))
				assertNotNull(controls.findViewById<View>(R.id.chip_novel))
				assertNotNull(controls.findViewById<View>(R.id.button_filter))
				assertEquals(app.resources.getStringArray(R.array.smart_local_sorts)[LocalLibrarySort.TITLE_ASC.ordinal],
					controls.findViewById<TextView>(R.id.button_sort).text.toString())
			}
			val originalType = model.library.selectedContentType
			try {
				withLocal { it.recyclerView!!.findViewById<View>(R.id.chip_manga).performClick() }
				compose.waitUntil(10_000) {
					(model.content.value.first() as SmartLocalPanelModel).contentType == LocalContentType.MANGA
				}
				withLocal { it.recyclerView!!.findViewById<EditText>(R.id.editText_search).setText(query) }
				assertLocalContentReady(scenario, query)
				withLocal { it.recyclerView!!.scrollToPosition(1) }
				awaitList(R.id.recyclerView) { it.findViewById<MaterialButton>(R.id.button_grid)?.isChecked == true }
				withLocal { it.recyclerView!!.findViewById<View>(R.id.button_list).performClick() }
				compose.waitUntil(10_000) { model.content.value[1] == SmartLocalCollectionHeaderModel(ListMode.LIST) }
				withLocal { it.recyclerView!!.scrollToPosition(0) }
				compose.onNodeWithText(app.getString(R.string.back)).assertDoesNotExist()
				scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
				showOverview()
				openPanel()
				withLocal { local ->
					val list = local.recyclerView!!
					assertTrue(list.findViewById<MaterialButton>(R.id.chip_manga).isChecked)
					assertEquals(query, list.findViewById<EditText>(R.id.editText_search).text.toString())
					list.scrollToPosition(1)
				}
				awaitList(R.id.recyclerView) { it.findViewById<MaterialButton>(R.id.button_list)?.isChecked == true }
				val manga = org.koitharu.kotatsu.SampleData.manga.copy(
					title = query, source = LocalMangaSource, url = "file:///local-panel.cbz", coverUrl = null,
				)
				// Supply a deterministic local row without requesting a device folder or scanning storage.
				model.content.value = model.content.value.take(2) + MangaCompactListModel(
					manga = manga, override = null, subtitle = "", counter = 1, isLocalSource = true,
				)
				awaitList(R.id.recyclerView) { list ->
					val adapter = list.adapter
					adapter != null && adapter.itemCount > 2 && adapter.getItemViewType(2) == ListItemType.MANGA_LIST.ordinal
				}
				withLocal { it.recyclerView!!.scrollToPosition(2) }
				awaitList(R.id.recyclerView) { it.findViewHolderForAdapterPosition(2) != null }
				interceptNavigation(org.koitharu.kotatsu.details.ui.DetailsExpressiveActivity::class.java) { captured ->
					withLocal { assertTrue(it.recyclerView!!.findViewHolderForAdapterPosition(2)!!.itemView.performClick()) }
					compose.waitUntil(5_000) { captured.get() != null }
					val actual = androidx.core.content.IntentCompat.getParcelableExtra(
						captured.get()!!, org.koitharu.kotatsu.core.nav.AppRouter.KEY_MANGA,
						org.koitharu.kotatsu.core.model.parcelable.ParcelableManga::class.java,
					)!!.manga
					assertEquals(manga.id, actual.id)
					assertEquals(manga.source, actual.source)
					assertEquals(manga.url, actual.url)
				}
			} finally {
				model.setContentType(originalType)
				compose.waitUntil(10_000) { model.library.selectedContentType == originalType }
			}
		}
	}

	@Test fun coldLocalTabTapBuildsContentAndRespondsToQuery() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(AppSettings.KEY_NAV_LEGACY, false).commit()
		launch().use { scenario ->
			compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle)).performClick()
			assertLocalContentReady(scenario)
			scenario.onActivity { activity ->
				val local = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
				assertFalse(local.isHidden)
				assertEquals(Lifecycle.State.RESUMED, local.lifecycle.currentState)
				local.localContentModel().setLocalQuery("B01 fixture query")
			}
			assertLocalContentReady(scenario, "B01 fixture query")
			scenario.onActivity { activity ->
				activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single().localContentModel().setLocalQuery("")
			}
			assertLocalContentReady(scenario)
		}
	}

	/** Diagnostic samples, not a device-independent performance gate. No screenshot capture in measured windows. */
	@Test fun navigationMotionFrameTimingAndRapidSelectionEvidence() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
			instrumentation.uiAutomation.executeShellCommand(command),
		).bufferedReader().use { it.readText().trim() }
		val previousScale = shell("settings get global animator_duration_scale")
		val previousNight = androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode()
		try {
			shell("settings put global animator_duration_scale 1")
			assertEquals(1f, android.provider.Settings.Global.getFloat(app.contentResolver,
				android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f), 0.01f)
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
			PreferenceManager.getDefaultSharedPreferences(app).edit()
				.putBoolean(AppSettings.KEY_NAV_LEGACY, false)
				.putBoolean(AppSettings.KEY_NAV_LABELS, true).commit()
			for (night in listOf(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES,
				androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO)) {
				instrumentation.runOnMainSync { androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(night) }
				for (motion in NavigationMotion.entries) {
					NavigationTransitionPreferences(app).setMotion(motion)
					launch().use { scenario ->
						fun select(id: Int) = scenario.onActivity { activity ->
							checkNotNull(activity.bottomNav as? FloatingBottomNavigationView).selectFromUser(id)
						}
						fun settled(id: Int) {
							compose.waitForIdle()
							scenario.onActivity { activity ->
								assertEquals(id, activity.bottomNav!!.selectedItemId)
								val fm = activity.supportFragmentManager
								assertEquals(0, fm.backStackEntryCount)
								val active = fm.fragments.filter { it.id == R.id.container && it.isAdded && !it.isHidden }
								assertEquals(1, active.size)
								assertEquals(Lifecycle.State.RESUMED, active.single().lifecycle.currentState)
								assertEquals(0f, active.single().requireView().translationX, 0.1f)
								assertTrue(active.single().requireView().visibility == View.VISIBLE)
								assertTrue(when (id) {
									R.id.nav_local -> active.single() is LocalListFragment
									R.id.nav_favorites -> active.single() is FavouritesContainerFragment
									R.id.nav_discovery_hub -> active.single() is DiscoveryHubFragment
									else -> false
								})
							}
						}
						// Warm retained tabs and their data once, before recording.
						select(R.id.nav_local)
						assertLocalContentReady(scenario)
						select(R.id.nav_discovery_hub)
						compose.waitUntil(10000) { compose.onAllNodesWithTag("catalog_spotlight").fetchSemanticsNodes().isNotEmpty() }
						select(R.id.nav_favorites)
						SystemClock.sleep(600)
						settled(R.id.nav_favorites)
						lateinit var window: Window
						var refreshHz = 0f
						var actualNight = 0
						scenario.onActivity {
							window = it.window
							refreshHz = it.window.decorView.display?.refreshRate ?: 0f
							actualNight = it.resources.configuration.uiMode and AndroidConfiguration.UI_MODE_NIGHT_MASK
						}
						assertTrue("A measured display refresh rate is required", refreshHz > 0f)
						val prefix = "motion=${motion.storedValue} requested_night=$night actual_night=$actualNight refresh_hz=$refreshHz"
						val budgetNs = (1_000_000_000.0 / refreshHz).toLong()
						repeat(3) { repeatIndex ->
							fun sample(name: String, lastId: Int, block: () -> Unit) {
								measureNavigationFrames(scenario, window, budgetNs,
									"$prefix scenario=$name repeat=${repeatIndex + 1}", block)
								settled(lastId)
							}
							sample("adjacent_roundtrip", R.id.nav_favorites) {
								select(R.id.nav_local); SystemClock.sleep(500)
								select(R.id.nav_favorites); SystemClock.sleep(500)
							}
							sample("nonadjacent_roundtrip", R.id.nav_favorites) {
								select(R.id.nav_discovery_hub); SystemClock.sleep(500)
								select(R.id.nav_favorites); SystemClock.sleep(500)
							}
							sample("rapid_redirect", R.id.nav_favorites) {
								select(R.id.nav_local); SystemClock.sleep(48)
								select(R.id.nav_discovery_hub); SystemClock.sleep(48)
								select(R.id.nav_favorites); SystemClock.sleep(500)
							}
							val from = compose.onNodeWithContentDescription(app.getString(NavItem.FAVORITES.navTitle))
								.fetchSemanticsNode().boundsInWindow.center
							val to = compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle))
								.fetchSemanticsNode().boundsInWindow.center
							sample("drag_reverse_release", R.id.nav_local) {
								val down = SystemClock.uptimeMillis()
								fun send(action: Int, fraction: Float) = scenario.onActivity { activity ->
									val bar = checkNotNull(activity.bottomNav)
									val origin = IntArray(2).also { bar.getLocationInWindow(it) }
									val point = from + (to - from) * fraction
									val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
										point.x - origin[0], point.y - origin[1], 0)
									try { assertTrue(bar.dispatchTouchEvent(event)) } finally { event.recycle() }
								}
								var released = false
								try {
									send(MotionEvent.ACTION_DOWN, 0f)
									for (fraction in listOf(0.2f, 0.35f, 0.5f, 0.65f, 0.8f, 0.65f, 0.5f, 0.35f, 0.5f, 0.65f, 0.8f, 1f)) {
										SystemClock.sleep(16)
										send(MotionEvent.ACTION_MOVE, fraction)
									}
									send(MotionEvent.ACTION_UP, 1f)
									released = true
									SystemClock.sleep(500)
								} finally {
									if (!released) send(MotionEvent.ACTION_CANCEL, 0f)
								}
							}
							// Return outside the measured drag window.
							select(R.id.nav_favorites)
							SystemClock.sleep(500)
							settled(R.id.nav_favorites)
						}
					}
				}
			}
		} finally {
			try {
				instrumentation.restoreDefaultNightMode(previousNight)
			} finally {
				if (previousScale == "null" || previousScale.isBlank()) shell("settings delete global animator_duration_scale")
				else shell("settings put global animator_duration_scale $previousScale")
			}
		}
	}

	/** Compare the same warmed pages and display budget. Diagnostic evidence, not a universal FPS gate. */
	@Test fun screenTransitionFrameTimingEvidence() = withFractionalTabPreview {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
		val prefs = NavigationTransitionPreferences(app)
		prefs.reset()
		PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(AppSettings.KEY_NAV_LEGACY, false).commit()
		launch().use { scenario ->
			fun select(id: Int) = scenario.onActivity {
				checkNotNull(it.bottomNav as? FloatingBottomNavigationView).selectFromUser(id)
			}
			select(R.id.nav_local)
			assertLocalContentReady(scenario)
			select(R.id.nav_favorites)
			SystemClock.sleep(500)
			compose.waitForIdle()
			lateinit var window: Window
			var refreshHz = 0f
			scenario.onActivity {
				window = it.window
				refreshHz = window.decorView.display?.refreshRate ?: 0f
			}
			assertTrue(refreshHz > 0f)
			val budgetNs = (1_000_000_000.0 / refreshHz).toLong()
			repeat(2) { repeatIndex ->
				for (effect in ScreenTransition.entries) {
					prefs.setTransition(effect)
					compose.waitForIdle()
					measureNavigationFrames(scenario, window, budgetNs,
						"screen_transition=${effect.storedValue} scenario=warm_roundtrip refresh_hz=$refreshHz repeat=${repeatIndex + 1}") {
						select(R.id.nav_local)
						SystemClock.sleep(500)
						select(R.id.nav_favorites)
						SystemClock.sleep(500)
					}
					compose.waitForIdle()
					scenario.onActivity { activity ->
						val active = activity.supportFragmentManager.fragments.single { it.id == R.id.container && it.isAdded && !it.isHidden }
						assertTrue(active is FavouritesContainerFragment)
						assertEquals(Lifecycle.State.RESUMED, active.lifecycle.currentState)
						assertEquals(View.VISIBLE, active.requireView().visibility)
						assertEquals(0f, active.requireView().rotationY, 0.01f)
						assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
					}
				}
			}
		}
	}

	private data class NavigationFrameSample(val totalNs: Long, val deadlineNs: Long, val firstDraw: Boolean, val phases: List<Long>)

	private fun measureNavigationFrames(
		scenario: ActivityScenario<MainActivity>, window: Window, budgetNs: Long, label: String, block: () -> Unit,
	) {
		val worker = HandlerThread("NavigationFrameMetrics").apply { start() }
		val samples = java.util.Collections.synchronizedList(mutableListOf<NavigationFrameSample>())
		val dropped = AtomicInteger()
		val phaseIds = listOf(
			"unknown" to FrameMetrics.UNKNOWN_DELAY_DURATION,
			"input" to FrameMetrics.INPUT_HANDLING_DURATION,
			"animation" to FrameMetrics.ANIMATION_DURATION,
			"layout" to FrameMetrics.LAYOUT_MEASURE_DURATION,
			"draw" to FrameMetrics.DRAW_DURATION,
			"sync" to FrameMetrics.SYNC_DURATION,
			"command" to FrameMetrics.COMMAND_ISSUE_DURATION,
			"swap" to FrameMetrics.SWAP_BUFFERS_DURATION,
		) + if (Build.VERSION.SDK_INT >= 31) listOf("gpu" to FrameMetrics.GPU_DURATION) else emptyList()
		val listener = Window.OnFrameMetricsAvailableListener { _, metrics, count ->
			val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
			val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else budgetNs
			dropped.addAndGet(count.coerceAtLeast(0))
			if (total >= 0) samples.add(NavigationFrameSample(total, deadline.takeIf { it > 0 } ?: budgetNs,
				metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L, phaseIds.map { metrics.getMetric(it.second) }))
		}
		var registered = false
		try {
			scenario.onActivity {
				window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper))
				registered = true
			}
			block()
			// Allow queued reports to arrive; no screenshots or forced redraws.
			SystemClock.sleep(100)
		} finally {
			try {
				if (registered) scenario.onActivity { window.removeOnFrameMetricsAvailableListener(listener) }
			} finally {
				worker.quitSafely()
				worker.join(5000)
			}
		}
		assertFalse("FrameMetrics worker must terminate", worker.isAlive)
		val all = synchronized(samples) { samples.toList() }
		val measured = all.filterNot { it.firstDraw }
		assertTrue("No usable frames: $label", measured.isNotEmpty())
		val totals = measured.map { it.totalNs }.sorted()
		fun percentile(p: Double) = totals[((totals.size - 1) * p).toInt()]
		val missed = measured.count { it.totalNs > it.deadlineNs }
		Log.i("MiyorareNavPerf", "$label frames=${measured.size} first_draw=${all.size - measured.size} " +
			"dropped=${dropped.get()} missed=$missed p50_ns=${percentile(0.50)} p95_ns=${percentile(0.95)} " +
			"max_ns=${totals.last()} budget_ns=$budgetNs")
		// Phases can overlap; do not sum their percentiles or equate GPU time with total duration.
		Log.i("MiyorareNavPhase", "$label " + phaseIds.mapIndexed { i, phase ->
			val values = measured.map { it.phases[i] }.filter { it >= 0 }.sorted()
			val p95 = if (values.isEmpty()) -1L else values[((values.size - 1) * 0.95).toInt()]
			"${phase.first}_p95_ns=$p95 ${phase.first}_count=${values.size}"
		}.joinToString(" "))
		// Raw pairs support post-run reanalysis without retaining screenshot or user data.
		measured.chunked(60).forEachIndexed { index, chunk ->
			Log.i("MiyorareNavPerf", "$label chunk=$index total_deadline_ns=" +
				chunk.joinToString(",") { "${it.totalNs}:${it.deadlineNs}" })
		}
	}

	@Test fun reducedMotionDragCancelAndPreferencePersistence() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
			instrumentation.uiAutomation.executeShellCommand(command),
		).bufferedReader().use { it.readText().trim() }
		val previousScale = shell("settings get global animator_duration_scale")
		try {
			shell("settings put global animator_duration_scale 0")
			assertEquals(0f, android.provider.Settings.Global.getFloat(app.contentResolver,
				android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f), 0.01f)
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
			PreferenceManager.getDefaultSharedPreferences(app).edit()
				.putBoolean(AppSettings.KEY_NAV_LEGACY, false).commit()
			for (motion in NavigationMotion.entries) {
				val prefs = NavigationTransitionPreferences(app)
				prefs.setMotion(motion)
				launch().use { scenario ->
					compose.waitForIdle()
					scenario.onActivity { activity ->
						checkNotNull(activity.bottomNav as? FloatingBottomNavigationView).selectFromUser(R.id.nav_favorites)
					}
					compose.waitForIdle()
					val from = compose.onNodeWithContentDescription(app.getString(NavItem.FAVORITES.navTitle))
						.fetchSemanticsNode().boundsInWindow.center
					val to = compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle))
						.fetchSemanticsNode().boundsInWindow.center
					val down = SystemClock.uptimeMillis()
					fun send(action: Int, point: Offset, elapsed: Long) = scenario.onActivity { activity ->
						val bar = checkNotNull(activity.bottomNav)
						val origin = IntArray(2).also { bar.getLocationInWindow(it) }
						val event = MotionEvent.obtain(down, down + elapsed, action, point.x - origin[0], point.y - origin[1], 0)
						try { bar.dispatchTouchEvent(event) } finally { event.recycle() }
					}
					send(MotionEvent.ACTION_DOWN, from, 0)
					try {
						send(MotionEvent.ACTION_MOVE, to, 32)
						scenario.onActivity { activity ->
							val target = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
							assertTrue(target.isHidden)
							assertEquals(Lifecycle.State.STARTED, target.lifecycle.currentState)
							assertEquals(View.VISIBLE, target.requireView().visibility)
							assertEquals(0f, target.requireView().translationX, 0.01f)
							assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
						}
					} finally { send(MotionEvent.ACTION_CANCEL, to, 64) }
					scenario.onActivity { activity ->
						val fm = activity.supportFragmentManager
						assertEquals(View.GONE, fm.fragments.filterIsInstance<LocalListFragment>().single().requireView().visibility)
						assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
						checkNotNull(activity.bottomNav as? FloatingBottomNavigationView).selectFromUser(R.id.nav_local)
					}
					assertLocalContentReady(scenario)
					scenario.recreate()
					compose.waitForIdle()
					scenario.onActivity { activity ->
						assertEquals(R.id.nav_local, activity.bottomNav!!.selectedItemId)
						val local = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
						assertFalse(local.isHidden)
						assertEquals(Lifecycle.State.RESUMED, local.lifecycle.currentState)
						assertEquals(0f, local.requireView().translationX, 0.01f)
					}
					assertEquals(motion, NavigationTransitionPreferences(app).motion)
					assertEquals(ScreenTransition.DIRECTIONAL_SLIDE, prefs.transition)
				}
			}
		} finally {
			if (previousScale == "null" || previousScale.isBlank()) shell("settings delete global animator_duration_scale")
			else shell("settings put global animator_duration_scale $previousScale")
		}
	}

	/** Counterbalanced same-window control for the saturated emulator measurements; not an Amain2 baseline. */
	@Test fun adjacentFrameTimingAnimationScaleControl() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
			instrumentation.uiAutomation.executeShellCommand(command),
		).bufferedReader().use { it.readText().trim() }
		val previousScale = shell("settings get global animator_duration_scale")
		val previousNight = androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode()
		try {
			instrumentation.runOnMainSync { androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES) }
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
			PreferenceManager.getDefaultSharedPreferences(app).edit()
				.putBoolean(AppSettings.KEY_NAV_LEGACY, false).putBoolean(AppSettings.KEY_NAV_LABELS, true).commit()
			for (motion in NavigationMotion.entries) {
				NavigationTransitionPreferences(app).setMotion(motion)
				shell("settings put global animator_duration_scale 1")
				launch().use { scenario ->
					fun select(id: Int) = scenario.onActivity {
						checkNotNull(it.bottomNav as? FloatingBottomNavigationView).selectFromUser(id)
					}
					select(R.id.nav_local)
					assertLocalContentReady(scenario)
					select(R.id.nav_favorites)
					SystemClock.sleep(600)
					compose.waitForIdle()
					lateinit var window: Window
					var hz = 0f
					var night = 0
					scenario.onActivity {
						window = it.window
						hz = window.decorView.display?.refreshRate ?: 0f
						night = it.resources.configuration.uiMode and AndroidConfiguration.UI_MODE_NIGHT_MASK
					}
					assertTrue(hz > 0f)
					val budget = (1_000_000_000.0 / hz).toLong()
					repeat(3) { index ->
						for (scale in if (index % 2 == 0) listOf(1, 0) else listOf(0, 1)) {
							shell("settings put global animator_duration_scale $scale")
							assertEquals(scale.toFloat(), android.provider.Settings.Global.getFloat(app.contentResolver,
								android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, -1f), 0.01f)
							SystemClock.sleep(300)
							compose.waitForIdle()
							measureNavigationFrames(scenario, window, budget,
								"motion=${motion.storedValue} actual_night=$night refresh_hz=$hz scenario=adjacent_scale_control scale=$scale repeat=${index + 1}") {
								// Three identical roundtrips per window provide more frames at scale zero.
								repeat(3) {
									select(R.id.nav_local); SystemClock.sleep(500)
									select(R.id.nav_favorites); SystemClock.sleep(500)
								}
							}
							compose.waitForIdle()
							scenario.onActivity {
								assertEquals(R.id.nav_favorites, it.bottomNav!!.selectedItemId)
								val active = it.supportFragmentManager.fragments.filter { f -> f.id == R.id.container && f.isAdded && !f.isHidden }
								assertTrue(active.single() is FavouritesContainerFragment)
								assertEquals(Lifecycle.State.RESUMED, active.single().lifecycle.currentState)
							}
						}
					}
				}
			}
		} finally {
			try {
				instrumentation.restoreDefaultNightMode(previousNight)
			} finally {
				if (previousScale == "null" || previousScale.isBlank()) shell("settings delete global animator_duration_scale")
				else shell("settings put global animator_duration_scale $previousScale")
			}
		}
	}

	private fun findNavigationPreview(view: View): NavigationTransitionPreview? {
		if (view is NavigationTransitionPreview) return view
		if (view is ViewGroup) for (index in 0 until view.childCount) {
			findNavigationPreview(view.getChildAt(index))?.let { return it }
		}
		return null
	}

	@Test fun navigationChoicesStaySelectableInCustomRedAndEmerald() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
		assertTrue(settings.setMiyorareCustomAccent("#FC0000"))
		settings.isMiyorareCustomBackgroundColorSync = false
		val prefs = NavigationTransitionPreferences(app)
		val index = SettingsSearchHelper(app).inflatePreferences(normalModern = true)
		for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
			settings.setMiyorareThemePreset(preset)
			prefs.setMotion(NavigationMotion.REFRACT_GLASS)
			prefs.setTransition(ScreenTransition.CURTAIN_REVEAL)
			ActivityScenario.launch<SettingsActivity>(Intent(app, SettingsActivity::class.java)).use { scenario ->
				var primary = 0
				var ink = 0
				scenario.onActivity { host ->
					host.addContentView(ComposeView(host).apply {
						setContent {
							MiyorareTheme {
								primary = MaterialTheme.colorScheme.primary.toArgb()
								ink = MaterialTheme.colorScheme.onSurface.toArgb()
							}
						}
					}, ViewGroup.LayoutParams(1, 1))
					host.openFragment(NavigationTransitionSettingsFragment::class.java, null, false)
				}
				compose.waitForIdle()
				fun checkChoices(title: Int, labels: List<Int>, current: () -> Int) {
					val search = index.single { it.titleRes == title }.searchText
					fun open() = compose.onNodeWithText(app.getString(title)).performScrollTo().performClick()
					val rows = isSelectable() and hasAnyAncestor(isDialog())
					fun option(id: Int) = compose.onNode(rows and hasText(app.getString(id)))
					open()
					compose.onAllNodes(rows).assertCountEquals(labels.size)
					val active = option(current()).assertIsSelected().assertIsDisplayed()
					val pixels = active.captureToImage().toPixelMap()
					for (color in listOf(primary, ink)) {
						assertTrue("Missing $preset color ${color.toUInt().toString(16)}", (0 until pixels.height).any { y ->
							(0 until pixels.width).any { x -> pixels[x, y].toArgb() == color }
						})
					}
					active.performClick()
					compose.onAllNodes(rows).assertCountEquals(0)
					assertEquals(labels.last(), current())
					for (label in labels) {
						assertTrue(search.contains(app.getString(label)))
						open()
						option(current()).assertIsSelected()
						option(label).performScrollTo().assertIsDisplayed().performClick()
						compose.waitForIdle()
						assertEquals(label, current())
						compose.onNodeWithText(app.getString(label)).assertIsDisplayed()
					}
				}
				checkChoices(R.string.navigation_motion_title, NavigationMotion.entries.map { it.labelRes }) { prefs.motion.labelRes }
				checkChoices(R.string.navigation_screen_transition_title, ScreenTransition.entries.map { it.labelRes }) { prefs.transition.labelRes }
			}
		}
	}

	@Test fun navigationSettingsPreviewLocalGestureAndReset() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
			instrumentation.uiAutomation.executeShellCommand(command),
		).bufferedReader().use { it.readText().trim() }
		val previousScale = shell("settings get global animator_duration_scale")
		val prefs = NavigationTransitionPreferences(app)
		try {
			shell("settings put global animator_duration_scale 1")
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			val raw = PreferenceManager.getDefaultSharedPreferences(app)
			raw.edit().putBoolean(AppSettings.KEY_NAV_LEGACY, false).putBoolean(AppSettings.KEY_NAV_LABELS, true).commit()
			prefs.reset()
			val originalCalls = calls.get()
			ActivityScenario.launch<SettingsActivity>(Intent(app, SettingsActivity::class.java)).use { scenario ->
				scenario.onActivity { it.openFragment(NavigationTransitionSettingsFragment::class.java, null, false) }
				val motionTitle = app.getString(R.string.navigation_motion_title)
				compose.waitUntil(10000) {
					// The outgoing Compose root can detach before the new fragment resumes.
					var pageReady = false
					scenario.onActivity { activity ->
						val page = activity.supportFragmentManager.findFragmentById(R.id.container)
						pageReady = activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
							activity.hasWindowFocus() && page is NavigationTransitionSettingsFragment &&
							page.isResumed && page.view?.isShown == true
					}
					pageReady && compose.onAllNodesWithText(motionTitle)
						.fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
				}
				compose.waitForIdle()
				lateinit var preview: NavigationTransitionPreview
				lateinit var pages: FrameLayout
				lateinit var bar: FloatingBottomNavigationView
				var stack = 0
				scenario.onActivity {
					preview = checkNotNull(findNavigationPreview(it.window.decorView))
					pages = preview.getChildAt(0) as FrameLayout
					bar = preview.getChildAt(1) as FloatingBottomNavigationView
					stack = it.supportFragmentManager.backStackEntryCount
					assertEquals(3, pages.childCount)
				}
				fun settled(id: Int, page: Int) {
					compose.waitUntil(10000) {
						var ready = false
						scenario.onActivity {
							ready = bar.selectedItemId == id && (0 until pages.childCount).all { index ->
								val v = pages.getChildAt(index)
								kotlin.math.abs(v.translationX) < 0.1f && kotlin.math.abs(v.translationY) < 0.1f &&
									kotlin.math.abs(v.rotationY) < 0.1f && kotlin.math.abs(v.scaleX - 1f) < 0.01f &&
									kotlin.math.abs(v.scaleY - 1f) < 0.01f && kotlin.math.abs(v.alpha - 1f) < 0.01f &&
									v.clipBounds == null && (v.visibility == View.VISIBLE) == (index == page)
							}
						}
						ready
					}
					scenario.onActivity {
						assertTrue(it.supportFragmentManager.findFragmentById(R.id.container) is NavigationTransitionSettingsFragment)
						assertEquals(stack, it.supportFragmentManager.backStackEntryCount)
					}
				}
				for ((motion, option) in listOf(NavigationMotion.ELASTIC_GLIDE to R.string.navigation_motion_elastic,
					NavigationMotion.FLUID_LENS to R.string.navigation_motion_fluid,
					NavigationMotion.REFRACT_GLASS to R.string.navigation_motion_refract,
					NavigationMotion.CLASSIC_GLIDE to R.string.navigation_motion_classic)) {
					compose.onNodeWithText(motionTitle).performScrollTo().performClick()
					compose.onNode(isSelectable() and hasText(app.getString(option))).performScrollTo().performClick()
					compose.waitUntil(5000) { prefs.motion == motion }
					assertEquals(ScreenTransition.DIRECTIONAL_SLIDE, prefs.transition)
					// Use the actual preview bar's selection callback; no app route.
					scenario.onActivity { bar.selectFromUser(R.id.nav_discovery_hub) }
					settled(R.id.nav_discovery_hub, 1)
					scenario.onActivity { bar.selectFromUser(R.id.nav_favorites) }
					settled(R.id.nav_favorites, 0)
				}
				// Direct gesture dispatch to the real nested preview bar, not the main runtime bar.
				compose.onNodeWithText(app.getString(R.string.navigation_transition_preview)).performScrollTo()
				compose.waitForIdle()
				val from = compose.onNodeWithContentDescription(app.getString(NavItem.FAVORITES.navTitle)).fetchSemanticsNode().boundsInWindow.center
				val to = compose.onNodeWithContentDescription(app.getString(NavItem.DISCOVERY_HUB.navTitle)).fetchSemanticsNode().boundsInWindow.center
				for (scale in listOf(1, 0)) {
					shell("settings put global animator_duration_scale $scale")
					assertEquals(scale.toFloat(), android.provider.Settings.Global.getFloat(app.contentResolver,
						android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, -1f), 0.01f)
					val down = SystemClock.uptimeMillis()
					fun send(action: Int, fraction: Float, elapsed: Long) = scenario.onActivity {
						val origin = IntArray(2).also { bar.getLocationInWindow(it) }
						val pt = from + (to - from) * fraction
						val ev = MotionEvent.obtain(down, down + elapsed, action, pt.x - origin[0], pt.y - origin[1], 0)
						try { bar.dispatchTouchEvent(ev) } finally { ev.recycle() }
					}
					send(MotionEvent.ACTION_DOWN, 0f, 0)
					try {
						send(MotionEvent.ACTION_MOVE, if (scale == 1) 0.5f else 1f, 32)
						scenario.onActivity {
							assertEquals(R.id.nav_favorites, bar.selectedItemId)
							val incoming = pages.getChildAt(1)
							assertEquals(View.VISIBLE, incoming.visibility)
							val sign = if (to.x > from.x) 1f else -1f
							assertEquals(if (scale == 1) sign * pages.width * 0.5f else 0f, incoming.translationX, 2f)
						}
						// Continue the same captured stream above the entire preview navbar.
						scenario.onActivity {
							val origin = IntArray(2).also { bar.getLocationInWindow(it) }
							val point = from + (to - from) * (if (scale == 1) 0.5f else 1f)
							val ev = MotionEvent.obtain(down, down + 48, MotionEvent.ACTION_MOVE, point.x - origin[0], -bar.height.toFloat(), 0)
							try { assertTrue(bar.dispatchTouchEvent(ev)) } finally { ev.recycle() }
							assertEquals(R.id.nav_favorites, bar.selectedItemId)
							val incoming = pages.getChildAt(1)
							assertEquals(View.VISIBLE, incoming.visibility)
							val sign = if (to.x > from.x) 1f else -1f
							assertEquals(if (scale == 1) sign * pages.width * 0.5f else 0f, incoming.translationX, 2f)
						}
					} finally { send(MotionEvent.ACTION_CANCEL, 1f, 64) }
					settled(R.id.nav_favorites, 0)
				}
				// Exercise every additional option through the actual settings menu.
				// Both enabled and reduced-motion paths must settle the isolated demo.
				shell("settings put global animator_duration_scale 1")
				for ((effect, option) in listOf(
					ScreenTransition.FLIP_3D to R.string.navigation_transition_flip_3d,
					ScreenTransition.CUBE_3D to R.string.navigation_transition_cube_3d,
					ScreenTransition.CROSSFADE to R.string.navigation_transition_crossfade,
					ScreenTransition.ZOOM to R.string.navigation_transition_zoom,
					ScreenTransition.CARD_STACK to R.string.navigation_transition_card_stack,
					ScreenTransition.VERTICAL_SLIDE to R.string.navigation_transition_vertical_slide,
					ScreenTransition.CURTAIN_REVEAL to R.string.navigation_transition_curtain_reveal,
				)) {
					compose.onNodeWithText(app.getString(R.string.navigation_screen_transition_title)).performScrollTo().performClick()
					compose.onNode(isSelectable() and hasText(app.getString(option))).performScrollTo().performClick()
					compose.waitUntil(5000) { prefs.transition == effect }
					compose.onNodeWithText(app.getString(R.string.navigation_transition_preview)).performScrollTo()
					compose.waitForIdle()
					scenario.onActivity {
						preview = checkNotNull(findNavigationPreview(it.window.decorView))
						pages = preview.getChildAt(0) as FrameLayout
						bar = preview.getChildAt(1) as FloatingBottomNavigationView
						bar.selectFromUser(R.id.nav_discovery_hub)
					}
					settled(R.id.nav_discovery_hub, 1)
					scenario.onActivity { bar.selectFromUser(R.id.nav_favorites) }
					settled(R.id.nav_favorites, 0)
					shell("settings put global animator_duration_scale 0")
					scenario.onActivity { bar.selectFromUser(R.id.nav_discovery_hub) }
					settled(R.id.nav_discovery_hub, 1)
					scenario.onActivity { bar.selectFromUser(R.id.nav_favorites) }
					settled(R.id.nav_favorites, 0)
					shell("settings put global animator_duration_scale 1")
				}
				prefs.setMotion(NavigationMotion.FLUID_LENS)
				compose.waitForIdle()
				compose.onNodeWithText(app.getString(R.string.navigation_transition_reset)).performScrollTo().performClick()
				compose.waitUntil(5000) { prefs.motion == NavigationMotion.CLASSIC_GLIDE }
				assertEquals(ScreenTransition.DIRECTIONAL_SLIDE, prefs.transition)
				assertFalse(raw.getBoolean(AppSettings.KEY_NAV_LEGACY, true))
				assertTrue(raw.getBoolean(AppSettings.KEY_NAV_LABELS, false))
				assertEquals(originalCalls, calls.get())
			}
		} finally {
			if (previousScale == "null" || previousScale.isBlank()) shell("settings delete global animator_duration_scale")
			else shell("settings put global animator_duration_scale $previousScale")
		}
	}

	@Test fun motionPreferenceChangeCancelsOwnedDragAndRejectsStaleRelease() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
			instrumentation.uiAutomation.executeShellCommand(command),
		).bufferedReader().use { it.readText().trim() }
		val previousScale = shell("settings get global animator_duration_scale")
		val prefs = NavigationTransitionPreferences(app)
		try {
			shell("settings put global animator_duration_scale 1")
			assertEquals(1f, android.provider.Settings.Global.getFloat(app.contentResolver,
				android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f), 0.01f)
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
			PreferenceManager.getDefaultSharedPreferences(app).edit()
				.putBoolean(AppSettings.KEY_NAV_LEGACY, false).putBoolean(AppSettings.KEY_NAV_LABELS, true).commit()
			prefs.setMotion(NavigationMotion.CLASSIC_GLIDE)
			launch().use { scenario ->
				compose.waitForIdle()
				fun select(id: Int) = scenario.onActivity {
					checkNotNull(it.bottomNav as? FloatingBottomNavigationView).selectFromUser(id)
				}
				select(R.id.nav_local)
				assertLocalContentReady(scenario)
				select(R.id.nav_favorites)
				compose.waitForIdle()
				lateinit var originalLocal: LocalListFragment
				lateinit var originalFavorites: FavouritesContainerFragment
				scenario.onActivity {
					originalLocal = it.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
					originalFavorites = it.supportFragmentManager.fragments.filterIsInstance<FavouritesContainerFragment>().single()
				}
				fun settled(id: Int) {
					compose.waitUntil(10000) {
						var ready = false
						scenario.onActivity { activity ->
							val fm = activity.supportFragmentManager
							val active = fm.fragments.filter { it.id == R.id.container && it.isAdded && !it.isHidden }
							ready = activity.bottomNav!!.selectedItemId == id &&
								active.singleOrNull() === (if (id == R.id.nav_local) originalLocal else originalFavorites) &&
								active.singleOrNull()?.lifecycle?.currentState == Lifecycle.State.RESUMED &&
								listOf(originalLocal, originalFavorites).all { fragment ->
									val selected = fragment === active.singleOrNull()
									val view = fragment.requireView()
									kotlin.math.abs(view.translationX) < 0.1f &&
										view.visibility == (if (selected) View.VISIBLE else View.GONE)
								} && fm.backStackEntryCount == 0
						}
						ready
					}
				}
				settled(R.id.nav_favorites)
				for (next in listOf(NavigationMotion.ELASTIC_GLIDE, NavigationMotion.FLUID_LENS, NavigationMotion.CLASSIC_GLIDE)) {
					val from = compose.onNodeWithContentDescription(app.getString(NavItem.FAVORITES.navTitle))
						.fetchSemanticsNode().boundsInWindow.center
					val to = compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle))
						.fetchSemanticsNode().boundsInWindow.center
					fun send(down: Long, action: Int, fraction: Float, elapsed: Long) = scenario.onActivity { activity ->
						val bar = checkNotNull(activity.bottomNav)
						val origin = IntArray(2).also { bar.getLocationInWindow(it) }
						val point = from + (to - from) * fraction
						val event = MotionEvent.obtain(down, down + elapsed, action, point.x - origin[0], point.y - origin[1], 0)
						try { bar.dispatchTouchEvent(event) } finally { event.recycle() }
					}
					val oldDown = SystemClock.uptimeMillis()
					send(oldDown, MotionEvent.ACTION_DOWN, 0f, 0)
					try {
						send(oldDown, MotionEvent.ACTION_MOVE, 0.65f, 32)
						scenario.onActivity {
							assertTrue(originalLocal.isHidden)
							assertEquals(Lifecycle.State.STARTED, originalLocal.lifecycle.currentState)
							assertEquals(View.VISIBLE, originalLocal.requireView().visibility)
							assertTrue(kotlin.math.abs(originalLocal.requireView().translationX) > 1f)
							assertEquals(R.id.nav_favorites, it.bottomNav!!.selectedItemId)
							prefs.setMotion(next)
						}
						// Wait for the production preference observer to restore the committed view.
						settled(R.id.nav_favorites)
						assertEquals(next, prefs.motion)
						send(oldDown, MotionEvent.ACTION_MOVE, 1f, 64)
						send(oldDown, MotionEvent.ACTION_UP, 1f, 96)
					} finally {
						send(oldDown, MotionEvent.ACTION_CANCEL, 1f, 128)
					}
					compose.waitForIdle()
					settled(R.id.nav_favorites)
					// Fresh input must still be able to commit after the stale stream is discarded.
					val newDown = SystemClock.uptimeMillis()
					send(newDown, MotionEvent.ACTION_DOWN, 0f, 0)
					try {
						send(newDown, MotionEvent.ACTION_MOVE, 0.75f, 32)
						scenario.onActivity {
							assertTrue(originalLocal.isHidden)
							assertEquals(View.VISIBLE, originalLocal.requireView().visibility)
							assertEquals(R.id.nav_favorites, it.bottomNav!!.selectedItemId)
						}
						send(newDown, MotionEvent.ACTION_UP, 1f, 64)
					} finally {
						send(newDown, MotionEvent.ACTION_CANCEL, 1f, 96)
					}
					settled(R.id.nav_local)
					assertLocalContentReady(scenario)
					assertEquals(ScreenTransition.DIRECTIONAL_SLIDE, prefs.transition)
					select(R.id.nav_favorites)
					settled(R.id.nav_favorites)
				}
			}
		} finally {
			if (previousScale == "null" || previousScale.isBlank()) shell("settings delete global animator_duration_scale")
			else shell("settings put global animator_duration_scale $previousScale")
		}
	}

	@Test fun pausedOwnedDragRetainsLocalQueryAndHubScroll() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
			instrumentation.uiAutomation.executeShellCommand(command),
		).bufferedReader().use { it.readText().trim() }
		val previousScale = shell("settings get global animator_duration_scale")
		val prefs = NavigationTransitionPreferences(app)
		val query = "Retained navigation fixture"
		try {
			shell("settings put global animator_duration_scale 1")
			assertEquals(1f, android.provider.Settings.Global.getFloat(app.contentResolver,
				android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f), 0.01f)
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
			assertTrue(PreferenceManager.getDefaultSharedPreferences(app).edit()
				.putBoolean(AppSettings.KEY_NAV_LEGACY, false)
				.putBoolean(AppSettings.KEY_NAV_LABELS, true).commit())
			prefs.setMotion(NavigationMotion.FLUID_LENS)
			launch().use { scenario ->
				showHub(scenario)
				compose.onNodeWithTag("catalog_home_list").performScrollToNode(hasTestTag("catalog_section_NOVEL_TOP_RATED"))
				compose.onNodeWithTag("catalog_section_NOVEL_TOP_RATED").assertIsDisplayed()
				val providerCalls = calls.get()
				lateinit var hub: DiscoveryHubFragment
				lateinit var local: LocalListFragment
				lateinit var hubRoot: View
				lateinit var localRoot: View
				scenario.onActivity { activity ->
					hub = activity.supportFragmentManager.fragments.filterIsInstance<DiscoveryHubFragment>().single()
					hubRoot = hub.requireView()
					checkNotNull(activity.bottomNav as? FloatingBottomNavigationView).selectFromUser(R.id.nav_local)
				}
				assertLocalContentReady(scenario)
				scenario.onActivity { activity ->
					local = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
					localRoot = local.requireView()
					local.localContentModel().setLocalQuery(query)
				}
				assertLocalContentReady(scenario, query)
				fun settled(id: Int) {
					val expected = if (id == R.id.nav_local) local else hub
					compose.waitUntil(10000) {
						var ready = false
						scenario.onActivity { activity ->
							val fm = activity.supportFragmentManager
							val active = fm.fragments.filter { it.id == R.id.container && it.isAdded && !it.isHidden }
							ready = activity.bottomNav!!.selectedItemId == id &&
								active.singleOrNull() === expected &&
								expected.lifecycle.currentState == Lifecycle.State.RESUMED &&
								fm.backStackEntryCount == 0 &&
								listOf(local, hub).all { fragment ->
									val v = fragment.view
									v != null && kotlin.math.abs(v.translationX) < 0.1f &&
										v.visibility == (if (fragment === expected) View.VISIBLE else View.GONE)
								}
						}
						ready
					}
					scenario.onActivity {
						assertSame(localRoot, local.requireView())
						assertSame(hubRoot, hub.requireView())
						assertEquals(NavigationMotion.FLUID_LENS, prefs.motion)
					}
				}
				settled(R.id.nav_local)
				val from = compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle))
					.fetchSemanticsNode().boundsInWindow.center
				val to = compose.onNodeWithContentDescription(app.getString(NavItem.DISCOVERY_HUB.navTitle))
					.fetchSemanticsNode().boundsInWindow.center
				val down = SystemClock.uptimeMillis()
				fun send(action: Int, fraction: Float, elapsed: Long) = scenario.onActivity { activity ->
					val bar = checkNotNull(activity.bottomNav)
					val origin = IntArray(2).also { bar.getLocationInWindow(it) }
					val pt = from + (to - from) * fraction
					val ev = MotionEvent.obtain(down, down + elapsed, action, pt.x - origin[0], pt.y - origin[1], 0)
					try { bar.dispatchTouchEvent(ev) } finally { ev.recycle() }
				}
				send(MotionEvent.ACTION_DOWN, 0f, 0)
				try {
					send(MotionEvent.ACTION_MOVE, 0.65f, 32)
					scenario.onActivity {
						assertEquals(R.id.nav_local, it.bottomNav!!.selectedItemId)
						assertEquals(Lifecycle.State.RESUMED, local.lifecycle.currentState)
						assertTrue(hub.isHidden)
						assertEquals(Lifecycle.State.STARTED, hub.lifecycle.currentState)
						assertEquals(View.VISIBLE, hubRoot.visibility)
						assertTrue(kotlin.math.abs(hubRoot.translationX) > 1f)
					}
					// Exercise MainActivity.onPause, not a direct call to the cancellation helper.
					scenario.moveToState(Lifecycle.State.STARTED)
					scenario.moveToState(Lifecycle.State.RESUMED)
					settled(R.id.nav_local)
					send(MotionEvent.ACTION_UP, 1f, SystemClock.uptimeMillis() - down)
					settled(R.id.nav_local)
					assertLocalContentReady(scenario, query)
				} finally {
					send(MotionEvent.ACTION_CANCEL, 1f, SystemClock.uptimeMillis() - down)
				}
				// Fresh touch after interruption must navigate through the actual renderer.
				compose.onNodeWithContentDescription(app.getString(NavItem.DISCOVERY_HUB.navTitle))
					.performTouchInput { click() }
				settled(R.id.nav_discovery_hub)
				compose.onNodeWithTag("catalog_section_NOVEL_TOP_RATED").assertIsDisplayed()
				assertEquals(providerCalls, calls.get())
				compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle))
					.performTouchInput { click() }
				settled(R.id.nav_local)
				assertLocalContentReady(scenario, query)
			}
		} finally {
			if (previousScale == "null" || previousScale.isBlank()) shell("settings delete global animator_duration_scale")
			else shell("settings put global animator_duration_scale $previousScale")
		}
	}

	private fun captureNavigationGesture(motion: NavigationMotion, night: Int) {
		launch().use { scenario ->
			compose.waitForIdle()
			var actualNight = 0
			scenario.onActivity { actualNight = it.resources.configuration.uiMode and AndroidConfiguration.UI_MODE_NIGHT_MASK }
			val prefix = "${motion.name.lowercase()}-requested-$night-actual-$actualNight"
			fun capture(stage: String) {
				compose.waitForIdle()
				writeNavigationCapture("$prefix-$stage")
			}
			val from = compose.onNodeWithContentDescription(app.getString(NavItem.FAVORITES.navTitle))
				.fetchSemanticsNode().boundsInWindow.center
			val to = compose.onNodeWithContentDescription(app.getString(NavItem.LOCAL.navTitle))
				.fetchSemanticsNode().boundsInWindow.center
			val direction = if (to.x > from.x) 1f else -1f
			var down = 0L
			fun point(fraction: Float) = Offset(from.x + (to.x - from.x) * fraction, from.y)
			fun send(action: Int, fraction: Float, elapsed: Long) = scenario.onActivity { activity ->
				val bar = checkNotNull(activity.bottomNav)
				val origin = IntArray(2).also { bar.getLocationInWindow(it) }
				val position = point(fraction)
				val event = MotionEvent.obtain(down, down + elapsed, action,
					position.x - origin[0], position.y - origin[1], 0)
				try {
					val handled = bar.dispatchTouchEvent(event)
					if (action != MotionEvent.ACTION_CANCEL) assertTrue(handled)
				} finally { event.recycle() }
			}
			fun assertProgress(fraction: Float) = scenario.onActivity { activity ->
				val fragments = activity.supportFragmentManager.fragments
				val current = fragments.filterIsInstance<FavouritesContainerFragment>().single()
				val target = fragments.filterIsInstance<LocalListFragment>().single()
				val source = current.requireView()
				val incoming = target.requireView()
				val width = (source.parent as View).width.toFloat()
				assertTrue(width > 0f)
				assertEquals(-direction * width * fraction, source.translationX, 2f)
				assertEquals(direction * width * (1f - fraction), incoming.translationX, 2f)
				assertEquals(View.VISIBLE, source.visibility)
				assertEquals(View.VISIBLE, incoming.visibility)
				assertEquals(Lifecycle.State.RESUMED, current.lifecycle.currentState)
				assertEquals(Lifecycle.State.STARTED, target.lifecycle.currentState)
				assertTrue(target.isHidden)
				assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
			}
			scenario.onActivity { activity ->
				assertFalse((activity.bottomNav as FloatingBottomNavigationView).isRefractionActive)
			}
			capture("idle")
			down = SystemClock.uptimeMillis()
			var released = false
			try {
				// Capture the drag before waiting for screenshots. Holding DOWN on Favorites
				// until a screenshot finishes could invoke its existing Private long-click.
				send(MotionEvent.ACTION_DOWN, 0f, 0)
				send(MotionEvent.ACTION_MOVE, 0.35f, 32)
				scenario.onActivity { activity ->
					val bar = activity.bottomNav as FloatingBottomNavigationView
					assertEquals(motion == NavigationMotion.REFRACT_GLASS && android.os.Build.VERSION.SDK_INT >= 33 && bar.isHardwareAccelerated,
						bar.isRefractionActive)
				}
				capture("drag-35")
				assertProgress(0.35f)
				assertLocalContentReady(scenario)
				capture("paused-35")
				assertProgress(0.35f)
				send(MotionEvent.ACTION_MOVE, 0.65f, 64)
				capture("drag-65")
				assertProgress(0.65f)
				send(MotionEvent.ACTION_MOVE, 0.35f, 96)
				capture("reverse-35")
				assertProgress(0.35f)
				send(MotionEvent.ACTION_MOVE, 0.75f, 128)
				send(MotionEvent.ACTION_UP, 0.75f, 160)
				released = true
				compose.waitUntil(5000) {
					var settled = false
					scenario.onActivity { activity ->
						val fragments = activity.supportFragmentManager.fragments
						val current = fragments.filterIsInstance<FavouritesContainerFragment>().single()
						val target = fragments.filterIsInstance<LocalListFragment>().single()
						settled = activity.bottomNav!!.selectedItemId == R.id.nav_local &&
							current.isHidden && current.requireView().visibility == View.GONE &&
							target.lifecycle.currentState == Lifecycle.State.RESUMED &&
							target.requireView().visibility == View.VISIBLE &&
							kotlin.math.abs(current.requireView().translationX) < 0.01f &&
							kotlin.math.abs(target.requireView().translationX) < 0.01f
					}
					settled
				}
				assertLocalContentReady(scenario)
				compose.waitUntil(5000) {
					var inactive = false
					scenario.onActivity { inactive = !(it.bottomNav as FloatingBottomNavigationView).isRefractionActive }
					inactive
				}
				captureSelectedTab(scenario, NavItem.LOCAL, "$prefix-settled")
			} finally {
				if (!released) send(MotionEvent.ACTION_CANCEL, 0f, 192)
			}
		}
	}

	private fun captureSelectedTab(scenario: ActivityScenario<MainActivity>, item: NavItem, name: String) {
		val title = app.getString(item.navTitle)
		compose.onNodeWithContentDescription(title).assertIsSelected().assertTextContains(title)
		// Fragment commit can precede the first frame with the updated Compose label.
		if (Build.VERSION.SDK_INT >= 29) {
			val frame = CountDownLatch(1)
			scenario.onActivity { activity ->
				val bar = checkNotNull(activity.bottomNav)
				if (bar.isHardwareAccelerated) {
					bar.viewTreeObserver.registerFrameCommitCallback { frame.countDown() }
					bar.postInvalidateOnAnimation()
				} else frame.countDown()
			}
			assertTrue("No committed frame for $name", frame.await(10, TimeUnit.SECONDS))
		}
		writeNavigationCapture(name)
	}

	private fun writeNavigationCapture(
		name: String,
		window: Window? = null,
		verify: ((android.graphics.Bitmap) -> Unit)? = null,
	) {
		if (android.os.Build.VERSION.SDK_INT < 29) return
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		instrumentation.waitForIdleSync()
		// Window capture flushes pending compositor transactions and matches boundsInWindow.
		val bitmap = checkNotNull(if (window != null && Build.VERSION.SDK_INT >= 34) {
			instrumentation.uiAutomation.takeScreenshot(window)
		} else instrumentation.uiAutomation.takeScreenshot())
		try {
			val resolver = app.contentResolver
			val path = "Download/miyorare-navigation-motion/"
			val collection = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
			resolver.delete(collection, "relative_path=? AND _display_name=?", arrayOf(path, "$name.png"))
			val values = android.content.ContentValues().apply {
				put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
				put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/png")
				put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, path)
			}
			val uri = checkNotNull(resolver.insert(collection, values))
			resolver.openOutputStream(uri, "w").use {
				assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, checkNotNull(it)))
			}
			if (verify == null) return
			if (bitmap.config == android.graphics.Bitmap.Config.HARDWARE) {
				val pixels = bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
				try { verify(checkNotNull(pixels)) } finally { pixels?.recycle() }
			} else verify(bitmap)
		} finally {
			bitmap.recycle()
		}
	}

	@Test fun dragIndicatorMovesWithinOneSlotWithoutRepeatedPreview() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			val host = View(app)
			val slop = android.view.ViewConfiguration.get(app).scaledTouchSlop.toFloat().coerceAtLeast(1f)
			val slots = listOf(
				1 to SlotRect(0f, 0f, 10 * slop, 4 * slop),
				2 to SlotRect(10 * slop, 0f, 20 * slop, 4 * slop),
			)
			val previews = mutableListOf<Int?>()
			val drag = NavigationTabDrag(
				host, vertical = false, visibleSlots = { slots }, selectedId = { 1 },
				accent = { android.graphics.Color.RED }, onIndicatorChanged = {},
			)
			drag.preview = { previews.add(it); it != 2 }
			val down = SystemClock.uptimeMillis()
			fun send(action: Int, x: Float, elapsed: Long) {
				val event = MotionEvent.obtain(down, down + elapsed, action, x * slop, 2 * slop, 0)
				try { assertTrue(drag.dispatch(event) { true }) } finally { event.recycle() }
			}
			try {
				send(MotionEvent.ACTION_DOWN, 5f, 0)
				send(MotionEvent.ACTION_MOVE, 7f, 16)
				assertEquals(7 * slop, checkNotNull(drag.indicatorBounds).center.x, 0.01f)
				send(MotionEvent.ACTION_MOVE, 9f, 32)
				assertEquals(9 * slop, checkNotNull(drag.indicatorBounds).center.x, 0.01f)
				assertEquals(listOf(1), previews)
				send(MotionEvent.ACTION_MOVE, 12f, 48)
				assertNull("Rejected preview must not advertise a different tab", drag.indicatorBounds)
			} finally {
				drag.reset()
			}
		}
	}

	@Test fun ownedDragProjectsOutsideStripUntilReleaseOrCancellation() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			val host = View(app)
			val slop = android.view.ViewConfiguration.get(app).scaledTouchSlop.toFloat().coerceAtLeast(1f)
			for (vertical in listOf(false, true)) {
				fun slot(start: Float, end: Float) = if (vertical) SlotRect(0f, start * slop, 4 * slop, end * slop)
					else SlotRect(start * slop, 0f, end * slop, 4 * slop)
				val slots = listOf(1 to slot(0f, 10f), 2 to slot(10f, 20f), 3 to slot(20f, 30f))
				for (motion in NavigationMotion.entries) {
					val previews = mutableListOf<Int?>()
					val commits = mutableListOf<Int>()
					val drag = NavigationTabDrag(host, vertical, { slots }, { 1 }, { android.graphics.Color.RED }, {})
					drag.setMotion(motion)
					drag.preview = { previews.add(it); true }
					drag.commit = { commits.add(it) }
					var down = SystemClock.uptimeMillis()
					fun send(action: Int, axis: Float, cross: Float, elapsed: Long) {
						val x = (if (vertical) cross else axis) * slop
						val y = (if (vertical) axis else cross) * slop
						val event = MotionEvent.obtain(down, down + elapsed, action, x, y, 0)
						try { assertTrue(drag.dispatch(event) { true }) } finally { event.recycle() }
					}
					try {
						// An outside DOWN still cannot start tab navigation.
						send(MotionEvent.ACTION_DOWN, 5f, -3f, 0)
						send(MotionEvent.ACTION_MOVE, 15f, 2f, 16)
						send(MotionEvent.ACTION_UP, 15f, 2f, 32)
						assertTrue(previews.isEmpty() && commits.isEmpty())
						down = SystemClock.uptimeMillis()
						send(MotionEvent.ACTION_DOWN, 5f, 2f, 0)
						send(MotionEvent.ACTION_MOVE, 15f, 2f, 16)
						send(MotionEvent.ACTION_MOVE, 15f, -5f, 32)
						assertEquals(2, previews.last())
						assertNotNull(drag.indicatorBounds)
						send(MotionEvent.ACTION_MOVE, 38f, -5f, 48)
						assertEquals(3, previews.last())
						assertNotNull(drag.indicatorBounds)
						send(MotionEvent.ACTION_MOVE, -8f, 8f, 64)
						assertEquals(1, previews.last())
						send(MotionEvent.ACTION_MOVE, 15f, 2f, 80)
						assertEquals(2, previews.last())
						send(MotionEvent.ACTION_UP, 38f, -5f, 96)
						assertEquals(listOf(3), commits)
						drag.reset()
						down = SystemClock.uptimeMillis()
						send(MotionEvent.ACTION_DOWN, 5f, 2f, 0)
						send(MotionEvent.ACTION_MOVE, 15f, 2f, 16)
						send(MotionEvent.ACTION_MOVE, 38f, -5f, 32)
						send(MotionEvent.ACTION_CANCEL, 38f, -5f, 48)
						assertEquals(listOf(3), commits)
						assertNull(previews.last())
					} finally { drag.reset() }
				}
			}
		}
	}

	@Test fun landscapeRailPreviewsAndCommitsWithModernPreference() {
		assertLandscapeRailDrag(legacy = false)
	}

	@Test fun landscapeRailPreviewsAndCommitsWithLegacyPreference() {
		assertLandscapeRailDrag(legacy = true)
	}

	private fun assertLandscapeRailDrag(legacy: Boolean) {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
		PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(AppSettings.KEY_NAV_LEGACY, legacy).commit()
		launch().use { scenario ->
			scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
			compose.waitUntil(15000) {
				var ready = false
				scenario.onActivity { activity ->
					val rail = activity.findViewById<DragNavigationRailView>(R.id.navRail)
					ready = activity.resources.configuration.orientation == AndroidConfiguration.ORIENTATION_LANDSCAPE &&
						rail?.findViewById<View>(R.id.nav_discovery_hub)?.let { it.isShown && it.height > 0 } == true
				}
				ready
			}
			fun send(action: Int, id: Int, down: Long, elapsed: Long) = scenario.onActivity { activity ->
				val rail = checkNotNull(activity.findViewById<DragNavigationRailView>(R.id.navRail))
				val item = checkNotNull(rail.findViewById<View>(id))
				val visible = Rect()
				assertTrue(item.getLocalVisibleRect(visible))
				val railOrigin = IntArray(2).also { rail.getLocationInWindow(it) }
				val itemOrigin = IntArray(2).also { item.getLocationInWindow(it) }
				val event = MotionEvent.obtain(down, down + elapsed, action,
					itemOrigin[0] - railOrigin[0] + visible.exactCenterX(),
					itemOrigin[1] - railOrigin[1] + visible.exactCenterY(), 0)
				try {
					assertTrue(rail.dispatchTouchEvent(event))
				} finally {
					event.recycle()
				}
			}
			var down = SystemClock.uptimeMillis()
			send(MotionEvent.ACTION_DOWN, R.id.nav_favorites, down, 0)
			send(MotionEvent.ACTION_MOVE, R.id.nav_local, down, 32)
			scenario.onActivity { activity ->
				val local = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
				assertEquals(View.VISIBLE, local.requireView().visibility)
				assertTrue(local.isHidden)
			}
			send(MotionEvent.ACTION_MOVE, R.id.nav_discovery_hub, down, 64)
			compose.waitUntil(10000) {
				var ready = false
				scenario.onActivity { activity ->
					val rail = activity.findViewById<DragNavigationRailView>(R.id.navRail)
					assertEquals(R.id.nav_favorites, rail.selectedItemId)
					val home = activity.supportFragmentManager.fragments.filterIsInstance<DiscoveryHubFragment>().single()
					assertTrue(home.isHidden)
					assertEquals(Lifecycle.State.STARTED, home.lifecycle.currentState)
					val host = home.requireView() as ComposeView
					val root = host.getChildAt(0) as? ViewRootForTest ?: return@onActivity
					val provider = root.semanticsOwner.unmergedRootSemanticsNode.findPreviewTag("catalog_provider_selector")
					ready = host.isShown && host.alpha > 0f && host.getGlobalVisibleRect(Rect()) &&
						provider?.boundsInWindow?.isEmpty == false
				}
				ready
			}
			send(MotionEvent.ACTION_CANCEL, R.id.nav_discovery_hub, down, 96)
			scenario.onActivity { activity ->
				val home = activity.supportFragmentManager.fragments.filterIsInstance<DiscoveryHubFragment>().single()
				assertEquals(View.GONE, home.requireView().visibility)
				assertEquals(R.id.nav_favorites, activity.findViewById<DragNavigationRailView>(R.id.navRail).selectedItemId)
			}
			down = SystemClock.uptimeMillis()
			send(MotionEvent.ACTION_DOWN, R.id.nav_favorites, down, 0)
			send(MotionEvent.ACTION_MOVE, R.id.nav_discovery_hub, down, 32)
			send(MotionEvent.ACTION_UP, R.id.nav_discovery_hub, down, 64)
			compose.onNodeWithTag("catalog_home_list").assertIsDisplayed()
			scenario.onActivity { activity ->
				assertEquals(R.id.nav_discovery_hub, activity.findViewById<DragNavigationRailView>(R.id.navRail).selectedItemId)
				assertEquals(0, activity.supportFragmentManager.backStackEntryCount)
			}
		}
	}

	private fun assertTabDragPreviewsCustomTabAndHome(legacy: Boolean) {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.mainNavItems = listOf(NavItem.LOCAL, NavItem.HISTORY, NavItem.EXPLORE)
		PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(AppSettings.KEY_NAV_LEGACY, legacy).commit()
		launch().use { scenario ->
			compose.waitForIdle()
			fun tabCenters() = listOf(NavItem.FAVORITES, NavItem.LOCAL, NavItem.DISCOVERY_HUB).map {
				compose.onNodeWithContentDescription(app.getString(it.navTitle)).fetchSemanticsNode().boundsInWindow.center
			}
			var downTime = SystemClock.uptimeMillis()
			fun send(action: Int, point: Offset, elapsed: Long) = scenario.onActivity { activity ->
				val bar = checkNotNull(activity.bottomNav)
				val origin = IntArray(2).also { bar.getLocationInWindow(it) }
				val event = MotionEvent.obtain(
					downTime, downTime + elapsed, action, point.x - origin[0], point.y - origin[1], 0,
				)
				try {
					bar.dispatchTouchEvent(event)
				} finally {
					event.recycle()
				}
			}
			val (start, custom, home) = tabCenters()
			send(MotionEvent.ACTION_DOWN, start, 0)
			send(MotionEvent.ACTION_MOVE, custom, 32)
			scenario.onActivity { activity ->
				val preview = activity.supportFragmentManager.fragments.filterIsInstance<LocalListFragment>().single()
				assertEquals(View.VISIBLE, preview.requireView().visibility)
				assertEquals(Lifecycle.State.STARTED, preview.lifecycle.currentState)
				assertTrue(preview.isHidden)
				assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
			}
			assertLocalContentReady(scenario)
			compose.waitForIdle()
			assertEquals(listOf(start, custom, home), tabCenters())
			send(MotionEvent.ACTION_MOVE, home, 64)
			scenario.onActivity { activity ->
				val preview = activity.supportFragmentManager.fragments.filterIsInstance<DiscoveryHubFragment>().single()
				assertEquals(View.VISIBLE, preview.requireView().visibility)
				assertEquals(Lifecycle.State.STARTED, preview.lifecycle.currentState)
				assertTrue(preview.isHidden)
				assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
			}
			// Compose's test registry only exposes RESUMED roots. Read the STARTED
			// preview's own semantics on main without promoting its lifecycle.
			compose.waitUntil(10000) {
				var ready = false
				scenario.onActivity { activity ->
					val preview = activity.supportFragmentManager.fragments.filterIsInstance<DiscoveryHubFragment>().single()
					val host = preview.requireView() as ComposeView
					val root = host.getChildAt(0) as? ViewRootForTest ?: return@onActivity
					val semantics = root.semanticsOwner.unmergedRootSemanticsNode
					val list = semantics.findPreviewTag("catalog_home_list")
					val provider = semantics.findPreviewTag("catalog_provider_selector")
					val spotlightIndex = list?.config?.getOrNull(SemanticsProperties.IndexForKey)?.invoke("spotlight")
					ready = host.isShown && host.alpha > 0f && host.getGlobalVisibleRect(Rect()) &&
						list?.boundsInWindow?.isEmpty == false && provider?.boundsInWindow?.isEmpty == false &&
						spotlightIndex != null && spotlightIndex >= 0
				}
				ready
			}
			send(MotionEvent.ACTION_CANCEL, home, 96)
			compose.waitForIdle()
			scenario.onActivity { activity ->
				val fragments = activity.supportFragmentManager.fragments
				assertEquals(View.VISIBLE, fragments.filterIsInstance<FavouritesContainerFragment>().single().requireView().visibility)
				assertEquals(View.GONE, fragments.filterIsInstance<DiscoveryHubFragment>().single().requireView().visibility)
				assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
			}
			val (startAgain, localAgain, homeAgain) = tabCenters()
			downTime = SystemClock.uptimeMillis()
			send(MotionEvent.ACTION_DOWN, startAgain, 0)
			send(MotionEvent.ACTION_MOVE, localAgain, 32)
			send(MotionEvent.ACTION_MOVE, homeAgain, 64)
			send(MotionEvent.ACTION_UP, homeAgain, 96)
			compose.waitForIdle()
			scenario.onActivity { activity ->
				val manager = activity.supportFragmentManager
				val selected = manager.fragments.filterIsInstance<DiscoveryHubFragment>().single()
				assertFalse(selected.isHidden)
				assertEquals(Lifecycle.State.RESUMED, selected.lifecycle.currentState)
				assertEquals(R.id.nav_discovery_hub, activity.bottomNav!!.selectedItemId)
				assertEquals(0, manager.backStackEntryCount)
			}
			compose.onNodeWithTag("catalog_home_list").performScrollToNode(hasTestTag("catalog_section_NOVEL_TOP_RATED"))
			compose.onNodeWithTag("catalog_section_NOVEL_TOP_RATED").assertIsDisplayed()
			val (_, away, committedHome) = tabCenters()
			downTime = SystemClock.uptimeMillis()
			send(MotionEvent.ACTION_DOWN, committedHome, 0)
			send(MotionEvent.ACTION_MOVE, away, 32)
			send(MotionEvent.ACTION_CANCEL, away, 64)
			compose.onNodeWithTag("catalog_section_NOVEL_TOP_RATED").assertIsDisplayed()
			assertEquals(1, calls.get())

			// Recreate on Home: Favorites has no retained list producer from this Activity.
			scenario.recreate()
			compose.waitForIdle()
			val (favouritesAfterRestore, _, homeAfterRestore) = tabCenters()
			downTime = SystemClock.uptimeMillis()
			send(MotionEvent.ACTION_DOWN, homeAfterRestore, 0)
			send(MotionEvent.ACTION_MOVE, favouritesAfterRestore, 32)
			scenario.onActivity { activity ->
				val preview = activity.supportFragmentManager.fragments.filterIsInstance<FavouritesContainerFragment>().single()
				assertTrue(preview.isHidden)
				assertEquals(Lifecycle.State.STARTED, preview.lifecycle.currentState)
				assertTrue(preview.isListWorkActive)
				assertEquals(R.id.nav_discovery_hub, activity.bottomNav!!.selectedItemId)
			}
			compose.waitUntil(10000) {
				var active = false
				scenario.onActivity { activity ->
					val preview = activity.supportFragmentManager.fragments.filterIsInstance<FavouritesContainerFragment>().single()
					active = preview.childFragmentManager.fragments.filterIsInstance<FavouritesListFragment>()
						.any { it.isHidden && it.isListWorkActive }
				}
				active
			}
			send(MotionEvent.ACTION_CANCEL, favouritesAfterRestore, 64)
			scenario.onActivity { activity ->
				val preview = activity.supportFragmentManager.fragments.filterIsInstance<FavouritesContainerFragment>().single()
				assertFalse(preview.isListWorkActive)
				assertTrue(preview.childFragmentManager.fragments.filterIsInstance<FavouritesListFragment>()
					.none { it.isListWorkActive })
				assertEquals(View.GONE, preview.requireView().visibility)
			}

			val (releaseFavorites, _, fromHome) = tabCenters()
			downTime = SystemClock.uptimeMillis()
			send(MotionEvent.ACTION_DOWN, fromHome, 0)
			send(MotionEvent.ACTION_MOVE, releaseFavorites, 32)
			send(MotionEvent.ACTION_UP, releaseFavorites, 64)
			scenario.onActivity { activity ->
				val manager = activity.supportFragmentManager
				val selected = manager.fragments.filterIsInstance<FavouritesContainerFragment>().single()
				assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
				assertEquals(View.VISIBLE, selected.requireView().visibility)
				assertEquals(Lifecycle.State.RESUMED, selected.lifecycle.currentState)
				assertTrue(selected.isListWorkActive)
				assertFalse(selected.isTabPreviewVisible)
				assertEquals(0, manager.backStackEntryCount)
			}
		}
	}

	private fun SemanticsNode.findPreviewTag(tag: String): SemanticsNode? {
		if (config.getOrNull(SemanticsProperties.TestTag) == tag) return this
		return children.firstNotNullOfOrNull { it.findPreviewTag(tag) }
	}

	@Test fun classicLegacyMigrationAndRecreationPreserveFixedRootSelectionWithoutRefetch() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.CLASSIC)
		PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(AppSettings.KEY_NAV_LEGACY, true)
			.putString(AppSettings.KEY_NAV_MAIN, "READER_JOURNEY,HISTORY,HISTORY,LOCAL,FAVORITES,UNKNOWN").commit()
		launch().use { scenario ->
			showHub(scenario); scenario.recreate()
			compose.waitUntil(10000) { compose.onAllNodesWithTag("catalog_spotlight").fetchSemanticsNodes().isNotEmpty() }
			scenario.onActivity { activity ->
				assertEquals(R.id.nav_discovery_hub, activity.bottomNav!!.selectedItemId)
				assertEquals(listOf(NavItem.FAVORITES, NavItem.HISTORY, NavItem.DISCOVERY_HUB, NavItem.LOCAL, NavItem.FEED).map { it.id }, (0 until activity.bottomNav!!.menu.size()).map { activity.bottomNav!!.menu.getItem(it).itemId })
			}
			assertEquals(1, calls.get())
		}
	}
	@Test fun hubReselectionScrollsToTopWithoutASecondProviderRequest() {
		launch().use { scenario ->
			showHub(scenario); compose.onNodeWithTag("catalog_home_list").performScrollToNode(hasTestTag("catalog_section_NOVEL_TOP_RATED"))
			scenario.onActivity { it.bottomNav!!.selectedItemId = R.id.nav_discovery_hub }
			compose.waitForIdle(); compose.onNodeWithTag("catalog_provider_selector").assertIsDisplayed(); assertEquals(1, calls.get())
		}
	}
	@Test fun gearOpensSettingsOnlyAndPreservesFavouritesSearchBack() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		launch().use { scenario ->
			scenario.onActivity { activity ->
				activity.bottomNav!!.selectedItemId = R.id.nav_history
				activity.supportFragmentManager.executePendingTransactions()
			}
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				activity.bottomNav!!.selectedItemId = R.id.nav_favorites
				activity.supportFragmentManager.executePendingTransactions()
			}
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				assertEquals(R.id.nav_favorites, activity.bottomNav!!.selectedItemId)
				activity.viewBinding.searchBar.performClick()
				assertEquals(activity.getString(R.string.close), activity.viewBinding.buttonSettings.contentDescription)
				activity.viewBinding.buttonSettings.performClick()
				assertEquals(activity.getString(R.string.settings), activity.viewBinding.buttonSettings.contentDescription)
			}
			showHub(scenario)
			val monitor = instrumentation.addMonitor(SettingsActivity::class.java.name, null, false)
			try {
				scenario.onActivity { activity ->
					assertEquals(activity.getString(R.string.settings), activity.viewBinding.buttonSettings.contentDescription)
					activity.viewBinding.buttonSettings.performClick()
				}
				val opened = instrumentation.waitForMonitorWithTimeout(monitor, 5000)
				assertNotNull("Gear must launch Settings without auxiliary menu", opened)
				instrumentation.runOnMainSync { opened.finish() }
				compose.waitForIdle()
				scenario.onActivity { activity ->
					assertNull(activity.supportFragmentManager.findFragmentByTag("main_utilities"))
					assertEquals(R.id.nav_discovery_hub, activity.bottomNav!!.selectedItemId)
				}
			} finally { instrumentation.removeMonitor(monitor) }
			assertEquals(1, calls.get())
		}
	}
	@Test fun metadataReadNavigatesWithGenuineSourceMangaThroughExistingRouter() {
		val manga = org.koitharu.kotatsu.SampleData.manga
		knownForDetails = listOf(manga)
		val target = org.koitharu.kotatsu.details.ui.DetailsExpressiveActivity::class.java
		interceptNavigation(target) { captured ->
			val key = TrackerCatalogKey(Service.ANILIST, CatalogMediaKind.MANGA, "42")
			ActivityScenario.launch<org.koitharu.kotatsu.discovery.ui.TrackerCatalogActivity>(org.koitharu.kotatsu.discovery.ui.TrackerCatalogActivity.detailsIntent(app, key)).use {
				compose.waitUntil(10000) { compose.onAllNodesWithTag("catalog_read").fetchSemanticsNodes().isNotEmpty() }
				compose.onNodeWithTag("catalog_read").performClick()
				compose.waitUntil(5000) { captured.get() != null }
				val actual = androidx.core.content.IntentCompat.getParcelableExtra(captured.get()!!, org.koitharu.kotatsu.core.nav.AppRouter.KEY_MANGA, org.koitharu.kotatsu.core.model.parcelable.ParcelableManga::class.java)!!.manga
				assertEquals(manga.id, actual.id); assertEquals(manga.source, actual.source); assertEquals(manga.url, actual.url)
				assertNotEquals(key.remoteId.toLong(), actual.id)
			}
		}
	}
	@Test fun unresolvedNovelGlobalFallbackKeepsTypedScopeWithoutChangingGlobalPreference() {
		knownForDetails = emptyList()
		settings.isGlobalSearchNovelScope = false
		interceptNavigation(org.koitharu.kotatsu.search.ui.multi.SearchActivity::class.java) { captured ->
			val key = TrackerCatalogKey(Service.ANILIST, CatalogMediaKind.NOVEL, "42")
			ActivityScenario.launch<org.koitharu.kotatsu.discovery.ui.TrackerCatalogActivity>(org.koitharu.kotatsu.discovery.ui.TrackerCatalogActivity.detailsIntent(app, key)).use {
				compose.waitUntil(10000) { compose.onAllNodesWithTag("catalog_read").fetchSemanticsNodes().isNotEmpty() }
				compose.onNodeWithTag("catalog_read").performClick()
				compose.waitUntil(5000) { compose.onAllNodesWithTag("catalog_source_empty").fetchSemanticsNodes().isNotEmpty() }
				compose.onNodeWithTag("catalog_global_search").performClick(); compose.waitUntil(5000) { captured.get() != null }
				assertEquals("Metadata title", captured.get()!!.getStringExtra(org.koitharu.kotatsu.core.nav.AppRouter.KEY_QUERY))
				assertTrue(captured.get()!!.getBooleanExtra(org.koitharu.kotatsu.core.nav.AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)); assertFalse(settings.isGlobalSearchNovelScope)
			}
		}
	}
	private fun interceptNavigation(target: Class<*>, check: (java.util.concurrent.atomic.AtomicReference<Intent?>) -> Unit) {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val captured = java.util.concurrent.atomic.AtomicReference<Intent?>(null)
		val monitor = object : android.app.Instrumentation.ActivityMonitor() {
			override fun onStartActivity(intent: Intent): android.app.Instrumentation.ActivityResult? {
				if (intent.component?.className != target.name) return null
				captured.set(Intent(intent))
				return android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null)
			}
		}
		instrumentation.addMonitor(monitor)
		try { check(captured) } finally { instrumentation.removeMonitor(monitor) }
	}
	@Test fun exactMappingKeepsProviderSourceKindAndPrivateBoundariesWithoutWrites() = kotlinx.coroutines.runBlocking {
		val database = androidx.room.Room.inMemoryDatabaseBuilder(app, org.koitharu.kotatsu.core.db.MangaDatabase::class.java).build()
		try {
			val resolver = CatalogSourceResolver(alternatives, sources, database, settings, searchPreferences)
			val id = 456L
			val remoteId = Long.MAX_VALUE
			val entity = org.koitharu.kotatsu.core.db.entity.MangaEntity(id, "Actual saved source title", null, "file:///actual.cbz", "file:///actual.cbz", 0f, false, null, "", null, null, null, null, "LOCAL", null)
			database.getMangaDao().upsert(entity)
			database.getScrobblingDao().upsert(org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity(Service.ANILIST.id, 0, id, remoteId, "reading", 1, null, 0f))
			val key = TrackerCatalogKey(Service.ANILIST, CatalogMediaKind.MANGA, remoteId.toString())
			assertEquals(id, resolver.known(key).single().id)
			assertEquals("file:///actual.cbz", resolver.known(key).single().url)
			assertTrue(resolver.known(key.copy(service = Service.MAL)).isEmpty())
			assertTrue(resolver.known(key.copy(kind = CatalogMediaKind.NOVEL)).isEmpty())
			database.getMangaDao().upsert(entity.copy(url = "file:///00.Novel/actual.epub"))
			assertTrue(resolver.known(key).isEmpty()); assertEquals(id, resolver.known(key.copy(kind = CatalogMediaKind.NOVEL)).single().id)
			val category = database.getFavouriteCategoriesDao().insert(org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity(0, 0, 0, "Private fixture", "NEWEST", false, false, true, 0, 1))
			database.getPrivateFavouritesDao().insert(org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity(id, category, 0, false, 0, 0))
			assertTrue(resolver.known(key.copy(kind = CatalogMediaKind.NOVEL)).isEmpty())
			for ((table, expected) in listOf("favourites" to 0, "scrobblings" to 1, "manga" to 1)) database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor -> cursor.moveToFirst(); assertEquals(expected, cursor.getInt(0)) }
		} finally { database.close() }
	}
}
