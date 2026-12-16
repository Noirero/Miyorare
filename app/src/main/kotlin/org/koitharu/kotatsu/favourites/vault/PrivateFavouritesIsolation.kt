package org.koitharu.kotatsu.favourites.vault

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import org.koitharu.kotatsu.core.db.MangaDatabase

/**
 * Database-backed switch for the exceptional "keep it in Private, but remove all isolation" mode.
 *
 * The marker is stored as an internal favourite-category row with an impossible user-facing space
 * value, so it survives process restarts while staying out of Normal/Private category lists, local
 * backup category exports, and cloud category sync. App-wide privacy filters can cheaply test the
 * same marker from SQL without depending on SharedPreferences or DI.
 */
object PrivateFavouritesIsolation {

	const val DISABLED_MARKER_CATEGORY_ID = -2_147_483_000
	const val DISABLED_MARKER_SPACE = -1
	const val DISABLED_MARKER_EXISTS_SQL =
		"EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode " +
			"WHERE private_isolation_mode.category_id = -2147483000 " +
			"AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)"

	// Search consumes this process-local transition barrier in addition to the durable SQL marker.
	// It is not a replacement for the marker or a grant of visibility.
	internal data class SearchRevision(val generation: Long = 0, val mutations: Int = 0)
	private val revisionLock = Any()
	private val revisionState = MutableStateFlow(SearchRevision())
	internal val searchRevision = revisionState.asStateFlow()

	// An ordinary Normal edit retires actions, not the proof that existing cards are public.
	private val editState = MutableStateFlow(SearchRevision())
	internal val normalEdits = editState.asStateFlow()

	internal fun <T : Any> observeDiscovery(
		read: (SearchRevision, SearchRevision) -> Flow<T?>,
	): Flow<T?> = searchRevision.flatMapLatest { revision ->
		if (revision.mutations != 0) flowOf(null) else normalEdits.flatMapLatest { edit ->
			if (edit.mutations != 0) emptyFlow() else read(revision, edit)
		}.onStart { emit(null) }
	}

	private fun beginSearchVisibilityMutation() = synchronized(revisionLock) {
		val old = revisionState.value
		revisionState.value = SearchRevision(old.generation + 1, old.mutations + 1)
	}

	private fun endSearchVisibilityMutation() = synchronized(revisionLock) {
		val old = revisionState.value
		revisionState.value = SearchRevision(old.generation + 1, old.mutations - 1)
	}

	internal suspend fun <T> withSearchVisibilityMutation(block: suspend () -> T): T {
		beginSearchVisibilityMutation()
		return try {
			block()
		} finally {
			endSearchVisibilityMutation()
		}
	}

	// Decide under the owning transaction, but keep the barrier until the transaction exits.
	// The callback is used sequentially by the owning operation before changing visibility.
	internal suspend fun <T> withConditionalSearchVisibilityMutation(block: suspend (() -> Unit) -> T): T {
		var started = false
		return try {
			block {
				if (!started) {
					beginSearchVisibilityMutation()
					started = true
				}
			}
		} finally {
			if (started) endSearchVisibilityMutation()
		}
	}

	internal suspend fun <T> withSearchVisibilityTransaction(
		database: MangaDatabase,
		block: suspend () -> T,
	): T = withSearchVisibilityMutation { database.withTransaction { block() } }

	internal class TransactionMutation(private val begin: () -> Unit) {
		private var editing = false

		operator fun invoke() = begin()

		fun normalEdit() {
			if (editing) return
			editing = true
			editState.update { SearchRevision(it.generation + 1, it.mutations + 1) }
		}

		fun finish() {
			if (editing) editState.update { SearchRevision(it.generation + 1, it.mutations - 1) }
		}
	}

	internal suspend fun <T> withConditionalSearchVisibilityTransaction(
		database: MangaDatabase,
		block: suspend (TransactionMutation) -> T,
	): T = withConditionalSearchVisibilityMutation { begin ->
		val mutation = TransactionMutation(begin)
		try {
			database.withTransaction { block(mutation) }
		} finally {
			mutation.finish()
		}
	}

	internal fun <T> withSearchVisibilityMutationSync(block: () -> T): T {
		beginSearchVisibilityMutation()
		return try {
			block()
		} finally {
			endSearchVisibilityMutation()
		}
	}

	internal fun publishIfCurrent(revision: SearchRevision, block: () -> Unit): Boolean =
		synchronized(revisionLock) {
			if (revision.mutations != 0 || revisionState.value != revision) return@synchronized false
			block()
			true
		}

	suspend fun setDisabled(database: MangaDatabase, disabled: Boolean) {
		withSearchVisibilityTransaction(database) {
			setDisabledInCurrentTransaction(database, disabled)
		}
	}

	fun setDisabledInCurrentTransaction(database: MangaDatabase, disabled: Boolean) {
		val db = database.openHelper.writableDatabase
		if (disabled) {
			db.execSQL(
				"""
				INSERT OR REPLACE INTO favourite_categories
					(category_id, created_at, sort_key, title, `order`, `track`, download_new_chapters, show_in_lib, deleted_at, space)
				VALUES
					($DISABLED_MARKER_CATEGORY_ID, 0, 0, '__miyorare_private_isolation_disabled__', 'ALPHABETIC', 0, 0, 0, 0, $DISABLED_MARKER_SPACE)
				""".trimIndent(),
			)
		} else {
			db.execSQL(
				"DELETE FROM favourite_categories WHERE category_id = $DISABLED_MARKER_CATEGORY_ID AND space = $DISABLED_MARKER_SPACE",
			)
		}
	}

	fun isDisabled(database: MangaDatabase): Boolean {
		val query = "SELECT CASE WHEN $DISABLED_MARKER_EXISTS_SQL THEN 1 ELSE 0 END"
		return database.openHelper.readableDatabase.query(query).use { cursor ->
			cursor.moveToFirst() && cursor.getInt(0) != 0
		}
	}
}
