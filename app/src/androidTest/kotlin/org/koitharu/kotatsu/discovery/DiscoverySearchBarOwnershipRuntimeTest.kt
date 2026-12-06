package org.koitharu.kotatsu.discovery

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Looper
import android.widget.LinearLayout
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import androidx.test.filters.SdkSuppress
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.android.material.search.SearchView
import com.google.android.material.textfield.TextInputEditText
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.search.ui.multi.SearchActivity
import androidx.appcompat.widget.AppCompatEditText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import okhttp3.OkHttpClient
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.alternatives.domain.AlternativeSearchEvent
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.discovery.data.CatalogSnapshotStore
import org.koitharu.kotatsu.discovery.data.TrackerCatalogRepository
import org.koitharu.kotatsu.discovery.domain.*
import org.koitharu.kotatsu.discovery.ui.CatalogArguments
import org.koitharu.kotatsu.discovery.ui.CatalogScreenMode
import org.koitharu.kotatsu.discovery.ui.TrackerCatalogActivity
import org.koitharu.kotatsu.explore.ui.ExploreFragment
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

@HiltAndroidTest
@UninstallModules(DiscoveryCatalogModule::class)
class DiscoverySearchBarOwnershipRuntimeTest {
	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()

	@Inject lateinit var settings: AppSettings
	// Resolve the singleton on the instrumentation thread before MainActivity's
	// ViewModel accesses it on the UI thread. Production forbids constructing it there.
	@Inject @BaseHttpClient lateinit var prewarmedBaseHttpClient: OkHttpClient

	private val providers = listOf(ScrobblerService.ANILIST, ScrobblerService.MAL, ScrobblerService.KITSU).map { service ->
		object : TrackerCatalogProvider {
			override val catalogService = service
			override val catalogCapabilities = CatalogCapability.entries.toSet()
			override suspend fun home(filter: CatalogFilter, allowAdult: Boolean): TrackerCatalogHome = TrackerCatalogHome(
				filter.kinds.map { kind ->
					TrackerCatalogSection(
						CatalogSectionKey(service, kind, CatalogSectionType.TRENDING),
						(1..4).map { id -> TrackerCatalogItem(TrackerCatalogKey(service, kind, id.toString()), "$service $kind $id", adult = false) },
					)
				},
			)
			override suspend fun search(query: String, filter: CatalogFilter, allowAdult: Boolean, page: Int) = TrackerCatalogPage(emptyList())
			override suspend fun details(key: TrackerCatalogKey, allowAdult: Boolean) = TrackerCatalogDetails(TrackerCatalogItem(key, "Details", adult = false))
			override suspend fun browseSection(key: CatalogSectionKey, allowAdult: Boolean, page: Int) = TrackerCatalogPage(emptyList())
		}
	}

	@BindValue @JvmField val repository = TrackerCatalogRepository(providers.toSet(), object : CatalogSnapshotStore {
		override fun read(key: CatalogHomeRequest, now: Long): TrackerCatalogHome? = null
		override fun write(key: CatalogHomeRequest, home: TrackerCatalogHome) = true
	})

	@BindValue @JvmField val sourceResolution: CatalogSourceResolution = object : CatalogSourceResolution {
		override suspend fun known(key: TrackerCatalogKey): List<Manga> = emptyList()
		override suspend fun availableSources(kind: CatalogMediaKind) = emptyList<org.koitharu.kotatsu.discovery.domain.CatalogReadingSource>()
		override suspend fun search(details: TrackerCatalogDetails, scope: org.koitharu.kotatsu.discovery.domain.CatalogSearchScope): org.koitharu.kotatsu.discovery.domain.CatalogReadingSearch =
			org.koitharu.kotatsu.discovery.domain.CatalogReadingSearch(emptyFlow(), canExpand = false)
		override suspend fun canOpen(manga: Manga, kind: CatalogMediaKind): Boolean = false
	}

	private val app = InstrumentationRegistry.getInstrumentation().targetContext
	private var previous: Map<String, *> = emptyMap<String, Any>()

	@Before fun setup() {
		check(Looper.myLooper() != Looper.getMainLooper()) {
			"HTTP client test setup must run off the UI thread"
		}
		hilt.inject()
		check(::prewarmedBaseHttpClient.isInitialized)
		previous = PreferenceManager.getDefaultSharedPreferences(app).all
		runCatching { WorkManager.getInstance(app) }.getOrElse { WorkManager.initialize(app, Configuration.Builder().build()) }
		settings.isOnboardingCompleted = true
		settings.mainNavItems = listOf(NavItem.HISTORY, NavItem.EXPLORE, NavItem.LOCAL)
		settings.discoveryProvider = ScrobblerService.ANILIST.name
		settings.discoveryFilter = CatalogFilter.ALL.name
		PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(AppSettings.KEY_TRACKER_ENABLED, true).commit()
	}

