package org.koitharu.kotatsu.favourites.domain

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntities
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Incrementally records which favourites space owns a downloaded container when the physical path
 * itself proves that ownership. Explicit Normal/Private ownership for new downloads is written by
 * DownloadWorker before the local-storage event is published.
 *
 * A shared destination is intentionally ignored here: the same path belongs to both readable-root
 * sets and therefore cannot identify which destination the user selected. Treating it as evidence
 * would manufacture cross-space ownership every time Details or Local storage emitted an update.
 */
@Singleton
class FavouriteDownloadOwnershipIndex @Inject constructor(
	private val db: MangaDatabase,
	private val downloadDestinationStore: DownloadDestinationStore,
) : FlowCollector<LocalManga?> {

	override suspend fun emit(value: LocalManga?) {
		if (value == null) return
		if (!downloadDestinationStore.privateUsesOwnRoot() || downloadDestinationStore.rootsOverlap()) return
		val revision = PrivateFavouritesIsolation.searchRevision.value
		val path = runCatching { value.file.canonicalPath }.getOrNull() ?: return
		val entries = FavouriteSpace.entries.mapNotNull { space ->
			if (downloadDestinationStore.physicalBoundary(space)?.allowsFile(value.file) != true) return@mapNotNull null
			val ownsPath = downloadDestinationStore.readableRoots(space).any { destination ->
				value.file.isInside(File(destination, LocalMangaOutput.DOWNLOADS_DIR_NAME))
			}
			if (ownsPath) {
				FavouriteDownloadIndexEntity(
					mangaId = value.manga.id,
					space = space.dbValue,
					path = path,
				)
			} else {
				null
			}
		}
		val entry = entries.singleOrNull() ?: return
		// The worker already records the scope of a receipt-backed ExHentai archive. A current or
		// historical folder can be visible from another scope and must not override the receipt.
		val evidence = withContext(Dispatchers.IO) { ExhentaiChapterOwnership.inspectDestination(value.file) }
		if ((evidence as? ExhentaiChapterOwnership.Evidence.Owned)?.receipt != null) return
		PrivateFavouritesIsolation.withConditionalSearchVisibilityTransaction(db) { beginMutation ->
			if (revision != PrivateFavouritesIsolation.searchRevision.value) return@withConditionalSearchVisibilityTransaction
			// BaseApp collects ownership and LocalMangaIndex independently. Either consumer can win
			// the completion event, so persist a missing parent atomically with its ownership rows.
			// Existing remote/local metadata must not be replaced by this secondary index writer.
			val id = value.manga.id
			val dao = db.getFavouriteDownloadIndexDao()
			val existingBySpace = dao.findEntries(listOf(id)).associateBy { it.space }
			if (dao.findEntriesByPath(path).any { it.space != entry.space } ||
				existingBySpace[entry.space]?.path?.let { it != path } == true
			) return@withConditionalSearchVisibilityTransaction
			val changed = entries.filter { entry -> existingBySpace[entry.space]?.path != entry.path }
			val missingParent = id !in db.getMangaDao()
			if (missingParent || changed.isNotEmpty()) {
				// A dedicated root may also record the physical Local id after the worker
				// recorded the remote id. Never infer a safe addition from the root alone.
				val additive = existingBySpace.isEmpty() &&
					changed.singleOrNull()?.let { entry ->
						val addition = db.downloadAddition(id, path, downloadDestinationStore, allowIndexedCopy = true)
						addition != null && addition.space.dbValue == entry.space && addition.owners.size == 1
					} == true
				if (!additive) beginMutation()
			}
			if (missingParent) {
				val tags = value.manga.tags.toEntities()
				db.getTagsDao().upsert(tags)
				db.getMangaDao().upsert(value.manga.toEntity(), tags)
			}
			if (changed.isNotEmpty()) dao.upsert(changed)
		}
	}

	internal suspend fun hasExhentaiOwnershipConflict(
		mangaId: Long,
		space: FavouriteSpace?,
		file: File,
		verified: Boolean,
		physicalMangaId: Long? = null,
		receipt: ExhentaiChapterOwnership.Receipt? = null,
	): Boolean {
		val physical = file.canonicalFile
		val paths = if (verified) listOf(physical.path)
		else listOfNotNull(physical.path, physical.takeIf(File::isFile)?.parentFile?.path)
		val hasMatchingReceipt = verified && space != null && receipt?.space == space
		return db.getFavouriteDownloadIndexDao().findEntriesByPaths(paths).any {
			// Older installs also indexed the physical Local id from the generic storage event.
			val localAlias = verified && it.mangaId == physicalMangaId && it.mangaId != mangaId
			// Earlier builds could index the same gallery and file in both spaces from a storage
			// event. Only a verified receipt can disambiguate those rows for the requested space.
			val foreignSpace = space != null && it.space != space.dbValue && !hasMatchingReceipt
			!localAlias && (it.mangaId != mangaId || foreignSpace)
		}
	}

	/** Only an exact artifact row is proof; a directory alias cannot authorize a shared-root CBZ. */
	internal suspend fun ownsExactExhentaiFile(mangaId: Long, space: FavouriteSpace, file: File): Boolean =
		db.getFavouriteDownloadIndexDao().findEntry(space.dbValue, mangaId)?.path == file.canonicalPath

	internal suspend fun pathsForManga(mangaId: Long): List<File> =
		db.getFavouriteDownloadIndexDao().findEntries(listOf(mangaId)).map { File(it.path) }

	suspend fun removePath(file: File) = PrivateFavouritesIsolation.withSearchVisibilityMutation {
		db.getFavouriteDownloadIndexDao().deleteByPath(file.canonicalOrAbsolute())
	}

	/**
	 * A confirmed physical CBZ delete can leave an old gallery-specific index row
	 * pointing to its parent directory. Remove only the deleted gallery's rows,
	 * not other galleries sharing the physical directory.
	 */
	suspend fun removeMangaPaths(mangaId: Long, files: Collection<File>) = PrivateFavouritesIsolation.withSearchVisibilityMutation {
		val paths = files.mapTo(HashSet()) { it.canonicalOrAbsolute() }
		val dao = db.getFavouriteDownloadIndexDao()
		for (entry in dao.findEntries(listOf(mangaId))) {
			if (entry.path in paths) dao.deleteIfPath(entry.space, entry.mangaId, entry.path)
		}
	}

	private fun File.isInside(root: File): Boolean {
		val rootPath = root.canonicalOrAbsolute().trimEnd(File.separatorChar)
		val filePath = canonicalOrAbsolute()
		return filePath == rootPath || filePath.startsWith(rootPath + File.separator)
	}

	private fun File.canonicalOrAbsolute(): String = runCatching { canonicalPath }.getOrDefault(absolutePath)
}

