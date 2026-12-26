package org.koitharu.kotatsu.local.files

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import androidx.preference.PreferenceManager
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.LocalDownloadScanner
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.index.DownloadPathAlias
import org.koitharu.kotatsu.local.data.index.FileReference
import org.koitharu.kotatsu.local.data.index.FileReferenceChange
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.library.SmartLocalLibrary
import org.koitharu.kotatsu.parsers.util.longHashCode
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

internal data class TrashItem(val original: File, val stored: File, val references: List<FileReference>) {
	val owned get() = references.any { it.kind == FileReference.Kind.NORMAL && File(it.path) == original }

	fun visible(access: FileAccess): Boolean =
		references.none { access.isPrivate(it.id) || access.isPrivate(it.alias?.localMangaId) } &&
			access.allows(original, writing = true, restoringOwner = owned) &&
			stored.parentFile == File(access.volume(original), BIN) && stored.canonicalFile == stored && stored.exists()
}

@Singleton
class DeviceFiles @Inject constructor(
	@ApplicationContext private val context: Context,
	private val storage: LocalStorageManager,
	private val destinations: DownloadDestinationStore,
	private val db: MangaDatabase,
	private val index: LocalMangaIndex,
	private val library: SmartLocalLibrary,
) {
	private val writer = Mutex()
	internal val settings by lazy { PreferenceManager.getDefaultSharedPreferences(context) }
	internal val places by lazy { context.getSharedPreferences("device_file_places", Context.MODE_PRIVATE) }
	private val records get() = File(context.noBackupFilesDir, "device-file-trash")
	internal val revision get() = PrivateFavouritesIsolation.searchRevision
	internal fun permitted() = storage.hasExternalStoragePermission(isReadOnly = false)

	@Suppress("DEPRECATION")
	private fun volumes(): List<File> {
		val dirs = if (Build.VERSION.SDK_INT >= 30) {
			requireNotNull(context.getSystemService(StorageManager::class.java)).storageVolumes
				.sortedByDescending { it.isPrimary }.mapNotNull { it.directory }
		} else {
			listOf(Environment.getExternalStorageDirectory()) + context.getExternalFilesDirs(null).mapNotNull {
				it?.parentFile?.parentFile?.parentFile?.parentFile
			}
		}
		return dirs.map { it.canonicalFile }.distinct().filter { it.parentFile != null && it.isDirectory }
	}

	// Only Android's local storage provider has a volume-relative document id. Never treat an
	// arbitrary content URI as a filesystem path or use a tree grant to climb to its parent.
	private fun physical(uri: String, roots: List<File>): File? {
		val u = Uri.parse(uri)
		if (u.scheme == "file") return u.path?.let { File(it).canonicalFile }
		if (u.authority != "com.android.externalstorage.documents") return null
		val id = if (DocumentsContract.isDocumentUri(context, u)) DocumentsContract.getDocumentId(u)
			else DocumentsContract.getTreeDocumentId(u)
		val volume = id.substringBefore(':')
		val root = if (volume == "primary") roots.firstOrNull() else roots.find { it.name.equals(volume, true) }
		return root?.let { File(it, id.substringAfter(':', "")).canonicalFile }
	}

	internal suspend fun access(): FileAccess {
		check(permitted())
		val generation = revision.value
		check(generation.mutations == 0)
		val volumes = volumes()
		check(volumes.isNotEmpty())
		val normal = destinations.readableRoots(FavouriteSpace.NORMAL).map { it.canonicalFile }.toSet()
		val privateRoots = destinations.readableRoots(FavouriteSpace.PRIVATE).map { it.canonicalFile }.toSet()
		val blocked = (privateRoots - normal).toMutableSet()
		val shared = (privateRoots intersect normal).mapTo(HashSet()) { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME) }
		val owned = HashSet<File>()
		library.initialize()
		val fixed = library.state.value.roots.mapNotNullTo(HashSet()) { physical(it.uri, volumes) }
		fixed.addAll(normal)
		fixed.addAll(privateRoots)
		val aliases = index.fileAliases()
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
		for (book in library.state.value.books) {
			if (book.id !in ids) continue
			val nodes = listOf(book.node) + book.sidecars + book.chapters.flatMap { it.pages + it.node }
			nodes.mapNotNullTo(blocked) { physical(it.uri, volumes) }
		}
		return FileAccess(volumes, blocked.mapTo(HashSet()) { it.canonicalFile }, shared,
			owned.mapTo(HashSet()) { it.canonicalFile }, fixed,
			privateIds = ids, pathId = { it.longHashCode() },
			current = { revision.value == generation },
		).also { it.checkCurrent() }
	}

	private suspend fun references(): List<FileReference> {
		val local = db.getLocalMangaIndexDao().findAllEntries()
		val owners = db.getFavouriteDownloadIndexDao().findEntries(FavouriteSpace.NORMAL.dbValue)
		return local.map { FileReference(FileReference.Kind.LOCAL, it.mangaId, it.path) } +
			owners.map { FileReference(FileReference.Kind.NORMAL, it.mangaId, it.path) } +
			index.fileAliases().map { (id, alias) -> FileReference(FileReference.Kind.ALIAS, id, alias.path, alias) }
	}

	private fun record(item: TrashItem) {
		check(records.isDirectory || records.mkdirs())
		val refs = JSONArray()
		for (ref in item.references) refs.put(JSONObject().put("kind", ref.kind.name)
			.put("id", ref.id).put("path", ref.path).put("alias", ref.alias?.serialize()))
		val data = JSONObject().put("original", item.original.path).put("stored", item.stored.path).put("refs", refs)
		val output = File(records, item.stored.name)
		val temp = File(records, item.stored.name + ".pending")
		temp.outputStream().use {
			it.write(data.toString().toByteArray())
			it.fd.sync()
		}
		check(temp.renameTo(output))
	}

	private fun readRecord(file: File): TrashItem {
		val json = JSONObject(file.readText())
		val refs = json.getJSONArray("refs")
		return TrashItem(File(json.getString("original")), File(json.getString("stored")),
			List(refs.length()) {
				val ref = refs.getJSONObject(it)
				FileReference(FileReference.Kind.valueOf(ref.getString("kind")), ref.getLong("id"),
					ref.getString("path"), DownloadPathAlias.parse(ref.optString("alias")))
			})
	}

	internal fun trash(access: FileAccess): List<TrashItem> = records.listFiles { f -> f.extension.isEmpty() }.orEmpty()
		.sortedByDescending { it.lastModified() }.mapNotNull { file ->
			readRecord(file).takeIf { it.visible(access) }
		}

	/** A missing card, failed listing, or interrupted Smart Local scan is not evidence of deletion. */
	internal suspend fun reconcile(change: Change, refs: List<FileReference>, access: FileAccess) {
		val affected = listOfNotNull(change.source, change.target)
		for (file in affected) {
			check(access.allows(file, restoringOwner = change.restored != null && refs.any {
				it.kind == FileReference.Kind.NORMAL && it.path == file.path
			}))
		}
		val roots = library.state.value.roots.filter { root ->
			val dir = physical(root.uri, access.volumes)
			dir != null && affected.any { it.under(dir) }
		}.mapTo(HashSet()) { it.uri }
		if (roots.isNotEmpty()) library.scan(selectedRoots = roots, requireComplete = true)
		if (refs.isEmpty()) return
		val original = change.source ?: requireNotNull(change.restoredFrom)
		val parent = requireNotNull(original.parentFile)
		val listing = parent.list() ?: throw IOException()
		if (change.target != null) {
			val dest = requireNotNull(change.target.parentFile)
			check(dest.list()?.contains(change.target.name) == true && change.target.exists())
		}
		val restoring = change.restored != null
		val removing = change.target == null
		val alternatives = HashMap<Long, String>()
		// An overwrite has already published the replacement at the old path. Only a recorded
		// backup proves that the old item was removed when the name is still present.
		if (removing) {
			check(original.name !in listing || change.trashed?.exists() == true)
			// A different physical copy can still back this title. Never infer identity from a name.
			val current = references()
			val aliases = (refs + current).mapNotNull { ref -> ref.alias?.let { ref.id to it.localMangaId } }.toMap()
			fun localId(ref: FileReference) = when (ref.kind) {
				FileReference.Kind.NORMAL -> aliases[ref.id] ?: ref.id
				else -> ref.alias?.localMangaId ?: ref.id
			}
			val wanted = refs.mapTo(HashSet(), ::localId)
			val normal = destinations.readableRoots(FavouriteSpace.NORMAL)
			val privateRoots = destinations.readableRoots(FavouriteSpace.PRIVATE).map { it.canonicalFile }
			val scan = normal.filter { root ->
				val path = root.canonicalFile
				access.allows(path) && privateRoots.none { it.under(path) }
			}
			for (file in LocalDownloadScanner.scan(scan) { throw IOException() }) {
				if (!access.allows(file) || file.under(original)) continue
				val parser = LocalMangaParser.getOrNull(file) ?: continue
				val id = parser.getManga(withDetails = false).manga.id
				if (id in wanted) alternatives.putIfAbsent(id, file.canonicalPath)
			}
			for (other in current) {
				val id = localId(other)
				if (id !in wanted) continue
				val candidate = File(other.path)
				if (!candidate.under(original) && access.allows(candidate) && candidate.exists()) {
					alternatives[id] = other.path
				}
			}
			for ((remote, local) in aliases) alternatives[local]?.let { alternatives[remote] = it }
		}
		val changes = refs.map { ref ->
			val old = File(ref.path).canonicalFile
			val next = change.target?.let { target ->
				val path = if (old == original) target else File(target, old.relativeTo(original).path)
				check(path.under(target) && path.exists() && path.canonicalFile == path)
				path.path
			} ?: alternatives[ref.alias?.localMangaId ?: ref.id]
			val previousId = ref.alias?.localMangaId ?: ref.id
			val destinationId = if (next != null && previousId == ref.path.longHashCode()) next.longHashCode() else previousId
			FileReferenceChange(ref, if (restoring) null else ref.path, next, destinationId)
		}
		access.checkCurrent()
		index.applyFileChanges(changes)
	}

	internal suspend fun <T> operate(
		conflict: suspend (File, Long) -> Collision,
		progress: (Long) -> Unit,
		action: suspend FileOperations.() -> T,
	): T = writer.withLock {
		val access = access()
		val pending = HashMap<Change, List<FileReference>>()
		FileOperations(access, { target ->
			val generation = revision.value.generation
			access.checkCurrent()
			conflict(target, generation).also { access.checkCurrent() }
		}, progress, before = { change ->
			val refs = when {
				change.source != null -> references().filter {
					File(it.path).canonicalFile.toPath().startsWith(change.source.toPath())
				}
				change.restored != null -> {
					val item = readRecord(File(records, change.restored.name))
					check(item.original == change.restoredFrom && item.stored == change.restored)
					check(item.visible(access))
					item.references
				}
				else -> emptyList()
			}
			pending[change] = refs
			if (change.trashed != null) record(TrashItem(requireNotNull(change.source), change.trashed, refs))
		}, after = { change ->
			reconcile(change, pending.getValue(change), access())
			change.restored?.let { check(File(records, it.name).delete()) }
		}).action()
	}
}
