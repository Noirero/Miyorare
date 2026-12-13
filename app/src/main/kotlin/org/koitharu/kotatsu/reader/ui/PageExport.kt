package org.koitharu.kotatsu.reader.ui

import kotlinx.coroutines.CancellationException
import java.io.File

internal inline fun <T, R> savePageBatch(
	tasks: Collection<T>,
	failure: (List<R>, Exception) -> Exception,
	save: (T) -> R,
): List<R> {
	val saved = ArrayList<R>(tasks.size)
	try {
		tasks.mapTo(saved, save)
	} catch (e: CancellationException) {
		throw e
	} catch (e: Exception) {
		throw failure(saved, e)
	}
	return saved
}

internal inline fun savePickerPage(directory: File, name: String, extension: String, copy: (File) -> Unit): File {
	val destination = File.createTempFile("$name-", ".$extension", directory)
	try {
		copy(destination)
		return destination
	} catch (e: Throwable) {
		runCatching { destination.delete() }.onFailure(e::addSuppressed)
		throw e
	}
}
