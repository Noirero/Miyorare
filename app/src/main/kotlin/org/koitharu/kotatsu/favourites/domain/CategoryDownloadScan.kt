package org.koitharu.kotatsu.favourites.domain

import android.util.AtomicFile
import androidx.room.withTransaction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toMangaChapters
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.ExhentaiPresenceEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.categoryPresence
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.LegacyChapterDownloadCompat
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.data.output.MaintenanceDirectoryIndex
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import org.koitharu.kotatsu.sources.compat.EhentaiComicInfo
import org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** A single serial scan. Presence grants neither a read path nor ownership. */
internal class CategoryDownloadScan(
	private val db: MangaDatabase,
	private val destinations: DownloadDestinationStore,
	private val space: FavouriteSpace,
	private val root: File,
	cacheDir: File,
	mode: DownloadScanMode,
) {
	private val other = if (space == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
	private val otherRoot = destinations.effectiveRoot(other)
	private val boundary = destinations.physicalBoundary(space, forDownloads = true)
	private val index = MaintenanceDirectoryIndex(File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME), ::visible)
	private val dao = db.getExhentaiPresenceDao()
	private val rootPath = root.absoluteFile.normalize().path
	private val checks = if (mode == DownloadScanMode.BALANCED) ChapterChecks(
		AtomicFile(File(cacheDir, "chapter_checks_${space.dbValue}")),
	) else null
	private var previous: Map<Long, List<ExhentaiPresenceEntity>>? = null
	var unverifiedFiles = 0
		private set

	private fun current() = destinations.effectiveRoot(space) == root && destinations.effectiveRoot(other) == otherRoot
	private fun visible(file: File) = file.toPath().normalize().startsWith(root.toPath().normalize()) &&
		boundary?.allowsTarget(file, owned = true) == true

	suspend fun scan(manga: Manga, authorized: () -> Boolean, eligible: suspend () -> Boolean): RefreshResult {
		if (manga.isLocal || !authorized()) return RefreshResult.SKIPPED
		if (!current() || boundary == null || !root.isDirectory || !root.canRead()) return RefreshResult.FAILED
		val old = (previous ?: dao.findForSpace(space.categoryPresence).groupBy { it.mangaId }.also { previous = it })
			.get(manga.id).orEmpty()
		val files = linkedSetOf<File>()
		for (container in LocalMangaOutput.presenceCandidates(root, manga, index)) {
			currentCoroutineContext().ensureActive()
			if (!visible(container) || !container.canRead()) throw IOException()
			val entries = if (container.isDirectory) container.listFiles() ?: throw IOException() else arrayOf(container)
			for (file in entries) {
				if (file.isHidden || file.extension.lowercase() !in formats || !visible(file)) continue
				if (file.isFile) {
					if (!file.canRead()) throw IOException()
					files.add(file)
				}
			}
		}
		val records = files.map { ExhentaiPresenceEntity(space.categoryPresence, manga.id, rootPath, it.absoluteFile.normalize().path) }
		var failures = 0
		if (checks != null) {
			var remote = manga.takeUnless { it.chapters.isNullOrEmpty() }
			for (file in files) {
				currentCoroutineContext().ensureActive()
				if (!authorized() || !current()) return RefreshResult.SKIPPED
				val matched = checks.verify(manga, file) {
					val title = remote ?: manga.copy(chapters = db.getChaptersDao().findAll(manga.id).toMangaChapters())
						.also { remote = it }
					verifyChapter(title, file)
				}
				if (!matched) failures++
			}
		}
		currentCoroutineContext().ensureActive()
		if (!authorized() || !current()) return RefreshResult.SKIPPED
		val result = if (old.toSet() == records.toSet()) RefreshResult.CHECKED else db.withTransaction {
			if (!eligible() || !authorized() || !current()) return@withTransaction RefreshResult.SKIPPED
			if (!dao.isCurrent(manga.id, manga.source.name, manga.title)) return@withTransaction RefreshResult.SKIPPED
			if (!root.canRead() || files.any { !visible(it) || !it.isFile || !it.canRead() }) throw IOException()
			dao.clearTitle(space.categoryPresence, manga.id)
			if (records.isNotEmpty()) dao.insertAll(records)
			currentCoroutineContext().ensureActive()
			if (!authorized() || !current()) throw IOException()
			RefreshResult.UPDATED
		}
		if (result != RefreshResult.SKIPPED) {
			unverifiedFiles += failures
			val remaining = records.mapTo(hashSetOf()) { it.path }
			for (record in old) if (record.path !in remaining) checks?.forget(manga, record.path)
		}
		return result
	}

	fun finish() = checks?.save()

	/** Only inspect this changed archive. A failed check is advisory, never deletion evidence. */
	private fun verifyChapter(manga: Manga, file: File): Boolean = runCatchingCancellable {
		val chapters = manga.chapters.orEmpty()
		if (chapters.isEmpty() || file.extension.equals("pdf", true)) return@runCatchingCancellable false
		val gallery = EhentaiSourceFamily.supportsTitleMatchedDownloads(manga.source.name)
		if (gallery) {
			val proof = ExhentaiChapterOwnership.inspectDestination(file)
			if (proof is ExhentaiChapterOwnership.Evidence.Owned) {
				return@runCatchingCancellable proof.galleryId == EhentaiSourceFamily.galleryId(manga.publicUrl, manga.url)
			}
			if (proof is ExhentaiChapterOwnership.Evidence.Unusable) return@runCatchingCancellable false
			val comic = EhentaiComicInfo.inspect(file, ::visible)
			if (comic is EhentaiComicInfo.Evidence.Gallery) {
				return@runCatchingCancellable comic.id == EhentaiSourceFamily.galleryId(manga.publicUrl, manga.url)
			}
		}
		ZipFile(file).use { archive ->
			val name = LocalMangaOutput.ENTRY_NAME_INDEX
			val embedded = archive.getEntry(name)
			val sidecar = File(file.parentFile, name)
			val text = when {
				embedded != null && embedded.size in 1..MAX_INDEX_BYTES ->
					archive.getInputStream(embedded).bufferedReader().use { it.readText() }
				embedded == null && visible(sidecar) && sidecar.isFile && sidecar.length() in 1..MAX_INDEX_BYTES ->
					sidecar.readText()
				!gallery && embedded == null && !sidecar.exists() && file.extension.equals("cbz", true) -> {
					// Directory downloads may contain only chapter archives. Reject ambiguous names.
					val artifact = chapters.first().copy(url = android.net.Uri.fromFile(file).toString())
					return@use archive.entries().asSequence().any { !it.isDirectory && it.size > 0 } &&
						chapters.singleOrNull { LegacyChapterDownloadCompat.artifactMatchScore(artifact, it) > 0 } != null
				}
				else -> return@use false
			}
			val metadata = MangaIndex(text)
			val info = metadata.getMangaInfo() ?: return@use false
			info.id == manga.id && info.source.name == manga.source.name && chapters.any { chapter ->
				val mapped = metadata.getChapterFileName(chapter.id)
				if (embedded == null) mapped == file.name
				else info.chapters.orEmpty().any { it.id == chapter.id } && (mapped == null || archive.getEntry(mapped) != null)
			}
		}
	}.getOrDefault(false)

	private companion object {
		const val MAX_INDEX_BYTES = 4L * 1024 * 1024
		val formats = setOf("cbz", "zip", "epub", "pdf")
	}
}

