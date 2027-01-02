package org.koitharu.kotatsu.core.db

import android.content.Context
import androidx.room.Database
import androidx.room.InvalidationTracker
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.bookmarks.data.BookmarkEntity
import org.koitharu.kotatsu.bookmarks.data.BookmarkDeletion
import org.koitharu.kotatsu.bookmarks.data.BookmarksDao
import org.koitharu.kotatsu.core.db.dao.ChaptersDao
import org.koitharu.kotatsu.core.db.dao.MangaDao
import org.koitharu.kotatsu.core.db.dao.MangaSourcesDao
import org.koitharu.kotatsu.core.db.dao.PreferencesDao
import org.koitharu.kotatsu.core.db.dao.TagsDao
import org.koitharu.kotatsu.core.db.dao.TrackLogsDao
import org.koitharu.kotatsu.core.db.entity.ChapterEntity
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.core.db.entity.MangaPrefsEntity
import org.koitharu.kotatsu.core.db.entity.MangaSourceEntity
import org.koitharu.kotatsu.core.db.entity.MangaTagsEntity
import org.koitharu.kotatsu.core.db.entity.TagEntity
import org.koitharu.kotatsu.core.db.migrations.Migration10To11
import org.koitharu.kotatsu.core.db.migrations.Migration11To12
import org.koitharu.kotatsu.core.db.migrations.Migration12To13
import org.koitharu.kotatsu.core.db.migrations.Migration13To14
import org.koitharu.kotatsu.core.db.migrations.Migration14To15
import org.koitharu.kotatsu.core.db.migrations.Migration15To16
import org.koitharu.kotatsu.core.db.migrations.Migration16To17
import org.koitharu.kotatsu.core.db.migrations.Migration17To18
import org.koitharu.kotatsu.core.db.migrations.Migration18To19
import org.koitharu.kotatsu.core.db.migrations.Migration19To20
import org.koitharu.kotatsu.core.db.migrations.Migration1To2
import org.koitharu.kotatsu.core.db.migrations.Migration20To21
import org.koitharu.kotatsu.core.db.migrations.Migration21To22
import org.koitharu.kotatsu.core.db.migrations.Migration22To23
import org.koitharu.kotatsu.core.db.migrations.Migration23To24
import org.koitharu.kotatsu.core.db.migrations.Migration24To25
import org.koitharu.kotatsu.core.db.migrations.Migration25To26
import org.koitharu.kotatsu.core.db.migrations.Migration26To27
import org.koitharu.kotatsu.core.db.migrations.Migration27To28
import org.koitharu.kotatsu.core.db.migrations.Migration28To29
import org.koitharu.kotatsu.core.db.migrations.Migration29To30
import org.koitharu.kotatsu.core.db.migrations.Migration30To31
import org.koitharu.kotatsu.core.db.migrations.Migration31To32
import org.koitharu.kotatsu.core.db.migrations.Migration32To33
import org.koitharu.kotatsu.core.db.migrations.Migration33To34
import org.koitharu.kotatsu.core.db.migrations.Migration34To35
import org.koitharu.kotatsu.core.db.migrations.Migration35To36
import org.koitharu.kotatsu.core.db.migrations.Migration36To37
import org.koitharu.kotatsu.core.db.migrations.Migration37To38
import org.koitharu.kotatsu.core.db.migrations.Migration38To39
import org.koitharu.kotatsu.core.db.migrations.Migration39To40
import org.koitharu.kotatsu.core.db.migrations.Migration40To41
import org.koitharu.kotatsu.core.db.migrations.Migration41To42
import org.koitharu.kotatsu.core.db.migrations.Migration42To43
import org.koitharu.kotatsu.core.db.migrations.Migration43To44
import org.koitharu.kotatsu.core.db.migrations.Migration44To45
import org.koitharu.kotatsu.core.db.migrations.Migration45To46
import org.koitharu.kotatsu.core.db.migrations.Migration46To47
import org.koitharu.kotatsu.core.db.migrations.Migration47To48
import org.koitharu.kotatsu.core.db.migrations.Migration49To50
import org.koitharu.kotatsu.core.db.migrations.Migration48To49
import org.koitharu.kotatsu.core.db.migrations.Migration50To51
import org.koitharu.kotatsu.core.db.migrations.Migration51To52
import org.koitharu.kotatsu.core.db.migrations.Migration53To54
import org.koitharu.kotatsu.core.db.migrations.Migration55To56
import org.koitharu.kotatsu.core.db.migrations.Migration56To57
import org.koitharu.kotatsu.core.db.migrations.Migration57To58
import org.koitharu.kotatsu.core.db.migrations.Migration58To59
import org.koitharu.kotatsu.core.db.migrations.Migration59To60
import org.koitharu.kotatsu.core.db.migrations.Migration60To61
import org.koitharu.kotatsu.core.db.migrations.Migration61To62
import org.koitharu.kotatsu.core.db.migrations.Migration62To63
import org.koitharu.kotatsu.core.db.migrations.Migration63To64
import org.koitharu.kotatsu.core.db.entity.PrivateChapterCacheEntity
import org.koitharu.kotatsu.core.db.migrations.Migration54To55
import org.koitharu.kotatsu.core.db.migrations.Migration52To53
import org.koitharu.kotatsu.core.db.migrations.Migration2To3
import org.koitharu.kotatsu.core.db.migrations.Migration3To4
import org.koitharu.kotatsu.core.db.migrations.Migration4To5
import org.koitharu.kotatsu.core.db.migrations.Migration5To6
import org.koitharu.kotatsu.core.db.migrations.Migration6To7
import org.koitharu.kotatsu.core.db.migrations.Migration7To8
import org.koitharu.kotatsu.core.db.migrations.Migration8To9
import org.koitharu.kotatsu.core.db.migrations.Migration9To10
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetAssignmentEntity
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetsDao
import org.koitharu.kotatsu.favourites.data.FavouriteCategoriesDao
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.ExhentaiPresenceDao
import org.koitharu.kotatsu.favourites.data.ExhentaiPresenceEntity
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexDao
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.FavouritesDao
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.data.PrivateFavouritesDao
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupCategoryEntity
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupEntity
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupMemberEntity
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupMetadataDao
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupsDao
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupTimelineItemEntity
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupTrackingDao
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupTrackingEntity
import org.koitharu.kotatsu.history.data.HistoryDao
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.local.data.index.LocalMangaIndexDao
import org.koitharu.kotatsu.local.data.index.LocalMangaIndexEntity
import org.koitharu.kotatsu.readerjourney.data.ReaderJourneyAchievementEntity
import org.koitharu.kotatsu.readerjourney.data.ReaderJourneyChapterEntity
import org.koitharu.kotatsu.readerjourney.data.ReaderJourneyDao
import org.koitharu.kotatsu.readerjourney.data.ReaderJourneyProfileEntity
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingDao
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.stats.data.StatsDao
import org.koitharu.kotatsu.stats.data.StatsEntity
import org.koitharu.kotatsu.suggestions.data.SuggestionDao
import org.koitharu.kotatsu.suggestions.data.SuggestionEntity
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import org.koitharu.kotatsu.tracker.data.FeedCounter
import org.koitharu.kotatsu.tracker.data.FeedDeletion
import org.koitharu.kotatsu.tracker.data.HeldFeedRow
import org.koitharu.kotatsu.tracker.data.TracksDao
import org.koitharu.kotatsu.details.data.ChapterPersonalDao
import org.koitharu.kotatsu.details.data.ChapterProgressDao
import org.koitharu.kotatsu.details.data.ChapterProgressEntity
import org.koitharu.kotatsu.details.data.ChapterPersonalEntity
import org.koitharu.kotatsu.details.data.ChapterRatingEntity
import org.koitharu.kotatsu.details.data.ChapterRatingsDao
import org.koitharu.kotatsu.details.data.ReadingNoteEntity
import org.koitharu.kotatsu.details.data.ReadingNotesDao

