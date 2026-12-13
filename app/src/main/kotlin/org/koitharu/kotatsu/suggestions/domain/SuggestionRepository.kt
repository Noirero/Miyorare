package org.koitharu.kotatsu.suggestions.domain

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntities
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaTagsList
import org.koitharu.kotatsu.core.model.toMangaSources
import org.koitharu.kotatsu.core.util.ext.mapItems
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.suggestions.data.SuggestionEntity
import org.koitharu.kotatsu.suggestions.data.SuggestionWithManga
import javax.inject.Inject

class SuggestionRepository @Inject constructor(
	private val db: MangaDatabase,
) {

	fun observeAll(): Flow<List<Manga>> {
		return db.getSuggestionDao().observeAll().mapItems {
			it.toManga()
		}
	}

	fun observeAll(limit: Int, filterOptions: Set<ListFilterOption>): Flow<List<Manga>> {
		return db.getSuggestionDao().observeAll(limit, filterOptions).mapItems {
			it.toManga()
		}
	}

	/**
	 * Emits a fresh random subset whenever the stored suggestions change. Re-shuffles only when
	 * membership changes, not on unrelated row updates.
	 */
	fun observeRandomList(limit: Int): Flow<List<Manga>> {
		return observeAll()
			.distinctUntilChangedBy { list -> list.mapTo(HashSet(list.size)) { it.id } }
			.map { it.shuffled().take(limit) }
	}

	/** Visibility changes invalidate old frames before a fresh transactional read. */
	internal fun observeDiscovery(filterOptions: Set<ListFilterOption>): Flow<SuggestionCandidates?> =
		PrivateFavouritesIsolation.searchRevision.flatMapLatest { revision ->
			if (revision.mutations != 0) {
				flowOf(null)
			} else {
				db.getSuggestionDao().observeDiscovery(filterOptions).map { rows ->
					SuggestionCandidates(
						revision,
						rows.map { SuggestionCandidate(it.manga.toManga(emptySet(), null), it.inNormalLibrary) },
					).takeIf { it.isCurrent }
				}.onStart { emit(null) }
			}
		}

	internal suspend fun removeExcluded(excluded: (Manga) -> Boolean) {
		db.withTransaction {
			val dao = db.getSuggestionDao()
			val ids = dao.getTopManga(Int.MAX_VALUE).map { it.toManga() }.filter(excluded).map { it.id }
			for (batch in ids.chunked(500)) dao.deleteExcluded(batch)
		}
	}

	suspend fun clear() {
		db.getSuggestionDao().deleteAll()
	}

	suspend fun getTopTags(limit: Int): List<MangaTag> {
		return db.getSuggestionDao().getTopTags(limit)
			.toMangaTagsList()
	}

	suspend fun getTopSources(limit: Int): List<MangaSource> {
		return db.getSuggestionDao().getTopSources(limit)
			.toMangaSources()
	}

	suspend fun replace(suggestions: Iterable<MangaSuggestion>) {
		db.withTransaction {
			db.getSuggestionDao().deleteAll()
			suggestions.forEach { (manga, relevance) ->
				val tags = manga.tags.toEntities()
				db.getTagsDao().upsert(tags)
				db.getMangaDao().upsert(manga.toEntity(), tags)
				db.getSuggestionDao().upsert(
					SuggestionEntity(
						mangaId = manga.id,
						relevance = relevance,
						createdAt = System.currentTimeMillis(),
					),
				)
			}
		}
	}

	private fun SuggestionWithManga.toManga() = manga.toManga(emptySet(), null)
}
