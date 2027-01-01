package org.koitharu.kotatsu.local.data.output

import java.io.File

/** One scan only. Names narrow the candidates; verification still decides identity and ownership. */
internal class MaintenanceDirectoryIndex(private val root: File? = null) {
	private val directories = HashMap<String, Map<String, List<File>>>()

	fun find(parent: File, bases: Set<String>): List<File> {
		if (root != null && !parent.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) return emptyList()
		val byName = directories.getOrPut(parent.canonicalPath) {
			val entries = HashMap<String, MutableList<File>>()
			for (file in parent.listFiles().orEmpty()) {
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
		return bases.flatMap { byName[it].orEmpty() }
	}

	private val extensions = setOf("cbz", "zip", "epub", "pdf")
}
