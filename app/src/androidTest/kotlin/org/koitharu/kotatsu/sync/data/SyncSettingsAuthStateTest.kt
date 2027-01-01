package org.koitharu.kotatsu.sync.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.prefs.IsolatedPreferencesContext
import org.koitharu.kotatsu.sync.domain.DriveDeletion
import org.koitharu.kotatsu.sync.domain.DriveOperations
import org.koitharu.kotatsu.sync.domain.SyncResult

@RunWith(AndroidJUnit4::class)
class SyncSettingsAuthStateTest {

	private val app: Context = ApplicationProvider.getApplicationContext()
	private val original = app.getSharedPreferences("sync", Context.MODE_PRIVATE).all
	private val context = IsolatedPreferencesContext(app)

	@After
	fun closePreferences() {
		context.close()
		assertEquals(original, app.getSharedPreferences("sync", Context.MODE_PRIVATE).all)
	}

	private val settings by lazy {
		SyncSettings(context).apply {
			lastSyncTimestamp = 123L
			configRevision = 42L
			configHash = "saved"
		}
	}

	private fun assertMetadata(reset: Boolean) {
		val persisted = SyncSettings(context)
		assertEquals(if (reset) 0L else 123L, persisted.lastSyncTimestamp)
		assertEquals(if (reset) 0L else 42L, persisted.configRevision)
		assertEquals(if (reset) null else "saved", persisted.configHash)
	}

	private class Drive {
		val files = linkedSetOf("a", "b", "c")
		val requests = mutableListOf<String>()
		var denyFirst = false
		var firstPage: String? = null
		var verification: String? = null
		var onVerify: () -> Unit = {}
		private var searches = 0

		val api = GoogleDriveApi(httpClient = OkHttpClient.Builder().addInterceptor { chain ->
			val request = chain.request()
			val url = request.url
			var code = 200
			val body = if (request.method == "DELETE") {
				val id = url.pathSegments.last()
				requests += "delete:$id"
				code = when {
					denyFirst && id == "a" -> 403
					!files.remove(id) || id == "c" -> 404
					else -> 204
				}
				if (code == 403) "sensitive@example.invalid" else ""
			} else {
				check(url.queryParameter("spaces") == "appDataFolder")
				check(url.queryParameter("q") == "name = 'miyorare_sync.json' and trashed = false")
				val page = url.queryParameter("pageToken")
				requests += "list:$page"
				if (page == null && ++searches == 2) onVerify()
				val first = page == null
				val split = if (searches == 1) 2 else 0
				val ids = if (first) files.take(split) else files.drop(split)
				val rows = ids.joinToString { """{"name":"miyorare_sync.json","id":"$it"}""" }
				val next = if (first) ""","nextPageToken":"page+2" """ else ""
				val override = when {
					searches == 1 && first -> firstPage
					searches == 2 && !first -> verification
					else -> null
				}
				override ?: """{"files":[$rows]$next}"""
			}
			Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
				.message("fixture").body(body.toResponseBody()).build()
		}.build())
	}

	@Test
	fun partialDeleteChecksEveryPageAndKeepsMetadata() = runBlocking {
		val drive = Drive().apply { denyFirst = true }
		val result = DriveOperations(drive.api, settings).delete { "fixture" }
		assertEquals(DriveDeletion.Remaining(1), result)
		assertEquals(setOf("a"), drive.files)
		assertEquals(listOf("list:null", "list:page+2", "delete:a", "delete:b", "delete:c",
			"list:null", "list:page+2"), drive.requests)
		assertMetadata(reset = false)
	}

	@Test
	fun deletionRejectsMigrationFilesAndDetectsNewSnapshots() = runBlocking {
		val archive = Drive().apply {
			firstPage = """{"files":[{"id":"archive","name":"old_sync.json"}]}"""
		}
		assertEquals(DriveDeletion.Unverified, DriveOperations(archive.api, settings).delete { "fixture" })
		assertEquals(listOf("list:null"), archive.requests)
		assertMetadata(reset = false)

		val changed = Drive().apply { onVerify = { files.addAll(listOf("new1", "new2")) } }
		assertEquals(DriveDeletion.Remaining(2), DriveOperations(changed.api, settings).delete { "fixture" })
		assertEquals(setOf("new1", "new2"), changed.files)
		assertMetadata(reset = false)
	}

	@Test
	fun unverifiedDeletionNeverResetsMetadata() = runBlocking {
		for (body in listOf("", "{}", """{"files":[],"incompleteSearch":true}""",
			"""{"files":[],"nextPageToken":"page+2"}""",
			"""{"files":[{"id":"archive","name":"old_sync.json"}]}""")) {
			val drive = Drive().apply { verification = body }
			assertEquals(DriveDeletion.Unverified, DriveOperations(drive.api, settings).delete { "fixture" })
			assertTrue(drive.files.isEmpty())
			assertMetadata(reset = false)
		}
		val denied = Drive().apply { denyFirst = true; onVerify = { files.clear() } }
		assertEquals(DriveDeletion.Unverified, DriveOperations(denied.api, settings).delete { "fixture" })
		assertTrue(denied.files.isEmpty())
		assertMetadata(reset = false)
	}

	@Test
	fun deleteWaitsForUploadAndBlocksWritesThroughVerification() = runBlocking {
		val drive = Drive()
		val operations = DriveOperations(drive.api, settings)
		val upload = CompletableDeferred<Unit>()
		val verifying = CompletableDeferred<Unit>()
		val finish = CompletableDeferred<Unit>()
		drive.onVerify = {
			verifying.complete(Unit)
			runBlocking { withTimeout(10_000) { finish.await() } }
		}
		val active = async(start = CoroutineStart.UNDISPATCHED) {
			operations.sync {
				upload.await()
				drive.files.add("uploaded")
				SyncResult.Success
			}
		}
		var requestedToken = false
		val deletion = async(start = CoroutineStart.UNDISPATCHED) {
			operations.delete {
				requestedToken = true
				"fixture"
			}
		}
		try {
			assertFalse(requestedToken)
			assertTrue(drive.requests.isEmpty())
			assertTrue(operations.isDeleting.value)
			upload.complete(Unit)
			assertEquals(SyncResult.Success, active.await())
			withTimeout(10_000) { verifying.await() }
			assertMetadata(reset = false)
			val overlap = operations.sync {
				drive.files.add("recreated")
				SyncResult.Success
			}
			assertTrue(overlap is SyncResult.Error && !overlap.retryable)
		} finally {
			upload.complete(Unit)
			finish.complete(Unit)
		}
		assertEquals(DriveDeletion.Deleted, deletion.await())
		assertTrue(drive.files.isEmpty())
		assertTrue("delete:uploaded" in drive.requests)
		assertFalse(operations.isDeleting.value)
		assertMetadata(reset = true)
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
	fun normalFeedBaselineIsSeparateFromOldKeysAndClearedOnSignOut() {
		val settings = SyncSettings(context)
		settings.lastSyncedFeedIds = setOf("old:chapter")
		assertTrue(settings.syncedNormalEvents.isEmpty())
		settings.syncedNormalEvents = setOf("event")
		assertEquals(setOf("event"), SyncSettings(context).syncedNormalEvents)
		assertEquals(setOf("old:chapter"), settings.lastSyncedFeedIds)
		settings.clearAccount()
		assertTrue(SyncSettings(context).syncedNormalEvents.isEmpty())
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
