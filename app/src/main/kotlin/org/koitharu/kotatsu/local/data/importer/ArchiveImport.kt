package org.koitharu.kotatsu.local.data.importer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal suspend fun <T> importArchive(
	directory: File,
	name: String,
	prepare: suspend (staging: File, destination: File) -> T,
): T {
	if (name != File(name).name || '\\' in name || name.isBlank() || name == "." || name == "..") {
		throw IOException("Invalid archive name")
	}
	val destination = File(directory, name)
	if (Files.isSymbolicLink(destination.toPath())) throw IOException("Invalid archive destination")
	if (destination.isDirectory && (destination.listFiles()?.isEmpty() != true || !destination.delete())) {
		throw IOException("Import destination is a directory: $destination")
	}
	val staging = File.createTempFile(".archive-", ".importing", directory)
	try {
		val result = prepare(staging, destination)
		currentCoroutineContext().ensureActive()
		// Never truncate or move aside a good book, even if the filesystem rejects atomic replacement.
		Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
		return result
	} finally {
		staging.delete()
	}
}
