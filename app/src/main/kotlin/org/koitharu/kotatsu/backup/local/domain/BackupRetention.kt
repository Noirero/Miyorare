package org.koitharu.kotatsu.backup.local.domain

import kotlinx.coroutines.CancellationException

enum class BackupRetention { COMPLETE, INCOMPLETE, UNVERIFIED }

internal suspend fun <T> trimBackups(
	maxCount: Int,
	saved: T,
	listNewestFirst: suspend () -> List<T>?,
	delete: suspend (T) -> Boolean,
): BackupRetention {
	if (maxCount == Int.MAX_VALUE) return BackupRetention.COMPLETE
	val files = listNewestFirst() ?: return BackupRetention.UNVERIFIED
	// Some providers return an empty or stale listing instead of throwing on a failed query.
	if (saved !in files) return BackupRetention.UNVERIFIED
	var result = BackupRetention.COMPLETE
	for (file in files.drop(maxCount)) {
		val removed = try {
			file != saved && delete(file)
		} catch (e: CancellationException) {
			throw e
		} catch (_: Exception) {
			false
		}
		if (!removed) result = BackupRetention.INCOMPLETE
	}
	return result
}
