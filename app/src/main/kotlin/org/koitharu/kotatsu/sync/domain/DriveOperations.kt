package org.koitharu.kotatsu.sync.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.sync.data.GoogleDriveApi
import org.koitharu.kotatsu.sync.data.SyncSettings

internal sealed interface DriveDeletion {
	data object Deleted : DriveDeletion
	data object Unverified : DriveDeletion
	data object SignInRequired : DriveDeletion
	data class Remaining(val count: Int) : DriveDeletion
}

internal class DriveOperations(private val api: GoogleDriveApi, private val settings: SyncSettings) {
	private val syncMutex = Mutex()
	val isDeleting = MutableStateFlow(false)

	// Coalesce overlapping sync requests as before. Never queue a write behind a deletion.
	suspend fun sync(block: suspend () -> SyncResult): SyncResult {
		if (isDeleting.value) return SyncResult.Error(null, retryable = false)
		if (!syncMutex.tryLock()) return SyncResult.Success
		return try {
			block()
		} finally {
			syncMutex.unlock()
		}
	}

	// Wait for an active upload, then hold the same lock through verification and local reset.
	suspend fun delete(accessToken: suspend () -> String): DriveDeletion {
		if (!isDeleting.compareAndSet(false, true)) return DriveDeletion.Unverified
		return try {
			syncMutex.withLock { deleteLocked(accessToken()) }
		} catch (e: CancellationException) {
			throw e
		} catch (_: SyncSignInRequiredException) {
			DriveDeletion.SignInRequired
		} catch (_: Exception) {
			// Drive errors can contain account details or file identifiers.
			DriveDeletion.Unverified
		} finally {
			isDeleting.value = false
		}
	}

	private suspend fun deleteLocked(token: String): DriveDeletion {
		var failed = false
		for (file in api.findSyncFiles(token)) {
			try {
				api.delete(token, file.id)
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				failed = true
			}
		}
		val remaining = api.findSyncFiles(token).size
		currentCoroutineContext().ensureActive()
		if (remaining > 0) return DriveDeletion.Remaining(remaining)
		if (failed) return DriveDeletion.Unverified
		settings.resetDeletedSnapshot()
		return DriveDeletion.Deleted
	}
}
