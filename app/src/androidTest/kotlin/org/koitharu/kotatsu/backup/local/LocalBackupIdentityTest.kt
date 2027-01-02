package org.koitharu.kotatsu.backup.local

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.MihonBackupExporter
import org.koitharu.kotatsu.backup.MihonBackupManager
import org.koitharu.kotatsu.backup.RestoreWriteState
import org.koitharu.kotatsu.backup.MihonRestoreTarget
import org.koitharu.kotatsu.backup.model.MihonBackup
import org.koitharu.kotatsu.backup.model.MihonBackupExtensionRepo
import org.koitharu.kotatsu.backup.model.MihonBackupPreference
import org.koitharu.kotatsu.backup.model.MihonBackupManga
import org.koitharu.kotatsu.backup.model.MihonBackupCategory
import org.koitharu.kotatsu.backup.model.MihonBackupChapter
import org.koitharu.kotatsu.backup.model.MihonBackupHistory
import org.koitharu.kotatsu.backup.model.MihonBackupSourcePreferences
import org.koitharu.kotatsu.backup.model.MihonBackupSource
import org.koitharu.kotatsu.backup.model.MihonBackupTracking
import org.koitharu.kotatsu.backup.model.MihonBooleanPreferenceValue
import org.koitharu.kotatsu.backup.model.MihonIntPreferenceValue
import org.koitharu.kotatsu.backup.model.MihonStringPreferenceValue
import org.koitharu.kotatsu.core.prefs.RestoredPreferencePolicy
import org.koitharu.kotatsu.scrobbling.discord.DiscordActivity
import org.koitharu.kotatsu.scrobbling.discord.DiscordMemberDisplay
import org.koitharu.kotatsu.scrobbling.discord.DiscordRestore
import org.koitharu.kotatsu.core.prefs.SourceSettings
import org.koitharu.kotatsu.core.util.ext.putAll
import org.koitharu.kotatsu.mihon.model.mihonMangaId
import org.koitharu.kotatsu.mihon.model.MihonLoadResult
import org.koitharu.kotatsu.mihon.model.toManga
import org.koitharu.kotatsu.mihon.model.toMangaChapter
import org.koitharu.kotatsu.mihon.MihonNovelIdentityRegistry
import org.koitharu.kotatsu.mihon.createMihonExtensionFacade
import org.koitharu.kotatsu.mihon.MihonExtensionLoader
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.readerjourney.domain.ReaderProfileStore
import org.koitharu.kotatsu.readerjourney.data.ReaderJourneyChapterEntity
import org.koitharu.kotatsu.settings.sources.catalog.ExtensionStoreRegistry
import org.koitharu.kotatsu.settings.sources.catalog.RecommendedExtensionRef
import org.koitharu.kotatsu.settings.sources.catalog.collectRecommendedExtensionRefs
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.backup.local.data.LocalBackupRepository
import org.koitharu.kotatsu.backup.local.data.PrivateRestoreProgress
import org.koitharu.kotatsu.backup.local.data.PrivateRestoreStage
import org.koitharu.kotatsu.backup.local.data.model.CategorySetBackup
import org.koitharu.kotatsu.backup.local.data.GuardedAutoBackupAgent
import org.koitharu.kotatsu.backup.local.data.RestoredTrackerProgress
import org.koitharu.kotatsu.backup.local.data.model.MangaBackup
import org.koitharu.kotatsu.backup.local.data.model.PrivateCategoryBackup
import org.koitharu.kotatsu.backup.local.data.model.PrivateFavouriteItemBackup
import org.koitharu.kotatsu.backup.local.data.model.PrivateFavouritesBackup
import org.koitharu.kotatsu.backup.local.data.model.BackupPrimitive
import org.koitharu.kotatsu.backup.local.data.model.BookmarkBackup
import org.koitharu.kotatsu.backup.local.data.model.HistoryBackup
import org.koitharu.kotatsu.backup.local.data.model.MangaWithChaptersBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderJourneyBackup
import org.koitharu.kotatsu.backup.local.domain.BackupSection
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.bookmarks.data.BookmarkEntity
import org.koitharu.kotatsu.core.db.entity.ChapterEntity
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.db.entity.MangaPrefsEntity
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.IsolatedPreferencesContext
import org.koitharu.kotatsu.core.prefs.chapterReadKey
import org.koitharu.kotatsu.core.prefs.portableSettings
import org.koitharu.kotatsu.details.data.ChapterProgressEntity
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.ui.mapChapters
import org.koitharu.kotatsu.favourites.domain.FavouriteUnreadCounter
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.stats.data.StatsEntity
import org.koitharu.kotatsu.stats.data.StatsRepository
import org.koitharu.kotatsu.stats.ui.StatsViewModel
import org.koitharu.kotatsu.sync.data.model.SyncFavourite
import org.koitharu.kotatsu.sync.data.model.SyncFeedEntry
import org.koitharu.kotatsu.sync.data.model.SyncTrack
import org.koitharu.kotatsu.sync.data.model.SyncConfig
import org.koitharu.kotatsu.sync.data.model.SyncMangaPrefs
import org.koitharu.kotatsu.details.data.ChapterPersonalEntity
import org.koitharu.kotatsu.sync.data.SyncSettings
import org.koitharu.kotatsu.sync.data.model.SyncContent
import org.koitharu.kotatsu.sync.data.model.SyncHistory
import org.koitharu.kotatsu.sync.data.model.SyncSnapshot
import org.koitharu.kotatsu.sync.domain.GoogleDriveSyncRepository
import org.koitharu.kotatsu.sync.domain.SyncMerger
import org.koitharu.kotatsu.sync.domain.driveExportOwners
import org.koitharu.kotatsu.sync.domain.encodeDrivePayload
import org.koitharu.kotatsu.sync.domain.expandFavouriteDeletions
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import org.koitharu.kotatsu.tracker.data.HeldFeedRow
import org.koitharu.kotatsu.tracker.domain.LegacyFeedReview
import org.koitharu.kotatsu.tracker.domain.ReviewDecision
import org.koitharu.kotatsu.tracker.domain.ReviewResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class LocalBackupIdentityTest {

	@get:Rule
	var hiltRule = HiltAndroidRule(this)

	@Inject
	lateinit var repository: LocalBackupRepository

	@Inject
	lateinit var mihonBackupManagerProvider: Provider<MihonBackupManager>

	@Inject lateinit var mihonExporter: Provider<MihonBackupExporter>

	@Inject
	lateinit var database: MangaDatabase

	private val securityContext = IsolatedPreferencesContext(InstrumentationRegistry.getInstrumentation().targetContext)
	@BindValue @JvmField val privateSecurity = PrivateFavouritesSecurityStore(securityContext)
	@Inject lateinit var sessions: Provider<PrivateFavouritesSession>
	private var zipSession: PrivateFavouritesSession? = null

	private fun unlockZipSession(): PrivateFavouritesSession {
		if (zipSession == null) {
			privateSecurity.protection = PrivateFavouritesProtection.BIOMETRIC
			InstrumentationRegistry.getInstrumentation().runOnMainSync { zipSession = sessions.get() }
		}
		return checkNotNull(zipSession).also { it.unlock() }
	}

	private fun zipGrant() = privateSecurity.Change(unlockZipSession().Access())

	@Inject
	lateinit var appSettings: AppSettings

	@Inject
	lateinit var mihonExtensionManager: MihonExtensionManager

	@Inject
	lateinit var mihonExtensionLoader: MihonExtensionLoader

	@Inject
	lateinit var extensionStoreRegistry: ExtensionStoreRegistry

	@Inject
	lateinit var favouriteContentTypeStore: FavouriteContentTypeStore

	@Inject lateinit var statsProvider: Provider<StatsRepository>
	@Inject lateinit var profileStore: ReaderProfileStore
	@Inject lateinit var favourites: FavouritesRepository
	@Inject lateinit var drive: GoogleDriveSyncRepository
	private var originalPrivateBackup: Boolean? = null

	@Before
	fun setUp() {
		// Shard runs may start with this class: the Hilt graph needs WorkManager,
		// which HiltTestApplication does not initialize.
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		if (!WorkManager.isInitialized()) {
			WorkManager.initialize(context, Configuration.Builder().build())
		}
		hiltRule.inject()
		database.clearAllTables()
		originalPrivateBackup = privateSecurity.includePrivateInBackup
		if (privateSecurity.includePrivateInBackup) privateSecurity.includePrivateInBackup = false
	}

	@After
	fun restorePrivateBackupSetting() {
		zipSession?.let { session ->
			InstrumentationRegistry.getInstrumentation().runOnMainSync {
				session.lock()
				ProcessLifecycleOwner.get().lifecycle.removeObserver(session)
			}
		}
		originalPrivateBackup?.let {
			if (privateSecurity.includePrivateInBackup != it) privateSecurity.includePrivateInBackup = it
			assertEquals(it, privateSecurity.includePrivateInBackup)
		}
		securityContext.close()
	}

	// Both memberships are active. Only the History row determines who owns the cursor.
	private suspend fun seedHistoryOwners(base: Long): List<HistoryEntity> {
		val categories = database.getFavouriteCategoriesDao()
		val normal = categories.insert(category("Shelf $base", 1))
		val hidden = categories.insert(category("Hidden $base", 2, FavouriteSpace.PRIVATE))
		return (0..6).map { index ->
			val id = base + index
			database.getMangaDao().upsert(manga(id, "Fixture", "/title/$id"))
			database.getFavouritesDao().upsert(FavouriteEntity(id, normal, index, false, 1, 0))
			database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(id, hidden, index, false, 1, 0))
			val row = HistoryEntity(id, 10, 20, 12, 7, .25f, .5f, if (index == 1 || index == 3) 30 else 0,
				15, if (index < 2) 1 else 0)
			// 4 and 6 have no cursor; 5 is a valid Normal update, including on the tracker path.
			if (index != 4 && index != 6) database.getHistoryDao().insert(row)
			row
		}
	}

	private fun historyPayload(rows: List<HistoryEntity>) = rows.mapIndexed { index, row ->
		val id = row.mangaId
		val claim = if (index in 2..4) ""","space":1""" else ""
		val title = """{"id":$id,"title":"Fixture","url":"/title/$id","public_url":"/title/$id","cover_url":"","source":"MIHON_123"}"""
		"""{"manga_id":$id,"created_at":40,"updated_at":50,"chapter_id":${if (index == 5) 12 else 19},"page":99,"scroll":1,"percent":0.75,"chapters":21,"deleted_at":0,"manga":$title$claim}"""
	}.joinToString(prefix = "[", postfix = "]")

	private suspend fun assertHistoryOwners(rows: List<HistoryEntity>) {
		val dao = database.getHistoryDao()
		for ((index, row) in rows.withIndex()) {
			val expected = when (index) {
				4 -> null
				5 -> row.copy(updatedAt = 50, page = 99, scroll = 1f, percent = .75f, chaptersCount = 21)
				6 -> HistoryEntity(row.mangaId, 40, 50, 19, 99, 1f, .75f, 0, 21, space = 0)
				else -> row
			}
			assertEquals(expected, dao.findIncludingDeleted(row.mangaId, row.space))
			if (index < 2) {
				// Legacy imports without space create a separate Normal visit, even beside a Private tombstone.
				assertEquals(HistoryEntity(row.mangaId, 40, 50, 19, 99, 1f, .75f, 0, 21, 0),
					dao.find(row.mangaId, 0))
			}
			if (row.deletedAt != 0L) assertNull(dao.find(row.mangaId, row.space))
		}
	}

	@Test
	fun zipHistoryRejectsForeignOwnersWithAndWithoutTrackerLinks() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = context.getSharedPreferences("restored_tracker_links", Context.MODE_PRIVATE)
		val keys = (93200L..93206L).map { it.toString() }
		val original = keys.associateWith { prefs.getStringSet(it, null)?.toSet() }
		try {
			for (mode in 0..2) {
				val rows = seedHistoryOwners(93000L + mode * 100)
				val archive = ByteArrayOutputStream()
				ZipOutputStream(archive).use { zip ->
					zip.putNextEntry(ZipEntry("history"))
					zip.write(historyPayload(rows).toByteArray())
					if (mode == 2) {
						zip.putNextEntry(ZipEntry("scrobbling"))
						zip.write(rows.joinToString(prefix = "[", postfix = "]") {
							"""{"scrobbler":2,"id":42,"manga_id":${it.mangaId},"target_id":42,"status":"CURRENT","chapter":3}"""
						}.toByteArray())
					}
				}
				val sections = mutableSetOf(BackupSection.HISTORY)
				if (mode != 0) sections += BackupSection.SCROBBLING
				val diagnostics = LocalBackupRepository.RestoreDiagnostics()
				val result = ZipInputStream(archive.toByteArray().inputStream()).use {
					repository.restoreBackup(it, sections, null, diagnostics)
				}
				assertEquals(List(3) { "Skipped history: incompatible reading space" }, result.failures.map { it.message })
				assertHistoryOwners(rows)
				assertEquals(mode == 2, diagnostics.skippedPersonalData)
				for (row in rows) assertNull(database.getScrobblingDao().find(2, row.mangaId))
			}
		} finally {
			val edit = prefs.edit()
			for ((key, value) in original) edit.putStringSet(key, value)
			assertTrue(edit.commit())
			assertEquals(original, keys.associateWith { prefs.getStringSet(it, null) })
		}
	}

	@Test
	fun deferredZipHistoryRechecksOwnershipAfterReadingTheBatch() = runTest {
		val dao = database.getHistoryDao()
		val rows = seedHistoryOwners(93400L).slice(2..3)
		val archive = ByteArrayOutputStream()
		ZipOutputStream(archive).use { zip ->
			zip.putNextEntry(ZipEntry("history"))
			zip.write(historyPayload(rows).toByteArray())
			zip.putNextEntry(ZipEntry("scrobbling"))
			zip.write("""[{"scrobbler":2,"id":42,"manga_id":${rows.first().mangaId},"target_id":42}]""".toByteArray())
		}
		val result = ZipInputStream(archive.toByteArray().inputStream()).use { input ->
			repository.restoreBackup(input, setOf(BackupSection.HISTORY, BackupSection.SCROBBLING), null) { section, count ->
				// One linked cursor and one unlinked tombstone switch owners between transactions.
				if (section == BackupSection.HISTORY && count == rows.size) {
					for (row in rows) {
						assertEquals(row, dao.findIncludingDeleted(row.mangaId, 0))
						database.openHelper.writableDatabase.execSQL("UPDATE history SET space=1 WHERE manga_id=${row.mangaId} AND space=0")
					}
				}
			}
		}
		assertTrue(result.failures.isEmpty())
		for (row in rows) {
			assertEquals(row.copy(space = 1), dao.findIncludingDeleted(row.mangaId, 1))
			assertEquals(99, dao.find(row.mangaId, 0)?.page)
		}
	}

	@Test
	fun driveKeepsOnlyNormalDeletionKeyAfterLosingNormalMembership() = runTest {
		val row = seedHistoryOwners(830_700L).first()
		val id = row.mangaId
		val dao = database.getHistoryDao()
		dao.insert(row.copy(space = 0, page = 9, deletedAt = 100))
		database.getFavouritesDao().delete(id)
		val protectedIds = database.getMangaDao().privateOnlyExportIds().toSet()
		assertTrue(id in protectedIds)
		for (propagate in listOf(false, true)) {
			val snapshot = SyncSnapshot(history = drive.mergeHistoryForUpload(emptyList(), propagate))
			val wire = Json.encodeDrivePayload(snapshot, protectedIds).decodeToString()
			val safe = Json.decodeFromString(SyncSnapshot.serializer(), wire)
			assertFalse("/title/$id" in wire)
			assertTrue(safe.history.none { it.mangaId == id })
			assertEquals(if (propagate) 100L else null, safe.normalHistoryDeletions[id])
			assertEquals(row, dao.find(id, 1))
		}
	}

	@Test
	fun driveHistoryRejectsForeignOwnersBeforeMergeAndAtWrite() = runTest {
		val rows = seedHistoryOwners(93300L)
		val json = Json { encodeDefaults = true; coerceInputValues = true }
		val raw = json.decodeFromString(SyncSnapshot.serializer(), """{"history":${historyPayload(rows)}}""")
		val safe = drive.normalHistoryOnly(raw)
		assertEquals(listOf(0, 1, 5, 6).map { rows[it].mangaId }, safe.history.map { it.mangaId })
		assertFalse("\"space\"" in json.encodeToString(SyncSnapshot.serializer(), safe))
		// Even a direct apply that bypasses the remote filter must enforce ownership in Room.
		drive.applyToDatabase(raw, false, setOf(SyncContent.HISTORY))
		assertHistoryOwners(rows)
		val dao = database.getHistoryDao()
		val id = rows.first().mangaId
		dao.delete(id, 0)
		val deleted = checkNotNull(dao.findIncludingDeleted(id, 0))
		val settings = SyncSettings(InstrumentationRegistry.getInstrumentation().targetContext)
		val original = settings.isDeletionSyncDisabled
		try {
			val other = rows[5].mangaId
			val active = checkNotNull(dao.find(other, 0))
			val remoteRemoval = SyncHistory(active.copy(deletedAt = 60), safe.history.single { it.mangaId == other }.manga)
			settings.isDeletionSyncDisabled = true
			val upload = drive.mergeHistoryForUpload(listOf(remoteRemoval), propagateDeletions = false)
			assertTrue(upload.none { it.mangaId == id })
			assertEquals(60L, upload.single { it.mangaId == other }.deletedAt)
			val preserved = drive.applyToDatabase(SyncSnapshot(history = upload), false, setOf(SyncContent.HISTORY))
			assertEquals(active, dao.find(other, 0))
			assertEquals(60L, preserved.history.single { it.mangaId == other }.deletedAt)
			for (disabled in listOf(true, false)) {
				settings.isDeletionSyncDisabled = disabled
				val applied = drive.applyToDatabase(safe, false, setOf(SyncContent.HISTORY))
				assertEquals(deleted, dao.findIncludingDeleted(id, 0))
				assertEquals(rows.first(), dao.find(id, 1))
				assertEquals(if (disabled) 0L else deleted.deletedAt, applied.history.single { it.mangaId == id }.deletedAt)
			}
		} finally {
			settings.isDeletionSyncDisabled = original
		}
	}

	@Test
	fun dropSauceTrackerRestoreFillsOnlyConfirmedNormalChapters() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val syncKey = AppSettings.KEY_SCROBBLING_PROGRESS_SYNC
		val previousSync = prefs.all[syncKey] as? Boolean
		val previousIncognito = appSettings.isIncognitoModeEnabled
		val pending = context.getSharedPreferences("restored_tracker_links", Context.MODE_PRIVATE)
		val ids = listOf(91001L, 91002L, 91003L, 91004L, 91005L)
		val counter = FavouriteUnreadCounter(database, appSettings)
		val progress = database.getChapterProgressDao()
		val history = database.getHistoryDao()
		val oldOverrides = appSettings.getChapterReadOverrides(ids[1])
		try {
			pending.edit().apply { ids.forEach { remove(it.toString()) } }.apply()
			prefs.edit().putBoolean(syncKey, true).apply()
			appSettings.isIncognitoModeEnabled = false
			val owner = manga(ids[1], "Fixture", "/title")
			database.getMangaDao().upsert(owner)
			val ahead = HistoryEntity(owner.id, 1, 2, 5L, 17, 0.5f, 0.9f, 0, 5, space = 0)
			history.upsert(ahead)
			val saved = ChapterProgressEntity(owner.id, owner.source, "/c/1", 0, 8, 10, 12)
			progress.upsert(saved)
			appSettings.setChapterReadOverrides(owner.id, mapOf(2L to false))
			val hidden = manga(ids[2], "Fixture", "/title")
			database.getMangaDao().upsert(hidden)
			val category = database.getFavouriteCategoriesDao().insert(category("Private", 1, FavouriteSpace.PRIVATE))
			database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(hidden.id, category, 0, false, 1L, 0L))

			suspend fun restore(id: Long, provider: Int, through: Int, tracking: Boolean = true) {
				val archive = ByteArrayOutputStream()
				val title = """{"id":$id,"title":"Fixture","url":"/title","public_url":"/title","cover_url":"","source":"MIHON_123"}"""
				val chapters = (1..5).joinToString { n ->
					"""{"chapter_id":$n,"manga_id":$id,"name":"$n","number":$n,"url":"/c/$n","source":"MIHON_123","index":${n - 1}}"""
				}
				val status = if (provider == 2) "CURRENT" else "reading"
				ZipOutputStream(archive).use { zip ->
					fun entry(name: String, json: String) {
						zip.putNextEntry(ZipEntry(name))
						zip.write("[$json]".toByteArray())
						zip.closeEntry()
					}
					val link = """{"scrobbler":$provider,"id":42,"manga_id":$id,"target_id":42,"status":"$status","chapter":$through}"""
					if (provider == 5) entry("scrobbling", link)
					entry("history", """{"manga_id":$id,"chapter_id":3,"created_at":1,"updated_at":2,"page":6,"scroll":0,"manga":$title}""")
					entry("chapters", """{"manga":$title,"chapters":[$chapters]}""")
					if (provider == 2) entry("scrobbling", link)
				}
				val sections = mutableSetOf(BackupSection.HISTORY, BackupSection.CHAPTERS)
				if (tracking) sections += BackupSection.SCROBBLING
				val result = ZipInputStream(archive.toByteArray().inputStream()).use {
					repository.restoreBackup(it, sections, null)
				}
				assertTrue(result.failures.toString(), result.isAllSuccess)
			}

			restore(ids[0], 2, 3)
			assertEquals(setOf("/c/1", "/c/2", "/c/3"), progress.findAll(listOf(ids[0]), 0).map { it.url }.toSet())
			assertEquals(2, counter.getUnreadCount(ids[0]))
			assertEquals(6, history.find(ids[0], 0)?.page)
			restore(owner.id, 5, 3)
			assertEquals(ahead, history.find(owner.id, 0))
			assertEquals(saved, progress.find(owner.id, owner.source, saved.url, 0))
			assertNull(progress.find(owner.id, owner.source, "/c/2", 0))
			assertEquals(2, counter.getUnreadCount(owner.id)) // manual unread 2, untouched 4
			restore(hidden.id, 2, 4)
			assertTrue(progress.findAll(listOf(hidden.id), 0).isEmpty())
			assertTrue(progress.findAll(ids, 1).isEmpty())
			restore(ids[3], 5, 0)
			restore(ids[4], 5, 4, tracking = false)
			assertEquals(4, counter.getUnreadCount(ids[4]))
			val refresh = RestoredTrackerProgress(context, database, appSettings)
			val unrelated = ScrobblingEntity(5, 42, ids[3], 999L, "reading", 5, null, 0f)
			database.getScrobblingDao().upsert(unrelated)
			refresh.onRefresh(ids[3], listOf(unrelated))
			assertTrue(progress.findAll(listOf(ids[3]), 0).isEmpty())
			for (id in listOf(ids[3], ids[4])) {
				val rate = ScrobblingEntity(5, 42, id, 42L, "reading", 4, null, 0f)
				database.getScrobblingDao().upsert(rate)
				refresh.onRefresh(id, listOf(rate))
			}
			assertEquals(1, counter.getUnreadCount(ids[3]))
			assertEquals(4, counter.getUnreadCount(ids[4])) // no restored link
			assertFalse(pending.contains(ids[3].toString()))
		} finally {
			appSettings.setChapterReadOverrides(ids[1], oldOverrides)
			appSettings.isIncognitoModeEnabled = previousIncognito
			if (previousSync == null) prefs.edit().remove(syncKey).apply()
			else prefs.edit().putBoolean(syncKey, previousSync).apply()
			pending.edit().apply { ids.forEach { remove(it.toString()) } }.apply()
		}
	}

	@Test
	fun restoreMihonFixture_missingTrackerDiagnostics() = runTest {
		val backupManager = mihonBackupManagerProvider.get()
		val fixture = reportingFixture(
			trackerItems = listOf(
				1 to 2,
				99 to 2,
			),
		)
		val uri = writeReportingFixture(fixture)
		try {
			val analysis = backupManager.analyzeBackup(uri)
			assertTrue(99 in analysis.missingTrackers)

			val report = backupManager.restoreBackup(uri)
			assertTrue(99 in report.missingTrackers)
			assertEquals(1, report.restoredTrackingCount)
			assertTrue(report.hasCompatibilityWarnings)
			assertEquals(0L, report.unsupportedTopLevelFields)
		} finally {
			File(checkNotNull(uri.path)).delete()
		}
	}

	@Test
	fun restoreMihonFixture_countsUnknownFieldsOnceAndPreservesManga() = runTest {
		val backupManager = mihonBackupManagerProvider.get()
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val file = File.createTempFile("mihon_unknown_", ".tachibk", context.cacheDir)
		try {
			val bytes = ProtoBuf.encodeToByteArray(MihonBackup.serializer(), reportingFixture(emptyList()))
			GZIPOutputStream(file.outputStream()).use { sink ->
				sink.write(bytes)
				sink.write(byteArrayOf(80, 1, 82, 1, 42, 82, 0))
			}
			val report = backupManager.restoreBackup(Uri.fromFile(file))
			assertEquals(3L, report.unsupportedTopLevelFields)
			assertEquals(1, report.restoredMangaCount)
			assertTrue(report.hasCompatibilityWarnings)
			val mangaId = mihonMangaId("MIHON_123", "https://fixture.example/manga/1")
			assertTrue(database.getFavouritesDao().findCategoriesIds(mangaId).isNotEmpty())
			val restored = database.getMangaDao().findByIds(listOf(mangaId)).single().manga
			assertEquals("MIHON_123", restored.source)
			assertEquals("Fixture Source", restored.sourceTitle)
			assertEquals(listOf("Fixture Source"), report.missingSources)
			val details = report.formatDetails(context)
			assertTrue(details.contains(context.getString(R.string.restore_report_missing_source_count, 1)))
			assertFalse(details.contains("Fixture Source"))
			assertFalse(details.contains("Report fixture"))
			assertFalse(details.contains("https://fixture.example"))
		} finally {
			file.delete()
		}
	}

	@Test
	fun restoreMihonFixture_reportsOptionalDecodeFailuresOnlyWhenSelected() = runTest {
		val backupManager = mihonBackupManagerProvider.get()
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val file = File.createTempFile("mihon_optional_", ".tachibk", context.cacheDir)
		try {
			GZIPOutputStream(file.outputStream()).use { sink ->
				sink.write(ProtoBuf.encodeToByteArray(MihonBackup.serializer(), reportingFixture(emptyList())))
				// Empty required-field messages for app prefs (104), source prefs (105), and repos (106).
				sink.write(byteArrayOf(0xc2.toByte(), 6, 0, 0xca.toByte(), 6, 0, 0xd2.toByte(), 6, 0))
			}
			val report = backupManager.restoreBackup(Uri.fromFile(file))
			assertEquals(1, report.undecodedAppPreferences)
			assertEquals(1, report.undecodedSourcePreferences)
			assertEquals(1, report.undecodedExtensionRepos)
			assertEquals(1, report.restoredMangaCount)
			assertEquals(0L, report.unsupportedTopLevelFields)
			val privateReport = backupManager.restoreBackup(Uri.fromFile(file), target = MihonRestoreTarget.PRIVATE)
			assertEquals(1, privateReport.restoredMangaCount)
			assertEquals(0, privateReport.restoredSettingsCount)
			assertEquals(1, privateReport.skippedSettingsCount)
			assertEquals(0, privateReport.skippedSourcePreferenceGroups)
			assertEquals(0, privateReport.skippedExtensionRepos)
			assertTrue(privateReport.formatDetails(context).contains(
				context.getString(R.string.restore_report_optional_decode_counts, 1, 1, 1),
			))
			val unselected = backupManager.restoreBackup(Uri.fromFile(file), MihonBackupManager.Options(
				appSettings = false, sourceSettings = false, extensionRepoSettings = false,
			))
			assertEquals(0, unselected.undecodedAppPreferences)
			assertEquals(0, unselected.undecodedSourcePreferences)
			assertEquals(0, unselected.undecodedExtensionRepos)
			assertEquals(0L, unselected.unsupportedTopLevelFields)
		} finally {
			file.delete()
		}
	}

	@Test
	fun restoreMihonFixture_writeEvidenceSeparatesMalformedScanFromCommittedRestore() = runTest {
		val backupManager = mihonBackupManagerProvider.get()
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val file = File.createTempFile("mihon_malformed_", ".tachibk", context.cacheDir)
		try {
			file.writeBytes(byteArrayOf(10, 4, 1))
			val invalidState = RestoreWriteState()
			val failure = runCatching { backupManager.restoreBackup(Uri.fromFile(file), writeState = invalidState) }
			assertTrue(failure.isFailure)
			assertNull(invalidState.interruptionMessageRes)
			val validState = RestoreWriteState()
			GZIPOutputStream(file.outputStream()).use { it.write(ProtoBuf.encodeToByteArray(MihonBackup.serializer(), reportingFixture(emptyList()))) }
			backupManager.restoreBackup(Uri.fromFile(file), writeState = validState)
			assertEquals(R.string.restore_report_partial_committed, validState.interruptionMessageRes)
		} finally {
			file.delete()
		}
	}

	// Use a test-only ContextWrapper, not a production transaction hook. The manager accesses
	// manga_notes from applyBatchUiState only after its Room batch transaction returns.
	private fun reportingManager(context: Context) = MihonBackupManager(
		context, database, appSettings, mihonExtensionManager, mihonExtensionLoader,
		extensionStoreRegistry, favouriteContentTypeStore,
	)

	@Test
	fun restoreMihonFixture_postBatchFailureAndCancellationRetainCommittedRows() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		// No category memberships: category preparation cannot set the committed evidence.
		// 65 records force a 64-record batch, followed by a record that must not be restored.
		val manga = (0..64).map { index ->
			MihonBackupManga(
				source = 123,
				url = "https://fixture.example/interrupted/$index",
				title = "Interrupted fixture $index",
				favorite = false,
				notes = if (index == 0) "Synthetic note" else "",
			)
		}
		val ids = manga.map { mihonMangaId("MIHON_123", it.url) }
		val uri = writeReportingFixture(MihonBackup(backupManga = manga))
		try {
			for (cancel in listOf(false, true)) {
				database.clearAllTables()
				val state = RestoreWriteState()
				val calls = AtomicInteger()
				val options = MihonBackupManager.Options(
					appSettings = false, sourceSettings = false, extensionRepoSettings = false,
				)
				fun managerAtNotesBoundary(interrupt: () -> Nothing) = reportingManager(
					object : ContextWrapper(context) {
						override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
							if (name == "manga_notes") {
								calls.incrementAndGet()
								interrupt()
							}
							return super.getSharedPreferences(name, mode)
						}
					},
				)
				val failure = if (cancel) {
					val cancellation = CancellationException("Synthetic post-batch cancellation")
					lateinit var operation: Deferred<MihonBackupManager.RestoreReport>
					val manager = managerAtNotesBoundary {
						operation.cancel(cancellation)
						throw cancellation
					}
					operation = async(start = CoroutineStart.LAZY) {
						manager.restoreBackup(uri, options, writeState = state)
					}
					runCatching { operation.await() }.also { assertTrue(operation.isCancelled) }
				} else {
					val expected = IllegalStateException("Synthetic post-batch failure")
					val manager = managerAtNotesBoundary { throw expected }
					runCatching { manager.restoreBackup(uri, options, writeState = state) }.also {
						assertTrue(it.exceptionOrNull() === expected)
					}
				}
				assertTrue(failure.isFailure)
				assertEquals(cancel, failure.exceptionOrNull() is CancellationException)
				assertEquals(1, calls.get())
				assertEquals(R.string.restore_report_partial_committed, state.interruptionMessageRes)
				assertTrue(database.getFavouriteCategoriesDao().findAll().isEmpty())
				assertEquals(ids.take(64).toSet(), database.getMangaDao().findByIds(ids).map { it.manga.id }.toSet())
			}
		} finally {
			File(checkNotNull(uri.path)).delete()
		}
	}

	@Test
	fun restoreMihonFixture_cancellationDuringScanHasNoPartialWarning() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val cancellation = CancellationException("Synthetic cancellation before writes")
		val manager = reportingManager(object : ContextWrapper(context) {
			override fun getContentResolver(): ContentResolver = throw cancellation
		})
		val state = RestoreWriteState()
		val uri = writeReportingFixture(reportingFixture(emptyList()))
		try {
			val result = runCatching { manager.restoreBackup(uri, writeState = state) }
			assertTrue(result.exceptionOrNull() === cancellation)
			assertNull(state.interruptionMessageRes)
			assertTrue(database.getFavouriteCategoriesDao().findAll().isEmpty())
			assertTrue(database.getMangaDao().findByIds(listOf(
				mihonMangaId("MIHON_123", "https://fixture.example/manga/1"),
			)).isEmpty())
		} finally {
			File(checkNotNull(uri.path)).delete()
		}
	}

	@Test
	fun restoreReportFormattingUsesCountsInsteadOfForeignPayloads() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val clean = MihonBackupManager.RestoreReport(1, 0, emptyList(), emptyList())
		assertTrue(!clean.hasCompatibilityWarnings)
		val sourceSentinel = "PRIVATE_SOURCE_SENTINEL"
		val report = clean.copy(missingSources = listOf(sourceSentinel), missingTrackers = listOf(99),
			unsupportedTopLevelFields = 2, undecodedSourcePreferences = 1)
		assertTrue(report.hasCompatibilityWarnings)
		val details = report.formatDetails(context)
		assertTrue(!details.contains(sourceSentinel))
		assertTrue(details.contains(context.getString(R.string.restore_report_unsupported_fields, 2L)))
		assertTrue(details.contains(context.getString(R.string.restore_report_tracking_counts, 0, 1)))
	}


	@Test
	fun restoreMihonFixture_countsDistinctMissingIdsNotDisplayNames() = runTest {
		val manager = mihonBackupManagerProvider.get()
		val first = 910740000000001L
		val second = 910740000000002L
		val unnamed = 910740000000003L
		val fixture = MihonBackup(
			backupManga = listOf(first, second, first, unnamed).mapIndexed { index, id ->
				MihonBackupManga(source = id, url = "/fixture/count/$index", title = "Count $index")
			},
			backupSources = listOf(
				MihonBackupSource(name = "Shared fixture source", sourceId = first),
				MihonBackupSource(name = "Shared fixture source", sourceId = second),
			),
		)
		val options = MihonBackupManager.Options(
			appSettings = false, sourceSettings = false, extensionRepoSettings = false, tracking = false,
		)
		val uri = writeReportingFixture(fixture)
		try {
			val expected = listOf(unnamed.toString(), "Shared fixture source ($first)", "Shared fixture source ($second)")
			assertEquals(expected, manager.analyzeBackup(uri, options).missingSources)
			val report = manager.restoreBackup(uri, options)
			assertEquals(4, report.restoredMangaCount)
			assertEquals(expected, report.missingSources)
			val context = InstrumentationRegistry.getInstrumentation().targetContext
			assertTrue(report.formatDetails(context).contains(
				context.getString(R.string.restore_report_missing_source_count, 3),
			))
			assertFalse(report.formatDetails(context).contains("Shared fixture source"))
			assertTrue(manager.analyzeBackup(uri, options.copy(libraryEntries = false)).missingSources.isEmpty())
		} finally {
			File(checkNotNull(uri.path)).delete()
		}
	}

	@Test
	fun restoreMihonFixture_fillsMissingSourceTitleOnlyForExactStoredIdentity() = runTest {
		val manager = mihonBackupManagerProvider.get()
		val dao = database.getMangaDao()
		val sourceId = 910740000000011L
		val sourceName = "MIHON_$sourceId"
		val fixture = MihonBackup(
			backupManga = (0..4).map { index ->
				MihonBackupManga(source = sourceId, url = "/fixture/metadata/$index", title = "Original $index")
			},
		)
		val options = MihonBackupManager.Options(
			appSettings = false, sourceSettings = false, extensionRepoSettings = false, tracking = false,
		)
		val first = writeReportingFixture(fixture)
		val blank = writeReportingFixture(fixture.copy(
			backupSources = listOf(MihonBackupSource(name = "  ", sourceId = sourceId)),
		))
		val second = writeReportingFixture(fixture.copy(
			backupSources = listOf(MihonBackupSource(name = "Recovered fixture source", sourceId = sourceId)),
			backupManga = fixture.backupManga.map { it.copy(title = "Incoming title") },
		))
		try {
			manager.restoreBackup(first, options)
			val ids = fixture.backupManga.map { mihonMangaId(sourceName, it.url) }
			val original = dao.findByIds(ids).associate { it.manga.id to it.manga }
			assertEquals(5, original.size)
			assertTrue(original.values.all { it.sourceTitle == null })
			// Exercise blank metadata, a known title, and mismatched identity at the same row ID.
			dao.upsert(original.getValue(ids[1]).copy(sourceTitle = "  "))
			dao.upsert(original.getValue(ids[2]).copy(sourceTitle = "Known source"))
			dao.upsert(original.getValue(ids[3]).copy(source = "MIHON_910740000000012"))
			dao.upsert(original.getValue(ids[4]).copy(url = "/fixture/different-url"))
			// Also verify the existing cache/recovery fields survive the metadata-only update.
			dao.upsertWithCacheState(original.getValue(ids[0]).copy(
				detailsUpdatedAt = 1234L, chaptersInitialized = true,
			))
			val before = dao.findByIds(ids).associate { it.manga.id to it.manga }
			manager.restoreBackup(blank, options)
			assertEquals(before, dao.findByIds(ids).associate { it.manga.id to it.manga })
			manager.restoreBackup(second, options)
			val after = dao.findByIds(ids).associate { it.manga.id to it.manga }
			assertEquals(before.getValue(ids[0]).copy(sourceTitle = "Recovered fixture source"), after[ids[0]])
			assertEquals(before.getValue(ids[1]).copy(sourceTitle = "Recovered fixture source"), after[ids[1]])
			for (id in ids.drop(2)) {
				assertEquals(before.getValue(id), after[id])
			}
		} finally {
			File(checkNotNull(first.path)).delete()
			File(checkNotNull(blank.path)).delete()
			File(checkNotNull(second.path)).delete()
		}
	}

	@Test
	fun restoreMihonFixture_keepsRecoveredTitleAcrossCollidingRowsInSameBatch() = runTest {
		val manager = mihonBackupManagerProvider.get()
		val dao = database.getMangaDao()
		val sourceId = 910740000000031L
		val sourceName = "MIHON_$sourceId"
		val original = MihonBackupManga(source = sourceId, url = "/fixture/metadata/Aa", title = "Original")
		val collision = original.copy(url = "/fixture/metadata/BB", title = "Different title")
		val mangaId = mihonMangaId(sourceName, original.url)
		// The Java string hash has known collisions. Exercise the real persisted ID function.
		assertFalse(original.url == collision.url)
		assertEquals(mangaId, mihonMangaId(sourceName, collision.url))
		val options = MihonBackupManager.Options(
			appSettings = false, sourceSettings = false, extensionRepoSettings = false, tracking = false,
		)
		val seed = writeReportingFixture(MihonBackup(backupManga = listOf(original)))
		try {
			manager.restoreBackup(seed, options, MihonRestoreTarget.PRIVATE)
			val before = dao.findByIds(listOf(mangaId)).single().manga
			assertNull(before.sourceTitle)
			val categories = database.getPrivateFavouritesDao().findCategoriesIds(mangaId)
			assertTrue(categories.isNotEmpty())
			assertTrue(database.getFavouritesDao().findCategoriesIds(mangaId).isEmpty())
			for (rows in listOf(listOf(original, collision), listOf(collision, original))) {
				dao.upsert(before)
				val uri = writeReportingFixture(MihonBackup(
					backupManga = rows,
					backupSources = listOf(MihonBackupSource(name = "Recovered source", sourceId = sourceId)),
				))
				try {
					manager.restoreBackup(uri, options, MihonRestoreTarget.PRIVATE)
					assertEquals(before.copy(sourceTitle = "Recovered source"),
						dao.findByIds(listOf(mangaId)).single().manga)
					assertEquals(categories, database.getPrivateFavouritesDao().findCategoriesIds(mangaId))
					assertTrue(database.getFavouritesDao().findCategoriesIds(mangaId).isEmpty())
					assertFalse(sourceName in dao.findExternalSourcesInLibrary())
				} finally {
					File(checkNotNull(uri.path)).delete()
				}
			}
		} finally {
			File(checkNotNull(seed.path)).delete()
		}
	}

	@Test
	fun mihonChapterFlagsSurviveExportAndCleanRestore() = runTest {
		val source = 910740000000044L
		val patterns = listOf(
			listOf(true, false, true),
			listOf(true, true, true),
			listOf(false, false, true),
			listOf(true, false, false),
		)
		val titles = patterns.mapIndexed { index, flags ->
			val url = "/fixture/flags/$index"
			MihonBackupManga(
				source = source, url = url, title = "Flags $index", favorite = true,
				chapters = flags.mapIndexed { i, read ->
					MihonBackupChapter(
						url = "$url/$i", name = "Chapter $i", sourceOrder = 2L - i, read = read,
						lastPageRead = if (i == 2) 7L else 0L,
					)
				},
				history = listOf(MihonBackupHistory("$url/2", 2000L)),
			)
		}
		val ids = titles.map { mihonMangaId("MIHON_$source", it.url) }
		val prefs = PreferenceManager.getDefaultSharedPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
		val keys = ids.flatMap { id -> FavouriteSpace.entries.map { chapterReadKey(id, it) } }
		val before = prefs.all.filterKeys { it in keys }
		val uri = writeReportingFixture(MihonBackup(backupManga = titles))
		val file = File.createTempFile("flags_", ".tachibk", securityContext.cacheDir)
		val manager = mihonBackupManagerProvider.get()
		val options = MihonBackupManager.Options(appSettings = false, sourceSettings = false, extensionRepoSettings = false)
		try {
			check(prefs.edit().apply { keys.forEach { remove(it) } }.commit())
			manager.restoreBackup(uri, options)
			for ((index, id) in ids.withIndex()) {
				assertMihonFlags(id, patterns[index], FavouriteSpace.NORMAL)
				// Rebuild the source state independently from visits, manual marks and the cursor.
				val chapters = database.getChaptersDao().findAll(id)
				val (first, second, current) = chapters
				val visits = database.getChapterProgressDao()
				if (index != 2) {
					visits.upsert(ChapterProgressEntity(id, first.source, first.url, 0, 3, 0, 12))
				}
				if (index == 0) visits.upsert(ChapterProgressEntity(id, second.source, second.url, 0, 5, 0, 12))
				val marks = when (index) {
					0 -> mapOf(second.chapterId to false)
					1 -> mapOf(second.chapterId to true)
					2 -> emptyMap()
					else -> mapOf(current.chapterId to false)
				}
				appSettings.setChapterReadOverrides(id, marks)
				visits.upsert(ChapterProgressEntity(id, first.source, first.url, FavouriteSpace.PRIVATE.dbValue, 8, 0, 12))
				appSettings.setChapterReadOverrides(id, mapOf(second.chapterId to true), FavouriteSpace.PRIVATE)
				assertMihonFlags(id, patterns[index], FavouriteSpace.NORMAL)
			}
			assertEquals(ids.size, mihonExporter.get().export(Uri.fromFile(file)).exportedCount)
			val exported = GZIPInputStream(file.inputStream()).use {
				ProtoBuf.decodeFromByteArray(MihonBackup.serializer(), it.readBytes())
			}
			for ((index, title) in titles.withIndex()) {
				val saved = exported.backupManga.single { it.url == title.url }
				assertEquals(patterns[index], saved.chapters.map { it.read })
				assertEquals(title.history, saved.history)
				assertEquals(listOf(0L, 0L, 7L), saved.chapters.map { it.lastPageRead })
			}
			database.clearAllTables()
			ids.forEach { appSettings.setChapterReadOverrides(it, emptyMap()) }
			manager.restoreBackup(Uri.fromFile(file), options)
			for ((index, id) in ids.withIndex()) {
				assertMihonFlags(id, patterns[index], FavouriteSpace.NORMAL)
				val chapters = database.getChaptersDao().findAll(id)
				val cursor = checkNotNull(database.getHistoryDao().find(id, 0))
				assertEquals(chapters.last().chapterId, cursor.chapterId)
				assertEquals(7, cursor.page)
				assertEquals(2000L, cursor.updatedAt)
				assertEquals(mapOf(chapters[1].chapterId to true), appSettings.getChapterReadOverrides(id, FavouriteSpace.PRIVATE))
			}
		} finally {
			File(checkNotNull(uri.path)).delete()
			file.delete()
			check(prefs.edit().apply { keys.forEach { remove(it) }; putAll(before) }.commit())
		}
	}

	private suspend fun assertMihonFlags(id: Long, expected: List<Boolean>, space: FavouriteSpace) {
		val cursor = checkNotNull(database.getHistoryDao().find(id, space.dbValue))
		assertEquals(space.dbValue, cursor.space)
		val chapters = database.getChaptersDao().findAll(id)
		val manga = checkNotNull(database.getMangaDao().find(id)).toManga(chapters)
		val visits = database.getChapterProgressDao().findAll(listOf(id), space.dbValue)
		val rows = MangaDetails(manga).mapChapters(
			cursor.chapterId, 0, null, emptyList(), false, false,
			readOverrides = appSettings.getChapterReadOverrides(id, space),
			progressByKey = visits.associateBy { it.key() },
		)
		assertEquals(expected, rows.map { !it.isUnread })
		val snapshot = FavouriteUnreadCounter(database, appSettings).getSnapshot(listOf(id), true, space)
		assertEquals(expected.count { !it }, snapshot.getUnreadCountOrNull(id))
	}

	@Test
	fun mihonRestoreProtectsNewerLocalProgressAndOtherHistoryOwners() = runTest {
		val source = 910740000000045L
		val url = "/fixture/local-progress"
		val id = mihonMangaId("MIHON_$source", url)
		val title = MihonBackupManga(
			source = source, url = url, title = "Local", favorite = false,
			chapters = listOf(
				MihonBackupChapter(url = "/1", name = "First", read = true, sourceOrder = 1),
				MihonBackupChapter(url = "/2", name = "Second"),
			),
			history = listOf(MihonBackupHistory("/1", 2000L)),
		)
		val uri = writeReportingFixture(MihonBackup(backupManga = listOf(title)))
		val options = MihonBackupManager.Options(appSettings = false, sourceSettings = false, extensionRepoSettings = false)
		val manager = mihonBackupManagerProvider.get()
		val history = database.getHistoryDao()
		val prefs = PreferenceManager.getDefaultSharedPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
		val keys = FavouriteSpace.entries.map { chapterReadKey(id, it) }
		val before = prefs.all.filterKeys { it in keys }
		try {
			check(prefs.edit().apply { keys.forEach { remove(it) } }.commit())
			manager.restoreBackup(uri, options)
			val (first, second) = database.getChaptersDao().findAll(id)
			val local = checkNotNull(history.find(id, 0)).copy(updatedAt = 3000L, chapterId = second.chapterId, page = 9)
			history.upsert(local)
			val marks = mapOf(first.chapterId to false, 71L to true)
			appSettings.setChapterReadOverrides(id, marks)
			val visit = ChapterProgressEntity(id, second.source, second.url, 0, 9, 0, 12)
			database.getChapterProgressDao().upsert(visit)
			manager.restoreBackup(uri, options)
			assertEquals(local, history.find(id, 0))
			assertEquals(marks, appSettings.getChapterReadOverrides(id))
			assertMihonFlags(id, listOf(false, true), FavouriteSpace.NORMAL)

			history.upsert(local.copy(updatedAt = 1000L))
			manager.restoreBackup(uri, options, MihonRestoreTarget.PRIVATE)
			assertMihonFlags(id, listOf(true, false), FavouriteSpace.PRIVATE)
			assertEquals(marks, appSettings.getChapterReadOverrides(id))
			assertEquals(local.copy(updatedAt = 1000L), history.find(id, 0))
			manager.restoreBackup(uri, options)
			assertMihonFlags(id, listOf(true, false), FavouriteSpace.NORMAL)
			assertEquals(true, appSettings.getChapterReadOverrides(id)[71L])
			assertEquals(visit, database.getChapterProgressDao().findAll(listOf(id), 0).single())
			history.delete(id, 0)
			val deleted = checkNotNull(history.findIncludingDeleted(id, 0))
			for (target in MihonRestoreTarget.entries) {
				manager.restoreBackup(uri, options, target)
				assertEquals(deleted, history.findIncludingDeleted(id, 0))
				assertMihonFlags(id, listOf(true, false), FavouriteSpace.PRIVATE)
			}
			database.clearAllTables()
			appSettings.setChapterReadOverrides(id, marks)
			manager.restoreBackup(uri, options, MihonRestoreTarget.PRIVATE)
			val privateCursor = checkNotNull(history.find(id, 1))
			assertEquals(marks, appSettings.getChapterReadOverrides(id))
			manager.restoreBackup(uri, options)
			assertEquals(privateCursor, history.find(id, 1))
			assertNotNull(history.find(id, 0))
			assertEquals(marks[71L], appSettings.getChapterReadOverrides(id)[71L])
			// A newly imported cursor does not overwrite an existing undated local mark.
			assertEquals(false, appSettings.getChapterReadOverrides(id)[first.chapterId])
			assertMihonFlags(id, listOf(true, false), FavouriteSpace.PRIVATE)
		} finally {
			File(checkNotNull(uri.path)).delete()
			check(prefs.edit().apply { keys.forEach { remove(it) }; putAll(before) }.commit())
		}
	}

	@Test
	fun mihonExportKeepsNormalFavouritesWithoutPrivateReadingProgress() = runTest {
		val normal = database.getFavouriteCategoriesDao().insert(category("Public", 1))
		val privateId = database.getFavouriteCategoriesDao().insert(category("Hidden", 2, FavouriteSpace.PRIVATE))
		// Normal history, dual favourite with Private history, Private favourite only,
		// Private history without any membership, and deleted Normal history.
		for (id in 1L..5L) {
			val book = manga(id, "Book $id", "/$id").copy(source = "MIHON_$id")
			database.getMangaDao().upsert(book)
			database.getChaptersDao().replaceAll(id, (0..1).map { index ->
				ChapterEntity(10 * id + index, id, "Chapter $index", index.toFloat(), 0, "/$id/$index", null, 1, null, book.source, index)
			})
			if (id == 2L) database.getFavouritesDao().upsert(FavouriteEntity(id, normal, 0, false, 1, 0))
			if (id == 2L || id == 3L) {
				database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(id, privateId, 0, false, 1, 0))
			}
			val space = if (id in 2L..4L) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
			database.getHistoryDao().insert(HistoryEntity(id, 1, 100 + id, 10 * id + 1, 7, 0f, .5f,
				if (id == 5L) 200L else 0L, 2, space.dbValue))
		}
		val dao = database.getMangaDao()
		assertEquals(listOf(1L, 2L), dao.findFirstForMihonExport(10).map { it.manga.id })
		assertEquals(listOf(2L), dao.findAllForMihonExport(1L, 10).map { it.manga.id })
		val file = File.createTempFile("history_", ".tachibk", securityContext.cacheDir)
		try {
			assertEquals(2, mihonExporter.get().export(Uri.fromFile(file)).exportedCount)
			val backup = GZIPInputStream(file.inputStream()).use { ProtoBuf.decodeFromByteArray(MihonBackup.serializer(), it.readBytes()) }
			assertEquals(setOf(1L, 2L), backup.backupSources.map { it.sourceId }.toSet())
			val reading = backup.backupManga.single { it.source == 1L }
			assertEquals(101L, reading.history.single().lastRead)
			assertEquals(7L, reading.chapters.last().lastPageRead)
			val dual = backup.backupManga.single { it.source == 2L }
			assertTrue(dual.favorite)
			assertEquals(listOf(0L), dual.categories)
			assertTrue(dual.history.isEmpty())
			assertEquals(0L, dual.lastModifiedAt)
			assertEquals(2, dual.chapters.size)
			assertTrue(dual.chapters.all { !it.read && it.lastPageRead == 0L && it.lastModifiedAt == 0L })
		} finally {
			file.delete()
		}
	}

	@Test
	fun extensionRecommendationsRequireNormalHistoryOrAnActiveNormalFavourite() = runTest {
		val dao = database.getMangaDao()
		val normal = database.getFavouriteCategoriesDao().insert(category("Normal", 1))
		for (id in 1L..4L) {
			val source = if (id == 4L) "LN_hidden" else "MIHON_$id"
			dao.upsert(manga(id, "Book $id", "/$id").copy(source = source))
			val space = if (id == 1L) FavouriteSpace.NORMAL else FavouriteSpace.PRIVATE
			database.getHistoryDao().insert(HistoryEntity(id, 1, 2, 1, 0, 0f, .5f, 0, 2, space.dbValue))
		}
		database.getFavouritesDao().upsert(FavouriteEntity(2, normal, 0, false, 1, 0))
		database.getFavouritesDao().upsert(FavouriteEntity(3, normal, 0, false, 1, 2))
		val sources = dao.findExternalSourcesInLibrary()
		assertEquals(setOf("MIHON_1", "MIHON_2"), sources.toSet())
		val index = (1L..3L).associateWith { "fixture.$it" to "Source $it" }
		val recommended = collectRecommendedExtensionRefs(sources, emptySet(), emptySet(), index)
		assertEquals(setOf("fixture.1", "fixture.2"), recommended.map { it.packageName }.toSet())
	}

	@Test
	fun privateMihonNonFavouriteDoesNotCreateOrReplaceNormalProgress() = runTest {
		val source = 910740000000041L
		val url = "/fixture/non-favourite"
		val id = mihonMangaId("MIHON_$source", url)
		val item = MihonBackupManga(
			source = source, url = url, title = "UnlistedFixtureTitle", favorite = false,
			notes = "PRIVATE_NOTE_SENTINEL",
			chapters = listOf(MihonBackupChapter(url = "/1", name = "UnlistedFixtureChapter", read = true, lastPageRead = 9, bookmark = true)),
			history = listOf(MihonBackupHistory(url = "/1", lastRead = 2000L, readDuration = 500L)),
		)
		val uri = writeReportingFixture(MihonBackup(backupManga = listOf(item)))
		val options = MihonBackupManager.Options(appSettings = false, sourceSettings = false, extensionRepoSettings = false)
		try {
			val manager = mihonBackupManagerProvider.get()
			val grant = org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess.open(FavouriteSpace.PRIVATE, unlockZipSession())
			manager.restoreBackup(uri, options, MihonRestoreTarget.PRIVATE, privateBookmarkAccess = grant)
			val notes = database.getReadingNotesDao()
			assertEquals(item.notes, notes.find(id, "", "", 1)?.text)
			assertNull(notes.find(id, "", "", 0))
			notes.edit(id, "", "", 1, null)
			manager.restoreBackup(uri, options, MihonRestoreTarget.PRIVATE, privateBookmarkAccess = grant)
			assertNull(notes.find(id, "", "", 1)?.text)
			assertEquals(9, database.getBookmarksDao().findAll(id, 1).single().page)
			assertTrue(database.getBookmarksDao().findAll(id, 0).isEmpty())
			val history = database.getHistoryDao()
			assertEquals(1, history.find(id, 1)?.space)
			assertTrue(history.findFirstForBackup(10).isEmpty())
			assertTrue(database.getPrivateFavouritesDao().findCategoriesIds(id).isEmpty())
			val chapter = database.getChaptersDao().findAll(id).single()
			val entries = exportEntries()
			assertTrue(BackupSection.CHAPTERS.entryName in entries)
			for (text in entries.values) {
				assertFalse(listOf(id.toString(), source.toString(), url, item.title, chapter.title, chapter.chapterId.toString())
					.any { it in text })
			}
			database.clearAllTables()
			database.getMangaDao().upsert(manga(id, "Normal", url))
			val prior = HistoryEntity(id, 1, 1, 1, 2, 0f, 0f, 0, 1, space = 0)
			history.upsert(prior)
			manager.restoreBackup(uri, options, MihonRestoreTarget.PRIVATE)
			assertEquals(prior, history.find(id, 0))
			assertTrue(database.getStatsDao().findAll(id).isEmpty())
		} finally {
			File(checkNotNull(uri.path)).delete()
		}
	}

	@Test
	fun normalExportsKeepCacheEvidenceAcrossHistoryGcAndAgreeOnJourneyAwards() = runTest {
		val source = 910740000000042L
		val item = MihonBackupManga(
			source = source, url = "/fixture/unread", title = "UnlistedUnreadFixture", favorite = false,
			chapters = listOf(MihonBackupChapter(url = "/fixture/unread/1", name = "UnreadFixtureChapter")),
		)
		val imported = mihonMangaId("MIHON_$source", item.url)
		val prefs = PreferenceManager.getDefaultSharedPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
		val readKeys = FavouriteSpace.entries.map { chapterReadKey(imported, it) }
		val before = prefs.all.filterKeys { it in readKeys }
		val uri = writeReportingFixture(MihonBackup(backupManga = listOf(item)))
		try {
			val options = MihonBackupManager.Options(appSettings = false, sourceSettings = false, extensionRepoSettings = false)
			mihonBackupManagerProvider.get().restoreBackup(uri, options, MihonRestoreTarget.PRIVATE)
		} finally {
			File(checkNotNull(uri.path)).delete()
			check(prefs.edit().apply { readKeys.forEach { remove(it) }; putAll(before) }.commit())
			check(prefs.all.filterKeys { it in readKeys } == before)
		}
		val history = database.getHistoryDao()
		val chapters = database.getChaptersDao()
		assertNull(history.findIncludingDeleted(imported, 0))
		assertTrue(database.getPrivateFavouritesDao().findCategoriesIds(imported).isEmpty())
		assertEquals("UnreadFixtureChapter", chapters.findAll(imported).single().title)

		val active = 81001L
		val deleted = 81002L
		val dual = 81003L
		val normal = 81004L
		val removedFavourite = 81005L
		val unknown = 81006L
		val privateOnly = 81007L
		val historyOnly = 81008L
		val ambiguous = 81009L
		val removedHistory = 81010L
		val removedNormal = 81011L
		val historyAfterRemoval = 81012L
		val fixtures = active..historyAfterRemoval
		val normalCategory = database.getFavouriteCategoriesDao().insert(category("Normal fixture", 1))
		val privateCategory = database.getFavouriteCategoriesDao().insert(category("Private fixture", 2, FavouriteSpace.PRIVATE))
		for (id in fixtures) {
			val owner = manga(id, "Fixture$id", "/fixture/$id")
			database.getMangaDao().upsert(owner)
			chapters.replaceAll(id, listOf(ChapterEntity(id, id, "Chapter$id", 1f, 0, "/c/$id", null, 1, null, owner.source, 0)))
			if (id == dual || id == normal) database.getFavouritesDao().upsert(FavouriteEntity(id, normalCategory, 1, false, 1, 0))
			if (id == removedNormal) database.getFavouritesDao().upsert(FavouriteEntity(id, normalCategory, 1, false, 1, 5))
			if (id == dual || id == removedFavourite || id == privateOnly || id == historyAfterRemoval) {
				database.getPrivateFavouritesDao().upsert(
					PrivateFavouriteEntity(id, privateCategory, 1, false, 1, if (id == removedFavourite || id == historyAfterRemoval) 5L else 0L),
				)
			}
			if (id == active || id == deleted || id == dual) {
				history.upsert(HistoryEntity(id, 1, 2, id, 1, 0f, 0f, 0, 1, 1))
			}
			if (id == historyOnly || id == removedHistory || id == historyAfterRemoval) {
				history.upsert(HistoryEntity(id, 1, 2, id, 7, 0f, 0.5f, if (id == removedHistory) 5L else 0L, 1, 0))
			}
			if (id == historyOnly) {
				database.getChapterProgressDao().upsert(ChapterProgressEntity(id, owner.source, "/c/$id", 0, 7, 0, 14))
				database.getBookmarksDao().upsert(listOf(BookmarkEntity(id, id, id, 7, 0, "/image/$id", 1, 0.5f, "Fixture mark", space = 0)))
			}
		}
		history.delete(deleted, 1)
		chapters.markPrivateCache(dual)
		val journey = database.getReaderJourneyDao()
		for (id in fixtures.toList() + imported) journey.awardCompletion(id, 1, false, 0, 10, 123)
		// A remote snapshot may still contain all the older Normal awards.
		val pins = "fav_pinned_order_42"
		val stale = SyncSnapshot(
			config = SyncConfig(revision = 7, settings = mapOf(
				pins to BackupPrimitive.StringValue("$normal,$privateOnly,$dual"),
				"details_chapter_options_v1_manga_private_grouping" to BackupPrimitive.StringValue("blocked"),
			)),
			readerJourney = journey.getAllChapterAwards().map(::ReaderJourneyBackup),
			favourites = database.getFavouritesDao().findAllForSync().map {
				SyncFavourite(it, MangaBackup(checkNotNull(database.getMangaDao().find(it.mangaId))))
			},
			history = history.findAllForSync().filter { it.space == 0 }.map {
				SyncHistory(it, MangaBackup(checkNotNull(database.getMangaDao().find(it.mangaId))))
			},
			bookmarks = database.getBookmarksDao().dump().toList().map { (owner, marks) -> BookmarkBackup(owner, marks) },
		)
		assertEquals(fixtures.count() + 1, stale.readerJourney.size)
		val cached = setOf(dual, normal, historyOnly, historyAfterRemoval)
		// Verified awards are independent of cache retention. They do not prove chapter ownership.
		val allowed = cached + setOf(removedFavourite, unknown, ambiguous, removedHistory, removedNormal)
		val json = Json { encodeDefaults = true }
		suspend fun checkExports() {
			val entries = exportEntries()
			val zip = json.decodeFromString<List<MangaWithChaptersBackup>>(entries.getValue("chapters"))
			assertEquals(cached, zip.map { it.manga.id }.toSet())
			assertEquals(cached, zip.map { it.chapters.single().mangaId }.toSet())
			assertEquals(cached.map { "/c/$it" }.toSet(), zip.map { it.chapters.single().url }.toSet())
			val positions = json.decodeFromString<List<HistoryBackup>>(entries.getValue(BackupSection.HISTORY.entryName))
			assertEquals(7, positions.single { it.mangaId == historyOnly }.page)
			val marks = json.decodeFromString<List<BookmarkBackup>>(entries.getValue(BackupSection.BOOKMARKS.entryName))
			assertEquals(historyOnly, marks.single().bookmarks.single().chapterId)
			assertFalse(entries.values.any { item.url in it || item.title in it || "UnreadFixtureChapter" in it })
			val awards = json.decodeFromString<List<ReaderJourneyBackup>>(entries.getValue("reader_journey"))
			assertEquals(allowed, awards.map { it.mangaId }.toSet())
			assertEquals(allowed, journey.normalAwardsForExport().map { it.mangaId }.toSet())
			val (isolated, cache) = database.driveExportOwners()
			val payload = json.encodeDrivePayload(stale, isolated, cache).decodeToString()
			val drive = json.decodeFromString<SyncSnapshot>(payload)
			assertEquals(allowed, drive.readerJourney.map { it.mangaId }.toSet())
			assertEquals(mapOf(pins to BackupPrimitive.StringValue("$normal,$dual")), drive.config?.settings)
			assertEquals(setOf(normal, dual), drive.favourites.filter { it.deletedAt == 0L }.map { it.mangaId }.toSet())
			assertEquals(7, drive.history.single { it.mangaId == historyOnly }.page)
			assertEquals(historyOnly, drive.bookmarks.single().bookmarks.single().chapterId)
			assertFalse("\"chapters\":[" in payload || "UnreadFixtureChapter" in payload || item.url in payload)
			for (id in fixtures) assertFalse("\"/c/$id\"" in payload || "Chapter$id" in payload)
			val parents = if (history.findIncludingDeleted(removedHistory, 0) == null) cached else cached + removedHistory
			checkAutoBackup(allowed, cached, parents, historyOnly)
			for (id in listOf(unknown, ambiguous, deleted, removedHistory, removedNormal)) {
				assertEquals("/c/$id", chapters.findAll(id).single().url)
			}
			assertEquals("UnreadFixtureChapter", chapters.findAll(imported).single().title)
		}
		assertTrue(checkNotNull(history.findIncludingDeleted(deleted, 1)).deletedAt > 0)
		checkExports()
		history.gc(Long.MAX_VALUE)
		assertNull(history.findIncludingDeleted(deleted, 1))
		assertTrue(chapters.hasAny(deleted))
		checkExports()
		chapters.replaceAll(imported, chapters.findAll(imported))
		assertTrue(imported in database.getMangaDao().privateCacheOnlyIds())
		chapters.gc(listOf(imported))
		assertFalse(chapters.hasAny(imported))
		assertEquals(listOf(deleted), database.getMangaDao().privateCacheOnlyIds())
		chapters.gc(listOf(deleted), Long.MAX_VALUE)
		assertFalse(chapters.hasAny(deleted))
		assertTrue(database.getMangaDao().privateCacheOnlyIds().isEmpty())
		assertTrue(chapters.hasAny(unknown) && chapters.hasAny(ambiguous))
	}

	private fun checkAutoBackup(awards: Set<Long>, cached: Set<Long>, parents: Set<Long>, progress: Long) {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "export").toFile()
		val agent = object : GuardedAutoBackupAgent() {
			init { attachBaseContext(context) }
		}
		try {
			val source = File(checkNotNull(database.openHelper.readableDatabase.path))
			val staged = File(dir, "staged")
			agent.prepareNormalCopy(source, File(dir, "scratch"), staged)
			android.database.sqlite.SQLiteDatabase.openDatabase(staged.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
				fun ids(table: String) = db.rawQuery("SELECT manga_id FROM $table", null).use { rows ->
					buildSet { while (rows.moveToNext()) add(rows.getLong(0)) }
				}
				assertEquals(awards, ids("reader_journey_chapters"))
				assertEquals(cached, ids("chapters"))
				assertEquals(parents, ids("manga"))
				assertEquals(cached, ids("manga WHERE chapters_initialized = 1"))
				assertEquals(setOf(progress), ids("chapter_progress WHERE space = 0 AND page = 7"))
				assertEquals(cached, ids("chapters WHERE url = '/c/' || manga_id"))
				assertTrue(ids("private_chapter_cache").isEmpty())
			}
		} finally {
			dir.deleteRecursively()
		}
	}

	private suspend fun exportEntries(): Map<String, String> {
		val bytes = ByteArrayOutputStream()
		ZipOutputStream(bytes).use { repository.createBackup(it, null) }
		val entries = mutableMapOf<String, String>()
		ZipInputStream(bytes.toByteArray().inputStream()).use { input ->
			while (true) {
				val entry = input.nextEntry ?: break
				check(entries.put(entry.name, input.readBytes().decodeToString()) == null)
			}
		}
		return entries
	}

	@Test
	fun normalZipChecksOwnershipAcrossChaptersPreferencesBookmarksFeedAndTracking() = runTest {
		val normal = database.getFavouriteCategoriesDao().insert(category("Public fixture", 1))
		val hidden = database.getFavouriteCategoriesDao().insert(category("HiddenFixtureCategory", 2, FavouriteSpace.PRIVATE))
		val publicId = 890001001L
		val dualId = 890001002L
		val hiddenId = 890001003L
		val unlistedId = 890001004L
		val ratings = database.getChapterRatingsDao()
		for (id in listOf(publicId, dualId, hiddenId, unlistedId)) {
			val owner = manga(id, "Fixture$id", "/fixture/$id")
			database.getMangaDao().upsert(owner)
			if (id == publicId || id == dualId) database.getFavouritesDao().upsert(FavouriteEntity(id, normal, 1, false, 1, 0))
			if (id == hiddenId || id == dualId) database.getPrivateFavouritesDao()
				.upsert(PrivateFavouriteEntity(id, hidden, 1, false, 1, 0))
			val chapter = id + 100
			database.getHistoryDao().upsert(HistoryEntity(id, 1, 2, chapter, 1, 0f, 0f, 0, 1, if (id == publicId) 0 else 1))
			database.getChaptersDao().replaceAll(id, listOf(
				ChapterEntity(chapter, id, "Chapter$id", 1f, 0, "/chapter/$id", null, 1, null, owner.source, 0),
			))
			database.getPreferencesDao().upsert(MangaPrefsEntity(id, 1, 0f, 0f, false, false, false, "Override$id", null, null))
			database.getBookmarksDao().upsert(listOf(BookmarkEntity(id, id, chapter, 1, 0, "/image/$id", 1, 0f, "Note$id", space = 0)))
			val key = org.koitharu.kotatsu.details.data.ChapterPersonalKey(owner.source, "/chapter/$id")
			ratings.edit(id, 0, key, 3)
			if (id == dualId || id == hiddenId) ratings.edit(id, 1, key, 5)
			database.getTracksDao().upsert(TrackEntity(id, chapter, 1, 1, 1, 0, null, feedSpace = 0))
			database.getTrackLogsDao().insert(TrackLogEntity(mangaId = id, chapters = "Feed$id", createdAt = 1, isUnread = true, space = 0))
			for (space in listOf(-1, 1)) database.getTrackLogsDao().insert(
				TrackLogEntity(mangaId = id, chapters = "Protected$id", createdAt = 1, isUnread = true, space = space))
			database.getScrobblingDao().upsert(ScrobblingEntity(5, 3, id, 4, null, 1, "Link$id", 0f))
			database.getStatsDao().upsert(StatsEntity(id, 1, 500, 1))
		}
		val entries = exportEntries()
		for (text in entries.values) {
			assertFalse(hiddenId.toString() in text || unlistedId.toString() in text || "HiddenFixtureCategory" in text)
		}
		for (id in listOf(publicId, dualId)) {
			for (section in listOf(BackupSection.CHAPTERS, BackupSection.FEED, BackupSection.FAVOURITES, BackupSection.STATS)) {
				assertTrue(section.name, id.toString() in entries.getValue(section.entryName))
			}
			for (section in listOf(BackupSection.MANGA_PREFS, BackupSection.BOOKMARKS, BackupSection.SCROBBLING)) {
				assertEquals(section.name, id == publicId, id.toString() in entries.getValue(section.entryName))
			}
			val feed = entries.getValue(BackupSection.FEED.entryName)
			assertFalse("Protected" in feed)
			assertTrue("\"logs_v2\"" in feed && "\"tracks_v2\"" in feed && "\"logs\":" !in feed)
			assertTrue("Feed$id" in feed && (id + 100).toString() in feed)
		}
		assertTrue(publicId.toString() in entries.getValue(BackupSection.HISTORY.entryName))
		assertFalse(dualId.toString() in entries.getValue(BackupSection.HISTORY.entryName))
		assertFalse(LocalBackupRepository.PRIVATE_RATINGS_ENTRY in entries)
		val normalRatings = zipJson.decodeFromString<List<org.koitharu.kotatsu.backup.local.data.model.ChapterRatingBackup>>(
			entries.getValue(LocalBackupRepository.NORMAL_RATINGS_ENTRY),
		)
		assertEquals(listOf(publicId, dualId), normalRatings.map { it.mangaId })
		assertTrue(normalRatings.all { it.space == 0 && it.rating == 3 })
		val archive = ByteArrayOutputStream()
		ZipOutputStream(archive).use { output ->
			for ((name, text) in entries) {
				output.putNextEntry(ZipEntry(name))
				output.write(text.encodeToByteArray())
				output.closeEntry()
			}
		}
		database.clearAllTables()
		ZipInputStream(archive.toByteArray().inputStream()).use { input ->
			val result = repository.restoreBackup(input, setOf(BackupSection.CHAPTERS), null)
			assertTrue(result.failures.toString(), result.isAllSuccess)
		}
		for (rating in normalRatings) {
			assertEquals(3, ratings.find(rating.mangaId, 0, rating.source, rating.url)?.rating)
		}
		assertEquals(0, ratings.countRated(1))
	}

	@Test
	fun driveBookmarkDeletionAndStaleReplayAffectOnlyNormal() = runTest {
		val settings = SyncSettings(InstrumentationRegistry.getInstrumentation().targetContext)
		val original = settings.isDeletionSyncDisabled
		val id = 891220008L
		database.getMangaDao().upsert(manga(id, "Shared", "/shared"))
		val title = MangaBackup(checkNotNull(database.getMangaDao().find(id)))
		val dao = database.getBookmarksDao()
		val normal = BookmarkEntity(id, 44, 7, 3, 43, "one", 8, .2f, "public", space = 0)
		val secret = normal.copy(note = "vault", space = 1, scroll = 88)
		val section = setOf(SyncContent.BOOKMARKS)
		val remote = SyncSnapshot(normalBookmarkDeletions = mapOf(id to mapOf(44L to 9L)))
		try {
			dao.upsert(listOf(normal, secret))
			settings.isDeletionSyncDisabled = true
			drive.applyToDatabase(remote, false, section)
			assertEquals(normal, dao.findForMangaPage(id, 44, 0))
			settings.isDeletionSyncDisabled = false
			val deleted = drive.applyToDatabase(remote, false, section)
			assertTrue(deleted.bookmarks.isEmpty())
			assertEquals(9L, dao.deletedAt(id, 44, 0))
			assertNull(dao.deletedAt(id, 44, 1))
			suspend fun replay(row: BookmarkEntity) = drive.applyToDatabase(
				SyncSnapshot(bookmarks = listOf(BookmarkBackup(title, listOf(BookmarkBackup.Item(row))))),
				false, section,
			)
			assertTrue(replay(normal).bookmarks.isEmpty())
			assertTrue(replay(secret.copy(updatedAt = 40)).bookmarks.isEmpty())
			assertTrue(dao.findAll(id, 0).isEmpty())
			val restored = normal.copy(updatedAt = 10)
			val outgoing = replay(restored)
			assertEquals(restored, dao.findForMangaPage(id, 44, 0))
			assertEquals(secret, dao.findForMangaPage(id, 44, 1))
			val wire = Json.encodeDrivePayload(outgoing, emptySet()).decodeToString()
			assertTrue("public" in wire)
			assertFalse("vault" in wire)
			dao.remove(restored)
			assertTrue(replay(restored).bookmarks.isEmpty())
			assertEquals(secret, dao.findForMangaPage(id, 44, 1))
		} finally { settings.isDeletionSyncDisabled = original }
	}

	@Test
	fun replayCannotReplaceSharedOrPrivatePersonalData() = runTest {
		val normal = database.getFavouriteCategoriesDao().insert(category("Normal", 1))
		val hidden = database.getFavouriteCategoriesDao().insert(category("Private", 2, FavouriteSpace.PRIVATE))
		val ids = listOf(891200001L, 891200002L)
		val sections = setOf(BackupSection.CHAPTERS, BackupSection.BOOKMARKS, BackupSection.MANGA_PREFS)
		val titles = ids.map { id ->
			val owner = manga(id, "Fixture$id", "/fixture/$id")
			database.getMangaDao().upsert(owner)
			database.getBookmarksDao().insert(BookmarkEntity(id, 7, 9, 1, 0, "", 1, 0f, "old", space = 0))
			database.getChapterPersonalDao().upsert(ChapterPersonalEntity(id, owner.source, "/c", 1, "old"))
			database.getPreferencesDao().upsert(MangaPrefsEntity(id, 1, 0f, 0f, false, false, false, "old", null, null))
			MangaBackup(checkNotNull(database.getMangaDao().find(id)))
		}
		val archive = ByteArrayOutputStream()
		assertFalse(ZipOutputStream(archive).use { repository.createBackup(it, null, sections) })
		val stale = SyncSnapshot(
			bookmarks = titles.map { BookmarkBackup(it, listOf(BookmarkBackup.Item(it.id, 7, 9, 1, 0, "", 1, 0f, "old"))) },
			config = SyncConfig(mangaPrefs = ids.map { SyncMangaPrefs(checkNotNull(database.getPreferencesDao().find(it))) }),
		)
		for (title in titles) {
			val id = title.id
			if (id == ids.first()) database.getFavouritesDao().upsert(FavouriteEntity(id, normal, 1, false, 1, 0))
			database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(id, hidden, 1, false, 1, 0))
			database.getBookmarksDao().upsert(listOf(BookmarkEntity(id, 7, 9, 1, 0, "", 1, 0f, "keep", space = 0)))
			database.getChapterPersonalDao().upsert(ChapterPersonalEntity(id, title.source, "/c", 5, "keep"))
			database.getPreferencesDao().upsert(MangaPrefsEntity(id, 1, 0f, 0f, false, false, false, "keep", null, null))
		}
		assertTrue(ZipOutputStream(ByteArrayOutputStream()).use { repository.createBackup(it, null, sections) })
		val report = LocalBackupRepository.RestoreDiagnostics()
		ZipInputStream(archive.toByteArray().inputStream()).use {
			assertTrue(repository.restoreBackup(it, sections, null, report).failures.isEmpty())
		}
		assertTrue(report.skippedPersonalData)
		var skipped = false
		drive.applyToDatabase(stale, true, setOf(SyncContent.BOOKMARKS, SyncContent.CUSTOM_COVERS), onSkip = { skipped = true })
		assertTrue(skipped)
		for (title in titles) {
			assertEquals("keep", database.getBookmarksDao().findAll(title.id, 0).single().note)
			assertEquals("keep", database.getPreferencesDao().find(title.id)?.titleOverride)
			assertEquals(ChapterPersonalEntity(title.id, title.source, "/c", 5, "keep"),
				database.getChapterPersonalDao().findAll(listOf(title.id)).single())
		}
	}

	@Test
	fun legacyReviewMovesOnlySelectedDualTitleRowsAndRollsBackOnExpiry() = runTest {
		val ids = seedHistoryOwners(891100000L).map { it.mangaId }
		val logs = database.getTrackLogsDao()
		val tracks = database.getTracksDao()
		val sql = database.openHelper.writableDatabase
		val review = LegacyFeedReview(database) { true }
		for ((space, decision) in listOf(0 to ReviewDecision.NORMAL, 1 to ReviewDecision.PRIVATE)) {
			val id = ids[space]
			tracks.upsert(TrackEntity(id, 41, 3, 50, 60, 0, null, feedSpace = 0))
			tracks.setCounter(id, 7, 1)
			sql.execSQL("INSERT INTO feed_counters VALUES ($id,-1,19)")
			val old = "legacy:$id"
			val logId = logs.insert(TrackLogEntity(mangaId = id, chapters = "Old$id", chapterIds = "41",
				createdAt = 12, isUnread = true, eventId = old))
			val rows = review.load()
			assertEquals(2, rows.size)
			assertEquals(19, rows.single { it.count != null }.count)
			assertEquals(12L, rows.single { it.chapters != null }.time)
			assertEquals(space + 1, logs.physicalSize())
			assertEquals(0, logs.findAllForSync().count { it.mangaId == id })
			assertEquals(ReviewResult.DONE, review.decide(rows, ReviewDecision.KEEP))
			assertEquals(rows, review.load())
			var revoked = false
			val expires = LegacyFeedReview(database) {
				// Revoke only after Room has changed the event in this transaction.
				if (sql.inTransaction()) sql.query("SELECT space FROM track_logs WHERE id=$logId").use {
					if (it.moveToFirst() && it.getInt(0) == space) revoked = true
				}
				!revoked
			}
			try {
				expires.decide(rows, decision)
				error("Expected revoked review to abort")
			} catch (_: CancellationException) {
				assertTrue(revoked)
			}
			assertEquals(rows, review.load())
			assertEquals(3, tracks.findNewChapters(id, 0))
			assertEquals(7, tracks.findNewChapters(id, 1))
			assertEquals(ReviewResult.DONE, review.decide(rows, decision))
			assertEquals(ReviewResult.CHANGED, review.decide(rows, decision))
			val event = checkNotNull(logs.findById(logId))
			assertEquals(space, event.space)
			assertTrue(SyncFeedEntry.EVENT_ID.matches(event.eventId))
			assertEquals("41", event.chapterIds)
			assertEquals(if (space == 0) 22 else 3, tracks.findNewChapters(id, 0))
			assertEquals(if (space == 1) 26 else 7, tracks.findNewChapters(id, 1))
			assertEquals(tracks.findNewChapters(id, 0), tracks.find(id)?.newChapters)
			assertEquals(41L, tracks.find(id)?.lastChapterId)
			assertTrue(review.load().isEmpty())
		}
		assertEquals(listOf(ids[0]), logs.findAllForSync().map { it.mangaId })
		assertEquals(1, logs.observeUnreadCount(0).first())
		assertEquals(1, logs.observeUnreadCount(1).first())
		val zip = exportEntries().getValue(BackupSection.FEED.entryName)
		assertTrue("Old${ids[0]}" in zip && "Old${ids[1]}" !in zip)
		assertTrue(logs.deletions().isEmpty())
	}

	@Test
	fun legacyReviewDefersFullBatchAndDeletesWithoutNormalTombstones() = runTest {
		val id = seedHistoryOwners(891200000L).first().mangaId
		val title = MangaBackup(checkNotNull(database.getMangaDao().find(id)))
		val logs = database.getTrackLogsDao()
		val review = LegacyFeedReview(database) { true }
		val original = logs.insert(TrackLogEntity(mangaId = id, chapters = "LocalOld", createdAt = 42, isUnread = true))
		database.openHelper.writableDatabase.execSQL("INSERT INTO feed_counters VALUES ($id,-1,5)")
		repeat(119) { logs.insert(TrackLogEntity(mangaId = id, chapters = "Protected", createdAt = 1, isUnread = true, space = 1)) }
		logs.hold(HeldFeedRow.archive("log", 0, Json.encodeToString(SyncFeedEntry(id, "ImportedOld", "45", 3, true, title))))
		logs.hold(HeldFeedRow.archive("track", 0, Json.encodeToString(SyncTrack(id, 41, 8, 1, 2, 0, manga = title))))
		val rows = review.load()
		assertEquals(4, rows.size)
		assertEquals(0, logs.count())
		assertEquals(0, logs.observeUnreadCount(0).first())
		assertEquals(ReviewResult.FULL, review.decide(rows, ReviewDecision.NORMAL))
		assertEquals(rows, review.load())
		assertEquals(120, logs.physicalSize())
		assertEquals(ReviewResult.DONE, review.decide(rows.filter { it.payload == null }, ReviewDecision.DELETE))
		assertNull(logs.findById(original))
		assertEquals(119, logs.physicalSize())
		assertEquals(ReviewResult.DONE, review.decide(review.load(), ReviewDecision.PRIVATE))
		assertEquals(120, logs.physicalSize())
		assertEquals(119, logs.findAllForManga(id).count { it.chapters == "Protected" })
		assertEquals(1, logs.findAllForManga(id).single { it.chapters == "ImportedOld" }.space)
		assertEquals(8, database.getTracksDao().findNewChapters(id, 1))
		assertTrue(review.load().isEmpty())
		logs.hold(HeldFeedRow.archive("log", 1, "invalid"))
		val broken = review.load()
		assertFalse(broken.single().readable)
		assertEquals(ReviewResult.UNAVAILABLE, review.decide(broken, ReviewDecision.PRIVATE))
		assertEquals(ReviewResult.DONE, review.decide(broken, ReviewDecision.DELETE))
		assertTrue(logs.heldForReview().isEmpty())
		assertTrue(logs.deletions().isEmpty())
	}

	@Test
	fun legacyReviewRestoresOnlyConfirmedArchiveParentsAndRejectsCollisions() = runTest {
		val id = 891300000L
		val title = MangaBackup(id, "Held title", url = "/held", publicUrl = "/held", coverUrl = "", source = "MIHON_123")
		val logs = database.getTrackLogsDao()
		val review = LegacyFeedReview(database) { true }
		logs.hold(HeldFeedRow.archive("log", 1, Json.encodeToString(SyncFeedEntry(id, "Detached", "12", 3, true, title))))
		logs.hold(HeldFeedRow.archive("track", 2, Json.encodeToString(SyncTrack(id, 42, 11, 9, 8, 0, manga = title))))
		val rows = review.load()
		assertNull(database.getMangaDao().find(id))
		assertEquals(ReviewResult.DONE, review.decide(rows, ReviewDecision.NORMAL))
		assertEquals("Held title", database.getMangaDao().find(id)?.manga?.title)
		assertEquals(11, database.getTracksDao().findNewChapters(id))
		assertEquals(0L, database.getTracksDao().find(id)?.lastChapterId)
		assertEquals("Detached", logs.findAllForSync().single().chapters)
		val other = MangaBackup(id, "Other", url = "/other", publicUrl = "/other", coverUrl = "", source = "MIHON_999")
		logs.hold(HeldFeedRow.archive("log", 3, Json.encodeToString(SyncFeedEntry(id, "Collision", "45", 4, true, other))))
		assertEquals(ReviewResult.UNAVAILABLE, review.decide(review.load(), ReviewDecision.NORMAL))
		assertEquals("Held title", database.getMangaDao().find(id)?.manga?.title)
		assertEquals("Collision", review.load().single().chapters)
		assertEquals(1, logs.physicalSize())
	}

	@Test
	fun mixedFeedArchiveHoldsUnassignedRowsWithoutImportingTheirCounters() = runTest {
		val id = 890009900L
		database.getMangaDao().upsert(manga(id, "Fixture", "/fixture/$id"))
		val title = MangaBackup(checkNotNull(database.getMangaDao().find(id)))
		val json = Json { encodeDefaults = true }
		fun log(owner: Int, name: String) = json.encodeToString(SyncFeedEntry.serializer(),
			SyncFeedEntry( id, name, "41", 1, true, title, owner, java.util.UUID.randomUUID().toString()))
		val legacy = json.encodeToString(SyncTrack.serializer(), SyncTrack(id, 41, 90, 1, 1, 0, manga = title))
		val archive = ByteArrayOutputStream()
		ZipOutputStream(archive).use { zip ->
			zip.putNextEntry(ZipEntry(BackupSection.FEED.entryName))
			zip.write("""{"tracks":[$legacy],"logs":[${log(0, "old")}],
				"logs_v2":[${log(0, "normal")},${log(-1, "unknown")},${log(1, "private")}]}""".toByteArray())
		}
		repeat(2) {
			ZipInputStream(archive.toByteArray().inputStream()).use {
				assertTrue(repository.restoreBackup(it, setOf(BackupSection.FEED), null).failures.isEmpty())
			}
			assertEquals(listOf("normal"), database.getTrackLogsDao().findAllForManga(id).map { it.chapters })
			assertEquals(0, database.getTracksDao().findNewChapters(id))
			database.openHelper.writableDatabase.query("SELECT COUNT(*) FROM feed_quarantine").use {
				check(it.moveToFirst()); assertEquals(4, it.getInt(0))
			}
		}
		val review = LegacyFeedReview(database) { true }
		val rows = review.load()
		assertEquals(4, rows.size)
		assertEquals(90, rows.single { it.count != null }.count)
		val feed = exportEntries().getValue(BackupSection.FEED.entryName)
		assertTrue("\"normal\"" in feed)
		for (label in listOf("old", "unknown", "private")) assertFalse("\"$label\"" in feed)
		assertFalse("\"chapters_new\":90" in feed)
		assertEquals(1, database.getTrackLogsDao().observeUnreadCount().first())
		val selected = rows.filter { it.chapters == "old" || it.count != null }
		assertEquals(ReviewResult.UNAVAILABLE, review.decide(selected, ReviewDecision.PRIVATE))
		assertEquals(rows, review.load())
		assertEquals(ReviewResult.DONE, review.decide(selected, ReviewDecision.NORMAL))
		assertEquals(90, database.getTracksDao().findNewChapters(id))
		assertEquals(setOf("unknown", "private"), review.load().map { it.chapters }.toSet())
		assertEquals(setOf("normal", "old"), database.getTrackLogsDao().findAllForSync().map { it.chapters }.toSet())
	}

	@Test
	fun driveRechecksExplicitNormalDeletionBetweenFeedEntries() = runTest {
		val id = 890009901L
		database.getMangaDao().upsert(manga(id, "Feed", "/fixture/$id"))
		val title = MangaBackup(checkNotNull(database.getMangaDao().find(id)))
		val logs = database.getTrackLogsDao()
		val settings = SyncSettings(InstrumentationRegistry.getInstrumentation().targetContext)
		val old = settings.syncedNormalEvents
		fun event() = SyncFeedEntry(id, "Chapter", "41", 1, true, title, 0, java.util.UUID.randomUUID().toString())
		val first = event()
		val next = event()
		val cleared = event()
		val sql = database.openHelper.writableDatabase
		try {
			settings.syncedNormalEvents = setOf(next.eventId, cleared.eventId)
			logs.insert(cleared.toEntity())
			logs.clear(0)
			val remote = listOf(first, next, cleared)
			val deleted = logs.deletions().intersect(settings.syncedNormalEvents)
			assertEquals(setOf(cleared.eventId), deleted)
			assertEquals(listOf(first, next), SyncMerger.mergeFeed(emptyList(), remote, deleted))
			// Model an explicit deletion committed after the batch starts and before the next entry.
			sql.execSQL("""CREATE TEMP TRIGGER delete_next AFTER INSERT ON track_logs
				WHEN NEW.event_id='${first.eventId}' BEGIN
				INSERT INTO feed_deletions(identity) VALUES ('${next.eventId}'); END""")
			drive.applyToDatabase(SyncSnapshot(feed = remote), false, setOf(SyncContent.FEED))
			assertEquals(listOf(first.eventId), logs.findAllForSync().map { it.eventId })
			assertEquals(settings.syncedNormalEvents, logs.deletions().toSet())
		} finally {
			sql.execSQL("DROP TRIGGER IF EXISTS temp.delete_next")
			settings.syncedNormalEvents = old
		}
	}

	@Test
	fun driveUploadRechecksPrivateOwnershipAfterNormalDeletionWithSyncOnAndOff() = runTest {
		val dao = database.getFavouritesDao()
		val categories = database.getFavouriteCategoriesDao()
		val removed = categories.insert(category("Removed membership", 1))
		val retained = categories.insert(category("Retained membership", 2))
		val hidden = categories.insert(category("Hidden membership", 3, FavouriteSpace.PRIVATE))
		val now = System.currentTimeMillis()
		for (id in 41L..43L) {
			database.getMangaDao().upsert(manga(id, "Fixture$id", "/fixture/$id"))
			dao.upsert(FavouriteEntity(id, removed, 7, true, now - 100, now))
			if (id != 41L) dao.upsert(FavouriteEntity(id, retained, 8, false, now - 50, 0))
		}
		val rows = dao.findAllForSync().map { SyncFavourite(it, MangaBackup(checkNotNull(database.getMangaDao().find(it.mangaId)))) }
		assertTrue(database.getMangaDao().privateOnlyExportIds().isEmpty())
		// The owner changes after the rows have already been materialized.
		for (id in listOf(41L, 43L)) database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(id, hidden, 1, false, now, 0))
		val json = Json { encodeDefaults = true }
		for (propagate in listOf(true, false)) {
			val snapshot = SyncSnapshot(favourites = SyncMerger.mergeFavourites(rows, emptyList(), propagate))
			val payload = json.encodeDrivePayload(snapshot, database.getMangaDao().privateOnlyExportIds().toSet()).decodeToString()
			assertFalse("Fixture41" in payload || "/fixture/41" in payload)
			assertTrue("Fixture42" in payload && "Fixture43" in payload)
			val result = json.decodeFromString(SyncSnapshot.serializer(), payload).expandFavouriteDeletions()
			val deleted = result.favourites.filter { it.deletedAt != 0L }
			assertEquals(if (propagate) setOf(41L, 42L, 43L) else emptySet<Long>(), deleted.map { it.mangaId }.toSet())
			if (propagate) {
				val key = deleted.single { it.mangaId == 41L }
				assertNull(key.manga)
				assertEquals(removed, key.categoryId)
				assertEquals(now, key.deletedAt)
			}
		}
	}

	@Test
	fun zipAndDriveKeepNormalChapterSettingsAndFilterLegacyPinValuesWithoutLosingUndo() = runTest {
		val prefs = PreferenceManager.getDefaultSharedPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
		val normal = database.getFavouriteCategoriesDao().insert(category("Normal fixture", 1))
		val hidden = database.getFavouriteCategoriesDao().insert(category("Private fixture", 2, FavouriteSpace.PRIVATE))
		for (id in 101L..104L) {
			database.getMangaDao().upsert(manga(id, "Fixture$id", "/fixture/$id"))
			if (id <= 103L) database.getFavouritesDao().upsert(FavouriteEntity(id, normal, 1, false, 1, if (id == 102L) 2L else 0L))
			if (id >= 102L) database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(id, hidden, 1, false, 1, 0))
		}
		val pins = "fav_pinned_order_42"
		val legacy = "chapter_page_reset_stamp_101_1"
		val expected = buildMap<String, BackupPrimitive> {
			put(pins, BackupPrimitive.StringValue("101,103"))
			put("epub_book_settings.101.theme", BackupPrimitive.StringValue("normal"))
			put(legacy, BackupPrimitive.LongValue(-4))
			put("chapter_page_reset_stamp_103_2_0", BackupPrimitive.LongValue(5))
			for (type in listOf("manga", "novel")) {
				put("details_chapter_options_v1_${type}_normal", BackupPrimitive.StringValue("normal"))
				put("details_chapter_options_v1_${type}_normal_grouping", BackupPrimitive.StringValue("normal-group"))
			}
		}
		val blocked = buildMap<String, BackupPrimitive> {
			put("epub_book_settings.103.theme", BackupPrimitive.StringValue("shared"))
			put("epub_book_settings.104.theme", BackupPrimitive.StringValue("private"))
			put("chapter_page_reset_stamp_101_1_1", BackupPrimitive.LongValue(-8))
			for (type in listOf("manga", "novel")) {
				put("details_chapter_options_v1_${type}_private", BackupPrimitive.StringValue("blocked"))
				put("details_chapter_options_v1_${type}_private_grouping", BackupPrimitive.StringValue("blocked-group"))
			}
		}
		val old = expected + blocked + (pins to BackupPrimitive.StringValue("101,102,103"))
		val keys = old.keys
		fun snapshot() = prefs.all.filterKeys { it in keys }
		val before = snapshot()
		fun replace(values: Map<String, *>) {
			check(prefs.edit().apply { keys.forEach { remove(it) }; putAll(values) }.commit())
			check(snapshot() == values)
		}
		val zipJson = Json { classDiscriminator = "_t" }
		val driveJson = Json { encodeDefaults = true }
		try {
			val original = old.mapValues { it.value.rawValue() }
			replace(original)
			val zip = ByteArrayOutputStream()
			assertTrue(ZipOutputStream(zip).use { repository.createBackup(it, null, setOf(BackupSection.SETTINGS)) })
			ZipInputStream(zip.toByteArray().inputStream()).use { input ->
				while (checkNotNull(input.nextEntry).name != BackupSection.SETTINGS.entryName) input.closeEntry()
				val settings = zipJson.decodeFromString<Map<String, BackupPrimitive>>(input.readBytes().decodeToString())
				check(settings.filterKeys { it in keys } == expected)
			}
			val remote = SyncSnapshot(config = SyncConfig(revision = 7, settings = old))
			val owners = database.getMangaDao().privateOnlyExportIds().toSet()
			assertEquals(setOf(102L, 104L), owners)
			val payload = driveJson.encodeDrivePayload(remote, owners, personalBlocked = database.getMangaDao().personalBlockedIds().toSet())
			assertEquals(expected, driveJson.decodeFromString<SyncSnapshot>(payload.decodeToString()).config?.settings)
			check(snapshot() == original)

			// A different local Private-only pin must survive, but the incoming 102 must never be applied.
			val local = blocked.mapValues { if (it.value is BackupPrimitive.LongValue) 11L else "local" } +
				(pins to "99,104")
			val restored = expected.mapValues { it.value.rawValue() } + local + (pins to "101,104,103")
			replace(local)
			val legacyZip = ByteArrayOutputStream()
			ZipOutputStream(legacyZip).use { output ->
				output.putNextEntry(ZipEntry(BackupSection.SETTINGS.entryName))
				output.write(zipJson.encodeToString(old).encodeToByteArray())
				output.closeEntry()
			}
			ZipInputStream(legacyZip.toByteArray().inputStream()).use { input ->
				assertTrue(repository.restoreBackup(input, setOf(BackupSection.SETTINGS), null).isAllSuccess)
			}
			check(snapshot() == restored)
			replace(local)
			val legacyDrive = driveJson.decodeFromString<SyncSnapshot>(driveJson.encodeToString(remote))
			drive.applyToDatabase(legacyDrive, remoteConfigWon = true, enabled = setOf(SyncContent.SETTINGS))
			check(snapshot() == restored)
		} finally {
			replace(before)
		}
	}

	@Test
	fun legacyExportFailsClosedOnUnreadableSettingsAndExpiredBackgroundUnlock() {
		val base = InstrumentationRegistry.getInstrumentation().targetContext
		val dir = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "security").toFile()
		val isolated = object : android.content.ContextWrapper(base) {
			override fun getNoBackupFilesDir() = dir
		}
		try {
			val file = File(dir, "private_favourites_security.properties")
			for (bad in listOf("", "protection=unknown", "protection=PIN", "protection=NONE\nbroken=\\uZZZZ")) {
				file.writeText(bad)
				assertFalse(PrivateFavouritesSecurityStore(isolated).permitsLegacyExport { true })
			}
			file.writeText("protection=NONE")
			val security = PrivateFavouritesSecurityStore(isolated)
			assertTrue(security.permitsLegacyExport { false })
			file.delete()
			assertFalse(security.permitsLegacyExport { true })
			assertTrue(PrivateFavouritesSession.isFreshUnlock(true, 1L, 30001L))
			assertFalse(PrivateFavouritesSession.isFreshUnlock(true, 1L, 30002L))
			assertFalse(PrivateFavouritesSession.isFreshUnlock(false, null, 100L))
		} finally {
			dir.deleteRecursively()
		}
	}

	@Test
	fun restoreMihonFixture_reconnectsExactSourceIdentityWithSyntheticLoader() = runTest {
		val manager = mihonBackupManagerProvider.get()
		val sourceId = 910740000000021L
		val otherId = 910740000000022L
		val sourceName = "MIHON_$sourceId"
		val displayName = "Recovery fixture"
		val mangaUrl = "/fixture/recovery/manga"
		val chapterUrl = "/fixture/recovery/chapter"
		val packageName = "fixture.extension.en.recovery"
		val fixture = MihonBackup(
			backupManga = listOf(MihonBackupManga(
				source = sourceId, url = mangaUrl, title = "Recovery title",
				chapters = listOf(MihonBackupChapter(
					url = chapterUrl, name = "Chapter 1", chapterNumber = 1f, read = true, lastPageRead = 5,
				)),
				history = listOf(MihonBackupHistory(url = chapterUrl, lastRead = 1000L)),
			)),
			backupSources = listOf(MihonBackupSource(name = displayName, sourceId = sourceId)),
		)
		val options = MihonBackupManager.Options(
			appSettings = false, sourceSettings = false, extensionRepoSettings = false, tracking = false,
		)
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		var results: List<MihonLoadResult> = emptyList()
		// Use the production facade with synthetic loader results, without installing an APK.
		val facade = createMihonExtensionFacade(
			context, backgroundScope, { results }, MihonNovelIdentityRegistry(),
		) { }
		fun loaded(idValue: Long) = MihonLoadResult.Success(
			packageName, displayName, 1L, "1.0", 1.4, "en", false,
			listOf(object : CatalogueSource {
				override val id = idValue
				override val name = displayName
				override val lang = "en"
			}),
		)
		val uri = writeReportingFixture(fixture)
		try {
			val report = manager.restoreBackup(uri, options)
			assertEquals(listOf(displayName), report.missingSources)
			val mangaId = mihonMangaId(sourceName, mangaUrl)
			val dao = database.getMangaDao()
			val stored = dao.findByIds(listOf(mangaId)).single()
			val chapters = database.getChaptersDao().findAll(mangaId)
			val chapter = chapters.single()
			val history = checkNotNull(database.getHistoryDao().find(mangaId, 0))
			val categories = database.getFavouritesDao().findCategoriesIds(mangaId)
			assertEquals(sourceName, stored.manga.source)
			assertEquals(displayName, stored.manga.sourceTitle)
			val missing = stored.toManga().source as MissingMangaSource
			assertEquals(sourceName, missing.name)
			assertEquals(displayName, missing.cachedTitle)
			assertEquals(sourceName, chapter.source)
			assertEquals(chapter.chapterId, history.chapterId)
			assertEquals(5, history.page)
			assertTrue(categories.isNotEmpty())

			val sourceNames = dao.findExternalSourcesInLibrary()
			val index = mapOf(
				sourceId to (packageName to displayName),
				otherId to ("fixture.extension.en.other" to displayName),
			)
			assertEquals(
				listOf(RecommendedExtensionRef(packageName, displayName)),
				collectRecommendedExtensionRefs(sourceNames, emptySet(), emptySet(), index),
			)
			facade.loadExtensions()
			assertNull(facade.getWrappedSourceByName(stored.manga.source))
			results = listOf(loaded(otherId))
			facade.loadExtensions()
			assertNull(facade.getWrappedSourceByName(stored.manga.source))
			results = listOf(loaded(sourceId))
			facade.loadExtensions()
			assertEquals(sourceId, facade.getWrappedSourceByName(missing.name)?.sourceId)
			// A formerly available source must disappear when its loader result becomes untrusted.
			results = listOf(MihonLoadResult.Untrusted(packageName, displayName, 1L, "1.0"))
			facade.loadExtensions()
			assertNull(facade.getWrappedSourceByName(missing.name))
			results = listOf(loaded(sourceId))
			facade.loadExtensions()
			val resolved = checkNotNull(facade.getWrappedSourceByName(missing.name))
			assertEquals(sourceId, resolved.sourceId)
			val liveManga = SManga.create().apply {
				url = mangaUrl
				title = "Recovery title"
			}.toManga(resolved)
			val liveChapter = SChapter.create().apply {
				url = chapterUrl
				name = "Chapter 1"
				chapter_number = 1f
			}.toMangaChapter(resolved)
			assertEquals(stored.manga.id, liveManga.id)
			assertEquals(chapter.chapterId, liveChapter.id)
			assertEquals(sourceName, liveManga.source.name)
			assertTrue(collectRecommendedExtensionRefs(sourceNames, setOf(sourceId), setOf(packageName), index).isEmpty())
			assertEquals(stored.manga, dao.findByIds(listOf(mangaId)).single().manga)
			assertEquals(chapters, database.getChaptersDao().findAll(mangaId))
			assertEquals(history, database.getHistoryDao().find(mangaId, 0))
			assertEquals(categories, database.getFavouritesDao().findCategoriesIds(mangaId))
		} finally {
			File(checkNotNull(uri.path)).delete()
		}
	}

	private fun writeReportingFixture(backup: MihonBackup): Uri {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val file = File.createTempFile("mihon_report_", ".tachibk", context.cacheDir)
		GZIPOutputStream(file.outputStream()).use {
			it.write(ProtoBuf.encodeToByteArray(MihonBackup.serializer(), backup))
		}
		return Uri.fromFile(file)
	}

	private fun reportingFixture(trackerItems: List<Pair<Int, Int>>): MihonBackup = MihonBackup(
		backupManga = listOf(MihonBackupManga(
			source = 123,
			url = "https://fixture.example/manga/1",
			title = "Report fixture",
			favorite = true,
			categories = listOf(1),
			tracking = trackerItems.mapIndexed { index, (syncId, status) ->
				MihonBackupTracking(
					syncId = syncId,
					libraryId = (100 + index).toLong(),
					mediaId = (200 + index).toLong(),
					status = status,
					score = 8f,
					lastChapterRead = 1f,
					title = "Report fixture",
				)
			},
		)),
		backupCategories = listOf(MihonBackupCategory(name = "Report fixture", id = 1, order = 0)),
		backupSources = listOf(MihonBackupSource(name = "Fixture Source", sourceId = 123)),
	)

	@Test
	fun rawIntegerCollisionAndTargetedRepairUseRealSharedPreferences() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val prefs = instrumentation.targetContext.getSharedPreferences("restore_type_collision_fixture", Context.MODE_PRIVATE)
		val key = AppSettings.KEY_AUTO_UPDATE_EXTENSIONS
		val captured = AtomicReference<Throwable?>()
		val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, changed ->
			if (changed == key) captured.set(runCatching { store.getBoolean(key, false) }.exceptionOrNull())
		}
		try {
			prefs.edit().remove(key).putString("unrelated", "keep").commit()
			prefs.registerOnSharedPreferenceChangeListener(listener)
			// Negative control: the old importer stored the incoming Integer unchanged.
			instrumentation.runOnMainSync { prefs.edit().putInt(key, 2).commit() }
			assertTrue(captured.get() is ClassCastException)
			prefs.unregisterOnSharedPreferenceChangeListener(listener)
			for (invalid in listOf(0, 1, 2, 1L, 1f, "true", setOf("true"))) {
				assertTrue(prefs.edit().apply { putAll(mapOf(key to invalid)) }.commit())
				assertTrue(RestoredPreferencePolicy.repairAutoUpdateExtensions(prefs))
				assertEquals(false, prefs.all[key])
				assertTrue(RestoredPreferencePolicy.repairAutoUpdateExtensions(prefs))
				assertEquals("keep", prefs.getString("unrelated", null))
			}
			for (value in listOf(true, false)) {
				prefs.edit().putBoolean(key, value).commit()
				assertTrue(RestoredPreferencePolicy.repairAutoUpdateExtensions(prefs))
				assertEquals(value, prefs.all[key])
			}
			prefs.edit().remove(key).commit()
			assertTrue(RestoredPreferencePolicy.repairAutoUpdateExtensions(prefs))
			assertFalse(prefs.contains(key))
		} finally {
			prefs.unregisterOnSharedPreferenceChangeListener(listener)
			prefs.edit().remove(key).remove("unrelated").commit()
		}
	}

	@Test
	fun externalWireRestoreRejectsCollisionAndPreservesNormalPrivateAndDynamicSettings() = runTest {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val context = instrumentation.targetContext
		val isolated = IsolatedPreferencesContext(context)
		val settings = AppSettings(isolated)
		val registry = ExtensionStoreRegistry(isolated, settings)
		val backupManager = MihonBackupManager(
			isolated, database, settings, mihonExtensionManager, mihonExtensionLoader, registry, favouriteContentTypeStore,
		)
		val prefs = isolated.defaultPreferences
		val key = AppSettings.KEY_AUTO_UPDATE_EXTENSIONS
		val full = AppSettings.KEY_READER_FULLSCREEN
		val screen = AppSettings.KEY_READER_SCREEN_ON
		val volume = AppSettings.KEY_READER_VOLUME_BUTTONS
		val protectedKey = AppSettings.KEY_ONBOARDING_INSTALL_ID
		val foreignKeys = setOf("fullscreen", "pref_keep_screen_on_key", "reader_volume_keys", "automatic_ext_updates", "fixture_unknown")
		val sourceId = 93286123L
		val sourcePrefs = isolated.getSharedPreferences(SourceSettings.getStorageName("MIHON_$sourceId"), Context.MODE_PRIVATE)
		val dynamicKey = "fixture_extension_setting"
		val repo = "https://fixture.example/index.min.json"
		val readError = AtomicReference<Throwable?>()
		val callbackCount = AtomicInteger()
		val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, changed ->
			if (changed == key || changed == full) {
				callbackCount.incrementAndGet()
				runCatching { store.getBoolean(key, false) }.exceptionOrNull()?.let { readError.set(it) }
			}
		}
		val file = File.createTempFile("restore_preference_collision", ".tachibk", context.cacheDir)
		try {
			val fixture = MihonBackup(
				backupManga = listOf(MihonBackupManga(source = sourceId, url = "https://fixture.example/manga/1", title = "Preference fixture", favorite = true, categories = listOf(1))),
				backupCategories = listOf(MihonBackupCategory(name = "Preference fixture", id = 1, order = 0)),
				backupPreferences = listOf(
					MihonBackupPreference(key, MihonIntPreferenceValue(2)),
					MihonBackupPreference("fullscreen", MihonBooleanPreferenceValue(false)),
					MihonBackupPreference("pref_keep_screen_on_key", MihonBooleanPreferenceValue(false)),
					MihonBackupPreference("reader_volume_keys", MihonBooleanPreferenceValue(true)),
					MihonBackupPreference(protectedKey, MihonStringPreferenceValue("foreign-install-id")),
					MihonBackupPreference("automatic_ext_updates", MihonBooleanPreferenceValue(true)),
					MihonBackupPreference("fixture_unknown", MihonStringPreferenceValue("foreign")),
				),
				backupSourcePreferences = listOf(MihonBackupSourcePreferences("source_$sourceId", listOf(MihonBackupPreference(dynamicKey, MihonStringPreferenceValue("portable"))))),
				backupExtensionRepo = listOf(MihonBackupExtensionRepo(repo, "Fixture repository")),
			)
			GZIPOutputStream(file.outputStream()).use { it.write(ProtoBuf.encodeToByteArray(MihonBackup.serializer(), fixture)) }
			val uri = Uri.fromFile(file)
			val mangaId = mihonMangaId("MIHON_$sourceId", "https://fixture.example/manga/1")
			for (target in listOf(MihonRestoreTarget.PRIVATE, MihonRestoreTarget.NORMAL)) {
				database.clearAllTables()
				sourcePrefs.edit().putString(dynamicKey, "local").commit()
				prefs.edit().apply {
					foreignKeys.forEach { remove(it) }
					putBoolean(key, true).putBoolean(full, true).putBoolean(screen, true).putBoolean(volume, false)
					putString(protectedKey, "local-install-id")
				}.commit()
				instrumentation.waitForIdleSync()
				callbackCount.set(0)
				readError.set(null)
				prefs.registerOnSharedPreferenceChangeListener(listener)
				try {
					val report = backupManager.restoreBackup(uri, target = target)
					instrumentation.waitForIdleSync()
					assertNull(readError.get())
					assertEquals(true, prefs.all[key])
					assertEquals("local-install-id", prefs.getString(protectedKey, null))
					assertTrue(foreignKeys.none { prefs.contains(it) })
					assertEquals(1, report.restoredMangaCount)
					if (target == MihonRestoreTarget.NORMAL) {
						assertTrue(callbackCount.get() > 0)
						assertEquals(false, prefs.all[full])
						assertEquals(false, prefs.all[screen])
						assertEquals(true, prefs.all[volume])
						assertEquals("portable", sourcePrefs.getString(dynamicKey, null))
						assertTrue(registry.state.stores.any { it.indexUrl == repo })
						assertEquals(3, report.restoredSettingsCount)
						assertEquals(4, report.skippedSettingsCount)
						assertEquals(0, report.skippedSourcePreferenceGroups)
						assertEquals(0, report.skippedExtensionRepos)
						assertTrue(database.getFavouritesDao().findCategoriesIds(mangaId).isNotEmpty())
						assertTrue(database.getPrivateFavouritesDao().findCategoriesIds(mangaId).isEmpty())
					} else {
						assertEquals(0, callbackCount.get())
						assertEquals(true, prefs.all[full])
						assertEquals(true, prefs.all[screen])
						assertEquals(false, prefs.all[volume])
						assertEquals("local", sourcePrefs.getString(dynamicKey, null))
						assertFalse(settings.isExtensionStoreMigrationComplete)
						assertTrue(registry.state.stores.isEmpty())
						assertEquals(0, report.restoredSettingsCount)
						assertEquals(7, report.skippedSettingsCount)
						assertEquals(1, report.skippedSourcePreferenceGroups)
						assertEquals(1, report.skippedExtensionRepos)
						val details = report.formatDetails(context)
						assertTrue(details.contains(context.getString(R.string.restore_report_app_settings, 0, 7)))
						assertTrue(details.contains(context.getString(R.string.restore_report_skipped_global_settings, 1, 1)))
						assertFalse(details.contains(repo) || details.contains(dynamicKey) || details.contains("Fixture repository"))
						assertTrue(database.getPrivateFavouritesDao().findCategoriesIds(mangaId).isNotEmpty())
						assertTrue(database.getFavouritesDao().findCategoriesIds(mangaId).isEmpty())
					}
				} finally {
					prefs.unregisterOnSharedPreferenceChangeListener(listener)
				}
			}
			prefs.edit().putBoolean(full, true).commit()
			val report = backupManager.restoreBackup(uri, MihonBackupManager.Options(libraryEntries = false, appSettings = false, sourceSettings = false, extensionRepoSettings = false))
			assertEquals(true, prefs.all[full])
			assertEquals(0, report.restoredSettingsCount)
			assertEquals(0, report.skippedSettingsCount)
			val state = RestoreWriteState()
			val before = prefs.all
			val skipped = backupManager.restoreBackup(uri, MihonBackupManager.Options(libraryEntries = false),
				MihonRestoreTarget.PRIVATE, state)
			assertNull(state.interruptionMessageRes)
			assertEquals(before, prefs.all)
			assertEquals(0, skipped.restoredMangaCount)
			assertEquals(7, skipped.skippedSettingsCount)
			assertEquals(1, skipped.skippedSourcePreferenceGroups)
			assertEquals(1, skipped.skippedExtensionRepos)
		} finally {
			prefs.unregisterOnSharedPreferenceChangeListener(listener)
			isolated.close()
			file.delete()
		}
	}

	@Test
	fun explicitPrivateMihonRestoreKeepsNonSequentialFlagsOutOfNormal() = runTest {
		val source = 910740000000043L
		val url = "/fixture/non-sequential"
		val id = mihonMangaId("MIHON_$source", url)
		val item = MihonBackupManga(
			source = source, url = url, title = "Reading flags", favorite = false,
			chapters = listOf(
				MihonBackupChapter(url = "/1", name = "First", read = true),
				MihonBackupChapter(url = "/2", name = "Second", read = false),
				MihonBackupChapter(url = "/3", name = "Third", read = true),
			),
			history = listOf(MihonBackupHistory(url = "/3", lastRead = 2000L, readDuration = 500L)),
		)
		val uri = writeReportingFixture(MihonBackup(backupManga = listOf(item)))
		val prefs = PreferenceManager.getDefaultSharedPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
		val keys = FavouriteSpace.entries.map { chapterReadKey(id, it) }
		val before = prefs.all.filterKeys { it in keys }
		try {
			appSettings.setChapterReadOverrides(id, mapOf(71L to true))
			appSettings.setChapterReadOverrides(id, emptyMap(), FavouriteSpace.PRIVATE)
			val options = MihonBackupManager.Options(appSettings = false, sourceSettings = false, extensionRepoSettings = false)
			mihonBackupManagerProvider.get().restoreBackup(uri, options, MihonRestoreTarget.PRIVATE)
			assertEquals(mapOf(71L to true), appSettings.getChapterReadOverrides(id))
			assertMihonFlags(id, listOf(true, false, true), FavouriteSpace.PRIVATE)
			val second = database.getChaptersDao().findAll(id).single { it.url == "/2" }
			assertEquals(false, appSettings.getChapterReadOverrides(id, FavouriteSpace.PRIVATE)[second.chapterId])
		} finally {
			File(checkNotNull(uri.path)).delete()
			check(prefs.edit().apply { keys.forEach { remove(it) }; putAll(before) }.commit())
			assertEquals(before, prefs.all.filterKeys { it in keys })
		}
	}

	@Test
	fun normalSettingsZipAndDriveApplyOnlyNormalChapterFlags() = runTest {
		val prefs = PreferenceManager.getDefaultSharedPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
		val id = -985031L
		val normal = "chapter_read_overrides_$id"
		val privateKey = chapterReadKey(id, FavouriteSpace.PRIVATE)
		val keys = setOf(normal, privateKey)
		val previous = prefs.all.filterKeys { it in keys }
		try {
			appSettings.setChapterReadOverrides(id, mapOf(17L to true))
			appSettings.setChapterReadOverrides(id, mapOf(17L to false), FavouriteSpace.PRIVATE)
			val backup = ByteArrayOutputStream()
			ZipOutputStream(backup).use { repository.createBackup(it, null) }
			ZipInputStream(backup.toByteArray().inputStream()).use { input ->
				while (checkNotNull(input.nextEntry).name != BackupSection.SETTINGS.entryName) input.closeEntry()
				val exported = input.readBytes().decodeToString()
				assertTrue("\"$normal\"" in exported)
				assertFalse(privateKey in exported)
			}
			val incoming = ByteArrayOutputStream()
			ZipOutputStream(incoming).use { output ->
				output.putNextEntry(ZipEntry(BackupSection.SETTINGS.entryName))
				output.write("""{"$normal":{"_t":"string_set","v":["18:0"]},"$privateKey":{"_t":"string_set","v":["19:1"]}}""".encodeToByteArray())
				output.closeEntry()
			}
			ZipInputStream(incoming.toByteArray().inputStream()).use { input ->
				assertTrue(repository.restoreBackup(input, setOf(BackupSection.SETTINGS), null).isAllSuccess)
			}
			assertEquals(mapOf(18L to false), appSettings.getChapterReadOverrides(id))
			assertEquals(mapOf(17L to false), appSettings.getChapterReadOverrides(id, FavouriteSpace.PRIVATE))
			val remote = mapOf(normal to setOf("20:1"), privateKey to setOf("21:1"))
			appSettings.upsertAll(remote.portableSettings())
			assertEquals(mapOf(20L to true), appSettings.getChapterReadOverrides(id))
			assertEquals(mapOf(17L to false), appSettings.getChapterReadOverrides(id, FavouriteSpace.PRIVATE))
		} finally {
			check(prefs.edit().apply { keys.forEach { remove(it) }; putAll(previous) }.commit())
			assertEquals(previous, prefs.all.filterKeys { it in keys })
		}
	}

	@Test
	fun nativeZipAndSharedSyncBoundaryCannotReintroduceIntegerCollision() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val settings = AppSettings(context)
		val key = AppSettings.KEY_AUTO_UPDATE_EXTENSIONS
		val other = AppSettings.KEY_READER_FULLSCREEN
		val previous = prefs.all.filterKeys { it == key || it == other }
		try {
			prefs.edit().putBoolean(key, true).putBoolean(other, true).commit()
			val backup = ByteArrayOutputStream()
			ZipOutputStream(backup).use { output ->
				output.putNextEntry(ZipEntry(BackupSection.SETTINGS.entryName))
				output.write("""{"$key":{"_t":"int","v":2},"$other":{"_t":"bool","v":false}}""".toByteArray())
				output.closeEntry()
			}
			ZipInputStream(backup.toByteArray().inputStream()).use { input ->
				assertTrue(repository.restoreBackup(input, setOf(BackupSection.SETTINGS), null).isAllSuccess)
			}
			assertTrue(settings.isAutoUpdateExtensionsEnabled)
			assertFalse(settings.isReaderFullscreenEnabled)
			settings.upsertAll(mapOf(key to 2, other to true))
			assertTrue(settings.isAutoUpdateExtensionsEnabled)
			assertTrue(settings.isReaderFullscreenEnabled)
			settings.upsertAll(mapOf(key to false))
			assertFalse(settings.isAutoUpdateExtensionsEnabled)
		} finally {
			prefs.edit().apply { remove(key); remove(other); putAll(previous) }.commit()
		}
	}

	@Test
	fun legacyZipAndWinningDriveConfigCannotReplacePrivateDiscordChoices() = runTest {
		val prefs = PreferenceManager.getDefaultSharedPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
		val key = AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR
		val rpc = AppSettings.KEY_DISCORD_RPC
		val provider = AppSettings.KEY_DISCORD_PROVIDER
		val activity = AppSettings.KEY_DISCORD_ACTIVITY
		val details = AppSettings.KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS
		val keys = setOf(key, rpc, provider, activity, details)
		val previous = prefs.all.filterKeys { it in keys }
		val zipJson = Json { classDiscriminator = "_t" }
		try {
			for ((local, incoming) in listOf(
				"EMPTY" to BackupPrimitive.StringValue("GENERIC"),
				"GENERIC" to BackupPrimitive.StringValue("EMPTY"),
				null to BackupPrimitive.StringValue("EMPTY"),
				"EMPTY" to BackupPrimitive.IntValue(7),
			)) {
				val old = mapOf<String, BackupPrimitive>(
					details to BackupPrimitive.BoolValue(true),
					key to incoming, rpc to BackupPrimitive.BoolValue(true),
					provider to BackupPrimitive.StringValue("org.example.chat"),
					activity to BackupPrimitive.StringValue("LISTENING"),
				)
				fun seed() {
					check(prefs.edit().putString(key, local).putBoolean(rpc, false).putBoolean(details, false)
						.putString(provider, "com.discord").putString(activity, "WATCHING").commit())
				}
				fun verify() {
					assertEquals(local, prefs.all[key])
					assertEquals(false, prefs.all[details])
					assertFalse(appSettings.isDiscordRpcEnabled)
					assertEquals("com.discord", appSettings.confirmedDiscordProvider)
					assertEquals(DiscordActivity.LISTENING, appSettings.discordPresenceOptions().activity)
				}
				seed()
				val zip = ByteArrayOutputStream()
				ZipOutputStream(zip).use {
					it.putNextEntry(ZipEntry(BackupSection.SETTINGS.entryName))
					it.write(zipJson.encodeToString(old).encodeToByteArray())
				}
				ZipInputStream(zip.toByteArray().inputStream()).use {
					assertTrue(repository.restoreBackup(it, setOf(BackupSection.SETTINGS), null).isAllSuccess)
				}
				verify()
				seed()
				val remote = SyncSnapshot(config = SyncConfig(revision = 9, settings = old))
				drive.applyToDatabase(remote, remoteConfigWon = true, enabled = setOf(SyncContent.SETTINGS))
				verify()
			}
		} finally {
			check(prefs.edit().apply { keys.forEach { remove(it) }; putAll(previous) }.commit())
		}
	}

	@Test
	fun discordAppearanceDefaultsAndSettingsBackupRoundTrip() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val keys = setOf(AppSettings.KEY_DISCORD_ACTIVITY, AppSettings.KEY_DISCORD_ACTIVITY_NAME, AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR,
			AppSettings.KEY_DISCORD_MEMBER_DISPLAY, AppSettings.KEY_DISCORD_PROVIDER, AppSettings.KEY_DISCORD_RPC)
		val previous = prefs.all.filterKeys { it in keys }
		val oldProvider = context.getSharedPreferences("discord_provider", android.content.Context.MODE_PRIVATE)
		val previousProvider = oldProvider.getString("package", null)
		try {
			oldProvider.edit().putString("package", "org.example.chat").commit()
			prefs.edit().remove(AppSettings.KEY_DISCORD_PROVIDER)
				.putString(AppSettings.KEY_DISCORD_ACTIVITY_NAME, "{title} · {source}").commit()
			val settings = AppSettings(context)
			assertFalse(prefs.contains(AppSettings.KEY_DISCORD_ACTIVITY_NAME))
			assertEquals("org.example.chat", settings.discordProviderPackage)
			prefs.edit().apply { keys.forEach { remove(it) } }.commit()
			val defaults = settings.discordPresenceOptions()
			assertEquals(DiscordActivity.WATCHING, defaults.activity)
			assertEquals(DiscordMemberDisplay.TITLE, defaults.memberDisplay)

			settings.discordProviderPackage = "org.example.chat"
			prefs.edit()
				.putBoolean(AppSettings.KEY_DISCORD_RPC, false)
				.putString(AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR, "EMPTY")
				.putString(AppSettings.KEY_DISCORD_ACTIVITY, DiscordActivity.LISTENING.name)
				.putString(AppSettings.KEY_DISCORD_ACTIVITY_NAME, "{title} · {source}")
				.putString(AppSettings.KEY_DISCORD_MEMBER_DISPLAY, DiscordMemberDisplay.CHAPTER.name)
				.commit()
			val backup = ByteArrayOutputStream()
			ZipOutputStream(backup).use { repository.createBackup(it, null) }
			ZipInputStream(backup.toByteArray().inputStream()).use { input ->
				while (checkNotNull(input.nextEntry).name != BackupSection.SETTINGS.entryName) input.closeEntry()
				val exported = input.readBytes().toString(Charsets.UTF_8)
				assertFalse(exported.contains("\"${AppSettings.KEY_DISCORD_RPC}\""))
				assertFalse(exported.contains(AppSettings.KEY_DISCORD_PROVIDER))
				assertFalse(exported.contains(AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR))
			}
			oldProvider.edit().remove("package").commit()
			prefs.edit().apply { keys.forEach { remove(it) } }.commit()
			assertEquals(defaults, settings.discordPresenceOptions())
			ZipInputStream(backup.toByteArray().inputStream()).use { input ->
				assertTrue(repository.restoreBackup(input, setOf(BackupSection.SETTINGS), null).isAllSuccess)
			}
			assertEquals(
				defaults.copy(activity = DiscordActivity.LISTENING,
					memberDisplay = DiscordMemberDisplay.CHAPTER),
				settings.discordPresenceOptions(),
			)
			assertNull(settings.discordProviderPackage)
			assertFalse(prefs.contains(AppSettings.KEY_DISCORD_ACTIVITY_NAME))
			assertFalse(settings.isDiscordRpcEnabled)
			assertNull(settings.confirmedDiscordProvider)
			val legacy = ByteArrayOutputStream()
			ZipOutputStream(legacy).use { output ->
				output.putNextEntry(ZipEntry(BackupSection.SETTINGS.entryName))
				output.write("""{"discord_rpc":{"_t":"bool","v":true},"discord_provider_package":{"_t":"string","v":"org.example.chat"}}""".toByteArray())
			}
			ZipInputStream(legacy.toByteArray().inputStream()).use { input ->
				assertTrue(repository.restoreBackup(input, setOf(BackupSection.SETTINGS), null).isAllSuccess)
			}
			assertFalse(settings.isDiscordRpcEnabled)
			assertNull(settings.confirmedDiscordProvider)
			settings.discordProviderPackage = "org.example.chat"
			assertEquals("org.example.chat", settings.confirmedDiscordProvider)
			oldProvider.edit().remove("package").commit()
			assertEquals("", settings.confirmedDiscordProvider)
		} finally {
			oldProvider.edit().putString("package", previousProvider).commit()
			prefs.edit().apply { keys.forEach { remove(it) }; putAll(previous) }.commit()
		}
	}

	@Test
	fun legacyDiscordTokenIsPurgedAndCannotBeExportedOrRestored() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val credentials = context.getSharedPreferences(
			"miyorare_discord_credentials",
			android.content.Context.MODE_PRIVATE,
		)
		val key = AppSettings.KEY_DISCORD_TOKEN
		val legacyToken = "fixture-device-only-token"
		val staleToken = "fixture-legacy-backup-token"
		val previousSkipNsfw = prefs.all[AppSettings.KEY_DISCORD_RPC_SKIP_NSFW] as? Boolean
		try {
			// Simulate an older build: credential in both the dedicated file
			// and the legacy default preferences.
			credentials.edit().putString(key, legacyToken).commit()
			prefs.edit().putString(key, legacyToken).commit()
			val upgraded = AppSettings(context)
			assertFalse(prefs.contains(key))
			assertTrue(credentials.all.isEmpty())

			// Even a stale copy reappearing in general settings (old backup,
			// manual edit) must be filtered by the exporter.
			prefs.edit().putString(key, staleToken).commit()
			val backup = ByteArrayOutputStream()
			ZipOutputStream(backup).use { repository.createBackup(it, null) }
			ZipInputStream(backup.toByteArray().inputStream()).use { input ->
				var entry = input.nextEntry
				while (entry != null && entry.name != BackupSection.SETTINGS.entryName) {
					entry = input.nextEntry
				}
				assertTrue(entry != null)
				val exportedSettings = input.readBytes().toString(Charsets.UTF_8)
				assertFalse(exportedSettings.contains(key))
				assertFalse(exportedSettings.contains(legacyToken))
				assertFalse(exportedSettings.contains(staleToken))
			}

			// Restoring an old backup must not bring the credential back, while
			// ordinary presence settings still restore.
			prefs.edit().remove(key).putBoolean(AppSettings.KEY_DISCORD_RPC_SKIP_NSFW, false).commit()
			val oldBackup = ByteArrayOutputStream()
			ZipOutputStream(oldBackup).use { output ->
				output.putNextEntry(ZipEntry(BackupSection.SETTINGS.entryName))
				output.write(
					"""{"$key":{"_t":"string","v":"$staleToken"},"discord_activity_name":{"_t":"string","v":"{title} {source}"},"${AppSettings.KEY_DISCORD_RPC_SKIP_NSFW}":{"_t":"bool","v":true}}"""
						.toByteArray(),
				)
				output.closeEntry()
			}
			ZipInputStream(oldBackup.toByteArray().inputStream()).use { input ->
				assertTrue(repository.restoreBackup(input, setOf(BackupSection.SETTINGS), null).isAllSuccess)
			}
			assertTrue(upgraded.isDiscordRpcSkipNsfw)
			assertFalse(prefs.contains(AppSettings.KEY_DISCORD_ACTIVITY_NAME))
			assertFalse(prefs.contains(key))
			assertTrue(credentials.all.isEmpty())
		} finally {
			credentials.edit().clear().commit()
			val editor = prefs.edit()
			editor.remove(key)
			if (previousSkipNsfw == null) editor.remove(AppSettings.KEY_DISCORD_RPC_SKIP_NSFW)
			else editor.putBoolean(AppSettings.KEY_DISCORD_RPC_SKIP_NSFW, previousSkipNsfw)
			editor.apply()
		}
	}

	@Test
	fun databaseFailuresCannotBypassDiscordSanitization() {
		val app = InstrumentationRegistry.getInstrumentation().targetContext
		for (failure in listOf(
			android.database.sqlite.SQLiteDatabaseCorruptException("Corrupt database"),
			java.io.IOException("Destination occupied"),
			IllegalStateException("Migration failed"),
		)) {
			IsolatedPreferencesContext(app).use { context ->
				val prefs = context.defaultPreferences
				val choice = context.getSharedPreferences("discord_provider", Context.MODE_PRIVATE)
				check(choice.edit().putString("package", "org.example.chat").commit())
				val backup = File(context.fileFor(choice).path + ".bak")
				context.fileFor(choice).copyTo(backup)
				check(prefs.edit().putBoolean(AppSettings.KEY_DISCORD_RPC, true)
					.putString(AppSettings.KEY_DISCORD_PROVIDER, "org.example.chat").commit())
				val agent = object : GuardedAutoBackupAgent() {
					init { attachBaseContext(context) }
					override fun finishRestore() {
						assertFalse(prefs.contains(AppSettings.KEY_DISCORD_RPC))
						assertFalse(prefs.contains(AppSettings.KEY_DISCORD_PROVIDER))
						assertTrue(choice.all.isEmpty())
						assertFalse(backup.exists())
						throw failure
					}
				}
				assertTrue(runCatching { agent.onRestoreFinished() }.exceptionOrNull() === failure)
				val restored = AppSettings(context)
				assertFalse(restored.isDiscordRpcEnabled)
				assertNull(restored.discordProviderPackage)
				assertNull(restored.confirmedDiscordProvider)
			}
		}
	}

	@Test
	fun blockedDiscordCleanupMasksStaleConsentAndRecoveryRequiresExplicitOptIn() {
		val app = InstrumentationRegistry.getInstrumentation().targetContext
		IsolatedPreferencesContext(app).use { context ->
			val prefs = context.defaultPreferences
			check(prefs.edit().putBoolean(AppSettings.KEY_DISCORD_RPC, true).commit())
			val marker = DiscordRestore.pending(context)
			DiscordRestore.begin(marker)
			val failed = object : ContextWrapper(context) {
				var failOnce = true
				override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
					val store = super.getSharedPreferences(name, mode)
					if (store === prefs && failOnce) {
						failOnce = false
						error("Preferences unavailable during cleanup")
					}
					return store
				}
			}
			val blocked = AppSettings(failed)
			assertTrue(marker.exists())
			assertTrue(prefs.getBoolean(AppSettings.KEY_DISCORD_RPC, false))
			assertTrue(blocked.discordRestorePending)
			assertFalse(blocked.isDiscordRpcEnabled)
			val recovered = AppSettings(context)
			assertFalse(marker.exists())
			assertFalse(recovered.discordRestorePending)
			assertFalse(prefs.contains(AppSettings.KEY_DISCORD_RPC))
			assertFalse(recovered.isDiscordRpcEnabled)
			check(prefs.edit().putBoolean(AppSettings.KEY_DISCORD_RPC, true).commit())
			assertTrue(recovered.isDiscordRpcEnabled)
		}
	}

	@Test
	fun interruptedRestoreRetriesCleanupBeforeLegacyRecipientMigration() {
		val app = InstrumentationRegistry.getInstrumentation().targetContext
		IsolatedPreferencesContext(app).use { context ->
			val prefs = context.defaultPreferences
			val choice = context.getSharedPreferences("discord_provider", Context.MODE_PRIVATE)
			check(choice.edit().putString("package", "org.example.chat").commit())
			check(prefs.edit().putBoolean(AppSettings.KEY_DISCORD_RPC, true).commit())
			val marker = DiscordRestore.pending(context)
			DiscordRestore.begin(marker)
			val restored = AppSettings(context)
			assertFalse(restored.isDiscordRpcEnabled)
			assertNull(restored.confirmedDiscordProvider)
			assertFalse(marker.exists())
			assertFalse(prefs.contains(AppSettings.KEY_DISCORD_PROVIDER))
			assertTrue(choice.all.isEmpty())
		}
	}

	@Test
	fun androidRestoreDropsDiscordConsentAndLegacyTokenButAnUpdateKeepsConsent() {
		val app = InstrumentationRegistry.getInstrumentation().targetContext
		assertEquals(GuardedAutoBackupAgent::class.java.name, app.applicationInfo.backupAgentName)
		IsolatedPreferencesContext(app).use { context ->
			val prefs = context.defaultPreferences
			val choice = context.getSharedPreferences("discord_provider", android.content.Context.MODE_PRIVATE)
			val agent = object : GuardedAutoBackupAgent() {
				init { attachBaseContext(context) }
			}
			AppSettings(context).discordProviderPackage = "org.example.chat"
			assertTrue(prefs.edit().putBoolean(AppSettings.KEY_DISCORD_RPC, true).commit())
			val updated = AppSettings(context)
			assertTrue(updated.isDiscordRpcEnabled)
			assertEquals("org.example.chat", updated.confirmedDiscordProvider)
			for (legacy in listOf(true, false)) {
				assertTrue(prefs.edit().putString(AppSettings.KEY_DISCORD_TOKEN, "fixture-restored-token")
					.putString(AppSettings.KEY_DISCORD_ACTIVITY_NAME, "{source}")
					.putBoolean(AppSettings.KEY_DISCORD_RPC_SKIP_NSFW, true)
					.putBoolean(AppSettings.KEY_DISCORD_RPC, true)
					.putString(AppSettings.KEY_DISCORD_PROVIDER, "org.example.chat").commit())
				if (legacy) assertTrue(choice.edit().putString("package", "org.example.chat").commit())
				agent.onRestoreFinished()
				assertFalse(prefs.contains(AppSettings.KEY_DISCORD_TOKEN))
				assertFalse(prefs.contains(AppSettings.KEY_DISCORD_ACTIVITY_NAME))
				assertTrue(choice.all.isEmpty())
				val restored = AppSettings(context)
				assertFalse(restored.isDiscordRpcEnabled)
				assertNull(restored.confirmedDiscordProvider)
				assertTrue(restored.isDiscordRpcSkipNsfw)
			}
		}
	}

	@Test
	fun normalBackupExcludesNestedPrivateHintsEvenWithAnOldNormalRow() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val normalKey = AppSettings.KEY_LOCAL_STORAGE
		val privateKey = DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT
		val oldNormal = prefs.getString(normalKey, null)
		val oldPrivate = prefs.getString(privateKey, null)
		val root = File(context.cacheDir, "backup-roots-${System.nanoTime()}").canonicalFile
		val nested = File(root, "dedicated")
		val allowed = File(root, "downloads/control")
		val restricted = File(nested, "downloads/restricted")
		try {
			check(allowed.mkdirs() && restricted.mkdirs())
			check(prefs.edit().putString(normalKey, root.path).putString(privateKey, nested.path).commit())
			val categoryId = database.getFavouriteCategoriesDao().insert(category("Normal", 1))
			val owners = database.getFavouriteDownloadIndexDao()
			for ((id, path) in listOf(12401L to allowed, 12402L to restricted)) {
				database.getMangaDao().upsert(manga(id, "Book $id", "/manga/$id"), emptyList())
				database.getFavouritesDao().upsert(FavouriteEntity(
					mangaId = id, categoryId = categoryId, sortKey = 1, isPinned = false, createdAt = 1L, deletedAt = 0L,
				))
				owners.upsert(FavouriteDownloadIndexEntity(id, FavouriteSpace.NORMAL.dbValue, path.path))
			}
			val sections = setOf(BackupSection.CATEGORIES, BackupSection.FAVOURITES)
			val bytes = ByteArrayOutputStream()
			ZipOutputStream(bytes).use { repository.createBackup(it, null, sections) }
			val hints = ZipInputStream(bytes.toByteArray().inputStream()).use { input ->
				while (checkNotNull(input.nextEntry).name != LocalBackupRepository.DOWNLOAD_PATHS_ENTRY) input.closeEntry()
				input.readBytes().toString(Charsets.UTF_8)
			}
			assertTrue(hints.contains("control"))
			assertFalse(hints.contains("dedicated"))
			assertFalse(hints.contains("restricted"))
			assertEquals(restricted.path, owners.findEntry(FavouriteSpace.NORMAL.dbValue, 12402L)?.path)
			// Simulate an older archive carrying a Normal hint into a now-Private subtree.
			owners.delete(FavouriteSpace.NORMAL.dbValue, 12402L)
			val legacy = ByteArrayOutputStream()
			ZipOutputStream(legacy).use {
				it.putNextEntry(ZipEntry(LocalBackupRepository.DOWNLOAD_PATHS_ENTRY))
				it.write("""[{"manga_id":12402,"space":0,"relative_path":"dedicated/downloads/restricted"}]""".toByteArray())
			}
			ZipInputStream(legacy.toByteArray().inputStream()).use { repository.restoreBackup(it, sections, null) }
			assertNull(owners.findEntry(FavouriteSpace.NORMAL.dbValue, 12402L))
			assertTrue(restricted.isDirectory)
		} finally {
			prefs.edit().putString(normalKey, oldNormal).putString(privateKey, oldPrivate).commit()
			root.deleteRecursively()
		}
	}

	@Test
	fun nativeBackupRestoreKeepsExactCategoryMangaMembership() = runTest {
		val categoriesDao = database.getFavouriteCategoriesDao()
		val categoryA = categoriesDao.insert(category(title = "Category A", sortKey = 1))
		val categoryB = categoriesDao.insert(category(title = "Category B", sortKey = 2))

		val manga12345 = manga(id = 12_345L, title = "Manga 12345", url = "/manga/12345")
		val manga67890 = manga(id = 67_890L, title = "Manga 67890", url = "/manga/67890")
		database.getMangaDao().upsert(manga12345, emptyList())
		database.getMangaDao().upsert(manga67890, emptyList())

		database.getFavouritesDao().upsert(
			FavouriteEntity(
				mangaId = manga12345.id,
				categoryId = categoryA,
				sortKey = 10,
				isPinned = false,
				createdAt = 1_000L,
				deletedAt = 0L,
			),
		)
		database.getFavouritesDao().upsert(
			FavouriteEntity(
				mangaId = manga67890.id,
				categoryId = categoryB,
				sortKey = 20,
				isPinned = true,
				createdAt = 2_000L,
				deletedAt = 0L,
			),
		)

		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val file = File.createTempFile("local_backup_identity_", ".zip", context.cacheDir)
		try {
			ZipOutputStream(file.outputStream()).use { output ->
				repository.createBackup(output, progress = null)
			}

			database.clearAllTables()

			// Simulate a real restore target where the source backup's category id is already occupied
			// by an unrelated category/manga. Restore must remap the category id, never the manga id.
			val conflictingTargetCategory = category(title = "Existing target category", sortKey = 99)
				.copy(categoryId = categoryA.toInt())
			database.getFavouriteCategoriesDao().insert(conflictingTargetCategory)
			val unrelatedManga = manga(id = 99_999L, title = "Manga ABCDE", url = "/manga/abcde")
			database.getMangaDao().upsert(unrelatedManga, emptyList())
			database.getFavouritesDao().upsert(
				FavouriteEntity(
					mangaId = unrelatedManga.id,
					categoryId = categoryA,
					sortKey = 999,
					isPinned = false,
					createdAt = 999L,
					deletedAt = 0L,
				),
			)

			val result = ZipInputStream(file.inputStream()).use { input ->
				repository.restoreBackup(
					input = input,
					sections = setOf(BackupSection.CATEGORIES, BackupSection.FAVOURITES),
					progress = null,
				)
			}
			assertTrue("Native backup restore reported failures: ${result.failures}", result.isAllSuccess)

			val restoredCategories = database.getFavouriteCategoriesDao().findAll().associateBy { it.title }
			val restoredA = checkNotNull(restoredCategories["Category A"])
			val restoredB = checkNotNull(restoredCategories["Category B"])
			val unrelatedCategory = checkNotNull(restoredCategories["Existing target category"])

			val categoryAMangaIds = database.getFavouritesDao()
				.findAll(restoredA.categoryId.toLong())
				.mapTo(linkedSetOf()) { it.manga.id }
			val categoryBMangaIds = database.getFavouritesDao()
				.findAll(restoredB.categoryId.toLong())
				.mapTo(linkedSetOf()) { it.manga.id }
			val unrelatedMangaIds = database.getFavouritesDao()
				.findAll(unrelatedCategory.categoryId.toLong())
				.mapTo(linkedSetOf()) { it.manga.id }

			assertEquals(linkedSetOf(12_345L), categoryAMangaIds)
			assertEquals(linkedSetOf(67_890L), categoryBMangaIds)
			assertEquals(linkedSetOf(99_999L), unrelatedMangaIds)
		} finally {
			file.delete()
		}
	}


	@Test
	fun nativeBackupRestoreKeepsReaderOnlyProfileWithoutMetadataOverrides() = runTest {
		val manga = manga(id = 42_424L, title = "Reader Profile Only", url = "/manga/reader-profile")
		database.getMangaDao().upsert(manga, emptyList())
		val expected = MangaPrefsEntity(
			mangaId = manga.id,
			mode = 4,
			cfBrightness = 0.25f,
			cfContrast = -0.15f,
			cfInvert = true,
			cfGrayscale = true,
			cfBookEffect = true,
			titleOverride = null,
			coverUrlOverride = null,
			contentRatingOverride = null,
			authorOverride = null,
			artistOverride = null,
			descriptionOverride = null,
			mergeScanlators = false,
		)
		database.getPreferencesDao().upsert(expected)

		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val file = File.createTempFile("local_backup_reader_profile_", ".zip", context.cacheDir)
		try {
			ZipOutputStream(file.outputStream()).use { output ->
				repository.createBackup(output, progress = null)
			}
			database.clearAllTables()

			val result = ZipInputStream(file.inputStream()).use { input ->
				repository.restoreBackup(
					input = input,
					sections = setOf(BackupSection.MANGA_PREFS),
					progress = null,
				)
			}
			assertTrue("Reader profile restore reported failures: ${result.failures}", result.isAllSuccess)

			val restored = checkNotNull(database.getPreferencesDao().find(manga.id))
			assertEquals(expected.mode, restored.mode)
			assertEquals(expected.cfBrightness, restored.cfBrightness)
			assertEquals(expected.cfContrast, restored.cfContrast)
			assertEquals(expected.cfInvert, restored.cfInvert)
			assertEquals(expected.cfGrayscale, restored.cfGrayscale)
			assertEquals(expected.cfBookEffect, restored.cfBookEffect)
			assertEquals(null, restored.titleOverride)
			assertEquals(null, restored.coverUrlOverride)
			assertFalse(restored.mergeScanlators)
		} finally {
			file.delete()
		}
	}


	@Test
	fun unmarkedMixedZipRestoresOnlyTheChosenSpaceAndRemapsDuplicateNamesOnRetry() = runTest {
		val dao = database.getFavouriteCategoriesDao()
		val normal = dao.insert(category("Same", 7))
		val other = normal + 1
		val original = manga(401, "Local title", "/401")
		database.getMangaDao().upsert(original)
		database.getFavouritesDao().upsert(FavouriteEntity(original.id, normal, 0, false, 1, 0))
		val payload = PrivateFavouritesBackup(
			categories = listOf(normal, other).map { PrivateCategoryBackup(it.toInt(), 7, 1, "Same") },
			favourites = listOf(zipItem(401, normal), zipItem(402, other)),
		)
		val archive = mixedZip(zipJson.encodeToString(payload))
		val before = appSettings.getAllValues().filterKeys { it in zipSettings.keys }
		repeat(2) {
			val result = ZipInputStream(archive.inputStream()).use { repository.restorePrivateBackup(it, zipGrant()) }
			assertTrue(result.failures.toString(), result.isAllSuccess)
			assertEquals(before, appSettings.getAllValues().filterKeys { it in zipSettings.keys })
			assertFalse(privateSecurity.includePrivateInBackup)
			assertEquals(listOf(normal), database.getFavouritesDao().findCategoriesIds(401))
			assertEquals(original.title, database.getMangaDao().find(401)?.manga?.title)
			assertTrue(database.getFavouritesDao().findCategoriesIds(402).isEmpty())
			val first = database.getPrivateFavouritesDao().findCategoriesIds(401).single()
			val second = database.getPrivateFavouritesDao().findCategoriesIds(402).single()
			assertTrue(first != second && normal !in listOf(first, second))
			assertEquals(2, dao.findAllInSpace(FavouriteSpace.PRIVATE.dbValue).count { it.title == "Same" })
		}
	}

	@Test
	fun privateZipRejectsMissingBrokenAndCollidingPayloadsAndKeepsCommittedBatches() = runTest {
		val category = PrivateCategoryBackup(15, 1, 1, "Private")
		val valid = PrivateFavouritesBackup(categories = listOf(category), favourites = listOf(zipItem(11, 15)))
		suspend fun restore(payload: String?, diagnostics: LocalBackupRepository.RestoreDiagnostics) =
			ZipInputStream(mixedZip(payload, marked = true).inputStream()).use {
				repository.restorePrivateBackup(it, zipGrant(), diagnostics)
			}
		for (bad in listOf(null, "{", "{}", """{"favourites":[]}""",
			zipJson.encodeToString(valid.copy(categories = listOf(category, category.copy(title = "Other")))))) {
			val state = LocalBackupRepository.RestoreDiagnostics()
			assertFalse(restore(bad, state).isAllSuccess)
			assertTrue(database.getFavouriteCategoriesDao().findAllInSpace(1).isEmpty())
			if (bad == null) assertNull(state.writeState.interruptionMessageRes)
		}
		val local = manga(257, "Unrelated", "/elsewhere")
		database.getMangaDao().upsert(local)
		val twoBatches = valid.copy(favourites = (1L..257L).map { zipItem(it, 15) })
		val state = LocalBackupRepository.RestoreDiagnostics()
		val result = restore(zipJson.encodeToString(twoBatches), state)
		assertFalse(result.isAllSuccess)
		assertFalse(result.isAllFailed)
		assertEquals(R.string.restore_report_partial_committed, state.writeState.interruptionMessageRes)
		assertTrue(database.getPrivateFavouritesDao().findCategoriesIds(256).isNotEmpty())
		assertTrue(database.getPrivateFavouritesDao().findCategoriesIds(257).isEmpty())
		assertEquals(local.url, database.getMangaDao().find(257)?.manga?.url)
	}

	@Test
	fun privateRestoreProgressCountsCommittedBatchesAndUniqueTitles() = runTest {
		val payload = PrivateFavouritesBackup(
			sets = (1..3).map { CategorySetBackup("set-$it", "Set $it", it, it.toLong(), it.toLong(), 1) },
			categories = (1..257).map { PrivateCategoryBackup(it, 1, it, "Category $it") },
			favourites = (1L..257L).flatMap { id -> listOf(zipItem(id, 1), zipItem(id, 2)) },
		)
		val bytes = mixedZip(zipJson.encodeToString(payload), marked = true)
		val progress = mutableListOf<PrivateRestoreProgress>()
		val result = ZipInputStream(bytes.inputStream()).use {
			repository.restorePrivateBackup(it, zipGrant(), progress = { progress += it })
		}
		assertTrue(result.failures.toString(), result.isAllSuccess)
		fun counts(stage: PrivateRestoreStage) = progress.filter { it.stage == stage }.map { it.processed to it.total }
		assertEquals(PrivateRestoreStage.CHECKING_ACCESS, progress.first().stage)
		assertEquals(PrivateRestoreStage.READING_ARCHIVE, progress[1].stage)
		assertEquals(3 to 3, counts(PrivateRestoreStage.RESTORING_SETS).last())
		assertEquals(
			listOf(0 to null, 256 to null, 257 to null, 257 to 257),
			counts(PrivateRestoreStage.RESTORING_CATEGORIES),
		)
		assertEquals(
			listOf(0 to null, 128 to null, 256 to null, 257 to null, 257 to 257),
			counts(PrivateRestoreStage.RESTORING_TITLES),
		)
		assertEquals(0 to 0, counts(PrivateRestoreStage.RESTORING_GROUPS).single { it.second != null })
		assertEquals(257, database.getFavouriteCategoriesDao().findAllInSpace(1).size)
		assertTrue((1L..257L).all { database.getPrivateFavouritesDao().findCategoriesIds(it).size == 2 })
		assertTrue((1L..257L).all { database.getFavouritesDao().findCategoriesIds(it).isEmpty() })
	}

	@Test
	fun largeMixedZipRestoresEveryPrivateBatchWithAndWithoutMetadata() = runTest {
		val payload = PrivateFavouritesBackup(
			categories = listOf(PrivateCategoryBackup(15, 1, 1, "Private")),
			favourites = (1L..1025L).map { zipItem(it, 15) },
		)
		val before = appSettings.getAllValues().filterKeys { it in zipSettings.keys }
		for (marked in listOf(false, true)) {
			val archive = mixedZip(zipJson.encodeToString(payload), marked)
			val result = ZipInputStream(archive.inputStream()).use { repository.restorePrivateBackup(it, zipGrant()) }
			assertTrue(result.failures.toString(), result.isAllSuccess)
			assertEquals(before, appSettings.getAllValues().filterKeys { it in zipSettings.keys })
			for (id in listOf(1L, 256L, 257L, 512L, 768L, 1024L, 1025L)) {
				assertEquals(1, database.getPrivateFavouritesDao().findCategoriesIds(id).size)
				assertTrue(database.getFavouritesDao().findCategoriesIds(id).isEmpty())
			}
		}
	}

	@Test
	fun privateZipRejectsStaleAccessAndStopsBetweenBatchesOnRevocation() = runTest {
		val session = unlockZipSession()
		val payload = PrivateFavouritesBackup(
			categories = (1..257).map { PrivateCategoryBackup(it, 1, it, "Category $it") },
			favourites = listOf(zipItem(7, 1)),
		)
		val archive = mixedZip(zipJson.encodeToString(payload))
		suspend fun cancelled(grant: PrivateFavouritesSecurityStore.Change, state: LocalBackupRepository.RestoreDiagnostics) {
			val failure = runCatching {
				ZipInputStream(archive.inputStream()).use { repository.restorePrivateBackup(it, grant, state) }
			}.exceptionOrNull()
			assertTrue("Expected cancellation, got $failure", failure is CancellationException)
		}
		val before = LocalBackupRepository.RestoreDiagnostics()
		val stale = privateSecurity.Change(session.Access())
		session.lock()
		val locked = privateSecurity.Change(session.Access())
		session.unlock()
		cancelled(locked, before)
		cancelled(stale, before)
		val oldRevision = privateSecurity.Change(session.Access())
		privateSecurity.protection = PrivateFavouritesProtection.NONE
		cancelled(oldRevision, before)
		assertNull(before.writeState.interruptionMessageRes)
		assertTrue(database.getFavouriteCategoriesDao().findAllInSpace(1).isEmpty())
		val state = LocalBackupRepository.RestoreDiagnostics()
		val grant = privateSecurity.Change(session.Access()) {
			if (state.writeState.interruptionMessageRes == R.string.restore_report_partial_committed) {
				session.lock()
				session.unlock()
			}
			true
		}
		cancelled(grant, state)
		assertEquals(256, database.getFavouriteCategoriesDao().findAllInSpace(1).size)
		assertTrue(database.getPrivateFavouritesDao().findCategoriesIds(7).isEmpty())
		assertFalse(privateSecurity.includePrivateInBackup)
	}

	private val zipJson = Json { encodeDefaults = true; classDiscriminator = "_t" }
	private val zipSettings = mapOf<String, BackupPrimitive>(
		AppSettings.KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS to BackupPrimitive.BoolValue(true),
		AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR to BackupPrimitive.StringValue("EMPTY"),
		AppSettings.KEY_DISCORD_RPC to BackupPrimitive.BoolValue(true),
		AppSettings.KEY_DISCORD_PROVIDER to BackupPrimitive.StringValue("org.example.chat"),
		AppSettings.KEY_DOWNLOADS_FORMAT to BackupPrimitive.StringValue("fixture"),
	)

	private fun zipItem(id: Long, categoryId: Long) = PrivateFavouriteItemBackup(
		mangaId = id, categoryId = categoryId, createdAt = 1,
		manga = MangaBackup(id, "Archived", url = "/$id", publicUrl = "/$id", coverUrl = "", source = "MIHON_123"),
	)

	private fun mixedZip(payload: String?, marked: Boolean = false): ByteArray = ByteArrayOutputStream().also { buffer ->
		ZipOutputStream(buffer).use { out ->
			fun entry(name: String, text: String) {
				out.putNextEntry(ZipEntry(name))
				out.write(text.encodeToByteArray())
				out.closeEntry()
			}
			if (marked) entry(LocalBackupRepository.MIYORARE_METADATA_ENTRY, "1")
			entry(BackupSection.SETTINGS.entryName, zipJson.encodeToString(zipSettings))
			entry(BackupSection.SOURCE_SETTINGS.entryName, "invalid unselected section")
			if (payload != null) entry(LocalBackupRepository.PRIVATE_FAVOURITES_ENTRY, payload)
		}
	}.toByteArray()

	@Test
	fun nativeBackupRoundTripPreservesLargeLibraryHistoryChaptersBookmarksAndPrivatePolicy() = runTest {
		val categoriesDao = database.getFavouriteCategoriesDao()
		val normalCategoryId = categoriesDao.insert(category("Acceptance Normal", 1))
		val privateCategoryId = categoriesDao.insert(
			category("Acceptance Private", 2, FavouriteSpace.PRIVATE),
		)

		val primary = manga(id = 700_001L, title = "Acceptance Primary", url = "/manga/acceptance-primary")
		database.getMangaDao().upsert(primary, emptyList())
		val chapter = ChapterEntity(
			chapterId = 710_001L,
			mangaId = primary.id,
			title = "Chapter 1",
			number = 1f,
			volume = 1,
			url = "/chapter/1",
			scanlator = "Acceptance",
			uploadDate = 123_456L,
			branch = "main",
			source = primary.source,
			index = 0,
		)
		database.getChaptersDao().replaceAll(primary.id, listOf(chapter))
		database.getFavouritesDao().upsert(
			FavouriteEntity(
				mangaId = primary.id,
				categoryId = normalCategoryId,
				sortKey = 1,
				isPinned = true,
				createdAt = 10L,
				deletedAt = 0L,
			),
		)
		database.getHistoryDao().upsert(
			HistoryEntity(
				mangaId = primary.id,
				createdAt = 100L,
				updatedAt = 200L,
				chapterId = chapter.chapterId,
				page = 7,
				scroll = 0.5f,
				percent = 0.25f,
				deletedAt = 0L,
				chaptersCount = 1, space = 0,
			),
		)
		database.getBookmarksDao().upsert(
			listOf(
				BookmarkEntity(
					mangaId = primary.id,
					pageId = 720_001L,
					chapterId = chapter.chapterId,
					page = 7,
					scroll = 33,
					imageUrl = "https://fixture.example/page/7",
					createdAt = 300L,
					percent = 0.25f,
					note = "keep-me", space = 0,
				),
				BookmarkEntity(primary.id, 720_001L, chapter.chapterId, 9, 75, "private", 301, .5f, "private-marker", space = 1),
			),
		)

		// Cross the 256-row keyset window more than twice so this is a real multi-batch backup,
		// not merely a source-code assertion about pagination.
		repeat(600) { index ->
			val item = manga(
				id = 701_000L + index,
				title = "Scale $index",
				url = "/manga/scale-$index",
			)
			database.getMangaDao().upsert(item, emptyList())
			database.getFavouritesDao().insert(
				FavouriteEntity(
					mangaId = item.id,
					categoryId = normalCategoryId,
					sortKey = index + 10,
					isPinned = false,
					createdAt = 1_000L + index,
					deletedAt = 0L,
				),
			)
		}

		val privateManga = manga(
			id = 799_001L,
			title = "Acceptance Private Manga",
			url = "/manga/acceptance-private",
		)
		database.getMangaDao().upsert(privateManga, emptyList())
		database.getPrivateFavouritesDao().upsert(
			PrivateFavouriteEntity(
				mangaId = privateManga.id,
				categoryId = privateCategoryId,
				sortKey = 5,
				isPinned = false,
				createdAt = 500L,
				deletedAt = 0L,
			),
		)

		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val offFile = File.createTempFile("local_backup_private_off_", ".zip", context.cacheDir)
		val backupFile = File.createTempFile("local_backup_acceptance_", ".zip", context.cacheDir)
		try {
			privateSecurity.includePrivateInBackup = false
			ZipOutputStream(offFile.outputStream()).use { repository.createBackup(it, progress = null) }
			val offEntries = ZipInputStream(offFile.inputStream()).use { input ->
				buildSet {
					var entry = input.nextEntry
					while (entry != null) {
						add(entry.name)
						input.closeEntry()
						entry = input.nextEntry
					}
				}
			}
			assertFalse(
				"Private payload must not leak into a routine backup when opt-in is disabled",
				LocalBackupRepository.PRIVATE_FAVOURITES_ENTRY in offEntries,
			)

			privateSecurity.includePrivateInBackup = true
			ZipOutputStream(backupFile.outputStream()).use { repository.createBackup(it, progress = null) }
			val onEntries = ZipInputStream(backupFile.inputStream()).use { input ->
				buildSet {
					var entry = input.nextEntry
					while (entry != null) {
						add(entry.name)
						input.closeEntry()
						entry = input.nextEntry
					}
				}
			}
			assertTrue(LocalBackupRepository.PRIVATE_FAVOURITES_ENTRY in onEntries)

			database.clearAllTables()
			val sections = setOf(
				BackupSection.CATEGORIES,
				BackupSection.FAVOURITES,
				BackupSection.HISTORY,
				BackupSection.CHAPTERS,
				BackupSection.BOOKMARKS,
			)
			suspend fun restoreBoth() = ZipInputStream(backupFile.inputStream()).use { input ->
				repository.restoreBackup(input, sections, null)
			} + ZipInputStream(backupFile.inputStream()).use { input ->
				repository.restorePrivateBackup(input, zipGrant())
			}
			val restored = restoreBoth()
			assertTrue("Full native restore reported failures: ${restored.failures}", restored.isAllSuccess)

			val restoredNormal = checkNotNull(
				database.getFavouriteCategoriesDao().findAll().singleOrNull { it.title == "Acceptance Normal" },
			)
			assertEquals(
				601,
				database.getFavouritesDao().findAll(restoredNormal.categoryId.toLong()).size,
			)
			val restoredHistory = checkNotNull(database.getHistoryDao().find(primary.id, 0))
			assertEquals(chapter.chapterId, restoredHistory.chapterId)
			assertEquals(7, restoredHistory.page)
			assertEquals(0.25f, restoredHistory.percent)
			val restoredChapters = database.getChaptersDao().findAll(primary.id)
			assertEquals(1, restoredChapters.size)
			assertEquals(chapter.chapterId, restoredChapters.single().chapterId)
			val restoredBookmarks = database.getBookmarksDao().findAll(primary.id, 0)
			assertEquals(1, restoredBookmarks.size)
			assertEquals("keep-me", restoredBookmarks.single().note)
			assertTrue(database.getBookmarksDao().findAll(primary.id, 1).isEmpty())

			val restoredPrivateCategory = checkNotNull(
				database.getFavouriteCategoriesDao()
					.findAllInSpace(FavouriteSpace.PRIVATE.dbValue)
					.singleOrNull { it.title == "Acceptance Private" },
			)
			assertEquals(
				listOf(restoredPrivateCategory.categoryId.toLong()),
				database.getPrivateFavouritesDao().findCategoriesIds(privateManga.id),
			)
			assertTrue(database.getPrivateFavouritesDao().isPrivateOnly(privateManga.id))

			// Retry the same restore to prove idempotence: rows must not multiply.
			val retry = restoreBoth()
			assertTrue("Retry restore reported failures: ${retry.failures}", retry.isAllSuccess)
			assertEquals(
				1,
				database.getFavouriteCategoriesDao().findAll().count { it.title == "Acceptance Normal" },
			)
			assertEquals(
				1,
				database.getFavouriteCategoriesDao()
					.findAllInSpace(FavouriteSpace.PRIVATE.dbValue)
					.count { it.title == "Acceptance Private" },
			)
			assertEquals(601, database.getFavouritesDao().findAll(restoredNormal.categoryId.toLong()).size)
			assertEquals(1, database.getChaptersDao().findAll(primary.id).size)
			assertEquals(1, database.getBookmarksDao().findAll(primary.id, 0).size)
			assertEquals(
				listOf(restoredPrivateCategory.categoryId.toLong()),
				database.getPrivateFavouritesDao().findCategoriesIds(privateManga.id),
			)
		} finally {
			privateSecurity.includePrivateInBackup = false
			offFile.delete()
			backupFile.delete()
		}
	}

	@Test
	fun clearingStatsAlsoEmptiesTheRetainedJourneyReview() = runBlocking<Unit> {
		val title = manga(1L, "Reading session", "/1")
		database.getMangaDao().upsert(title, emptyList())
		database.getHistoryDao().upsert(HistoryEntity(title.id, 1, 1, 1, 0, 0f, 0f, 0, 1, space = 0))
		database.getStatsDao().upsert(StatsEntity(title.id, System.currentTimeMillis(), 600_000L, 5, 1))
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val hosts = ViewModelStore()
		fun host(key: String): StatsViewModel {
			lateinit var vm: StatsViewModel
			instrumentation.runOnMainSync {
				vm = StatsViewModel(statsProvider.get(), appSettings, profileStore, favourites)
				hosts.put(key, vm)
			}
			return vm
		}
		try {
			withTimeout(15_000) {
				val tab = host("journey")
				val activity = host("history-stats")
				for (vm in listOf(tab, activity)) {
					vm.yearInReview.first { it.totalDuration == 600_000L }
					vm.stats.first { it.totalDuration == 600_000L }
				}
				activity.clearStats()
				activity.onActionDone.first { it != null }
				assertTrue(tab.yearInReview.value.isEmpty)
				assertTrue(activity.yearInReview.value.isEmpty)
				assertTrue(database.getStatsDao().findAll(title.id).isEmpty())
				tab.stats.first { it.isEmpty }
				activity.stats.first { it.isEmpty }
			}
		} finally {
			instrumentation.runOnMainSync { hosts.clear() }
		}
	}

	@Test
	fun transferThenOldZipAndDriveReplayPreserveLifetimeXpAcrossInstall() = runTest {
		val dao = database.getReaderJourneyDao()
		val sections = setOf(BackupSection.STATS)
		suspend fun export(): ByteArray {
			val bytes = ByteArrayOutputStream()
			ZipOutputStream(bytes).use { repository.createBackup(it, null, sections, exportLegacyJourney = { true }) }
			return bytes.toByteArray()
		}
		suspend fun restore(bytes: ByteArray) = ZipInputStream(bytes.inputStream()).use {
			repository.restoreBackup(it, sections, null, diagnostics = LocalBackupRepository.RestoreDiagnostics(),
				restoreLegacyJourney = true)
		}
		dao.awardCompletion(1, 11, false, 0, 10, 100)
		dao.awardCompletion(2, 22, false, 0, 10, 200)
		val old = export()
		val remote = dao.normalAwardsForExport().map { org.koitharu.kotatsu.backup.local.data.model.ReaderJourneyBackup(it) }
		dao.transferAwards(1, 2, mapOf(11L to 22L))
		val migrated = export()
		for (first in listOf(null, migrated, old)) {
			if (first != null) {
				dao.clearJourney()
				assertTrue(restore(first).isAllSuccess)
				assertTrue(restore(migrated).isAllSuccess)
			}
			assertEquals(20L, dao.getProfile()?.totalXp)
			assertTrue(restore(old).isAllSuccess)
			val local = dao.normalAwardsForExport().map { org.koitharu.kotatsu.backup.local.data.model.ReaderJourneyBackup(it) }
			val synced = org.koitharu.kotatsu.sync.domain.SyncMerger.mergeReaderJourney(local, remote)
			assertEquals(2L, synced.single().mangaId)
			dao.mergeChapterAwards(synced.map { it.toEntity() })
			dao.rebuildProfileFromLedger()
			assertTrue(restore(old).isAllSuccess)
			assertEquals(20L, dao.getProfile()?.totalXp)
			assertEquals(10L, dao.getProfile()?.carriedXp)
		}
		dao.transferAwards(2, 3, mapOf(22L to 33L))
		assertTrue(restore(migrated).isAllSuccess)
		assertEquals(20L, dao.getProfile()?.totalXp)
		assertEquals(1, dao.awardCompletion(1, 11, false, 0, 10, 300).xp)
		assertEquals(21L, dao.getProfile()?.totalXp)
		assertEquals(3L, dao.getAllChapterAwards().single().mangaId)
	}

	@Test
	fun unsafeLegacyCarryRejectsTheWholeJourneyInEitherEntryOrder() = runTest {
		val dao = database.getReaderJourneyDao()
		dao.awardCompletion(1, 1, false, 0, 10, 1)
		val entries = listOf(
			"reader_journey" to """[{"manga_id":2,"chapter_id":1,"is_novel":false,"reading_units":0,"completion_count":1,"awarded_xp":10,"first_completed_at":1,"last_completed_at":1,"normal_v57":true}]""",
			"legacy_journey" to """{"carriedXp":${Long.MAX_VALUE},"chapters":[]}""",
		)
		for (order in listOf(entries, entries.reversed())) {
			val bytes = ByteArrayOutputStream()
			ZipOutputStream(bytes).use { output ->
				for ((name, payload) in order) {
					output.putNextEntry(ZipEntry(name))
					output.write(payload.toByteArray())
					output.closeEntry()
				}
			}
			val result = ZipInputStream(bytes.toByteArray().inputStream()).use {
				repository.restoreBackup(it, setOf(BackupSection.STATS), null,
					diagnostics = LocalBackupRepository.RestoreDiagnostics(), restoreLegacyJourney = true)
			}
			assertFalse(result.isAllSuccess)
			assertEquals(10L, dao.getProfile()?.totalXp)
			assertEquals(1L, dao.getAllChapterAwards().single().mangaId)
		}
	}

	@Test
	fun unmarkedJourneyZipNeedsConsentAndBadRowsRollBackWithoutExposingTheRecord() = runTest {
		val dao = database.getReaderJourneyDao()
		val row = """{"manga_id":93427,"chapter_id":2,"is_novel":false,"reading_units":0,"completion_count":1,"awarded_xp":10,"first_completed_at":1,"last_completed_at":1}"""
		suspend fun restore(payload: String, consent: Boolean) = ByteArrayOutputStream().let { bytes ->
			ZipOutputStream(bytes).use {
				it.putNextEntry(ZipEntry("reader_journey"))
				it.write(payload.toByteArray())
				it.closeEntry()
			}
			ZipInputStream(bytes.toByteArray().inputStream()).use {
				repository.restoreBackup(it, setOf(BackupSection.STATS), null,
					diagnostics = LocalBackupRepository.RestoreDiagnostics(), restoreLegacyJourney = consent)
			}
		}
		dao.awardCompletion(1, 1, false, 0, 10, 1)
		assertTrue(restore("[$row]", false).isAllSuccess)
		assertTrue(dao.legacyAwards().isEmpty())
		val invalid = row.replace("\"awarded_xp\":10", "\"awarded_xp\":999")
		val failed = restore("[$row,$invalid]", true)
		assertFalse(failed.isAllSuccess)
		assertFalse(failed.failures.toString().contains("93427"))
		assertTrue(dao.legacyAwards().isEmpty())
		assertEquals(10L, dao.getProfile()?.totalXp)
		repeat(2) {
			assertTrue(restore("[$row]", true).isAllSuccess)
			assertEquals(20L, dao.getProfile()?.totalXp)
			assertEquals(1, dao.normalAwardsForExport().size)
		}
		assertEquals(1, dao.awardCompletion(93427, 2, false, 0, 10, 2).xp)
		assertEquals(21L, dao.getProfile()?.totalXp)
	}

	@Test
	fun journeyZipRequiresSeparateConsentAndReplaysWithoutAnotherFirstAward() = runTest {
		val dao = database.getReaderJourneyDao()
		val sections = setOf(BackupSection.STATS)
		suspend fun export(consent: Boolean): ByteArray {
			val bytes = ByteArrayOutputStream()
			ZipOutputStream(bytes).use {
				repository.createBackup(it, null, sections, exportLegacyJourney = if (consent) ({ true }) else null)
			}
			return bytes.toByteArray()
		}
		suspend fun restore(bytes: ByteArray, consent: Boolean) {
			val result = ZipInputStream(bytes.inputStream()).use {
				repository.restoreBackup(it, sections, null, diagnostics = LocalBackupRepository.RestoreDiagnostics(),
					restoreLegacyJourney = consent)
			}
			assertTrue(result.failures.toString(), result.isAllSuccess)
		}
		dao.mergeChapterAward(ReaderJourneyChapterEntity(71, 1, false, 0, 4, 13, 100, 200, ReaderJourneyChapterEntity.LEGACY))
		dao.rebuildProfileFromLedger(87)
		assertEquals(100L, dao.getProfile()?.totalXp)
		dao.awardCompletion(72, 2, false, 0, 10, 300, privateRead = true)
		assertEquals(100L, dao.getProfile()?.totalXp)
		dao.awardCompletion(72, 2, false, 0, 10, 400)
		assertEquals(110L, dao.getProfile()?.totalXp)
		val ordinary = export(false)
		val approved = export(true)
		for ((bytes, consent) in listOf(ordinary to true, approved to false)) {
			dao.clearJourney()
			restore(bytes, consent)
			assertEquals(10L, dao.getProfile()?.totalXp)
			assertTrue(dao.legacyAwards().isEmpty())
			assertEquals(400L, dao.getAllChapterAwards().single().firstCompletedAt)
		}
		dao.clearJourney()
		repeat(2) {
			restore(approved, true)
			assertEquals(110L, dao.getProfile()?.totalXp)
			assertEquals(1L, dao.getProfile()?.completedChapters)
			assertEquals(0, dao.awardCompletion(71, 1, false, 0, 10, 500).xp)
		}
		dao.awardCompletion(73, 3, false, 0, 10, 600)
		restore(approved, true)
		assertEquals(120L, dao.getProfile()?.totalXp)
		database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM reader_journey_chapters WHERE space = 1").use {
			assertTrue(it.moveToFirst())
			assertEquals(0, it.getInt(0))
		}
	}

	@Test
	fun dualSpaceStatsWaitForHistoryAndUnverifiedSessionsAreReported() = runTest {
		val owner = manga(711, "Shared", "/711")
		database.getMangaDao().upsert(owner)
		val normal = database.getFavouriteCategoriesDao().insert(category("Normal", 1))
		val hidden = database.getFavouriteCategoriesDao().insert(category("Hidden", 2, FavouriteSpace.PRIVATE))
		database.getFavouritesDao().upsert(FavouriteEntity(owner.id, normal, 0, false, 1L, 0L))
		database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(owner.id, hidden, 0, false, 1L, 0L))
		val history = database.getHistoryDao()
		history.upsert(HistoryEntity(owner.id, 1, 1, 2, 99, 0f, 0f, 0, 1, 1))
		database.getStatsDao().upsert(StatsEntity(owner.id, 10, 100, 3))
		val sections = setOf(BackupSection.CATEGORIES, BackupSection.FAVOURITES, BackupSection.HISTORY, BackupSection.STATS)
		val archive = ByteArrayOutputStream()
		ZipOutputStream(archive).use { repository.createBackup(it, null, sections) }
		database.clearAllTables()
		val diagnostics = LocalBackupRepository.RestoreDiagnostics()
		ZipInputStream(archive.toByteArray().inputStream()).use {
			assertTrue(repository.restoreBackup(it, sections, null, diagnostics = diagnostics).isAllSuccess)
		}
		assertNull(history.findIncludingDeleted(owner.id, 0))
		assertEquals(1L, diagnostics.pendingStatsSessions)
		history.upsert(HistoryEntity(owner.id, 3, 3, 4, 0, 0f, 0f, 0, 1, space = 0))
		assertEquals(3, database.getStatsDao().findAll(owner.id).single().pages)
		val old = ByteArrayOutputStream()
		ZipOutputStream(old).use {
			it.putNextEntry(ZipEntry("statistics"))
			it.write("""[{"manga_id":711,"started_at":1,"duration":300,"pages":99}]""".toByteArray())
		}
		ZipInputStream(old.toByteArray().inputStream()).use {
			repository.restoreBackup(it, sections, null, diagnostics = diagnostics)
		}
		assertEquals(1L, diagnostics.unverifiedStatsSessions)
		assertEquals(3, database.getStatsDao().findAll(owner.id).single().pages)
	}

	@Test
	fun statisticsRestoreCountsMissingHistoryWithoutCreatingParents() = runTest {
		val titles = (1L..2L).map { id -> manga(id, "Title $id", "/$id") }
		suspend fun seedHistory(title: MangaEntity) {
			database.getMangaDao().upsert(title, emptyList())
			database.getHistoryDao().upsert(HistoryEntity(title.id, 1, 1, 1, 0, 0f, 0f, 0, 1, space = 0))
		}
		for (title in titles) {
			seedHistory(title)
			database.getStatsDao().upsert(StatsEntity(title.id, 1000, 600000, 5, 1))
		}
		val backup = ByteArrayOutputStream()
		ZipOutputStream(backup).use { repository.createBackup(it, null, setOf(BackupSection.HISTORY, BackupSection.STATS)) }
		for (parents in 0..2) {
			database.clearAllTables()
			for (title in titles.take(parents)) seedHistory(title)
			val diagnostics = LocalBackupRepository.RestoreDiagnostics()
			val result = ZipInputStream(backup.toByteArray().inputStream()).use {
				repository.restoreBackup(it, setOf(BackupSection.STATS), null, diagnostics = diagnostics)
			}
			assertTrue(result.failures.toString(), result.isAllSuccess)
			assertEquals((2 - parents).toLong(), diagnostics.skippedStatsSessions)
			for ((index, title) in titles.withIndex()) {
				assertEquals(index < parents, database.getHistoryDao().find(title.id, 0) != null)
				val sessions = database.getStatsDao().findAll(title.id)
				assertEquals(if (index < parents) listOf(1000L) else emptyList(), sessions.map { it.startedAt })
			}
		}
		database.clearAllTables()
		val diagnostics = LocalBackupRepository.RestoreDiagnostics()
		ZipInputStream(backup.toByteArray().inputStream()).use {
			val result = repository.restoreBackup(it, setOf(BackupSection.HISTORY, BackupSection.STATS), null, diagnostics = diagnostics)
			assertTrue(result.failures.toString(), result.isAllSuccess)
		}
		assertEquals(0L, diagnostics.skippedStatsSessions)
		for (title in titles) assertEquals(1, database.getStatsDao().findAll(title.id).size)
	}

	@Test
	fun emptySelectionsRestoreNothingAndBothImportPathsKeepUserCategories() = runTest {
		val dao = database.getFavouriteCategoriesDao()
		val title = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.read_later)
		val id = dao.insert(category(title, 1))
		val bytes = ByteArrayOutputStream()
		ZipOutputStream(bytes).use { zip ->
			for ((name, payload) in listOf("miyorare_metadata" to "1", "categories" to "[]", "settings" to "{}")) {
				zip.putNextEntry(ZipEntry(name))
				zip.write(payload.toByteArray())
				zip.closeEntry()
			}
		}
		for (section in listOf(BackupSection.HISTORY, BackupSection.CATEGORIES, BackupSection.SETTINGS)) {
			val result = ZipInputStream(bytes.toByteArray().inputStream()).use {
				repository.restoreBackup(it, setOf(section), null)
			}
			assertTrue(result.isEmpty)
			assertTrue(dao.findAll().any { it.categoryId.toLong() == id && it.title == title })
		}
		val uri = writeReportingFixture(reportingFixture(emptyList()))
		try {
			mihonBackupManagerProvider.get().restoreBackup(uri)
			assertTrue(dao.findAll().any { it.categoryId.toLong() == id && it.title == title })
		} finally {
			File(checkNotNull(uri.path)).delete()
		}
	}

	@Test
	fun nativeCleanRestoreHasNoCompatibilityWarning() = runTest {
		val category = FavouriteCategoryEntity(0, 1234L, 0, "Clean restore fixture", "ALPHABETIC", false, false, true, 0L)
		database.getFavouriteCategoriesDao().insert(category)
		val exported = ByteArrayOutputStream()
		ZipOutputStream(exported).use { repository.createBackup(it, null) }
		database.clearAllTables()
		val diagnostics = LocalBackupRepository.RestoreDiagnostics()
		val result = ZipInputStream(exported.toByteArray().inputStream()).use {
			repository.restoreBackup(it, setOf(BackupSection.INDEX, BackupSection.CATEGORIES), null, diagnostics = diagnostics)
		}
		assertTrue(result.isAllSuccess)
		assertEquals(0L, diagnostics.unsupportedSections)
		assertTrue(database.getFavouriteCategoriesDao().findAll().any { it.title == category.title })
	}

	@Test
	fun nativeRestoreReportsUnknownSectionsWithoutFlaggingIntentionalExclusions() = runTest {
		val category = FavouriteCategoryEntity(0, 1234L, 0, "Compatibility fixture", "ALPHABETIC", false, false, true, 0L)
		database.getFavouriteCategoriesDao().insert(category)
		val exported = ByteArrayOutputStream()
		ZipOutputStream(exported).use { repository.createBackup(it, null) }
		database.clearAllTables()
		val bytes = ByteArrayOutputStream()
		ZipOutputStream(bytes).use { output ->
			ZipInputStream(exported.toByteArray().inputStream()).use { input ->
				while (true) {
					val entry = input.nextEntry ?: break
					if (entry.name == BackupSection.CATEGORIES.entryName) {
						output.putNextEntry(ZipEntry(entry.name))
						input.copyTo(output)
						output.closeEntry()
					}
					input.closeEntry()
				}
			}
			for ((name, content) in listOf(
				"foreign_section" to "[]",
				"miyorare_metadata" to "{}",
				"private_favourites" to "[]",
				"history" to "[]",
				"index" to "[]",
			)) {
				output.putNextEntry(ZipEntry(name))
				output.write(content.toByteArray())
				output.closeEntry()
			}
		}
		val diagnostics = LocalBackupRepository.RestoreDiagnostics()
		val result = ZipInputStream(bytes.toByteArray().inputStream()).use {
			repository.restoreBackup(it, setOf(BackupSection.INDEX, BackupSection.CATEGORIES), null, diagnostics = diagnostics)
		}
		assertTrue(result.isAllSuccess)
		assertEquals(1L, diagnostics.unsupportedSections)
		assertTrue(database.getFavouriteCategoriesDao().findAll().any { it.title == category.title })
	}

	@Test
	fun nativeLateFailureRetainsCommittedCategoriesAndReportsUncertainty() = runTest {
		val category = FavouriteCategoryEntity(
			categoryId = 0,
			createdAt = 1234L,
			sortKey = 0,
			title = "Late failure fixture",
			order = "ALPHABETIC",
			track = false,
			downloadNewChapters = false,
			isVisibleInLibrary = true,
			deletedAt = 0,
			space = FavouriteSpace.NORMAL.dbValue,
		)
		database.getFavouriteCategoriesDao().insert(category)
		val bytes = ByteArrayOutputStream()
		ZipOutputStream(bytes).use { repository.createBackup(it, null) }
		for (cancel in listOf(false, true)) {
			database.clearAllTables()
			val diagnostics = LocalBackupRepository.RestoreDiagnostics()
			val failure = runCatching {
				ZipInputStream(bytes.toByteArray().inputStream()).use {
					repository.restoreBackup(it, setOf(BackupSection.CATEGORIES), null, diagnostics = diagnostics) { section, processed ->
						if (section == BackupSection.CATEGORIES && processed > 0 && database.getFavouriteCategoriesDao().findAll().any { it.title == category.title }) {
							if (cancel) throw CancellationException("Synthetic cancellation after commit")
							error("Synthetic late failure")
						}
					}
				}
			}
			assertTrue(failure.isFailure)
			assertEquals(cancel, failure.exceptionOrNull() is CancellationException)
			assertTrue(database.getFavouriteCategoriesDao().findAll().any { it.title == category.title })
			assertEquals(org.koitharu.kotatsu.R.string.restore_report_partial_possible, diagnostics.writeState.interruptionMessageRes)
		}
	}

	@Test
	fun nativeCancellationBeforeWritesHasNoPartialDataWarning() = runTest {
		val bytes = ByteArrayOutputStream()
		ZipOutputStream(bytes).use { output ->
			output.putNextEntry(ZipEntry(BackupSection.CATEGORIES.entryName))
			output.write("[]".toByteArray())
			output.closeEntry()
		}
		val diagnostics = LocalBackupRepository.RestoreDiagnostics()
		val result = runCatching {
			ZipInputStream(bytes.toByteArray().inputStream()).use {
				repository.restoreBackup(it, setOf(BackupSection.CATEGORIES), null, diagnostics = diagnostics) { _, _ ->
					throw CancellationException("Synthetic cancellation before writes")
				}
			}
		}
		assertTrue(result.exceptionOrNull() is CancellationException)
		assertNull(diagnostics.writeState.interruptionMessageRes)
	}

	@Test
	fun malformedNativeBackupNeverReportsSuccess() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val file = File.createTempFile("local_backup_malformed_", ".zip", context.cacheDir)
		try {
			ZipOutputStream(file.outputStream()).use { output ->
				output.putNextEntry(java.util.zip.ZipEntry(BackupSection.HISTORY.entryName))
				output.write("[{\"broken\":".toByteArray())
				output.closeEntry()
			}
			val outcome = runCatching {
				ZipInputStream(file.inputStream()).use { input ->
					repository.restoreBackup(
						input = input,
						sections = setOf(BackupSection.HISTORY),
						progress = null,
					)
				}
			}
			assertTrue(
				"Malformed backup must fail or return a CompositeResult with failures",
				outcome.isFailure || outcome.getOrThrow().isAllSuccess.not(),
			)
		} finally {
			file.delete()
		}
	}

	@Test
	fun legacyGroupTrackingRestoresProgressWithoutReplacingLinksOrScores() = runTest {
		val categoryId = database.getFavouriteCategoriesDao().insert(category("Group", 77))
		val members = listOf(7771L, 7772L)
		for (id in members) {
			database.getMangaDao().upsert(manga(id, "Member $id", "/manga/$id"))
			database.getFavouritesDao().upsert(FavouriteEntity(id, categoryId, 0, false, 1, 0))
		}
		val groups = database.getLibraryGroupsDao()
		val groupId = groups.insertGroup(org.koitharu.kotatsu.favourites.groups.data.LibraryGroupEntity(
			title = "Original", coverUrl = null, createdAt = 1,
		))
		groups.insertMembers(members.mapIndexed { index, id ->
			org.koitharu.kotatsu.favourites.groups.data.LibraryGroupMemberEntity(groupId, id, index)
		})
		val tracking = database.getLibraryGroupTrackingDao()
		val local = org.koitharu.kotatsu.favourites.groups.data.LibraryGroupTrackingEntity(
			groupId, 1, 12, 13, "Local target", null, "CURRENT", 4, 0.8f, null, 11, 14, 20,
		)
		tracking.upsert(local)
		suspend fun restore(targetId: Long): LocalBackupRepository.RestoreDiagnostics {
			val archive = org.koitharu.kotatsu.backup.local.data.model.LibraryGroupBackup(
				title = "Restored", createdAt = 1,
				members = members.mapIndexed { index, id ->
					org.koitharu.kotatsu.backup.local.data.model.LibraryGroupMemberBackup(id, index)
				},
				tracking = listOf(org.koitharu.kotatsu.backup.local.data.model.LibraryGroupTrackingBackup(
					service = 1, rateId = 12, targetId = targetId, targetTitle = "Archived target", progress = 20, rating = 0.1f,
				)),
			)
			val bytes = ByteArrayOutputStream()
			ZipOutputStream(bytes).use {
				it.putNextEntry(ZipEntry("library_groups"))
				it.write(zipJson.encodeToString(listOf(archive)).encodeToByteArray())
			}
			val diagnostics = LocalBackupRepository.RestoreDiagnostics()
			ZipInputStream(bytes.toByteArray().inputStream()).use {
				assertTrue(repository.restoreBackup(it, setOf(BackupSection.LIBRARY_GROUPS), null, diagnostics).isAllSuccess)
			}
			return diagnostics
		}
		assertEquals(1, restore(99).groupTrackingConflicts)
		assertEquals(local, tracking.find(groupId, local.service))
		assertEquals("Restored", groups.findGroup(groupId)?.title)
		assertEquals(0, restore(local.targetId).groupTrackingConflicts)
		assertEquals(local.copy(progress = 20), tracking.find(groupId, local.service))
	}

	@Test
	fun chapterRatingWithoutExportableChapterStaysLocalAndLegacyNotesStillRestore() = runTest {
		val owner = manga(1001L, "Annotated chapter", "/manga/1001")
		database.getMangaDao().upsert(owner)
		val annotation = org.koitharu.kotatsu.details.data.ChapterPersonalEntity(owner.id, owner.source, "/chapter/a", 5, "Peak chapter")
		database.getChapterPersonalDao().upsert(annotation)
		database.getChapterRatingsDao().edit(owner.id, 0, annotation.key(), 5)
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val file = File.createTempFile("chapter_personal_", ".zip", context.cacheDir)
		try {
			val restoredManga = MangaBackup(checkNotNull(database.getMangaDao().find(owner.id)))
			var skipped = 0
			ZipOutputStream(file.outputStream()).use { repository.createBackup(it, null, onNormalRatingsSkipped = { skipped = it }) }
			assertEquals(1, skipped)
			assertEquals(5, database.getChapterRatingsDao().find(owner.id, 0, annotation.source, annotation.url)?.rating)
			ZipInputStream(file.inputStream()).use { input ->
				while (true) {
					val entry = input.nextEntry ?: break
					if (entry.name == BackupSection.CHAPTERS.entryName) {
						assertFalse(input.readBytes().decodeToString().contains(checkNotNull(annotation.note)))
					}
				}
			}
			database.clearAllTables()
			val result = ZipInputStream(file.inputStream()).use { repository.restoreBackup(it, setOf(BackupSection.CHAPTERS), null) }
			assertTrue(result.failures.toString(), result.isAllSuccess)
			assertNull(database.getChapterRatingsDao().find(owner.id, 0, annotation.source, annotation.url))
			assertEquals(annotation.note, database.getReadingNotesDao().find(owner.id, annotation.source, annotation.url, 0)?.text)
			val old = java.io.ByteArrayOutputStream()
			ZipOutputStream(old).use {
				it.putNextEntry(java.util.zip.ZipEntry("chapters"))
				it.write("[]".toByteArray())
				it.closeEntry()
			}
			ZipInputStream(old.toByteArray().inputStream()).use { repository.restoreBackup(it, setOf(BackupSection.CHAPTERS), null) }
			assertNull(database.getChapterRatingsDao().find(owner.id, 0, annotation.source, annotation.url))
			assertEquals(annotation.note, database.getReadingNotesDao().find(owner.id, annotation.source, annotation.url, 0)?.text)

			old.reset()
			val legacyChapter = org.koitharu.kotatsu.backup.local.data.model.ChapterPersonalBackup(annotation)
			val legacy = MangaWithChaptersBackup(restoredManga, personalMetadata = listOf(legacyChapter))
			ZipOutputStream(old).use {
				it.putNextEntry(ZipEntry(BackupSection.CHAPTERS.entryName))
				it.write(zipJson.encodeToString(listOf(legacy)).encodeToByteArray())
			}
			database.clearAllTables()
			val notes = database.getReadingNotesDao()
			notes.edit(owner.id, annotation.source, annotation.url, 1, "Private note")
			suspend fun restoreLegacy() = ZipInputStream(old.toByteArray().inputStream()).use {
				assertTrue(repository.restoreBackup(it, setOf(BackupSection.CHAPTERS), null).isAllSuccess)
			}
			restoreLegacy()
			assertEquals(5, database.getChapterRatingsDao().find(owner.id, 0, annotation.source, annotation.url)?.rating)
			assertEquals(annotation.note, notes.find(owner.id, annotation.source, annotation.url, 0)?.text)
			notes.edit(owner.id, annotation.source, annotation.url, 0, null)
			database.getChapterRatingsDao().edit(owner.id, 0, annotation.key(), null)
			restoreLegacy()
			assertNull(database.getChapterRatingsDao().find(owner.id, 0, annotation.source, annotation.url)?.rating)
			assertNull(notes.find(owner.id, annotation.source, annotation.url, 0)?.text)
			assertEquals("Private note", notes.find(owner.id, annotation.source, annotation.url, 1)?.text)
		} finally { file.delete() }
	}

	@Test
	fun legacyPrivateChapterRatingsAreCountedWithoutChangingEitherSpace() = runTest {
		val owner = manga(1002L, "Private annotated", "/manga/1002")
		database.getMangaDao().upsert(owner)
		val privateCategory = database.getFavouriteCategoriesDao().insert(category("Private annotations", 42, FavouriteSpace.PRIVATE)).toLong()
		database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(owner.id, privateCategory, 0, false, 1L, 0L))
		val annotation = org.koitharu.kotatsu.details.data.ChapterPersonalEntity(owner.id, owner.source, "/private/chapter", 5, "PRIVATE_NOTE_SENTINEL")
		database.getChapterPersonalDao().upsert(annotation)
		val bytes = java.io.ByteArrayOutputStream()
		ZipOutputStream(bytes).use { repository.createBackup(it, null) }
		val allEntries = StringBuilder()
		ZipInputStream(bytes.toByteArray().inputStream()).use { input ->
			while (input.nextEntry != null) allEntries.append(input.readBytes().toString(Charsets.UTF_8))
		}
		assertFalse(allEntries.contains("PRIVATE_NOTE_SENTINEL"))
		privateSecurity.includePrivateInBackup = true
		bytes.reset()
		ZipOutputStream(bytes).use { repository.createBackup(it, null) }
		ZipInputStream(bytes.toByteArray().inputStream()).use { input ->
			while (input.nextEntry != null) assertFalse(input.readBytes().decodeToString().contains("PRIVATE_NOTE_SENTINEL"))
		}
		val archived = zipItem(owner.id, privateCategory).copy(
			manga = MangaBackup(checkNotNull(database.getMangaDao().find(owner.id))),
			personalMetadata = listOf(org.koitharu.kotatsu.backup.local.data.model.ChapterPersonalBackup(annotation)),
		)
		val legacyZip = mixedZip(zipJson.encodeToString(PrivateFavouritesBackup(
			categories = listOf(PrivateCategoryBackup(privateCategory.toInt(), 42, 42, "Private annotations")),
			favourites = listOf(archived),
		)))
		database.clearAllTables()
		val legacyReport = LocalBackupRepository.RestoreDiagnostics()
		val result = ZipInputStream(legacyZip.inputStream()).use {
			repository.restorePrivateBackup(it, zipGrant(), legacyReport)
		}
		assertTrue(result.failures.toString(), result.isAllSuccess)
		assertTrue(legacyReport.skippedPersonalData)
		assertEquals(1, legacyReport.skippedLegacyPrivateRatings)
		assertNull(database.getChapterRatingsDao().find(owner.id, 0, annotation.source, annotation.url))
		assertNull(database.getChapterRatingsDao().find(owner.id, 1, annotation.source, annotation.url))
		val existing = annotation.copy(rating = null, note = "Keep existing chapter note")
		database.getChapterPersonalDao().upsert(existing)
		database.getChapterRatingsDao().edit(owner.id, 0, annotation.key(), 3)
		database.getChapterRatingsDao().edit(owner.id, 1, annotation.key(), 2)
		repeat(2) {
			val replay = LocalBackupRepository.RestoreDiagnostics()
			ZipInputStream(legacyZip.inputStream()).use {
				assertTrue(repository.restorePrivateBackup(it, zipGrant(), replay).isAllSuccess)
			}
			assertTrue(replay.skippedPersonalData)
			assertEquals(1, replay.skippedLegacyPrivateRatings)
			assertEquals(existing, database.getChapterPersonalDao().findAll(listOf(owner.id)).single())
			assertEquals(3, database.getChapterRatingsDao().find(owner.id, 0, annotation.source, annotation.url)?.rating)
			assertEquals(2, database.getChapterRatingsDao().find(owner.id, 1, annotation.source, annotation.url)?.rating)
		}
		val normal = database.getFavouriteCategoriesDao().insert(category("Normal annotations", 43))
		database.getFavouritesDao().upsert(FavouriteEntity(owner.id, normal, 1, false, 1, 0))
		val local = annotation.copy(note = "Keep local")
		database.getChapterPersonalDao().upsert(local)
		val report = LocalBackupRepository.RestoreDiagnostics()
		ZipInputStream(legacyZip.inputStream()).use {
			assertTrue(repository.restorePrivateBackup(it, zipGrant(), report).isAllSuccess)
		}
		assertTrue(report.skippedPersonalData)
		assertEquals(local, database.getChapterPersonalDao().findAll(listOf(owner.id)).single())
	}

	@Test
	fun privateReadingNotesZipRequiresExplicitLiveGrantAndRestoresOnlyPrivate() = runTest {
		val dao = database.getReadingNotesDao()
		val title = 784551L
		val normal = FavouriteSpace.NORMAL.dbValue
		val vault = FavouriteSpace.PRIVATE.dbValue
		val label = "🌱 PRIVATE_NOTE\nنص"
		val owner = manga(title, "Private fixture", "/manga/$title")
		database.getMangaDao().upsert(owner)
		val categoryId = database.getFavouriteCategoriesDao().insert(category("Private rating", 42, FavouriteSpace.PRIVATE))
		database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(title, categoryId, 0, false, 1, 0))
		val key = org.koitharu.kotatsu.details.data.ChapterPersonalKey(owner.source, "/private-rating-fixture")
		val ratings = database.getChapterRatingsDao()
		ratings.edit(title, vault, key, 5)
		dao.edit(title, "", "", normal, "Normal note")
		dao.edit(title, "", "", vault, label)
		privateSecurity.includePrivateInBackup = true
		val session = unlockZipSession()
		val access = org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess.open(FavouriteSpace.PRIVATE, session)
		suspend fun archive(grant: org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess? = null): ByteArray {
			val bytes = ByteArrayOutputStream()
			ZipOutputStream(bytes).use { repository.createBackup(it, null, privateNotesAccess = grant) }
			return bytes.toByteArray()
		}
		fun entries(bytes: ByteArray): Map<String, String> = ZipInputStream(bytes.inputStream()).use { input ->
			buildMap {
				while (true) {
					val entry = input.nextEntry ?: break
					put(entry.name, input.readBytes().decodeToString())
				}
			}
		}
		val automatic = entries(archive())
		assertFalse(LocalBackupRepository.PRIVATE_NOTES_ENTRY in automatic)
		assertFalse(LocalBackupRepository.PRIVATE_RATINGS_ENTRY in automatic)
		assertFalse(automatic.values.any { "PRIVATE_NOTE" in it })
		assertFalse(automatic.values.any { key.url in it })
		val manual = archive(access)
		val exported = entries(manual)
		assertTrue(exported.getValue(LocalBackupRepository.PRIVATE_NOTES_ENTRY).contains("\"space\":1"))
		assertTrue("PRIVATE_NOTE" in exported.getValue(LocalBackupRepository.PRIVATE_NOTES_ENTRY))
		assertFalse("PRIVATE_NOTE" in exported.getValue(LocalBackupRepository.NORMAL_NOTES_ENTRY))
		assertTrue(key.url in exported.getValue(LocalBackupRepository.PRIVATE_RATINGS_ENTRY))
		assertFalse(key.url in exported.getValue(LocalBackupRepository.NORMAL_RATINGS_ENTRY))
		session.lock()
		session.unlock()
		assertTrue(runCatching { archive(access) }.exceptionOrNull() is org.koitharu.kotatsu.backup.local.data.PrivateNoteExportExpired)
		val revoke = org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess.open(FavouriteSpace.PRIVATE, session)
		val interrupted = runCatching {
			ZipOutputStream(ByteArrayOutputStream()).use { output ->
				repository.createBackup(output, { if (it.progress > 0) session.lock() }, privateNotesAccess = revoke)
			}
		}
		assertTrue(interrupted.exceptionOrNull() is org.koitharu.kotatsu.backup.local.data.PrivateNoteExportExpired)
		database.clearAllTables()
		repeat(2) {
			ZipInputStream(manual.inputStream()).use {
				assertTrue(repository.restorePrivateBackup(it, zipGrant()).isAllSuccess)
			}
		}
		assertNull(dao.find(title, "", "", normal))
		assertEquals(label, dao.find(title, "", "", vault)?.text)
		assertNull(ratings.find(title, normal, key.source, key.url))
		assertEquals(5, ratings.find(title, vault, key.source, key.url)?.rating)
		dao.edit(title, "", "", vault, null)
		ratings.edit(title, vault, key, null)
		ZipInputStream(manual.inputStream()).use {
			assertTrue(repository.restorePrivateBackup(it, zipGrant()).isAllSuccess)
		}
		assertNull(dao.find(title, "", "", vault)?.text)
		assertNull(ratings.find(title, vault, key.source, key.url)?.rating)
	}

	@Test
	fun normalReadingNoteReplayPreservesPrivateAndRespectsDeletionMarkers() = runTest {
		val id = 784558L
		val dao = database.getReadingNotesDao()
		val normal = org.koitharu.kotatsu.backup.local.data.model.ReadingNoteBackup(id, "MIHON_123", "/1", 0, "original", 3, 4)
		val hidden = normal.copy(space = 1, text = "PRIVATE_NOTE_SENTINEL", updatedAt = 40)
		val settings = SyncSettings(InstrumentationRegistry.getInstrumentation().targetContext)
		val deletionDisabled = settings.isDeletionSyncDisabled
		settings.isDeletionSyncDisabled = false
		try {
			dao.restore(hidden.toEntity(1))
			suspend fun apply(rows: List<org.koitharu.kotatsu.backup.local.data.model.ReadingNoteBackup>) =
				drive.applyToDatabase(SyncSnapshot(normalNotes = rows), false, setOf(SyncContent.NOTES))
			val first = apply(listOf(normal, hidden.copy(updatedAt = 41)))
			assertEquals(listOf(normal), first.normalNotes)
			val deleted = normal.copy(text = null, updatedAt = 9)
			assertEquals(listOf(deleted), apply(listOf(deleted, normal)).normalNotes)
			assertEquals(listOf(deleted), apply(listOf(normal)).normalNotes)
			assertEquals(hidden.toEntity(1), dao.find(id, hidden.source, hidden.url, 1))
			val repaired = normal.copy(text = "new", updatedAt = 10)
			assertEquals(listOf(repaired), apply(listOf(repaired)).normalNotes)
			val bytes = ByteArrayOutputStream()
			ZipOutputStream(bytes).use { repository.createBackup(it, null) }
			database.clearAllTables()
			ZipInputStream(bytes.toByteArray().inputStream()).use {
				assertTrue(repository.restoreBackup(it, setOf(BackupSection.CHAPTERS), null).isAllSuccess)
			}
			assertEquals(repaired.toEntity(0), dao.find(id, repaired.source, repaired.url, 0))
			assertNull(dao.find(id, hidden.source, hidden.url, 1))
		} finally {
			settings.isDeletionSyncDisabled = deletionDisabled
		}
	}

	private fun category(title: String, sortKey: Int, space: FavouriteSpace = FavouriteSpace.NORMAL) = FavouriteCategoryEntity(
		categoryId = 0,
		createdAt = sortKey.toLong(),
		sortKey = sortKey,
		title = title,
		order = "NEWEST",
		track = true,
		downloadNewChapters = false,
		isVisibleInLibrary = true,
		deletedAt = 0L,
		space = space.dbValue,
	)

	private fun manga(id: Long, title: String, url: String) = MangaEntity(
		id = id,
		title = title,
		altTitles = null,
		url = url,
		publicUrl = "https://fixture.example$url",
		rating = -1f,
		isNsfw = false,
		contentRating = null,
		coverUrl = "",
		largeCoverUrl = null,
		state = null,
		authors = null,
		description = null,
		source = "MIHON_123",
		sourceTitle = "Fixture Source",
	)
}
