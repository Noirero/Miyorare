package org.koitharu.kotatsu.local.files

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.library.LocalBook
import org.koitharu.kotatsu.local.library.LocalFolder
import org.koitharu.kotatsu.local.library.LocalTreeScanner.Node
import org.koitharu.kotatsu.local.library.mangaIdentity
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import java.io.File
import javax.inject.Inject
import javax.inject.Provider

open class DeviceVolumes @Inject constructor(
	@ApplicationContext private val context: Context,
	private val storage: LocalStorageManager,
) {
	val records get() = FileJournal.directory(context)
	open fun permitted() = storage.hasExternalStoragePermission(isReadOnly = false)
	open fun rename(from: File, to: File) = from.renameTo(to)
	open fun exchange(from: File, to: File) = TextExchange.exchange(from, to)

	@Suppress("DEPRECATION")
	open fun primary(): File = Environment.getExternalStorageDirectory().canonicalFile

	open fun identity(root: File): String {
		val volume = context.getSystemService(StorageManager::class.java)?.getStorageVolume(root)
		return "${volume?.uuid}:${volume?.isPrimary}:${volume?.state}:${android.system.Os.stat(root.path).st_dev}"
	}

	@Suppress("DEPRECATION")
	open fun mounted(): List<File> {
		val dirs = if (Build.VERSION.SDK_INT >= 30) {
			requireNotNull(context.getSystemService(StorageManager::class.java)).storageVolumes
				.filter { it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY }
				.sortedByDescending { it.isPrimary }.mapNotNull { it.directory }
		} else {
			listOf(Environment.getExternalStorageDirectory()) + context.getExternalFilesDirs(null).mapNotNull {
				it?.parentFile?.parentFile?.parentFile?.parentFile
			}
		}
		return dirs.map { it.canonicalFile }.distinct().filter { it.parentFile != null && it.isDirectory }
	}
}

private const val EXTERNAL = "com.android.externalstorage.documents"

// Compare local identities only. All provider I/O still uses the original grant.
@Suppress("DEPRECATION")
internal fun physical(uri: String, roots: List<File>): File? {
	val u = Uri.parse(uri)
	if (u.scheme == "file") return u.path?.let { File(it).canonicalFile }
	if (u.authority != EXTERNAL) return null
	val id = if ("document" in u.pathSegments) DocumentsContract.getDocumentId(u)
		else DocumentsContract.getTreeDocumentId(u)
	val volume = id.substringBefore(':')
	val root = if (volume == "primary") Environment.getExternalStorageDirectory().canonicalFile.takeIf { it in roots } ?: return null
		else roots.find { it.name.equals(volume, true) } ?: return null
	return File(root, id.substringAfter(':', "")).takeIf { it.normalize() == it && it.under(root) }
}

internal fun FileAccess.visibleUri(uri: String): Boolean {
	val file = physical(uri, volumes)
	if (file != null) return allowsLocation(file)
	val u = Uri.parse(uri)
	return u.scheme == "content" && u.authority != EXTERNAL
}

internal fun FileAccess.visibleNode(node: Node) = !isPrivate(node.mangaIdentity()) && visibleUri(node.uri)

internal fun LocalBook.nodes() = sequence {
	yield(node)
	yieldAll(sidecars)
	for (chapter in chapters) {
		yield(chapter.node)
		yieldAll(chapter.pages)
	}
}

/** Both the broad-storage browser and selected-root collection use the same Normal snapshot. */
class NormalFilePolicy @Inject constructor(
	private val destinations: DownloadDestinationStore,
	private val db: MangaDatabase,
	private val index: Provider<LocalMangaIndex>,
	private val device: DeviceVolumes,
) {
	internal suspend fun snapshot(
		books: List<LocalBook>, roots: List<LocalFolder>, volumes: List<File> = device.mounted(),
		browser: DeviceVolumes? = null,
	): FileAccess {
		val revision = PrivateFavouritesIsolation.searchRevision
		val generation = revision.value
		check(generation.mutations == 0)
		val normal = destinations.readableRoots(FavouriteSpace.NORMAL).map { it.canonicalFile }.toSet()
		val privateRoots = destinations.readableRoots(FavouriteSpace.PRIVATE).map { it.canonicalFile }.toSet()
		val blocked = (privateRoots - normal).toMutableSet()
		val shared = (privateRoots intersect normal).mapTo(HashSet()) { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME) }
		val owned = HashSet<File>()
		val fixed = roots.mapNotNullTo(HashSet()) { physical(it.uri, volumes) }
		fixed.addAll(normal)
		fixed.addAll(privateRoots)
		val aliases = index.get().fileAliases()
		val ids = db.withTransaction {
			val ids = db.getPrivateFavouritesDao().findAllActiveMangaIds().toHashSet()
			if (ids.isNotEmpty()) ids.removeAll(db.getFavouritesDao().findMemberships().map { it.mangaId }.toSet())
			for ((remote, alias) in aliases) if (remote in ids) ids.add(alias.localMangaId)
			val dao = db.getFavouriteDownloadIndexDao()
			for (owner in dao.findEntries(FavouriteSpace.PRIVATE.dbValue)) blocked.add(File(owner.path))
			for (owner in dao.findEntries(FavouriteSpace.NORMAL.dbValue)) {
				if (owner.mangaId in ids) blocked.add(File(owner.path)) else owned.add(File(owner.path))
			}
			for (chunk in ids.chunked(500)) {
				db.getLocalMangaIndexDao().findEntries(chunk).forEach { blocked.add(File(it.path)) }
			}
			ids
		}
		for ((id, alias) in aliases) {
			if (id in ids || alias.localMangaId in ids) blocked.add(File(alias.path))
		}
		for (book in books) {
			if (book.id in ids) book.nodes().mapNotNullTo(blocked) { physical(it.uri, volumes) }
		}
		val identities = browser?.let { volumes.associateWith(it::identity) }
		val downloads = normal.mapTo(HashSet()) { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME) }
		if (browser != null) destinations.effectiveRoot(FavouriteSpace.NORMAL)?.canonicalFile?.let { active ->
			for (name in EhentaiSourceFamily.legacySourceDirectoryNames + "ExHentai (OTHER)") {
				downloads.add(File(active, name))
			}
		}
		return FileAccess(volumes, blocked.mapTo(HashSet()) { it.canonicalFile }, shared,
			owned.mapTo(HashSet()) { it.canonicalFile }, fixed,
			privateIds = ids, pathId = { it.longHashCode() },
			primary = browser?.primary()?.takeIf { it in volumes },
			downloads = downloads,
			volumeIds = identities.orEmpty(),
			aliases = if (browser == null) emptySet() else aliases.values.mapTo(HashSet()) { it.path },
			storageCurrent = { browser == null || (browser.permitted() &&
				browser.mounted().associateWith(browser::identity) == identities) },
			current = { revision.value == generation },
		).also { it.checkCurrent() }
	}
}