	@After fun cleanup() {
		val edit = PreferenceManager.getDefaultSharedPreferences(app).edit().clear()
		for ((key, value) in previous) when (value) {
			is String -> edit.putString(key, value)
			is Boolean -> edit.putBoolean(key, value)
			is Int -> edit.putInt(key, value)
			is Long -> edit.putLong(key, value)
			is Float -> edit.putFloat(key, value)
			is Set<*> -> { @Suppress("UNCHECKED_CAST") edit.putStringSet(key, value as Set<String>) }
		}
		edit.commit()
	}

	@Test fun homeOwnsSharedSearchOnlyWhileActiveAndScopeTracksProvider() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { scenario ->
			scenario.onActivity { it.bottomNav!!.selectedItemId = R.id.nav_discovery_hub }
			compose.waitUntil(10000) { compose.onAllNodesWithTag("catalog_spotlight").fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithTag("catalog_search_action").assertDoesNotExist()
			scenario.onActivity { activity ->
				assertEquals(activity.getString(R.string.hub_search_hint_provider, "AniList"), activity.viewBinding.searchBar.hint.toString())
			}

			assertTrackerSearchIntent(instrumentation, scenario, ScrobblerService.ANILIST, CatalogFilter.ALL)

			compose.onNodeWithTag("catalog_provider_selector").performClick()
			compose.onNodeWithTag("catalog_provider_KITSU").performClick()
			compose.waitUntil(10000) {
				var updated = false
				scenario.onActivity { updated = it.viewBinding.searchBar.hint.toString().contains("Kitsu") }
				updated
			}
			assertTrackerSearchIntent(instrumentation, scenario, ScrobblerService.KITSU, CatalogFilter.ALL)

			scenario.onActivity { it.bottomNav!!.selectedItemId = R.id.nav_history }
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				// History retains its content-scoped inline hint; only global search is neutral.
				assertEquals(activity.getString(R.string.search_manga), activity.viewBinding.searchBar.hint.toString())
				activity.viewBinding.searchBar.performClick()
				assertFalse(activity.viewBinding.searchView.isShowing)
				assertEquals(activity.getString(R.string.close), activity.viewBinding.buttonSettings.contentDescription)
				activity.viewBinding.buttonSettings.performClick()
			}

			scenario.onActivity { it.bottomNav!!.selectedItemId = R.id.nav_favorites }
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				activity.viewBinding.searchBar.performClick()
				assertFalse(activity.viewBinding.searchView.isShowing)
				assertEquals(activity.getString(R.string.close), activity.viewBinding.buttonSettings.contentDescription)
			}

