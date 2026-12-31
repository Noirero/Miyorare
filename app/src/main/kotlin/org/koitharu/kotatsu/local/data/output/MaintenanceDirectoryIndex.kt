package org.koitharu.kotatsu.local.data.output

import java.io.File
import java.io.IOException

/** One scan only. Names narrow the candidates; verification still decides identity and ownership. */
internal class MaintenanceDirectoryIndex(
	private val root: File? = null,
	private val visible: ((File) -> Boolean)? = null,
) {
	private val directories = HashMap<String, Map<String, List<File>>>()
	private val legacyTitles = HashMap<String, Map<String, List<File>>>()
	private val numbered = HashMap<String, Map<String, List<File>>>()
	private val sources = HashMap<File, List<File>>()

	fun sourceDirectories(folder: File, names: Set<String>): List<File> = sources.getOrPut(folder) {
		if (visible?.invoke(folder) == false) return@getOrPut emptyList()
		val children = folder.listFiles() ?: if (folder.exists()) throw IOException() else return@getOrPut emptyList()
		children.filter { file ->
			names.any { it.equals(file.name, ignoreCase = true) } && visible?.invoke(file) != false && file.isDirectory
		}
	}

	/** Preserve the strict archive resolver's spelling and range. */
	fun numberedCopies(parent: File, names: Set<String>, limit: Int): List<File> {
		if (visible?.invoke(parent) == false) return emptyList()
		val entries = numbered.getOrPut(parent.canonicalPath) {
			val result = HashMap<String, MutableList<File>>()
			for (child in parent.listFiles().orEmpty()) {
				val stem = child.name.removeSuffix(".cbz")
				val base = stem.substringBeforeLast('_', "")
				val suffix = stem.substringAfterLast('_').toIntOrNull() ?: continue
				if (suffix in 1 until limit && stem == "${base}_$suffix") {
					result.getOrPut(base) { ArrayList() }.add(child)
				}
			}
			result
		}
		return names.flatMap { entries[it].orEmpty() }
	}

	fun find(parent: File, bases: Set<String>, normalizeTitle: ((String) -> String)? = null): List<File> {
		if (visible != null) {
			if (normalizeTitle == null && root != null && !parent.toPath().startsWith(root.toPath())) return emptyList()
			if (!visible.invoke(parent)) return emptyList()
		} else if (root != null && !parent.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) return emptyList()
		val key = parent.canonicalPath
		val byName = directories.getOrPut(key) {
			val entries = HashMap<String, MutableList<File>>()
			val children = parent.listFiles()
			if (visible != null && children == null && parent.exists()) throw IOException()
			for (file in children.orEmpty()) {
				if (visible != null && (file.isHidden || !visible.invoke(file))) continue
				val stem = when {
					file.isDirectory -> file.name
					file.extension.lowercase() in extensions -> file.nameWithoutExtension
					else -> continue
				}
				entries.getOrPut(stem) { ArrayList() }.add(file)
				// "Book_2" may be a literal title or a numbered copy of "Book".
				val separator = stem.lastIndexOf('_')
				if (separator >= 0 && (stem.substring(separator + 1).toIntOrNull() ?: 0) > 0) {
					entries.getOrPut(stem.substring(0, separator)) { ArrayList() }.add(file)
				}
			}
			entries
		}
		if (normalizeTitle == null) return bases.flatMap { byName[it].orEmpty() }
		val normalized = legacyTitles.getOrPut(key) {
			val entries = HashMap<String, MutableList<File>>()
			for ((name, files) in byName) {
				val title = normalizeTitle(name)
				if (title.isNotEmpty()) entries.getOrPut(title) { ArrayList() }.addAll(files)
			}
			entries
		}
		return bases.flatMap { normalized[it].orEmpty() }
	}

	private val extensions = setOf("cbz", "zip", "epub", "pdf")
}
