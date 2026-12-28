package org.koitharu.kotatsu.local.files

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files

internal data class FolderAnalysis(
	val files: Long,
	val folders: Long,
	val byKind: Map<FileKind, Long>,
	val largest: List<DiskItem>,
	val possibleCopies: List<Pair<File, File>>,
	val limitedCopies: Boolean,
	val partial: Boolean,
) {
	val bytes get() = byKind.values.sum()
}

/** Keep at most one stream per level and bound retained names and examples. */
internal suspend fun FileAccess.analyze(folder: File, hidden: Boolean): FolderAnalysis {
	val context = currentCoroutineContext()
	var files = 0L
	var folders = 0L
	val byKind = mutableMapOf<FileKind, Long>()
	val largest = ArrayList<DiskItem>(6)
	val names = HashMap<Pair<String, Long>, File>()
	val copies = mutableListOf<Pair<File, File>>()
	var limited = false
	var partial = false

	fun count(item: DiskItem) {
		files++
		byKind[item.kind] = byKind.getOrDefault(item.kind, 0L) + item.size
		if (largest.size < 5 || item.size > largest.last().size) {
			largest.add(item)
			largest.sortByDescending { it.size }
			if (largest.size > 5) largest.removeAt(5)
		}
		val key = item.file.name to item.size
		val first = names[key]
		when {
			first != null && copies.size < 5 -> copies.add(first to item.file)
			first == null && names.size < 4096 -> names[key] = item.file
			else -> limited = true
		}
	}

	fun scan(dir: File, depth: Int) {
		context.ensureActive()
		if (depth >= 64) {
			partial = true
			return
		}
		try {
			if (!allows(dir) { partial = true }) {
				if (depth == 0) throw IOException("Folder unavailable")
				return
			}
			val before = stat(dir)
			if (!before.directory) throw IOException("Folder unavailable")
			Files.newDirectoryStream(dir.toPath()).use { children ->
				for (path in children) {
					context.ensureActive()
					val file = path.toFile()
					if (!hidden && file.name.startsWith('.')) continue
					try {
						if (!allows(file) { partial = true }) continue
						val entry = stat(file)
						if (entry.directory) {
							folders++
							scan(file, depth + 1)
						} else count(entry)
					} catch (_: IOException) {
						partial = true
					} catch (_: SecurityException) {
						partial = true
					}
				}
			}
			if (stat(dir) != before) partial = true
		} catch (e: IOException) {
			if (depth == 0) throw e
			partial = true
		} catch (e: DirectoryIteratorException) {
			if (depth == 0 && files == 0L && folders == 0L) throw e
			partial = true
		} catch (e: SecurityException) {
			if (depth == 0) throw e
			partial = true
		}
	}
	checkStorage()
	check(allows(folder))
	scan(folder, 0)
	context.ensureActive()
	checkStorage()
	return FolderAnalysis(files, folders, byKind, largest, copies, limited, partial)
}
