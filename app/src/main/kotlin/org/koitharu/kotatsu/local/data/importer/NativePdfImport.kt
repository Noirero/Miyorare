package org.koitharu.kotatsu.local.data.importer

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.buffer
import okio.sink
import org.koitharu.kotatsu.core.util.ext.openSource
import org.koitharu.kotatsu.core.util.ext.writeAllCancellable
import org.koitharu.kotatsu.local.data.hasPdfExtension
import org.koitharu.kotatsu.local.data.input.LocalPdfCache
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

internal object NativePdfImport {

	fun child(directory: File, name: String): File {
		require(name.isNotBlank() && !name.startsWith('.') && '/' !in name && '\\' !in name) {
			"Invalid import name"
		}
		return File(directory, name)
	}

	suspend fun copy(resolver: ContentResolver, uri: Uri, directory: File, name: String): File {
		require(hasPdfExtension(name)) { "Select a PDF file" }
		val destination = child(directory, name)
		val staging = File.createTempFile(".pdf-", ".importing", directory)
		try {
			val length = if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
				resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
					val index = cursor.getColumnIndex(OpenableColumns.SIZE)
					if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) cursor.getLong(index) else null
				}
			} else null
			resolver.openSource(uri).use { source ->
				staging.sink().buffer().use { it.writeAllCancellable(source) }
			}
			if (length != null && length >= 0 && staging.length() != length) throw IOException("Incomplete PDF copy")
			try {
				LocalPdfCache.validateDocument(staging)
			} catch (e: SecurityException) {
				throw IOException("Password-protected PDFs cannot be opened", e)
			} catch (e: IOException) {
				throw IOException("This PDF is damaged or cannot be opened", e)
			}
			publish(staging, destination)
			return destination
		} finally {
			staging.delete()
		}
	}

	suspend fun publish(staging: File, destination: File) {
		val context = currentCoroutineContext()
		synchronized(this) {
			context.ensureActive()
			// Stage on the destination filesystem. Keep any existing book on a name collision.
			try {
				Files.move(staging.toPath(), destination.toPath())
			} catch (e: FileAlreadyExistsException) {
				throw IOException("An imported book already has this name", e)
			}
		}
	}
}
