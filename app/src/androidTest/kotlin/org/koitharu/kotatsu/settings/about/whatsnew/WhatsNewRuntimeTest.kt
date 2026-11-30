package org.koitharu.kotatsu.settings.about.whatsnew

import android.content.ContentValues
import android.content.ComponentName
import android.content.pm.PackageManager
import org.koitharu.kotatsu.stats.ui.StatsActivity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.AtomicFile
import android.util.Log
import android.view.View
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.coordinatorlayout.widget.CoordinatorLayout
import com.google.android.material.appbar.AppBarLayout
import androidx.lifecycle.Lifecycle
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.main.ui.MainActivity
import java.io.File
import javax.inject.Inject
import javax.inject.Provider
import org.koitharu.kotatsu.settings.SettingsActivity
import org.koitharu.kotatsu.settings.about.WhatsNewFragment
import org.koitharu.kotatsu.settings.nav.NavigationTransitionSettingsFragment

@HiltAndroidTest
class WhatsNewRuntimeTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @Inject lateinit var settings: AppSettings
    @Inject lateinit var store: WhatsNewStateStore

    @Inject @BaseHttpClient lateinit var baseHttpClient: Provider<OkHttpClient>

    @Before fun setup() {
        // HiltTestApplication replaces production WorkManager configuration and network warmup.
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hilt.inject()
        }
        // Match DownloadDestinationSettingsTest: construct the real singleton off-main.
        runBlocking { withContext(Dispatchers.IO) { baseHttpClient.get() } }
    }

    @Test fun earlierInstallationShowsOnePopupAndAcknowledgementSurvivesRecreation() {
        val stateFile = AtomicFile(File(context.noBackupFilesDir, "whats-new-state.json"))
        // The coordinator and test must use the same AtomicFile owner/monitor.
        val original = synchronized(store) { runCatching { stateFile.readFully() }.getOrNull() }
        val onboarding = settings.isOnboardingCompleted
        val protection = settings.isAppProtectionEnabled
        val current = ReleaseIdentity(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
        val previous = ReleaseIdentity("0.0.1", current.code - 1)
        try {
            synchronized(store) {
                stateFile.delete()
                assertTrue(store.write(previous))
            }
            settings.isOnboardingCompleted = true
            settings.isAppProtectionEnabled = false
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                fun awaitPopup(stage: String) {
                    traceWhatsNew("test waiting popup stage=$stage")
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("whats_new_close").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onAllNodesWithTag("whats_new_close").assertCountEquals(1)
                    traceWhatsNew("test observed popup stage=$stage")
                }
                awaitPopup("initial")
                assertEquals(previous, store.read())
                compose.onAllNodesWithTag("whats_new_entry_fixture-archive-only").assertCountEquals(0)
                // Presentation-only filtering must neither acknowledge nor lose FIXED entries.
                compose.onNodeWithTag("whats_new_tab_more").performScrollTo().performClick()
                compose.onNodeWithTag("whats_new_entry_fixture-fix").performScrollTo().assertHasNoClickAction()
                compose.onNodeWithTag("whats_new_tab_details").performScrollTo().performClick()
                compose.onNodeWithTag("whats_new_entry_transitions").performScrollTo().assertHasClickAction()
                compose.onNodeWithTag("whats_new_tab_highlights").performScrollTo().performClick()
                assertEquals(previous, store.read())
                scenario.recreate()
                awaitPopup("recreated")
                assertEquals(previous, store.read())
                traceWhatsNew("test clicking close")
                compose.onNodeWithTag("whats_new_close").performScrollTo().performClick()
                compose.waitUntil(10_000) { store.read() == current }
                traceWhatsNew("test verified persisted identity")
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.recreate()
                compose.waitForIdle()
                compose.onAllNodesWithTag("whats_new_close").assertCountEquals(0)
                scenario.onActivity {
                    assertNull(it.supportFragmentManager.findFragmentByTag(WhatsNewDialogFragment.TAG))
                }
                assertEquals(current, store.read())
            }
        } finally {
            settings.isOnboardingCompleted = onboarding
            settings.isAppProtectionEnabled = protection
            synchronized(store) {
                stateFile.delete()
                if (original != null) {
                    val stream = stateFile.startWrite()
                    stream.write(original)
                    stateFile.finishWrite(stream)
                }
            }
        }
    }

    @Test fun disabledDestinationIsNotAvailableOrLaunchable() {
        ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
            scenario.onActivity { host ->
                val pm = host.packageManager
                val component = ComponentName(host, StatsActivity::class.java)
                val previous = pm.getComponentEnabledSetting(component)
                try {
                    pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP)
                    assertFalse(WhatsNewDestinationRouter.isAvailable(host, FeatureDestination.READER_JOURNEY))
                    assertFalse(WhatsNewDestinationRouter.open(host, FeatureDestination.READER_JOURNEY))
                } finally {
                    pm.setComponentEnabledSetting(component, previous, PackageManager.DONT_KILL_APP)
                }
            }
        }
    }

    @Test fun debugCatalogAndManualFeatureLinkNavigateToRealSettingsAndBack() {
        val raw = context.assets.open(ReleaseCatalogParser.ASSET).bufferedReader().use { it.readText() }
        val release = requireNotNull(ReleaseCatalogParser.parse(raw, BuildConfig.VERSION_NAME, true))
        assertTrue(release.fixture)
        assertNull(ReleaseCatalogParser.parse(raw, BuildConfig.VERSION_NAME, false))
        val intent = Intent(context, SettingsActivity::class.java).apply {
            action = WhatsNewDestinationRouter.ACTION_OPEN
            putExtra(WhatsNewDestinationRouter.EXTRA_DESTINATION, FeatureDestination.WHATS_NEW.name)
        }
        ActivityScenario.launch<SettingsActivity>(intent).use { scenario ->
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("whats_new_entry_transitions").fetchSemanticsNodes().isNotEmpty()
            }
            scenario.onActivity {
                assertTrue(it.supportFragmentManager.findFragmentById(R.id.container) is WhatsNewFragment)
            }
            compose.onNodeWithTag("whats_new_archive").assertExists()
            compose.onNodeWithTag("whats_new_archive_fixture").performScrollTo().assertIsDisplayed()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("whats_new_history_picker").fetchSemanticsNodes().isNotEmpty()
            }
            val history = ReleaseHistoryReader({ path -> context.assets.open(path) }, true)
                .index(BuildConfig.VERSION_NAME)
            assertEquals(10, history.size)
            assertEquals(BuildConfig.VERSION_NAME, history.first().version)
            val lastVersion = history.last().version
            compose.onNodeWithTag("whats_new_history_picker").performScrollTo().performClick()
            compose.onNodeWithTag("whats_new_history_" + lastVersion).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("whats_new_entry_history-fixture-" + lastVersion).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("whats_new_entry_history-fixture-" + lastVersion).performScrollTo().assertHasNoClickAction()
            compose.onNodeWithTag("whats_new_history_picker").performScrollTo().performClick()
            compose.onNodeWithTag("whats_new_history_" + BuildConfig.VERSION_NAME).performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("whats_new_entry_transitions").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("whats_new_older_releases").performScrollTo().assertHasClickAction()
            for (category in ReleaseCategory.entries) {
                val tag = "whats_new_archive_section_" + category.name.lowercase()
                if (category == ReleaseCategory.FIXED) {
                    diagnoseFixedReachability(scenario, tag)
                } else {
                    compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
                }
            }
            for (entry in release.entries) {
                val node = compose.onNodeWithTag("whats_new_entry_" + entry.id).performScrollTo()
                if (entry.destination == null) node.assertHasNoClickAction() else node.assertHasClickAction()
            }
            compose.onNodeWithTag("whats_new_archive_changelog").performScrollTo()
                .assertIsDisplayed().assertHasClickAction()
            assertArchiveTargetFullyVisible(scenario, "whats_new_archive_changelog")
            val archive = compose.onNodeWithTag("whats_new_archive")
            val range = checkNotNull(archive.fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
            val remaining = compose.runOnIdle { range.maxValue() - range.value() }
            if (remaining > 0f) {
                archive.performSemanticsAction(SemanticsActions.ScrollBy) { action -> action(0f, remaining) }
            }
            val end = checkNotNull(captureArchiveGeometry(scenario, "whats_new_archive_changelog", "max-scroll"))
            captureArchiveScreenshot("max-scroll")
            assertEquals("Archive must reach its maximum scroll", end.maxValue, end.value, 1f)
            assertArchiveTargetFullyVisible(scenario, "whats_new_archive_changelog")
            compose.onAllNodesWithTag("whats_new_close").assertCountEquals(0)
            compose.onNodeWithTag("whats_new_entry_transitions").performScrollTo().assertHasClickAction().performClick()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                assertTrue(it.supportFragmentManager.findFragmentById(R.id.container) is NavigationTransitionSettingsFragment)
                it.onBackPressedDispatcher.onBackPressed()
            }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("whats_new_entry_transitions").fetchSemanticsNodes().isNotEmpty()
            }
            scenario.onActivity {
                assertTrue(it.supportFragmentManager.findFragmentById(R.id.container) is WhatsNewFragment)
            }
        }
    }

    /** Capture the actual failing state before ActivityScenario closes it. Diagnostics never waive the gate. */
    private fun diagnoseFixedReachability(scenario: ActivityScenario<SettingsActivity>, tag: String) {
        val archive = compose.onNodeWithTag("whats_new_archive")
        val target = compose.onNodeWithTag(tag)
        val before = captureArchiveGeometry(scenario, tag, "before-semantic")
        captureArchiveScreenshot("before-semantic")
        val originalAssertion = runCatching {
            target.performScrollTo().assertIsDisplayed()
            assertArchiveTargetFullyVisible(scenario, tag)
        }
        Log.i(ARCHIVE_DIAG_TAG, "originalSemanticPassed=${originalAssertion.isSuccess}")
        val semantic = captureArchiveGeometry(scenario, tag, "after-semantic")
        captureArchiveScreenshot("after-semantic")

        // Restore the original scroll position for a comparable touch path. Record any
        // difference rather than claiming an equivalent starting state without evidence.
        try {
            if (before != null && semantic != null) {
                archive.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
                    action(0f, before.value - semantic.value)
                }
            }
            val touchStart = captureArchiveGeometry(scenario, tag, "before-touch")
            val comparable = before != null && touchStart != null &&
                kotlin.math.abs(before.value - touchStart.value) <= 1f &&
                kotlin.math.abs(before.maxValue - touchStart.maxValue) <= 1f &&
                before.appBarOffset != null && before.appBarOffset == touchStart.appBarOffset &&
                kotlin.math.abs(before.targetY - touchStart.targetY) <= 1f &&
                before.viewport == touchStart.viewport
            Log.i(ARCHIVE_DIAG_TAG, "touch-start matches-semantic-start=$comparable")
            captureArchiveScreenshot("before-touch")
            var visible = runCatching { target.assertIsDisplayed() }.isSuccess
            var swipes = 0
            for (attempt in 1..5) {
                if (visible) break
                val viewport = archiveTouchViewport(scenario)
                check(viewport.width() > 0 && viewport.height() >= 40) {
                    "Archive has no usable touch viewport: $viewport"
                }
                val x = viewport.centerX()
                val startY = viewport.top + viewport.height() * 4 / 5
                val endY = viewport.top + viewport.height() / 5
                val command = "input swipe $x $startY $x $endY 500"
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                ParcelFileDescriptor.AutoCloseInputStream(
                    instrumentation.uiAutomation.executeShellCommand(command),
                ).use { it.readBytes() }
                swipes++
                compose.waitForIdle()
                captureArchiveGeometry(scenario, tag, "after-touch-$attempt")
                visible = runCatching { target.assertIsDisplayed() }.isSuccess
            }
            Log.i(ARCHIVE_DIAG_TAG, "semanticPassed=${originalAssertion.isSuccess} touchVisible=$visible swipes=$swipes comparableStart=$comparable")
            captureArchiveScreenshot("after-touch")
        } catch (error: Exception) {
            Log.w(ARCHIVE_DIAG_TAG, "Touch diagnostic unavailable", error)
        } catch (error: AssertionError) {
            Log.w(ARCHIVE_DIAG_TAG, "Touch diagnostic assertion unavailable", error)
        }

        // The original semantic assertion remains authoritative even if an injected touch swipe succeeds.
        originalAssertion.getOrThrow()
        target.performScrollTo().assertIsDisplayed()
        assertArchiveTargetFullyVisible(scenario, tag)
    }

    /** isDisplayed can accept partial visibility. Check the unclipped layout against the actual host viewport. */
    private fun assertArchiveTargetFullyVisible(scenario: ActivityScenario<SettingsActivity>, tag: String) {
        val target = compose.onNodeWithTag(tag).fetchSemanticsNode()
        val archive = compose.onNodeWithTag("whats_new_archive").fetchSemanticsNode()
        val (targetTop, targetHeight, clippedHeight) = compose.runOnIdle {
            Triple(target.positionInRoot.y, target.size.height, target.boundsInRoot.height)
        }
        val (archiveTop, archiveHeight) = compose.runOnIdle { archive.positionInRoot.y to archive.size.height }
        scenario.onActivity { activity ->
            val host = checkNotNull(activity.supportFragmentManager.findFragmentById(R.id.container)?.view)
            val screen = screenBounds(host)
            val viewport = archiveTouchViewport(activity)
            val actualTop = screen.top + targetTop
            val actualBottom = actualTop + targetHeight
            val archiveScreenTop = screen.top + archiveTop
            val archiveScreenBottom = archiveScreenTop + archiveHeight
            assertTrue("Archive viewport must be nonempty: $viewport", viewport.height() > 0)
            assertTrue("Archive viewport exceeds visible host: $archiveScreenTop..$archiveScreenBottom vs $viewport",
                archiveScreenTop >= viewport.top - 1f && archiveScreenBottom <= viewport.bottom + 1f)
            assertTrue("$tag clipped: $actualTop..$actualBottom vs $viewport (clippedHeight=$clippedHeight)",
                actualTop >= viewport.top - 1f && actualBottom <= viewport.bottom + 1f &&
                    clippedHeight >= targetHeight - 1f)
        }
    }

    private data class ArchiveGeometry(
        val value: Float,
        val maxValue: Float,
        val appBarOffset: Int?,
        val targetY: Float,
        val viewport: Rect,
    )

    private fun captureArchiveGeometry(
        scenario: ActivityScenario<SettingsActivity>,
        tag: String,
        stage: String,
    ): ArchiveGeometry? = try {
        compose.waitForIdle()
        val archive = compose.onNodeWithTag("whats_new_archive").fetchSemanticsNode()
        val target = compose.onNodeWithTag(tag).fetchSemanticsNode()
        val axis = compose.runOnIdle {
            val range = checkNotNull(archive.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
            val value = range.value()
            val maxValue = range.maxValue()
            Log.i(ARCHIVE_DIAG_TAG, "$stage semantic-scroll value=$value maxValue=$maxValue reverse=${range.reverseScrolling} " +
                "archiveBoundsInRoot=${archive.boundsInRoot} archivePositionInRoot=${archive.positionInRoot} archiveSize=${archive.size} " +
                "targetBoundsInRoot=${target.boundsInRoot} targetPositionInRoot=${target.positionInRoot} targetSize=${target.size}")
            Triple(value, maxValue, target.positionInRoot.y)
        }
        var geometry: ArchiveGeometry? = null
        scenario.onActivity { activity ->
            val appBar = activity.appBar
            val behavior = (appBar.layoutParams as? CoordinatorLayout.LayoutParams)?.behavior as? AppBarLayout.Behavior
            val offset = behavior?.topAndBottomOffset
            val fragmentView = checkNotNull(activity.supportFragmentManager.findFragmentById(R.id.container)?.view)
            val window = Rect().also(activity.window.decorView::getWindowVisibleDisplayFrame)
            val viewport = archiveTouchViewport(activity)
            Log.i(ARCHIVE_DIAG_TAG, "$stage appBarOffset=$offset appBarTop=${appBar.top} appBarBottom=${appBar.bottom} " +
                "appBarRange=${appBar.totalScrollRange} appBarScreen=${screenBounds(appBar)} " +
                "fragmentScreen=${screenBounds(fragmentView)} windowScreen=$window touchViewportScreen=$viewport " +
                "bottomInset=${activity.systemBarsBottomPx} hasWindowFocus=${activity.window.decorView.hasWindowFocus()}")
            geometry = ArchiveGeometry(axis.first, axis.second, offset, axis.third, viewport)
        }
        geometry
    } catch (error: Exception) {
        Log.w(ARCHIVE_DIAG_TAG, "$stage geometry unavailable", error)
        null
    } catch (error: AssertionError) {
        Log.w(ARCHIVE_DIAG_TAG, "$stage geometry unavailable", error)
        null
    }

    private fun screenBounds(view: View): Rect {
        val origin = IntArray(2)
        view.getLocationOnScreen(origin)
        return Rect(origin[0], origin[1], origin[0] + view.width, origin[1] + view.height)
    }

    private fun archiveTouchViewport(scenario: ActivityScenario<SettingsActivity>): Rect {
        val result = Rect()
        scenario.onActivity { result.set(archiveTouchViewport(it)) }
        return result
    }

    private fun archiveTouchViewport(activity: SettingsActivity): Rect {
        val view = checkNotNull(activity.supportFragmentManager.findFragmentById(R.id.container)?.view)
        val local = Rect()
        if (!view.getLocalVisibleRect(local)) return Rect()
        val screen = screenBounds(view)
        local.offset(screen.left, screen.top)
        val window = Rect().also(activity.window.decorView::getWindowVisibleDisplayFrame)
        if (!local.intersect(window)) return Rect()
        val appBar = screenBounds(activity.appBar)
        if (appBar.left < local.right && appBar.right > local.left && appBar.bottom > local.top) {
            local.top = minOf(local.bottom, appBar.bottom)
        }
        return local
    }

    private fun captureArchiveScreenshot(stage: String) {
        try {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                // Existing runtime collector pulls this Downloads tree even after AGP uninstall.
                val name = "archive-${SystemClock.elapsedRealtime()}-$stage.png"
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/miyorare-navigation-motion/dossier-archive/")
                }
                val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
                try {
                    checkNotNull(resolver.openOutputStream(uri, "w")).use {
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } catch (error: Exception) {
                    resolver.delete(uri, null, null)
                    throw error
                }
                Log.i(ARCHIVE_DIAG_TAG, "$stage screenshot=$name")
            } finally {
                bitmap.recycle()
            }
        } catch (error: Exception) {
            Log.w(ARCHIVE_DIAG_TAG, "$stage screenshot unavailable", error)
        }
    }

    private companion object {
        const val ARCHIVE_DIAG_TAG = "DossierArchiveDiag"
    }
}
