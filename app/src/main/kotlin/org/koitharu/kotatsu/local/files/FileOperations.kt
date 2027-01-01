package org.koitharu.kotatsu.local.files

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream

internal enum class Collision { REPLACE, SKIP, KEEP_BOTH }

internal fun FileAccess.trashPath(source: File): File {
	val bin = File(volume(source), BIN)
	check(bin.canonicalFile == bin && (bin.isDirectory || bin.mkdir()))
	File(bin, ".nomedia").createNewFile()
	return File(bin, UUID.randomUUID().toString())
}

internal enum class ArchiveProblem { LIMIT, DUPLICATE, SPACE, DAMAGED }
internal class ArchiveFailure(val problem: ArchiveProblem) : java.io.IOException(problem.name)

internal class ArchiveBudget(private val available: Long) {
	private val paths = HashSet<String>()
	private var bytes = 0L

	fun add(path: String, size: Long) {
		if (size < 0) throw ArchiveFailure(ArchiveProblem.DAMAGED)
		if (paths.size >= 50_000 || path.count { it == '/' } >= 100 || size > 8L * 1024 * 1024 * 1024 - bytes) {
			throw ArchiveFailure(ArchiveProblem.LIMIT)
		}
		if (!paths.add(path.lowercase())) throw ArchiveFailure(ArchiveProblem.DUPLICATE)
		bytes += size
		if (bytes > available) throw ArchiveFailure(ArchiveProblem.SPACE)
	}
}

internal data class Change(
	val source: File?,
	val target: File?,
	val trashed: File? = null,
	val restored: File? = null,
	val restoredFrom: File? = null,
	val stage: File? = null,
	val backup: Boolean = false,
)

