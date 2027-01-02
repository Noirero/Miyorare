package org.koitharu.kotatsu.local.files

import android.net.Uri
import androidx.room.withTransaction
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.index.FileReference
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.input.LocalPdfCache
import org.koitharu.kotatsu.local.library.LocalBook
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal data class MoveBook(val file: File, val url: String, val chapters: List<MoveChapter>) {
	val id get() = file.path.longHashCode()

	fun toJson() = JSONObject().put("file", file.path).put("url", url).put("chapters",
		JSONArray(chapters.map { JSONArray().put(it.id).put(it.url).put(it.key) }))

	companion object {
		fun read(json: JSONObject): MoveBook {
			val rows = json.getJSONArray("chapters")
			return MoveBook(File(json.getString("file")), json.getString("url"), List(rows.length()) {
				val row = rows.getJSONArray(it)
				MoveChapter(row.getLong(0), row.getString(1), row.getString(2))
			})
		}
	}
}

private fun File.keyWithin(root: File, section: String?): String {
	check(startsWith(root) && normalize() == this)
	return relativeTo(root).path + '\u0000' + section.orEmpty()
}

private fun String.localFile(): File? {
	val uri = Uri.parse(this)
	if (uri.scheme !in setOf("file", "file+zip") || !uri.authority.isNullOrEmpty()) return null
	return uri.path?.let(::File)
}

private suspend fun describeBook(file: File, books: List<LocalBook>): MoveBook? {
	val id = file.path.longHashCode()
	val matches = books.filter { it.id == id }
	if (matches.isNotEmpty()) {
		val book = matches.singleOrNull() ?: return null
		if (book.node.uri.localFile() != file) return null
		if (book.node.modified != file.lastModified() || book.node.directory != file.isDirectory ||
			(!book.node.directory && book.node.size != file.length())) return null
		return MoveBook(file, book.toManga(false).url, book.chapters.map {
			val chapter = it.node.uri.localFile() ?: return null
			if (it.node.modified != chapter.lastModified() || (!it.node.directory && it.node.size != chapter.length())) return null
			MoveChapter(it.id, it.url, chapter.keyWithin(file, it.epubSection))
		})
	}
	val manga = LocalPdfCache.withoutCoverRendering {
		LocalMangaParser.getOrNull(file)?.getManga(withDetails = true)?.manga
	} ?: return null
	if (manga.id != id || manga.url.localFile() != file) return null
	return MoveBook(file, manga.url, manga.chapters.orEmpty().map {
		val path = it.url.localFile() ?: return null
		MoveChapter(it.id, it.url, path.keyWithin(file, Uri.parse(it.url).fragment))
	})
}

private suspend fun MangaDatabase.matches(book: MoveBook): Boolean {
	val row = getMangaDao().find(book.id)?.manga ?: return false
	return row.source == LocalMangaSource.name && row.url == book.url &&
		row.preservedToMangaId == null && !row.simpleMigrationPreserved
}

private suspend fun MangaDatabase.normalOnly(id: Long): Boolean {
	val privateSpace = FavouriteSpace.PRIVATE.dbValue
	return getPrivateFavouritesDao().findAllRaw(id).isEmpty() &&
		getFavouriteDownloadIndexDao().findEntry(privateSpace, id) == null &&
		getChapterProgressDao().findAll(listOf(id), privateSpace).isEmpty() &&
		!getHistoryDao().hasNonNormalCursor(id)
}

/** Capture the old routes before rename. Copies, overwrites and restorations cannot prove a new identity. */
internal suspend fun MangaDatabase.captureBooks(
	change: Change, refs: List<FileReference>, books: List<LocalBook>, access: FileAccess,
): List<MoveBook> {
	val source = change.source ?: return emptyList()
	val target = change.target ?: return emptyList()
	if (!Files.notExists(target.toPath(), NOFOLLOW_LINKS)) return emptyList()
	val candidates = books.mapNotNullTo(LinkedHashSet()) { it.node.uri.localFile()?.takeIf { path -> path.under(source) } }
	for (ref in refs) if (ref.kind == FileReference.Kind.LOCAL && ref.id == ref.path.longHashCode()) {
		candidates.add(File(ref.path))
	}
	return candidates.mapNotNull { file ->
		if (!file.startsWith(source) || !access.allows(file)) return@mapNotNull null
		val next = file.relocated(source, target) ?: return@mapNotNull null
		val id = file.path.longHashCode()
		val nextId = next.path.longHashCode()
		if (getHistoryDao().find(id, FavouriteSpace.NORMAL.dbValue) == null && getFavouritesDao().findAllRaw(id).isEmpty() &&
			getChapterProgressDao().findAll(listOf(id), FavouriteSpace.NORMAL.dbValue).isEmpty() &&
			getReadingNotesDao().activeForTitle(id, FavouriteSpace.NORMAL.dbValue).isEmpty() &&
			getChapterPersonalDao().findAll(listOf(id)).isEmpty() && getBookmarksDao().findAll(id, FavouriteSpace.NORMAL.dbValue).isEmpty()) return@mapNotNull null
		if (!access.allows(next) || id == nextId || access.isPrivate(id) || access.isPrivate(nextId) ||
			!normalOnly(id) || !normalOnly(nextId) ||
			getMangaDao().find(nextId) != null || getLocalMangaIndexDao().findPath(nextId) != null) return@mapNotNull null
		val old = runCatchingCancellable { describeBook(file, books) }.getOrNull() ?: return@mapNotNull null
		old.takeIf { matches(it) }
	}
}

