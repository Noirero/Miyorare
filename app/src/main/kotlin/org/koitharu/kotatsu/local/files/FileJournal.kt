package org.koitharu.kotatsu.local.files

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.local.data.index.DownloadPathAlias
import org.koitharu.kotatsu.local.data.index.FileReference
import org.koitharu.kotatsu.parsers.util.longHashCode
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID

internal data class TreeProof(val digest: String, val bytes: Long)

// Reservation only: a crash before fileKey is recorded never authorizes deleting any file.
internal const val UNBOUND_STAGE = "unbound"

internal fun textProof(bytes: ByteArray): TreeProof {
	val digest = MessageDigest.getInstance("SHA-256")
	digest.update("\u0000${bytes.size}\u0000".toByteArray())
	return TreeProof(digest.digest(bytes).joinToString("") { "%02x".format(it) }, bytes.size.toLong())
}

/** Bind a rename to the actual tree, independent of its final name or mount's inode numbering. */
internal suspend fun treeProof(root: File, checkPath: (File) -> Unit): TreeProof {
	val digest = MessageDigest.getInstance("SHA-256")
	val buffer = ByteArray(64 * 1024)
	val context = currentCoroutineContext()
	var bytes = 0L
	val stack = ArrayDeque<File>()
	stack.add(root)
	while (stack.isNotEmpty()) {
		context.ensureActive()
		val file = stack.removeLast()
		checkPath(file)
		check(file.canonicalFile == file)
		val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
		check(attrs.isDirectory || attrs.isRegularFile)
		val size = if (attrs.isDirectory) -1L else attrs.size()
		digest.update("${file.relativeTo(root).path}\u0000$size\u0000".toByteArray())
		if (attrs.isDirectory) {
			stack.addAll(checkNotNull(file.listFiles()).sortedBy { it.name })
		} else {
			Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { input ->
				var read = 0L
				while (true) {
					context.ensureActive()
					val n = input.read(buffer)
					if (n < 0) break
					digest.update(buffer, 0, n)
					read += n
				}
				check(read == size)
				bytes += read
			}
		}
	}
	return TreeProof(digest.digest().joinToString("") { "%02x".format(it) }, bytes)
}

internal data class FileRecord(
	val change: Change,
	val refs: List<FileReference>,
	val proof: TreeProof?,
	val recordedAt: Long = System.currentTimeMillis(),
	val books: List<MoveBook> = emptyList(),
	val editVolume: String? = null,
	val stageKey: String? = null,
) {
	val original get() = requireNotNull(change.source)
	val stored get() = requireNotNull(change.trashed)
	val owned get() = refs.any { it.kind == FileReference.Kind.NORMAL &&
		(change.source ?: change.restoredFrom)?.under(File(it.path)) == true }

	fun visible(access: FileAccess): Boolean {
		val source = change.source ?: return false
		val stored = change.trashed ?: return false
		if (stageKey != null || (editVolume != null && editVolume != access.volumeId(source))) return false
		return books.none { book ->
			access.isPrivate(book.id) || access.isPrivate(book.file.relocated(source, change.target)?.path?.longHashCode())
		} &&
			refs.none { access.isPrivate(it.id) || access.isPrivate(it.alias?.localMangaId) } &&
			access.allows(source, writing = true, restoringOwner = owned) &&
			stored.parentFile == File(access.volume(source), BIN) && stored.canonicalFile == stored &&
			stored.exists() && UUID.fromString(stored.name).toString() == stored.name
	}
}

/** Prepared before the first rename. Only the internal record changes phase during recovery. */
internal class FileJournal(private val directory: File) {
	companion object {
		fun directory(context: android.content.Context) = File(context.noBackupFilesDir, "device-file-trash")
	}

	fun pendingIds(): Set<Long> = pending { error("Cannot verify pending operations") }.flatMapTo(HashSet()) { file ->
		read(file).refs.flatMap { listOfNotNull(it.id, it.alias?.localMangaId) }
	}

	fun prepare(record: FileRecord): File {
		check(directory.isDirectory || directory.mkdirs())
		val change = record.change
		val refs = JSONArray()
		for (ref in record.refs) refs.put(JSONObject().put("kind", ref.kind.name)
			.put("id", ref.id).put("path", ref.path).put("alias", ref.alias?.serialize()))
		val data = JSONObject().put("original", change.source?.path).put("stored", change.trashed?.path)
			.put("recordedAt", record.recordedAt)
			.put("books", JSONArray(record.books.map { it.toJson() }))
			.put("target", change.target?.path).put("restored", change.restored?.path)
			.put("restoredFrom", change.restoredFrom?.path).put("stage", change.stage?.path)
			.put("backup", change.backup).put("refs", refs)
			.put("editVolume", record.editVolume).put("stageKey", record.stageKey)
			.put("digest", requireNotNull(record.proof).digest).put("bytes", record.proof.bytes)
		val id = change.trashed?.name ?: UUID.randomUUID().toString()
		val output = File(directory, "$id.op")
		val temp = File(directory, "$id.pending")
		temp.outputStream().use {
			it.write(data.toString().toByteArray())
			it.fd.sync()
		}
		check(temp.renameTo(output))
		return output
	}

	fun read(file: File): FileRecord {
		val data = JSONObject(file.readText())
		fun path(key: String) = if (data.isNull(key)) null else File(data.getString(key))
		val change = Change(path("original"), path("target"), path("stored"), path("restored"),
			path("restoredFrom"), path("stage"), data.optBoolean("backup"))
		val refs = data.getJSONArray("refs")
		val proof = if (data.has("digest")) TreeProof(data.getString("digest"), data.getLong("bytes")) else null
		val books = data.optJSONArray("books") ?: JSONArray()
		return FileRecord(change, List(refs.length()) {
			val ref = refs.getJSONObject(it)
			FileReference(FileReference.Kind.valueOf(ref.getString("kind")), ref.getLong("id"),
				ref.getString("path"), DownloadPathAlias.parse(ref.optString("alias")))
		}, proof, data.optLong("recordedAt", file.lastModified()),
			List(books.length()) { MoveBook.read(books.getJSONObject(it)) },
			data.optString("editVolume").ifEmpty { null }, data.optString("stageKey").ifEmpty { null })
	}

	fun entries(unavailable: () -> Unit = {}): List<File> {
		val files = directory.listFiles()
		if (files == null && !Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) unavailable()
		return files.orEmpty().filter { it.extension in setOf("", "op", "published") }
			.sortedBy { it.lastModified() }
	}

	fun pending(unavailable: () -> Unit = {}) = entries(unavailable).filter { it.extension.isNotEmpty() }

	fun protectsText(file: File): Boolean? = try {
		pending { error("Cannot verify pending operations") }.any { pending ->
			val change = read(pending).change
			listOfNotNull(change.source, change.target, change.restoredFrom).any { file.under(it) }
		}
	} catch (_: Exception) {
		null
	}

	fun find(stored: File): File = entries().single { it.nameWithoutExtension == stored.name }

	fun published(file: File): File {
		if (file.extension == "published") return file
		val confirmed = File(directory, "${file.nameWithoutExtension}.published")
		check(file.renameTo(confirmed))
		return confirmed
	}

	fun finish(file: File, change: Change) {
		change.restored?.let { restored ->
			entries().singleOrNull { it.nameWithoutExtension == restored.name }?.let { check(it.delete()) }
		}
		if (change.trashed == null) check(file.delete())
		else check(file.renameTo(File(directory, change.trashed.name)))
	}
}
