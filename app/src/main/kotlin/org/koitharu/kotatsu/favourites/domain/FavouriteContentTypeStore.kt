package org.koitharu.kotatsu.favourites.domain

import android.content.Context
import android.util.AtomicFile
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

enum class FavouriteContentType {
	MANGA,
	NOVEL;

	internal fun includes(isNovel: Boolean) = (this == NOVEL) == isNovel

	// Library groups currently accept Manga members only.
	internal val supportsGroups: Boolean get() = this == MANGA
}

/**
 * Keeps Manga/Novel shelf navigation independent for Normal and Private without changing the Room
 * schema. Existing preference keys remain the Normal-space source of truth for backwards
 * compatibility. Private gets its own selected type and last-category keys.
 *
 * [selectedType] remains as a compatibility facade for older Favourites callers. The active
 * FavouritesActivity switches that facade between spaces, while [selectedType] overloads expose
 * the per-space state directly to newer ViewModels. Switching spaces never overwrites the other
 * space's persisted choice.
 */
@Singleton
class FavouriteContentTypeStore @Inject constructor(
	@ApplicationContext context: Context,
) {
	private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
	private val privateFilter = AtomicFile(File(context.noBackupFilesDir, "favourites_private_shelf_filter"))
	private val shelves = FavouriteShelves(::loadSelectedType, ::readFilter, ::writeFilter)

	private fun readFilter(space: FavouriteSpace): String? = when (space) {
		FavouriteSpace.NORMAL -> prefs.getString(KEY_SHELF_FILTER, null)
		FavouriteSpace.PRIVATE -> try {
			privateFilter.readFully().decodeToString()
		} catch (_: IOException) {
			null
		}
	}

	private fun writeFilter(space: FavouriteSpace, name: String): Boolean {
		if (space == FavouriteSpace.NORMAL) {
			prefs.edit { putString(KEY_SHELF_FILTER, name) }
			return true
		}
		// Only the enum name is stored here, outside of preferences export and Android backup.
		val output = try {
			privateFilter.startWrite()
		} catch (_: IOException) {
			return false
		}
		return try {
			output.write(name.encodeToByteArray())
			privateFilter.finishWrite(output)
			readFilter(space) == name
		} catch (_: IOException) {
			privateFilter.failWrite(output)
			false
		}
	}

	@Volatile
	private var activeSpace: FavouriteSpace = FavouriteSpace.NORMAL
	private val activeSelectedType = MutableStateFlow(selectedType(activeSpace).value)

	/** Compatibility state for UI code that belongs to the currently active Favourites space. */
	val selectedType: StateFlow<FavouriteContentType> = activeSelectedType.asStateFlow()

	private val _novelCategoryIds = MutableStateFlow(loadNovelCategoryIds())
	val novelCategoryIds: StateFlow<Set<Long>> = _novelCategoryIds.asStateFlow()

	fun selectedType(space: FavouriteSpace): StateFlow<FavouriteContentType> =
		shelves[space].type

	internal fun shelfFilter(space: FavouriteSpace) = shelves[space].filter

	internal fun setShelfFilter(space: FavouriteSpace, filter: FavouriteShelfFilter) {
		shelves.setFilter(space, filter)
		if (activeSpace == space) activeSelectedType.value = selectedType(space).value
	}

	/** Switch the compatibility facade only; no preference value in either space is modified. */
	fun activateSpace(space: FavouriteSpace) {
		if (activeSpace == space) return
		activeSpace = space
		activeSelectedType.value = selectedType(space).value
	}

	fun setSelectedType(type: FavouriteContentType) = setSelectedType(type, activeSpace)

	fun setSelectedType(type: FavouriteContentType, space: FavouriteSpace) {
		if (!shelves[space].selectTab(type)) return
		if (activeSpace == space) activeSelectedType.value = type
		prefs.edit { putString(selectedTypeKey(space), type.name) }
	}

	fun getLastCategoryId(type: FavouriteContentType): Long? = getLastCategoryId(type, activeSpace)

	fun getLastCategoryId(type: FavouriteContentType, space: FavouriteSpace): Long? {
		val key = lastCategoryKey(type, space)
		return if (prefs.contains(key)) prefs.getLong(key, 0L) else null
	}

	fun setLastCategoryId(type: FavouriteContentType, categoryId: Long) =
		setLastCategoryId(type, categoryId, activeSpace)

	fun setLastCategoryId(type: FavouriteContentType, categoryId: Long, space: FavouriteSpace) {
		val key = lastCategoryKey(type, space)
		if (prefs.contains(key) && prefs.getLong(key, 0L) == categoryId) return
		prefs.edit { putLong(key, categoryId) }
	}

	fun forgetDeletedCategories(space: FavouriteSpace, deletedIds: Set<Long>) {
		prefs.edit {
			for (type in FavouriteContentType.values()) {
				if (getLastCategoryId(type, space) in deletedIds) remove(lastCategoryKey(type, space))
			}
		}
	}

	fun isCategoryForType(categoryId: Long, type: FavouriteContentType): Boolean {
		val isNovel = categoryId in _novelCategoryIds.value
		return type.includes(isNovel)
	}

	fun setCategoryType(categoryId: Long, type: FavouriteContentType) {
		val updated = _novelCategoryIds.value.toMutableSet()
		if (type == FavouriteContentType.NOVEL) {
			updated += categoryId
		} else {
			updated -= categoryId
		}
		commitNovelCategoryIds(updated)
	}

	fun removeCategories(categoryIds: Collection<Long>) {
		if (categoryIds.isEmpty()) return
		val updated = _novelCategoryIds.value - categoryIds.toSet()
		if (updated.size != _novelCategoryIds.value.size) {
			commitNovelCategoryIds(updated)
		}
	}

	private fun loadSelectedType(space: FavouriteSpace): FavouriteContentType = runCatching {
		FavouriteContentType.valueOf(prefs.getString(selectedTypeKey(space), null).orEmpty())
	}.getOrDefault(FavouriteContentType.MANGA)

	private fun loadNovelCategoryIds(): Set<Long> = prefs
		.getStringSet(KEY_NOVEL_CATEGORY_IDS, emptySet())
		.orEmpty()
		.mapNotNullTo(LinkedHashSet()) { it.toLongOrNull() }

	private fun commitNovelCategoryIds(ids: Set<Long>) {
		val snapshot = LinkedHashSet(ids)
		_novelCategoryIds.value = snapshot
		prefs.edit { putStringSet(KEY_NOVEL_CATEGORY_IDS, snapshot.mapTo(LinkedHashSet()) { it.toString() }) }
	}

	private fun selectedTypeKey(space: FavouriteSpace): String = when (space) {
		FavouriteSpace.NORMAL -> KEY_SELECTED_TYPE
		FavouriteSpace.PRIVATE -> KEY_PRIVATE_SELECTED_TYPE
	}

	private fun lastCategoryKey(type: FavouriteContentType, space: FavouriteSpace): String = when (space) {
		FavouriteSpace.NORMAL -> "last_category_${type.name.lowercase()}"
		FavouriteSpace.PRIVATE -> "last_category_private_${type.name.lowercase()}"
	}

	private companion object {
		const val PREFS_NAME = "favourite_content_types"
		const val KEY_SHELF_FILTER = "shelf_filter_normal"
		const val KEY_SELECTED_TYPE = "selected_type"
		const val KEY_PRIVATE_SELECTED_TYPE = "selected_type_private"
		const val KEY_NOVEL_CATEGORY_IDS = "novel_category_ids"
	}
}
