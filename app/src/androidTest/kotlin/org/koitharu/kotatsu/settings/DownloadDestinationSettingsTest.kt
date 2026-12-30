package org.koitharu.kotatsu.settings

import android.content.Intent
import android.view.WindowManager
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.google.android.material.bottomnavigation.BottomNavigationView
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.favourites.ui.PrivateWorkspaceFragment
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.settings.storage.MangaDirectorySelectDialog
import java.io.File
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidTest
class DownloadDestinationSettingsTest {

	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	@Inject lateinit var destinations: DownloadDestinationStore
	@Inject lateinit var storage: LocalStorageManager
	@Inject lateinit var security: PrivateFavouritesSecurityStore
	@Inject lateinit var session: PrivateFavouritesSession
	@Inject @BaseHttpClient lateinit var baseHttpClient: Provider<OkHttpClient>

	@Before fun setUp() {
		// HiltTestApplication replaces the production Configuration.Provider.
		if (!WorkManager.isInitialized()) {
			val context = InstrumentationRegistry.getInstrumentation().targetContext
			WorkManager.initialize(context, Configuration.Builder().build())
		}
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			hilt.inject()
		}
		// Production warms the network singleton off-main; HiltTestApplication does not.
		runBlocking { withContext(Dispatchers.IO) { baseHttpClient.get() } }
	}

	@Test fun configuredDestinationRefreshesAndRemainsVisibleAfterReopenWhenUnavailable() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val key = AppSettings.KEY_LOCAL_STORAGE
		val previous = prefs.getString(key, null)
		val fixture = File(context.cacheDir, "download-settings-${System.nanoTime()}")
		val available = File(fixture, "available")
		val changed = File(fixture, "changed")
		val intent = Intent(context, SettingsActivity::class.java).setAction(AppRouter.ACTION_MANAGE_DOWNLOADS)
		try {
			check(available.mkdirs())
			check(changed.mkdirs())
			prefs.edit(commit = true) { putString(key, available.path) }
			val availableSummary = runBlocking { storage.getDirectoryDisplayName(available, isFullPath = true) }
			val changedSummary = context.getString(R.string.download_destination_summary_unavailable, changed.path)
			ActivityScenario.launch<SettingsActivity>(intent).use {
				awaitSummary(availableSummary)
				assertEquals(available, destinations.effectiveRoot(FavouriteSpace.NORMAL))
				// Simulate a selected directory becoming unavailable, without a real SD card.
				check(changed.delete())
				// Write the same destination preference used by Settings; do not exercise the OS picker.
				prefs.edit(commit = true) { putString(key, changed.path) }
				awaitSummary(changedSummary)
				assertEquals(changed, destinations.effectiveRoot(FavouriteSpace.NORMAL))
			}
			ActivityScenario.launch<SettingsActivity>(intent).use {
				awaitSummary(changedSummary)
				assertEquals(changed, destinations.effectiveRoot(FavouriteSpace.NORMAL))
			}
		} finally {
			prefs.edit(commit = true) { if (previous == null) remove(key) else putString(key, previous) }
			fixture.deleteRecursively()
		}
	}

	@Test fun normalSettingsWarningTracksEffectiveRootsWithoutChangingDestinations() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val normalKey = AppSettings.KEY_LOCAL_STORAGE
		val privateKey = DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT
		val previous = listOf(normalKey, privateKey).associateWith { prefs.getString(it, null) }
		val fixture = File(context.cacheDir, "download-warning-${System.nanoTime()}")
		val normal = File(fixture, "manga")
		val separate = File(fixture, "manga-private")
		val nested = File(normal, "private")
		val warning = context.getString(R.string.download_destination_detection_warning)
		val intent = Intent(context, SettingsActivity::class.java).setAction(AppRouter.ACTION_MANAGE_DOWNLOADS)
		try {
			check(nested.mkdirs())
			check(separate.mkdirs())
			prefs.edit(commit = true) {
				putString(normalKey, normal.path)
				putString(privateKey, normal.path)
			}
			ActivityScenario.launch<SettingsActivity>(intent).use {
				awaitSummary(warning)
				assertWarningBelowFolder(warning)
				val warningBounds = compose.onNodeWithText(warning).getUnclippedBoundsInRoot()
				val formatBounds = compose.onNodeWithText(context.getString(R.string.preferred_download_format))
					.getUnclippedBoundsInRoot()
				assertTrue("Warning must end before the next settings row: $warningBounds / $formatBounds",
					warningBounds.bottom <= formatBounds.top)
				compose.onNodeWithText(context.getString(R.string.manga_save_location)).performScrollTo().performClick()
				val sharedWarning = context.getString(R.string.download_destination_shared_detection_warning)
				awaitSummary(sharedWarning)
				compose.onNodeWithText(sharedWarning).performScrollTo().assertIsDisplayed()
				compose.onNodeWithText(context.getString(R.string.download_destination_same_warning)).assertDoesNotExist()
				compose.onNodeWithText(context.getString(android.R.string.cancel))
					.performScrollTo().performClick()
				assertEquals(normal, destinations.effectiveRoot(FavouriteSpace.NORMAL))
				assertEquals(normal, destinations.effectiveRoot(FavouriteSpace.PRIVATE))
				prefs.edit(commit = true) { putString(privateKey, separate.path) }
				val nodes = compose.onAllNodes(hasText(warning), useUnmergedTree = true)
				compose.waitUntil(timeoutMillis = 10_000) { nodes.fetchSemanticsNodes().isEmpty() }
				assertEquals(separate, destinations.effectiveRoot(FavouriteSpace.PRIVATE))
				prefs.edit(commit = true) { putString(privateKey, nested.path) }
				awaitSummary(warning)
				assertEquals(nested, destinations.effectiveRoot(FavouriteSpace.PRIVATE))
				prefs.edit(commit = true) { remove(privateKey) }
				awaitSummary(warning)
				assertEquals(normal, destinations.effectiveRoot(FavouriteSpace.PRIVATE))
				assertEquals(null, destinations.configuredRoot(FavouriteSpace.PRIVATE))
			}
		} finally {
			prefs.edit(commit = true) {
				previous.forEach { (key, value) -> if (value == null) remove(key) else putString(key, value) }
			}
			fixture.deleteRecursively()
		}
	}

	@Test fun privateSettingsOpensPrivateDestinationAndRefreshesWhenFollowingNormal() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val normalKey = AppSettings.KEY_LOCAL_STORAGE
		val privateKey = DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT
		val legacyKey = "private_download_legacy_roots"
		val previous = listOf(normalKey, privateKey).associateWith { prefs.getString(it, null) }
		val previousLegacy = prefs.getStringSet(legacyKey, null)?.toSet()
		val previousProtection = security.protection
		val previousScreenshots = security.allowPrivateScreenshots
		val wasUnlocked = session.isUnlocked.value
		val fixture = File(context.cacheDir, "private-download-settings-${System.nanoTime()}")
		val normal = File(fixture, "normal")
		val privateRoot = File(fixture, "unavailable-private")
		val intent = Intent(context, FavouritesActivity::class.java)
			.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
		try {
			check(normal.mkdirs())
			security.protection = PrivateFavouritesProtection.BIOMETRIC
			security.allowPrivateScreenshots = false
			session.unlock()
			prefs.edit(commit = true) {
				putString(normalKey, normal.path)
				putString(privateKey, privateRoot.path)
			}
			val privateSummary = context.getString(R.string.download_destination_summary_unavailable, privateRoot.path)
			val normalSummary = runBlocking { storage.getDirectoryDisplayName(normal, isFullPath = true) }
			ActivityScenario.launch<FavouritesActivity>(intent).use { scenario ->
				scenario.onActivity {
					it.findViewById<BottomNavigationView>(R.id.private_workspace_navigation).selectedItemId = R.id.private_nav_settings
				}
				awaitSummary(privateSummary)
				compose.onNodeWithText(context.getString(R.string.manga_save_location)).performScrollTo().performClick()
				awaitSummary(context.getString(R.string.download_destination_preview, privateRoot.path))
				scenario.onActivity {
					val workspace = it.supportFragmentManager.findFragmentById(R.id.container) as PrivateWorkspaceFragment
					val settings = workspace.childFragmentManager.primaryNavigationFragment as PrivateFavouritesSettingsFragment
					val dialog = settings.childFragmentManager.fragments.filterIsInstance<MangaDirectorySelectDialog>().single()
					val window = checkNotNull(dialog.dialog?.window)
					assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
					// Exercise the real dialog under a compact viewport, not a mock layout.
					val compactHeight = (480 * it.resources.displayMetrics.density).toInt()
					val height = minOf(window.decorView.height, compactHeight)
					check(height > 0)
					window.setLayout(window.attributes.width, height)
				}
				compose.onNodeWithText(context.getString(R.string.download_destination_normal))
					.performScrollTo().assertIsDisplayed().performTouchInput { click() }
				awaitSummary(context.getString(R.string.download_destination_preview, normal.path))
				assertEquals(privateRoot, destinations.effectiveRoot(FavouriteSpace.PRIVATE))
				compose.onNodeWithText(context.getString(R.string.download_destination_private))
					.performScrollTo().assertIsDisplayed().performTouchInput { click() }
				awaitSummary(context.getString(R.string.download_destination_preview, privateRoot.path))
				// Bottom actions must be reachable, even when the unavailable root and warnings
				// make the content taller than the dialog window. Do not launch the OS picker.
				compose.onNodeWithText(context.getString(R.string.pick_custom_directory))
					.performScrollTo().assertIsDisplayed().assertHasClickAction()
				compose.onNodeWithText(context.getString(android.R.string.cancel))
					.performScrollTo().assertIsDisplayed().assertHasClickAction()
				val followNormal = compose.onNodeWithText(context.getString(R.string.download_destination_private_use_normal))
				followNormal.performScrollTo().assertIsDisplayed().assertHasClickAction()
				val bounds = followNormal.fetchSemanticsNode().boundsInRoot
				assertTrue("Follow Normal must have a nonzero hit area", bounds.width > 0f && bounds.height > 0f)
				followNormal.performTouchInput { click() }
				val followWarning = context.getString(R.string.download_destination_follow_warning)
				awaitSummary(followWarning)
				compose.onNodeWithText(followWarning).performScrollTo().assertIsDisplayed()
				compose.onNodeWithText(context.getString(R.string.download_destination_private_follows_normal))
					.assertDoesNotExist()
				assertEquals(null, destinations.configuredRoot(FavouriteSpace.PRIVATE))
				assertEquals(normal, destinations.effectiveRoot(FavouriteSpace.PRIVATE))
				compose.onNodeWithText(context.getString(android.R.string.cancel))
					.performScrollTo().assertIsDisplayed().performTouchInput { click() }
				awaitSummary(normalSummary)
				val warning = context.getString(R.string.download_destination_detection_warning)
				awaitSummary(warning)
				assertWarningBelowFolder(warning)
				val warningBounds = compose.onNodeWithText(warning).getUnclippedBoundsInRoot()
				val nextBounds = compose.onNodeWithText(context.getString(R.string.private_favourites_include_backup))
					.getUnclippedBoundsInRoot()
				assertTrue("Private warning must end before the next settings row: $warningBounds / $nextBounds",
					warningBounds.bottom <= nextBounds.top)
				compose.onNodeWithText(privateSummary).assertDoesNotExist()
				assertEquals(normal, destinations.effectiveRoot(FavouriteSpace.NORMAL))
				assertEquals(normal, destinations.effectiveRoot(FavouriteSpace.PRIVATE))
				assertEquals(null, destinations.configuredRoot(FavouriteSpace.PRIVATE))
			}
		} finally {
			prefs.edit(commit = true) {
				previous.forEach { (key, value) -> if (value == null) remove(key) else putString(key, value) }
				if (previousLegacy == null) remove(legacyKey) else putStringSet(legacyKey, previousLegacy)
			}
			security.protection = previousProtection
			security.allowPrivateScreenshots = previousScreenshots
			if (wasUnlocked) session.unlock() else session.lock()
			fixture.deleteRecursively()
		}
	}

	// Text presence is insufficient: the previous Box layout rendered both children at the same origin.
	private fun assertWarningBelowFolder(warning: String) {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val warningNode = compose.onNodeWithText(warning)
		warningNode.performScrollTo().assertIsDisplayed()
		val warningBounds = warningNode.getUnclippedBoundsInRoot()
		val folderBounds = compose.onNodeWithText(context.getString(R.string.manga_save_location))
			.getUnclippedBoundsInRoot()
		assertTrue("Expected nonempty layout bounds", folderBounds.bottom - folderBounds.top > 0.dp && warningBounds.bottom - warningBounds.top > 0.dp)
		assertTrue("Warning must be below the folder row: $folderBounds / $warningBounds",
			folderBounds.bottom <= warningBounds.top)
	}

	private fun awaitSummary(expected: String) {
		val summary = compose.onAllNodes(hasText(expected), useUnmergedTree = true)
		compose.waitUntil(timeoutMillis = 10_000) { summary.fetchSemanticsNodes().isNotEmpty() }
	}
}
