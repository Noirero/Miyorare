package org.koitharu.kotatsu.sync.domain

import org.koitharu.kotatsu.backup.local.data.model.ReadingNoteBackup
import org.koitharu.kotatsu.backup.local.data.model.mergeNormalNotes

import org.koitharu.kotatsu.bookmarks.data.BookmarkDeletion
import android.content.Context
import android.util.Log
import androidx.core.content.edit
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.local.data.model.BackupPrimitive
import org.koitharu.kotatsu.backup.local.data.model.BookmarkBackup
import org.koitharu.kotatsu.backup.local.data.model.MangaBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderAchievementBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderJourneyBackup
import org.koitharu.kotatsu.backup.local.data.model.ScrobblingBackup
import org.koitharu.kotatsu.backup.local.data.model.SourceSettingsBackup
import org.koitharu.kotatsu.backup.local.data.model.StatsBackup
import org.koitharu.kotatsu.backup.local.data.normalAppSettings
import org.koitharu.kotatsu.backup.local.data.restoreNormalSettings
import org.koitharu.kotatsu.backup.local.domain.CustomCoverCodec
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sync.data.model.SyncTrack
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.SourceSettings
import org.koitharu.kotatsu.reader.data.TapGridSettings
import org.koitharu.kotatsu.sync.data.GoogleDriveApi
import org.koitharu.kotatsu.sync.data.GoogleDriveAuth
import org.koitharu.kotatsu.sync.data.SyncSettings
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetAssignmentEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.sync.data.model.SyncCategorySet
import org.koitharu.kotatsu.sync.data.model.SyncCategory
import org.koitharu.kotatsu.sync.data.model.SyncConfig
import org.koitharu.kotatsu.sync.data.model.SyncContent
import org.koitharu.kotatsu.sync.data.model.SyncFavourite
import org.koitharu.kotatsu.sync.data.model.SyncFeedEntry
import org.koitharu.kotatsu.tracker.data.HeldFeedRow
import org.koitharu.kotatsu.sync.data.model.SyncHistory
import org.koitharu.kotatsu.sync.data.model.SyncMangaPrefs
import org.koitharu.kotatsu.sync.data.model.SyncSnapshot
import javax.inject.Inject
import javax.inject.Singleton

sealed interface SyncResult {
	data object Success : SyncResult
	data object SignInRequired : SyncResult

	/** [retryable] is false for errors that won't fix themselves (e.g. a newer remote format). */
	data class Error(val message: String?, val retryable: Boolean = true) : SyncResult
}

/**
 * Orchestrates a full two-way Google Drive sync: pull the remote snapshot, merge it with the local
 * database (per-record, tombstone-aware), apply the merged result locally, then push it back. Row
 * data (favourites/categories/history) propagates deletions via tombstones; the config bundle
 * (settings/reader-grid/source-settings/custom-covers) is last-writer-wins by revision.
 *
 * "What to sync" gates which sections this device reads & writes. Disabled sections are passed
 * through unchanged from the remote snapshot, so opting out on one device never erases another's data.
 */
