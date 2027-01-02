package org.koitharu.kotatsu.backup

import org.koitharu.kotatsu.details.data.ReadingNoteEntity

import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.serializer
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.model.MihonBackupCategory
import org.koitharu.kotatsu.backup.model.MihonBackupChapter
import org.koitharu.kotatsu.backup.model.MihonBackupExtensionRepo
import org.koitharu.kotatsu.backup.model.MihonBackupManga
import org.koitharu.kotatsu.backup.model.MihonBackupPreference
import org.koitharu.kotatsu.backup.model.MihonBackupSource
import org.koitharu.kotatsu.backup.model.MihonBackupSourcePreferences
import org.koitharu.kotatsu.backup.model.MihonBooleanPreferenceValue
import org.koitharu.kotatsu.backup.model.MihonFloatPreferenceValue
import org.koitharu.kotatsu.backup.model.MihonIntPreferenceValue
import org.koitharu.kotatsu.backup.model.MihonLongPreferenceValue
import org.koitharu.kotatsu.backup.model.MihonStringPreferenceValue
import org.koitharu.kotatsu.backup.model.MihonStringSetPreferenceValue
import org.koitharu.kotatsu.bookmarks.data.BookmarkEntity
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.ChapterEntity
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.core.db.entity.TagEntity
import org.koitharu.kotatsu.core.exceptions.BadBackupFormatException
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.chapterReadKey
import org.koitharu.kotatsu.core.prefs.SourceSettings
import org.koitharu.kotatsu.core.util.progress.Progress
import org.koitharu.kotatsu.details.data.ChapterPersonalKey
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.mihon.MihonExtensionLoader
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.mihon.model.mihonChapterId
import org.koitharu.kotatsu.mihon.model.mihonMangaId
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.settings.sources.catalog.ExtensionStoreRecord
import org.koitharu.kotatsu.settings.sources.catalog.ExtensionStoreRegistry
import org.koitharu.kotatsu.settings.sources.catalog.normalizeExtensionStoreUrl
import org.koitharu.kotatsu.settings.sources.catalog.stableExtensionStoreId
import org.koitharu.kotatsu.stats.data.StatsEntity
import org.koitharu.kotatsu.tracker.data.TrackEntity
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.text.Collator
import java.util.Locale
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

internal fun decodeMihonCategorySortOrder(flags: Long): ListSortOrder? {
  val isAscending = flags and MIHON_CATEGORY_SORT_DIRECTION_MASK != 0L
  return when (flags and MIHON_CATEGORY_SORT_TYPE_MASK) {
    MIHON_SORT_ALPHABETICAL -> if (isAscending) ListSortOrder.ALPHABETIC else ListSortOrder.ALPHABETIC_REVERSE
    MIHON_SORT_LAST_READ -> if (isAscending) ListSortOrder.LONG_AGO_READ else ListSortOrder.LAST_READ
    MIHON_SORT_UNREAD_COUNT -> if (isAscending) ListSortOrder.UNREAD_COUNT_ASC else ListSortOrder.UNREAD_COUNT
    MIHON_SORT_TOTAL_CHAPTERS -> if (isAscending) ListSortOrder.TOTAL_CHAPTERS_ASC else ListSortOrder.TOTAL_CHAPTERS
    MIHON_SORT_LATEST_CHAPTER -> if (isAscending) ListSortOrder.LATEST_CHAPTER_ASC else ListSortOrder.LATEST_CHAPTER
    MIHON_SORT_DATE_ADDED -> if (isAscending) ListSortOrder.OLDEST else ListSortOrder.NEWEST
    MIHON_SORT_LAST_UPDATE,
    MIHON_SORT_CHAPTER_FETCH_DATE,
    MIHON_SORT_TRACKER_MEAN,
    MIHON_SORT_RANDOM,
    -> null
    else -> null
  }
}

internal fun favouriteSpaceForMihonRestoreTarget(target: MihonRestoreTarget): FavouriteSpace = when (target) {
  MihonRestoreTarget.NORMAL -> FavouriteSpace.NORMAL
  MihonRestoreTarget.PRIVATE -> FavouriteSpace.PRIVATE
}

private fun MihonBackupManga.isLibraryEntry(): Boolean = favorite || categories.isNotEmpty()

/**
 * Mihon's library always applies an ascending title comparator after the primary sort comparator.
 * For Date Added this means equal timestamps are ordered by a PRIMARY-strength Collator using the
 * current device locale. Store that rank in favourites.sort_key so SQLite can reproduce Mihon's
 * exact tie order for restored rows without changing the original dateAdded value.
 */
internal fun buildMihonDateAddedTieRanks(
  manga: List<MihonBackupManga>,
  locale: Locale = Locale.getDefault(),
): IntArray = buildMihonTitleTieRanks(manga.map { it.title }, locale)

private fun buildMihonTitleTieRanks(
  titles: List<String>,
  locale: Locale = Locale.getDefault(),
): IntArray {
  val collator = Collator.getInstance(locale).apply {
    strength = Collator.PRIMARY
  }
  val orderedIndices = titles.indices.sortedWith(Comparator { left, right ->
    val titleCompare = collator.compare(
      titles[left].lowercase(),
      titles[right].lowercase(),
    )
    if (titleCompare != 0) titleCompare else left.compareTo(right)
  })
  return IntArray(titles.size).also { ranks ->
    orderedIndices.forEachIndexed { rank, index ->
      ranks[index] = rank
    }
  }
}

private const val MIHON_CATEGORY_SORT_TYPE_MASK = 0b00111100L
private const val MIHON_CATEGORY_SORT_DIRECTION_MASK = 0b01000000L
private const val MIHON_SORT_ALPHABETICAL = 0b00000000L
private const val MIHON_SORT_LAST_READ = 0b00000100L
private const val MIHON_SORT_LAST_UPDATE = 0b00001000L
private const val MIHON_SORT_UNREAD_COUNT = 0b00001100L
private const val MIHON_SORT_TOTAL_CHAPTERS = 0b00010000L
private const val MIHON_SORT_LATEST_CHAPTER = 0b00010100L
private const val MIHON_SORT_CHAPTER_FETCH_DATE = 0b00011000L
private const val MIHON_SORT_DATE_ADDED = 0b00011100L
private const val MIHON_SORT_TRACKER_MEAN = 0b00100000L
private const val MIHON_SORT_RANDOM = 0b00111100L

