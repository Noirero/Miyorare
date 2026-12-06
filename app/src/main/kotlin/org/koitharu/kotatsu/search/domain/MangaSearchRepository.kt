package org.koitharu.kotatsu.search.domain

import android.app.SearchManager
import android.content.Context
import android.provider.SearchRecentSuggestions
import androidx.core.net.toFile
import androidx.core.net.toUri
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaTag
import org.koitharu.kotatsu.core.db.entity.toMangaTagsList
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaSource as resolveMangaSource
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.domain.model.LocalManga
import java.io.File
import javax.inject.Provider
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.search.ui.MangaSuggestionsProvider
import javax.inject.Inject

@Reusable
class MangaSearchRepository @Inject constructor(
	private val db: MangaDatabase,
	private val sourcesRepository: MangaSourcesRepository,
	@ApplicationContext private val context: Context,
	private val recentSuggestions: SearchRecentSuggestions,
	private val settings: AppSettings,
	private val localRepository: Provider<LocalMangaRepository>,
) {

	suspend fun getMangaSuggestion(query: String, limit: Int, source: MangaSource?): List<Manga> = when {
		query.isEmpty() -> db.getSuggestionDao().getTopManga(limit)
		source != null -> db.getMangaDao().searchByTitle("%$query%", source.name, limit)
		else -> db.getMangaDao().searchByTitle("%$query%", limit)
	}.let {
		if (settings.isNsfwContentDisabled) it.filterNot { x -> x.manga.isNsfw } else it
	}.map {
		it.toManga()
	}.sortedBy { x ->
		x.title.levenshteinDistance(query)
	}

	// Global-only queries keep the other suggestion and source-specific consumers unchanged.
	// Filter physical Local ownership and current source policy before producing display text.
	suspend fun getGlobalMangaSuggestion(query: String, limit: Int, hideNsfw: Boolean): List<Manga> {
		val dao = db.getMangaDao()
		val rows = if (query.isEmpty()) dao.findGlobalSuggestionTop(hideNsfw, limit)
		else dao.findGlobalSuggestionTitles("%$query%", query, "$query%", hideNsfw, limit)
		val eligible = filterNormalSuggestionManga(rows.map { it.toManga() }, hideNsfw)
		// Preserve recommendation relevance for empty input; prefer exact matches before edit distance.
		return if (query.isEmpty()) eligible else eligible.sortedWith(
			compareBy<Manga>({ !it.title.equals(query, ignoreCase = true) }, { it.title.levenshteinDistance(query) }),
		)
	}

	internal suspend fun filterNormalSuggestionManga(items: List<Manga>, hideNsfw: Boolean): List<Manga> =
		withContext(Dispatchers.IO) {
			val candidates = items.filter { it.source == LocalMangaSource }.mapNotNull { manga ->
				runCatching { LocalManga(manga) }.getOrNull()?.takeIf { it.file.exists() && it.file.canRead() }
			}
			// Authorize the actual item and path, not another object that shares its id.
			val allowed = localRepository.get().revalidateNormalSearchTargets(candidates)
			items.filter { manga ->
				(!hideNsfw || !manga.isNsfw()) &&
					(manga.source != LocalMangaSource || allowed.any { it.manga === manga })
			}
		}

	suspend fun getGlobalHintSuggestion(query: String, limit: Int, hideNsfw: Boolean): List<String> {
		if (query.isEmpty()) return emptyList()
		return filterGlobalOwners(db.getMangaDao().findGlobalSuggestionHints("$query%", hideNsfw),
			hideNsfw, { it.ownerId }, { it.ownerSource })
			.map { it.value }.distinct().shuffled().take(limit)
	}

	suspend fun getGlobalAuthorsSuggestion(query: String, limit: Int, hideNsfw: Boolean): List<String> {
		if (query.isEmpty()) return emptyList()
		return filterGlobalOwners(db.getMangaDao().findGlobalSuggestionAuthors("$query%", hideNsfw),
			hideNsfw, { it.ownerId }, { it.ownerSource })
			.groupingBy { it.value }.eachCount().entries.sortedByDescending { it.value }
			.take(limit).map { it.key }
	}

	suspend fun getGlobalTagsSuggestion(query: String, limit: Int, hideNsfw: Boolean): List<MangaTag> =
		filterGlobalOwners(db.getMangaDao().findGlobalSuggestionTags("%$query%", hideNsfw),
			hideNsfw, { it.ownerId }, { it.ownerSource })
			.filter { !hideNsfw || !resolveMangaSource(it.tag.source).isNsfw() }
			.groupBy { it.tag.title }.values.sortedByDescending { it.size }
			.take(limit).map { it.first().tag.toMangaTag() }

	private suspend fun <T> filterGlobalOwners(
		items: List<T>,
		hideNsfw: Boolean,
		id: (T) -> Long,
		source: (T) -> String,
	): List<T> {
		val allowed = visibleLocalIds(items.filter { source(it) == LocalMangaSource.name }.map(id))
		val blockedSources = if (hideNsfw) items.map(source).distinct()
			.filter { resolveMangaSource(it).isNsfw() }.toHashSet() else emptySet()
		return items.filter {
			source(it) !in blockedSources && (source(it) != LocalMangaSource.name || id(it) in allowed)
		}
	}

	private suspend fun visibleLocalIds(ids: Collection<Long>): Set<Long> {
		if (ids.isEmpty()) return emptySet()
		// Resolve only the candidate IDs, without starting a storage scan.
		val candidates = ids.distinct().chunked(500).flatMap { batch ->
			val paths = db.getLocalMangaIndexDao().findEntries(batch).associateBy { it.mangaId }
			db.getMangaDao().findByIds(batch).mapNotNull { row ->
				val path = paths[row.manga.id] ?: return@mapNotNull null
				val manga = row.toManga()
				val file = File(path.path)
				// A replacement index path is not authority for an older physical URL.
				if (!file.exists() || !file.canRead() ||
					!runCatching { manga.url.toUri().toFile().canonicalFile == file.canonicalFile }.getOrDefault(false)) {
					return@mapNotNull null
				}
				LocalManga(manga, file)
			}
		}
		return localRepository.get().revalidateNormalSearchTargets(candidates).mapTo(HashSet()) { it.manga.id }
	}

	suspend fun getQuerySuggestion(
		query: String,
		limit: Int,
	): List<String> = withContext(Dispatchers.IO) {
		context.contentResolver.query(
			MangaSuggestionsProvider.QUERY_URI,
			arrayOf(SearchManager.SUGGEST_COLUMN_QUERY),
			"${SearchManager.SUGGEST_COLUMN_QUERY} LIKE ?",
			arrayOf("%$query%"),
			"date DESC",
		)?.use { cursor ->
			val count = minOf(cursor.count, limit)
			if (count == 0) {
				return@withContext emptyList()
			}
			val result = ArrayList<String>(count)
			if (cursor.moveToFirst()) {
				val index = cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_QUERY)
				do {
					result += cursor.getString(index)
				} while (currentCoroutineContext().isActive && cursor.moveToNext())
			}
			result
		}.orEmpty()
	}

	suspend fun getQueryHintSuggestion(
		query: String,
		limit: Int,
	): List<String> {
		if (query.isEmpty()) {
			return emptyList()
		}
		val titles = db.getSuggestionDao().getTitles("$query%")
		if (titles.isEmpty()) {
			return emptyList()
		}
		return titles.shuffled().take(limit)
	}

	suspend fun getAuthorsSuggestion(
		query: String,
		limit: Int,
	): List<String> {
		if (query.isEmpty()) {
			return emptyList()
		}
		return db.getMangaDao().findAuthors("$query%", limit)
	}

	suspend fun getTagsSuggestion(query: String, limit: Int, source: MangaSource?): List<MangaTag> {
		return when {
			query.isNotEmpty() && source != null -> db.getTagsDao()
				.findTags(source.name, "%$query%", limit)

			query.isNotEmpty() -> db.getTagsDao().findTags("%$query%", limit)
			source != null -> db.getTagsDao().findPopularTags(source.name, limit)
			else -> db.getTagsDao().findPopularTags(limit)
		}.toMangaTagsList()
	}

	suspend fun getTagsSuggestion(tags: Set<MangaTag>): List<MangaTag> {
		val ids = tags.mapToSet { it.toEntity().id }
		return if (ids.size == 1) {
			db.getTagsDao().findRelatedTags(ids.first())
		} else {
			db.getTagsDao().findRelatedTags(ids)
		}.mapNotNull { x ->
			if (x.id in ids) null else x.toMangaTag()
		}
	}

	suspend fun getRareTags(source: MangaSource, limit: Int): List<MangaTag> {
		return db.getTagsDao().findRareTags(source.name, limit).toMangaTagsList()
	}

	suspend fun getTopTags(source: MangaSource, limit: Int): List<MangaTag> {
		return db.getTagsDao().findPopularTags(source.name, limit).toMangaTagsList()
	}

	suspend fun getSourcesSuggestion(limit: Int): List<MangaSource> = sourcesRepository.getTopSources(limit)

	fun getSourcesSuggestion(query: String, @Suppress("UNUSED_PARAMETER") limit: Int): List<MangaSource> {
		if (query.length < 3) {
			return emptyList()
		}
		val q = query.trim()
		if (q.isEmpty()) return emptyList()
		return sourcesRepository.getEnabledSources()
			.filter { source ->
				source.name.contains(q, ignoreCase = true) ||
					source.getTitle(context).contains(q, ignoreCase = true)
			}
			.take(limit)
	}

	fun saveSearchQuery(query: String) {
		recentSuggestions.saveRecentQuery(query, null)
	}

	suspend fun clearSearchHistory(): Unit = withContext(Dispatchers.IO) {
		recentSuggestions.clearHistory()
	}

	suspend fun deleteSearchQuery(query: String) = withContext(Dispatchers.IO) {
		context.contentResolver.delete(
			MangaSuggestionsProvider.URI,
			"display1 = ?",
			arrayOf(query),
		)
	}

	suspend fun getSearchHistoryCount(): Int = withContext(Dispatchers.IO) {
		context.contentResolver.query(
			MangaSuggestionsProvider.QUERY_URI,
			arrayOf(SearchManager.SUGGEST_COLUMN_QUERY),
			null,
			arrayOfNulls(1),
			null,
		)?.use { cursor -> cursor.count } ?: 0
	}

    suspend fun getAuthors(source: MangaSource, limit: Int): List<String> {
        return db.getMangaDao().findAuthorsBySource(source.name, limit)
    }
}
