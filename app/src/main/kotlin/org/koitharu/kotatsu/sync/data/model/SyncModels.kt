package org.koitharu.kotatsu.sync.data.model

import org.koitharu.kotatsu.backup.local.data.model.ReadingNoteBackup

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.koitharu.kotatsu.backup.local.data.model.BackupPrimitive
import org.koitharu.kotatsu.backup.local.data.model.BookmarkBackup
import org.koitharu.kotatsu.backup.local.data.model.MangaBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderAchievementBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderJourneyBackup
import org.koitharu.kotatsu.backup.local.data.model.ScrobblingBackup
import org.koitharu.kotatsu.backup.local.data.model.SourceSettingsBackup
import org.koitharu.kotatsu.backup.local.data.model.StatsBackup
import org.koitharu.kotatsu.core.db.entity.MangaPrefsEntity
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity
import org.koitharu.kotatsu.favourites.domain.CategorySetIdentity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity

/**
 * The full payload uploaded to / downloaded from Google Drive's appDataFolder. It always contains
 * the COMPLETE set of rows including soft-deleted tombstones (deleted_at != 0) so deletions can be
 * propagated across devices. Row data is merged per-record by timestamp; [config] is merged as one
 * unit by [SyncConfig.revision] (last-writer-wins).
 */
@Serializable
data class SyncSnapshot(
	@SerialName("schema") val schemaVersion: Int = SCHEMA_VERSION,
	@SerialName("device_id") val deviceId: String = "",
	@SerialName("synced_at") val syncedAt: Long = 0L,
	@SerialName("category_sets") val categorySets: List<SyncCategorySet> = emptyList(),
	@SerialName("categories") val categories: List<SyncCategory> = emptyList(),
	@SerialName("favourites") val favourites: List<SyncFavourite> = emptyList(),
	@SerialName("history") val history: List<SyncHistory> = emptyList(),
	@SerialName("bookmarks") val bookmarks: List<BookmarkBackup> = emptyList(),
	@EncodeDefault(EncodeDefault.Mode.NEVER)
	@SerialName("normal_reading_notes_v2") val normalNotes: List<ReadingNoteBackup> = emptyList(),
	@SerialName("scrobblings") val scrobblings: List<ScrobblingBackup> = emptyList(),
	@SerialName("tracks") val tracks: List<SyncTrack> = emptyList(),
	@SerialName("feed") val feed: List<SyncFeedEntry> = emptyList(),
	@SerialName("stats") val stats: List<StatsBackup> = emptyList(),
	@SerialName("reader_journey") val readerJourney: List<ReaderJourneyBackup> = emptyList(),
	@SerialName("reader_achievements") val readerAchievements: List<ReaderAchievementBackup> = emptyList(),
	@SerialName("config") val config: SyncConfig? = null,
	// Older v6 readers ignore this extension and can still decode every ordinary membership.
	@SerialName("favourite_deletions") val favouriteDeletions: List<SyncFavouriteDeletion> = emptyList(),
	// Keep only the Normal deletion key after expiry or when the title can no longer be exported.
	@EncodeDefault(EncodeDefault.Mode.NEVER)
	@SerialName("normal_bookmark_deletions") val normalBookmarkDeletions: Map<Long, Map<Long, Long>> = emptyMap(),
	@EncodeDefault(EncodeDefault.Mode.NEVER)
	@SerialName("normal_history_deletions") val normalHistoryDeletions: Map<Long, Long> = emptyMap(),
) {

	companion object {

		const val FEED_SCHEMA_VERSION = 7
		// Old clients must reject snapshots with notes rather than drop their edits or tombstones.
		const val NOTES_SCHEMA_VERSION = 8
		const val TRACKING_SCORE_SCHEMA_VERSION = 9
		const val SCHEMA_VERSION = TRACKING_SCORE_SCHEMA_VERSION
	}
}

/**
 * A visible entry in the new-chapters feed. Local database ids are deliberately not synced because
 * they are auto-generated independently on every device. Missing provenance is unassigned.
 */
