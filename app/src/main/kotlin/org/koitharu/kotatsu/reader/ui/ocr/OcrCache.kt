package org.koitharu.kotatsu.reader.ui.ocr

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationResultCache
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSemanticCache
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSemanticKey
import java.io.File

// Reader-owned and main-thread confined. No filesystem, preferences or saved-state backend.
internal class PrivateOcrCache(private val valid: () -> Boolean) : NovelTranslationResultCache {
	private val pages = linkedMapOf<NovelTranslationSemanticKey, String>()
	private var closed = false
	val size get() = pages.size

	fun isOpen(): Boolean {
		if (!closed && !valid()) close()
		return !closed
	}

	override suspend fun read(key: NovelTranslationSemanticKey) = if (isOpen()) pages[key] else null

	override suspend fun write(key: NovelTranslationSemanticKey, translatedText: String): Boolean {
		if (!isOpen()) return false
		pages[key] = translatedText
		if (pages.size > 8) pages.remove(pages.keys.first())
		return true
	}

	fun clear() = pages.clear()

	fun close() {
		closed = true
		clear()
	}

	suspend fun watch(access: PrivateFavouritesSession.Access) {
		try {
			access.awaitRevocation()
		} finally {
			close()
		}
	}
}

internal fun normalOcrCache(noBackup: File) =
	NovelTranslationSemanticCache(File(noBackup, "ocr-normal"), maxEntries = 64, maxBytes = 2L * 1024 * 1024)

// Earlier drafts wrote Private results here. Never read or migrate those payloads.
internal suspend fun removeOldPrivateResults(noBackup: File) = withContext(Dispatchers.IO) {
	val old = File(noBackup, "ocr-private")
	old.listFiles()?.forEach { entry ->
		if (entry.isFile && (entry.name.endsWith(".translation") || entry.name.endsWith(".partial"))) {
			entry.delete()
		}
	}
}
