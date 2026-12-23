package org.koitharu.kotatsu.download.ui.list

import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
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
	private val destinations: DownloadDestinationStore,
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
		if (!official) return file.takeIf { localMangaRepository.acceptsDownload(manga, favouriteSpace, it) }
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
		val file = File(entry.path)
		if (!localMangaRepository.acceptsDownload(manga, favouriteSpace, file)) return null
		val local = localMangaRepository.findSavedMangaAtPath(manga, file, withDetails = false, rememberIdentity = false) ?: return null
		if (local.manga.id != manga.id) return null
		return file.takeIf { local.file.canonicalFile == file.canonicalFile }
	}

	/**
	 * Presence of the recorded container, for the "folder moved or missing" state.
	 * A recorded ownership/index path that is confirmed absent on readable
	 * storage is missing even when the download task or its destination is no
	 * longer known. Unreadable or unmounted storage is never evidence of
	 * deletion, so those cases stay UNKNOWN.
	 */
	internal suspend fun filePresence(
		manga: Manga,
		task: DownloadTask?,
		favouriteSpace: FavouriteSpace,
	): DownloadFilePresence {
		if (task != null && (task.mangaId != manga.id || task.favouriteSpace != favouriteSpace)) {
			return DownloadFilePresence.UNKNOWN
		}
		val knownRoots = (destinations.readableRoots(favouriteSpace) + listOfNotNull(task?.destination))
			.distinctBy { it.canonicalPath }
		val recordedPaths = ArrayList<File>()
		val boundary = destinations.physicalBoundary(favouriteSpace) ?: return DownloadFilePresence.UNKNOWN
		database.getFavouriteDownloadIndexDao().findEntry(favouriteSpace.dbValue, manga.id)?.let {
			if (boundary.allowsTarget(File(it.path), owned = true)) recordedPaths += File(it.path)
		}
		database.getLocalMangaIndexDao().findPath(manga.id)?.let { path ->
			val file = File(path)
			// A local-index row can also describe imported content. Only use it as
			// download evidence when it lies in a known destination or in a
			// downloads tree; ownership rows above need no such restriction.
			if (boundary.allowsTarget(file, owned = false) && (knownRoots.any { file.inside(it) } || file.hasDownloadsSegment())) {
				recordedPaths += file
			}
		}
		val paths = recordedPaths.flatMap { listOf(it.path, it.canonicalPath) }.distinct()
		if (paths.isNotEmpty() && database.getFavouriteDownloadIndexDao().findEntriesByPaths(paths)
				.any { it.space != favouriteSpace.dbValue }) return DownloadFilePresence.UNKNOWN
		return DownloadFilePresencePolicy.evaluate(recordedPaths, knownRoots)
	}
}

/** Pure presence policy; see [DownloadSizeResolver.filePresence]. */
internal object DownloadFilePresencePolicy {

	fun evaluate(recordedPaths: List<File>, knownDownloadRoots: List<File>): DownloadFilePresence {
		val recorded = recordedPaths.map { it.canonicalFile }.distinctBy { it.path }
		if (recorded.isEmpty()) return DownloadFilePresence.UNKNOWN
		if (recorded.any { it.exists() }) return DownloadFilePresence.PRESENT
		for (path in recorded) {
			if (knownDownloadRoots.any { root -> path.inside(root) && root.isReadableStorage() }) {
				return DownloadFilePresence.MISSING_OR_MOVED
			}
			val downloadsDir = path.downloadsAncestor()
			if (downloadsDir != null && downloadsDir.isReadableNonEmptyDirectory()) {
				return DownloadFilePresence.MISSING_OR_MOVED
			}
			// Legacy layout without a downloads segment: a readable, non-empty
			// ancestor proves the storage is mounted. An empty mountpoint proves
			// nothing, so it deliberately stays UNKNOWN.
			var ancestor = path.parentFile
			repeat(3) {
				val current = ancestor ?: return@repeat
				if (current.pathSegments().size >= 2 && current.isReadableNonEmptyDirectory()) {
					return DownloadFilePresence.MISSING_OR_MOVED
				}
				ancestor = current.parentFile
			}
		}
		return DownloadFilePresence.UNKNOWN
	}
}

private fun File.inside(root: File): Boolean =
	canonicalPath == root.canonicalPath || canonicalPath.startsWith(root.canonicalPath.trimEnd(File.separatorChar) + File.separator)

private fun File.isReadableStorage(): Boolean =
	isDirectory && canRead() && (!list().isNullOrEmpty() || File(this, LocalMangaOutput.DOWNLOADS_DIR_NAME).isDirectory)

private fun File.isReadableNonEmptyDirectory(): Boolean =
	isDirectory && canRead() && !list().isNullOrEmpty()

private fun File.pathSegments(): List<String> = canonicalPath.split(File.separatorChar).filter { it.isNotEmpty() }

private fun File.hasDownloadsSegment(): Boolean =
	pathSegments().any { it == LocalMangaOutput.DOWNLOADS_DIR_NAME }

private fun File.downloadsAncestor(): File? {
	val segments = pathSegments()
	val index = segments.indexOf(LocalMangaOutput.DOWNLOADS_DIR_NAME)
	if (index < 1) return null
	return File(File.separator + segments.take(index + 1).joinToString(File.separator))
}