@Serializable
class SyncFeedEntry(
	@SerialName("manga_id") val mangaId: Long,
	@SerialName("chapters") val chapters: String,
	@SerialName("chapter_ids") val chapterIds: String = "",
	@SerialName("created_at") val createdAt: Long,
	@SerialName("unread") val isUnread: Boolean,
	@SerialName("manga") val manga: MangaBackup,
	@SerialName("space") val space: Int = -1,
	@SerialName("event_id") val eventId: String = "",
) {
	fun isNormal() = space == 0 && mangaId == manga.id && eventId.matches(EVENT_ID)

	companion object {
		val EVENT_ID = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
	}

	constructor(entity: TrackLogEntity, manga: MangaBackup) : this(
		mangaId = entity.mangaId,
		chapters = entity.chapters,
		chapterIds = entity.chapterIds,
		createdAt = entity.createdAt,
		isUnread = entity.isUnread,
		manga = manga,
		space = entity.space,
		eventId = entity.eventId,
	)

	fun toEntity(id: Long = 0L) = TrackLogEntity(
		id = id,
		mangaId = mangaId,
		chapters = chapters,
		chapterIds = chapterIds,
		createdAt = createdAt,
		isUnread = isUnread,
		space = space,
		eventId = eventId,
	)
}

@Serializable
class SyncTrack(
	@SerialName("manga_id") val mangaId: Long,
	@SerialName("last_chapter_id") val lastChapterId: Long,
	@SerialName("chapters_new") val newChapters: Int,
	@SerialName("last_check_time") val lastCheckTime: Long,
	@SerialName("last_chapter_date") val lastChapterDate: Long,
	@SerialName("last_result") val lastResult: Int,
	@SerialName("last_error") val lastError: String? = null,
	@SerialName("manga") val manga: MangaBackup,
	@SerialName("space") val space: Int = -1,
) {
	fun isNormal() = space == 0 && mangaId == manga.id && newChapters >= 0

	constructor(entity: TrackEntity, manga: MangaBackup) : this(
		mangaId = entity.mangaId,
		lastChapterId = entity.lastChapterId,
		newChapters = entity.newChapters,
		lastCheckTime = entity.lastCheckTime,
		lastChapterDate = entity.lastChapterDate,
		lastResult = entity.lastResult,
		lastError = entity.lastError,
		manga = manga,
		space = entity.feedSpace,
	)

	fun toEntity() = TrackEntity(
		mangaId = mangaId,
		lastChapterId = lastChapterId,
		newChapters = newChapters,
		lastCheckTime = lastCheckTime,
		lastChapterDate = lastChapterDate,
		lastResult = lastResult,
		lastError = lastError,
		feedSpace = space,
	)
}

@Serializable
data class SyncCategorySet(
	@SerialName("sync_key") val syncKey: String,
	@SerialName("title") val title: String,
	@SerialName("sort_key") val sortKey: Int,
	@SerialName("created_at") val createdAt: Long,
	@SerialName("updated_at") val updatedAt: Long,
	@SerialName("deleted_at") val deletedAt: Long = 0,
	@SerialName("space") val space: Int = 0,
) {
	constructor(entity: FavouriteCategorySetEntity) : this(entity.syncKey, entity.title, entity.sortKey, entity.createdAt, entity.updatedAt, entity.deletedAt, entity.space)
	fun toEntity(id: Long = 0) = FavouriteCategorySetEntity(id, syncKey, title, sortKey, createdAt, updatedAt, deletedAt, space)
}

@Serializable
data class SyncCategory(
	@SerialName("category_id") val categoryId: Int,
	@SerialName("created_at") val createdAt: Long,
	@SerialName("sort_key") val sortKey: Int,
	@SerialName("title") val title: String,
	@SerialName("order") val order: String,
	@SerialName("track") val track: Boolean,
	@SerialName("download_new_chapters") val downloadNewChapters: Boolean,
	@SerialName("show_in_lib") val isVisibleInLibrary: Boolean,
	@SerialName("deleted_at") val deletedAt: Long,
	@SerialName("sync_key") val syncKey: String = "",
	@SerialName("set_sync_key") val setSyncKey: String = CategorySetIdentity.defaultSet(0),
	@SerialName("updated_at") val updatedAt: Long = createdAt,
	@SerialName("content_type") val contentType: String? = null,
) {

	constructor(entity: FavouriteCategoryEntity) : this(
		categoryId = entity.categoryId,
		createdAt = entity.createdAt,
		sortKey = entity.sortKey,
		title = entity.title,
		order = entity.order,
		track = entity.track,
		downloadNewChapters = entity.downloadNewChapters,
		isVisibleInLibrary = entity.isVisibleInLibrary,
		deletedAt = entity.deletedAt,
	)

	fun toEntity() = FavouriteCategoryEntity(
		categoryId = categoryId,
		createdAt = createdAt,
		sortKey = sortKey,
		title = title,
		order = order,
		track = track,
		downloadNewChapters = downloadNewChapters,
		isVisibleInLibrary = isVisibleInLibrary,
		deletedAt = deletedAt,
	)
}

