package org.koitharu.kotatsu.download.domain.maintenance

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koitharu.kotatsu.local.data.LocalDownloadScanner
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException

/** Per-run work list only. Destination history still governs ownership, including offline roots. */
internal class MaintenanceLocations(private val onUnavailable: (File) -> Unit = {}) {
	val roots = LinkedHashSet<File>()
	val unavailable = LinkedHashSet<File>()

	private fun failed(location: File) {
		if (unavailable.add(location)) onUnavailable(location)
	}

	suspend fun discover(configured: Collection<File>): MutableMap<String, File> {
		val files = LinkedHashMap<String, File>()
		val seen = HashSet<File>()
		for (root in configured) {
			currentCoroutineContext().ensureActive()
			read(root) {
				val canonical = root.canonicalFile
				if (!seen.add(canonical)) return@read
				val found = LocalDownloadScanner.scan(listOf(root), ::failed)
				if (root in unavailable) return@read
				for (file in found) files.putIfAbsent(file.canonicalPath, file)
				roots.add(canonical)
			}
		}
		return files
	}

	suspend inline fun <T> read(location: File, block: () -> T): T? = try {
		block()
	} catch (error: Exception) {
		// A cancelled operation may belong to a single location. Never swallow caller cancellation.
		currentCoroutineContext().ensureActive()
		if (error !is IOException && error !is SecurityException &&
			error !is DirectoryIteratorException && error !is CancellationException) throw error
		failed(location)
		null
	}
}
