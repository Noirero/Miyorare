package org.koitharu.kotatsu.list.domain

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.ColorRes
import androidx.annotation.IntDef
import androidx.collection.MutableScatterSet
import androidx.collection.ScatterSet
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode.CHAPTERS_READ
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.ui.model.MangaOverride
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.DownloadedContentClassifier
import org.koitharu.kotatsu.favourites.domain.FavouriteUnreadCounter
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.list.ui.model.MangaDetailedListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.tracker.domain.TrackingRepository
import org.koitharu.kotatsu.tracker.domain.model.TrackingLogItem
import org.koitharu.kotatsu.tracker.ui.feed.model.FeedItem
import javax.inject.Inject

@Reusable
class MangaListMapper @Inject constructor(
	@ApplicationContext context: Context,
	private val settings: AppSettings,
	private val trackingRepository: TrackingRepository,
	private val historyRepository: HistoryRepository,
	private val favouritesRepository: FavouritesRepository,
	private val favouriteUnreadCounter: FavouriteUnreadCounter,
	private val localMangaIndex: LocalMangaIndex,
	private val downloads: DownloadedContentClassifier,
	private val dataRepository: MangaDataRepository,
	private val db: MangaDatabase,
) {

	private val dict by lazy { readTagsDict(context) }

	suspend fun toListModelList(
		manga: Collection<Manga>,
		mode: ListMode,
		@Flags flags: Int = DEFAULTS,
	): List<MangaListModel> = ArrayList<MangaListModel>(manga.size).apply {
		toListModelList(
			destination = this,
			manga = manga,
			mode = mode,
			flags = flags,
		)
	}

	suspend fun toListModelList(
		destination: MutableCollection<in MangaListModel>,
		manga: Collection<Manga>,
		mode: ListMode,
		@Flags flags: Int = DEFAULTS,
		space: FavouriteSpace = FavouriteSpace.NORMAL,
	) {
		if (space == FavouriteSpace.NORMAL) {
			destination.addAll(toNormalDiscoveryModels(manga, mode, flags, filterContent = false))
			return
		}
		val options = getOptions(flags)
		val saved = if (options.isBadgeEnabled(SAVED)) downloads.getKnownDownloadedIds(space, manga.map { it.id }) else emptySet()
		val sources = savedSources(saved)
		val overrides = dataRepository.getOverrides()
		val unreadSnapshot = getUnreadSnapshot(manga, mode, options, flags, space)
		manga.mapTo(destination) {
			toListModelImpl(
				space = space,
				manga = it,
				mode = mode,
				options = if (sources[it.id] == it.source.name) options else options and SAVED.inv(),
				override = overrides[it.id],
				unreadCount = unreadSnapshot?.getUnreadCountOrNull(it.id),
				chapterReadingProgress = unreadSnapshot?.getProgress(it.id, settings.progressIndicatorMode),
			)
		}
	}

	/**
	 * Search must not attach Private reading/override metadata to an otherwise public remote hit.
	 * Keep the hit and use the existing Normal membership rule for shared overrides. Saved uses
	 * the physical Local projection, rather than an unqualified index/alias membership check.
	 */
	internal suspend fun toNormalSearchGridModels(
		manga: Collection<Manga>,
		@Flags flags: Int = DEFAULTS,
	): List<MangaListModel> = toNormalDiscoveryModels(manga, ListMode.GRID, flags)

	/** Same Normal-safe metadata authority, without changing the caller's display mode. */
	internal suspend fun toNormalDiscoveryModels(
		manga: Collection<Manga>,
		mode: ListMode,
		@Flags flags: Int = DEFAULTS,
		filterContent: Boolean = true,
	): List<MangaListModel> {
		if (manga.isEmpty()) return emptyList()
		val options = getOptions(flags)
		val privateDao = db.getPrivateFavouritesDao()
		val isolated = !privateDao.isIsolationDisabled()
		val ids = manga.map { it.id }.distinct()
		val privateMemberships = if (isolated) ids.chunked(500).flatMap {
			privateDao.findSearchMemberships(it)
		} else emptyList()
		val privateIds = privateMemberships.mapTo(HashSet()) { it.mangaId }
		val privateOnly = privateMemberships.filterNot { it.hasNormalMembership }.mapTo(HashSet()) { it.mangaId }
		val privateHistory = if (isolated) ids.chunked(500).flatMap {
			db.getHistoryDao().findByIds(it)
		}.filter { it.space == FavouriteSpace.PRIVATE.dbValue }.mapTo(HashSet()) { it.mangaId } else emptySet()
		val saved = if (options.isBadgeEnabled(SAVED)) savedSources(localMangaIndex.normalSearchSavedIds(ids)) else emptyMap()
		// HistoryDao's existing Normal visibility rule excludes any Private membership,
		// including shared membership. Overrides and physical downloads have distinct authority.
		val protectedReading = privateIds + privateHistory
		val overrides = dataRepository.getOverrides()
		val unread = getUnreadSnapshot(manga.filterNot { it.id in protectedReading }, mode, options, flags)
		return manga.map { item ->
			val protected = item.id in protectedReading
			val safeOptions = (options and SAVED.inv()).let {
				if (protected) it and PROGRESS.inv() and COUNTER.inv() else it
			}
			val row = toListModelImpl(
				manga = item,
				mode = mode,
				options = safeOptions,
				override = overrides[item.id].takeUnless { item.id in privateOnly },
				unreadCount = if (protected) null else unread?.getUnreadCountOrNull(item.id),
				chapterReadingProgress = if (protected) null else unread?.getProgress(item.id, settings.progressIndicatorMode),
			)
			when (row) {
				is MangaGridModel -> row.copy(isSaved = saved[item.id] == item.source.name)
				is MangaDetailedListModel -> row.copy(isSaved = saved[item.id] == item.source.name)
				is MangaCompactListModel -> row
				else -> row
			}
		}.filter { row ->
			!filterContent || !settings.isNsfwContentDisabled || (!row.manga.isNsfw() && !row.toMangaWithOverride().isNsfw())
		}
	}

	private suspend fun savedSources(ids: Set<Long>): Map<Long, String> =
		ids.chunked(500).flatMap { db.getMangaDao().findSourceNamesByIds(it) }.associate { it.mangaId to it.source }

	suspend fun toListModel(
		manga: Manga,
		mode: ListMode,
		@Flags flags: Int = DEFAULTS,
		space: FavouriteSpace = FavouriteSpace.NORMAL,
	): MangaListModel = buildList<MangaListModel> {
		toListModelList(this, listOf(manga), mode, flags, space)
	}.single()

	suspend fun toFeedItem(logItem: TrackingLogItem): FeedItem {
		val override = dataRepository.getOverride(logItem.manga.id)
		val cursor = db.getHistoryDao().feedChapter(logItem.manga.id, logItem.space.dbValue)
		val chapters = if (cursor != null) {
			val allChapters = db.getChaptersDao().findAll(logItem.manga.id)
			val lastReadChapterIndex = allChapters.indexOfFirst { it.chapterId == cursor }
			if (lastReadChapterIndex != -1) {
				logItem.chapters.map { chapter ->
					val chapterIndex = allChapters.indexOfFirst { it.chapterId == chapter.id }
					val isNew = chapterIndex == -1 || chapterIndex > lastReadChapterIndex ||
						allChapters[chapterIndex].branch != allChapters[lastReadChapterIndex].branch
					chapter.copy(isNew = isNew)
				}
			} else {
				logItem.chapters
			}
		} else {
			logItem.chapters
		}

		val isNew = logItem.isNew && chapters.any { it.isNew }

		return FeedItem(
			id = logItem.id,
			override = override,
			chapters = chapters,
			manga = logItem.manga,
			isNew = isNew,
			isUnread = logItem.isNew,
		)
	}

	fun mapTags(tags: Collection<MangaTag>) = tags.map {
		ChipsView.ChipModel(
			tint = getTagTint(it),
			title = it.title,
			data = it,
		)
	}

	private suspend fun toCompactListModel(
		space: FavouriteSpace,
		manga: Manga,
		@Options options: Int,
		override: MangaOverride?,
	) = MangaCompactListModel(
		manga = manga,
		override = override,
		subtitle = manga.tags.joinToString(", ") { it.title },
		counter = getCounter(manga.id, options, space),
		isFavorite = isFavorite(manga.id, options),
	)

	private suspend fun toDetailedListModel(
		space: FavouriteSpace,
		manga: Manga,
		@Options options: Int,
		override: MangaOverride?,
		chapterReadingProgress: ReadingProgress?,
	) = MangaDetailedListModel(
		subtitle = manga.altTitles.firstOrNull(),
		manga = manga,
		override = override,
		counter = getCounter(manga.id, options, space),
		progress = getProgress(manga.id, options, chapterReadingProgress),
		isFavorite = isFavorite(manga.id, options),
		isSaved = options.isBadgeEnabled(SAVED),
		tags = mapTags(manga.tags),
	)

	private suspend fun toGridModel(
		space: FavouriteSpace,
		manga: Manga,
		@Options options: Int,
		override: MangaOverride?,
		isTitleHidden: Boolean,
		unreadCount: Int?,
		chapterReadingProgress: ReadingProgress?,
	) = MangaGridModel(
		manga = manga,
		override = override,
		counter = getCounter(manga.id, options, space),
		progress = getProgress(manga.id, options, chapterReadingProgress),
		isFavorite = isFavorite(manga.id, options),
		isSaved = options.isBadgeEnabled(SAVED),
		isTitleHidden = isTitleHidden,
		isTitleOverCover = settings.isTitleOverCover,
		isGridSpacingIncreased = settings.isGridSpacingIncreased,
		unreadCount = unreadCount,
	)

	private suspend fun toListModelImpl(
		manga: Manga,
		mode: ListMode,
		@Options options: Int,
		override: MangaOverride?,
		unreadCount: Int?,
		chapterReadingProgress: ReadingProgress?,
		space: FavouriteSpace = FavouriteSpace.NORMAL,
	): MangaListModel = when (mode) {
		ListMode.LIST -> toCompactListModel(space, manga, options, override)
		ListMode.DETAILED_LIST -> toDetailedListModel(space, manga, options, override, chapterReadingProgress)
		ListMode.GRID -> toGridModel(space, manga, options, override, false, unreadCount, chapterReadingProgress)
		ListMode.COVER_ONLY -> toGridModel(space, manga, options, override, true, unreadCount, chapterReadingProgress)
	}

	private suspend fun getCounter(mangaId: Long, @Options options: Int, space: FavouriteSpace): Int {
		return if (options.isBadgeEnabled(COUNTER) && settings.isTrackerEnabled) {
			trackingRepository.getNewChaptersCount(mangaId, space)
		} else {
			0
		}
	}

	private suspend fun getProgress(mangaId: Long, @Options options: Int, chapterReadingProgress: ReadingProgress?): ReadingProgress? {
		if (!options.isBadgeEnabled(PROGRESS)) return null
		// CHAPTERS_READ must never reinterpret global story-position History.percent as visit count.
		if (settings.progressIndicatorMode == CHAPTERS_READ) return chapterReadingProgress
		return historyRepository.getProgress(mangaId, settings.progressIndicatorMode)
	}

	private suspend fun getUnreadSnapshot(
		manga: Collection<Manga>,
		mode: ListMode,
		@Options options: Int,
		@Flags flags: Int,
		space: FavouriteSpace = FavouriteSpace.NORMAL,
	): FavouriteUnreadCounter.Snapshot? {
		if (flags and NO_MODERN_READING_STATE != 0 || !options.isBadgeEnabled(PROGRESS)) return null
		if (settings.progressIndicatorMode == CHAPTERS_READ) {
			return favouriteUnreadCounter.getSnapshot(manga.map { it.id }, includeUnread = true, space = space,
                legacyNovelIds = manga.asSequence().filter { it.isNovelContent }.map { it.id }.toSet())
		}
		if (settings.miyorareDesignStyle != MiyorareDesignStyle.MODERN) {
			return null
		}
		if (mode != ListMode.GRID && mode != ListMode.COVER_ONLY) return null
		return favouriteUnreadCounter.getSnapshot(manga.map { it.id }, includeUnread = true, space = space,
                legacyNovelIds = manga.asSequence().filter { it.isNovelContent }.map { it.id }.toSet())
	}

	private suspend fun isFavorite(mangaId: Long, @Options options: Int): Boolean {
		return options.isBadgeEnabled(FAVORITE) && favouritesRepository.isFavorite(mangaId)
	}


	@ColorRes
	private fun getTagTint(tag: MangaTag): Int {
		return if (tag.title.lowercase() in dict) {
			R.color.warning
		} else {
			0
		}
	}

	private fun readTagsDict(context: Context): ScatterSet<String> =
		context.resources.openRawResource(R.raw.tags_warnlist).use {
			val set = MutableScatterSet<String>()
			it.bufferedReader().forEachLine { x ->
				val line = x.trim().lowercase()
				if (line.isNotEmpty()) {
					set.add(line)
				}
			}
			set.trim()
			set
		}

	private fun Int.isBadgeEnabled(@Options badge: Int) = this and badge == badge

	@Options
	@SuppressLint("WrongConstant")
	private fun getOptions(@Flags flags: Int): Int {
		var options = settings.getMangaListBadges() or PROGRESS or COUNTER
		options = options and flags.inv()
		return options
	}

	@IntDef(DEFAULTS, NO_SAVED, NO_PROGRESS, NO_FAVORITE, NO_COUNTER, NO_MODERN_READING_STATE, flag = true)
	@Retention(AnnotationRetention.SOURCE)
	annotation class Flags

	@IntDef(NONE, SAVED, FAVORITE, PROGRESS, COUNTER)
	@Retention(AnnotationRetention.SOURCE)
	private annotation class Options

	companion object {

		private const val NONE = 0
		private const val SAVED = 1
		private const val PROGRESS = 2
		private const val FAVORITE = 4
		private const val COUNTER = 8

		const val DEFAULTS = NONE
		const val NO_SAVED = SAVED
		const val NO_PROGRESS = PROGRESS
		const val NO_FAVORITE = FAVORITE
		const val NO_COUNTER = COUNTER
		const val NO_MODERN_READING_STATE = 16
	}
}