@Serializable
data class SyncFavouriteDeletion(
	@SerialName("manga_id") val mangaId: Long,
	@SerialName("category_id") val categoryId: Long,
	@SerialName("deleted_at") val deletedAt: Long,
) {
	init {
		require(deletedAt > 0)
	}

	fun asFavourite() = SyncFavourite(mangaId, categoryId, 0, false, 0, deletedAt, null)
}

@Serializable
data class SyncFavourite(
	@SerialName("manga_id") val mangaId: Long,
	@SerialName("category_id") val categoryId: Long,
	@SerialName("sort_key") val sortKey: Int,
	@SerialName("pinned") val isPinned: Boolean,
	@SerialName("created_at") val createdAt: Long,
	@SerialName("deleted_at") val deletedAt: Long,
	@SerialName("manga") val manga: MangaBackup?,
) {
	init {
		require(manga != null || deletedAt > 0)
	}

	constructor(entity: FavouriteEntity, manga: MangaBackup) : this(
		mangaId = entity.mangaId,
		categoryId = entity.categoryId,
		sortKey = entity.sortKey,
		isPinned = entity.isPinned,
		createdAt = entity.createdAt,
		deletedAt = entity.deletedAt,
		manga = manga,
	)

	fun toEntity() = FavouriteEntity(
		mangaId = mangaId,
		categoryId = categoryId,
		sortKey = sortKey,
		isPinned = isPinned,
		createdAt = createdAt,
		deletedAt = deletedAt,
	)
}

@Serializable
class SyncHistory(
	@SerialName("manga_id") val mangaId: Long,
	@SerialName("created_at") val createdAt: Long,
	@SerialName("updated_at") val updatedAt: Long,
	@SerialName("chapter_id") val chapterId: Long,
	@SerialName("page") val page: Int,
	@SerialName("scroll") val scroll: Float,
	@SerialName("percent") val percent: Float,
	@SerialName("deleted_at") val deletedAt: Long,
	@SerialName("chapters") val chaptersCount: Int,
	@SerialName("manga") val manga: MangaBackup,
	@EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("space") val space: Int? = 0,
) {

	constructor(entity: HistoryEntity, manga: MangaBackup) : this(
		mangaId = entity.mangaId,
		createdAt = entity.createdAt,
		updatedAt = entity.updatedAt,
		chapterId = entity.chapterId,
		page = entity.page,
		scroll = entity.scroll,
		percent = entity.percent,
		deletedAt = entity.deletedAt,
		chaptersCount = entity.chaptersCount,
		manga = manga,
		space = entity.space,
	)

	fun toEntity() = HistoryEntity(
		mangaId = mangaId,
		createdAt = createdAt,
		updatedAt = updatedAt,
		chapterId = chapterId,
		page = page,
		scroll = scroll,
		percent = percent,
		deletedAt = deletedAt,
		chaptersCount = chaptersCount,
		space = space ?: -1,
	)
}

/**
 * Configuration that has no per-row timestamps (app settings, reader tap-grid, per-source settings,
 * custom covers / per-manga overrides). Merged as one unit: the side with the larger [revision]
 * wins. [revision] is bumped locally whenever the config content changes between syncs.
 */
@Serializable
class SyncConfig(
	@SerialName("revision") val revision: Long = 0L,
	@SerialName("settings") val settings: Map<String, BackupPrimitive> = emptyMap(),
	@SerialName("reader_grid") val readerGrid: Map<String, BackupPrimitive> = emptyMap(),
	@SerialName("source_settings") val sourceSettings: List<SourceSettingsBackup> = emptyList(),
	@SerialName("manga_prefs") val mangaPrefs: List<SyncMangaPrefs> = emptyList(),
)

