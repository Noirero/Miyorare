package org.koitharu.kotatsu.local.data

import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace.NORMAL
import org.koitharu.kotatsu.favourites.data.FavouriteSpace.PRIVATE
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput.Companion.toLegacyReadableFileName
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput.Companion.toReadableFileName
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject

/** Review one user-picked, sidecar-free directory from unlocked Private settings. */
class NormalFolderRecovery @Inject constructor(
	private val database: MangaDatabase,
	private val destinations: DownloadDestinationStore,
	private val data: MangaDataRepository,
	private val local: LocalMangaRepository,
	private val lock: MangaLock,
	@LocalStorageChanges private val changes: MutableSharedFlow<LocalManga?>,
) {
	internal data class Review(
		val folder: File, val id: Long, val title: String, val source: String,
		val count: Int, val owner: String?, val stamp: String,
	)

	internal suspend fun review(folder: File): Review? = withContext(Dispatchers.IO) {
		runCatchingCancellable { inspect(folder) }.getOrNull()
	}

	private suspend fun inspect(folder: File): Review {
		val root = requireNotNull(destinations.effectiveRoot(NORMAL)).canonicalFile
		val owners = database.getFavouriteDownloadIndexDao()
		val sibling = File(folder.parentFile, "${folder.name}_1")
		val anchor = owners.findEntriesByPath(sibling.path).singleOrNull { it.space == NORMAL.dbValue }
		val candidate = database.getMangaDao().findDownloadMaintenanceCandidates().asSequence()
			.map { it.toManga() }
			.filter { folder.name == it.title.toReadableFileName() || folder.name == it.title.toLegacyReadableFileName() }
			.filter { !it.source.isNovelSource && !EhentaiSourceFamily.supportsTitleMatchedDownloads(it.source.name) }
			.single { manga ->
				val owned = sibling.takeIf { anchor?.mangaId == manga.id }
				folder in LocalMangaOutput.chapterDirectories(root, manga, owned)
			}
		val remote = requireNotNull(data.findMangaById(candidate.id, withChapters = true))
		val owner = owners.findEntry(NORMAL.dbValue, remote.id)?.path
		if (owner != null) {
			require(owner == sibling.path && sibling.isDirectory && local.acceptsDownload(remote, NORMAL, sibling))
		}
		val stamp = checkedStamp(database, destinations, remote, folder, owner)
		val chapters = requireNotNull(local.buildFastMangaDirectoryCopy(remote, folder)).manga.chapters.orEmpty()
		require(chapters.isNotEmpty() && chapters.map { it.id }.distinct().size == chapters.size)
		return Review(folder, remote.id, remote.title, remote.source.name, chapters.size, owner, stamp)
	}

	internal suspend fun confirm(review: Review, authorized: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
		runCatchingCancellable {
			lock.withLock(review.id) {
				PrivateFavouritesIsolation.withSearchVisibilityTransaction(database) {
					check(authorized() && inspect(review.folder) == review && authorized())
					if (review.owner == null) {
						database.getFavouriteDownloadIndexDao().upsert(
							FavouriteDownloadIndexEntity(review.id, NORMAL.dbValue, review.folder.path),
						)
						check(authorized())
					} else {
						// Room has one owner per manga and space. Keep the numbered owner intact.
						destinations.originalCopyGrant(review.id).writeText(review.stamp)
					}
				}
			}
			changes.emit(null)
			true
		}.getOrDefault(false)
	}

	internal companion object {
		/** Only the chapter projection may consume a grant. Recheck both scope and physical identity. */
		suspend fun confirmedOriginal(
			db: MangaDatabase, destinations: DownloadDestinationStore, remote: Manga,
			numbered: File, roots: List<File>, local: LocalMangaRepository,
		): LocalManga? = runCatchingCancellable {
			val grant = destinations.originalCopyGrant(remote.id)
			if (!grant.isFile) return@runCatchingCancellable null
			val sibling = numbered.canonicalFile
			val folder = File(sibling.parentFile, sibling.name.removeSuffix("_1"))
			val root = requireNotNull(destinations.effectiveRoot(NORMAL)).canonicalFile
			require(roots.any { it.canonicalFile == root } && folder in LocalMangaOutput.chapterDirectories(root, remote, sibling))
			require(db.getFavouriteDownloadIndexDao().findEntry(NORMAL.dbValue, remote.id)?.path == sibling.path)
			require(local.acceptsDownload(remote, NORMAL, numbered))
			val stamp = grant.readText()
			require(stamp == checkedStamp(db, destinations, remote, folder, sibling.path))
			val copy = local.buildFastMangaDirectoryCopy(remote, folder)
			require(stamp == checkedStamp(db, destinations, remote, folder, sibling.path))
			copy
		}.getOrNull()

		private suspend fun checkedStamp(
			db: MangaDatabase, destinations: DownloadDestinationStore, remote: Manga, folder: File, owner: String?,
		): String {
			val root = requireNotNull(destinations.effectiveRoot(NORMAL)).canonicalFile
			val vault = requireNotNull(destinations.configuredRoot(PRIVATE)).canonicalFile
			require(folder == folder.canonicalFile && folder.toPath().startsWith(File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME).toPath()))
			require(!folder.toPath().startsWith(vault.toPath()) && !vault.toPath().startsWith(folder.toPath()))
			val boundary = requireNotNull(destinations.physicalBoundary(NORMAL))
			require(!boundary.allowsFile(folder) && boundary.allowsFile(folder, owned = true))
			val files = requireNotNull(folder.listFiles()).sortedBy { it.name }
			val digest = MessageDigest.getInstance("SHA-256")
			fun add(value: Any?) = digest.update("$value\u0000".toByteArray())
			add(root)
			add(vault)
			add(remote.id)
			add(remote.source.name)
			add(folder)
			add(owner)
			val names = HashSet<String>()
			for (file in listOf(folder) + files) {
				val stat = Os.lstat(file.path)
				if (file == folder) require(OsConstants.S_ISDIR(stat.st_mode)) else {
					require(OsConstants.S_ISREG(stat.st_mode) && boundary.allowsFile(file, owned = true))
					require(names.add(file.name.lowercase()))
					require(file.extension.equals("cbz", true) || file.name in setOf("cover.jpg", "cover.png", "cover.webp", ".nomedia"))
				}
				add(file.name)
				add(stat.st_dev)
				add(stat.st_ino)
				add(stat.st_ctime)
				add(stat.st_size)
				add(file.lastModified())
			}
			val dao = db.getFavouriteDownloadIndexDao()
			require(remote.id !in db.getMangaDao().privateOnlyExportIds())
			require(dao.findEntry(PRIVATE.dbValue, remote.id) == null)
			for (paths in (files + folder).map { it.path }.chunked(500)) require(dao.findEntriesByPaths(paths).isEmpty())
			return android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
		}
	}
}