/** Both sides must still describe exactly the same tree. Never match by name, order or chapter count alone. */
internal suspend fun MangaDatabase.migrateBooks(record: FileRecord, books: List<LocalBook>, access: FileAccess) {
	if (record.books.isEmpty()) return
	val source = record.change.source ?: return
	val target = record.change.target ?: return
	if (!Files.notExists(source.toPath(), NOFOLLOW_LINKS) || !access.allows(target)) return
	if (treeProof(target) { check(access.allows(it)) } != record.proof) return
	val pairs = record.books.mapNotNull { old ->
		if (!old.file.startsWith(source) || !access.allows(old.file) || access.isPrivate(old.id)) return@mapNotNull null
		val file = old.file.relocated(source, target) ?: return@mapNotNull null
		if (!access.allows(file) || access.isPrivate(file.path.longHashCode())) return@mapNotNull null
		val next = runCatchingCancellable { describeBook(file, books) }.getOrNull() ?: return@mapNotNull null
		if (old.id == next.id || (file.isFile && !old.file.extension.equals(file.extension, true))) return@mapNotNull null
		old to next
	}
	if (pairs.isEmpty() || pairs.flatMap { listOf(it.first.id, it.second.id) }.distinct().size != pairs.size * 2) return
	PrivateFavouritesIsolation.withConditionalSearchVisibilityMutation { begin ->
		withTransaction {
			access.checkStorage()
			for ((old, next) in pairs) {
				if (!Files.notExists(source.toPath(), NOFOLLOW_LINKS) || !next.file.exists() ||
					next.file.canonicalFile != next.file) continue
				if (!matches(old) || !matches(next) || !normalOnly(old.id) || !normalOnly(next.id)) continue
				if (getFavouriteDownloadIndexDao().findEntriesByPaths(listOf(old.file.path, next.file.path))
						.any { it.space != FavouriteSpace.NORMAL.dbValue }) continue
				moveReadingState(old, next, begin)
			}
		}
	}
}

private suspend fun MangaDatabase.moveReadingState(old: MoveBook, next: MoveBook, begin: () -> Unit) {
	val from = old.id
	val to = next.id
	val chapters = matchChapters(old.chapters, next.chapters) ?: return
	val urls = old.chapters.associate { it.url to chapters.getValue(it.id).url }
	val history = getHistoryDao().find(from, FavouriteSpace.NORMAL.dbValue)
	val favourites = getFavouritesDao().findAllRaw(from)
	val bookmarks = getBookmarksDao().findAll(from, FavouriteSpace.NORMAL.dbValue)
	val personal = getChapterPersonalDao().findAll(listOf(from))
	val progress = getChapterProgressDao().findAll(listOf(from), FavouriteSpace.NORMAL.dbValue)
	val noteDao = getReadingNotesDao()
	val normal = FavouriteSpace.NORMAL.dbValue
	val notes = noteDao.activeForTitle(from, normal)
	val mappedNotes = notes.map { note ->
		val url = if (note.source.isEmpty()) "" else {
			if (note.source != LocalMangaSource.name) return
			urls[note.url] ?: return
		}
		note.copy(mangaId = to, url = url)
	}
	if (mappedNotes.any { noteDao.find(to, it.source, it.url, normal) != null }) return
	if (history == null && favourites.isEmpty() && bookmarks.isEmpty() && personal.isEmpty() && progress.isEmpty() && notes.isEmpty()) return
	if (getHistoryDao().hasAnyCursor(to) || getFavouritesDao().findAllRaw(to).isNotEmpty() ||
		getBookmarksDao().findAll(to, FavouriteSpace.NORMAL.dbValue).isNotEmpty() || getChapterPersonalDao().findAll(listOf(to)).isNotEmpty() ||
		getChapterProgressDao().findAll(listOf(to), FavouriteSpace.NORMAL.dbValue).isNotEmpty()) return
	if (history != null && history.chapterId !in chapters || bookmarks.any { it.chapterId !in chapters } ||
		personal.any { it.source != LocalMangaSource.name || it.url !in urls } ||
		progress.any { it.source != LocalMangaSource.name || it.url !in urls }) return

	begin()
	for ((source, target) in notes.zip(mappedNotes)) {
		noteDao.restore(target.copy(updatedAt = maxOf(System.currentTimeMillis(), target.updatedAt)))
		noteDao.edit(from, source.source, source.url, normal, null)
	}
	if (history != null) {
		getHistoryDao().insert(history.copy(mangaId = to, chapterId = chapters.getValue(history.chapterId).id))
		getHistoryDao().delete(from, FavouriteSpace.NORMAL.dbValue)
	}
	if (favourites.isNotEmpty()) {
		getFavouritesDao().insert(favourites.map { it.copy(mangaId = to) })
		getFavouritesDao().delete(from)
	}
	for (row in bookmarks) {
		getBookmarksDao().insertNew(row.copy(mangaId = to, chapterId = chapters.getValue(row.chapterId).id))
		getBookmarksDao().remove(row)
	}
	for (row in personal) {
		getChapterPersonalDao().upsert(row.copy(mangaId = to, url = urls.getValue(row.url)))
		getChapterPersonalDao().delete(from, row.source, row.url)
	}
	for (row in progress) {
		getChapterProgressDao().upsert(row.copy(mangaId = to, url = urls.getValue(row.url)))
		getChapterProgressDao().delete(from, row.source, row.url, row.space)
	}
}
