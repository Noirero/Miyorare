package org.koitharu.kotatsu.download.ui.list

import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.local.data.ExhentaiDownloadedCopy
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.parsers.model.Manga
import java.io.File
import java.util.UUID
import javax.inject.Inject

class DownloadSizeResolver @Inject constructor(
	private val database: MangaDatabase,
	private val localMangaRepository: LocalMangaRepository,
) {

	internal suspend fun findSizeArtifact(
		workId: UUID,
		manga: Manga,
		task: DownloadTask?,
		committedPath: String?,
		favouriteSpace: FavouriteSpace,
	): File? {
		// Missing legacy destination is not evidence that today's configured root was used.
		val root = task?.destination ?: return null
		if (task.mangaId != manga.id || task.favouriteSpace != favouriteSpace) return null
		val official = ExhentaiDownloadedCopy.isOfficial(manga)
		if (official && (task.downloadSeparateCopy || committedPath != null)) {
			val file = downloadSizeArtifactInRoot(root, committedPath?.let(::File)) ?: return null
			val match = localMangaRepository.findExhentaiAtPath(
				manga, file, withDetails = false, space = task.favouriteSpace, request = workId,
			)
			return file.takeIf { it.isFile && match?.verified == true && match.local.file.canonicalFile == it }
		}
		val dao = database.getFavouriteDownloadIndexDao()
		val entry = dao.findEntry(task.favouriteSpace.dbValue, manga.id) ?: return null
		val file = downloadSizeArtifactInRoot(root, File(entry.path)) ?: return null
		if (dao.findEntriesByPaths(listOf(entry.path, file.path).distinct()).any {
				it.mangaId != manga.id || it.space != task.favouriteSpace.dbValue
			}
		) return null
		if (!official) return file
		val match = localMangaRepository.findExhentaiAtPath(
			manga, file, withDetails = false, space = task.favouriteSpace,
		)
		return file.takeIf { match?.verified == true && match.local.file.canonicalFile == it }
	}

	/**
	 * Fallback for when the strict task-based resolution above cannot run (the task record
	 * is gone, e.g. legacy work or work already cleaned up). The size may only come from
	 * this manga's own indexed copy in the same favourite space: the favourite-download
	 * index entry must exist for exactly this (space, manga), its path must not be claimed
	 * by any other manga or space, and the local copy found on disk must be that very
	 * folder. Official Exhentai copies are excluded — they require the verified path above.
	 */
	internal suspend fun findFallbackSizeArtifact(
		manga: Manga,
		favouriteSpace: FavouriteSpace,
	): File? {
		if (ExhentaiDownloadedCopy.isOfficial(manga)) return null
		val dao = database.getFavouriteDownloadIndexDao()
		val entry = dao.findEntry(favouriteSpace.dbValue, manga.id) ?: return null
		if (dao.findEntriesByPaths(listOf(entry.path)).any {
				it.mangaId != manga.id || it.space != favouriteSpace.dbValue
			}
		) return null
		val local = localMangaRepository.findSavedManga(manga, withDetails = false) ?: return null
		if (local.manga.id != manga.id) return null
		val file = File(entry.path)
		return file.takeIf { local.file.canonicalFile == file.canonicalFile }
	}

	/**
	 * Presence of the recorded container, for the "folder moved or missing" state.
	 * Absence is only claimed when the ownership row exists, its path lies inside the
	 * task destination, that destination is readable, and the file is gone. Anything
	 * else (no row, unreadable/unmounted storage, path outside the destination) is
	 * UNKNOWN — unavailable storage is never evidence of deletion.
	 */
	internal suspend fun filePresence(
		manga: Manga,
		task: DownloadTask?,
		favouriteSpace: FavouriteSpace,
	): DownloadFilePresence {
		val root = task?.destination ?: return DownloadFilePresence.UNKNOWN
		if (task.mangaId != manga.id || task.favouriteSpace != favouriteSpace) {
			return DownloadFilePresence.UNKNOWN
		}
		val entry = database.getFavouriteDownloadIndexDao()
			.findEntry(favouriteSpace.dbValue, manga.id) ?: return DownloadFilePresence.UNKNOWN
		val file = File(entry.path)
		if (file.exists()) return DownloadFilePresence.PRESENT
		if (!root.isDirectory || !root.canRead()) return DownloadFilePresence.UNKNOWN
		val downloads = File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME).canonicalFile.path
		val path = file.canonicalFile.path
		if (!path.startsWith(downloads + File.separator)) return DownloadFilePresence.UNKNOWN
		return DownloadFilePresence.MISSING_OR_MOVED
	}
}
