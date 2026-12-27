package org.koitharu.kotatsu.local.files

import android.content.Context
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.LocalDownloadScanner
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.hasChapterArtifacts
import org.koitharu.kotatsu.local.data.index.FileReference
import org.koitharu.kotatsu.local.data.index.FileReferenceChange
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.input.LocalPdfCache
import org.koitharu.kotatsu.local.library.SmartLocalLibrary
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DeviceFiles @Inject constructor(
	@ApplicationContext private val context: Context,
	private val storage: LocalStorageManager,
	private val destinations: DownloadDestinationStore,
	private val db: MangaDatabase,
	private val index: LocalMangaIndex,
	private val library: SmartLocalLibrary,
	private val policy: NormalFilePolicy,
	private val device: DeviceVolumes,
) {
	private val writer = Mutex()
	private val journal by lazy { FileJournal(device.records) }
	internal val settings by lazy { PreferenceManager.getDefaultSharedPreferences(context) }
	internal val places by lazy { context.getSharedPreferences("device_file_places", Context.MODE_PRIVATE) }
	internal val revision get() = PrivateFavouritesIsolation.searchRevision
	internal fun permitted() = device.permitted()

	private suspend fun currentAccess(): FileAccess {
		check(permitted())
		val volumes = device.mounted()
		check(volumes.isNotEmpty())
		library.initialize()
		val state = library.state.value
		return policy.snapshot(state.books + library.protectedBooks, state.roots, volumes)
	}

	internal suspend fun access(): FileAccess {
		if (writer.tryLock()) try {
			if (permitted()) for (file in journal.pending()) {
				runCatchingCancellable { recover(file, journal.read(file), currentAccess()) }
				// Failed or ambiguous records stay pending and are reported on Home.
			}
		} finally {
			writer.unlock()
		}
		return currentAccess()
	}

	internal fun pending() = journal.pending().isNotEmpty()

	private suspend fun references(): List<FileReference> {
		val local = db.getLocalMangaIndexDao().findAllEntries()
		val owners = db.getFavouriteDownloadIndexDao().findEntries(FavouriteSpace.NORMAL.dbValue)
		return local.map { FileReference(FileReference.Kind.LOCAL, it.mangaId, it.path) } +
			owners.map { FileReference(FileReference.Kind.NORMAL, it.mangaId, it.path) } +
			index.fileAliases().map { (id, alias) -> FileReference(FileReference.Kind.ALIAS, id, alias.path, alias) }
	}

	internal fun trash(access: FileAccess): List<FileRecord> = journal.entries().asReversed().mapNotNull { file ->
		journal.read(file).takeIf { it.visible(access) }
	}

	private suspend fun verifyTrash(record: FileRecord, access: FileAccess): TreeProof {
		check(record.visible(access))
		val stored = requireNotNull(record.change.trashed)
		val original = requireNotNull(record.change.source)
		return treeProof(stored) { file ->
			val path = original.toPath().resolve(stored.toPath().relativize(file.toPath())).toFile()
			check(access.allows(path, writing = true, restoringOwner = record.owned))
		}.also { check(record.proof == null || record.proof == it) }
	}

	internal suspend fun inspect(record: FileRecord): TreeProof = writer.withLock {
		verifyTrash(record, currentAccess())
	}

	/** Delete exactly the confirmed tree. Never sweep the bin or follow an external link. */
	internal suspend fun purge(record: FileRecord, confirmed: TreeProof) = writer.withLock {
		val access = currentAccess()
		val stored = requireNotNull(record.change.trashed)
		val file = journal.find(stored)
		check(file.extension.isEmpty() && journal.read(file) == record)
		check(verifyTrash(record, access) == confirmed)
		Files.walk(stored.toPath()).use { paths ->
			paths.sorted(Comparator.reverseOrder()).forEach { path ->
				access.checkCurrent()
				check(path.toFile().canonicalFile == path.toFile() && !Files.isSymbolicLink(path))
				Files.delete(path)
			}
		}
		check(file.delete())
	}

	private suspend fun refreshCollection(change: Change, access: FileAccess) {
		val affected = listOfNotNull(change.source, change.target)
		val roots = library.state.value.roots.filter { root ->
			val dir = physical(root.uri, access.volumes)
			dir != null && affected.any { it.under(dir) }
		}.mapTo(HashSet()) { it.uri }
		if (roots.isNotEmpty()) library.scan(selectedRoots = roots, requireComplete = true)
	}

	/** A denied shared title, offline root or failed parse leaves absence unproven. */
	private suspend fun alternatives(
		original: File, wanted: Set<Long>, current: List<FileReference>, access: FileAccess,
	): Map<Long, String> {
		val normal = destinations.readableRoots(FavouriteSpace.NORMAL).map { it.canonicalFile }.toSet()
		val privateOnly = destinations.readableRoots(FavouriteSpace.PRIVATE).map { it.canonicalFile }.toSet() - normal
		val roots = (normal + storage.scanRoots().map { it.canonicalFile })
			.filterNot { file -> privateOnly.any { file.under(it) } }
		var complete = normal.isNotEmpty() && roots.containsAll(normal)
		fun visible(file: File): Boolean {
			if (file.under(original) || privateOnly.any { file.under(it) }) return false
			if (access.allowsLocation(file)) return true
			if (access.insideSharedDownloads(file) || file.canonicalFile != file) complete = false
			return false
		}
		val candidates = LocalDownloadScanner.scanVisible(roots, ::visible) { complete = false }.toMutableSet()
		for (ref in current) {
			if ((ref.alias?.localMangaId ?: ref.id) !in wanted) continue
			val file = File(ref.path)
			if (file.under(original)) continue
			if (!visible(file)) continue
			if (file.exists()) candidates.add(file)
			else if (file.parentFile?.list()?.contains(file.name) != false) complete = false
		}
		val verified = HashMap<Long, String>()
		LocalPdfCache.withoutCoverRendering {
			for (file in candidates) {
				if (!visible(file) || file in roots) continue
				runCatchingCancellable {
					// The parser may descend into an archive directory. Reject a mixed tree first.
					if (file.isDirectory) {
						Files.walk(file.toPath()).use { paths -> check(paths.allMatch { visible(it.toFile()) }) }
						if (!hasChapterArtifacts(file)) return@runCatchingCancellable
					}
					val parser = LocalMangaParser.getOrNull(file, incomplete = { complete = false })
						?: return@runCatchingCancellable
					val parsed = parser.getManga(withDetails = true).manga
					if (parsed.id in wanted && !access.isPrivate(parsed.id) && !parsed.chapters.isNullOrEmpty()) {
						verified.putIfAbsent(parsed.id, file.canonicalPath)
					}
				}.onFailure { complete = false }
			}
		}
		check(complete || verified.keys.containsAll(wanted)) { "Incomplete download scan" }
		return verified
	}

	private suspend fun reconcile(record: FileRecord, access: FileAccess) {
		val change = record.change
		val restoring = change.restored != null
		for (file in listOfNotNull(change.source, change.target)) {
			check(access.allows(file, restoringOwner = record.owned))
		}
		refreshCollection(change, access)
		if (record.refs.isEmpty()) return
		val original = change.source ?: requireNotNull(change.restoredFrom)
		val listing = checkNotNull(original.parentFile?.list())
		if (change.target != null) {
			check(change.target.parentFile?.list()?.contains(change.target.name) == true && change.target.exists())
		} else check(original.name !in listing || change.trashed?.exists() == true)
		val current = references()
		val aliases = (current + record.refs).mapNotNull { ref -> ref.alias?.let { ref.id to it.localMangaId } }.toMap()
		fun localId(ref: FileReference) = if (ref.kind == FileReference.Kind.NORMAL) aliases[ref.id] ?: ref.id
			else ref.alias?.localMangaId ?: ref.id
		val removed = ArrayList<FileReference>()
		val changes = ArrayList<FileReferenceChange>()
		for (ref in record.refs) {
			val old = File(ref.path).canonicalFile
			val ancestor = old != original && original.under(old)
			val next = when {
				ancestor -> {
					check(access.allows(old, restoringOwner = record.owned))
					if (!hasChapterArtifacts(old)) null else if (restoring) old else continue
				}
				change.target == null -> null
				old == original -> change.target
				else -> File(change.target, old.relativeTo(original).path).also { check(it.under(change.target)) }
			}
			if (next == null) {
				if (!restoring) removed += ref
				continue
			}
			check(next.exists() && access.allows(next, restoringOwner = record.owned))
			val previousId = localId(ref)
			val destinationId = if (previousId == ref.path.longHashCode()) next.path.longHashCode() else previousId
			check(!access.isPrivate(destinationId))
			changes += FileReferenceChange(ref, if (restoring) null else ref.path, next.path, destinationId)
		}
		if (removed.isNotEmpty()) {
			val copies = alternatives(original, removed.mapTo(HashSet(), ::localId), current, access)
			for (ref in removed) {
				val id = localId(ref)
				changes += FileReferenceChange(ref, ref.path, copies[id], id)
			}
			// A stale Local hint outside the removed subtree must not keep winning over a verified copy.
			for (ref in current) {
				if (ref.kind != FileReference.Kind.LOCAL || ref in removed || !access.allowsLocation(File(ref.path))) continue
				val path = copies[ref.id] ?: continue
				if (path != ref.path) changes += FileReferenceChange(ref, ref.path, path, ref.id)
			}
		}
		access.checkCurrent()
		index.applyFileChanges(changes)
	}

	private suspend fun prepare(change: Change, access: FileAccess): FileRecord {
		val refs = when {
			change.source != null -> references().filter {
				val path = File(it.path).canonicalFile
				path.under(change.source) || change.source.under(path)
			}
			change.restored != null -> {
				val record = journal.read(journal.find(change.restored))
				check(record.change.source == change.restoredFrom && record.change.trashed == change.restored)
				return FileRecord(change, record.refs, verifyTrash(record, access))
			}
			else -> emptyList()
		}
		val input = requireNotNull(change.source ?: change.stage)
		val proof = treeProof(input) { file ->
			if (change.source != null) check(access.allows(file)) else access.checkCurrent()
		}
		return FileRecord(change, refs, proof)
	}

	/** Never repeat a user rename. Resolve the prepare/rename gap from the verified physical result. */
	private suspend fun recover(file: File, record: FileRecord, access: FileAccess) {
		val change = record.change
		val target = change.target
		val stored = change.trashed
		val output = requireNotNull(target ?: stored)
		if (record.refs.any { access.isPrivate(it.id) || access.isPrivate(it.alias?.localMangaId) }) return
		if (target != null) check(access.allows(target, restoringOwner = record.owned))
		if (change.source != null) check(access.allows(change.source, restoringOwner = record.owned))
		val input = requireNotNull(change.stage ?: change.source)
		// A replacement can already occupy the backup's original name. Verify the UUID in
		// Trash first; only a proven absent backup can represent a rolled-back overwrite.
		if (file.extension == "op" && input.exists() && !(change.backup && stored?.exists() == true)) {
			if ((stored == null || Files.notExists(stored.toPath(), NOFOLLOW_LINKS)) &&
				treeProof(input) { access.checkCurrent() } == record.proof) {
				check(file.delete())
			}
			return
		}
		if (stored != null && stored.exists()) verifyTrash(record, access)
		else if (target == null) return
		if (target != null) {
			check(treeProof(output) { check(access.allows(it, restoringOwner = record.owned)) } == record.proof)
			if (stored != null && !stored.exists()) {
				// Cross-volume publication succeeded but retiring the source did not. Keep both copies.
				check(treeProof(requireNotNull(change.source)) { check(access.allows(it)) } == record.proof)
				refreshCollection(change, access)
				check(file.delete())
				return
			}
		}
		val confirmed = journal.published(file)
		reconcile(record, access)
		journal.finish(confirmed, change)
	}

	internal suspend fun <T> operate(
		conflict: suspend (File, Long) -> Collision,
		progress: (Long) -> Unit,
		action: suspend FileOperations.() -> T,
	): T = writer.withLock {
		val access = currentAccess()
		val pending = HashMap<Change, File>()
		FileOperations(access, { target ->
			val generation = revision.value.generation
			access.checkCurrent()
			conflict(target, generation).also { access.checkCurrent() }
		}, progress, before = { change ->
			pending[change] = journal.prepare(prepare(change, access))
		}, after = { change ->
			val file = journal.published(pending.getValue(change))
			reconcile(journal.read(file), currentAccess())
			journal.finish(file, change)
		}, renameFile = device::rename).action()
	}
}
