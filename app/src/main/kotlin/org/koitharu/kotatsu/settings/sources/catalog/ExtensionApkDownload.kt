package org.koitharu.kotatsu.settings.sources.catalog

import okhttp3.Call
import java.io.File
import java.io.IOException

/** The caller owns the APK until the installer finishes. Incomplete files never enter its queue. */
internal fun downloadExtensionApk(call: Call, destination: File) {
	val tmp = File(destination.parentFile, "${destination.name}.tmp")
	try {
		call.execute().use { response ->
			if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
			response.body.byteStream().use { input ->
				tmp.outputStream().buffered().use { output -> input.copyTo(output) }
			}
		}
		if (!tmp.renameTo(destination)) tmp.copyTo(destination, overwrite = true)
	} finally {
		tmp.delete()
	}
}