			scenario.onActivity { it.bottomNav!!.selectedItemId = R.id.nav_history }
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				activity.viewBinding.searchBar.performClick()
				assertFalse(activity.viewBinding.searchView.isShowing)
				activity.viewBinding.buttonSettings.performClick()
			}
			scenario.onActivity { it.bottomNav!!.selectedItemId = R.id.nav_explore }
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				activity.viewBinding.searchBar.performClick()
				assertTrue(activity.viewBinding.searchView.isShowing)
				activity.viewBinding.searchView.hide()
			}

			scenario.onActivity { it.bottomNav!!.selectedItemId = R.id.nav_discovery_hub }
			compose.waitUntil(10000) { compose.onAllNodesWithTag("catalog_spotlight").fetchSemanticsNodes().isNotEmpty() }
			scenario.onActivity { activity ->
				assertTrue(activity.viewBinding.searchBar.hint.toString().contains("Kitsu"))
				assertFalse(activity.viewBinding.searchView.isShowing)
			}
		}
	}

	@Test fun coldStartFavouritesSearchUsesInlineOnFirstTap() {
		assertFirstSearchTap(NavItem.FAVORITES, expectInline = true)
	}

	@Test fun firstVisitHistorySearchUsesInlineOnFirstTap() {
		assertFirstSearchTap(NavItem.HISTORY, expectInline = true)
	}

	@Test fun firstVisitExploreSearchStillUsesGlobalSearch() {
		assertFirstSearchTap(NavItem.EXPLORE, expectInline = false)
	}

	@Test fun exploreSourceSearchSurvivesPauseButEndsWhenItsViewIsDestroyed() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { scenario ->
			scenario.onActivity { activity -> activity.bottomNav!!.selectedItemId = R.id.nav_explore }
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				val explore = activity.supportFragmentManager.findFragmentByTag(ExploreFragment::class.java.name) as ExploreFragment
				explore.toggleSourceSearch()
				sourceSearchInput(activity).setText("fixture source")
			}

			// Opening a source in another activity pauses Explore without destroying its view.
			scenario.moveToState(Lifecycle.State.STARTED)
			scenario.moveToState(Lifecycle.State.RESUMED)
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				assertEquals("fixture source", sourceSearchInput(activity).text.toString())
				val manager = activity.supportFragmentManager
				val explore = manager.findFragmentByTag(ExploreFragment::class.java.name) as ExploreFragment
				explore.toggleSourceSearch()
				assertTrue(activity.viewBinding.searchBar.isShown)
				explore.toggleSourceSearch()
				assertEquals("", sourceSearchInput(activity).text.toString())
				sourceSearchInput(activity).setText("discard this query")

				// Keep the Fragment instance while destroying and recreating its view.
				manager.beginTransaction().detach(explore).commitNow()
				manager.beginTransaction().attach(explore).commitNow()
			}
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				assertTrue(activity.viewBinding.searchBar.isShown)
				val explore = activity.supportFragmentManager.findFragmentByTag(ExploreFragment::class.java.name) as ExploreFragment
				explore.toggleSourceSearch()
				assertEquals("", sourceSearchInput(activity).text.toString())
			}
		}
	}

	// Reproduction probe: the results activity replaces its immutable query session.
	// The original global input must reflect the latest explicit query on return.
	@SdkSuppress(minSdkVersion = 29)
	@Test fun globalSearchKeywordFollowsReplacementSessionUntilInputCloses() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val monitor = ActivityLifecycleMonitorRegistry.getInstance()
		val firstQuery = "ugs input first"
		val secondQuery = "ugs input replacement"
		settings.isSearchLocalOnly = true
		settings.isIncognitoModeEnabled = true

		fun <T : Any> awaitMain(description: String, probe: () -> T?): T {
			val deadline = SystemClock.uptimeMillis() + 15_000L
			do {
				val result = AtomicReference<T?>()
				instrumentation.runOnMainSync { result.set(probe()) }
				result.get()?.let { return it }
				SystemClock.sleep(25L)
			} while (SystemClock.uptimeMillis() < deadline)
			error("Timed out waiting for $description")
		}
		fun findInput(view: View): TextInputEditText? {
			if (view is TextInputEditText && view.isShown) return view
			if (view is ViewGroup) for (i in 0 until view.childCount) {
				findInput(view.getChildAt(i))?.let { return it }
			}
			return null
		}
		fun resultActivity(query: String): SearchActivity? =
			monitor.getActivitiesInStage(Stage.RESUMED).filterIsInstance<SearchActivity>()
				.singleOrNull { it.intent.getStringExtra(AppRouter.KEY_QUERY) == query }

		ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { scenario ->
			lateinit var main: MainActivity
			scenario.onActivity {
				main = it
				it.bottomNav!!.selectedItemId = R.id.nav_explore
			}
			instrumentation.waitForIdleSync()
			scenario.onActivity { it.viewBinding.searchBar.performClick() }
			try {
				awaitMain("global input shown") {
					main.takeIf { it.viewBinding.searchView.currentTransitionState == SearchView.TransitionState.SHOWN }
				}
				instrumentation.runOnMainSync {
					main.viewBinding.searchView.setText(firstQuery)
					main.viewBinding.searchView.editText.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
				}
				val initial = awaitMain("first results") { resultActivity(firstQuery) }
				instrumentation.runOnMainSync { initial.findViewById<View>(R.id.toolbar).performClick() }
				val editor = awaitMain("results query dialog") {
					WindowInspector.getGlobalWindowViews().mapNotNull { findInput(it) }
						.singleOrNull { it.text?.toString() == firstQuery }
				}
				instrumentation.runOnMainSync {
					editor.setText(secondQuery)
					editor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
				}
				val replacement = awaitMain("replacement results") { resultActivity(secondQuery) }
				instrumentation.runOnMainSync { replacement.finish() }
				awaitMain("original input resumed") { main.takeIf { it in monitor.getActivitiesInStage(Stage.RESUMED) } }
				instrumentation.runOnMainSync {
					assertTrue(main.viewBinding.searchView.isShowing)
					assertEquals("Returning from results must keep the current session keyword",
						secondQuery, main.viewBinding.searchView.editText.text.toString())
					main.viewBinding.searchView.hide()
				}
				awaitMain("global input closed") {
					main.takeIf { it.viewBinding.searchView.currentTransitionState == SearchView.TransitionState.HIDDEN }
				}
				instrumentation.runOnMainSync { main.viewBinding.searchBar.performClick() }
				awaitMain("global input reopened") {
					main.takeIf { it.viewBinding.searchView.currentTransitionState == SearchView.TransitionState.SHOWN }
				}
				instrumentation.runOnMainSync {
					assertEquals("", main.viewBinding.searchView.editText.text.toString())
				}
			} finally {
				instrumentation.runOnMainSync {
					for (stage in listOf(Stage.RESUMED, Stage.PAUSED, Stage.STOPPED)) {
						monitor.getActivitiesInStage(stage).filterIsInstance<SearchActivity>()
							.filter { it.intent.getStringExtra(AppRouter.KEY_QUERY) in setOf(firstQuery, secondQuery) }
							.forEach { it.finish() }
					}
				}
			}
		}
	}

	private fun sourceSearchInput(activity: MainActivity): AppCompatEditText {
		val bar = activity.viewBinding.searchBar
		assertFalse(bar.isShown)
		val parent = bar.parent as LinearLayout
		val row = parent.getChildAt(parent.indexOfChild(bar) + 1) as LinearLayout
		return row.getChildAt(0) as AppCompatEditText
	}

	private fun assertFirstSearchTap(targetTab: NavItem, expectInline: Boolean) {
		// Favourites is a fixed first navigation item, regardless of configurable
		// tab order (MainNavigationPreferences.primary). History/Explore must be
		// selected explicitly after cold launch; no search is tapped beforehand.
		settings.mainNavItems = listOf(targetTab, NavItem.HISTORY, NavItem.EXPLORE, NavItem.LOCAL).distinct()
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { scenario ->
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				assertEquals(NavItem.FAVORITES.id, activity.bottomNav!!.selectedItemId)
				if (targetTab != NavItem.FAVORITES) activity.bottomNav!!.selectedItemId = targetTab.id
			}
			// Wait for the destination's fragment transaction and initial layout.
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				assertEquals(targetTab.id, activity.bottomNav!!.selectedItemId)
				val destination = activity.supportFragmentManager.fragments.lastOrNull {
					it.isAdded && !it.isHidden
				}
				when (targetTab) {
					NavItem.FAVORITES -> assertTrue(destination is org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment)
					NavItem.HISTORY -> assertTrue(destination is org.koitharu.kotatsu.history.ui.HistoryListFragment)
					NavItem.EXPLORE -> assertTrue(destination is org.koitharu.kotatsu.explore.ui.ExploreFragment)
					else -> error("Unexpected search test destination: $targetTab")
				}
				assertTrue(activity.viewBinding.searchView.isSetupWithSearchBar)
				activity.viewBinding.searchBar.performClick()
			}
			instrumentation.waitForIdleSync()
			scenario.onActivity { activity ->
				assertEquals(!expectInline, activity.viewBinding.searchView.isShowing)
				if (expectInline) {
					assertEquals(activity.getString(R.string.close), activity.viewBinding.buttonSettings.contentDescription)
					activity.viewBinding.buttonSettings.performClick()
				} else {
					activity.viewBinding.searchView.hide()
				}
			}
		}
	}

	private fun assertTrackerSearchIntent(
		instrumentation: Instrumentation,
		scenario: ActivityScenario<MainActivity>,
		service: ScrobblerService,
		filter: CatalogFilter,
	) {
		val captured = AtomicReference<Intent?>(null)
		val monitor = object : Instrumentation.ActivityMonitor() {
			override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
				if (intent.component?.className != TrackerCatalogActivity::class.java.name) return null
				captured.set(Intent(intent))
				return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
			}
		}
		instrumentation.addMonitor(monitor)
		try {
			scenario.onActivity { it.viewBinding.searchBar.performClick() }
			compose.waitUntil(5000) { captured.get() != null }
			val intent = checkNotNull(captured.get())
			assertEquals(CatalogScreenMode.SEARCH.name, intent.getStringExtra(CatalogArguments.MODE))
			assertEquals(service.name, intent.getStringExtra(CatalogArguments.SERVICE))
			assertEquals(filter.name, intent.getStringExtra(CatalogArguments.FILTER))
		} finally {
			instrumentation.removeMonitor(monitor)
		}
	}
}
