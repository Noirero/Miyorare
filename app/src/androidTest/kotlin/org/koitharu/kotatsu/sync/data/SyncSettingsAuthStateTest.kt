package org.koitharu.kotatsu.sync.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncSettingsAuthStateTest {

	private val context: Context = ApplicationProvider.getApplicationContext()

	@Before
	fun resetSyncPreferences() {
		context.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().clear().commit()
	}

	@Test
	fun authorizationPausePersistsUntilForegroundRecoveryOrSignOut() {
		val first = SyncSettings(context)
		first.accountEmail = "reader@example.com"
		first.isAuthorizationRequired = true

		val afterRestart = SyncSettings(context)
		assertTrue(afterRestart.hasAccountMetadata)
		assertTrue(afterRestart.isAuthorizationRequired)

		afterRestart.clearAccount()

		val afterSignOut = SyncSettings(context)
		assertFalse(afterSignOut.hasAccountMetadata)
		assertFalse(afterSignOut.isAuthorizationRequired)
	}

	@Test
	fun browserUpgradeRequiresGoogleSignInAndPreservesSyncState() {
		val first = SyncSettings(context)
		first.accountEmail = "reader@example.com"
		first.accountName = "Reader"
		first.accountPhotoUrl = "https://example.com/photo"
		first.isAuthorizationRequired = true
		first.intervalMinutes = 720
		first.lastSyncTimestamp = 123L
		first.lastSyncedFeedIds = setOf("feed")
		first.configHash = "config"
		val device = first.deviceId
		val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
		check(prefs.edit().putString("auth_mode", "BROWSER_TEMPORARY").commit())

		val afterRestart = SyncSettings(context)
		assertFalse(afterRestart.hasAccountMetadata)
		assertNull(afterRestart.accountName)
		assertNull(afterRestart.accountPhotoUrl)
		assertFalse(afterRestart.isAuthorizationRequired)
		assertFalse(prefs.contains("auth_mode"))
		assertEquals(720, afterRestart.intervalMinutes)
		assertEquals(123L, afterRestart.lastSyncTimestamp)
		assertEquals(setOf("feed"), afterRestart.lastSyncedFeedIds)
		assertEquals("config", afterRestart.configHash)
		assertEquals(device, afterRestart.deviceId)
		val persisted = prefs.all
		assertFalse(persisted.keys.any { it.contains("access_token", ignoreCase = true) })
		assertFalse(persisted.keys.any { it.contains("refresh_token", ignoreCase = true) })
		assertFalse(persisted.keys.any { it.contains("code_verifier", ignoreCase = true) })
		afterRestart.accountEmail = "google@example.com"
		assertEquals("google@example.com", SyncSettings(context).accountEmail)
	}

	@Test
	fun existingGoogleSignInRetainsAccountAndAuthorizationPause() {
		val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
		check(prefs.edit().putString("auth_mode", "GMS").putString("account_email", "reader@example.com")
			.putBoolean("authorization_required", true).commit())
		val settings = SyncSettings(context)
		assertEquals("reader@example.com", settings.accountEmail)
		assertTrue(settings.isAuthorizationRequired)
		assertFalse(prefs.contains("auth_mode"))
	}
}
