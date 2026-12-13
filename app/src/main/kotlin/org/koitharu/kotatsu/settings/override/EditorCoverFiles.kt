package org.koitharu.kotatsu.settings.override

import java.io.File

internal fun copyEditorCover(directory: File, mangaId: Long, extension: String?, write: (File) -> Unit): File {
	val suffix = extension?.takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }?.let { ".$it" }.orEmpty()
	val file = File.createTempFile("edit_${mangaId}_", suffix, directory)
	try {
		write(file)
		return file
	} catch (e: Throwable) {
		file.delete()
		throw e
	}
}

// Legacy URI hashes may be shared; restored covers have their own lifecycle.
internal fun File.isEditorCover(directory: File, mangaId: Long): Boolean =
	name.startsWith("edit_${mangaId}_") && canonicalFile == File(directory.canonicalFile, name) && isFile