/** One commit per top-level item. Completed items survive cancellation of the remaining batch. */
internal class FileOperations(
	private val access: FileAccess,
	private val conflict: suspend (File) -> Collision,
	private val progress: (Long) -> Unit = {},
	private val before: suspend (Change) -> Unit = {},
	private val after: suspend (Change) -> Unit = {},
	private val renameFile: (File, File) -> Boolean = File::renameTo,
	private val commit: suspend (suspend () -> Unit) -> Unit = { it() },
	private val published: () -> Unit = {},
) {
	private val buffer = ByteArray(64 * 1024)
	private var bytes = 0L

	private suspend fun transfer(
		input: InputStream, output: OutputStream?, crc: CRC32? = null, limit: Long = Long.MAX_VALUE,
	): ByteArray {
		var remaining = limit
		val digest = MessageDigest.getInstance("SHA-256")
		while (true) {
			currentCoroutineContext().ensureActive()
			access.checkCurrent()
			val n = input.read(buffer)
			if (n == -1) break
			remaining -= n
			check(remaining >= 0)
			digest.update(buffer, 0, n)
			crc?.update(buffer, 0, n)
			output?.write(buffer, 0, n)
			bytes += n
			progress(bytes)
		}
		return digest.digest()
	}

	private suspend fun copy(from: DiskItem, stage: File, copied: MutableList<DiskItem>?) {
		access.walk(from) { item ->
			copied?.add(item)
			val out = if (item == from) stage else File(stage, item.file.relativeTo(from.file).path)
			check(out.canonicalFile == out && out.under(stage))
			if (item.directory) {
				check(out.mkdir())
			} else {
				val digest = Files.newInputStream(item.file.toPath(), READ, NOFOLLOW_LINKS).use { input ->
					Files.newOutputStream(out.toPath(), CREATE_NEW).use { transfer(input, it) }
				}
				val actual = Files.newInputStream(out.toPath(), READ, NOFOLLOW_LINKS).use { transfer(it, null) }
				check(digest.contentEquals(actual) && out.length() == item.size)
				access.verify(item)
			}
		}
	}

	suspend fun compress(items: List<DiskItem>, target: File) = publish(target, inputs = items) { stage ->
		require(items.isNotEmpty())
		val base = requireNotNull(target.parentFile)
		val budget = ArchiveBudget(Long.MAX_VALUE)
		ZipOutputStream(Files.newOutputStream(stage.toPath(), CREATE_NEW).buffered()).use { zip ->
			for (root in items) {
				require(root.file.startsWith(base))
				access.walk(root) { entry ->
					val path = entry.file.relativeTo(base).invariantSeparatorsPath
					require('\\' !in path && path.split('/').none { it.isBlank() })
					budget.add(path, entry.size)
					zip.putNextEntry(ZipEntry(if (entry.directory) "$path/" else path))
					if (!entry.directory) {
						Files.newInputStream(entry.file.toPath(), READ, NOFOLLOW_LINKS).use { transfer(it, zip, limit = entry.size) }
						access.verify(entry)
					}
					zip.closeEntry()
				}
			}
		}
	}

	suspend fun extract(archive: DiskItem, target: File) = publish(target, inputs = listOf(archive)) { stage ->
		access.verify(archive)
		try {
			extractEntries(archive.file, stage)
		} catch (_: ZipException) {
			throw ArchiveFailure(ArchiveProblem.DAMAGED)
		}
		access.verify(archive)
	}

	private suspend fun extractEntries(file: File, stage: File) {
		ZipFile(file).use { zip ->
			if (zip.size() !in 1..50_000) throw ArchiveFailure(ArchiveProblem.LIMIT)
			check(stage.mkdir())
			val budget = ArchiveBudget(stage.usableSpace / 2)
			for (entry in zip.entries().asSequence()) {
				currentCoroutineContext().ensureActive()
				val name = entry.name.removeSuffix("/")
				budget.add(name, entry.size)
				val parts = name.split('/')
				val out = parts.fold(stage) { parent, name ->
					require(!name.equals(BIN, true) && !name.startsWith(TEMP, true))
					parent.child(name)
				}
				check(out.canonicalFile == out && out.under(stage))
				val dir = if (entry.isDirectory) out else requireNotNull(out.parentFile)
				check((dir.mkdirs() || dir.isDirectory) && dir.canonicalFile == dir)
				if (!entry.isDirectory) {
					val crc = CRC32()
					val initial = bytes
					zip.getInputStream(entry).use { input ->
						Files.newOutputStream(out.toPath(), CREATE_NEW).use { output ->
							transfer(input, output, crc, entry.size)
						}
					}
					if (bytes - initial != entry.size || crc.value != entry.crc) throw ArchiveFailure(ArchiveProblem.DAMAGED)
				}
			}
		}
	}

	suspend fun create(file: File, folder: Boolean) = publish(file) {
		check(if (folder) it.mkdir() else it.createNewFile())
	}

	suspend fun paste(item: DiskItem, target: File, cut: Boolean, allowLeavingDownloads: Boolean = false): Boolean {
		access.verify(item, writing = cut)
		check(!cut || allowLeavingDownloads || !access.leavesDownloads(item.file, target)) { "Move requires confirmation" }
		val direct = cut && access.volume(item.file) == access.volume(target)
		val copied = if (cut && !direct) ArrayList<DiskItem>() else null
		return publish(target, listOf(item), if (cut) item else null, direct,
			allowLeavingDownloads = allowLeavingDownloads) { stage ->
			if (direct) access.walk(item) {} else copy(item, stage, copied)
			copied?.forEach {
				currentCoroutineContext().ensureActive()
				access.verify(it)
			}
		}
	}

	suspend fun trash(item: DiskItem): Boolean {
		access.verify(item, writing = true)
		access.walk(item) {}
		val change = Change(item.file, null, access.trashPath(item.file))
		before(change)
		currentCoroutineContext().ensureActive()
		commit {
			access.verify(item, writing = true)
			rename(item.file, requireNotNull(change.trashed))
			published()
		}
		withContext(NonCancellable) { after(change) }
		return true
	}

	suspend fun restore(stored: File, original: File, restoringOwner: Boolean = false, recreate: Boolean = false): Boolean {
		check(access.allows(original, writing = true, restoringOwner))
		check(stored.parentFile == File(access.volume(original), BIN) && stored.canonicalFile == stored)
		check(UUID.fromString(stored.name).toString() == stored.name)
		check(recreate || original.parentFile?.isDirectory == true) { "Missing restore folder" }
		if (recreate) {
			check(stored.exists())
			val missing = generateSequence(original.parentFile) { it.parentFile }.takeWhile { !it.exists() }.toList()
			for (folder in missing.asReversed()) {
				access.checkStorage()
				check(access.allows(folder, writing = true, restoringOwner) && folder.mkdir())
			}
		}
		return publish(original, restore = stored, restoringOwner = restoringOwner) {}
	}

	private suspend fun publish(
		requested: File,
		inputs: List<DiskItem> = emptyList(),
		move: DiskItem? = null,
		direct: Boolean = false,
		restore: File? = null,
		restoringOwner: Boolean = false,
		allowLeavingDownloads: Boolean = false,
		prepare: suspend (File) -> Unit,
	): Boolean {
		check(access.allows(requested, writing = true, restoringOwner))
		val parent = requireNotNull(requested.parentFile)
		if (restoringOwner) check(parent.isDirectory) else check(access.item(parent).directory)
		require(inputs.none { it.directory && parent.under(it.file) })
		var target = requested
		var existing: DiskItem? = null
		if (target.exists()) {
			val previous = access.item(target)
			when (conflict(target)) {
				Collision.SKIP -> return false
				Collision.REPLACE -> {
					require(inputs.none { it.file.under(target) })
					access.walk(previous) {}
					existing = previous
				}
				Collision.KEEP_BOTH -> {
					val suffix = if (previous.directory || requested.extension.isEmpty()) "" else ".${requested.extension}"
					val stem = requested.name.removeSuffix(suffix)
					var number = 1
					do {
						currentCoroutineContext().ensureActive()
						target = parent.child("$stem (${number++})$suffix")
						check(access.allows(target, writing = true))
					} while (target.exists())
				}
			}
		}
		check(move == null || allowLeavingDownloads || !access.leavesDownloads(move.file, target))
		val stage = restore ?: if (direct) requireNotNull(move).file else File(parent, TEMP + UUID.randomUUID())
		try {
			prepare(stage)
			if (stage.isDirectory) {
				// A harmless source name can become a protected path at its destination.
				Files.walk(stage.toPath()).use { paths ->
					for (path in paths.iterator()) {
						currentCoroutineContext().ensureActive()
						check(!Files.isSymbolicLink(path))
						val output = target.toPath().resolve(stage.toPath().relativize(path)).toFile()
						check(access.allows(output, writing = true, restoringOwner))
					}
				}
			}
			val backup = existing?.let { Change(it.file, null, access.trashPath(it.file), backup = true) }
			val change = Change(move?.file, target, if (!direct && move != null) access.trashPath(move.file) else null,
				restored = restore, restoredFrom = requested.takeIf { restore != null }, stage = stage)
			if (backup != null) before(backup)
			before(change)
			currentCoroutineContext().ensureActive()
			commit {
				check(access.allows(target, writing = true, restoringOwner))
				move?.let { access.verify(it, writing = true) }
				if (backup != null) {
					access.verify(requireNotNull(existing), writing = true)
					rename(target, requireNotNull(backup.trashed))
				}
				try {
					rename(stage, target)
				} catch (e: Exception) {
					if (backup != null) rename(requireNotNull(backup.trashed), target)
					throw e
				}
				published()
				if (change.trashed != null) {
					access.verify(requireNotNull(move), writing = true)
					rename(move.file, change.trashed)
				}
			}
			withContext(NonCancellable) {
				if (backup != null) after(backup)
				after(change)
			}
			return true
		} finally {
			if (!direct && restore == null && stage.exists() && stage.canonicalFile == stage) {
				Files.walk(stage.toPath()).use { paths ->
					paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
				}
			}
		}
	}

	private fun rename(from: File, to: File) {
		access.checkStorage()
		check(from.canonicalFile == from && to.canonicalFile == to && !Files.exists(to.toPath(), NOFOLLOW_LINKS))
		// Same-volume rename only; never fall back to recursive copy-and-delete here.
		check(renameFile(from, to))
	}
}
