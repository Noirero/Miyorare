package org.koitharu.kotatsu.local.files

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes

internal enum class FileKind {
	ALL, IMAGE, VIDEO, AUDIO, DOCUMENT, ARCHIVE, APK, OTHER;

	companion object {
		fun of(file: File) = when (file.extension.lowercase()) {
			"jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "svg" -> IMAGE
			"mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "mpeg" -> VIDEO
			"mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "amr" -> AUDIO
			"pdf", "txt", "md", "log", "json", "xml", "csv", "html", "epub", "rtf",
			"doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt" -> DOCUMENT
			"zip", "cbz", "rar", "cbr", "7z", "tar", "gz", "bz2", "xz" -> ARCHIVE
			"apk", "apks", "xapk" -> APK
			else -> OTHER
		}
	}
}

internal enum class FileOrder { NAME, DATE, SIZE, TYPE }

internal fun File.navigationParent(root: File?): File? =
	parentFile?.takeIf { root != null && it.under(root) }

internal fun File.relativeParent(root: File): String =
	requireNotNull(parentFile).relativeTo(root).path.ifEmpty { "." }

internal fun File.relocated(source: File, target: File?): File? = when {
	this == source -> target
	startsWith(source) -> target?.resolve(relativeTo(source))
	else -> this
}

internal data class DiskItem(
	val file: File,
	val directory: Boolean,
	val size: Long,
	val modified: Long,
	val identity: String?,
) {
	val kind = if (directory) FileKind.ALL else FileKind.of(file)
}

internal fun File.under(parent: File): Boolean =
	path.equals(parent.path, true) || path.startsWith(parent.path.trimEnd('/') + "/", true)

internal fun File.child(name: String): File {
	require(name.isNotBlank() && name != "." && name != ".." && name.none { it in "/\\\u0000" })
	return File(this, name)
}

internal const val BIN = ".miyorare-trash"
internal const val TEMP = ".miyorare-stage-"

