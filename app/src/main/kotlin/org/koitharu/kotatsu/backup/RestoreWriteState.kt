package org.koitharu.kotatsu.backup

import androidx.annotation.StringRes
import org.koitharu.kotatsu.R

/** Operation-local evidence; an attempted write alone is not proof of a durable commit. */
class RestoreWriteState {

	@Volatile
	private var writeAttempted = false

	@Volatile
	private var databaseCommitted = false

	internal fun markWriteAttempt() {
		writeAttempted = true
	}

	internal fun markDatabaseCommitted() {
		writeAttempted = true
		databaseCommitted = true
	}

	@get:StringRes
	val interruptionMessageRes: Int?
		get() = when {
			databaseCommitted -> R.string.restore_report_partial_committed
			writeAttempted -> R.string.restore_report_partial_possible
			else -> null
		}
}