const val DATABASE_VERSION = 64

@Database(
	entities = [
		PrivateChapterCacheEntity::class,
		FeedCounter::class, FeedDeletion::class, HeldFeedRow::class,
		MangaEntity::class, TagEntity::class, HistoryEntity::class, MangaTagsEntity::class, ChapterEntity::class, ChapterPersonalEntity::class, ChapterProgressEntity::class,
		ReadingNoteEntity::class, ChapterRatingEntity::class,
		FavouriteCategorySetEntity::class, FavouriteCategorySetAssignmentEntity::class,
		FavouriteCategoryEntity::class, FavouriteEntity::class, PrivateFavouriteEntity::class, MangaPrefsEntity::class,
		TrackEntity::class, TrackLogEntity::class, SuggestionEntity::class, BookmarkEntity::class, BookmarkDeletion::class, ScrobblingEntity::class,
		MangaSourceEntity::class, StatsEntity::class, LocalMangaIndexEntity::class, FavouriteDownloadIndexEntity::class,
		ExhentaiPresenceEntity::class,
		LibraryGroupEntity::class, LibraryGroupMemberEntity::class, LibraryGroupTimelineItemEntity::class,
		LibraryGroupCategoryEntity::class, LibraryGroupTrackingEntity::class,
		ReaderJourneyChapterEntity::class, ReaderJourneyProfileEntity::class, ReaderJourneyAchievementEntity::class,
	],
	version = DATABASE_VERSION,
)
abstract class MangaDatabase : RoomDatabase() {

