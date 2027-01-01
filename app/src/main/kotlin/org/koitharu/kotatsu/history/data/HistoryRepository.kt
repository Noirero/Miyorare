package org.koitharu.kotatsu.history.data

import androidx.room.withTransaction
import dagger.Reusable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.db.DetailsCachePolicy
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaList
import org.koitharu.kotatsu.core.db.entity.toMangaTags
import org.koitharu.kotatsu.core.db.entity.toMangaTagsList
import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.core.model.MangaNovelSection
import org.koitharu.kotatsu.core.model.MangaSource as resolveMangaSource
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.model.toMangaSources
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.core.ui.util.ReversibleHandle
import org.koitharu.kotatsu.core.util.ext.mapItems
import org.koitharu.kotatsu.core.util.ext.flattenLatest
import org.koitharu.kotatsu.history.domain.model.MangaWithHistory
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import org.koitharu.kotatsu.details.data.ChapterProgressEntity
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.util.findById
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.tryScrobble
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.tracker.domain.CheckNewChaptersUseCase
import kotlin.math.ceil
import javax.inject.Inject
import javax.inject.Provider

@Reusable
class HistoryRepository @Inject constructor(
	private val db: MangaDatabase,
	private val settings: AppSettings,
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val mangaRepository: MangaDataRepository,
	private val localObserver: HistoryLocalObserver,
	private val newChaptersUseCaseProvider: Provider<CheckNewChaptersUseCase>,
) {

	suspend fun getList(offset: Int, limit: Int): List<Manga> {
		val entities = db.getHistoryDao().findAll(offset, limit)
		return entities.map { it.toManga() }
	}

	suspend fun search(query: String, kind: SearchKind, limit: Int): List<Manga> {
		val dao = db.getHistoryDao()
		val q = "%$query%"
		val entities = when (kind) {
			SearchKind.SIMPLE,
			SearchKind.TITLE -> dao.searchByTitle(q, limit).sortedBy { it.manga.title.levenshteinDistance(query) }

			SearchKind.AUTHOR -> dao.searchByAuthor(q, limit)
			SearchKind.TAG -> dao.searchByTag(q, limit)
		}
		return entities.toMangaList()
	}

	suspend fun getLastOrNull(): Manga? {
		val entity = db.getHistoryDao().findAll(0, 1).firstOrNull() ?: return null
		return entity.toManga()
	}

	fun observeLast(): Flow<Manga?> {
		return db.getHistoryDao().observeAll(1).map {
			val first = it.firstOrNull()
			first?.toManga()
		}
	}

	fun observeAll(): Flow<List<Manga>> {
		return db.getHistoryDao().observeAll().mapItems {
			it.toManga()
		}
	}

	fun observeAll(limit: Int): Flow<List<Manga>> {
		return db.getHistoryDao().observeAll(limit).mapItems {
			it.toManga()
		}
	}

	fun observeAllWithHistory(
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		minUpdatedAt: Long = 0L,
		space: FavouriteSpace = FavouriteSpace.NORMAL,
		section: MangaNovelSection? = null,
		maxUpdatedAtExclusive: Long? = null,
		searchQuery: String = "",
	): Flow<List<MangaWithHistory>> {
		val predicates = if (section == null) flowOf(null) else db.getHistoryDao()
			.observeSourceNames()
			.map { names ->
				val novelNames = names.filter { resolveMangaSource(it).isNovelSource }
				historyContentSectionPredicate(section, novelNames)
			}
			.distinctUntilChanged()
		return predicates.map { predicate ->
			val downloaded = ListFilterOption.Downloaded in filterOptions
			val scopedPredicate = listOfNotNull(predicate, historyTitleSearchPredicate(searchQuery),
				localObserver.downloadedPredicate(space, filterOptions))
				.joinToString(" AND ") { "($it)" }.ifEmpty { null }
			val filterOptions = filterOptions - ListFilterOption.Downloaded - ListFilterOption.NOT_DOWNLOADED
			if (space == FavouriteSpace.NORMAL && downloaded) {
				localObserver.observeAll(order, filterOptions, limit, minUpdatedAt, scopedPredicate, maxUpdatedAtExclusive)
			} else {
				val flow = if (space == FavouriteSpace.PRIVATE) {
					db.getHistoryDao().observeAllPrivate(order, filterOptions, limit, minUpdatedAt, scopedPredicate, maxUpdatedAtExclusive)
				} else {
					db.getHistoryDao().observeAll(order, filterOptions, limit, minUpdatedAt, scopedPredicate, maxUpdatedAtExclusive)
				}
				flow.mapItems {
					MangaWithHistory(it.toManga(), it.history.toMangaHistory())
				}.distinctUntilChanged()
			}
		}.flattenLatest()
	}

	/** Uses the exact same Manga/Novel source predicate and Normal/Private scope as the paged feed. */
	fun observeHistoryTimestamps(
		filterOptions: Set<ListFilterOption>,
		space: FavouriteSpace,
		section: MangaNovelSection,
		searchQuery: String = "",
	): Flow<List<Long>> = db.getHistoryDao().observeSourceNames()
		.map { names ->
			val novelNames = names.filter { resolveMangaSource(it).isNovelSource }
			historyContentSectionPredicate(section, novelNames)
		}
		.distinctUntilChanged()
		.map { predicate ->
			val scopedPredicate = listOfNotNull(predicate, historyTitleSearchPredicate(searchQuery),
				localObserver.downloadedPredicate(space, filterOptions))
				.joinToString(" AND ") { "($it)" }
			db.getHistoryDao().observeHistoryTimestamps(filterOptions - ListFilterOption.Downloaded - ListFilterOption.NOT_DOWNLOADED, space, scopedPredicate)
		}
		.flattenLatest()

	fun observeOne(id: Long, space: FavouriteSpace? = null): Flow<MangaHistory?> {
		return db.getHistoryDao().observe(id).map {
			it?.takeIf { row -> space == null || row.space == space.dbValue }?.toMangaHistory()
		}
	}

	suspend fun addOrUpdate(
		manga: Manga,
		chapterId: Long,
		page: Int,
		scroll: Int,
		percent: Float,
		force: Boolean,
		space: FavouriteSpace? = null,
		manualMark: Boolean = false,
		feedAuthorized: (() -> Boolean)? = null,
	) {
		val access = feedAuthorized ?: space?.let { newChaptersUseCaseProvider.get().access(it) }
		if (!force && shouldSkip(manga)) return
		assert(manga.chapters != null)
		// Decide against the row read inside this transaction, not a stale preflight read.
		// Retire Search visibility before ownership changes, and retain the barrier
		// until the outer Room transaction has committed or rolled back.
		val updated = PrivateFavouritesIsolation.withConditionalSearchVisibilityMutation { beginMutation ->
			db.withTransaction {
				val previous = db.getHistoryDao().findIncludingDeleted(manga.id)
				val resolvedSpace = space ?: previous?.let { FavouriteSpace.fromDb(it.space) }
					?: FavouriteSpace.NORMAL
				val changeSpace = previous != null && previous.space != resolvedSpace.dbValue
				// Only an actual Reader visit may take over the other space's single History cursor.
				if (manualMark && changeSpace) return@withTransaction null
				val introducePrivate = resolvedSpace == FavouriteSpace.PRIVATE &&
					(previous == null || previous.deletedAt != 0L)
				if (changeSpace || introducePrivate) beginMutation()
				addOrUpdateLocalLocked(
					manga, chapterId, page, scroll, percent, resolvedSpace, changeSpace, access.takeIf { space != null },
				)
				resolvedSpace
			}
		}
		if (updated == null) return
		// Source checks and tracker requests can involve network I/O. Keeping them outside Room's
		// transaction prevents a slow source/tracker from holding the database writer and stalling UI.
		if (access != null && access()) newChaptersUseCaseProvider.get().reader(manga, chapterId, updated, access)
		if (space != FavouriteSpace.PRIVATE && !isPrivateOnly(manga.id) && !hasPrivateHistory(manga.id)) {
			scrobblers.forEach { it.tryScrobble(manga, chapterId) }
		}
	}

	internal suspend fun hasPrivateHistory(mangaId: Long): Boolean =
		db.getHistoryDao().findIncludingDeleted(mangaId)?.space == FavouriteSpace.PRIVATE.dbValue

	suspend fun advanceFromTracking(
		manga: Manga,
		chapters: List<MangaChapter>,
		targetIndex: Int,
	): Boolean {
		if (shouldSkip(manga) || targetIndex !in chapters.indices) return false
		val advanced = db.withTransaction {
			if (isPrivateOnly(manga.id)) return@withTransaction false
			val history = db.getHistoryDao().findIncludingDeleted(manga.id)
			if (!canAdvanceFromTracking(history, chapters, targetIndex)) return@withTransaction false
			val target = chapters[targetIndex]
			addOrUpdateLocalLocked(
				manga = manga,
				chapterId = target.id,
				page = 0,
				scroll = 0,
				percent = (targetIndex + 1) / chapters.size.toFloat(),
				space = FavouriteSpace.NORMAL,
				feedAccess = { true },
			)
			true
		}
		if (advanced) {
			newChaptersUseCaseProvider.get().reader(manga, chapters[targetIndex].id, FavouriteSpace.NORMAL) { true }
		}
		return advanced
	}

	/** Local atomic history/feed mutation only. Never perform source/tracker I/O from this function. */
	private suspend fun addOrUpdateLocalLocked(
		manga: Manga,
		chapterId: Long,
		page: Int,
		scroll: Int,
		percent: Float,
		space: FavouriteSpace,
		changeSpace: Boolean = false,
		feedAccess: (() -> Boolean)? = null,
	) {
		mangaRepository.storeManga(manga.copy(chapters = null), replaceExisting = true)
		val branch = manga.chapters?.findById(chapterId)?.branch
		val historyDao = db.getHistoryDao()
		if (manga.source.name == EhentaiSourceFamily.OFFICIAL_SOURCE_NAME ||
			manga.source.name == "TSUKI:GEKKOUSHI:gekkoushi:EXHENTAI") {
			// The global row is the latest cursor, not a version archive. Keep an older
			// cursor's position if no per-chapter progress was ever recorded for it.
			// Never recreate an explicitly reset/unread position.
			val previous = historyDao.find(manga.id)
			if (previous != null && previous.chapterId != chapterId &&
				!settings.shouldResetChapterPage(manga.id, previous.chapterId, FavouriteSpace.fromDb(previous.space))
			) {
				val cached = db.getChaptersDao().findAll(manga.id).singleOrNull {
					it.chapterId == previous.chapterId && it.source == manga.source.name
				}
				val url = cached?.url ?: "miyorare-exhentai-chapter:${previous.chapterId}"
				val progress = db.getChapterProgressDao()
				if (progress.find(manga.id, manga.source.name, url, previous.space) == null) {
					progress.upsert(ChapterProgressEntity(
						mangaId = manga.id, source = manga.source.name, url = url, space = previous.space,
						page = previous.page, scroll = previous.scroll.toInt(), totalPages = null,
					))
				}
			}
		}
		historyDao.upsert(
			HistoryEntity(
				mangaId = manga.id,
				createdAt = System.currentTimeMillis(),
				updatedAt = System.currentTimeMillis(),
				chapterId = chapterId,
				page = page,
				scroll = scroll.toFloat(),
				percent = percent,
				chaptersCount = manga.chapters?.count { it.branch == branch } ?: 0,
				deletedAt = 0L,
				space = space.dbValue,
			),
		)
		// Generic upserts preserve existing ownership. Tracking and implicit reads retain it;
		// avoid a visibility mutation for ordinary progress-only updates.
		if (changeSpace) historyDao.updateSpace(manga.id, space.dbValue)
		if (feedAccess == null || !feedAccess()) return
		if (space == FavouriteSpace.NORMAL && !db.getTracksDao().canExport(manga.id)) return
		val logs = db.getTrackLogsDao()
		if (logs.findUnreadIds(manga.id, space.dbValue).isEmpty()) return
		val chapters = db.getChaptersDao().findAll(manga.id)
		val cursor = chapters.singleOrNull { it.chapterId == chapterId } ?: return
		val readIds = chapters.filter { it.branch == cursor.branch && it.index <= cursor.index }.mapTo(HashSet()) { it.chapterId }
		if (logs.acknowledgeThrough(manga.id, space.dbValue, readIds)) {
			db.getTracksDao().clearCounter(manga.id, space.dbValue)
		}
		if (!feedAccess()) throw kotlinx.coroutines.CancellationException("Reader access expired")
	}

	private suspend fun isPrivateOnly(mangaId: Long): Boolean =
		db.getPrivateFavouritesDao().isPrivateOnly(mangaId)

	suspend fun getOne(manga: Manga, space: FavouriteSpace? = null): MangaHistory? {
		return db.getHistoryDao().find(manga.id)?.takeIf { space == null || it.space == space.dbValue }
			?.recoverIfNeeded(manga)?.toMangaHistory()
	}

	suspend fun getProgress(mangaId: Long, mode: ProgressIndicatorMode): ReadingProgress? {
		val entity = db.getHistoryDao().find(mangaId) ?: return null
		val fixedPercent = if (ReadingProgress.isCompleted(entity.percent)) 1f else entity.percent
		return ReadingProgress(
			percent = fixedPercent,
			totalChapters = entity.chaptersCount,
			mode = mode,
		).takeIf { it.isValid() }
	}

	suspend fun delete(manga: Manga) = db.withTransaction {
		db.getHistoryDao().delete(manga.id)
		mangaRepository.gcChaptersCache(setOf(manga.id))
	}

	suspend fun clear(space: FavouriteSpace, minDate: Long? = null, notFavorite: Boolean = false) =
		removeHistory(space, selected = null, minDate, notFavorite)

	suspend fun delete(ids: Collection<Long>, space: FavouriteSpace) =
		removeHistory(space, ids.toSet(), minDate = null, notFavorite = false)

	private suspend fun removeHistory(
		space: FavouriteSpace,
		selected: Set<Long>?,
		minDate: Long?,
		notFavorite: Boolean,
	): ReversibleHandle? = db.withTransaction {
		val dao = db.getHistoryDao()
		val owner = space.dbValue
		val ids = selected?.chunked(500)?.flatMap { dao.selectedRemovalIds(owner, it) }
			?: dao.removalIds(owner, minDate, notFavorite)
		if (ids.isEmpty()) return@withTransaction null
		val stamp = dao.nextDeletionTime()
		for (chunk in ids.chunked(500)) {
			check(dao.changeDeletion(chunk, owner, 0L, stamp) == chunk.size)
		}
		// Keep the existing retention window for range cleanup. Clear-all only marks history.
		when {
			selected != null -> mangaRepository.gcChaptersCache(ids)
			minDate != null || notFavorite -> db.getChaptersDao().gc(ids, DetailsCachePolicy.recentDetailsCutoff())
		}
		ReversibleHandle {
			db.withTransaction {
				for (chunk in ids.chunked(500)) dao.changeDeletion(chunk, owner, stamp, 0L)
			}
		}
	}

	suspend fun deleteOrSwap(manga: Manga, alternative: Manga?) {
		if (alternative == null || db.getMangaDao().update(alternative.toEntity()) <= 0) delete(manga)
	}

	suspend fun getPopularTags(limit: Int): List<MangaTag> =
		db.getHistoryDao().findPopularTags(limit).toMangaTagsList()

	suspend fun getPopularSources(limit: Int): List<MangaSource> =
		db.getHistoryDao().findPopularSources(limit).toMangaSources()

	fun shouldSkip(manga: Manga): Boolean = settings.isIncognitoModeEnabled(manga.isNsfw())

	fun observeShouldSkip(manga: Manga): Flow<Boolean> {
		return settings.observe(AppSettings.KEY_INCOGNITO_MODE, AppSettings.KEY_INCOGNITO_NSFW)
			.map { shouldSkip(manga) }
			.distinctUntilChanged()
	}

	private suspend fun HistoryEntity.recoverIfNeeded(manga: Manga): HistoryEntity? {
		val chapters = manga.chapters
		if (manga.isLocal || chapters.isNullOrEmpty() || chapters.findById(chapterId) != null) return this
		// A missing projected CBZ chapter/version is historical, not a source reorder.
		if (manga.source.name == EhentaiSourceFamily.OFFICIAL_SOURCE_NAME ||
			manga.source.name == "TSUKI:GEKKOUSHI:gekkoushi:EXHENTAI") return this
		val index = ceil(chapters.size * percent.toDouble()).toInt() - 1
		val newChapterId = chapters.getOrNull(index.coerceIn(chapters.indices))?.id ?: return this
		// The shared cursor can change hands between lookup and chapter recovery. An update
		// preserves the current owner, so writing a stale position here would cross spaces.
		return db.withTransaction {
			val dao = db.getHistoryDao()
			if (dao.find(manga.id) != this@recoverIfNeeded) return@withTransaction null
			copy(chapterId = newChapterId).also { dao.update(it) }
		}
	}

	private fun HistoryWithManga.toManga() = manga.toManga(tags.toMangaTags(), null)
}

