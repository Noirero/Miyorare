package org.koitharu.kotatsu.backup.local.data

import org.koitharu.kotatsu.backup.local.data.model.ReadingNoteBackup
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import androidx.core.content.edit
import androidx.room.withTransaction
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.serializer
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.RestoreWriteState
import org.koitharu.kotatsu.backup.local.data.model.BackupIndex
import org.koitharu.kotatsu.backup.local.data.model.BackupPrimitive
import org.koitharu.kotatsu.backup.local.data.model.BookmarkBackup
import org.koitharu.kotatsu.backup.local.data.model.CategorySetBackup
import org.koitharu.kotatsu.backup.local.data.model.DownloadPathHintBackup
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetAssignmentEntity
import org.koitharu.kotatsu.favourites.domain.CategorySetIdentity
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity
import org.koitharu.kotatsu.favourites.data.ensureCategorySets
import org.koitharu.kotatsu.backup.local.data.model.CategoryBackup
import org.koitharu.kotatsu.backup.local.data.model.ChapterBackup
import org.koitharu.kotatsu.backup.local.data.model.FavouriteBackup
import org.koitharu.kotatsu.backup.local.data.model.HistoryBackup
import org.koitharu.kotatsu.backup.local.data.model.LibraryGroupBackup
import org.koitharu.kotatsu.backup.local.data.model.LegacyJourneyBackup
import org.koitharu.kotatsu.backup.local.data.model.MangaBackup
import org.koitharu.kotatsu.backup.local.data.model.MangaPrefsBackup
import org.koitharu.kotatsu.backup.local.data.model.MangaWithChaptersBackup
import org.koitharu.kotatsu.backup.local.data.model.PrivateCategoryBackup
import org.koitharu.kotatsu.backup.local.data.model.PrivateFavouriteItemBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderAchievementBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderJourneyBackup
import org.koitharu.kotatsu.backup.local.data.model.ScrobblingBackup
import org.koitharu.kotatsu.backup.local.data.model.SourceBackup
import org.koitharu.kotatsu.backup.local.data.model.SourceSettingsBackup
import org.koitharu.kotatsu.backup.local.data.model.StatsBackup
import org.koitharu.kotatsu.backup.local.domain.BackupSection
import org.koitharu.kotatsu.backup.local.domain.CustomCoverCodec
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.domain.maintenance.DownloadMaintenanceUseCase
import org.koitharu.kotatsu.download.domain.maintenance.DownloadPathHint
import java.io.File
import org.koitharu.kotatsu.core.prefs.SourceSettings
import org.koitharu.kotatsu.core.util.CompositeResult
import org.koitharu.kotatsu.core.util.progress.Progress
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.history.data.HISTORY_OWNER_CONFLICT
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.history.data.canImportOver
import org.koitharu.kotatsu.stats.data.preparePendingStats
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.data.TapGridSettings
import org.koitharu.kotatsu.sync.data.model.SyncFeedEntry
import org.koitharu.kotatsu.sync.data.model.SyncMangaPrefs
import org.koitharu.kotatsu.sync.data.model.SyncTrack
import org.koitharu.kotatsu.tracker.data.HeldFeedRow
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.StringWriter
import java.math.BigDecimal
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import org.koitharu.kotatsu.backup.local.data.model.ChapterRatingBackup
import org.koitharu.kotatsu.details.data.ChapterRatingEntity

internal enum class PrivateRestoreStage(val titleRes: Int, val countRes: Int? = null) {
	READING_ARCHIVE(R.string.private_zip_stage_reading),
	CHECKING_ACCESS(R.string.private_zip_stage_checking),
	RESTORING_SETS(R.string.private_zip_stage_sets, R.string.private_zip_progress_sets),
	RESTORING_CATEGORIES(R.string.private_zip_stage_categories, R.string.private_zip_progress_categories),
	RESTORING_TITLES(R.string.private_zip_stage_titles, R.string.private_zip_progress_titles),
	RESTORING_GROUPS(R.string.private_zip_stage_groups, R.string.private_zip_progress_groups),
}

internal data class PrivateRestoreProgress(
	val stage: PrivateRestoreStage,
	val processed: Int = 0,
	val total: Int? = null,
)

internal suspend fun PrivateFavouritesSecurityStore.Change.requireRestoreAccess() {
	currentCoroutineContext().ensureActive()
	if (!isValid()) throw CancellationException("Private restore access expired")
}

