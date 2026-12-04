package org.koitharu.kotatsu.mihon.model

import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants

/**
 * Transient identity of an observed regular APK file. Detects the installer's staged/rename
 * replacement even when package, path, version and signer are unchanged. Not a content digest,
 * trust decision or a lock against a later external filesystem mutation.
 */
data class MihonApkProvenance(
	val path: String,
	val device: Long,
	val inode: Long,
	val size: Long,
	val modifiedSeconds: Long,
	val changedSeconds: Long,
	val modifiedNanos: Long?,
	val changedNanos: Long?,
) {
	internal fun verifiedAt(path: String?): MihonApkProvenance? =
		takeIf { it == capture(path) }

	companion object {
		/** Metadata only. Failure is unknown; existing loader admission remains unchanged. */
		internal fun capture(path: String?): MihonApkProvenance? {
			if (path.isNullOrBlank()) return null
			return try {
				val stat = Os.stat(path)
				if (!OsConstants.S_ISREG(stat.st_mode)) return null
				MihonApkProvenance(
					path, stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime, stat.st_ctime,
					if (Build.VERSION.SDK_INT >= 27) stat.st_mtim.tv_nsec else null,
					if (Build.VERSION.SDK_INT >= 27) stat.st_ctim.tv_nsec else null,
				)
			} catch (_: ErrnoException) {
				null
			} catch (_: SecurityException) {
				null
			}
		}
	}
}
