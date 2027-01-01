package org.koitharu.kotatsu.local.files

import android.content.Context
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.LocalDownloadScanner
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.hasChapterArtifacts
import org.koitharu.kotatsu.local.data.localPhysicalRemovalMutex
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.local.data.index.FileReference
import org.koitharu.kotatsu.local.data.index.FileReferenceChange
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.input.LocalPdfCache
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.library.SmartLocalLibrary
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.json.JSONArray
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

internal const val RECENT = "recent"
internal const val STARS = "stars"

internal data class Clipboard(val items: List<DiskItem>, val cut: Boolean)
internal enum class Outcome { DONE, SKIPPED, FAILED, PENDING, NOT_STARTED }
internal data class BatchReport(val results: List<Outcome>, val problem: ArchiveProblem? = null)
internal data class FileTask(val source: File?, val action: suspend FileOperations.() -> Boolean)
internal data class Progress(val item: Int, val total: Int, val bytes: Long = 0, val finishing: Boolean = false)
internal enum class TextSave { SAVED, COPY, CONFLICT_BACKUP, PENDING, REFRESH_NEEDED }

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
	private val mangaLock: MangaLock,
) {
	private val writer = Mutex()
	private val journal by lazy { FileJournal(device.records) }
	internal val settings by lazy { PreferenceManager.getDefaultSharedPreferences(context) }
	internal val places by lazy { context.getSharedPreferences("device_file_places", Context.MODE_PRIVATE) }
	internal val revision get() = PrivateFavouritesIsolation.searchRevision
	internal val clipboard = MutableStateFlow<Clipboard?>(null)
	internal val report = MutableStateFlow<BatchReport?>(null)
	internal val progress = MutableStateFlow<Progress?>(null)
	internal fun permitted() = device.permitted()

	private suspend fun currentAccess(): FileAccess {
		check(permitted())
		val volumes = device.mounted()
		check(volumes.isNotEmpty())
		library.initialize()
		val state = library.state.value
		return policy.snapshot(state.books + library.protectedBooks, state.roots, volumes, device)
	}

	internal suspend fun access(): FileAccess {
		if (progress.value == null && writer.tryLock()) try {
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

	private class TextPaths(val access: FileAccess, val paths: Set<String>, val indirect: List<File>)
	@Volatile private var textPaths: TextPaths? = null

	private suspend fun indexedText(file: File, access: FileAccess): Boolean {
		if (file.name.equals(LocalMangaOutput.ENTRY_NAME_INDEX, true) ||
			file.name.equals(LocalMangaOutput.SOURCE_DIR_MARKER, true) || access.hasOwner(file)) return true
		val parents = generateSequence(file) { it.parentFile }.map { it.path }.toList()
		val dao = db.getLocalMangaIndexDao()
		// Additive publications can keep the same visibility generation. Always query the live ancestors.
		if (parents.chunked(500).any { dao.findEntriesByPaths(it).isNotEmpty() }) return true
		val cached = textPaths?.takeIf {
			it.access.aliases == access.aliases && runCatching { it.access.checkStorage() }.isSuccess
		}
		val index = cached ?: run {
			val result = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
			val indirect = mutableListOf<File>()
			for (path in dao.findAllEntries().asSequence().map { it.path } + access.aliases) {
				currentCoroutineContext().ensureActive()
				val raw = File(path)
				if (raw.canonicalFile == raw) result.add(raw.path) else indirect.add(raw)
			}
			access.checkStorage()
			TextPaths(access, result, indirect).also { textPaths = it }
		}
		// An indirect path can change its destination without a Room or visibility change.
		return parents.any { it in index.paths } || index.indirect.any {
			currentCoroutineContext().ensureActive()
			file.under(it.canonicalFile)
		}
	}

	internal suspend fun openText(item: DiskItem, previous: TextDocument? = null): TextDocument {
		val access = currentAccess()
		access.verify(item)
		val pending = journal.protectsText(item.file)
		val document = access.openText(item, pending != false || indexedText(item.file, access), pending == null)
		previous?.verifyReopen(document)
		return document
	}

	internal suspend fun canRecover(document: TextDocument): Boolean = runCatchingCancellable {
		val access = currentAccess()
		document.checkOrigin(access)
		access.checkStorage()
		true
	}.getOrDefault(false)

	internal suspend fun saveText(document: TextDocument, text: String, copy: File? = null): TextSave {
		val source = document.item.file
		val bytes = document.encode(text)
		check(document.writable)
		val target = copy ?: source
		check(target.parentFile == source.parentFile)
		val result = writer.withLock {
			localPhysicalRemovalMutex.withLock {
				val access = currentAccess()
				check(!indexedText(target, access))
				check(journal.protectsText(target) == false)
				currentCoroutineContext().ensureActive()
				if (copy == null) replaceText(document, access, bytes) else {
					val version = revision.value
					document.checkOrigin(access)
					check(copy != source && access.allows(copy, writing = true) && !access.managed(copy))
					check(PrivateFavouritesIsolation.publishIfCurrent(version) {
						access.checkStorage()
						copy.writeNewText(bytes)
					})
					TextSave.COPY
				}
			}
		}
		val changed = copy ?: source
		if (changed.name.equals("ComicInfo.xml", true) || changed.name.equals("metadata.xml", true)) {
			try {
				refreshCollection(listOf(Change(null, changed)), currentAccess())
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				if (result == TextSave.SAVED) return TextSave.REFRESH_NEEDED
			}
		}
		return result
	}

	private suspend fun replaceText(document: TextDocument, access: FileAccess, bytes: ByteArray): TextSave {
		val source = document.item.file
		val version = revision.value
		document.verifySource(access)
		val stage = access.trashPath(source)
		val change = Change(source, null, stage, backup = true)
		val reservation = FileRecord(change, emptyList(), textProof(bytes),
			editVolume = requireNotNull(access.volumeId(source)), stageKey = UNBOUND_STAGE)
		val pending = journal.prepare(reservation)
		var swapped = false
		try {
			stage.writeNewText(bytes) {
				val key = access.stat(stage).identity ?: throw ExchangeUnavailable()
				journal.prepare(reservation.copy(stageKey = key))
			}
			val staged = access.stat(stage)
			check(staged.identity == journal.read(pending).stageKey)
			val context = currentCoroutineContext()
			context.ensureActive()
			document.publish(access, staged, bytes) { from, to ->
				check(PrivateFavouritesIsolation.publishIfCurrent(version) {
					context.ensureActive()
					device.exchange(from, to)
					swapped = true
				})
			}
		} finally {
			if (!swapped) withContext(NonCancellable) {
				runCatching { finishEdit(pending, journal.read(pending), access, bytes) }
			}
		}
		return withContext(NonCancellable) {
			try {
				val previous = access.stat(stage)
				val unchanged = previous.copy(file = source) == document.item && document.matches(stage)
				finishEdit(pending, journal.read(pending), access)
				if (unchanged) TextSave.SAVED else TextSave.CONFLICT_BACKUP
			} catch (_: Exception) {
				TextSave.PENDING
			}
		}
	}

	/** A pending exchange has two possible outcomes. Never delete the displaced source. */
	private suspend fun finishEdit(file: File, record: FileRecord, access: FileAccess, attempted: ByteArray? = null) {
		val source = record.original
		val stored = record.stored
		access.checkStorage()
		check(access.allows(source, writing = true) && !access.managed(source))
		check(record.editVolume == access.volumeId(source) && stored.parentFile == File(access.volume(source), BIN))
		check(stored.name == file.nameWithoutExtension && UUID.fromString(stored.name).toString() == stored.name)
		check(stored.canonicalFile == stored)
		if (record.stageKey == UNBOUND_STAGE) {
			check(Files.notExists(stored.toPath(), NOFOLLOW_LINKS))
			check(file.delete())
			return
		}
		if (record.stageKey == null) {
			check(verifyTrash(record, access) == record.proof)
			journal.finish(file, record.change)
			return
		}
		val item = access.stat(stored)
		check(!item.directory && item.identity != null)
		val proof = treeProof(stored) { access.checkStorage() }
		access.checkStorage()
		check(access.stat(stored) == item)
		if (item.identity == record.stageKey) {
			// On a short write, only the running writer can prove the prefix it attempted.
			check(proof == record.proof || (attempted != null && item.size < attempted.size &&
				proof == textProof(attempted.copyOf(item.size.toInt()))))
			check(access.stat(stored) == item)
			Files.delete(stored.toPath())
			check(file.delete())
		} else {
			check(access.stat(source).identity == record.stageKey)
			val backup = journal.prepare(record.copy(stageKey = null, proof = proof))
			journal.finish(backup, record.change)
		}
	}

	private suspend fun references(): List<FileReference> {
		val local = db.getLocalMangaIndexDao().findAllEntries()
		val owners = db.getFavouriteDownloadIndexDao().findEntries(FavouriteSpace.NORMAL.dbValue)
		return local.map { FileReference(FileReference.Kind.LOCAL, it.mangaId, it.path) } +
			owners.map { FileReference(FileReference.Kind.NORMAL, it.mangaId, it.path) } +
			index.fileAliases().map { (id, alias) -> FileReference(FileReference.Kind.ALIAS, id, alias.path, alias) }
	}

	internal fun trash(access: FileAccess, unreadable: () -> Unit = {}): List<FileRecord> =
		journal.entries(unreadable).asReversed().mapNotNull { file ->
			runCatchingCancellable {
				val record = journal.read(file)
				if (file.extension.isEmpty()) check(record.change.source != null && record.change.trashed != null)
				record.change.trashed?.let { check(it.name == file.nameWithoutExtension) }
				record.takeIf { it.visible(access) }
			}.onFailure { unreadable() }.getOrNull()
		}.also { access.checkCurrent() }

	private fun updatePlaces(change: Change) {
		val source = change.source ?: return
		val history = JSONArray(places.getString(RECENT, "[]").orEmpty())
		fun relocate(path: String) = File(path).relocated(source, change.target)?.path
		val previous = List(history.length()) { history.getString(it) }
		val saved = places.getStringSet(STARS, emptySet()).orEmpty()
		val recent = previous.mapNotNull(::relocate).distinct()
		val stars = saved.mapNotNullTo(LinkedHashSet(), ::relocate)
		if (recent == previous && stars == saved) return
		check(places.edit().putString(RECENT, JSONArray(recent).toString()).putStringSet(STARS, stars).commit())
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
		access.checkStorage()
		Files.walk(stored.toPath()).use { paths ->
			paths.sorted(Comparator.reverseOrder()).forEach { path ->
				access.checkCurrent()
				check(path.toFile().canonicalFile == path.toFile() && !Files.isSymbolicLink(path))
				Files.delete(path)
			}
		}
		check(file.delete())
	}

	private suspend fun refreshCollection(changes: List<Change>, access: FileAccess) {
		val affected = changes.flatMap { listOfNotNull(it.source, it.target) }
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
		for (file in listOfNotNull(change.source, change.target)) {
			check(access.allows(file, restoringOwner = record.owned))
		}
		updatePlaces(change)
		refreshCollection(listOf(change), access)
		if (record.refs.isNotEmpty()) reconcileReferences(record, access)
		if (record.books.isNotEmpty()) db.migrateBooks(record, library.state.value.books, currentAccess())
	}

	private suspend fun reconcileReferences(record: FileRecord, access: FileAccess) {
		val change = record.change
		val restoring = change.restored != null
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
		index.applyFileChanges(changes, access::checkStorage)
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
		val books = db.captureBooks(change, refs, library.state.value.books, access)
		return FileRecord(change, refs, proof, books = books)
	}

	/** Never repeat a user rename. Resolve the prepare/rename gap from the verified physical result. */
	private suspend fun recover(file: File, record: FileRecord, access: FileAccess) {
		if (record.editVolume != null) return finishEdit(file, record, access)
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
				refreshCollection(listOf(change), access)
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
		published: () -> Unit = {},
		deferred: MutableMap<File, Change>? = null,
		snapshot: FileAccess? = null,
		action: suspend FileOperations.() -> T,
	): T = writer.withLock {
		val access = snapshot ?: currentAccess()
		access.checkStorage()
		val pending = HashMap<Change, File>()
		val owners = HashSet<Long>()
		FileOperations(access, { target ->
			val generation = revision.value.generation
			access.checkStorage()
			conflict(target, generation).also { access.checkStorage() }
		}, progress, before = { change ->
			val record = prepare(change, access)
			record.refs.forEach { owners.add(it.id); it.alias?.let { alias -> owners.add(alias.localMangaId) } }
			record.books.forEach { owners.add(it.id) }
			pending[change] = journal.prepare(record)
		}, after = { change ->
			val file = journal.published(pending.getValue(change))
			val record = journal.read(file)
			if (deferred != null && record.refs.isEmpty() && change.restored == null) {
				updatePlaces(change)
				deferred[file] = change
			} else {
				reconcile(record, currentAccess())
				journal.finish(file, change)
			}
		}, renameFile = device::rename, commit = { publish ->
			mangaLock.withIds(owners) {
				localPhysicalRemovalMutex.withLock {
					currentCoroutineContext().ensureActive()
					access.checkStorage()
					for ((change, file) in pending) {
						val record = journal.read(file)
						if (change.restored != null) {
							val original = journal.read(journal.find(change.restored))
							check(verifyTrash(original, access) == record.proof)
						} else if (change.source != null && (record.refs.isNotEmpty() || record.books.isNotEmpty())) {
							val source = change.source
							check(treeProof(source) { check(access.allows(it)) } == record.proof)
							if (change.stage != null && change.stage != source) {
								check(treeProof(change.stage) { access.checkCurrent() } == record.proof)
							}
						}
					}
					publish()
				}
			}
		}, published = published).action()
	}

	/** The report keeps only ordinals across view recreation. Revalidate sources at every paste. */
	internal suspend fun runBatch(
		tasks: List<FileTask>, clip: Clipboard?,
		conflict: suspend (File?, File, Long) -> Collision,
	) {
		require(tasks.isNotEmpty())
		require(clip == null || clip.items.size == tasks.size)
		check(progress.compareAndSet(null, Progress(1, tasks.size)))
		val results = MutableList(tasks.size) { Outcome.NOT_STARTED }
		val deferred = LinkedHashMap<File, Change>()
		val awaitingScan = ArrayList<Int>()
		var problem: ArchiveProblem? = null
		var snapshot: FileAccess? = null
		try {
			for ((i, task) in tasks.withIndex()) {
				currentCoroutineContext().ensureActive()
				var published = false
				val step = Progress(i + 1, tasks.size)
				progress.value = step
				try {
					val access = snapshot ?: currentAccess().also { snapshot = it }
					val previous = deferred.size
					val done = operate(
						conflict = { file, generation -> conflict(task.source, file, generation) },
						progress = { bytes ->
							if (bytes - (progress.value?.bytes ?: 0) >= 256 * 1024) progress.value = step.copy(bytes = bytes)
						},
						published = {
							published = true
							progress.value = step.copy(finishing = true)
						},
						deferred = deferred, snapshot = access, action = task.action,
					)
					if (previous != deferred.size) awaitingScan += i
					results[i] = if (done) Outcome.DONE else Outcome.SKIPPED
					if (runCatching { access.checkCurrent() }.isFailure) snapshot = null
				} catch (e: Exception) {
					results[i] = when {
						published -> Outcome.PENDING
						e is CancellationException -> Outcome.NOT_STARTED
						else -> Outcome.FAILED
					}
					if (e is CancellationException) throw e
					problem = (e as? ArchiveFailure)?.problem
					break
				}
			}
		} finally {
			withContext(NonCancellable) {
				if (deferred.isNotEmpty()) {
					progress.value = progress.value?.copy(finishing = true)
					try {
						writer.withLock {
							refreshCollection(deferred.values.toList(), currentAccess())
							for ((file, change) in deferred) {
								val record = journal.read(file)
								if (record.books.isNotEmpty()) db.migrateBooks(record, library.state.value.books, currentAccess())
								journal.finish(file, change)
							}
						}
					} catch (_: Exception) {
						for (i in awaitingScan) results[i] = Outcome.PENDING
					}
				}
				if (clip != null) {
					val rest = clip.items.filterIndexed { i, _ -> results[i] != Outcome.DONE && results[i] != Outcome.PENDING }
					clipboard.compareAndSet(clip, if (rest.isEmpty()) null else clip.copy(items = rest))
				}
				report.value = BatchReport(results, problem)
				progress.value = null
			}
		}
	}
}