/** Only canonical mounted volumes are entry points. Hidden-file mode never overrides isolation. */
internal class FileAccess(
	val volumes: List<File>,
	denied: Set<File> = emptySet(),
	private val sharedDownloads: Set<File> = emptySet(),
	normalOwners: Set<File> = emptySet(),
	fixedRoots: Set<File> = emptySet(),
	private val privateIds: Set<Long> = emptySet(),
	private val pathId: (String) -> Long? = { null },
	val primary: File? = null,
	private val downloads: Set<File> = emptySet(),
	private val volumeIds: Map<File, String> = emptyMap(),
	internal val aliases: Set<String> = emptySet(),
	private val storageCurrent: () -> Boolean = { true },
	private val current: () -> Boolean = { true },
) {
	// The cost per row should depend on path depth, not the size of the favourites database.
	private val protectedPaths = denied.mapTo(HashSet()) { it.path.lowercase() }
	private val owners = normalOwners.mapTo(HashSet()) { it.path }
	private val ownerPaths = owners.mapTo(HashSet()) { it.lowercase() }
	private val ownerParents = normalOwners.flatMapTo(HashSet()) { file ->
		generateSequence(file.parentFile) { it.parentFile }.map { it.path }
	}
	private val immutable = (denied + fixedRoots).flatMapTo(HashSet()) { file ->
		generateSequence(file) { it.parentFile }.map { it.path.lowercase() }
	}

	fun volume(file: File) = volumes.first { file.under(it) }
	fun volumeId(file: File) = volumeIds[volume(file)]
	fun hasOwner(file: File) = generateSequence(file) { it.parentFile }.any { it.path.lowercase() in ownerPaths }

	fun leavesDownloads(source: File, target: File): Boolean =
		downloads.any { root ->
			(source.under(root) || root.under(source)) && !target.startsWith(root)
		}

	fun checkCurrent() {
		check(current())
	}

	fun checkStorage() {
		checkCurrent()
		checkMounted()
	}

	fun checkMounted() = check(storageCurrent()) { "Storage changed" }

	fun isPrivate(id: Long?): Boolean = id != null && id in privateIds

	fun insideSharedDownloads(file: File) = sharedDownloads.any { file.under(it) }

	fun managed(file: File) = downloads.any { file.under(it) } || insideSharedDownloads(file)

	fun allows(file: File, writing: Boolean = false, restoringOwner: Boolean = false, onUnreadable: () -> Unit = {}): Boolean {
		checkCurrent()
		val root = volumes.firstOrNull { file.under(it) } ?: return false
		if (file.under(File(root, "Android/data")) || file.under(File(root, "Android/obb"))) return false
		if (writing && (file == root || file.path.lowercase() in immutable)) return false
		return allowsLocation(file, writing, restoringOwner, onUnreadable)
	}

	// A SAF grant or an app-owned directory supplies its own read boundary, never write authority.
	fun allowsLocation(file: File, writing: Boolean = false, restoringOwner: Boolean = false, onUnreadable: () -> Unit = {}): Boolean {
		checkCurrent()
		if (!file.isAbsolute || file.normalize() != file) return false
		if (file.path.split('/').any { it.equals(BIN, true) || it.startsWith(TEMP, true) }) return false
		var owned = false
		var part = file.path
		while (part.isNotEmpty()) {
			if (part.lowercase() in protectedPaths || (privateIds.isNotEmpty() && isPrivate(pathId(part)))) return false
			if (part in owners) owned = true
			part = part.substringBeforeLast('/', "")
		}
		if (!restoringOwner && !owned && insideSharedDownloads(file) &&
			(writing || file.path !in ownerParents)) return false
		return try {
			file.canonicalFile == file && !Files.isSymbolicLink(file.toPath())
		} catch (_: IOException) {
			onUnreadable()
			false
		}
	}

	fun item(file: File): DiskItem {
		check(allows(file))
		return stat(file)
	}

	internal fun stat(file: File): DiskItem {
		val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
		if (!attrs.isRegularFile && !attrs.isDirectory) throw IOException("Unsupported file type")
		return DiskItem(file, attrs.isDirectory, if (attrs.isDirectory) 0 else attrs.size(),
			attrs.lastModifiedTime().toMillis(), attrs.fileKey()?.toString())
	}

	fun verify(item: DiskItem, writing: Boolean = false) {
		check(allows(item.file, writing) && stat(item.file) == item)
	}

	/** Traversal for a transfer is strict: never silently copy a subset or move a protected child. */
	suspend fun walk(start: DiskItem, visit: suspend (DiskItem) -> Unit) {
		val stack = ArrayDeque<DiskItem>()
		stack.add(start)
		while (stack.isNotEmpty()) {
			currentCoroutineContext().ensureActive()
			val next = stack.removeLast()
			verify(next)
			visit(next)
			if (next.directory) {
				Files.newDirectoryStream(next.file.toPath()).use { children ->
					for (child in children) {
						currentCoroutineContext().ensureActive()
						stack.add(item(child.toFile()))
					}
				}
			}
		}
	}

	suspend fun list(
		folder: File,
		query: String = "",
		kind: FileKind = FileKind.ALL,
		order: FileOrder = FileOrder.NAME,
		hidden: Boolean = false,
		onUnreadable: () -> Unit = {},
	): List<DiskItem> {
		val context = currentCoroutineContext()
		val pending = ArrayDeque<File>()
		val result = ArrayList<DiskItem>()
		pending.add(folder)
		while (pending.isNotEmpty()) {
			context.ensureActive()
			val dir = pending.removeLast()
			try {
				check(item(dir).directory)
				Files.newDirectoryStream(dir.toPath()).use { children ->
					for (path in children) {
						context.ensureActive()
						val file = path.toFile()
						if ((!hidden && file.name.startsWith('.')) || !allows(file)) continue
						val entry = try {
							stat(file)
						} catch (_: java.nio.file.NoSuchFileException) {
							continue
						} catch (_: IOException) {
							onUnreadable()
							continue
						}
						if (query.isNotBlank() && entry.directory) pending.add(file)
						if ((kind == FileKind.ALL || entry.kind == kind) && file.name.contains(query, true)) {
							result.add(entry)
						}
					}
				}
			} catch (e: IOException) {
				if (dir == folder) throw e
				onUnreadable()
			}
		}
		result.sortWith(order.comparator())
		return result
	}
}

internal fun FileOrder.comparator(): Comparator<DiskItem> {
	val foldersFirst = compareByDescending<DiskItem> { it.directory }
	return when (this) {
		FileOrder.NAME -> foldersFirst
		FileOrder.DATE -> foldersFirst.thenByDescending { it.modified }
		FileOrder.SIZE -> foldersFirst.thenByDescending { it.size }
		FileOrder.TYPE -> foldersFirst.thenBy { it.file.extension.lowercase() }
	}.thenBy(String.CASE_INSENSITIVE_ORDER) { it.file.name }.thenBy { it.file.path }
}