@Serializable
class SyncMangaPrefs(
	@SerialName("manga_id") val mangaId: Long,
	@SerialName("mode") val mode: Int,
	@SerialName("cf_brightness") val cfBrightness: Float,
	@SerialName("cf_contrast") val cfContrast: Float,
	@SerialName("cf_invert") val cfInvert: Boolean,
	@SerialName("cf_grayscale") val cfGrayscale: Boolean,
	@SerialName("cf_book") val cfBookEffect: Boolean,
    @SerialName("cf_custom_enabled") val cfCustomEnabled: Boolean = false,
    @SerialName("cf_custom_red") val cfCustomRed: Int = 70,
    @SerialName("cf_custom_green") val cfCustomGreen: Int = 0,
    @SerialName("cf_custom_blue") val cfCustomBlue: Int = 171,
    @SerialName("cf_custom_alpha") val cfCustomAlpha: Int = 115,
    @SerialName("cf_custom_mode") val cfCustomMode: String = "OVERLAY",
	@SerialName("title_override") val titleOverride: String? = null,
	@SerialName("cover_override") val coverUrlOverride: String? = null,
	@SerialName("cover_data") val coverData: String? = null,
	@SerialName("cover_extension") val coverFileExtension: String? = null,
	@SerialName("content_rating_override") val contentRatingOverride: String? = null,
	@SerialName("merge_scanlators") val mergeScanlators: Boolean = false,
) {

	constructor(
		entity: MangaPrefsEntity,
		coverData: String? = null,
		coverFileExtension: String? = null,
	) : this(
		mangaId = entity.mangaId,
		mode = entity.mode,
		cfBrightness = entity.cfBrightness,
		cfContrast = entity.cfContrast,
		cfInvert = entity.cfInvert,
		cfGrayscale = entity.cfGrayscale,
		cfBookEffect = entity.cfBookEffect,
        cfCustomEnabled = entity.cfCustomEnabled,
        cfCustomRed = entity.cfCustomRed,
        cfCustomGreen = entity.cfCustomGreen,
        cfCustomBlue = entity.cfCustomBlue,
        cfCustomAlpha = entity.cfCustomAlpha,
        cfCustomMode = entity.cfCustomMode,
		titleOverride = entity.titleOverride,
		coverUrlOverride = entity.coverUrlOverride.takeIf { coverData == null },
		coverData = coverData,
		coverFileExtension = coverFileExtension,
		contentRatingOverride = entity.contentRatingOverride,
		mergeScanlators = entity.mergeScanlators,
	)

	fun toEntity(resolvedCoverUrl: String? = coverUrlOverride) = MangaPrefsEntity(
		mangaId = mangaId,
		mode = mode,
		cfBrightness = cfBrightness,
		cfContrast = cfContrast,
		cfInvert = cfInvert,
		cfGrayscale = cfGrayscale,
		cfBookEffect = cfBookEffect,
        cfCustomEnabled = cfCustomEnabled,
        cfCustomRed = cfCustomRed,
        cfCustomGreen = cfCustomGreen,
        cfCustomBlue = cfCustomBlue,
        cfCustomAlpha = cfCustomAlpha,
        cfCustomMode = cfCustomMode,
		titleOverride = titleOverride,
		coverUrlOverride = resolvedCoverUrl,
		contentRatingOverride = contentRatingOverride,
		mergeScanlators = mergeScanlators,
	)
}

/** What the user chose to sync. Each maps to one or more snapshot sections. */
enum class SyncContent(val key: String) {
	FAVOURITES("favourites"),
	HISTORY("history"),
	BOOKMARKS("bookmarks"),
	NOTES("notes"),
	FEED("feed"),
	TRACKING("tracking"),
	STATS("stats"),
	SETTINGS("settings"),
	CUSTOM_COVERS("custom_covers"),
	;

	companion object {

		val DEFAULT: Set<String> = entries.filterNot { it == NOTES }.mapTo(LinkedHashSet()) { it.key }

		fun fromKeys(keys: Set<String>): Set<SyncContent> =
			entries.filterTo(LinkedHashSet()) { it.key in keys }
	}
}