/** Device-only per-space cache. No titles or paths in keys; cache loss just causes rechecks. */
internal class ChapterChecks(private val storage: AtomicFile) {
	private val entries = runCatching { JSONObject(storage.readFully().decodeToString()) }.getOrElse { JSONObject() }
	private var dirty = false

	private fun key(manga: Manga, path: String) =
		"${manga.id}\u0000${manga.source.name}\u0000$path".encodeUtf8().sha256().hex()

	fun forget(manga: Manga, path: String) {
		if (entries.remove(key(manga, path)) != null) dirty = true
	}

	suspend fun verify(manga: Manga, file: File, check: suspend () -> Boolean): Boolean {
		val key = key(manga, file.absoluteFile.normalize().path)
		val stamp = file.lastModified()
		val cached = entries.optLong(key, 0L)
		if (!DownloadScanMode.BALANCED.needsChapterCheck(stamp, cached)) return cached > 0
		val verified = check()
		if (stamp > 0 && stamp == file.lastModified()) {
			entries.put(key, if (verified) stamp else -stamp)
			dirty = true
		}
		return verified
	}

	fun save() {
		if (!dirty) return
		val stream = storage.startWrite()
		try {
			stream.write(entries.toString().encodeToByteArray())
			storage.finishWrite(stream)
		} catch (e: IOException) {
			storage.failWrite(stream)
			throw e
		}
	}
}
