package org.koitharu.kotatsu.favourites.domain

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Navigation only. The database owns all assignments. Keys also survive restore ID remapping.
 * One selection is kept per space, shared by both content types. The pre-unification per-type
 * MANGA key is still read as a fallback and migrated to the unified key on the next write; the
 * legacy NOVEL key is abandoned.
 */
@Singleton
class FavouriteSetSelectionStore @Inject constructor(
	@ApplicationContext context: Context,
	private val repository: FavouritesRepository,
) {
	private val prefs = context.getSharedPreferences("favourite_set_navigation", Context.MODE_PRIVATE)
	private val revision = MutableStateFlow(0L)
	private val selectionLock = Any()

	fun select(set: FavouriteCategorySetEntity, space: FavouriteSpace, type: FavouriteContentType) = synchronized(selectionLock) {
		require(set.space == space.dbValue && set.deletedAt == 0L)
		val key = key(space)
		if (prefs.getString(key, null) == set.syncKey) return@synchronized
		prefs.edit { putString(key, set.syncKey) }
		revision.update { it + 1 }
	}

	fun observe(space: FavouriteSpace, type: Flow<FavouriteContentType>): Flow<FavouriteCategorySetEntity> =
		observeSelection(space, type).map { it.set }.distinctUntilChanged()

	internal fun observeSelection(space: FavouriteSpace, type: Flow<FavouriteContentType>): Flow<Selection> = combine(
		repository.observeSets(space), type, revision,
	) { sets, contentType, _ -> sets to contentType }.mapLatest { (sets, contentType) ->
		val saved = readSavedSyncKey(space)
		// A selection revision can arrive before Room observes a newly committed Set.
		// Confirm a missing key against current data before repairing it to the default.
		val currentSets = if (saved != null && sets.none { it.syncKey == saved }) repository.getSets(space) else sets
		synchronized(selectionLock) {
			// A newer selection won during the suspended read; its revision resolves it.
			if (readSavedSyncKey(space) != saved) return@synchronized null
			val selected = currentSets.firstOrNull { it.syncKey == saved } ?: checkNotNull(currentSets.firstOrNull())
			select(selected, space, contentType)
			Selection(contentType, selected)
		}
	}.filterNotNull().distinctUntilChanged()

	internal data class Selection(val type: FavouriteContentType, val set: FavouriteCategorySetEntity)

	/** The unified value wins; the legacy per-type MANGA value is the migration fallback. */
	private fun readSavedSyncKey(space: FavouriteSpace): String? =
		prefs.getString(key(space), null) ?: prefs.getString(legacyKey(space, FavouriteContentType.MANGA), null)

	private fun key(space: FavouriteSpace) = space.dbValue.toString()

	private fun legacyKey(space: FavouriteSpace, type: FavouriteContentType) = "${space.dbValue}:${type.name}"
}