@Reusable
class LocalBackupRepository @Inject constructor(
	@ApplicationContext private val context: Context,
	private val database: MangaDatabase,
	private val settings: AppSettings,
	private val tapGridSettings: TapGridSettings,
	private val coverCodec: CustomCoverCodec,
	private val libraryGroupBackupCodec: LibraryGroupBackupCodec,
	private val privateFavouritesSecurity: PrivateFavouritesSecurityStore,
	private val favouriteContentTypeStore: FavouriteContentTypeStore,
	private val downloadDestinations: DownloadDestinationStore,
	private val downloadMaintenance: DownloadMaintenanceUseCase,
	private val trackerProgress: RestoredTrackerProgress,
) {

	private val json = Json {
		allowSpecialFloatingPointValues = true
		coerceInputValues = true
		encodeDefaults = true
		ignoreUnknownKeys = true
		useAlternativeNames = false
		classDiscriminator = "_t"
	}

	/** Returns whether the selected sections omitted personal data with no safe owner. */
	suspend fun createBackup(
		output: ZipOutputStream,
		progress: FlowCollector<Progress>?,
		sections: Set<BackupSection> = BackupSection.entries.toSet(),
		exportLegacyJourney: (() -> Boolean)? = null,
		privateNotesAccess: BookmarkAccess? = null,
		onNormalRatingsSkipped: (Int) -> Unit = {},
	): Boolean {
		privateNotesAccess?.requirePrivateNoteExport()
		require(BackupSection.FAVOURITES !in sections || BackupSection.CATEGORIES in sections) {
			"Favourites backup requires Categories so category-to-manga identity can be remapped safely"
		}
		// Large backups are CPU-bound on JSON deflate long before storage throughput becomes the limit.
		// BEST_SPEED keeps the ZIP format fully compatible while avoiding expensive default compression.
		output.setLevel(Deflater.BEST_SPEED)
		val selectedSections = BackupSection.entries.filter { it == BackupSection.INDEX || it in sections }
		// Snapshot this privacy choice once. A switch change while a backup is running must not make
		// the ZIP metadata disagree with the payload that is actually written.
		val includePrivateFavourites = privateFavouritesSecurity.includePrivateInBackup
		var skipped = database.getMangaDao().skipsPersonalData(
			bookmarks = BackupSection.BOOKMARKS in sections,
			annotations = BackupSection.CHAPTERS in sections,
			tracking = BackupSection.SCROBBLING in sections,
			preferences = BackupSection.MANGA_PREFS in sections,
			overrides = false,
			privateAnnotations = includePrivateFavourites,
		)
		progress?.emit(Progress.INDETERMINATE)
		var commonProgress = Progress(0, selectedSections.size + if (includePrivateFavourites) 1 else 0)
		var exportedNormalCategoryIds = emptySet<Long>()
		val exportedNormalMangaIds = HashSet<Long>()
		for (section in selectedSections) {
			when (section) {
				BackupSection.INDEX -> {
					output.writeJsonArray(
						section = BackupSection.INDEX,
						data = flowOf(BackupIndex()),
						serializer = serializer(),
					)
					// A tiny Miyorare-only metadata entry immediately after INDEX lets the restore dialog
					// discover Private availability without walking/decompressing a very large library ZIP.
					// Older backups do not have this marker and are still supported by a full entry scan.
					output.writeMiyorareMetadata(includePrivateFavourites || privateNotesAccess != null)
				}

				BackupSection.HISTORY -> output.writeJsonArray(
					section = BackupSection.HISTORY,
					data = database.getHistoryDao().dump().filter { it.history.space == 0 }.map(::HistoryBackup),
					serializer = serializer(),
				)

				BackupSection.CATEGORIES -> {
					val state = categoryBackupState(FavouriteSpace.NORMAL)
					val sets = state.sets
					val setKeys = state.setKeys
					val assignments = state.assignments
					exportedNormalCategoryIds = state.categoryIds
					output.putNextEntry(ZipEntry(CATEGORY_SETS_ENTRY))
					json.encodeToStream(serializer<List<CategorySetBackup>>(), sets.map(::CategorySetBackup), output)
					output.closeEntry()
					output.writeJsonArray(
						section = BackupSection.CATEGORIES,
						data = state.categories.asFlow().map { category ->
							val assignment = checkNotNull(assignments[category.categoryId.toLong()])
							CategoryBackup(category, categoryContentType(category.categoryId.toLong()), assignment.categorySyncKey, checkNotNull(setKeys[assignment.setId]))
						},
						serializer = serializer(),
					)
				}


				BackupSection.FAVOURITES -> output.writeJsonArray(
					section = BackupSection.FAVOURITES,
					data = database.getFavouritesDao().dump().map(::FavouriteBackup).filter { it.categoryId in exportedNormalCategoryIds }
						.onEach { exportedNormalMangaIds += it.mangaId },
					serializer = serializer(),
				)

				BackupSection.LIBRARY_GROUPS -> output.writeJsonArray(
					section = BackupSection.LIBRARY_GROUPS,
					data = libraryGroupBackupCodec.dump(FavouriteSpace.NORMAL),
					serializer = serializer(),
				)

				BackupSection.BOOKMARKS -> output.writeJsonArray(
					section = BackupSection.BOOKMARKS,
					data = database.getBookmarksDao().dump().map { (manga, bookmarks) ->
						BookmarkBackup(manga, bookmarks)
					},
					serializer = serializer(),
				)

				BackupSection.SETTINGS -> output.writeJsonObject(
					section = BackupSection.SETTINGS,
					data = dumpAppSettings { skipped = true },
					serializer = serializer(),
				)

				BackupSection.SETTINGS_READER_GRID -> output.writeJsonObject(
					section = BackupSection.SETTINGS_READER_GRID,
					data = dumpReaderGridSettings(),
					serializer = serializer(),
				)

				BackupSection.SOURCES -> output.writeJsonArray(
					section = BackupSection.SOURCES,
					data = database.getSourcesDao().dumpEnabled().map(::SourceBackup),
					serializer = serializer(),
				)

				BackupSection.SOURCE_SETTINGS -> output.writeJsonArray(
					section = BackupSection.SOURCE_SETTINGS,
					data = dumpSourceSettings().asFlow(),
					serializer = serializer(),
				)

				BackupSection.SCROBBLING -> output.writeJsonArray(
					section = BackupSection.SCROBBLING,
					data = database.getScrobblingDao().dumpEnabled().map(::ScrobblingBackup),
					serializer = serializer(),
				)

				BackupSection.STATS -> {
					output.writeJsonArray(
						section = BackupSection.STATS,
						data = database.getStatsDao().dumpEnabled().map(::StatsBackup),
						serializer = serializer(),
					)
					output.writeReaderJourney(exportLegacyJourney)
					output.writeReaderAchievements()
				}

				BackupSection.CHAPTERS -> output.writeJsonArray(
					section = BackupSection.CHAPTERS,
					data = dumpMangaChapters(),
					serializer = serializer(),
				)

				BackupSection.FEED -> output.writeFeed()

				BackupSection.MANGA_PREFS -> output.writeJsonArray(
					section = BackupSection.MANGA_PREFS,
					data = dumpMangaPrefs(),
					serializer = serializer(),
				)
			}
			progress?.emit(commonProgress)
			commonProgress++
		}
		// Private metadata is never mixed into the legacy sections. When opt-in is off this ZIP has
		// no private entry at all, so even category names cannot leak into a routine local backup.
		var exportedPrivateMangaIds = emptySet<Long>()
		if (includePrivateFavourites) {
			exportedPrivateMangaIds = output.writePrivateFavourites()
			commonProgress++
		}
		// Download path hints follow the favourites payloads actually written:
		// normal hints only with the Favourites section, private hints only with
		// the private payload, and only for exported favourites.
		output.writeDownloadPathHints(
			allowedSpaces = DownloadPathHintPolicy.spacesToWrite(selectedSections.toSet(), includePrivateFavourites),
			exportedMangaIdsBySpace = mapOf(
				FavouriteSpace.NORMAL to exportedNormalMangaIds,
				FavouriteSpace.PRIVATE to exportedPrivateMangaIds,
			),
		)
		if (BackupSection.CHAPTERS in sections) {
			output.putNextEntry(ZipEntry(NORMAL_NOTES_ENTRY))
			output.writeJsonArrayPayload(database.getReadingNotesDao().normalSnapshot().asFlow().map(::ReadingNoteBackup), serializer())
			output.closeEntry()
			output.putNextEntry(ZipEntry(NORMAL_RATINGS_ENTRY))
			output.writeJsonArrayPayload(
				dumpChapterRatings(FavouriteSpace.NORMAL, onSkipped = onNormalRatingsSkipped), serializer(),
			)
			output.closeEntry()
		}
		if (privateNotesAccess != null) {
			privateNotesAccess.requirePrivateNoteExport()
			val notes = database.getReadingNotesDao().snapshotForBackup(privateNotesAccess.id)
			privateNotesAccess.requirePrivateNoteExport()
			output.putNextEntry(ZipEntry(PRIVATE_NOTES_ENTRY))
			output.writeJsonArrayPayload(notes.asFlow().onEach { privateNotesAccess.requirePrivateNoteExport() }.map(::ReadingNoteBackup), serializer())
			privateNotesAccess.requirePrivateNoteExport()
			output.closeEntry()
			output.putNextEntry(ZipEntry(PRIVATE_RATINGS_ENTRY))
			output.writeJsonArrayPayload(
				dumpChapterRatings(FavouriteSpace.PRIVATE, checkAccess = { privateNotesAccess.requirePrivateNoteExport() }),
				serializer(),
			)
			privateNotesAccess.requirePrivateNoteExport()
			output.closeEntry()
		}
		progress?.emit(commonProgress)
		privateNotesAccess?.requirePrivateNoteExport()
		return skipped
	}

	// Keep the existing result and progress contract; diagnostics are operation-local.
	class RestoreDiagnostics {
		val writeState = RestoreWriteState()
		var skippedPersonalData = false
			internal set
		var skippedChapterRatings = 0
			internal set
		var skippedLegacyPrivateRatings = 0
			internal set
		var groupTrackingConflicts = 0
			internal set
		var unsupportedSections: Long = 0
			internal set
		var skippedStatsSessions: Long = 0
			internal set
		var unverifiedStatsSessions: Long = 0
			internal set
		var pendingStatsSessions: Long = 0
			internal set
	}

	suspend fun restoreBackup(
		input: ZipInputStream,
		sections: Set<BackupSection>,
		progress: FlowCollector<Progress>?,
		diagnostics: RestoreDiagnostics = RestoreDiagnostics(),
		restoreLegacyJourney: Boolean = false,
		itemProgress: (suspend (BackupSection, Int) -> Unit)? = null,
	): CompositeResult = restoreArchive(input, sections, progress, diagnostics, restoreLegacyJourney, itemProgress, null)

	// No public sections, preferences or migration pass are selectable from the Private workspace.
	internal suspend fun restorePrivateBackup(
		input: ZipInputStream,
		change: PrivateFavouritesSecurityStore.Change,
		diagnostics: RestoreDiagnostics = RestoreDiagnostics(),
		progress: (suspend (PrivateRestoreProgress) -> Unit)? = null,
	): CompositeResult = restoreArchive(input, emptySet(), null, diagnostics, false, null, change, progress)

	private suspend fun restoreArchive(
		input: ZipInputStream,
		sections: Set<BackupSection>,
		progress: FlowCollector<Progress>?,
		diagnostics: RestoreDiagnostics,
		restoreLegacyJourney: Boolean,
		itemProgress: (suspend (BackupSection, Int) -> Unit)?,
		privateChange: PrivateFavouritesSecurityStore.Change?,
		privateProgress: (suspend (PrivateRestoreProgress) -> Unit)? = null,
	): CompositeResult {
		require(BackupSection.FAVOURITES !in sections || BackupSection.CATEGORIES in sections) {
			"Favourites restore requires Categories so category-to-manga identity can be remapped safely"
		}
		if (privateChange != null) {
			require(sections.isEmpty())
			privateProgress?.invoke(PrivateRestoreProgress(PrivateRestoreStage.CHECKING_ACCESS))
			privateChange.requireRestoreAccess()
			privateProgress?.invoke(PrivateRestoreProgress(PrivateRestoreStage.READING_ARCHIVE))
			downloadDestinations.invalidateUnusedFallback()
		}
		progress?.emit(Progress.INDETERMINATE)
		var commonProgress = Progress(0, sections.size)
		var entry = input.nextEntry
		var result = CompositeResult.EMPTY
		var privateFavouritesEntrySeen = false
		var privateNotesEntrySeen = false
		var normalNotesEntrySeen = false
		val ratingEntries = HashSet<FavouriteSpace>()
		var downloadPathHints = emptyList<DownloadPathHintBackup>()
		val restoredMangaIds = HashSet<Long>()
		val restoredChapterParents = HashSet<Long>()
		val restoredLinks = HashMap<Long, MutableSet<RestoredLink>>()
		val historyConflicts = HashMap<Long, HistoryEntity>()
		val normalCategoryIdMap = HashMap<Long, Long>()
		val journey = JourneyRestore()
		while (entry != null) {
			val entryName = entry.name
			privateChange?.requireRestoreAccess()
			if (entry.name.equals(CATEGORY_SETS_ENTRY, ignoreCase = true)) {
				if (BackupSection.CATEGORIES in sections) {
					diagnostics.writeState.markWriteAttempt()
					result += runCatchingCancellable {
						val sets = input.readJsonArray<CategorySetBackup>(serializer()).toList()
						if (sets.isNotEmpty()) restoreSets(sets)
						CompositeResult.success(sets.size)
					}.getOrElse { CompositeResult.failure(it) }
				}
				input.closeEntry()
				entry = input.nextEntry
				continue
			}

			if (entry.name.equals(MIYORARE_METADATA_ENTRY, ignoreCase = true)) {
				input.closeEntry()
				entry = input.nextEntry
				continue
			}
			val legacyEntry = entry.name.equals(LEGACY_JOURNEY_ENTRY, ignoreCase = true)
			val achievements = entry.name.equals(READER_ACHIEVEMENTS_ENTRY, ignoreCase = true)
			if (legacyEntry || achievements || entry.name.equals(READER_JOURNEY_ENTRY, ignoreCase = true)) {
				if (BackupSection.STATS in sections && (!legacyEntry || restoreLegacyJourney)) {
					journey.read(input, legacyEntry, achievements, restoreLegacyJourney)
				}
				input.closeEntry()
				entry = input.nextEntry
				continue
			}
			if (entry.name.equals(DOWNLOAD_PATHS_ENTRY, ignoreCase = true)) {
				downloadPathHints = runCatchingCancellable {
					input.readJsonArray<DownloadPathHintBackup>(serializer()).toList()
				}.onFailure { downloadDestinations.invalidateUnusedFallback() }.getOrDefault(emptyList())
				if (downloadPathHints.any { it.space != FavouriteSpace.NORMAL.dbValue }) {
					downloadDestinations.invalidateUnusedFallback()
				}
				input.closeEntry()
				entry = input.nextEntry
				continue
			}
			if (entry.name.equals(PRIVATE_FAVOURITES_ENTRY, ignoreCase = true)) {
				downloadDestinations.invalidateUnusedFallback()
				if (privateChange != null) {
					if (privateFavouritesEntrySeen) {
						return result + CompositeResult.failure(IllegalArgumentException("Duplicate Private payload"))
					}
					privateFavouritesEntrySeen = true
					result += restorePrivateFavourites(input, privateChange, diagnostics, privateProgress)
					privateProgress?.invoke(PrivateRestoreProgress(PrivateRestoreStage.READING_ARCHIVE))
				}
				input.closeEntry()
				entry = input.nextEntry
				continue
			}
			if (entry.name.equals(PRIVATE_NOTES_ENTRY, ignoreCase = true)) {
				if (privateChange != null) {
					if (privateNotesEntrySeen) {
						return result + CompositeResult.failure(IllegalArgumentException("Duplicate Private notes payload"))
					}
					privateNotesEntrySeen = true
					result += restoreScopedNotes(input, FavouriteSpace.PRIVATE, diagnostics, privateChange)
				}
				input.closeEntry()
				entry = input.nextEntry
				continue
			}
			if (entry.name.equals(NORMAL_NOTES_ENTRY, ignoreCase = true)) {
				if (BackupSection.CHAPTERS in sections) {
					if (normalNotesEntrySeen) {
						return result + CompositeResult.failure(IllegalArgumentException("Duplicate Normal notes payload"))
					}
					normalNotesEntrySeen = true
					result += restoreScopedNotes(input, FavouriteSpace.NORMAL, diagnostics, null)
				}
				input.closeEntry()
				entry = input.nextEntry
				continue
			}

			val ratingSpace = when {
				entry.name.equals(NORMAL_RATINGS_ENTRY, ignoreCase = true) -> FavouriteSpace.NORMAL
				entry.name.equals(PRIVATE_RATINGS_ENTRY, ignoreCase = true) -> FavouriteSpace.PRIVATE
				else -> null
			}
			if (ratingSpace != null) {
				val selected = when (ratingSpace) {
					FavouriteSpace.NORMAL -> BackupSection.CHAPTERS in sections
					FavouriteSpace.PRIVATE -> privateChange != null
				}
				if (selected) {
					if (!ratingEntries.add(ratingSpace)) {
						return result + CompositeResult.failure(IllegalArgumentException("Duplicate chapter ratings section"))
					}
					// Archives emitted by this writer follow their parent sections.
					result += restoreChapterRatings(input, ratingSpace, diagnostics, privateChange, restoredChapterParents)
				}
				input.closeEntry()
				entry = input.nextEntry
				continue
			}

			val section = BackupSection.of(entry)
			if (section == null && !entry.isDirectory) diagnostics.unsupportedSections++
			if (section != null && section in sections) {
				var sectionProcessed = 0
				itemProgress?.invoke(section, sectionProcessed)
				if (section != BackupSection.INDEX) diagnostics.writeState.markWriteAttempt()
				suspend fun reportProcessed(count: Int) {
					sectionProcessed += count
					itemProgress?.invoke(section, sectionProcessed)
				}
				result += when (section) {
					BackupSection.INDEX -> CompositeResult.EMPTY

					BackupSection.HISTORY -> input.readJsonArray<HistoryBackup>(serializer()).restoreMangaToDb(
						restoredMangaIds = restoredMangaIds,
						onBatchProcessed = { count -> reportProcessed(count) },
						mangaOf = { it.manga },
						validateIdentity = { item, manga -> requireMangaReference("HISTORY", manga.id, item.mangaId) },
					) { item ->
						val incoming = item.toEntity()
						val dao = getHistoryDao()
						val local = dao.findIncludingDeleted(item.mangaId, FavouriteSpace.NORMAL.dbValue)
						check(incoming.canImportOver(local)) { HISTORY_OWNER_CONFLICT }
						// ZIP entries can arrive in any order. Keep the local cursor until we know
						// which links and chapter lists belong to this restore.
						if (local == null) dao.insert(incoming)
						else if (BackupSection.SCROBBLING !in sections) dao.update(incoming)
						else historyConflicts[item.mangaId] = incoming
					}

					BackupSection.CATEGORIES -> restoreCategories(
						items = input.readJsonArray<CategoryBackup>(serializer()),
						idMap = normalCategoryIdMap,
						onItemProcessed = { count -> reportProcessed(count) },
					)

					BackupSection.FAVOURITES -> input.readJsonArray<FavouriteBackup>(serializer()).restoreMangaToDb(
						restoredMangaIds = restoredMangaIds,
						onBatchProcessed = { count -> reportProcessed(count) },
						mangaOf = { it.manga },
						validateIdentity = { item, manga -> requireMangaReference("FAVOURITES", manga.id, item.mangaId) },
					) { item ->
						val categoryId = requireNotNull(normalCategoryIdMap[item.categoryId]) {
							"Backup favourite references unmapped category id=${item.categoryId}"
						}
						getFavouritesDao().upsert(
							item.toEntity().copy(mangaId = item.manga.id, categoryId = categoryId),
						)
					}

					BackupSection.LIBRARY_GROUPS -> libraryGroupBackupCodec.restore(
						items = input.readJsonArray<LibraryGroupBackup>(serializer()),
						categoryIdMap = normalCategoryIdMap,
						onTrackingConflicts = { diagnostics.groupTrackingConflicts += it },
						acceptScores = entryName.equals(section.entryName, true),
					)

					BackupSection.BOOKMARKS -> input.readJsonArray<BookmarkBackup>(serializer()).restoreMangaToDb(
						restoredMangaIds = restoredMangaIds,
						onBatchProcessed = { count -> reportProcessed(count) },
						mangaOf = { it.manga },
						validateIdentity = { item, manga ->
							item.bookmarks.forEach { bookmark ->
								requireMangaReference("BOOKMARKS", manga.id, bookmark.mangaId)
								require(bookmark.space == 0) { "Invalid Normal bookmark space" }
							}
						},
					) { item ->
						if (getMangaDao().blocksPersonalData(item.manga.id)) {
							diagnostics.skippedPersonalData = true
						} else if (item.bookmarks.isNotEmpty()) {
							getBookmarksDao().restore(item.bookmarks.map { it.toEntity() }, 0)
						}
					}

					BackupSection.SETTINGS -> restoreAppSettings(input, diagnostics)
					BackupSection.SETTINGS_READER_GRID -> restoreReaderGridSettings(input)

					BackupSection.SOURCES -> input.readJsonArray<SourceBackup>(serializer()).restoreToDb(onBatchProcessed = { count -> reportProcessed(count) }) {
						getSourcesDao().upsert(it.toEntity())
					}

					BackupSection.SOURCE_SETTINGS -> restoreSourceSettings(
						input = input,
						onItemProcessed = { count -> reportProcessed(count) },
					)

					BackupSection.SCROBBLING -> input.readJsonArray<ScrobblingBackup>(serializer()).restoreToDb(onBatchProcessed = { count -> reportProcessed(count) }) {
						if (getMangaDao().blocksPersonalData(it.mangaId)) {
							diagnostics.skippedPersonalData = true
							return@restoreToDb
						}
						if (!getScrobblingDao().restoreProgress(it.toEntity(acceptScore = entryName.equals(section.entryName, true)))) {
							return@restoreToDb
						}
						val link = RestoredLink(it.scrobbler, it.id, it.targetId)
						if (link.supported) restoredLinks.getOrPut(it.mangaId) { mutableSetOf() }.add(link)
					}

					BackupSection.STATS -> input.readJsonArray<StatsBackup>(serializer()).filter {
						if (!it.verifiedNormal) diagnostics.unverifiedStatsSessions++
						it.verifiedNormal
					}.restoreToDb(
						onBatchProcessed = { count -> reportProcessed(count) },
						filterBatch = { batch ->
							val ids = batch.map { it.mangaId }.distinct()
							val parents = getHistoryDao().findIncludingDeletedByIds(ids, FavouriteSpace.NORMAL.dbValue).mapTo(HashSet()) { it.mangaId }
							val missing = ids.filterNot(parents::contains)
							if (missing.isNotEmpty()) {
								val titles = getFavouritesDao().findMembershipIds(missing).toSet()
								val pending = batch.filter { it.mangaId in titles }
								if (pending.isNotEmpty()) {
									val sql = openHelper.writableDatabase
									sql.preparePendingStats()
									for (row in pending) sql.execSQL(
										"INSERT OR REPLACE INTO pending_normal_stats VALUES (?,?,?,?,?)",
										arrayOf<Any>(row.mangaId, row.startedAt, row.duration, row.pages, row.chapters),
									)
									diagnostics.pendingStatsSessions += pending.size
								}
								diagnostics.skippedStatsSessions += batch.count { it.mangaId !in parents && it.mangaId !in titles }
							}
							batch.filter { it.mangaId in parents }
						},
					) {
						getStatsDao().upsert(it.toEntity())
					}

					BackupSection.CHAPTERS -> input.readJsonArray<MangaWithChaptersBackup>(serializer())
						.restoreMangaToDb(
							restoredMangaIds = restoredMangaIds,
							onBatchProcessed = { count -> reportProcessed(count) },
							mangaOf = { it.manga },
							onRecordRestored = { restoredChapterParents += it.manga.id },
							validateIdentity = { item, manga ->
								item.chapters.forEach { chapter ->
									requireMangaReference("CHAPTERS", manga.id, chapter.mangaId)
								}
							},
						) { item ->
							if (getMangaDao().blocksPersonalData(item.manga.id)) {
								diagnostics.skippedPersonalData = true
								return@restoreMangaToDb
							}
							getChaptersDao().replaceAll(
								item.manga.id,
								item.chapters.map { chapter -> chapter.toEntity().copy(mangaId = item.manga.id) },
							)
							val notes = getReadingNotesDao()
							for (annotation in item.personalMetadata) {
								val id = item.manga.id
								val source = annotation.source
								val url = annotation.url
								require(source.isNotBlank() && url.isNotBlank())
								annotation.note?.let {
									val text = org.koitharu.kotatsu.details.data.ChapterPersonalMetadata.normalized(null, it).note
									if (text != null) {
										notes.restore(org.koitharu.kotatsu.details.data.ReadingNoteEntity(id, source, url, 0, text, 0, 0))
									}
								}
								val note = notes.find(id, source, url, 0)?.text
								if (note != null) {
									getChapterPersonalDao().upsert(org.koitharu.kotatsu.details.data.ChapterPersonalEntity(id, source, url, null, note))
								}
								annotation.rating?.let { rating ->
									if (rating in 1..5) {
										getChapterRatingsDao().insertIfAbsent(ChapterRatingEntity(id, 0, source, url, rating, 0))
									} else {
										diagnostics.skippedChapterRatings++
									}
								}
							}
						}

					BackupSection.FEED -> restoreFeed(
						input = input,
						restoredMangaIds = restoredMangaIds,
						onBatchProcessed = { count -> reportProcessed(count) },
					)

					BackupSection.MANGA_PREFS -> restoreMangaPrefs(
						input,
						restoredMangaIds,
						diagnostics,
						onBatchProcessed = { count -> reportProcessed(count) },
					)

					null -> CompositeResult.EMPTY
				}
				commonProgress++
				progress?.emit(commonProgress)
			}
			input.closeEntry()
			entry = input.nextEntry
		}
		if (journey.seen) {
			diagnostics.writeState.markWriteAttempt()
			result += journey.commit()
		}
		if (privateChange != null) {
			privateChange.requireRestoreAccess()
			if (!privateFavouritesEntrySeen && !privateNotesEntrySeen && FavouriteSpace.PRIVATE !in ratingEntries) {
				return CompositeResult.failure(IllegalStateException("Private favourites payload is missing from this backup"))
			}
			if (!result.isAllSuccess) return result
		}
		if (restoredLinks.isNotEmpty() || historyConflicts.isNotEmpty()) {
			restoredLinks.keys.retainAll(restoredMangaIds)
			historyConflicts.keys.retainAll(restoredMangaIds)
			// Unlinked rows retain ordinary backup semantics and the existing batch/fallback path.
			val unlinked = historyConflicts.values.asSequence().filter { it.mangaId !in restoredLinks }
			val restored = unlinked.restoreToDb {
				check(getHistoryDao().upsertForSync(it)) { HISTORY_OWNER_CONFLICT }
			}
			for (failure in restored.failures) result += CompositeResult.failure(failure)
			trackerProgress.restore(restoredLinks, historyConflicts) { result += CompositeResult.failure(it) }
		}
		val hintSpaces = DownloadPathHintPolicy.spacesToRestore(sections, privateChange != null)
		if (downloadPathHints.isNotEmpty() && hintSpaces.isNotEmpty()) {
			// Hints only seed maintenance candidates; a folder is marked downloaded
			// solely after maintenance verifies it exists and belongs to the manga.
			val resolved = resolveDownloadPathHints(downloadPathHints, hintSpaces)
			if (resolved.isNotEmpty()) {
				diagnostics.writeState.markWriteAttempt()
				result += CompositeResult.EMPTY + runCatchingCancellable {
					privateChange?.requireRestoreAccess()
					downloadMaintenance.run(resolved)
				}
			}
		}
		progress?.emit(commonProgress)
		return result
	}

	private suspend fun <T> ZipOutputStream.writeJsonArray(
		section: BackupSection,
		data: Flow<T>,
		serializer: SerializationStrategy<T>,
	) {
		data.onStart {
			putNextEntry(ZipEntry(section.entryName))
			write("[")
		}.onCompletion { error ->
			if (error == null) {
				write("]")
			}
			closeEntry()
			flush()
		}.collectIndexed { index, value ->
			if (index > 0) {
				write(",")
			}
			json.encodeToStream(serializer, value, this)
		}
	}

	private fun <T> ZipOutputStream.writeJsonObject(
		section: BackupSection,
		data: T,
		serializer: SerializationStrategy<T>,
	) {
		putNextEntry(ZipEntry(section.entryName))
		try {
			json.encodeToStream(serializer, data, this)
		} finally {
			closeEntry()
			flush()
		}
	}

	private suspend fun ZipOutputStream.writeReaderJourney(exportLegacyJourney: (() -> Boolean)?) {
		// Read both portions at one point in time, including during a source transfer.
		val (normal, legacy) = database.withTransaction {
			val dao = database.getReaderJourneyDao()
			val normal = dao.normalAwardsForExport()
			normal to exportLegacyJourney?.let { allowed ->
				check(allowed()) { "Unlock Private before exporting older Journey data" }
				LegacyJourneyBackup(dao.getProfile()?.carriedXp ?: 0L, dao.legacyAwards().map(::ReaderJourneyBackup))
			}
		}
		putNextEntry(ZipEntry(READER_JOURNEY_ENTRY))
		try {
			writeJsonArrayPayload(
				data = normal.asFlow().map(::ReaderJourneyBackup),
				serializer = serializer(),
			)
		} finally {
			closeEntry()
			flush()
		}
		if (legacy == null) return
		check(exportLegacyJourney?.invoke() == true) { "Unlock Private before exporting older Journey data" }
		putNextEntry(ZipEntry(LEGACY_JOURNEY_ENTRY))
		try {
			json.encodeToStream(LegacyJourneyBackup.serializer(), legacy, this)
		} finally {
			closeEntry()
		}
	}

	/** ZIP entry order must not commit half a ledger before a bad carry is detected. */
	private inner class JourneyRestore {
		private val chapters = ArrayList<ReaderJourneyBackup>()
		private val achievements = ArrayList<ReaderAchievementBackup>()
		private var carry = 0L
		private var failed = false
		var seen = false
			private set

		suspend fun read(input: InputStream, legacyEntry: Boolean, achievementEntry: Boolean, restoreLegacy: Boolean) {
			seen = true
			runCatchingCancellable {
				if (achievementEntry) {
					input.readJsonArray<ReaderAchievementBackup>(serializer()).filter { it.canShare() }.toCollection(achievements)
					return@runCatchingCancellable
				}
				val legacy = if (legacyEntry) json.decodeFromStream(LegacyJourneyBackup.serializer(), input) else null
				if (legacy != null) {
					require(legacy.carriedXp in 0..Long.MAX_VALUE / 2)
					carry = maxOf(carry, legacy.carriedXp)
				}
				val rows = legacy?.chapters?.asSequence() ?: input.readJsonArray<ReaderJourneyBackup>(serializer())
				for (item in rows) {
					if (!item.verifiedNormal && !restoreLegacy) continue
					require(item.isValid() && (!legacyEntry || !item.verifiedNormal))
					chapters.add(item)
				}
			}.onFailure { failed = true }
		}

		suspend fun commit(): CompositeResult = runCatchingCancellable {
			require(!failed)
			if (chapters.isEmpty() && achievements.isEmpty() && carry == 0L) return CompositeResult.EMPTY
			database.withTransaction {
				val dao = database.getReaderJourneyDao()
				dao.mergeChapterAwards(chapters.map { it.toEntity() })
				dao.rebuildProfileFromLedger(carry)
				for (item in achievements) dao.mergeAchievement(item.toEntity())
			}
		}.fold(
			onSuccess = { CompositeResult.success() },
			onFailure = { CompositeResult.failure(IllegalArgumentException("Could not restore Journey data")) },
		)
	}

	private suspend fun ZipOutputStream.writeReaderAchievements() {
		putNextEntry(ZipEntry(READER_ACHIEVEMENTS_ENTRY))
		try {
			writeJsonArrayPayload(
				data = database.getReaderJourneyDao().getAllAchievements().asFlow().map(::ReaderAchievementBackup),
				serializer = serializer(),
			)
		} finally {
			closeEntry()
			flush()
		}
	}

	private fun ZipOutputStream.writeMiyorareMetadata(includePrivateFavourites: Boolean) {
		putNextEntry(ZipEntry(MIYORARE_METADATA_ENTRY))
		try {
			write(if (includePrivateFavourites) "1" else "0")
		} finally {
			closeEntry()
			flush()
		}
	}

	private class CategoryBackupState(
		val sets: List<FavouriteCategorySetEntity>,
		val categories: List<FavouriteCategoryEntity>,
		val assignments: Map<Long, FavouriteCategorySetAssignmentEntity>,
	) {
		val setKeys = sets.associate { it.setId to it.syncKey }
		val categoryIds = categories.mapTo(HashSet()) { it.categoryId.toLong() }
	}

	private suspend fun categoryBackupState(space: FavouriteSpace): CategoryBackupState = database.withTransaction {
		CategoryBackupState(database.ensureCategorySets(space), database.getFavouriteCategoriesDao().findAllInSpace(space.dbValue),
			database.getFavouriteCategorySetsDao().getAssignments(space.dbValue).associateBy { it.categoryId })
	}

	private suspend fun ZipOutputStream.writePrivateFavourites(): Set<Long> {
		val exportedMangaIds = HashSet<Long>()
		putNextEntry(ZipEntry(PRIVATE_FAVOURITES_ENTRY))
		try {
			val state = categoryBackupState(FavouriteSpace.PRIVATE)
			val sets = state.sets
			val keys = state.setKeys
			val assignments = state.assignments
			val categories = state.categories
				.map { category ->
					PrivateCategoryBackup(category, categoryContentType(category.categoryId.toLong()), checkNotNull(assignments[category.categoryId.toLong()]).categorySyncKey, checkNotNull(keys[checkNotNull(assignments[category.categoryId.toLong()]).setId]))
				}
			write("{\"sets\":")
			json.encodeToStream(serializer<List<CategorySetBackup>>(), sets.map(::CategorySetBackup), this)
			write(",\"categories\":")
			json.encodeToStream(serializer<List<PrivateCategoryBackup>>(), categories, this)
			write(",\"favourites\":")
			writeJsonArrayPayload(
				data = database.getPrivateFavouritesDao().dump().map(::PrivateFavouriteItemBackup)
					.filter { it.categoryId in state.categoryIds }
					.onEach { exportedMangaIds += it.mangaId },
				serializer = serializer(),
			)
			write(",\"library_groups_v2\":")
			writeJsonArrayPayload(
				data = libraryGroupBackupCodec.dump(FavouriteSpace.PRIVATE),
				serializer = serializer(),
			)
			write("}")
		} finally {
			closeEntry()
			flush()
		}
		return exportedMangaIds
	}

	private suspend fun <T> OutputStream.writeJsonArrayPayload(
		data: Flow<T>,
		serializer: SerializationStrategy<T>,
	) {
		write("[")
		data.collectIndexed { index, value ->
			if (index > 0) write(",")
			json.encodeToStream(serializer, value, this)
		}
		write("]")
	}

	private fun <T> InputStream.readJsonArray(
		serializer: DeserializationStrategy<T>,
	): Sequence<T> = json.decodeToSequence(this, serializer, DecodeSequenceMode.ARRAY_WRAPPED)

	private fun OutputStream.write(str: String) = write(str.toByteArray())

	private suspend fun restorePrivateFavourites(
		input: InputStream,
		change: PrivateFavouritesSecurityStore.Change,
		diagnostics: RestoreDiagnostics,
		privateProgress: (suspend (PrivateRestoreProgress) -> Unit)?,
	): CompositeResult {
		val writeState = diagnostics.writeState
		val idMap = HashMap<Long, Long>()
		val categoriesDao = database.getFavouriteCategoriesDao()
		val privateCategories = categoriesDao.findAllInSpace(FavouriteSpace.PRIVATE.dbValue)
		val privateById = privateCategories.associateByTo(HashMap()) { it.categoryId }
		val privateByIdentity = privateCategories.associateByTo(HashMap()) { category ->
			categoryRestoreIdentity(
				createdAt = category.createdAt,
				title = category.title,
				type = categoryContentTypeValue(category.categoryId.toLong()),
			)
		}
		val legacyOccurrences = HashMap<String, Int>()
		val claimedIds = HashSet<Int>()
		val seen = HashSet<String>()
		var result = CompositeResult.EMPTY
		val reader = JsonReader(InputStreamReader(input, Charsets.UTF_8))
		try {
			reader.beginObject()
			while (reader.hasNext()) {
				change.requireRestoreAccess()
				val field = reader.nextName()
				require(seen.add(field)) { "Duplicate Private section" }
				when (field) {
					"sets" -> {
						var processed = 0
						val stage = PrivateRestoreStage.RESTORING_SETS
						privateProgress?.invoke(PrivateRestoreProgress(stage))
						reader.readJsonArrayBatches(serializer<CategorySetBackup>()) { batch ->
							change.requireRestoreAccess()
							writeState.markWriteAttempt()
							restoreSets(batch, change)
							writeState.markDatabaseCommitted()
							processed += batch.size
							privateProgress?.invoke(PrivateRestoreProgress(stage, processed))
							result += CompositeResult.success()
						}
						privateProgress?.invoke(PrivateRestoreProgress(stage, processed, processed))
					}
					"categories" -> {
						var processed = 0
						val stage = PrivateRestoreStage.RESTORING_CATEGORIES
						privateProgress?.invoke(PrivateRestoreProgress(stage))
						reader.readJsonArrayBatches(serializer<PrivateCategoryBackup>()) { batch ->
							change.requireRestoreAccess()
							val restoredTypes = LinkedHashMap<Long, FavouriteContentType>()
							writeState.markWriteAttempt()
							val restored = runCatchingCancellable {
								database.withTransaction {
									change.requireRestoreAccess()
									if (batch.any { it.setSyncKey == null }) database.ensureCategorySets(FavouriteSpace.PRIVATE)
									for (category in batch) {
										val oldId = category.categoryId.toLong()
										require(oldId !in idMap) { "Duplicate Private category id" }
										val type = parseContentType(category.contentType) ?: FavouriteContentType.MANGA
										val identity = categoryRestoreIdentity(category.createdAt, category.title, type)
										val normalizedTitle = CategorySetIdentity.normalizeTitle(category.title)
										val legacy = category.syncKey?.let { it to (legacyOccurrences[normalizedTitle] ?: 0) }
											?: legacyRestoreKey(FavouriteSpace.PRIVATE, category.title, category.createdAt, type, legacyOccurrences[normalizedTitle] ?: 0, claimedIds)
										legacyOccurrences[normalizedTitle] = legacy.second + 1
										var syncKey = category.syncKey ?: legacy.first
										val sameIdentity = if (category.syncKey != null) database.getFavouriteCategorySetsDao().findCategoryByKey(category.syncKey, 1)
										else database.getFavouriteCategorySetsDao().findCategoryByKey(syncKey, 1) ?: privateById[category.categoryId]
											?.takeIf { existing ->
												categoryRestoreIdentity(
													existing.createdAt,
													existing.title,
													categoryContentTypeValue(existing.categoryId.toLong()),
												) == identity && existing.categoryId !in claimedIds
											}
											?: privateByIdentity[identity].takeIf { category.syncKey == null && it?.categoryId !in claimedIds }
										if (category.syncKey == null && sameIdentity != null) syncKey = database.getFavouriteCategorySetsDao().getAssignment(sameIdentity.categoryId.toLong())?.categorySyncKey ?: syncKey
										val mappedId: Long
										val restoredEntity: FavouriteCategoryEntity
										if (sameIdentity != null) {
											mappedId = sameIdentity.categoryId.toLong()
											restoredEntity = category.toEntity().copy(
												categoryId = sameIdentity.categoryId,
												sortKey = if (category.syncKey != null) category.sortKey else sameIdentity.sortKey,
											)
											restoreCategoryAssignment(mappedId, syncKey, category.setSyncKey, FavouriteSpace.PRIVATE)
											categoriesDao.upsert(restoredEntity)
										} else {
											val sortKey = if (category.syncKey != null) category.sortKey else categoriesDao.getNextSortKey(FavouriteSpace.PRIVATE)
											mappedId = categoriesDao.insert(
												category.toEntity().copy(categoryId = 0, sortKey = sortKey),
											)
											restoredEntity = category.toEntity().copy(
												categoryId = mappedId.toInt(),
												sortKey = sortKey,
											)
										}
										restoreCategoryAssignment(mappedId, syncKey, category.setSyncKey, FavouriteSpace.PRIVATE)
										require(claimedIds.add(restoredEntity.categoryId)) { "Duplicate Private category identity" }
										privateById[restoredEntity.categoryId] = restoredEntity
										privateByIdentity[identity] = restoredEntity
										idMap[oldId] = mappedId
										restoredTypes[mappedId] = type
									}
									change.requireRestoreAccess()
								}
							}
							// Never use mappings from a rolled-back transaction in later batches.
							restored.getOrThrow()
							writeState.markDatabaseCommitted()
							processed += batch.size
							result += restored
							for ((categoryId, type) in restoredTypes) {
								change.requireRestoreAccess()
								favouriteContentTypeStore.setCategoryType(categoryId, type)
							}
							privateProgress?.invoke(PrivateRestoreProgress(stage, processed))
						}
						privateProgress?.invoke(PrivateRestoreProgress(stage, processed, processed))
					}
					"favourites" -> {
						require("categories" in seen) { "Private backup categories must precede favourites" }
						val stage = PrivateRestoreStage.RESTORING_TITLES
						// A title can occur in multiple categories, even across batches.
						val committedTitles = HashSet<Long>()
						privateProgress?.invoke(PrivateRestoreProgress(stage))
						reader.readJsonArrayBatches(serializer<PrivateFavouriteItemBackup>()) { batch ->
							change.requireRestoreAccess()
							writeState.markWriteAttempt()
							val restored = restorePrivateFavouriteBatch(batch, idMap, change, diagnostics)
							if (restored.isAllSuccess) {
								writeState.markDatabaseCommitted()
								if (privateProgress != null) {
									batch.mapTo(committedTitles) { it.manga.id }
									privateProgress(PrivateRestoreProgress(stage, committedTitles.size))
								}
							}
							result += restored
						}
						// Only a complete, successful array establishes the distinct title total.
						if (result.isAllSuccess) {
							privateProgress?.invoke(PrivateRestoreProgress(stage, committedTitles.size, committedTitles.size))
						}
					}
					"library_groups", "library_groups_v2" -> {
						require("categories" in seen) { "Private backup categories must precede library groups" }
						var processed = 0
						val stage = PrivateRestoreStage.RESTORING_GROUPS
						var read = 0
						privateProgress?.invoke(PrivateRestoreProgress(stage))
						reader.beginArray()
						while (reader.hasNext()) {
							val group = json.decodeFromString(
								serializer<LibraryGroupBackup>(),
								reader.readCurrentJsonValue(),
							)
							read++
							change.requireRestoreAccess()
							writeState.markWriteAttempt()
							val restored = libraryGroupBackupCodec.restore(
								items = sequenceOf(group),
								privateChange = change,
								categoryIdMap = idMap,
								onTrackingConflicts = { diagnostics.groupTrackingConflicts += it },
							)
							if (restored.isAllSuccess) {
								writeState.markDatabaseCommitted()
								processed++
							}
							privateProgress?.invoke(PrivateRestoreProgress(stage, processed))
							result += restored
						}
						reader.endArray()
						privateProgress?.invoke(PrivateRestoreProgress(stage, processed, read))
					}
					else -> reader.skipValue()
				}
			}
			reader.endObject()
			require("categories" in seen && "favourites" in seen && reader.peek() == JsonToken.END_DOCUMENT) {
				"Incomplete Private payload"
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			result += CompositeResult.failure(e)
		}
		return result
	}

	private suspend fun restorePrivateFavouriteBatch(
		batch: List<PrivateFavouriteItemBackup>,
		idMap: Map<Long, Long>,
		change: PrivateFavouritesSecurityStore.Change,
		diagnostics: RestoreDiagnostics,
	): CompositeResult {
		if (batch.isEmpty()) return CompositeResult.EMPTY
		val restored = runCatchingCancellable {
			PrivateFavouritesIsolation.withConditionalSearchVisibilityMutation { beginMutation ->
				database.withTransaction {
					change.requireRestoreAccess()
					val mangaById = LinkedHashMap<Long, MangaBackup>()
					for (item in batch) {
						requireNotNull(idMap[item.categoryId]) {
							"Private backup favourite references unmapped category id=${item.categoryId}"
						}
						requireMangaReference("PRIVATE_FAVOURITES", item.manga.id, item.mangaId)
						val previous = mangaById.putIfAbsent(item.manga.id, item.manga)
						require(previous == null || (previous.source == item.manga.source && previous.url == item.manga.url)) {
							"Private backup contains conflicting manga snapshots for id=${item.manga.id}"
						}
					}
					val privateDao = database.getPrivateFavouritesDao()
					// Decide under the write transaction and retire Search before restoring membership.
					if (batch.any { idMap.getValue(it.categoryId) !in privateDao.findCategoriesIds(it.manga.id) }) {
						beginMutation()
					}
					val existingById = database.getMangaDao().findByIds(mangaById.keys)
						.associate { it.manga.id to it.manga }
					val inserted = HashSet<Long>()
					for (item in batch) {
						val categoryId = checkNotNull(idMap[item.categoryId])
						if (inserted.add(item.manga.id)) {
							val existing = existingById[item.manga.id]
							if (existing == null) {
								database.upsertMangaBackup(item.manga, null)
							} else {
								// A shared title may already be used by Normal. Preserve its local snapshot.
								require(existing.source == item.manga.source && existing.url == item.manga.url) {
									"Private backup manga identity collision"
								}
							}
						}
						privateDao.upsert(
							item.toEntity().copy(mangaId = item.manga.id, categoryId = categoryId),
						)
						if (item.personalMetadata.any { !it.note.isNullOrBlank() }) {
							// The legacy wrapper proves membership, not the owner of the note text.
							diagnostics.skippedPersonalData = true
						}
						diagnostics.skippedLegacyPrivateRatings += item.personalMetadata.count { it.rating != null }
					}
					change.requireRestoreAccess()
				}
			}
		}
		return CompositeResult.EMPTY + restored
	}

	private suspend fun restoreCategories(
		items: Sequence<CategoryBackup>,
		idMap: MutableMap<Long, Long>,
		onItemProcessed: suspend (Int) -> Unit,
	): CompositeResult {
		var result = CompositeResult.EMPTY
		val categoriesDao = database.getFavouriteCategoriesDao()
		val normalCategories = categoriesDao.findAll()
		val normalById = normalCategories.associateByTo(HashMap()) { it.categoryId }
		val normalByIdentity = normalCategories.associateByTo(HashMap()) { category ->
			categoryRestoreIdentity(
				createdAt = category.createdAt,
				title = category.title,
				type = categoryContentTypeValue(category.categoryId.toLong()),
			)
		}
		val legacyOccurrences = HashMap<String, Int>()
		val claimedIds = HashSet<Int>()
		for (item in items) {
			result += runCatchingCancellable {
				val oldId = item.categoryId.toLong()
				val type = parseContentType(item.contentType) ?: FavouriteContentType.MANGA
				val identity = categoryRestoreIdentity(item.createdAt, item.title, type)
				val normalizedTitle = CategorySetIdentity.normalizeTitle(item.title)
				val legacy = item.syncKey?.let { it to (legacyOccurrences[normalizedTitle] ?: 0) }
					?: legacyRestoreKey(FavouriteSpace.NORMAL, item.title, item.createdAt, type, legacyOccurrences[normalizedTitle] ?: 0, claimedIds)
				legacyOccurrences[normalizedTitle] = legacy.second + 1
				var syncKey = item.syncKey ?: legacy.first
				val sameIdentity = if (item.syncKey != null) database.getFavouriteCategorySetsDao().findCategoryByKey(item.syncKey, 0)
				else database.getFavouriteCategorySetsDao().findCategoryByKey(syncKey, 0) ?: normalById[item.categoryId]
					?.takeIf { existing ->
						categoryRestoreIdentity(
							existing.createdAt,
							existing.title,
							categoryContentTypeValue(existing.categoryId.toLong()),
						) == identity && existing.categoryId !in claimedIds
					}
					?: normalByIdentity[identity].takeIf { item.syncKey == null && it?.categoryId !in claimedIds }
				if (item.syncKey == null && sameIdentity != null) syncKey = database.getFavouriteCategorySetsDao().getAssignment(sameIdentity.categoryId.toLong())?.categorySyncKey ?: syncKey
				var restoredEntity: FavouriteCategoryEntity? = null
				val mappedId = database.withTransaction {
					if (sameIdentity != null) {
						val entity = item.toEntity().copy(
							categoryId = sameIdentity.categoryId,
							sortKey = if (item.syncKey != null) item.sortKey else sameIdentity.sortKey,
							space = FavouriteSpace.NORMAL.dbValue,
						)
						restoreCategoryAssignment(sameIdentity.categoryId.toLong(), syncKey, item.setSyncKey, FavouriteSpace.NORMAL)
						categoriesDao.upsert(entity)
						restoredEntity = entity
						sameIdentity.categoryId.toLong().also { restoreCategoryAssignment(it, syncKey, item.setSyncKey, FavouriteSpace.NORMAL) }
					} else {
						val sortKey = if (item.syncKey != null) item.sortKey else categoriesDao.getNextSortKey(FavouriteSpace.NORMAL)
						val insertedId = categoriesDao.insert(
							item.toEntity().copy(
								categoryId = 0,
								sortKey = sortKey,
								space = FavouriteSpace.NORMAL.dbValue,
							),
						)
						restoredEntity = item.toEntity().copy(
							categoryId = insertedId.toInt(),
							sortKey = sortKey,
							space = FavouriteSpace.NORMAL.dbValue,
						)
						restoreCategoryAssignment(insertedId, syncKey, item.setSyncKey, FavouriteSpace.NORMAL)
						insertedId
					}
				}
				restoredEntity?.let { entity ->
					claimedIds += entity.categoryId
					normalById[entity.categoryId] = entity
					normalByIdentity[identity] = entity
				}
				idMap[oldId] = mappedId
				favouriteContentTypeStore.setCategoryType(mappedId, type)
			}
			onItemProcessed(1)
		}
		return result
	}

	/** Legacy native backup identity also includes creation time/type. Never overwrite an unrelated
	 * existing category merely because its deterministic migration key has the same old title.
	 */
	private suspend fun legacyRestoreKey(space: FavouriteSpace, title: String, createdAt: Long, type: FavouriteContentType,
		startOccurrence: Int, claimedIds: Set<Int>): Pair<String, Int> {
		var occurrence = startOccurrence
		val identity = categoryRestoreIdentity(createdAt, title, type)
		while (true) {
			val key = CategorySetIdentity.legacyCategory(space.dbValue, title, occurrence)
			val existing = database.getFavouriteCategorySetsDao().findCategoryByKey(key, space.dbValue)
			if (existing == null || (existing.categoryId !in claimedIds && categoryRestoreIdentity(existing.createdAt, existing.title, categoryContentTypeValue(existing.categoryId.toLong())) == identity)) return key to occurrence
			occurrence++
		}
	}

	private suspend fun restoreSets(
		items: List<CategorySetBackup>,
		privateChange: PrivateFavouritesSecurityStore.Change? = null,
	) = database.withTransaction {
		privateChange?.requireRestoreAccess()
		val space = if (privateChange == null) FavouriteSpace.NORMAL else FavouriteSpace.PRIVATE
		val dao = database.getFavouriteCategorySetsDao()
		for (item in items) {
			require(item.space == space.dbValue && item.syncKey.isNotBlank() && item.title.isNotBlank()) { "Invalid backup Set space or identity" }
			val existing = dao.findSetByKey(item.syncKey, space.dbValue)
			dao.upsert(item.toEntity(existing?.setId ?: 0).copy(updatedAt = maxOf(item.updatedAt, (existing?.updatedAt ?: 0) + 1, System.currentTimeMillis())))
		}
		privateChange?.requireRestoreAccess()
	}

	private suspend fun restoreCategoryAssignment(id: Long, key: String?, setKey: String?, space: FavouriteSpace) {
		val dao = database.getFavouriteCategorySetsDao()
		val target = if (setKey != null) {
			checkNotNull(dao.findSetByKey(setKey, space.dbValue)).also { require(it.deletedAt == 0L) }
		} else {
			dao.findSetByKey(CategorySetIdentity.defaultSet(space.dbValue), space.dbValue)?.takeIf { it.deletedAt == 0L }
				?: checkNotNull(dao.getSets(space.dbValue).firstOrNull())
		}
		val existing = dao.getAssignment(id)
		dao.assign(FavouriteCategorySetAssignmentEntity(id, target.setId, key ?: existing?.categorySyncKey ?: java.util.UUID.randomUUID().toString(), System.currentTimeMillis()))
	}

	private fun requireMangaReference(section: String, embeddedMangaId: Long, referenceMangaId: Long) {
		require(referenceMangaId == embeddedMangaId) {
			"Backup identity mismatch in $section: embedded manga id=$embeddedMangaId, reference manga id=$referenceMangaId"
		}
	}

	private fun categoryContentTypeValue(categoryId: Long): FavouriteContentType =
		if (favouriteContentTypeStore.isCategoryForType(categoryId, FavouriteContentType.NOVEL)) {
			FavouriteContentType.NOVEL
		} else {
			FavouriteContentType.MANGA
		}

	private fun categoryRestoreIdentity(
		createdAt: Long,
		title: String,
		type: FavouriteContentType,
	): Triple<Long, String, FavouriteContentType> = Triple(createdAt, title, type)

	private fun categoryContentType(categoryId: Long): String = categoryContentTypeValue(categoryId).name

	private fun parseContentType(value: String?): FavouriteContentType? =
		value?.let { runCatching { FavouriteContentType.valueOf(it) }.getOrNull() }

	private suspend fun dumpAppSettings(onSkip: () -> Unit): Map<String, BackupPrimitive> {
		val dao = database.getMangaDao()
		return settings.getAllValues().mapNotNullToBackupValues()
			.normalAppSettings(dao.privateOnlyExportIds().toSet(), dao.personalBlockedIds().toSet(), onSkip)
	}

	private fun dumpReaderGridSettings(): Map<String, BackupPrimitive> {
		return tapGridSettings.getAllValues().mapNotNullToBackupValues()
	}

	private suspend fun dumpSourceSettings(): List<SourceSettingsBackup> {
		val sources = database.getSourcesDao().findAll()
		val result = ArrayList<SourceSettingsBackup>(sources.size)
		for (source in sources) {
			val prefsName = SourceSettings.getStorageName(source.source)
			val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
			val map = prefs.all.mapNotNullToBackupValues()
			if (map.isNotEmpty()) {
				result += SourceSettingsBackup(source = source.source, values = map)
			}
		}
		return result
	}

	private fun dumpMangaChapters(): Flow<MangaWithChaptersBackup> = flow {
		val mangaDao = database.getMangaDao()
		val chaptersDao = database.getChaptersDao()
		var afterMangaId: Long? = null
		while (currentCoroutineContext().isActive) {
			// Never combine a pre-import ownership decision with post-import chapter rows.
			val page = database.withTransaction {
				val items = afterMangaId?.let { mangaDao.findAllForBackup(it, BACKUP_DB_BATCH_SIZE) }
					?: mangaDao.findFirstForBackup(BACKUP_DB_BATCH_SIZE)
				if (items.isEmpty()) return@withTransaction emptyList()
				val ids = items.map { it.manga.id }
				val chaptersByManga = chaptersDao.findAll(ids).groupBy { it.mangaId }
				items.map { item ->
					val chapters = chaptersByManga[item.manga.id].orEmpty()
					MangaWithChaptersBackup(MangaBackup(item), chapters.map(::ChapterBackup))
				}
			}
			if (page.isEmpty()) break
			for (row in page) emit(row)
			afterMangaId = page.last().manga.id
		}
	}

	private fun dumpChapterRatings(
		space: FavouriteSpace,
		checkAccess: () -> Unit = {},
		onSkipped: (Int) -> Unit = {},
	): Flow<ChapterRatingBackup> = flow {
		val dao = database.getChapterRatingsDao()
		var mangaId = Long.MIN_VALUE
		var source = ""
		var url = ""
		var skipped = 0
		while (currentCoroutineContext().isActive) {
			checkAccess()
			val page = dao.backupPage(space.dbValue, mangaId, source, url, BACKUP_DB_BATCH_SIZE)
			if (page.isEmpty()) break
			for (record in page) {
				checkAccess()
				if (record.exportable) emit(ChapterRatingBackup(record))
				else if (record.row.rating != null) skipped++
			}
			val last = page.last().row
			mangaId = last.mangaId
			source = last.source
			url = last.url
		}
		onSkipped(skipped)
	}

	private suspend fun ZipOutputStream.writeFeed() {
		putNextEntry(ZipEntry(BackupSection.FEED.entryName))
		try {
			// Previous readers skip unknown keys. Never give them unscoped rows to import.
			write("{\"tracks_v2\":")
			writeJsonArrayPayload(dumpFeedTracks(), serializer())
			write(",\"logs_v2\":")
			writeJsonArrayPayload(dumpFeedLogs(), serializer())
			write("}")
		} finally {
			closeEntry()
			flush()
		}
	}

	private fun dumpFeedTracks(): Flow<SyncTrack> = flow {
		val tracksDao = database.getTracksDao()
		val mangaDao = database.getMangaDao()
		var afterMangaId: Long? = null
		while (currentCoroutineContext().isActive) {
			val batch = afterMangaId?.let { tracksDao.findAllForBackup(it, BACKUP_DB_BATCH_SIZE) }
				?: tracksDao.findFirstForBackup(BACKUP_DB_BATCH_SIZE)
			if (batch.isEmpty()) break
			val mangaById = mangaDao.findByIds(batch.map { it.mangaId }).associateBy { it.manga.id }
			batch.forEach { entity ->
				if (tracksDao.canExport(entity.mangaId)) {
					mangaById[entity.mangaId]?.let { emit(SyncTrack(entity, MangaBackup(it))) }
				}
			}
			afterMangaId = batch.last().mangaId
		}
	}

	private fun dumpFeedLogs(): Flow<SyncFeedEntry> = flow {
		val logsDao = database.getTrackLogsDao()
		val mangaDao = database.getMangaDao()
		var afterId: Long? = null
		while (currentCoroutineContext().isActive) {
			val batch = afterId?.let { logsDao.findAllForBackup(it, BACKUP_DB_BATCH_SIZE) }
				?: logsDao.findFirstForBackup(BACKUP_DB_BATCH_SIZE)
			if (batch.isEmpty()) break
			val mangaById = mangaDao.findByIds(batch.map { it.mangaId }.distinct()).associateBy { it.manga.id }
			batch.forEach { entity ->
				if (database.getTracksDao().canExport(entity.mangaId)) {
					mangaById[entity.mangaId]?.let { emit(SyncFeedEntry(entity, MangaBackup(it))) }
				}
			}
			afterId = batch.last().id
		}
	}

	private fun dumpMangaPrefs(): Flow<MangaPrefsBackup> = flow {
		val prefsDao = database.getPreferencesDao()
		val mangaDao = database.getMangaDao()
		var afterMangaId: Long? = null
		while (currentCoroutineContext().isActive) {
			val batch = afterMangaId?.let { prefsDao.findAllForBackup(it, BACKUP_DB_BATCH_SIZE) }
				?: prefsDao.findFirstForBackup(BACKUP_DB_BATCH_SIZE)
			if (batch.isEmpty()) break
			val mangaById = mangaDao.findByIds(batch.map { it.mangaId }).associateBy { it.manga.id }
			for (entity in batch) {
				val manga = mangaById[entity.mangaId] ?: continue
				val cover = coverCodec.read(entity.coverUrlOverride)
				emit(
					MangaPrefsBackup(
						manga = MangaBackup(manga),
						prefs = SyncMangaPrefs(
							entity = entity,
							coverData = cover?.data,
							coverFileExtension = cover?.extension,
						),
					),
				)
			}
			afterMangaId = batch.last().mangaId
		}
	}

	private suspend fun restoreFeed(
		input: InputStream,
		restoredMangaIds: MutableSet<Long>,
		onBatchProcessed: suspend (Int) -> Unit,
	): CompositeResult {
		var result = CompositeResult.EMPTY
		val logsDao = database.getTrackLogsDao()
		var trackIndex = 0
		var logIndex = 0
		val reader = JsonReader(InputStreamReader(input, Charsets.UTF_8))
		return try {
			reader.beginObject()
			while (reader.hasNext()) {
				when (val key = reader.nextName()) {
					"tracks", "tracks_v2" -> reader.readJsonArrayBatches(serializer<SyncTrack>()) { batch ->
						val normal = batch.filter { row ->
							val index = trackIndex++
							val allowed = key == "tracks_v2" && row.isNormal() &&
								database.getTracksDao().canExport(row.mangaId)
							if (!allowed) logsDao.hold(HeldFeedRow.archive("track", index, json.encodeToString(SyncTrack.serializer(), row)))
							allowed
						}
						result += normal.asSequence().restoreMangaToDb(
							restoredMangaIds = restoredMangaIds,
							onBatchProcessed = onBatchProcessed,
							mangaOf = { it.manga },
							validateIdentity = { item, manga ->
								requireMangaReference("FEED_TRACK", manga.id, item.mangaId)
							},
						) { item ->
							val dao = getTracksDao()
							check(dao.canExport(item.mangaId) && dao.find(item.mangaId)?.feedSpace != 1)
							dao.upsert(item.toEntity())
						}
					}
					"logs", "logs_v2" -> reader.readJsonArrayBatches(serializer<SyncFeedEntry>()) { batch ->
						val unique = batch.filter { row ->
							val index = logIndex++
							val allowed = key == "logs_v2" && row.isNormal() &&
								database.getTracksDao().canExport(row.mangaId)
							if (!allowed) logsDao.hold(HeldFeedRow.archive("log", index, json.encodeToString(SyncFeedEntry.serializer(), row)))
							allowed
						}
						if (unique.isNotEmpty()) {
							result += unique.asSequence().restoreMangaToDb(
								restoredMangaIds = restoredMangaIds,
								onBatchProcessed = onBatchProcessed,
								mangaOf = { it.manga },
								validateIdentity = { item, manga ->
									requireMangaReference("FEED_LOG", manga.id, item.mangaId)
								},
							) { item ->
								check(getTracksDao().canExport(item.mangaId))
								if (logsDao.findEvent(item.eventId) == null) {
									logsDao.insert(item.toEntity())
									logsDao.undoDeletion(item.eventId)
								}
							}
						} else {
							onBatchProcessed(batch.size)
						}
					}
					else -> reader.skipValue()
				}
			}
			reader.endObject()
			result
		} catch (e: Throwable) {
			result + CompositeResult.failure(e)
		}
	}

	private suspend fun <T> JsonReader.readJsonArrayBatches(
		serializer: DeserializationStrategy<T>,
		onBatch: suspend (List<T>) -> Unit,
	) {
		beginArray()
		val batch = ArrayList<T>(RESTORE_DB_BATCH_SIZE)
		while (hasNext()) {
			val raw = readCurrentJsonValue()
			batch += json.decodeFromString(serializer, raw)
			if (batch.size >= RESTORE_DB_BATCH_SIZE) {
				onBatch(batch)
				batch.clear()
			}
		}
		endArray()
		if (batch.isNotEmpty()) onBatch(batch)
	}

	private suspend fun restoreScopedNotes(
		input: InputStream,
		space: FavouriteSpace,
		diagnostics: RestoreDiagnostics,
		change: PrivateFavouritesSecurityStore.Change?,
	): CompositeResult {
		check((space == FavouriteSpace.PRIVATE) == (change != null))
		var count = 0
		try {
			val reader = JsonReader(InputStreamReader(input, Charsets.UTF_8))
			reader.readJsonArrayBatches(serializer<ReadingNoteBackup>()) { batch ->
				change?.requireRestoreAccess()
				diagnostics.writeState.markWriteAttempt()
				database.withTransaction {
					change?.requireRestoreAccess()
					for (entry in batch) {
						val row = entry.toEntity(space.dbValue)
						if (space == FavouriteSpace.NORMAL && database.getMangaDao().blocksPersonalData(row.mangaId)) {
							diagnostics.skippedPersonalData = true
						} else database.getReadingNotesDao().restore(row)
					}
					change?.requireRestoreAccess()
				}
				count += batch.size
				diagnostics.writeState.markDatabaseCommitted()
			}
		} catch (cancel: CancellationException) {
			throw cancel
		} catch (_: Exception) {
			// JSON diagnostics may include the raw note text.
			return CompositeResult.failure(IllegalArgumentException("Invalid reading notes backup section"))
		}
		return CompositeResult.success(count)
	}

	private suspend fun restoreChapterRatings(
		input: InputStream,
		space: FavouriteSpace,
		diagnostics: RestoreDiagnostics,
		change: PrivateFavouritesSecurityStore.Change?,
		restoredChapterParents: Set<Long>,
	): CompositeResult {
		check((space == FavouriteSpace.PRIVATE) == (change != null))
		var count = 0
		try {
			val reader = JsonReader(InputStreamReader(input, Charsets.UTF_8))
			reader.readJsonArrayBatches(serializer<ChapterRatingBackup>()) { batch ->
				change?.requireRestoreAccess()
				diagnostics.writeState.markWriteAttempt()
				val skipped = database.withTransaction {
					val parents = database.getMangaDao().findByIds(batch.mapTo(HashSet()) { it.mangaId })
						.associateBy { it.manga.id }
					val ratings = database.getChapterRatingsDao()
					var omitted = 0
					for (entry in batch) {
						change?.requireRestoreAccess()
						val row = entry.toEntity(space.dbValue)
						val parent = parents[entry.mangaId]?.manga
						if (row == null || parent == null || parent.source != entry.mangaSource || parent.url != entry.mangaUrl ||
							(space == FavouriteSpace.NORMAL && !ratings.hasNormalChapter(
								row.mangaId, row.source, row.url, row.mangaId in restoredChapterParents,
							))
						) {
							omitted++
						} else {
							ratings.restore(row)
						}
					}
					change?.requireRestoreAccess()
					omitted
				}
				diagnostics.skippedChapterRatings += skipped
				count += batch.size - skipped
				diagnostics.writeState.markDatabaseCommitted()
			}
		} catch (cancel: CancellationException) {
			throw cancel
		} catch (_: Exception) {
			return CompositeResult.failure(IllegalArgumentException("Invalid chapter ratings backup section"))
		}
		return CompositeResult.success(count)
	}

	private fun JsonReader.readCurrentJsonValue(): String {
		val output = StringWriter()
		val writer = JsonWriter(output)
		copyJsonValue(this, writer)
		writer.flush()
		return output.toString()
	}

	private fun copyJsonValue(reader: JsonReader, writer: JsonWriter) {
		when (reader.peek()) {
			JsonToken.BEGIN_OBJECT -> {
				reader.beginObject()
				writer.beginObject()
				while (reader.hasNext()) {
					writer.name(reader.nextName())
					copyJsonValue(reader, writer)
				}
				reader.endObject()
				writer.endObject()
			}
			JsonToken.BEGIN_ARRAY -> {
				reader.beginArray()
				writer.beginArray()
				while (reader.hasNext()) copyJsonValue(reader, writer)
				reader.endArray()
				writer.endArray()
			}
			JsonToken.STRING -> writer.value(reader.nextString())
			JsonToken.NUMBER -> writer.value(BigDecimal(reader.nextString()))
			JsonToken.BOOLEAN -> writer.value(reader.nextBoolean())
			JsonToken.NULL -> {
				reader.nextNull()
				writer.nullValue()
			}
			JsonToken.END_DOCUMENT,
			JsonToken.END_ARRAY,
			JsonToken.END_OBJECT,
			JsonToken.NAME,
			-> error("Unexpected JSON token ${reader.peek()}")
		}
	}

	private suspend fun restoreMangaPrefs(
		input: InputStream,
		restoredMangaIds: MutableSet<Long>,
		diagnostics: RestoreDiagnostics,
		onBatchProcessed: suspend (Int) -> Unit,
	): CompositeResult {
		var result = CompositeResult.EMPTY
		val batch = ArrayList<MangaPrefsBackup>(RESTORE_DB_BATCH_SIZE)

		suspend fun flush() {
			if (batch.isEmpty()) return
			result += restoreMangaPrefsBatch(batch, restoredMangaIds, diagnostics)
			onBatchProcessed(batch.size)
			batch.clear()
		}

		for (item in input.readJsonArray<MangaPrefsBackup>(serializer())) {
			// Embedded cover data may be several MiB. Never retain multiple cover payloads in one batch;
			// metadata-only profiles still use the normal 256-row DB batch.
			if (item.prefs.coverData != null) {
				flush()
				result += restoreMangaPrefsBatch(listOf(item), restoredMangaIds, diagnostics)
				onBatchProcessed(1)
			} else {
				batch += item
				if (batch.size >= RESTORE_DB_BATCH_SIZE) flush()
			}
		}
		flush()
		return result
	}

	private suspend fun restoreMangaPrefsBatch(
		batch: List<MangaPrefsBackup>,
		restoredMangaIds: MutableSet<Long>,
		diagnostics: RestoreDiagnostics,
	): CompositeResult {
		if (batch.isEmpty()) return CompositeResult.EMPTY
		var result = CompositeResult.EMPTY
		val mangaIds = batch.map { item ->
			requireMangaReference("MANGA_PREFS", item.manga.id, item.prefs.mangaId)
			item.manga.id
		}
		val currentCoverById = database.getPreferencesDao()
			.findByIds(mangaIds)
			.associate { it.mangaId to it.coverUrlOverride }
		val prepared = ArrayList<Pair<MangaPrefsBackup, String?>>(batch.size)
		for (item in batch) {
			if (database.getMangaDao().blocksPersonalData(item.manga.id)) {
				diagnostics.skippedPersonalData = true
				continue
			}
			val preparation = runCatchingCancellable {
				val prefs = item.prefs
				val mangaId = item.manga.id
				val currentCover = currentCoverById[mangaId]
				val resolvedCover = when {
					prefs.coverData != null -> coverCodec.materialize(
						mangaId = mangaId,
						coverData = prefs.coverData,
						coverFileExtension = prefs.coverFileExtension,
						previousUrl = null,
					) ?: currentCover
					coverCodec.isPortableCoverUrl(prefs.coverUrlOverride) -> prefs.coverUrlOverride
					else -> currentCover
				}
				item to resolvedCover
			}
			if (preparation.isSuccess) prepared += preparation.getOrThrow() else result += preparation
		}
		if (prepared.isEmpty()) return result

		val pendingMangaIds = LinkedHashSet<Long>()
		prepared.forEach { (item, _) ->
			if (item.manga.id !in restoredMangaIds) pendingMangaIds += item.manga.id
		}
		val batchRestore = runCatchingCancellable {
			database.withTransaction {
				val existingSourceById = if (pendingMangaIds.isEmpty()) {
					emptyMap<Long, String>()
				} else {
					database.getMangaDao().findByIds(pendingMangaIds).associate { it.manga.id to it.manga.source }
				}
				val inserted = HashSet<Long>()
				for ((item, resolvedCover) in prepared) {
					val id = item.manga.id
					if (database.getMangaDao().blocksPersonalData(id)) {
						diagnostics.skippedPersonalData = true
						pendingMangaIds.remove(id)
						continue
					}
					if (id !in restoredMangaIds && inserted.add(id)) {
						database.upsertMangaBackup(item.manga, existingSourceById[id])
					}
					database.getPreferencesDao().upsert(item.prefs.toEntity(resolvedCover).copy(mangaId = id))
				}
			}
		}
		if (batchRestore.isSuccess) {
			restoredMangaIds.addAll(pendingMangaIds)
			result += CompositeResult.success(prepared.size)
		} else {
			for ((item, resolvedCover) in prepared) {
				val single = runCatchingCancellable {
					database.withTransaction {
						if (database.getMangaDao().blocksPersonalData(item.manga.id)) {
							diagnostics.skippedPersonalData = true
							return@withTransaction
						}
						if (item.manga.id !in restoredMangaIds) database.upsertMangaBackup(item.manga)
						database.getPreferencesDao().upsert(
							item.prefs.toEntity(resolvedCover).copy(mangaId = item.manga.id),
						)
					}
				}
				if (single.isSuccess) restoredMangaIds.add(item.manga.id)
				result += single
			}
		}
		return result
	}

	private suspend fun MangaDatabase.upsertMangaBackup(manga: MangaBackup) {
		val existingSource = getMangaDao().find(manga.id)?.manga?.source
		upsertMangaBackup(manga, existingSource)
	}

	private suspend fun MangaDatabase.upsertMangaBackup(manga: MangaBackup, existingSource: String?) {
		require(existingSource == null || existingSource == manga.source) {
			"Backup manga identity collision for id=${manga.id}: existing source=$existingSource, backup source=${manga.source}"
		}
		if (existingSource != null && getMangaDao().blocksPersonalData(manga.id)) return
		val tags = manga.tags.map { it.toEntity() }
		if (tags.isNotEmpty()) getTagsDao().upsert(tags)
		getMangaDao().upsert(manga.toEntity(), tags)
	}

	private suspend fun <T> Sequence<T>.restoreMangaToDb(
		restoredMangaIds: MutableSet<Long>,
		onBatchProcessed: suspend (Int) -> Unit,
		mangaOf: (T) -> MangaBackup,
		validateIdentity: (T, MangaBackup) -> Unit = { _, _ -> },
		onRecordRestored: (T) -> Unit = {},
		block: suspend MangaDatabase.(T) -> Unit,
	): CompositeResult {
		var result = CompositeResult.EMPTY
		for (batch in chunked(RESTORE_DB_BATCH_SIZE)) {
			val batchRestore = runCatchingCancellable {
				database.withTransaction {
					val pendingManga = LinkedHashMap<Long, MangaBackup>()
					for (item in batch) {
						val manga = mangaOf(item)
						validateIdentity(item, manga)
						if (manga.id !in restoredMangaIds) {
							val previous = pendingManga.putIfAbsent(manga.id, manga)
							require(previous == null || previous.source == manga.source) {
								"Backup contains conflicting manga snapshots for id=${manga.id}"
							}
						}
					}
					val existingSourceById = if (pendingManga.isEmpty()) {
						emptyMap<Long, String>()
					} else {
						database.getMangaDao().findByIds(pendingManga.keys).associate { it.manga.id to it.manga.source }
					}
					val inserted = HashSet<Long>()
					for (item in batch) {
						val manga = mangaOf(item)
						if (manga.id !in restoredMangaIds && inserted.add(manga.id)) {
							database.upsertMangaBackup(manga, existingSourceById[manga.id])
						}
						database.block(item)
					}
					pendingManga.keys
				}
			}
			if (batchRestore.isSuccess) {
				restoredMangaIds.addAll(batchRestore.getOrThrow())
				batch.forEach(onRecordRestored)
				result += CompositeResult.success(batch.size)
			} else {
				for (item in batch) {
					val manga = mangaOf(item)
					val single = runCatchingCancellable {
						validateIdentity(item, manga)
						database.withTransaction {
							if (manga.id !in restoredMangaIds) database.upsertMangaBackup(manga)
							database.block(item)
						}
					}
					if (single.isSuccess) {
						restoredMangaIds.add(manga.id)
						onRecordRestored(item)
					}
					result += single
				}
			}
			onBatchProcessed(batch.size)
		}
		return result
	}

	private suspend fun <T> Sequence<T>.restoreToDb(
		onBatchProcessed: suspend (Int) -> Unit = {},
		filterBatch: suspend MangaDatabase.(List<T>) -> List<T> = { it },
		onSkipped: (Int) -> Unit = {},
		block: suspend MangaDatabase.(T) -> Unit,
	): CompositeResult {
		var result = CompositeResult.EMPTY
		suspend fun restoreBatch(batch: List<T>) = runCatchingCancellable {
			database.withTransaction {
				val eligible = database.filterBatch(batch)
				for (item in eligible) database.block(item)
				eligible.size
			}
		}
		for (batch in chunked(RESTORE_DB_BATCH_SIZE)) {
			val count = restoreBatch(batch).getOrNull()
			if (count != null) {
				result += CompositeResult.success(count)
				onSkipped(batch.size - count)
			} else {
				for (item in batch) {
					val row = restoreBatch(listOf(item))
					if (row.getOrNull() == 0) onSkipped(1) else result += row
				}
			}
			onBatchProcessed(batch.size)
		}
		return result
	}

	private suspend fun restoreAppSettings(input: InputStream, diagnostics: RestoreDiagnostics): CompositeResult {
		return runCatchingCancellable {
			val map = json.decodeFromStream<Map<String, BackupPrimitive>>(input)
			val applied = database.withTransaction {
				val dao = database.getMangaDao()
				settings.restoreNormalSettings(map, dao.privateOnlyExportIds().toSet(), dao.personalBlockedIds().toSet()) {
					diagnostics.skippedPersonalData = true
				}
			}
			if (!applied) return CompositeResult.EMPTY
		}.let { CompositeResult.EMPTY + it }
	}

	private fun restoreReaderGridSettings(input: InputStream): CompositeResult {
		return runCatchingCancellable {
			val map = json.decodeFromStream<Map<String, BackupPrimitive>>(input)
			if (map.isEmpty()) return CompositeResult.EMPTY
			tapGridSettings.upsertAll(map.toRawMap())
		}.let { CompositeResult.EMPTY + it }
	}

	private suspend fun restoreSourceSettings(
		input: InputStream,
		onItemProcessed: suspend (Int) -> Unit,
	): CompositeResult {
		var result = CompositeResult.EMPTY
		for (entry in input.readJsonArray<SourceSettingsBackup>(serializer())) {
			if (entry.values.isEmpty()) continue
			result += runCatchingCancellable {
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
			onItemProcessed(1)
		}
		return result
	}

	private fun Map<String, *>.mapNotNullToBackupValues(): Map<String, BackupPrimitive> {
		val out = LinkedHashMap<String, BackupPrimitive>(size)
		for ((key, value) in this) {
			BackupPrimitive.of(value)?.let { out[key] = it }
		}
		return out
	}

	private fun Map<String, BackupPrimitive>.toRawMap(): Map<String, Any?> {
		val out = LinkedHashMap<String, Any?>(size)
		for ((key, value) in this) out[key] = value.rawValue()
		return out
	}

	private suspend fun ZipOutputStream.writeDownloadPathHints(
		allowedSpaces: Set<FavouriteSpace>,
		exportedMangaIdsBySpace: Map<FavouriteSpace, Set<Long>>,
	) {
		val spaces = FavouriteSpace.entries.filter { it in allowedSpaces }
		val hints = ArrayList<DownloadPathHintBackup>()
		for (space in spaces) {
			val roots = downloadDestinations.readableRoots(space)
			val boundary = downloadDestinations.physicalBoundary(space) ?: continue
			for (entry in database.getFavouriteDownloadIndexDao().findEntries(space.dbValue)) {
				if (!DownloadPathHintPolicy.isHintAllowed(space, allowedSpaces, entry.mangaId, exportedMangaIdsBySpace)) continue
				if (!boundary.allowsFile(File(entry.path), owned = true)) continue
				val path = File(entry.path).canonicalPath
				if (database.getFavouriteDownloadIndexDao().findEntriesByPath(path).any { it.space != entry.space }) continue
				val root = roots.filter { path.startsWith(it.canonicalPath + File.separator) }.maxByOrNull { it.canonicalPath.length }
					?: continue
				hints += DownloadPathHintBackup(
					mangaId = entry.mangaId,
					space = space.dbValue,
					relativePath = path.removePrefix(root.canonicalPath + File.separator),
				)
			}
		}
		if (hints.isEmpty()) return
		putNextEntry(ZipEntry(DOWNLOAD_PATHS_ENTRY))
		try {
			json.encodeToStream(serializer<List<DownloadPathHintBackup>>(), hints, this)
		} finally {
			closeEntry()
			flush()
		}
	}

	private fun resolveDownloadPathHints(
		hints: List<DownloadPathHintBackup>,
		allowedSpaces: Set<FavouriteSpace>,
	): List<DownloadPathHint> {
		val resolved = ArrayList<DownloadPathHint>()
		for (hint in hints) {
			val space = FavouriteSpace.fromDb(hint.space)
			if (space !in allowedSpaces) continue
			val relative = File(hint.relativePath)
			if (relative.isAbsolute || hint.relativePath.split('/', '\\').any { it == ".." }) continue
			for (root in downloadDestinations.readableRoots(space)) {
				val raw = File(root, hint.relativePath)
				if (downloadDestinations.physicalBoundary(space)?.allowsFile(raw) != true) continue
				val candidate = raw.canonicalFile
				if (!candidate.path.startsWith(root.canonicalPath + File.separator)) continue
				if (candidate.exists()) {
					resolved += DownloadPathHint(hint.mangaId, space, candidate)
					break
				}
			}
		}
		return resolved
	}

	companion object {
		internal const val MIYORARE_METADATA_ENTRY = "miyorare_metadata"
		internal const val READER_JOURNEY_ENTRY = "reader_journey"
		internal const val LEGACY_JOURNEY_ENTRY = "legacy_journey"
		internal const val READER_ACHIEVEMENTS_ENTRY = "reader_journey_achievements"
		internal const val CATEGORY_SETS_ENTRY = "category_sets"
		internal const val PRIVATE_FAVOURITES_ENTRY = "private_favourites"
		internal const val PRIVATE_NOTES_ENTRY = "private_reading_notes_v2"
		internal const val NORMAL_NOTES_ENTRY = "normal_reading_notes_v2"
		internal const val PRIVATE_RATINGS_ENTRY = "private_chapter_ratings_v1"
		internal const val NORMAL_RATINGS_ENTRY = "normal_chapter_ratings_v1"
		internal const val DOWNLOAD_PATHS_ENTRY = "download_paths"
		private const val BACKUP_DB_BATCH_SIZE = 256
		private const val RESTORE_DB_BATCH_SIZE = 256
	}
}