@Singleton
class GoogleDriveSyncRepository @Inject constructor(
	@ApplicationContext private val context: Context,
	private val database: MangaDatabase,
	private val appSettings: AppSettings,
	private val tapGridSettings: TapGridSettings,
	private val syncSettings: SyncSettings,
	private val auth: GoogleDriveAuth,
	private val api: GoogleDriveApi,
	private val coverCodec: CustomCoverCodec,
	private val contentTypeStore: FavouriteContentTypeStore,
) {

	private val json = Json {
		encodeDefaults = true
		ignoreUnknownKeys = true
		allowSpecialFloatingPointValues = true
		coerceInputValues = true
	}

	/** Whether a sync is currently running (so the UI can show progress and avoid overlap). */
	val isSyncing = MutableStateFlow(false)
	private val operations = DriveOperations(api, syncSettings)
	val isDeleting = operations.isDeleting

	/** Records the signed-in account. Email/name/photo come straight from GoogleSignIn — no network call. */
	fun onSignedIn(email: String?, displayName: String?, photoUrl: String?) {
		syncSettings.accountEmail = email?.ifBlank { null } ?: "Google Drive"
		syncSettings.accountName = displayName
		syncSettings.accountPhotoUrl = photoUrl
	}

	suspend fun sync(): SyncResult {
		if (!auth.hasUsableSession()) return SyncResult.SignInRequired
		return operations.sync { syncLocked() }
	}

	private suspend fun syncLocked(): SyncResult {
		isSyncing.value = true
		try {
			var token = auth.requireAccessToken()
			try {
				performSync(token)
			} catch (e: SyncApiException) {
				// A cached token can be stale → 401. Refresh once and retry.
				if (e.code == 401) {
					Log.w(TAG, "token rejected (401), refreshing and retrying")
					auth.invalidateToken(token)
					token = auth.requireAccessToken()
					performSync(token)
				} else {
					throw e
				}
			}
			return SyncResult.Success
		} catch (e: SyncSignInRequiredException) {
			Log.w(TAG, "sign-in required")
			// Persist the error like any other failure — otherwise a revoked/expired grant kills
			// background sync forever while settings still claim everything is fine.
			syncSettings.lastSyncError = context.getString(R.string.sync_sign_in_required)
			return SyncResult.SignInRequired
		} catch (e: SyncSchemaException) {
			// Remote was written by a newer app version — never overwrite it. Don't retry either.
			Log.e(TAG, "remote schema too new", e)
			syncSettings.lastSyncError = e.message
			return SyncResult.Error(e.message, retryable = false)
		} catch (e: Exception) {
			Log.e(TAG, "sync failed", e)
			syncSettings.lastSyncError = e.message ?: e.javaClass.simpleName
			return SyncResult.Error(e.message ?: e.javaClass.simpleName)
		} finally {
			isSyncing.value = false
		}
	}

	private suspend fun performSync(token: String) {
		val enabled = SyncContent.fromKeys(syncSettings.enabledContent)
		val now = System.currentTimeMillis()
		Log.i(TAG, "sync start: enabled=$enabled")

		// Re-merge on conflicts. Even the final attempt must not overwrite a newer History deletion.
		var attempt = 0
		while (true) {
			var files = api.findSyncFiles(token)
			val migratingStoredSnapshot = files.isEmpty()
			if (migratingStoredSnapshot) {
				files = api.findMigrationCandidates(token)
			}
			// Migration candidates are never overwritten in place. Valid data is merged first,
			// then written into a newly-created canonical Miyorare sync file.
			// Download + decode every file. A download failure THROWS out of here — we must never let a
			// transient network/auth error look like "no remote" and overwrite good cloud data locally.
			val partial = HashSet<String>()
			val decoded = files.mapNotNull { file ->
				decodeSnapshot(api.download(token, file.id)) { partial.add(file.id) }?.let { file to it.expandFavouriteDeletions() }
			}
			// Keep pre-isolation files intact. Only seed from them once, or their stale sections
			// could resurrect deleted records every time another device syncs.
			val active = decoded.filter { (file, snapshot) -> file.id !in partial && snapshot.canReplace() }
				.sortedByDescending { it.second.schemaVersion }
			val canonical = if (migratingStoredSnapshot) null else active.firstOrNull()?.first
			val baseVersion = canonical?.version
			val remotes = decoded.map { it.second }.readableSnapshots().map(::normalHistoryOnly)
			// Capture membership versions before the first ownership read on every attempt.
			val baseline = if (SyncContent.FAVOURITES in enabled) favouriteVersions() else null
			// Old/staging builds may already have uploaded metadata for a title that is now Private-only.
			// Scrub those rows BEFORE every merge/apply. Privacy deliberately overrides per-section sync
			// toggles and deletion-sync preferences: a disabled section may be preserved in the cloud, but
			// it must never preserve a title the current device has explicitly isolated in Private.
			val (privateOnlyIds, privateCache, blocked) = database.driveExportOwners()
			var skipped = database.getMangaDao().skipsPersonalData(
				bookmarks = SyncContent.BOOKMARKS in enabled, annotations = false,
				tracking = SyncContent.TRACKING in enabled, preferences = false,
				overrides = SyncContent.CUSTOM_COVERS in enabled,
			)
			val onSkip = { skipped = true }
			val safeRemotes = remotes.map {
				if (SyncContent.FEED in enabled) holdLegacyFeed(it)
				it.normalFeedOnly(privateOnlyIds).normalJourneyOnly(privateOnlyIds, privateCache)
					.normalConfigOnly(privateOnlyIds, blocked, onSkip).normalPersonalOnly(blocked, onSkip)
			}
			val combinedRemote = SyncMerger.combine(safeRemotes)
			val scrubbedRemote = combinedRemote?.scrubPrivateOnly(privateOnlyIds, privateCache, blocked, onSkip)
			// Only a single active file can qualify for the unchanged fast path below.
			val privacyScrubbed = scrubbedRemote !== combinedRemote ||
				(active.size == 1 && safeRemotes.none { it === active.single().second })

			// Remap BEFORE the merge and the unchanged-check: remote category ids come from another
			// device's autoincrement sequence, so a raw id match means nothing. Doing it here also
			// keeps an id-space difference alone from triggering an upload every sync.
			val remote = scrubbedRemote?.let { snapshot ->
				if (SyncContent.FAVOURITES in enabled) remapRemoteCategories(snapshot) else snapshot
			}
			Log.i(
				TAG,
				"remote: files=${files.size} readable=${remotes.size}",
			)

			val configResult = buildMergedConfig(remote?.config, enabled, now, onSkip)
			val merged = buildMergedSnapshot(remote, configResult.config, now)
				.scrubPrivateOnly(privateOnlyIds, privateCache, blocked, onSkip)
			Log.i(
				TAG,
				"merged: fav=${merged.favourites.size} hist=${merged.history.size} cat=${merged.categories.size} " +
					"feed=${merged.feed.size} cfgRev=${merged.config?.revision} remoteCfgWon=${configResult.remoteWon}",
			)
			val applied = applyToDatabase(merged, configResult.remoteWon, enabled, baseline, onSkip)

			// Trim tombstones past the retention horizon from what we upload so the file can't grow
			// without bound; local rows are GC'd to match just below.
			val (isolated, cache, excluded) = database.driveExportOwners()
			val upload = pruneTombstones(applied, now).scrubPrivateOnly(isolated, cache, excluded, onSkip).withNoteWireVersion()

			// Nothing to push (single readable file, byte-identical content)? Skip the upload entirely.
			// A privacy scrub MUST force a write even if the sanitized in-memory snapshots are otherwise
			// identical, because the canonical file on Drive still contains the removed rows.
			val unchanged = canonical != null && !privacyScrubbed && active.size == 1 &&
				normalizedJson(upload) == normalizedJson(active.single().second)
			var published = upload
			if (unchanged) {
				Log.i(TAG, "no changes to push; skipping upload")
			} else {
				// Concurrency re-check immediately before writing: if the canonical file's version moved
				// since we read it, another device wrote concurrently → re-merge before overwriting.
				val carriesChanges = SyncContent.NOTES in enabled || upload.normalNotes.isNotEmpty() ||
					SyncContent.BOOKMARKS in enabled || upload.normalBookmarkDeletions.isNotEmpty() ||
					upload.bookmarks.isNotEmpty() || SyncContent.HISTORY in enabled || upload.history.isNotEmpty() ||
					upload.normalHistoryDeletions.isNotEmpty()
				if (canonical != null && (carriesChanges || (baseVersion != null && attempt < MAX_CONFLICT_RETRIES))) {
					val current = api.getFileVersion(token, canonical.id)
					val conflict = current?.let { it != baseVersion } ?: carriesChanges
					if (conflict) {
						check(attempt < MAX_CONFLICT_RETRIES) { context.getString(R.string.sync_error) }
						Log.w(TAG, "remote changed during sync (v$baseVersion → v$current); retrying merge")
						attempt++
						continue
					}
				}
				// Ownership can change while the Drive version request is in flight.
				val (finalIds, finalCache, finalBlocked) = database.driveExportOwners()
				published = upload.normalFeedOnly(finalIds)
				val payload = json.encodeDrivePayload(published, finalIds, finalCache, finalBlocked, onSkip)
				val fileId = api.upload(token, payload, canonical?.id)
				Log.i(TAG, "uploaded ${payload.size} bytes to $fileId")
				// Collapse first-run duplicates, but ONLY ones we decoded — their data is now merged into
				// this write. An unreadable duplicate is left untouched rather than risk losing data we
				// couldn't parse.
				for ((file, _) in active) {
					if (file.id != fileId && !migratingStoredSnapshot) {
						runCatchingCancellable { api.delete(token, file.id) }
							.onSuccess { Log.i(TAG, "removed duplicate sync file ${file.id}") }
							.onFailure { Log.w(TAG, "failed to remove duplicate ${file.id}", it) }
					}
				}
			}

			// Shed old tombstones locally so the next snapshot we build is already trimmed.
			gcOldTombstones(now, SyncContent.HISTORY in enabled)

			syncSettings.lastSyncTimestamp = now
			syncSettings.lastSyncSkippedPersonalData = skipped
			syncSettings.lastSyncError = null
			syncSettings.configRevision = configResult.config.revision
			// Re-hash the ACTUAL local config after applying, so the next sync's change-detection has a
			// truthful baseline (a freshly-adopted remote config must not look "locally changed").
			syncSettings.configHash = configContentHash(dumpLocalConfig(enabled))
			if (SyncContent.FEED in enabled) {
				syncSettings.syncedNormalEvents = published.feed.mapTo(HashSet()) { it.eventId }
			}
			return
		}
	}

	internal suspend fun deleteRemoteData(): DriveDeletion = operations.delete {
		if (!auth.hasUsableSession()) throw SyncSignInRequiredException()
		auth.requireAccessToken()
	}

	/**
	 * Decodes a downloaded snapshot. Throws [SyncSchemaException] when the file declares a newer schema
	 * than this build understands — so we abort rather than overwrite newer data. Returns null for
	 * same-schema corruption, which the caller safely treats as "no usable remote".
	 */
	private fun decodeSnapshot(bytes: ByteArray, onPartial: () -> Unit): SyncSnapshot? {
		val text = bytes.decodeToString()
		if (text.isBlank()) return null
		// Probe the schema first: a newer format may also fail the full decode, but we still must
		// recognise it as "newer" rather than "corrupt" to avoid clobbering it.
		val version = runCatching {
			json.decodeFromString(SchemaProbe.serializer(), text).schemaVersion
		}.getOrNull()
		if (version != null && version > SyncSnapshot.SCHEMA_VERSION) {
			throw SyncSchemaException(version)
		}
		return try {
			val snapshot = json.decodeFromString(SyncSnapshot.serializer(), text)
			val versioned = if (version == null || version <= 0) snapshot.copy(schemaVersion = 1) else snapshot
			// A missing schema must not inherit the current default and become replaceable.
			if (versioned.schemaVersion < SyncSnapshot.TRACKING_SCORE_SCHEMA_VERSION) {
				versioned.copy(scrobblings = versioned.scrobblings.map(ScrobblingBackup::withoutScore))
			} else versioned
		} catch (e: Exception) {
			if (version in setOf(6, SyncSnapshot.FEED_SCHEMA_VERSION, SyncSnapshot.NOTES_SCHEMA_VERSION, SyncSnapshot.TRACKING_SCORE_SCHEMA_VERSION)) {
				json.recoverJourneyRows(text)?.let {
					onPartial()
					return it
				}
			}
			Log.w(TAG, "Skipping unreadable remote snapshot")
			null
		}
	}

	// Reject foreign claims before timestamp arbitration, even when History sync is disabled.
	internal fun normalHistoryOnly(snapshot: SyncSnapshot): SyncSnapshot {
		val rows = snapshot.history.filter { it.space == 0 && it.mangaId == it.manga.id }
		if (rows.size == snapshot.history.size) return snapshot
		Log.w(TAG, "Skipped incompatible remote history rows: ${snapshot.history.size - rows.size}")
		return snapshot.copy(history = rows)
	}

	/** Serialized form with volatile per-sync fields zeroed, for an exact "did anything change?" compare. */
	private fun normalizedJson(snapshot: SyncSnapshot): String = json.encodeToString(
		SyncSnapshot.serializer(),
		snapshot.copy(deviceId = "", syncedAt = 0L).partitionFavouriteDeletions(),
	)

	/** Returns a copy with tombstones older than [TOMBSTONE_TTL_MS] dropped from the row sections. */
	private fun pruneTombstones(snapshot: SyncSnapshot, now: Long): SyncSnapshot {
		val cutoff = now - TOMBSTONE_TTL_MS
		// Stable identity tombstones are retained: an old/offline snapshot must never resurrect them.
		val categories = snapshot.categories
		val favourites = snapshot.favourites.filter { it.deletedAt == 0L || it.deletedAt >= cutoff }
		return snapshot.copy(categories = categories, favourites = favourites).resolveHistoryDeletions(cutoff)
	}

	private suspend fun gcOldTombstones(now: Long, historySynced: Boolean) {
		if (syncSettings.isDeletionSyncDisabled) {
			// These rows are the local-only "hidden" markers that stop a cloud pull from restoring an
			// item the user deliberately deleted on this device.
			return
		}
		val cutoff = now - TOMBSTONE_TTL_MS
		runCatchingCancellable {
			database.getFavouritesDao().gc(cutoff)
			database.getFavouriteCategoriesDao().gc(cutoff)
			if (historySynced) database.getHistoryDao().gc(cutoff)
		}.onFailure { Log.w(TAG, "local tombstone gc failed", it) }
	}

	suspend fun signOut() {
		// signOut + revokeAccess so the next sign-in shows the account chooser / consent again.
		auth.signOut()
		syncSettings.clearAccount()
	}

	// region snapshot building / merging

	/** See [SyncMerger.remapRemoteCategories] — rewrites remote category ids into the local id space. */
	private suspend fun remapRemoteCategories(remote: SyncSnapshot): SyncSnapshot {
		val (categories, favourites) = SyncMerger.remapRemoteCategories(
			remoteCategories = remote.categories,
			remoteFavourites = remote.favourites,
			localCategories = localCategories(),
			reservedIds = database.getFavouriteCategoriesDao().getAllIds().toHashSet(),
		)
		return if (categories === remote.categories && favourites === remote.favourites) {
			remote
		} else {
			remote.copy(categories = categories, favourites = favourites)
		}
	}

	private suspend fun buildMergedSnapshot(
		remote: SyncSnapshot?,
		config: SyncConfig,
		now: Long,
	): SyncSnapshot {
		val enabled = SyncContent.fromKeys(syncSettings.enabledContent)
		val favEnabled = SyncContent.FAVOURITES in enabled
		val histEnabled = SyncContent.HISTORY in enabled
		val propagateDeletions = !syncSettings.isDeletionSyncDisabled

		val favouriteState = if (favEnabled) SyncMerger.mergeFavouriteState(
			database.withTransaction {
				SyncSnapshot(
					categorySets = localCategorySets(), categories = localCategories(),
					favourites = localFavourites(database.getFavouritesDao().findAllForSync()),
				)
			},
			remote, propagateDeletions, database.getFavouriteCategoriesDao().getAllIds().toHashSet(),
		) else null
		val categories = favouriteState?.categories ?: remote?.categories.orEmpty()
		val favourites = favouriteState?.favourites ?: remote?.favourites.orEmpty()

		val history = if (histEnabled) {
			mergeHistoryForUpload(remote?.history.orEmpty(), propagateDeletions)
		} else {
			remote?.history.orEmpty()
		}
		val removed = if (SyncContent.BOOKMARKS in enabled && propagateDeletions) {
			SyncMerger.mergeBookmarkDeletions(localBookmarkDeletions(), remote?.normalBookmarkDeletions.orEmpty())
		} else remote?.normalBookmarkDeletions.orEmpty()
		val bookmarks = if (SyncContent.BOOKMARKS in enabled) {
			SyncMerger.mergeBookmarks(localBookmarks(), remote?.bookmarks.orEmpty(), removed)
		} else {
			remote?.bookmarks.orEmpty()
		}
		val scrobblings = if (SyncContent.TRACKING in enabled) {
			SyncMerger.mergeScrobblings(localScrobblings(), remote?.scrobblings.orEmpty())
		} else {
			remote?.scrobblings.orEmpty()
		}
		val tracks = if (SyncContent.FEED in enabled) {
			SyncMerger.mergeTracks(localTracks(), remote?.tracks.orEmpty())
		} else {
			remote?.tracks.orEmpty()
		}
		val feed = if (SyncContent.FEED in enabled) {
			val localFeedList = localFeed()
			// Only explicit Normal actions populate this ledger. Visibility loss is not deletion.
			val deletedHere = database.getTrackLogsDao().deletions().intersect(syncSettings.syncedNormalEvents)
			SyncMerger.mergeFeed(localFeedList, remote?.feed.orEmpty(), deletedHere, propagateDeletions)
		} else {
			remote?.feed.orEmpty()
		}
		val stats = if (SyncContent.STATS in enabled) {
			SyncMerger.mergeStats(localStats(), remote?.stats.orEmpty())
		} else {
			remote?.stats.orEmpty()
		}
		val readerJourney = if (SyncContent.STATS in enabled) {
			SyncMerger.mergeReaderJourney(localReaderJourney(), remote?.readerJourney.orEmpty())
		} else {
			remote?.readerJourney.orEmpty()
		}
		val readerAchievements = if (SyncContent.STATS in enabled) {
			SyncMerger.mergeReaderAchievements(localReaderAchievements(), remote?.readerAchievements.orEmpty())
		} else {
			remote?.readerAchievements.orEmpty()
		}
		return SyncSnapshot(
			deviceId = syncSettings.deviceId,
			syncedAt = now,
			categorySets = favouriteState?.sets ?: remote?.categorySets.orEmpty(),
			categories = categories,
			favourites = favourites,
			history = history,
			normalHistoryDeletions = remote?.normalHistoryDeletions.orEmpty(),
			bookmarks = bookmarks,
			normalNotes = remote?.normalNotes.orEmpty(),
			normalBookmarkDeletions = removed,
			scrobblings = scrobblings,
			tracks = tracks,
			feed = feed,
			stats = stats,
			readerJourney = readerJourney,
			readerAchievements = readerAchievements,
			config = config,
		)
	}

	private class ConfigMergeResult(val config: SyncConfig, val remoteWon: Boolean)

	/**
	 * Merges the config bundle. Two important safety properties:
	 *  1. A device with no baseline hash (never synced) is treated as having made NO local change, so
	 *     it ADOPTS any existing remote config instead of overwriting the cloud with local defaults —
	 *     this is the bug that wiped settings when signing in on a second device.
	 *  2. Additive sections (app settings, source settings, manga prefs) are unioned by key — they are
	 *     applied without clearing, keys accumulate across app versions, and an absent key just means
	 *     "no opinion". The reader tap grid is the exception; see [mergeReaderGrid].
	 *     Disabled sections dump empty locally and so pass remote through.
	 *
	 * The whole bundle still resolves by [SyncConfig.revision] (last-writer-wins) when both sides edited
	 * overlapping keys concurrently — a rare case given the multi-hour sync cadence.
	 */
	private suspend fun buildMergedConfig(
		remote: SyncConfig?,
		enabled: Set<SyncContent>,
		now: Long,
		onSkip: () -> Unit,
	): ConfigMergeResult {
		val settingsEnabled = SyncContent.SETTINGS in enabled
		val coversEnabled = SyncContent.CUSTOM_COVERS in enabled

		val local = dumpLocalConfig(enabled, onSkip)
		val currentHash = configContentHash(local)

		val hasBaseline = syncSettings.configHash != null
		val localChanged = hasBaseline && (settingsEnabled || coversEnabled) && currentHash != syncSettings.configHash
		val localRevision = if (localChanged) now else syncSettings.configRevision
		val remoteRevision = remote?.revision ?: -1L
		// Remote wins if it exists and either we made no deliberate local change (adopt the cloud) or
		// its revision is strictly newer. A tie with an unchanged local always goes to remote.
		val remoteWon = remote != null && (!localChanged || remoteRevision > localRevision)

		val merged = SyncConfig(
			revision = maxOf(localRevision, remoteRevision, 0L),
			// Both sides have already passed the same ownership check before choosing a winner.
			settings = mergeConfigMap(local.settings, remote?.settings, remoteWon),
			readerGrid = mergeReaderGrid(local.readerGrid, remote?.readerGrid, remoteWon),
			sourceSettings = mergeConfigList(local.sourceSettings, remote?.sourceSettings, remoteWon) { it.source },
			mangaPrefs = mergeConfigList(local.mangaPrefs, remote?.mangaPrefs, remoteWon) { it.mangaId },
		)
		return ConfigMergeResult(merged, remoteWon)
	}

	private suspend fun dumpLocalConfig(enabled: Set<SyncContent>, onSkip: () -> Unit = {}): SyncConfig {
		val settingsEnabled = SyncContent.SETTINGS in enabled
		val coversEnabled = SyncContent.CUSTOM_COVERS in enabled
		return SyncConfig(
			revision = 0L,
			settings = if (settingsEnabled) dumpAppSettings(onSkip) else emptyMap(),
			readerGrid = if (settingsEnabled) dumpReaderGrid() else emptyMap(),
			sourceSettings = if (settingsEnabled) dumpSourceSettings() else emptyList(),
			mangaPrefs = if (coversEnabled) dumpMangaPrefs() else emptyList(),
		)
	}

	/** Union of two maps; the winning side overrides on a shared key. A null remote yields local as-is. */
	private fun <V> mergeConfigMap(local: Map<String, V>, remote: Map<String, V>?, remoteWon: Boolean): Map<String, V> {
		if (remote == null) return local
		val out = LinkedHashMap<String, V>(local.size + remote.size)
		if (remoteWon) {
			out.putAll(local)
			out.putAll(remote)
		} else {
			out.putAll(remote)
			out.putAll(local)
		}
		return out
	}

	/**
	 * The tap grid is the one config section stored as a whole: applying it wipes the prefs file and
	 * writes the bundle verbatim, and turning an area off *removes* its key (`putString(key, null)` is
	 * a delete). So a missing key means "the user disabled this area", not "no opinion" — unioning it
	 * like [mergeConfigMap] resurrects every area that was ever turned on, which is how tap actions
	 * crawled back to their defaults a sync or two after being changed. Take the winner's bundle whole.
	 *
	 * An empty side carries no data at all (settings sync off, or a remote written before tap-grid sync
	 * existed) and passes the other side through — a local grid always has at least its `_init` marker.
	 */
	private fun mergeReaderGrid(
		local: Map<String, BackupPrimitive>,
		remote: Map<String, BackupPrimitive>?,
		remoteWon: Boolean,
	): Map<String, BackupPrimitive> = when {
		remote.isNullOrEmpty() -> local
		local.isEmpty() -> remote
		remoteWon -> remote
		else -> local
	}

	/** Union of two lists keyed by [key]; the winning side overrides on a shared key. */
	private inline fun <T, K> mergeConfigList(
		local: List<T>,
		remote: List<T>?,
		remoteWon: Boolean,
		key: (T) -> K,
	): List<T> {
		if (remote == null) return local
		val out = LinkedHashMap<K, T>(local.size + remote.size)
		val first = if (remoteWon) local else remote
		val second = if (remoteWon) remote else local
		for (item in first) out[key(item)] = item
		for (item in second) out[key(item)] = item
		return out.values.toList()
	}

	// endregion

	// region apply to DB

	internal suspend fun favouriteVersions() = database.getFavouritesDao().findAllForSync()
		.associateBy { it.mangaId to it.categoryId }

	internal suspend fun applyToDatabase(
		candidate: SyncSnapshot,
		remoteConfigWon: Boolean,
		enabled: Set<SyncContent>,
		baseline: Map<Pair<Long, Long>, FavouriteEntity>? = null,
		onSkip: () -> Unit = {},
	): SyncSnapshot {
		var merged = if (SyncContent.FAVOURITES in enabled) {
			val typesToApply = LinkedHashMap<Long, FavouriteContentType>()
			val applied = PrivateFavouritesIsolation.withConditionalSearchVisibilityMutation { beginMutation ->
				database.withTransaction {
					val dao = database.getFavouriteCategorySetsDao()
					// Re-read inside the write transaction: a local edit or a Private insert may have happened
					// while Drive was in flight. Reserve those IDs and keep newer local category state.
					val preserveLocalDeletions = syncSettings.isDeletionSyncDisabled
					val currentSets = localCategorySets()
					val currentCategories = localCategories()
					val locallyDeletedCategories = if (preserveLocalDeletions) currentCategories
						.filter { it.deletedAt != 0L }.mapTo(HashSet()) { it.categoryId } else emptySet()
					val currentFavourites = favouriteVersions()
					val (isolated, cache, blocked) = database.driveExportOwners()
					val safe = candidate.scrubPrivateOnly(isolated, cache, blocked, onSkip)
					// A membership may have moved to another category or been restored with the
					// original creation time. No remote clock can order those local transitions.
					val edited = changedFavouriteKeys(baseline, currentFavourites)
					val localChanges = localFavourites(edited.mapNotNull(currentFavourites::get), isolated)
					val locallyDeletedFavourites = if (preserveLocalDeletions) currentFavourites.values
						.filter { it.deletedAt != 0L }.mapTo(HashSet()) { it.mangaId to it.categoryId } else emptySet()
					val state = SyncMerger.mergeFavouriteState(
						SyncSnapshot(categorySets = currentSets, categories = currentCategories, favourites = localChanges),
						safe, !preserveLocalDeletions, database.getFavouriteCategoriesDao().getAllIds().toHashSet(),
						locallyEdited = edited,
					)
					val locallyDeletedSetKeys = if (preserveLocalDeletions) currentSets.filter { it.deletedAt != 0L }.mapTo(HashSet()) { it.syncKey } else emptySet()
					for (set in state.sets) {
						val existing = dao.findSetByKey(set.syncKey, 0)
						if (existing == null || (set.deletedAt == 0L && set.syncKey !in locallyDeletedSetKeys)) dao.upsert(set.toEntity(existing?.setId ?: 0))
					}
					for (category in state.categories) {
						if (category.categoryId in locallyDeletedCategories) continue
						var target = checkNotNull(dao.findSetByKey(category.setSyncKey, 0))
						var updatedAt = category.updatedAt
						if (category.deletedAt == 0L && target.deletedAt != 0L) {
							target = checkNotNull(dao.getSets(0).firstOrNull())
							updatedAt = maxOf(updatedAt, System.currentTimeMillis()) + 1
						}
						database.getFavouriteCategoriesDao().upsert(category.toEntity())
						dao.assign(FavouriteCategorySetAssignmentEntity(category.categoryId.toLong(), target.setId, category.syncKey, updatedAt))
						category.contentType?.let { type -> FavouriteContentType.entries.firstOrNull { it.name == type }?.let { typesToApply[category.categoryId.toLong()] = it } }
					}
					for (set in state.sets.filter { it.deletedAt != 0L }) {
						val existing = dao.findSetByKey(set.syncKey, 0)
						dao.upsert(set.toEntity(existing?.setId ?: 0))
					}
					val categoryIds = state.categories.mapTo(HashSet()) { it.categoryId.toLong() }
					for (favourite in state.favourites) {
						require(favourite.categoryId in categoryIds) { "Unmapped Normal sync membership" }
						val key = favourite.mangaId to favourite.categoryId
						if (key in edited || key in locallyDeletedFavourites || favourite.categoryId.toInt() in locallyDeletedCategories) continue
						// Only a real membership transition needs a new Search visibility revision.
						val existing = currentFavourites[key]
						if (favourite.manga == null) {
							// A deletion applies only to an existing older Normal membership.
							if (existing == null || maxOf(existing.createdAt, existing.deletedAt) >= favourite.deletedAt) continue
							if (existing.deletedAt == 0L) beginMutation()
							database.getFavouritesDao().upsert(existing.copy(deletedAt = favourite.deletedAt))
							continue
						}
						val wasActive = existing?.deletedAt == 0L
						if (wasActive != (favourite.deletedAt == 0L)) beginMutation()
						upsertManga(favourite.manga)
						database.getFavouritesDao().upsert(favourite.toEntity())
					}
					// Use the reconciled snapshot for upload. Local-only deletions still leave
					// existing cloud rows alone when deletion propagation is disabled.
					safe.copy(categorySets = state.sets, categories = state.categories, favourites = state.favourites)
				}
			}
			for ((id, type) in typesToApply) contentTypeStore.setCategoryType(id, type)
			applied
		} else candidate
		if (SyncContent.NOTES in enabled) {
			merged = database.withTransaction {
				val dao = database.getReadingNotesDao()
				val blocked = database.getMangaDao().personalBlockedIds().toSet()
				val safe = merged.normalPersonalOnly(blocked, onSkip)
				val propagate = !syncSettings.isDeletionSyncDisabled
				for (entry in safe.normalNotes) {
					if (propagate || entry.text != null) dao.restore(entry.toEntity(0))
				}
				val notes = dao.normalSnapshot().map(::ReadingNoteBackup)
				safe.copy(normalNotes = if (propagate) notes else {
					mergeNormalNotes(notes.filter { it.text != null } + safe.normalNotes)
				})
			}
		}
		if (SyncContent.HISTORY in enabled) {
			merged = merged.resolveHistoryDeletions()
			merged = database.withTransaction {
				val dao = database.getHistoryDao()
				val propagate = !syncSettings.isDeletionSyncDisabled
				if (propagate) for ((id, stamp) in merged.normalHistoryDeletions) {
					dao.applyNormalDeletion(id, stamp)
				}
				val accepted = ArrayList<SyncHistory>(merged.history.size)
				for (entry in merged.history) {
					if (!propagate && (entry.deletedAt != 0L || dao.findIncludingDeleted(entry.mangaId, 0)?.deletedAt?.let { it != 0L } == true)) {
						accepted += entry
					} else if (dao.upsertForSync(entry.toEntity()) { upsertManga(entry.manga) }) {
						accepted += entry
					} else {
						// A local read or removal won while the snapshot was in flight.
						val current = dao.findIncludingDeleted(entry.mangaId, 0) ?: continue
						accepted += SyncHistory(current, entry.manga)
					}
				}
				merged.copy(history = accepted)
			}
		}
		if (SyncContent.BOOKMARKS in enabled) {
			merged = database.withTransaction {
				val dao = database.getBookmarksDao()
				val blocked = database.getMangaDao().personalBlockedIds().toSet()
				val safe = merged.normalPersonalOnly(blocked, onSkip)
				val propagate = !syncSettings.isDeletionSyncDisabled
				val removed = if (propagate) SyncMerger.mergeBookmarkDeletions(
					localBookmarkDeletions().filterKeys { it !in blocked }, safe.normalBookmarkDeletions,
				) else safe.normalBookmarkDeletions
				if (propagate) for ((id, pages) in removed) for ((page, time) in pages) {
					if (time <= 0) continue
					dao.recordDeletion(BookmarkDeletion(id, page, 0, time))
					val row = dao.findForMangaPage(id, page, 0) ?: continue
					if (maxOf(row.updatedAt, row.createdAt) <= time) dao.delete(row)
				}
				// Re-read inside the write transaction: a removal or edit can race the network.
				val marks = SyncMerger.mergeBookmarks(localBookmarks(), safe.bookmarks, removed)
				for (group in marks) {
					upsertManga(group.manga)
					dao.restore(group.bookmarks.map { it.toEntity() }, 0)
				}
				safe.copy(bookmarks = marks, normalBookmarkDeletions = removed)
			}
		}
		if (SyncContent.FEED in enabled) {
			for (track in merged.tracks) {
				runCatchingCancellable {
					database.withTransaction {
						val dao = database.getTracksDao()
						if (!track.isNormal() || !dao.canExport(track.mangaId)) return@withTransaction
						if (dao.find(track.mangaId)?.feedSpace == 1) return@withTransaction
						upsertManga(track.manga)
						dao.upsert(track.toEntity())
					}
				}
			}
			applyFeed(merged.feed)
		}
		if (SyncContent.TRACKING in enabled) {
			for (entry in merged.scrobblings) {
				runCatchingCancellable {
					database.withTransaction {
						if (database.getMangaDao().blocksPersonalData(entry.mangaId)) onSkip()
						else database.getScrobblingDao().restoreProgress(entry.toEntity(acceptScore = true))
					}
				}
			}
		}
		if (SyncContent.STATS in enabled) {
			// Sessions have a manga parent. A Private visit cannot activate Normal statistics.
			for (entry in merged.stats) {
				runCatchingCancellable { database.getStatsDao().upsert(entry.toEntity()) }
			}
		}
		if (SyncContent.STATS in enabled) {
			database.withTransaction {
				val journeyDao = database.getReaderJourneyDao()
				journeyDao.mergeChapterAwards(merged.readerJourney.map { it.toEntity() })
				for (entry in merged.readerAchievements) journeyDao.mergeAchievement(entry.toEntity())
				journeyDao.rebuildProfileFromLedger()
			}
		}
		// Apply config locally only when the remote bundle won the merge; otherwise local already holds
		// the newest config. We apply the MERGED config (not raw remote) so locally-unique keys survive.
		if (remoteConfigWon) {
			merged.config?.let { applyConfig(it, enabled, onSkip) }
		}
		return merged
	}

	private suspend fun applyConfig(config: SyncConfig, enabled: Set<SyncContent>, onSkip: () -> Unit) {
		if (SyncContent.SETTINGS in enabled) {
			database.withTransaction {
				val dao = database.getMangaDao()
				appSettings.restoreNormalSettings(config.settings, dao.privateOnlyExportIds().toSet(), dao.personalBlockedIds().toSet(), onSkip)
			}
			tapGridSettings.upsertAll(config.readerGrid.mapValues { it.value.rawValue() })
			applySourceSettings(config.sourceSettings)
		}
		if (SyncContent.CUSTOM_COVERS in enabled) {
			for (pref in config.mangaPrefs) {
				if (database.getMangaDao().blocksPersonalData(pref.mangaId)) {
					onSkip()
					continue
				}
				val currentCover = database.getPreferencesDao().find(pref.mangaId)?.coverUrlOverride
				val resolvedCover = when {
					pref.coverData != null -> coverCodec.materialize(
						mangaId = pref.mangaId,
						coverData = pref.coverData,
						coverFileExtension = pref.coverFileExtension,
						previousUrl = null,
					) ?: currentCover

					coverCodec.isPortableCoverUrl(pref.coverUrlOverride) -> pref.coverUrlOverride
					// Schema-1 snapshots only contain the source device's local file URI. Do not
					// replace a working local cover with that unusable path.
					else -> currentCover
				}
				database.withTransaction {
					if (database.getMangaDao().blocksPersonalData(pref.mangaId)) onSkip()
					else database.getPreferencesDao().upsert(pref.toEntity(resolvedCover))
				}
			}
		}
	}

	private suspend fun holdLegacyFeed(snapshot: SyncSnapshot) {
		val dao = database.getTrackLogsDao()
		val legacy = snapshot.schemaVersion < SyncSnapshot.FEED_SCHEMA_VERSION
		snapshot.feed.forEachIndexed { i, row ->
			if (legacy || !row.isNormal()) dao.hold(HeldFeedRow.archive("log", i, json.encodeToString(SyncFeedEntry.serializer(), row)))
		}
		snapshot.tracks.forEachIndexed { i, row ->
			if (legacy || !row.isNormal()) dao.hold(HeldFeedRow.archive("track", i, json.encodeToString(SyncTrack.serializer(), row)))
		}
	}

	private suspend fun applyFeed(feed: List<SyncFeedEntry>) {
		val dao = database.getTrackLogsDao()
		val baseline = syncSettings.syncedNormalEvents
		for (entry in feed) {
			runCatchingCancellable {
				database.withTransaction {
					if (!entry.isNormal() || !database.getTracksDao().canExport(entry.mangaId)) return@withTransaction
					// A user can clear the Feed between two entries in this batch.
					if (entry.eventId in baseline && dao.wasDeleted(entry.eventId)) return@withTransaction
					val existing = dao.findEvent(entry.eventId)
					if (existing == null) {
						if (dao.physicalSize() >= 120) return@withTransaction
						upsertManga(entry.manga)
						dao.insert(entry.toEntity())
					} else if (existing.space == 0 && existing.mangaId == entry.mangaId && !entry.isUnread) {
						dao.markLogAsRead(existing.id, entry.space)
					}
				}
			}
		}
	}

	private suspend fun upsertManga(manga: MangaBackup) {
		if (database.getMangaDao().blocksPersonalData(manga.id)) return
		val tags = manga.tags.map { it.toEntity() }
		if (tags.isNotEmpty()) {
			database.getTagsDao().upsert(tags)
		}
		database.getMangaDao().upsert(manga.toEntity(), tags)
	}

	private suspend fun applySourceSettings(list: List<SourceSettingsBackup>) {
		val knownSources = database.getSourcesDao().findAll().mapTo(HashSet()) { it.source }
		for (entry in list) {
			if (entry.source !in knownSources) {
				Log.d(TAG, "sync: skipping source settings for '${entry.source}' — source not installed")
				continue
			}
			val prefsName = SourceSettings.getStorageName(entry.source)
			val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
			prefs.edit {
				entry.values.forEach { (key, primitive) ->
					when (primitive) {
						is BackupPrimitive.StringValue -> putString(key, primitive.value)
						is BackupPrimitive.BoolValue -> putBoolean(key, primitive.value)
						is BackupPrimitive.IntValue -> putInt(key, primitive.value)
						is BackupPrimitive.LongValue -> putLong(key, primitive.value)
						is BackupPrimitive.FloatValue -> putFloat(key, primitive.value)
						is BackupPrimitive.StringSetValue -> putStringSet(key, primitive.value)
					}
				}
			}
		}
	}

	// endregion

	// region local readers

	internal suspend fun localCategorySets(): List<SyncCategorySet> =
		database.getFavouriteCategorySetsDao().getSetsForSync(0).map(::SyncCategorySet)

	internal suspend fun localCategories(): List<SyncCategory> = database.withTransaction {
		val dao = database.getFavouriteCategorySetsDao()
		val assignments = dao.getAssignments(0).associateBy { it.categoryId }
		val sets = dao.getSetsForSync(0).associateBy { it.setId }
		database.getFavouriteCategoriesDao().findAllForSync().map { entity ->
			val assignment = checkNotNull(assignments[entity.categoryId.toLong()])
			SyncCategory(entity).copy(syncKey = assignment.categorySyncKey, setSyncKey = checkNotNull(sets[assignment.setId]).syncKey, updatedAt = assignment.updatedAt,
				contentType = if (contentTypeStore.isCategoryForType(entity.categoryId.toLong(), FavouriteContentType.NOVEL)) FavouriteContentType.NOVEL.name else FavouriteContentType.MANGA.name)
		}
	}

	private suspend fun localFavourites(
		rows: List<FavouriteEntity>,
		isolated: Set<Long> = emptySet(),
	): List<SyncFavourite> {
		val mangaCache = HashMap<Long, MangaBackup>()
		return rows.mapNotNull { entity ->
			if (entity.mangaId in isolated) {
				if (entity.deletedAt == 0L) return@mapNotNull null
				return@mapNotNull SyncFavourite(entity.mangaId, entity.categoryId, 0, false, 0, entity.deletedAt, null)
			}
			val manga = mangaCache.getOrPut(entity.mangaId) {
				database.getMangaDao().find(entity.mangaId)?.toBackup() ?: return@mapNotNull null
			}
			SyncFavourite(entity, manga)
		}
	}

	internal suspend fun mergeHistoryForUpload(remote: List<SyncHistory>, propagateDeletions: Boolean): List<SyncHistory> {
		// Local-only deletion must not discard a remote tombstone and republish an older visit.
		val local = localHistory()
		return SyncMerger.mergeHistory(if (propagateDeletions) local else local.filter { it.deletedAt == 0L }, remote)
	}

	private suspend fun localHistory(): List<SyncHistory> {
		val mangaCache = HashMap<Long, MangaBackup>()
		return database.getHistoryDao().findAllForSync().mapNotNull { entity ->
			if (entity.space != 0) return@mapNotNull null
			val manga = mangaCache.getOrPut(entity.mangaId) {
				database.getMangaDao().find(entity.mangaId)?.toBackup() ?: run {
					Log.w(TAG, "sync: skipping history(mangaId=${entity.mangaId}) — manga row missing")
					return@mapNotNull null
				}
			}
			SyncHistory(entity, manga)
		}
	}

	private suspend fun localBookmarkDeletions() = database.getBookmarksDao().normalDeletions()
		.groupBy { it.mangaId }.mapValues { (_, rows) -> rows.associate { it.pageId to it.deletedAt } }

	private suspend fun localBookmarks(): List<BookmarkBackup> =
		database.getBookmarksDao().dump().toList().map { (manga, items) -> BookmarkBackup(manga, items) }

	private suspend fun localScrobblings(): List<ScrobblingBackup> =
		database.getScrobblingDao().dumpEnabled().toList().map(::ScrobblingBackup)

	private suspend fun localStats(): List<StatsBackup> =
		database.getStatsDao().dumpEnabled().toList().map(::StatsBackup)

	private suspend fun localReaderJourney(): List<ReaderJourneyBackup> =
		database.getReaderJourneyDao().normalAwardsForExport().map(::ReaderJourneyBackup)

	private suspend fun localReaderAchievements(): List<ReaderAchievementBackup> =
		database.getReaderJourneyDao().getAllAchievements().map(::ReaderAchievementBackup)

	private suspend fun localTracks(): List<SyncTrack> {
		val mangaCache = HashMap<Long, MangaBackup>()
		return database.getTracksDao().findAllForSync().mapNotNull { entity ->
			val manga = mangaCache.getOrPut(entity.mangaId) {
				database.getMangaDao().find(entity.mangaId)?.toBackup() ?: run {
					Log.w(TAG, "sync: skipping track(mangaId=${entity.mangaId}) — manga row missing")
					return@mapNotNull null
				}
			}
			SyncTrack(entity, manga)
		}
	}

	private suspend fun localFeed(): List<SyncFeedEntry> {
		val mangaCache = HashMap<Long, MangaBackup>()
		return database.getTrackLogsDao().findAllForSync().mapNotNull { entity ->
			val manga = mangaCache.getOrPut(entity.mangaId) {
				database.getMangaDao().find(entity.mangaId)?.toBackup() ?: run {
					Log.w(TAG, "sync: skipping feed entry(id=${entity.id}) — manga row missing")
					return@mapNotNull null
				}
			}
			SyncFeedEntry(entity, manga)
		}
	}

	private fun MangaWithTags.toBackup(): MangaBackup = MangaBackup(this)

	private suspend fun dumpAppSettings(onSkip: () -> Unit): Map<String, BackupPrimitive> {
		val dao = database.getMangaDao()
		return appSettings.getAllValues().toSortedMap().mapNotNullValuesToBackup()
			.normalAppSettings(dao.privateOnlyExportIds().toSet(), dao.personalBlockedIds().toSet(), onSkip)
	}

	private fun dumpReaderGrid(): Map<String, BackupPrimitive> =
		tapGridSettings.getAllValues().toSortedMap().mapNotNullValuesToBackup()

	private suspend fun dumpSourceSettings(): List<SourceSettingsBackup> {
		val sources = database.getSourcesDao().findAll()
		val result = ArrayList<SourceSettingsBackup>(sources.size)
		for (source in sources.sortedBy { it.source }) {
			val prefsName = SourceSettings.getStorageName(source.source)
			val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
			val values = prefs.all.toSortedMap().mapNotNullValuesToBackup()
			if (values.isNotEmpty()) {
				result += SourceSettingsBackup(source = source.source, values = values)
			}
		}
		return result
	}

	private suspend fun dumpMangaPrefs(): List<SyncMangaPrefs> =
		database.getPreferencesDao().getOverrides().sortedBy { it.mangaId }.map { entity ->
			val cover = coverCodec.read(entity.coverUrlOverride)
			SyncMangaPrefs(
				entity = entity,
				coverData = cover?.data,
				coverFileExtension = cover?.extension,
			)
		}

	private fun Map<String, *>.mapNotNullValuesToBackup(): Map<String, BackupPrimitive> {
		val out = LinkedHashMap<String, BackupPrimitive>(size)
		for ((key, value) in this) {
			BackupPrimitive.of(value)?.let { out[key] = it }
		}
		return out
	}

	private fun configContentHash(config: SyncConfig): String {
		val normalized = SyncConfig(
			revision = 0L,
			settings = config.settings.toSortedMap(),
			readerGrid = config.readerGrid.toSortedMap(),
			sourceSettings = config.sourceSettings.sortedBy { it.source },
			mangaPrefs = config.mangaPrefs.sortedBy { it.mangaId },
		)
		return json.encodeToString(SyncConfig.serializer(), normalized).hashCode().toString()
	}

	// endregion

	/** Lightweight probe to read just the schema version before attempting a full decode. */
	@Serializable
	private class SchemaProbe(@SerialName("schema") val schemaVersion: Int = 0)

	private companion object {

		const val TAG = "GDriveSync"

		/**
		 * How long soft-deleted rows (tombstones) are retained in the snapshot and locally before being
		 * garbage-collected. Must comfortably exceed the longest realistic gap between a device's syncs
		 * so every device sees a deletion before its tombstone is dropped; a device offline longer than
		 * this may resurrect an item it never learned was deleted (the accepted trade-off for bounding
		 * the file size).
		 */
		const val TOMBSTONE_TTL_MS = 60L * 24 * 60 * 60 * 1000 // 60 days

		/** Max times to re-merge when another device writes the file mid-sync, before a best-effort write. */
		const val MAX_CONFLICT_RETRIES = 3
	}
}

// A history GC can move evidence between the two lookups. Read them at the same instant.
internal suspend fun MangaDatabase.driveExportOwners() = withTransaction {
	val dao = getMangaDao()
	Triple(dao.privateOnlyExportIds().toSet(), dao.privateCacheOnlyIds().toSet(), dao.personalBlockedIds().toSet())
}
