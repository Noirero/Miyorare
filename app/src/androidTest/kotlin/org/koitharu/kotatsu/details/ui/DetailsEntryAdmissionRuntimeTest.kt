package org.koitharu.kotatsu.details.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.appcompat.widget.Toolbar
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.core.diagnostics.PerformanceLifecycle
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.DetailsUiMode
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.ScreenshotsPolicy
import org.koitharu.kotatsu.core.ui.DefaultActivityLifecycleCallbacks
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.main.ui.protect.ScreenshotPolicyHelper
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.util.IdentityHashMap
import javax.inject.Inject
import javax.inject.Provider

/**
 * Exercise the real Activity, Room membership, production screenshot policy and opt-in exporter.
 * The fresh synthetic cache, missing provider and absent artwork avoid live content/network inputs.
 * This is admission/lifecycle correctness, not a frame-time benchmark or a latency threshold.
 */
@HiltAndroidTest
class DetailsEntryAdmissionRuntimeTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    @Inject lateinit var settings: AppSettings
    @Inject lateinit var database: MangaDatabase
    @Inject lateinit var mangaData: MangaDataRepository
    @Inject lateinit var screenshotPolicy: ScreenshotPolicyHelper
    @Inject lateinit var performanceLifecycle: PerformanceLifecycle
    @Inject lateinit var privateSecurity: PrivateFavouritesSecurityStore
    @Inject lateinit var privateSession: PrivateFavouritesSession
    @Inject @BaseHttpClient lateinit var baseHttpClient: Provider<OkHttpClient>

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private var previousLifecycle: PerformanceLifecycle? = null
    private var registered = false
    private val observer = EntryObserver()

    @Before fun setUp() {
        check(app is HiltTestApplication && BuildConfig.DEBUG) { "Requires the isolated debug instrumentation app" }
        check(!PerformanceDiagnostics.enabled) { "An existing recording must not be replaced" }
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        previousLifecycle = PerformanceDiagnostics.lifecycle
        instrumentation.runOnMainSync {
            hilt.inject()
            // HiltTestApplication does not install Miyorare's production callbacks.
            // Register the real policy, never clear FLAG_SECURE from this fixture.
            app.registerActivityLifecycleCallbacks(performanceLifecycle)
            app.registerActivityLifecycleCallbacks(screenshotPolicy)
            app.registerActivityLifecycleCallbacks(observer)
            registered = true
        }
        // Match PrivateSanctuaryHostRuntimeTest: initialize the real HTTP singleton off main.
        runBlocking { withContext(Dispatchers.IO) { baseHttpClient.get() } }
    }

    @After fun tearDown() {
        if (registered) instrumentation.runOnMainSync {
            app.unregisterActivityLifecycleCallbacks(observer)
            observer.close()
            app.unregisterActivityLifecycleCallbacks(screenshotPolicy)
            app.unregisterActivityLifecycleCallbacks(performanceLifecycle)
            PerformanceDiagnostics.lifecycle = previousLifecycle
        }
    }

    @Test fun safePublicEntryPublishesOncePerVisit() = withFixture {
        visit("safe-first", it, ContentRating.SAFE, false, Expected.ONE)
        visit("safe-reopen", it, ContentRating.SAFE, false, Expected.ONE)
    }

    @Test fun liveStyleDraftRequiresApplyOnTheActualDetailsPage() = withFixture { manga ->
        val classic = MangaDetailsVisualStyle.CLASSIC
        val label = app.getString(classic.title).substringBefore(" — ")
        val cancel = app.getString(android.R.string.cancel)
        val intent = AppRouter.detailsIntent(app, manga, FavouriteSpace.NORMAL)
        ActivityScenario.launch<DetailsExpressiveActivity>(intent).use { scenario ->
            fun draftClassic() {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText(FIXTURE_TITLE).fetchSemanticsNodes().isNotEmpty()
                }
                scenario.onActivity { activity ->
                    val toolbar = activity.findViewById<Toolbar>(R.id.toolbar)
                    assertTrue(toolbar.showOverflowMenu())
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val toolbar = activity.findViewById<Toolbar>(R.id.toolbar)
                    assertTrue(toolbar.menu.findItem(R.id.action_details_style).isVisible)
                    assertTrue(toolbar.menu.performIdentifierAction(R.id.action_details_style, 0))
                    toolbar.dismissPopupMenus()
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(cancel).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(label).performClick()
                assertEquals(MangaDetailsVisualStyle.NEXUS, runBlocking { settings.observeMangaDetailsVisualStyle().first() })
            }
            fun awaitClosed() {
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(cancel).fetchSemanticsNodes().isEmpty()
                }
                assertTrue(compose.onAllNodesWithText(FIXTURE_TITLE).fetchSemanticsNodes().isNotEmpty())
            }
            draftClassic()
            compose.onNodeWithText(cancel).performClick()
            awaitClosed()
            draftClassic()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitClosed()
            draftClassic()
            compose.onNodeWithText(app.getString(R.string.apply)).performClick()
            awaitClosed()
            assertEquals(classic, runBlocking { settings.observeMangaDetailsVisualStyle().first() })
        }
    }

    @Test fun unratedEntryDoesNotPublish() = withFixture(rating = null) {
        visit("unrated", it, null, false, Expected.NONE)
    }

    @Test fun incognitoEntryDoesNotPublish() = withFixture(incognito = true) {
        visit("incognito", it, ContentRating.SAFE, false, Expected.NONE)
    }

    @Test fun secureEntryDoesNotPublish() = withFixture(policy = ScreenshotsPolicy.BLOCK_ALL) {
        visit("secure", it, ContentRating.SAFE, true, Expected.NONE)
    }

    @Test fun privateOnlyEntryThroughNormalRouteDoesNotPublish() = withFixture(privateOnly = true) {
        visit("private-only", it, ContentRating.SAFE, true, Expected.NONE)
    }

    @Test fun unratedNavigationSeedWithSafeCacheReportsAdmission() = withFixture {
        // The normal intent initially has no rating; Room owns a confirmed SAFE snapshot.
        // Record what the real scheduling does, rather than require a race to occur.
        visit("unrated-seed-safe-cache", it.copy(contentRating = null), ContentRating.SAFE, false, Expected.OBSERVE)
    }

    private enum class Expected { ONE, NONE, OBSERVE }

    private fun withFixture(
        rating: ContentRating? = ContentRating.SAFE,
        incognito: Boolean = false,
        policy: ScreenshotsPolicy = ScreenshotsPolicy.ALLOW,
        privateOnly: Boolean = false,
        block: (Manga) -> Unit,
    ) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(app)
        val keys = listOf(STYLE_KEY, AppSettings.KEY_DETAILS_UI, AppSettings.KEY_SCREENSHOTS_POLICY,
            AppSettings.KEY_INCOGNITO_MODE, AppSettings.KEY_RELATED_MANGA)
        val old = keys.associateWith { prefs.all[it] }
        val oldPrivateScreenshots = privateSecurity.allowPrivateScreenshots
        val oldUnlocked = privateSession.isUnlocked.value
        check(!settings.isAppProtectionEnabled) { "Protected test app is not an eligible fixture" }
        runBlocking {
            check(database.getMangaDao().find(FIXTURE_ID) == null) { "Fixture ID already exists" }
        }
        val source = MissingMangaSource(FIXTURE_SOURCE)
        val manga = Manga(
            id = FIXTURE_ID, title = FIXTURE_TITLE, altTitles = emptySet(), authors = emptySet(),
            url = "/details-entry-fixture", publicUrl = "https://fixture.invalid/details-entry-fixture",
            rating = -1f, contentRating = rating, coverUrl = null, largeCoverUrl = null,
            tags = emptySet(), state = null, description = "Synthetic entry fixture",
            chapters = listOf(MangaChapter(
                id = FIXTURE_ID + 1, title = "Fixture chapter", number = 1f, volume = 0,
                url = "/details-entry-fixture/1", scanlator = null, uploadDate = 100L,
                branch = null, source = source,
            )), source = source,
        )
        var categoryId: Long? = null
        var requestedRecording = false
        try {
            assertTrue(prefs.edit()
                .putString(AppSettings.KEY_DETAILS_UI, DetailsUiMode.EXPRESSIVE.name)
                .putString(AppSettings.KEY_SCREENSHOTS_POLICY, policy.name)
                .putBoolean(AppSettings.KEY_INCOGNITO_MODE, incognito)
                .putBoolean(AppSettings.KEY_RELATED_MANGA, false)
                .commit())
            runBlocking {
                assertTrue(settings.saveMangaDetailsVisualStyle(MangaDetailsVisualStyle.NEXUS))
                assertEquals(MangaDetailsVisualStyle.NEXUS, settings.observeMangaDetailsVisualStyle().first())
                mangaData.storeManga(manga, replaceExisting = true, detailsFetched = true)
                val stored = requireNotNull(mangaData.findMangaById(FIXTURE_ID, withChapters = true))
                assertEquals(rating, stored.contentRating)
                assertEquals(1, stored.chapters?.size)
                assertTrue(mangaData.getDetailsUpdatedAt(FIXTURE_ID) > 0L)
                if (privateOnly) {
                    check(!database.getPrivateFavouritesDao().isIsolationDisabled())
                    val now = System.currentTimeMillis()
                    val id = database.getFavouriteCategoriesDao().insert(FavouriteCategoryEntity(
                        categoryId = 0, createdAt = now, sortKey = 0, title = FIXTURE_TITLE,
                        order = ListSortOrder.NEWEST.name, track = false, downloadNewChapters = false,
                        isVisibleInLibrary = false, deletedAt = 0, space = FavouriteSpace.PRIVATE.dbValue,
                    ))
                    categoryId = id
                    database.getPrivateFavouritesDao().upsert(
                        PrivateFavouriteEntity(FIXTURE_ID, id, 0, false, now, 0),
                    )
                }
                assertEquals(privateOnly, database.getPrivateFavouritesDao().isPrivateOnly(FIXTURE_ID))
            }
            assertEquals(policy, settings.screenshotsPolicy)
            assertEquals(incognito, settings.isIncognitoModeEnabled)
            if (privateOnly) instrumentation.runOnMainSync {
                // Synthetic test session only; keep the private window protected.
                privateSecurity.allowPrivateScreenshots = false
                privateSession.unlock()
            }
            requestedRecording = true
            instrumentation.runOnMainSync { PerformanceDiagnostics.start(app) }
            assertTrue(PerformanceDiagnostics.enabled)
            block(manga)
        } finally {
            try {
                if (requestedRecording) instrumentation.runOnMainSync { PerformanceDiagnostics.stop() }
                runBlocking {
                    database.getMangaDao().find(FIXTURE_ID)?.let {
                        check(it.manga.source == FIXTURE_SOURCE)
                        database.getMangaDao().delete(listOf(it.manga))
                    }
                    categoryId?.let {
                        // Remove only the category created by this synthetic fixture.
                        database.openHelper.writableDatabase.execSQL(
                            "DELETE FROM favourite_categories WHERE category_id = ? AND title = ?",
                            arrayOf<Any>(it, FIXTURE_TITLE),
                        )
                    }
                }
            } finally {
                val edit = prefs.edit()
                for ((key, value) in old) when (value) {
                    null -> edit.remove(key)
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Set<*> -> {
                        @Suppress("UNCHECKED_CAST")
                        edit.putStringSet(key, value as Set<String>)
                    }
                    else -> error("Unexpected fixture preference type")
                }
                assertTrue(edit.commit())
                if (privateOnly) instrumentation.runOnMainSync {
                    privateSecurity.allowPrivateScreenshots = oldPrivateScreenshots
                    if (oldUnlocked) privateSession.unlock() else privateSession.lock()
                }
            }
        }
    }

    private fun visit(
        label: String,
        seed: Manga,
        expectedRating: ContentRating?,
        secure: Boolean,
        expected: Expected,
    ) {
        val before = sampleLines().size
        observer.label = label
        val intent = AppRouter.detailsIntent(app, seed, FavouriteSpace.NORMAL)
        instrumentation.runOnMainSync {
            val trace = requireNotNull(PerformanceDiagnostics.navigation("entry_fixture", "DetailsExpressiveActivity"))
            intent.putExtra(PerformanceDiagnostics.TRACE_EXTRA, trace.id)
        }
        Log.i(TAG, "case=" + label + " launch")
        ActivityScenario.launch<DetailsExpressiveActivity>(intent).use { scenario ->
            compose.waitUntil(timeoutMillis = 15_000) {
                compose.onAllNodesWithText(FIXTURE_TITLE).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue("Fixture content/window did not settle: " + label, await(15_000) {
                var ready = false
                scenario.onActivity { activity ->
                    val details = ViewModelProvider(activity)[DetailsViewModel::class.java].mangaDetails.value
                    val windowSecure = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
                    ready = details != null && details.id == FIXTURE_ID && details.isLoaded &&
                        details.toManga().contentRating == expectedRating && windowSecure == secure &&
                        activity.viewBinding.composeView.isShown
                }
                ready
            })
            // No forced invalidate, screenshot, fake clock, or security override.
            if (expected != Expected.NONE) await(10_500) { sampleLines().size > before }
        }
        val lines = sampleLines().drop(before)
        Log.i(TAG, "case=" + label + " samples=" + lines.size)
        lines.forEach { line ->
            val fields = line.substringAfter("event=public_content_pre_draw ").split(' ')
                .associate { it.substringBefore('=') to it.substringAfter('=').toLong() }
            assertEquals(TIMING_FIELDS, fields.keys)
            assertEquals(2L, fields.getValue("v"))
            val end = fields.getValue("pdraw")
            assertTrue(end in 0L..10_000L)
            assertTrue(fields.filterKeys { it != "v" && it != "qcount" }.values.all { it in -1L..end })
            assertTrue(fields.getValue("act") >= 0L)
            assertTrue(fields.getValue("ready") >= fields.getValue("act"))
            assertTrue(fields.getValue("data") >= 0L)
            assertTrue(fields.getValue("content") >= fields.getValue("data"))
            assertTrue(fields.getValue("cdraw") >= fields.getValue("content"))
            // An admitted synthetic entry must have observed its actual lookup, not a different subject.
            assertTrue(fields.getValue("qcount") in 1L..9_999L)
            val queryStart = fields.getValue("qstart")
            val queryEnd = fields.getValue("qend")
            assertTrue(queryStart >= 0L)
            assertTrue(queryEnd == -1L || queryEnd >= queryStart)
            val gateWait = fields.getValue("gwait")
            if (gateWait >= 0L) {
                assertTrue(fields.getValue("gate") >= 0L)
                assertTrue(gateWait >= fields.getValue("gate"))
            }
            assertTrue(listOf("swait", "mwait", "rwait").all { fields.getValue(it) <= gateWait })
            // Only numeric fields from the admitted sample; no content metadata.
            Log.i(TAG, "case=" + label + " " + fields.entries.joinToString(" ") { it.key + "=" + it.value })
        }
        when (expected) {
            Expected.ONE -> assertEquals("Eligible entry did not emit exactly once: " + label, 1, lines.size)
            Expected.NONE -> assertEquals("Excluded entry exported timing: " + label, 0, lines.size)
            Expected.OBSERVE -> assertTrue("Duplicate sample: " + label, lines.size <= 1)
        }
    }

    private fun sampleLines(): List<String> = requireNotNull(PerformanceDiagnostics.exportSnapshot())
        .lineSequence().filter { it.contains(" tag=DetailsEntry event=public_content_pre_draw ") }.toList()

    private fun await(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(25)
        }
        return condition()
    }

    /** Test-only state transitions at real pre-draw; does not request or change a draw. */
    private class EntryObserver : DefaultActivityLifecycleCallbacks {
        var label = ""
        private val listeners = IdentityHashMap<DetailsExpressiveActivity, ViewTreeObserver.OnPreDrawListener>()

        override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (activity !is DetailsExpressiveActivity) return
            val vm = ViewModelProvider(activity)[DetailsViewModel::class.java]
            if (vm.mangaId != FIXTURE_ID) return
            val view = activity.viewBinding.composeView
            val case = label
            var last = ""
            var transitions = 0
            val listener = ViewTreeObserver.OnPreDrawListener {
                val details = vm.mangaDetails.value
                val state = "details=" + (details != null) +
                    " loaded=" + (details?.isLoaded == true) +
                    " safe=" + (details?.toManga()?.contentRating == ContentRating.SAFE) +
                    " secure=" + (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) +
                    " shown=" + view.isShown
                if (state != last && transitions < 16) {
                    last = state
                    transitions++
                    Log.i(TAG, "case=" + case + " pre_draw=" + transitions + " " + state)
                }
                true
            }
            listeners[activity] = listener
            view.viewTreeObserver.addOnPreDrawListener(listener)
        }

        override fun onActivityDestroyed(activity: Activity) {
            if (activity is DetailsExpressiveActivity) remove(activity)
        }

        private fun remove(activity: DetailsExpressiveActivity) {
            val listener = listeners.remove(activity) ?: return
            val tree = activity.viewBinding.composeView.viewTreeObserver
            if (tree.isAlive) tree.removeOnPreDrawListener(listener)
        }

        fun close() = listeners.keys.toList().forEach(::remove)
    }

    private companion object {
        const val TAG = "DetailsEntryFixture"
        const val FIXTURE_ID = 8_743_211_900_001L
        const val FIXTURE_SOURCE = "DETAILS_ENTRY_FIXTURE"
        const val FIXTURE_TITLE = "Synthetic Details Entry"
        const val STYLE_KEY = "manga_details_visual_style"
        val TIMING_FIELDS = setOf("v", "act", "ready", "cmp", "data", "loaded", "style", "mem", "gate",
            "content", "draw", "cdraw", "pdraw", "dwait", "gwait", "swait", "mwait", "rwait",
            "qstart", "qend", "qcount")
    }
}