/**
 * External tracking may only create/advance local history. It must never resurrect explicitly
 * deleted history, move progress backwards, or guess across an unknown chapter/branch mapping.
 */
internal fun canAdvanceFromTracking(
	history: HistoryEntity?,
	chapters: List<MangaChapter>,
	targetIndex: Int,
): Boolean {
	if (targetIndex !in chapters.indices || history?.space == FavouriteSpace.PRIVATE.dbValue ||
		history?.deletedAt?.let { it != 0L } == true
	) {
		return false
	}
	val currentIndex = history?.let { item -> chapters.indexOfFirst { it.id == item.chapterId } } ?: -1
	return history == null || currentIndex >= 0 && targetIndex > currentIndex
}

/**
 * Query-only predicate, never a schema migration. The source namespace matches isNovelSource;
 * LOCAL also uses the canonical .epub / 00.Novel path rules. Always quote stored source names.
 */
internal fun historyContentSectionPredicate(
	section: MangaNovelSection,
	novelSourceNames: Collection<String>,
): String {
	val sources = novelSourceNames.distinct().sorted()
	val novelSource = if (sources.isEmpty()) "0" else
		"manga.source IN (" + sources.joinToString(",") { "'" + it.replace("'", "''") + "'" } + ")"
	val path = "lower(replace(manga.url, char(92), '/'))"
	// Match isNovelContentPath: only the URL path, not query/fragment text, has an EPUB suffix.
	val noFragment = "substr($path, 1, instr($path || '#', '#') - 1)"
	val clean = "substr($noFragment, 1, instr($noFragment || '?', '?') - 1)"
	val localNovel = "(manga.source = 'LOCAL' AND (" +
		"$path LIKE '%/00.novel/%' OR $path LIKE '00.novel/%' OR " +
		"$clean LIKE '%/00.novel' OR $clean LIKE '%.epub' OR $clean LIKE 'smart-local://manga/%/novel.pdf'))"
	val novel = "($novelSource OR $localNovel)"
	return if (section == MangaNovelSection.NOVEL) novel else "NOT $novel"
}

/**
 * Apply title matching in SQL before pagination/date aggregation. Escape LIKE metacharacters and
 * SQL apostrophes so user-entered %, _ and backslashes are treated as literal title characters.
 */
internal fun historyTitleSearchPredicate(rawQuery: String): String? {
	val query = rawQuery.trim().takeIf { it.isNotEmpty() } ?: return null
	val escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
	val pattern = "'%" + escaped.replace("'", "''") + "%'"
	return "(manga.title LIKE $pattern ESCAPE char(92) OR manga.alt_title LIKE $pattern ESCAPE char(92) " +
		"OR EXISTS(SELECT 1 FROM preferences p WHERE p.manga_id = manga.manga_id " +
		"AND p.title_override LIKE $pattern ESCAPE char(92)))"
}
