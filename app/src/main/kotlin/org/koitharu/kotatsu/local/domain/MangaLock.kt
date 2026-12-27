package org.koitharu.kotatsu.local.domain

import org.koitharu.kotatsu.core.util.MultiMutex
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MangaLock @Inject constructor() : MultiMutex<Long>() {
	suspend inline fun <R> withLock(manga: Manga, block: () -> R): R = withLock(manga.id, block)

	// File operations can cover several owner/alias ids. All callers take them in the same order.
	internal suspend fun withIds(ids: Collection<Long>, block: suspend () -> Unit) {
		val held = ArrayList<Long>()
		try {
			for (id in ids.distinct().sorted()) {
				lock(id)
				held.add(id)
			}
			block()
		} finally {
			for (id in held.asReversed()) unlock(id)
		}
	}
}
