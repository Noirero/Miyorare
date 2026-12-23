package org.koitharu.kotatsu.local.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.parsers.model.Manga

abstract class LocalObserveMapper<E : Any, R : Any>(
	private val localMangaIndex: LocalMangaIndex,
) {

	protected fun Flow<Collection<E>>.mapToLocal() = onStart {
		localMangaIndex.requestRebuildIfRequired()
	}.mapLatest {
		it.mapToLocal()
	}

	private suspend fun Collection<E>.mapToLocal(): List<R> {
		val rows = map { it to toManga(it) }
		val allowed = localMangaIndex.normalSearchSavedIds(rows.map { it.second.id })
		// A global lookup may resolve a different copy than the one that authorized this row.
		return rows.mapNotNull { (item, manga) -> if (manga.id in allowed) toResult(item, manga) else null }
	}

	protected abstract fun toManga(e: E): Manga

	protected abstract fun toResult(e: E, manga: Manga): R
}