	abstract fun getHistoryDao(): HistoryDao
	abstract fun getTagsDao(): TagsDao
	abstract fun getMangaDao(): MangaDao
	abstract fun getFavouritesDao(): FavouritesDao
	abstract fun getPrivateFavouritesDao(): PrivateFavouritesDao
	abstract fun getPreferencesDao(): PreferencesDao
	abstract fun getFavouriteCategoriesDao(): FavouriteCategoriesDao
	abstract fun getFavouriteCategorySetsDao(): FavouriteCategorySetsDao
	abstract fun getFavouriteDownloadIndexDao(): FavouriteDownloadIndexDao
	abstract fun getExhentaiPresenceDao(): ExhentaiPresenceDao
	abstract fun getTracksDao(): TracksDao
	abstract fun getTrackLogsDao(): TrackLogsDao
	abstract fun getSuggestionDao(): SuggestionDao
	abstract fun getBookmarksDao(): BookmarksDao
	abstract fun getScrobblingDao(): ScrobblingDao
	abstract fun getSourcesDao(): MangaSourcesDao
	abstract fun getStatsDao(): StatsDao
	abstract fun getReaderJourneyDao(): ReaderJourneyDao
	abstract fun getLocalMangaIndexDao(): LocalMangaIndexDao
	abstract fun getChaptersDao(): ChaptersDao
	abstract fun getChapterPersonalDao(): ChapterPersonalDao
	abstract fun getChapterRatingsDao(): ChapterRatingsDao
	abstract fun getReadingNotesDao(): ReadingNotesDao
	abstract fun getChapterProgressDao(): ChapterProgressDao
	abstract fun getLibraryGroupsDao(): LibraryGroupsDao
	abstract fun getLibraryGroupMetadataDao(): LibraryGroupMetadataDao
	abstract fun getLibraryGroupTrackingDao(): LibraryGroupTrackingDao
}

fun getDatabaseMigrations(context: Context): Array<Migration> = arrayOf(
	Migration1To2(), Migration2To3(), Migration3To4(), Migration4To5(), Migration5To6(), Migration6To7(),
	Migration7To8(), Migration8To9(), Migration9To10(), Migration10To11(), Migration11To12(), Migration12To13(),
	Migration13To14(), Migration14To15(), Migration15To16(), Migration16To17(), Migration17To18(), Migration18To19(),
	Migration19To20(), Migration20To21(), Migration21To22(), Migration22To23(), Migration23To24(), Migration24To25(),
	Migration25To26(), Migration26To27(), Migration27To28(), Migration28To29(), Migration29To30(), Migration30To31(),
	Migration31To32(), Migration32To33(), Migration33To34(), Migration34To35(), Migration35To36(), Migration36To37(),
	Migration37To38(), Migration38To39(), Migration39To40(), Migration40To41(), Migration41To42(), Migration42To43(),
	Migration43To44(), Migration44To45(), Migration45To46(), Migration46To47(), Migration47To48(), Migration48To49(), Migration49To50(),
	Migration50To51(),
    Migration51To52(), Migration52To53(), Migration53To54(), Migration54To55(), Migration55To56(),
	Migration56To57(),
	Migration57To58(),
	Migration58To59(),
	Migration59To60(context),
	Migration60To61(context),
	Migration61To62(context),
	Migration62To63(context),
	Migration63To64(),
)

fun MangaDatabase(context: Context): MangaDatabase = Room
	.databaseBuilder(context, MangaDatabase::class.java, "kotatsu-db")
	.addMigrations(*getDatabaseMigrations(context))
	.addCallback(DatabasePrePopulateCallback(context.resources))
	.build()

@OptIn(DelicateCoroutinesApi::class)
fun InvalidationTracker.removeObserverAsync(observer: InvalidationTracker.Observer) {
	val scope = processLifecycleScope
	if (scope.isActive) {
		processLifecycleScope.launch(Dispatchers.Default, CoroutineStart.ATOMIC) {
			removeObserver(observer)
		}
	}
}