@Singleton
class MihonBackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: MangaDatabase,
    private val settings: AppSettings,
    private val mihonExtensionManager: MihonExtensionManager,
    private val mihonExtensionLoader: MihonExtensionLoader,
    private val extensionStoreRegistry: ExtensionStoreRegistry,
    private val favouriteContentTypeStore: FavouriteContentTypeStore,
) {

  data class Options(
    val libraryEntries: Boolean = true,
    val appSettings: Boolean = true,
    val sourceSettings: Boolean = true,
    val extensionRepoSettings: Boolean = true,
    val tracking: Boolean = true,
  )

  data class RestoreReport(
    val restoredMangaCount: Int,
    val restoredTrackingCount: Int,
    val missingSources: List<String>,
    val missingTrackers: List<Int>,
    val restoredSettingsCount: Int = 0,
    val skippedSettingsCount: Int = 0,
    val unsupportedTopLevelFields: Long = 0,
    val undecodedAppPreferences: Int = 0,
    val undecodedSourcePreferences: Int = 0,
    val undecodedExtensionRepos: Int = 0,
    val skippedSourcePreferenceGroups: Int = 0,
    val skippedExtensionRepos: Int = 0,
    val skippedPersonalData: Boolean = false,
  ) {
    val hasCompatibilityWarnings: Boolean
      get() = skippedPersonalData || missingSources.isNotEmpty() || missingTrackers.isNotEmpty() ||
        unsupportedTopLevelFields > 0 || undecodedAppPreferences > 0 ||
        undecodedSourcePreferences > 0 || undecodedExtensionRepos > 0

    fun formatDetails(context: Context): String = buildString {
      append(context.getString(R.string.backup_operation_restored_count, restoredMangaCount))
      if (skippedPersonalData) append('\n').append(context.getString(R.string.personal_data_skipped))
      if (restoredSettingsCount > 0 || skippedSettingsCount > 0) {
        append('\n')
        append(context.getString(R.string.restore_report_app_settings, restoredSettingsCount, skippedSettingsCount))
      }
      if (skippedSourcePreferenceGroups > 0 || skippedExtensionRepos > 0) {
        append('\n')
        append(context.getString(R.string.restore_report_skipped_global_settings, skippedSourcePreferenceGroups, skippedExtensionRepos))
      }
      if (restoredTrackingCount > 0 || missingTrackers.isNotEmpty()) {
        append('\n')
        append(context.getString(R.string.restore_report_tracking_counts, restoredTrackingCount, missingTrackers.size))
      }
      if (hasCompatibilityWarnings) {
        append('\n')
        append(context.getString(R.string.restore_report_completed_with_warnings))
        if (missingSources.isNotEmpty()) {
          append('\n')
          append(context.getString(R.string.restore_report_missing_source_count, missingSources.size))
        }
        if (unsupportedTopLevelFields > 0) {
          append('\n')
          append(context.getString(R.string.restore_report_unsupported_fields, unsupportedTopLevelFields))
        }
        if (undecodedAppPreferences > 0 || undecodedSourcePreferences > 0 || undecodedExtensionRepos > 0) {
          append('\n')
          append(context.getString(
            R.string.restore_report_optional_decode_counts,
            undecodedAppPreferences,
            undecodedSourcePreferences,
            undecodedExtensionRepos,
          ))
        }
        append('\n')
        append(context.getString(R.string.restore_report_nested_limit))
      }
    }
  }

  private class RestoreAccumulator(
    missingSources: List<String>,
    missingTrackers: List<Int>,
    private val scan: BackupScan,
    val writeState: RestoreWriteState,
  ) {
    // The scan already deduplicates by source ID, not display name.
    private val missingSources = missingSources.toList()
    val missingTrackers = missingTrackers.toMutableSet()
    val categoryTypes = LinkedHashMap<Long, FavouriteContentType>()
    var restoredMangaCount = 0
    var restoredTrackingCount = 0
    var restoredSettingsCount = 0
    var skippedSettingsCount = 0
    var skippedPersonalData = false

    fun toReport() = RestoreReport(
      restoredMangaCount = restoredMangaCount,
      restoredTrackingCount = restoredTrackingCount,
      missingSources = missingSources.sorted(),
      missingTrackers = missingTrackers.sorted(),
      restoredSettingsCount = restoredSettingsCount,
      skippedSettingsCount = skippedSettingsCount,
      skippedPersonalData = skippedPersonalData,
      unsupportedTopLevelFields = scan.unsupportedTopLevelFields,
      undecodedAppPreferences = scan.undecodedAppPreferences,
      undecodedSourcePreferences = scan.undecodedSourcePreferences,
      undecodedExtensionRepos = scan.undecodedExtensionRepos,
    )
  }

  private data class CategoryMembership(
    val type: FavouriteContentType,
    val orders: List<Long>,
  )

  private data class BackupScan(
    val categories: MutableList<MihonBackupCategory> = ArrayList(),
    val sources: MutableList<MihonBackupSource> = ArrayList(),
    val preferences: MutableList<MihonBackupPreference> = ArrayList(),
    var undecodedAppPreferences: Int = 0,
    var undecodedSourcePreferences: Int = 0,
    var undecodedExtensionRepos: Int = 0,
    var unsupportedTopLevelFields: Long = 0,
    val sourcePreferences: MutableList<MihonBackupSourcePreferences> = ArrayList(),
    val extensionRepos: MutableList<MihonBackupExtensionRepo> = ArrayList(),
    val titles: MutableList<String> = ArrayList(),
    val categoryMemberships: MutableList<CategoryMembership> = ArrayList(),
    val sourceIds: MutableSet<Long> = LinkedHashSet(),
    val trackerIds: MutableSet<Int> = LinkedHashSet(),
    var totalChapters: Int = 0,
  )

  private data class IndexedManga(
    val index: Int,
    val manga: MihonBackupManga,
  )

  private data class PendingFavourite(
    val categoryId: Long,
    val sortKey: Int,
    val createdAt: Long,
  )

  private data class PendingRestore(
    val manga: MangaEntity,
    val tags: List<TagEntity>,
    val chapters: List<ChapterEntity>,
    val favourites: List<PendingFavourite>,
    val history: HistoryEntity?,
    val stats: StatsEntity?,
    val bookmarks: List<BookmarkEntity>,
    val scrobblings: List<ScrobblingEntity>,
    val track: TrackEntity?,
    val contentType: FavouriteContentType,
    val readOverrides: Map<Long, Boolean>,
    val note: String?,
  )

  private inner class CategoryResolver(
    private val backupCategories: List<MihonBackupCategory>,
    private val accumulator: RestoreAccumulator,
    target: MihonRestoreTarget,
  ) {
    private val dao = db.getFavouriteCategoriesDao()
    private val space = favouriteSpaceForMihonRestoreTarget(target)
    private val idByOrderAndType = HashMap<Pair<Long, FavouriteContentType>, Long>()
    private val idByTitleAndType = HashMap<Pair<String, FavouriteContentType>, Long>()
    private val defaultCategoryIdByType = HashMap<FavouriteContentType, Long>()

    suspend fun prepare(memberships: List<CategoryMembership>) {
      val existingCategories = when (space) {
        FavouriteSpace.NORMAL -> dao.findAll()
        FavouriteSpace.PRIVATE -> dao.findAllInSpace(space.dbValue)
      }
      existingCategories.forEach { category ->
        val id = category.categoryId.toLong()
        val type = if (favouriteContentTypeStore.isCategoryForType(id, FavouriteContentType.NOVEL)) {
          FavouriteContentType.NOVEL
        } else {
          FavouriteContentType.MANGA
        }
        idByTitleAndType[category.title to type] = id
      }

      val typesByOrder = HashMap<Long, MutableSet<FavouriteContentType>>()
      val uncategorizedTypes = linkedSetOf<FavouriteContentType>()
      memberships.forEach { membership ->
        if (membership.orders.isEmpty()) {
          uncategorizedTypes += membership.type
        } else {
          membership.orders.forEach { order ->
            typesByOrder.getOrPut(order) { linkedSetOf() } += membership.type
          }
        }
      }

      backupCategories.sortedBy { it.order }.forEach { category ->
        val title = category.name.trim()
        if (title.isEmpty()) return@forEach
        val sortOrder = decodeMihonCategorySortOrder(category.flags)
        typesByOrder[category.order].orEmpty().forEach { type ->
          idByOrderAndType[category.order to type] = categoryIdForTitle(title, type, sortOrder)
        }
      }

      memberships.forEach { membership ->
        if (membership.orders.none { idByOrderAndType.containsKey(it to membership.type) }) {
          uncategorizedTypes += membership.type
        }
      }
      uncategorizedTypes.forEach { type ->
        defaultCategoryIdByType[type] = categoryIdForTitle(DEFAULT_CATEGORY_TITLE, type)
      }
    }

    fun resolve(orders: List<Long>, type: FavouriteContentType): List<Long> {
      val ids = orders.mapNotNull { idByOrderAndType[it to type] }.distinct()
      return ids.ifEmpty { listOfNotNull(defaultCategoryIdByType[type]) }
    }

    private suspend fun categoryIdForTitle(
      title: String,
      type: FavouriteContentType,
      sortOrder: ListSortOrder? = null,
    ): Long {
      val key = title to type
      idByTitleAndType[key]?.let { id ->
        sortOrder?.let { dao.updateOrder(id, it.name) }
        dao.updateVisibility(id, true)
        accumulator.categoryTypes[id] = type
        return id
      }
      val id = dao.insert(
        FavouriteCategoryEntity(
          categoryId = 0,
          createdAt = System.currentTimeMillis(),
          sortKey = dao.getNextSortKey(space),
          title = title,
          order = (sortOrder ?: ListSortOrder.ALPHABETIC).name,
          track = space == FavouriteSpace.NORMAL,
          downloadNewChapters = false,
          isVisibleInLibrary = true,
          deletedAt = 0,
          space = space.dbValue,
        ),
      )
      idByTitleAndType[key] = id
      accumulator.categoryTypes[id] = type
      return id
    }
  }

  suspend fun analyzeBackup(uri: Uri, options: Options = Options()): RestoreReport = withContext(Dispatchers.IO) {
    val scan = scanBackup(uri, options)
    runCatching { mihonExtensionManager.ensureReady() }
    buildDiagnostics(scan, options).toReport()
  }

  suspend fun restoreBackup(
    uri: Uri,
    options: Options = Options(),
    target: MihonRestoreTarget = MihonRestoreTarget.NORMAL,
    writeState: RestoreWriteState = RestoreWriteState(),
    privateBookmarkAccess: BookmarkAccess? = null,
    onProgress: (Progress) -> Unit = {},
  ): RestoreReport {
    val access = when (target) {
      MihonRestoreTarget.NORMAL -> BookmarkAccess.normal
      MihonRestoreTarget.PRIVATE -> privateBookmarkAccess?.takeIf { it.space == FavouriteSpace.PRIVATE }
    }
    return withContext(Dispatchers.IO) {
      val scan = scanBackup(uri, options)
      if (options.libraryEntries || target == MihonRestoreTarget.NORMAL) {
        runCatching { mihonExtensionManager.ensureReady() }
      }
      val accumulator = buildDiagnostics(scan, options, writeState)

      if (options.libraryEntries) {
        writeState.markWriteAttempt()
        val categoryResolver = CategoryResolver(scan.categories, accumulator, target)
        db.withTransaction {
          categoryResolver.prepare(scan.categoryMemberships)
        }
        if (accumulator.categoryTypes.isNotEmpty()) writeState.markDatabaseCommitted()
        restoreMangaStream(
          uri = uri,
          scan = scan,
          options = options,
          accumulator = accumulator,
          categoryResolver = categoryResolver,
          target = target,
          access = access,
          onProgress = onProgress,
        )
      }

      // Default options select every section. Only a Normal import may write shared settings.
      if (target != MihonRestoreTarget.NORMAL) {
        applyRestoredUiState(accumulator)
        return@withContext accumulator.toReport().copy(
          skippedSettingsCount = scan.preferences.size + scan.undecodedAppPreferences,
          skippedSourcePreferenceGroups = scan.sourcePreferences.size,
          skippedExtensionRepos = scan.extensionRepos.size,
        )
      }

      if (options.appSettings) {
        val plan = ExternalPreferenceImportPolicy.plan(scan.preferences)
        if (plan.values.isNotEmpty()) {
          writeState.markWriteAttempt()
          settings.upsertAll(plan.values)
        }
        accumulator.restoredSettingsCount = plan.values.size
        accumulator.skippedSettingsCount = plan.skippedCount + scan.undecodedAppPreferences
      }
      if (options.sourceSettings) {
        if (scan.sourcePreferences.isNotEmpty()) writeState.markWriteAttempt()
        restoreSourcePreferences(scan.sourcePreferences, accumulator)
      }
      if (options.extensionRepoSettings) {
        writeState.markWriteAttempt()
        restoreExtensionRepo(scan.extensionRepos)
      }
      applyRestoredUiState(accumulator)
      accumulator.toReport()
    }
  }

  private fun buildDiagnostics(
    scan: BackupScan,
    options: Options,
    writeState: RestoreWriteState = RestoreWriteState(),
  ): RestoreAccumulator {
    val sourceTitles = scan.sources.associate { it.sourceId to it.name }
    val missingSources = if (options.libraryEntries) {
      val missingById = scan.sourceIds.asSequence()
        .filter { it > 0L }
        .filter { mihonExtensionManager.getMihonMangaSourceById(it) == null }
        .associateWith { sourceId -> sourceTitles[sourceId].orEmpty().ifBlank { sourceId.toString() } }
      // The install prompt also consumes these labels. Disambiguate only repeated names.
      val labelCounts = missingById.values.groupingBy { it }.eachCount()
      missingById.map { (sourceId, label) ->
        if (labelCounts.getValue(label) > 1) "$label ($sourceId)" else label
      }
    } else {
      emptyList()
    }
    val missingTrackers = if (options.libraryEntries && options.tracking) {
      scan.trackerIds.filter { mihonTrackerToScrobblerId(it) == null }
    } else {
      emptyList()
    }
    return RestoreAccumulator(
      missingSources = missingSources,
      missingTrackers = missingTrackers,
      scan = scan,
      writeState = writeState,
    )
  }

  private suspend fun scanBackup(uri: Uri, options: Options): BackupScan {
    val scan = BackupScan()
    try {
      openBackupPayload(uri).use { input ->
        MihonBackupWire.forEachMessage(input, onSkippedScalar = { scan.unsupportedTopLevelFields++ }) { fieldNumber, payload ->
          when (fieldNumber) {
            MihonBackupWire.FIELD_MANGA -> {
              val manga = MihonBackupWire.decodeMessage(payload, serializer<MihonBackupManga>())
              if (options.libraryEntries) {
                scan.titles += manga.title
                scan.totalChapters = (scan.totalChapters.toLong() + manga.chapters.size)
                  .coerceAtMost(Int.MAX_VALUE.toLong())
                  .toInt()
                scan.sourceIds += manga.source
                if (manga.isLibraryEntry()) {
                  scan.categoryMemberships += CategoryMembership(
                    type = contentTypeForSource(manga.source),
                    orders = manga.categories.toList(),
                  )
                }
              }
              if (options.tracking) {
                manga.tracking.forEach { scan.trackerIds += it.syncId }
              }
            }
            MihonBackupWire.FIELD_CATEGORY -> scan.categories +=
              MihonBackupWire.decodeMessage(payload, serializer<MihonBackupCategory>())
            MihonBackupWire.FIELD_SOURCE -> scan.sources +=
              MihonBackupWire.decodeMessage(payload, serializer<MihonBackupSource>())
            MihonBackupWire.FIELD_PREFERENCE -> if (options.appSettings) {
              val preference = decodeOptional<MihonBackupPreference>(payload)
              if (preference == null) scan.undecodedAppPreferences++ else scan.preferences.add(preference)
            }
            MihonBackupWire.FIELD_SOURCE_PREFERENCE -> if (options.sourceSettings) {
              val preference = decodeOptional<MihonBackupSourcePreferences>(payload)
              if (preference == null) scan.undecodedSourcePreferences++ else scan.sourcePreferences.add(preference)
            }
            MihonBackupWire.FIELD_EXTENSION_REPO -> if (options.extensionRepoSettings) {
              val repo = decodeOptional<MihonBackupExtensionRepo>(payload)
              if (repo == null) scan.undecodedExtensionRepos++ else scan.extensionRepos.add(repo)
            }
            else -> scan.unsupportedTopLevelFields++
          }
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      if (e is BadBackupFormatException) throw e
      throw BadBackupFormatException(e)
    }
    if (options.libraryEntries && scan.titles.isEmpty()) {
      throw BadBackupFormatException(IOException("Mihon backup contains no manga entries"))
    }
    return scan
  }

  private inline fun <reified T> decodeOptional(payload: ByteArray): T? {
    return try {
      MihonBackupWire.decodeMessage(payload, serializer<T>())
    } catch (_: SerializationException) {
      // Newer Mihon versions may add preference value variants unknown to this build. Preferences
      // are optional; keep restoring the portable library data just like the previous fallback model.
      null
    }
  }

  private fun openBackupPayload(uri: Uri): InputStream {
    val raw = context.contentResolver.openInputStream(uri) ?: throw BadBackupFormatException(null)
    val input = BufferedInputStream(raw, IO_BUFFER_SIZE)
    input.mark(2)
    val first = input.read()
    val second = input.read()
    input.reset()
    if (first < 0 || second < 0) {
      input.close()
      throw BadBackupFormatException(null)
    }
    return if (first == 0x1f && second == 0x8b) {
      GZIPInputStream(input, IO_BUFFER_SIZE)
    } else {
      input
    }
  }

  private suspend fun restoreMangaStream(
    uri: Uri,
    scan: BackupScan,
    options: Options,
    accumulator: RestoreAccumulator,
    categoryResolver: CategoryResolver,
    access: BookmarkAccess?,
    target: MihonRestoreTarget,
    onProgress: (Progress) -> Unit,
  ) {
    val dateAddedTieRanks = buildMihonTitleTieRanks(scan.titles)
    if (scan.totalChapters > 0) {
      onProgress(Progress(0, scan.totalChapters))
    }

    val batch = ArrayList<IndexedManga>(RESTORE_MANGA_BATCH_SIZE)
    var batchChapterCount = 0
    var mangaIndex = 0
    var restoredChapterCount = 0

    suspend fun flushBatch() {
      if (batch.isEmpty()) return
      val processedChapters = restoreMangaBatch(
        batch = batch,
        scan = scan,
        options = options,
        accumulator = accumulator,
        categoryResolver = categoryResolver,
        target = target,
        access = access,
        dateAddedTieRanks = dateAddedTieRanks,
      )
      restoredChapterCount += processedChapters
      if (scan.totalChapters > 0 && processedChapters > 0) {
        onProgress(Progress(restoredChapterCount.coerceAtMost(scan.totalChapters), scan.totalChapters))
      }
      batch.clear()
      batchChapterCount = 0
    }

    openBackupPayload(uri).use { input ->
      MihonBackupWire.forEachMessage(input) { fieldNumber, payload ->
        if (fieldNumber != MihonBackupWire.FIELD_MANGA) return@forEachMessage
        val manga = MihonBackupWire.decodeMessage(payload, serializer<MihonBackupManga>())
        batch += IndexedManga(mangaIndex++, manga)
        batchChapterCount += manga.chapters.size
        if (batch.size >= RESTORE_MANGA_BATCH_SIZE || batchChapterCount >= RESTORE_CHAPTER_BATCH_LIMIT) {
          flushBatch()
        }
      }
    }
    flushBatch()
    require(mangaIndex == scan.titles.size) {
      "Mihon backup changed between scan and restore: scanned=${scan.titles.size}, restored=$mangaIndex"
    }
  }

  private suspend fun restoreMangaBatch(
    batch: List<IndexedManga>,
    scan: BackupScan,
    options: Options,
    accumulator: RestoreAccumulator,
    categoryResolver: CategoryResolver,
    access: BookmarkAccess?,
    target: MihonRestoreTarget,
    dateAddedTieRanks: IntArray,
  ): Int {
    val now = System.currentTimeMillis()
    val pending = batch.map { indexed ->
      val item = indexed.manga
      val sourceName = resolveStoredSourceName(item.source, scan.sources)
      val mangaId = mihonMangaId(sourceName, item.url)
      val tags = item.genre.mapNotNull { title ->
        val clean = title.trim()
        if (clean.isBlank()) {
          null
        } else {
          TagEntity(
            id = "${clean.lowercase(Locale.ROOT)}:$sourceName".longHashCode(),
            title = clean,
            key = clean.lowercase(Locale.ROOT),
            source = sourceName,
            isPinned = false,
          )
        }
      }
      val orderedBackupChapters = item.chapters.sortedWith(
        compareByDescending<MihonBackupChapter> { it.sourceOrder }.thenBy { it.chapterNumber },
      )
      val chapters = orderedBackupChapters.mapIndexed { index, chapter ->
        ChapterEntity(
          chapterId = mihonChapterId(sourceName, chapter.url),
          mangaId = mangaId,
          title = chapter.name,
          number = chapter.chapterNumber,
          volume = 0,
          url = chapter.url,
          scanlator = chapter.scanlator,
          uploadDate = chapter.dateUpload,
          branch = chapter.scanlator?.trim()?.takeIf { it.isNotEmpty() },
          source = sourceName,
          index = index,
        )
      }
      val chapterByUrl = chapters.associateBy { it.url }
      val backupChapterByUrl = orderedBackupChapters.associateBy { it.url }
      val restoredReadCount = orderedBackupChapters.count { it.read }
      val contentType = contentTypeForSource(item.source)
      val categoryIds = if (item.isLibraryEntry()) {
        categoryResolver.resolve(item.categories, contentType)
      } else {
        emptyList()
      }
      val favourites = categoryIds.map { categoryId ->
        PendingFavourite(
          categoryId = categoryId,
          sortKey = dateAddedTieRanks[indexed.index],
          createdAt = item.dateAdded,
        )
      }
      val bookmarks = orderedBackupChapters.asSequence()
        .filter { it.bookmark }
        .mapNotNull { chapter ->
          val chapterEntity = chapterByUrl[chapter.url] ?: return@mapNotNull null
          val page = chapter.lastPageRead.toInt().coerceAtLeast(0)
          BookmarkEntity(
            space = favouriteSpaceForMihonRestoreTarget(target).dbValue,
            mangaId = mangaId,
            pageId = "$mangaId:${chapter.url}:$page".longHashCode(),
            chapterId = chapterEntity.chapterId,
            page = page,
            scroll = 0,
            imageUrl = "",
            createdAt = now,
            percent = 0f,
          )
        }
        .toList()

      val progressedChapter = chapters.lastOrNull { chapterEntity ->
        val backupChapter = backupChapterByUrl[chapterEntity.url]
        backupChapter?.let { it.read || it.lastPageRead > 0 } == true
      }
      val latestHistory = item.history
        .filter { it.lastRead > 0 }
        .maxByOrNull { it.lastRead }
      val currentChapter = latestHistory?.url?.let(chapterByUrl::get) ?: progressedChapter
      val currentHistory = currentChapter?.url?.let { url ->
        item.history.filter { it.url == url && it.lastRead > 0 }.maxByOrNull { it.lastRead }
      }
      val history = if (currentChapter != null) {
        val backupChapter = backupChapterByUrl[currentChapter.url]
        val restoredPage = backupChapter?.lastPageRead?.toInt()?.coerceAtLeast(0) ?: 0
        val updatedAt = currentHistory?.lastRead ?: 0L
        HistoryEntity(
          mangaId = mangaId,
          space = favouriteSpaceForMihonRestoreTarget(target).dbValue,
          createdAt = updatedAt,
          updatedAt = updatedAt,
          chapterId = currentChapter.chapterId,
          page = restoredPage,
          scroll = 0f,
          percent = computeReadPercent(
            readChapters = restoredReadCount,
            chaptersCount = chapters.size,
          ),
          deletedAt = 0,
          chaptersCount = chapters.size,
        )
      } else {
        null
      }

      val currentIndex = currentChapter?.index
      val readOverrides = buildMap<Long, Boolean> {
        orderedBackupChapters.forEach { backupChapter ->
          val chapter = chapterByUrl[backupChapter.url] ?: return@forEach
          val throughCursor = currentIndex != null && chapter.index <= currentIndex
          // Manga needs an explicit mark for each read chapter. Keep gaps and an unread
          // cursor explicit too, without inventing a page visit or marking the unread tail.
          val keepFlag = when (contentType) {
            FavouriteContentType.MANGA -> backupChapter.read || throughCursor
            FavouriteContentType.NOVEL -> backupChapter.read != throughCursor
          }
          if (keepFlag) {
            put(chapter.chapterId, backupChapter.read)
          }
        }
      }

      val preferredBranch = currentChapter?.branch
        ?: chapters.groupBy { it.branch }.maxByOrNull { it.value.size }?.key
      val lastTrackedChapter = chapters.lastOrNull { it.branch == preferredBranch }
      val track = lastTrackedChapter?.let { chapter ->
        TrackEntity(
          mangaId = mangaId,
          lastChapterId = chapter.chapterId,
          newChapters = 0,
          lastCheckTime = 0L,
          lastChapterDate = chapter.uploadDate,
          lastResult = TrackEntity.RESULT_NONE,
          lastError = null,
        )
      }
      val stats = if ((currentHistory?.readDuration ?: 0L) > 0L && history != null) {
        StatsEntity(
          mangaId = mangaId,
          startedAt = (history.updatedAt - currentHistory!!.readDuration).coerceAtLeast(0L),
          duration = currentHistory.readDuration,
          pages = (history.page + 1).coerceAtLeast(1),
          verifiedNormal = target == MihonRestoreTarget.NORMAL,
        )
      } else {
        null
      }
      val scrobblings = if (options.tracking) {
        item.tracking.mapNotNull { tracking ->
          val scrobblerId = mihonTrackerToScrobblerId(tracking.syncId)
          if (scrobblerId == null) {
            accumulator.missingTrackers += tracking.syncId
            return@mapNotNull null
          }
          val targetId = tracking.mediaId.takeIf { it > 0 }
            ?: tracking.mediaIdInt.toLong().takeIf { it > 0 }
            ?: return@mapNotNull null
          val remoteEntryId = tracking.libraryId.toInt().takeIf { it > 0 }
            ?: targetId.toInt().takeIf { it > 0 }
            ?: return@mapNotNull null
          ScrobblingEntity(
            scrobbler = scrobblerId,
            id = remoteEntryId,
            mangaId = mangaId,
            targetId = targetId,
            status = decodeTrackingStatus(tracking.syncId, tracking.status),
            chapter = tracking.lastChapterRead.toInt().coerceAtLeast(0),
            comment = null,
            rating = decodeTrackingRating(tracking.syncId, tracking.score),
          )
        }
      } else {
        emptyList()
      }

      PendingRestore(
        manga = MangaEntity(
          id = mangaId,
          title = item.title,
          altTitles = null,
          url = item.url,
          publicUrl = item.url,
          rating = -1f,
          isNsfw = false,
          contentRating = null,
          coverUrl = item.thumbnailUrl.orEmpty(),
          largeCoverUrl = null,
          state = decodeMangaState(item.status),
          authors = buildAuthors(item),
          description = item.description,
          source = sourceName,
          sourceTitle = resolveSourceTitle(item.source, scan.sources),
        ),
        tags = tags,
        chapters = chapters,
        favourites = favourites,
        history = history,
        stats = stats,
        bookmarks = bookmarks,
        scrobblings = scrobblings,
        track = track,
        contentType = contentType,
        readOverrides = readOverrides,
        note = item.notes.trim().takeIf { it.isNotEmpty() },
      )
    }

    val overridesToApply = LinkedHashMap<Long, Map<Long, Boolean>>()
    val notesToApply = LinkedHashMap<Long, String>()
    var restoredTracking = 0

    db.withTransaction {
      pending.flatMapTo(linkedSetOf()) { it.tags }
        .takeIf { it.isNotEmpty() }
        ?.let { db.getTagsDao().upsert(it.toList()) }

      val mangaDao = db.getMangaDao()
      val ids = pending.map { it.manga.id }
      val existingById = mangaDao.findByIds(ids).associateBy { it.manga.id }.toMutableMap()
      pending.forEach { item ->
        val existing = existingById[item.manga.id]
        if (existing == null) {
          mangaDao.upsert(item.manga, item.tags)
        } else {
          val mergedTags = (existing.tags + item.tags).distinctBy { it.id }
          val stored = existing.manga
          val restored = item.manga
          val sourceTitle = restored.sourceTitle
          val merged = if (stored.sourceTitle.isNullOrBlank() &&
            !sourceTitle.isNullOrBlank() &&
            stored.source == restored.source &&
            stored.url == restored.url &&
            restored.source.startsWith("MIHON_") &&
            (restored.source.removePrefix("MIHON_").toLongOrNull() ?: 0L) > 0L
          ) {
            stored.copy(sourceTitle = sourceTitle)
          } else {
            stored
          }
          mangaDao.upsert(merged, mergedTags)
          // A later colliding row in this batch must not undo the verified title repair.
          if (merged !== stored) existingById[stored.id] = existing.copy(manga = merged)
        }
      }

      val tracksDao = db.getTracksDao()
      val existingTracks = tracksDao.findByIds(ids).associateBy { it.mangaId }
      pending.forEach { item ->
        if (target == MihonRestoreTarget.NORMAL) item.track?.let { restoredTrack ->
          val existingTrack = existingTracks[item.manga.id]
          if (existingTrack != null && existingTrack.feedSpace != restoredTrack.feedSpace) {
            accumulator.skippedPersonalData = true
          } else if (existingTrack == null || restoredTrack.lastChapterDate > existingTrack.lastChapterDate) {
            tracksDao.upsert(restoredTrack)
          }
        }
      }

      when (target) {
        MihonRestoreTarget.NORMAL -> pending.forEach { item ->
          item.favourites.forEach { favourite ->
            db.getFavouritesDao().upsert(
              FavouriteEntity(
                mangaId = item.manga.id,
                categoryId = favourite.categoryId,
                sortKey = favourite.sortKey,
                isPinned = false,
                createdAt = favourite.createdAt,
                deletedAt = 0L,
              ),
            )
          }
        }
        MihonRestoreTarget.PRIVATE -> pending.forEach { item ->
          item.favourites.forEach { favourite ->
            db.getPrivateFavouritesDao().upsert(
              PrivateFavouriteEntity(
                mangaId = item.manga.id,
                categoryId = favourite.categoryId,
                sortKey = favourite.sortKey,
                isPinned = false,
                createdAt = favourite.createdAt,
                deletedAt = 0L,
              ),
            )
          }
        }
      }

      val chaptersDao = db.getChaptersDao()
      val existingChapters = chaptersDao.findAll(ids).groupBy { it.mangaId }
      pending.forEach { item ->
        restoreChapters(item.manga.id, item.chapters, existingChapters[item.manga.id].orEmpty())
        // Non-library entries with no progress create neither a favourite nor a history row.
        if (target == MihonRestoreTarget.PRIVATE && item.chapters.isNotEmpty()) {
          chaptersDao.markPrivateCache(item.manga.id)
        }
      }

      val historyDao = db.getHistoryDao()
      val space = favouriteSpaceForMihonRestoreTarget(target)
      val existingHistory = historyDao.findIncludingDeletedByIds(ids, space.dbValue).associateByTo(HashMap()) { it.mangaId }
      val visits = db.getChapterProgressDao().findAll(ids, space.dbValue)
        .groupBy({ it.mangaId }, { it.key() })
      pending.forEach { item ->
        val id = item.manga.id
        val incoming = item.history ?: return@forEach
        val existing = existingHistory[id]
        // Compare only with the selected destination, including its tombstone.
        if (existing != null) {
          if (existing.space != space.dbValue) return@forEach
          if (incoming.updatedAt < existing.updatedAt || (existing.deletedAt != 0L && incoming.updatedAt <= existing.deletedAt)) return@forEach
        }
        historyDao.upsert(incoming)
        existingHistory[id] = incoming
        val local = overridesToApply[id] ?: settings.getChapterReadOverrides(id, space)
        val flags = item.mergeReadOverrides(local, visits[id].orEmpty(), existing)
        if (flags != local) overridesToApply[id] = flags
        if (target == MihonRestoreTarget.NORMAL) {
          item.stats?.let { db.getStatsDao().upsert(it) }
        }
      }

      if (target == MihonRestoreTarget.PRIVATE) {
        for (item in pending) {
          if (item.bookmarks.isEmpty() && item.note == null) continue
          if (access == null || !access.valid()) {
            accumulator.skippedPersonalData = true
            continue
          }
          db.getBookmarksDao().importChapterMarks(item.bookmarks, access.id)
          item.note?.let { db.getReadingNotesDao().restore(ReadingNoteEntity(item.manga.id, "", "", access.id, it, 0, 0)) }
          access.checkActive()
        }
      }
      // Tracking links still have no Private namespace.
      if (target == MihonRestoreTarget.NORMAL) pending.forEach { item ->
        if (item.note == null && item.bookmarks.isEmpty() && item.scrobblings.isEmpty()) return@forEach
        if (mangaDao.blocksPersonalData(item.manga.id)) {
          accumulator.skippedPersonalData = true
          return@forEach
        }
        item.note?.let {
          val notes = db.getReadingNotesDao()
          if (notes.find(item.manga.id, "", "", 0) == null) {
            notes.restore(ReadingNoteEntity(item.manga.id, "", "", 0, it, 0, 0))
            notesToApply[item.manga.id] = it
          }
        }
        if (item.bookmarks.isNotEmpty()) {
          db.getBookmarksDao().importChapterMarks(item.bookmarks, FavouriteSpace.NORMAL.dbValue)
        }
        item.scrobblings.forEach {
          db.getScrobblingDao().restoreProgress(it)
          restoredTracking++
        }
      }
    }

    // The Room transaction has returned successfully, even if the following UI-state write fails.
    if (pending.isNotEmpty()) accumulator.writeState.markDatabaseCommitted()
    if (notesToApply.isNotEmpty()) db.withTransaction {
      val safeNotes = notesToApply.filterKeys { !db.getMangaDao().blocksPersonalData(it) }
      if (safeNotes.size != notesToApply.size) accumulator.skippedPersonalData = true
      applyBatchUiState(emptyMap(), safeNotes, FavouriteSpace.NORMAL)
    }
    applyBatchUiState(overridesToApply, emptyMap(), favouriteSpaceForMihonRestoreTarget(target))
    accumulator.restoredTrackingCount += restoredTracking
    accumulator.restoredMangaCount += pending.size
    return pending.sumOf { it.chapters.size }
  }

  private fun PendingRestore.mergeReadOverrides(
    local: Map<Long, Boolean>,
    visits: List<ChapterPersonalKey>,
    existing: HistoryEntity?,
  ): Map<Long, Boolean> {
    if (contentType == FavouriteContentType.NOVEL || (local.isEmpty() && visits.isEmpty())) return readOverrides
    val visited = visits.toHashSet()
    val flags = local.toMutableMap()
    for (chapter in chapters) {
      val id = chapter.chapterId
      val hasVisit = ChapterPersonalKey(chapter.source, chapter.url) in visited
      // Without a dated local cursor we cannot order a manual mark or visit against the archive.
      if ((existing == null || existing.updatedAt == 0L) && (id in local || hasVisit)) continue
      val flag = readOverrides[id]
      when {
        flag != null -> flags[id] = flag
        hasVisit -> flags[id] = false // An older visit after the restored cursor would otherwise count as read.
        else -> flags.remove(id)
      }
    }
    return flags
  }

  private fun applyBatchUiState(
    chapterReadOverrides: Map<Long, Map<Long, Boolean>>,
    notes: Map<Long, String>,
    space: FavouriteSpace,
  ) {
    if (chapterReadOverrides.isNotEmpty()) {
      PreferenceManager.getDefaultSharedPreferences(context).edit {
        chapterReadOverrides.forEach { (mangaId, overrides) ->
          val key = chapterReadKey(mangaId, space)
          if (overrides.isEmpty()) {
            remove(key)
          } else {
            putStringSet(
              key,
              overrides.mapTo(LinkedHashSet()) { (chapterId, isRead) ->
                "$chapterId:${if (isRead) 1 else 0}"
              },
            )
          }
        }
      }
    }
    if (notes.isNotEmpty()) {
      context.getSharedPreferences(MANGA_NOTES_PREFERENCES, Context.MODE_PRIVATE).edit {
        notes.forEach { (mangaId, note) -> putString(mangaId.toString(), note) }
      }
    }
  }

  private suspend fun restoreChapters(
    mangaId: Long,
    backupChapters: List<ChapterEntity>,
    existingChapters: List<ChapterEntity>,
  ) {
    val dao = db.getChaptersDao()
    if (existingChapters.isEmpty()) {
      dao.replaceAll(mangaId, backupChapters)
      return
    }
    if (backupChapters.isEmpty()) {
      return
    }

    val existingById = existingChapters.associateBy { it.chapterId }
    val existingByUrl = existingChapters.associateBy { it.url }
    val merged = ArrayList<ChapterEntity>(existingChapters.size + backupChapters.size)
    val seenIds = HashSet<Long>()
    val seenUrls = HashSet<String>()

    backupChapters.forEach { backupChapter ->
      val chapter = existingById[backupChapter.chapterId]
        ?: existingByUrl[backupChapter.url]
        ?: backupChapter
      if (seenIds.add(chapter.chapterId) && seenUrls.add(chapter.url)) {
        merged += chapter
      }
    }
    existingChapters.forEach { chapter ->
      if (seenIds.add(chapter.chapterId) && seenUrls.add(chapter.url)) {
        merged += chapter
      }
    }

    dao.replaceAll(
      mangaId,
      merged.mapIndexed { index, chapter ->
        if (chapter.index == index) chapter else chapter.copy(index = index)
      },
    )
  }

  private fun restoreSourcePreferences(
    preferences: List<MihonBackupSourcePreferences>,
    @Suppress("UNUSED_PARAMETER") accumulator: RestoreAccumulator,
  ) {
    preferences.forEach { sourcePreferences ->
      val sourceId = parseSourceIdFromPreferenceKey(sourcePreferences.sourceKey)
        ?: return@forEach
      val sourceName = resolveStoredSourceName(sourceId, emptyList())
      val prefs = context.getSharedPreferences(SourceSettings.getStorageName(sourceName), Context.MODE_PRIVATE)
      prefs.edit {
        sourcePreferences.prefs.forEach { pref ->
          when (val value = pref.value) {
            is MihonBooleanPreferenceValue -> putBoolean(pref.key, value.value)
            is MihonFloatPreferenceValue -> putFloat(pref.key, value.value)
            is MihonIntPreferenceValue -> putInt(pref.key, value.value)
            is MihonLongPreferenceValue -> putLong(pref.key, value.value)
            is MihonStringPreferenceValue -> putString(pref.key, value.value)
            is MihonStringSetPreferenceValue -> putStringSet(pref.key, value.value)
          }
        }
      }
    }
  }

  private fun restoreExtensionRepo(repos: List<MihonBackupExtensionRepo>) {
    extensionStoreRegistry.ensureMigrated(
      systemPackages = mihonExtensionLoader.getInstalledExtensions(context, privateMode = false)
        .mapTo(HashSet()) { it.pkgName },
      sandboxPackages = mihonExtensionLoader.getInstalledExtensions(context, privateMode = true)
        .mapTo(HashSet()) { it.pkgName },
    )
    extensionStoreRegistry.importStores(
      repos.map { repo ->
        val url = normalizeExtensionStoreUrl(repo.indexUrl)
        ExtensionStoreRecord(
          id = stableExtensionStoreId(url),
          indexUrl = url,
          name = repo.name.ifBlank { repo.indexUrl },
          shortName = repo.badgeLabel,
          fingerprint = repo.signingKey.takeIf(String::isNotBlank),
          website = repo.contactWebsite.takeIf(String::isNotBlank),
          discord = repo.contactDiscord?.takeIf(String::isNotBlank),
        )
      },
    )
  }

  private fun applyRestoredUiState(accumulator: RestoreAccumulator) {
    accumulator.categoryTypes.forEach { (categoryId, type) ->
      favouriteContentTypeStore.setCategoryType(categoryId, type)
    }
  }

  private fun resolveStoredSourceName(sourceId: Long, backupSources: List<MihonBackupSource>): String {
    val source = mihonExtensionManager.getMihonMangaSourceById(sourceId)
    if (source != null) {
      return source.name
    }
    return if (sourceId > 0) "MIHON_$sourceId" else "UNKNOWN"
  }

  private fun resolveSourceTitle(sourceId: Long, backupSources: List<MihonBackupSource>): String? {
    val installed = mihonExtensionManager.getMihonMangaSourceById(sourceId)
    return installed?.displayName ?: backupSources.firstOrNull { it.sourceId == sourceId }?.name
  }

  private fun contentTypeForSource(sourceId: Long): FavouriteContentType {
    return if (MihonExtensionManager.isNovelSourceId(sourceId)) {
      FavouriteContentType.NOVEL
    } else {
      FavouriteContentType.MANGA
    }
  }

  private fun buildAuthors(item: MihonBackupManga): String? {
    val author = item.author?.trim()?.takeIf { it.isNotEmpty() }
    val artist = item.artist?.trim()?.takeIf { it.isNotEmpty() && !it.equals(author, ignoreCase = true) }
    return listOfNotNull(author, artist).joinToString("\n").takeIf { it.isNotEmpty() }
  }

  private fun decodeMangaState(status: Int): String? = when (status) {
    SManga.ONGOING -> MangaState.ONGOING.name
    SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> MangaState.FINISHED.name
    SManga.CANCELLED -> MangaState.ABANDONED.name
    SManga.ON_HIATUS -> MangaState.PAUSED.name
    SManga.LICENSED -> MangaState.RESTRICTED.name
    else -> null
  }

  private fun parseSourceIdFromPreferenceKey(key: String): Long? {
    return key.substringAfterLast('_').toLongOrNull()
      ?: key.removePrefix("source_").substringBefore(':').toLongOrNull()
  }

  private fun mihonTrackerToScrobblerId(syncId: Int): Int? = when (syncId) {
    1 -> 3
    2 -> 2
    3 -> 4
    4 -> 1
    11 -> 5
    else -> null
  }

  private fun decodeTrackingStatus(syncId: Int, status: Int): String? = when (syncId) {
    1 -> when (status) {
      1 -> "reading"
      2 -> "completed"
      3 -> "on_hold"
      4 -> "dropped"
      6 -> "plan_to_read"
      7 -> "reading"
      else -> null
    }
    2 -> when (status) {
      1 -> "CURRENT"
      2 -> "COMPLETED"
      3 -> "PAUSED"
      4 -> "DROPPED"
      5 -> "PLANNING"
      6 -> "REPEATING"
      else -> null
    }
    3 -> when (status) {
      1 -> "current"
      2 -> "completed"
      3 -> "on_hold"
      4 -> "dropped"
      5 -> "planned"
      else -> null
    }
    4 -> when (status) {
      1 -> "watching"
      2 -> "completed"
      3 -> "on_hold"
      4 -> "dropped"
      5 -> "planned"
      6 -> "rewatching"
      else -> null
    }
    11 -> when (status) {
      1 -> "reading"
      2 -> "completed"
      3 -> "paused"
      4 -> "dropped"
      5 -> "plan_to_read"
      6 -> "rereading"
      7 -> "plan_to_read"
      else -> null
    }
    else -> null
  }

  private fun decodeTrackingRating(syncId: Int, score: Float): Float {
    val normalized = when (syncId) {
      1, 4 -> score / 10f
      2, 11 -> score / 100f
      3 -> score / 20f
      else -> score
    }
    return normalized.coerceIn(0f, 1f)
  }

  private fun computeReadPercent(
    readChapters: Int,
    chaptersCount: Int,
  ): Float {
    if (chaptersCount <= 0) return 0f
    return readChapters.coerceIn(0, chaptersCount) / chaptersCount.toFloat()
  }

  private companion object {
    const val DEFAULT_CATEGORY_TITLE = "Default"
    const val MANGA_NOTES_PREFERENCES = "manga_notes"
    const val RESTORE_DB_BATCH_SIZE = 256
    const val RESTORE_MANGA_BATCH_SIZE = 64
    const val RESTORE_CHAPTER_BATCH_LIMIT = 4096
    const val IO_BUFFER_SIZE = 64 * 1024
  }
}