internal data class DownloadAddition(val space: FavouriteSpace, val owners: Set<Long>)

/**
 * Check inside the write transaction whether existing Normal rows can stay visible.
 * Only the worker supplies a first owner. Later writers need that exact owner and path.
 * This never grants visibility to the new copy.
 */
internal suspend fun MangaDatabase.downloadAddition(
	id: Long,
	path: String,
	destinations: DownloadDestinationStore?,
	firstOwner: FavouriteSpace? = null,
	allowIndexedCopy: Boolean = false,
): DownloadAddition? {
	val local = getLocalMangaIndexDao()
	val indexed = local.findPath(id)
	if (indexed != null && (!allowIndexedCopy || indexed != path)) return null
	if (local.findEntriesByPaths(listOf(path)).any { it.mangaId != id }) return null
	val dao = getFavouriteDownloadIndexDao()
	val entries = dao.findEntriesByPath(path)
	val owners = entries.mapTo(mutableSetOf()) { it.mangaId }
	val ids = owners + id
	if (ids.size > 2 || ids.any { getPrivateFavouritesDao().findCategoriesCount(it) != 0 }) return null
	val space = firstOwner ?: FavouriteSpace.entries.singleOrNull { it.dbValue == entries.firstOrNull()?.space }
		?: return null
	if (dao.findEntries(ids).any { it.space != space.dbValue || it.path != path }) return null
	if (space == FavouriteSpace.PRIVATE) {
		// Only a new copy already excluded by the same boundary as Normal readers can
		// leave their rows intact. Replacement and conflicting evidence still revoke them.
		if (getPrivateFavouritesDao().isIsolationDisabled() ||
			destinations?.isExclusivePrivateDownload(path) != true) return null
	}
	return DownloadAddition(space, owners)
}

private fun DownloadDestinationStore.isExclusivePrivateDownload(path: String): Boolean {
	val root = configuredRoot(FavouriteSpace.PRIVATE) ?: return false
	val privatePath = runCatching { root.canonicalPath }.getOrNull() ?: return false
	if (!path.startsWith(privatePath + File.separator + LocalMangaOutput.DOWNLOADS_DIR_NAME + File.separator)) return false
	val file = File(path)
	if (physicalBoundary(FavouriteSpace.PRIVATE)?.allowsFile(file) != true ||
		physicalBoundary(FavouriteSpace.NORMAL)?.allows(path, owned = true) != false) return false
	// A Normal parent is safe: the more specific Private root excludes this subtree.
	// Do not generalize to shared, unavailable or reverse-nested Normal destinations.
	val normalRoots = readableRoots(FavouriteSpace.NORMAL)
	return normalRoots.isNotEmpty() && normalRoots.none { normal ->
		if (!normal.isDirectory || !normal.canRead()) return false
		val other = runCatching { normal.canonicalPath }.getOrNull() ?: return false
		other == privatePath || other.startsWith(privatePath + File.separator)
	}
}
