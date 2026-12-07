package org.koitharu.kotatsu.local.data

import java.io.File

/** A single observation of registered roots and their current accessibility. */
internal class LocalIndexRoots(
	val configured: Set<File>,
	val readable: Set<File>,
) {
	private val bySpecificity = configured.map { root ->
		root to root.absoluteFile.normalize().path.trimEnd(File.separatorChar)
	}.sortedByDescending { it.second.length }

	// A readable ancestor must not authorize removal under an unavailable nested root.
	fun rootFor(file: File): File? {
		val path = file.absoluteFile.normalize().path
		return bySpecificity.firstOrNull { (_, root) ->
			path == root || path.startsWith(root + File.separator)
		}?.first
	}

	fun isReadablePath(file: File): Boolean = rootFor(file)?.let { it in readable } == true

	/** Keep only still-registered roots not reliably covered by this rebuild. */
	fun preservationRoots(scanStart: LocalIndexRoots, failedRoots: Set<File>): Set<File> =
		configured.filterTo(LinkedHashSet()) { root ->
			root !in readable || root !in scanStart.readable || root in failedRoots
		}
}
