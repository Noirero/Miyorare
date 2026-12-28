package org.koitharu.kotatsu.favourites.domain

import android.content.Context
import android.util.AtomicFile
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

enum class FavouriteCategoryNavigationMode(
	val allowsTap: Boolean,
	val allowsSwipe: Boolean,
) {
	TAP(allowsTap = true, allowsSwipe = false),
	SWIPE(allowsTap = false, allowsSwipe = true),
	TAP_AND_SWIPE(allowsTap = true, allowsSwipe = true),
}

/**
 * Display-only preferences for the Favourites screen.
 *
 * Manga and Novel deliberately keep separate snapshots so changing a grid, card overlay or
 * category-tab option on one shelf never changes the other shelf. Existing global list settings are
 * only used as migration defaults; after a shelf is changed its values are stored independently.
 */
@Singleton
class FavouriteDisplayPreferences @Inject constructor(
	@ApplicationContext context: Context,
	private val appSettings: AppSettings,
	private val contentTypeStore: FavouriteContentTypeStore,
) {

	data class Options(
		val listMode: ListMode,
		val gridColumns: Int,
		val gridSize: Int,
		val titleOverCover: Boolean,
		val gridSpacingIncreased: Boolean,
		val showDownloaded: Boolean,
		val showUnread: Boolean,
		val showLocalSource: Boolean,
		val showLanguage: Boolean,
		val showContinueReading: Boolean,
		val showCategoryTabs: Boolean,
		val showCategoryCounts: Boolean,
	)

	private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
	// Keep Private layout out of both settings/source export and Android backup/transfer.
	private val privateMenuSetFile = AtomicFile(File(context.noBackupFilesDir, PRIVATE_MENU_SET_FILE))
	private val menuSetStates = mapOf(
		FavouriteSpace.NORMAL to MutableStateFlow(runCatching { prefs.getBoolean(KEY_MENU_SET_COLLAPSED, false) }.getOrDefault(false)),
		FavouriteSpace.PRIVATE to MutableStateFlow(readPrivateMenuSetCollapsed() ?: false),
	)

	fun menuSetCollapsed(space: FavouriteSpace): StateFlow<Boolean> = menuSetStates.getValue(space).asStateFlow()
	private val mutableState = MutableStateFlow(loadAll())
	val state: StateFlow<Map<FavouriteContentType, Options>> = mutableState.asStateFlow()
	private val mutableCategoryNavigationMode = MutableStateFlow(loadCategoryNavigationMode())
	val categoryNavigationMode: StateFlow<FavouriteCategoryNavigationMode> =
		mutableCategoryNavigationMode.asStateFlow()
	private val mutableHiddenVirtualCategoryIds = MutableStateFlow(loadHiddenVirtualCategoryIds())
	val hiddenVirtualCategoryIds: StateFlow<Map<FavouriteSpace, Map<FavouriteContentType, Set<Long>>>> =
		mutableHiddenVirtualCategoryIds.asStateFlow()
	private val implicitHiddenTypes = HashMap<ImplicitVirtualCategoryKey, FavouriteContentType>()

	init {
		migrateLegacyHiddenVirtualCategoryIds()
	}

	fun observe(type: FavouriteContentType) = state
		.map { it.getValue(type) }
		.distinctUntilChanged()

	fun current(type: FavouriteContentType): Options = state.value.getValue(type)

	fun currentHiddenVirtualCategoryIds(space: FavouriteSpace, type: FavouriteContentType): Set<Long> =
		hiddenVirtualCategoryIds.value[space]?.get(type).orEmpty()

	fun setListMode(type: FavouriteContentType, value: ListMode) = update(type) { copy(listMode = value) }

	fun setGridColumns(type: FavouriteContentType, value: Int) = update(type) {
		copy(gridColumns = value.coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS))
	}

	fun setGridSize(type: FavouriteContentType, value: Int) = update(type) {
		copy(gridSize = value.coerceIn(MIN_GRID_SIZE, MAX_GRID_SIZE))
	}

	fun setTitleOverCover(type: FavouriteContentType, value: Boolean) = update(type) {
		copy(titleOverCover = value)
	}

	fun setGridSpacingIncreased(type: FavouriteContentType, value: Boolean) = update(type) {
		copy(gridSpacingIncreased = value)
	}

	fun setShowDownloaded(type: FavouriteContentType, value: Boolean) = update(type) {
		copy(showDownloaded = value)
	}

	fun setShowUnread(type: FavouriteContentType, value: Boolean) = update(type) {
		copy(showUnread = value)
	}

	fun setShowLocalSource(type: FavouriteContentType, value: Boolean) = update(type) {
		copy(showLocalSource = value)
	}

	fun setShowLanguage(type: FavouriteContentType, value: Boolean) = update(type) {
		copy(showLanguage = value)
	}

	fun setShowContinueReading(type: FavouriteContentType, value: Boolean) = update(type) {
		copy(showContinueReading = value)
	}

	fun setShowCategoryTabs(type: FavouriteContentType, value: Boolean) = update(type) {
		copy(showCategoryTabs = value)
	}

	fun setShowCategoryCounts(type: FavouriteContentType, value: Boolean) = update(type) {
		copy(showCategoryCounts = value)
	}

	fun setMenuSetCollapsed(space: FavouriteSpace, value: Boolean) {
		val state = menuSetStates.getValue(space)
		if (state.value == value) return
		when (space) {
			FavouriteSpace.NORMAL -> prefs.edit { putBoolean(KEY_MENU_SET_COLLAPSED, value) }
			FavouriteSpace.PRIVATE -> if (!writePrivateMenuSetCollapsed(value)) return
		}
		state.value = value
	}

	private fun readPrivateMenuSetCollapsed(): Boolean? = try {
		when (privateMenuSetFile.readFully().singleOrNull()?.toInt()) {
			0 -> false
			1 -> true
			else -> null
		}
	} catch (_: IOException) {
		null
	}

	private fun writePrivateMenuSetCollapsed(value: Boolean): Boolean {
		val output = try {
			privateMenuSetFile.startWrite()
		} catch (_: IOException) {
			return false
		}
		return try {
			output.write(if (value) 1 else 0)
			privateMenuSetFile.finishWrite(output)
			readPrivateMenuSetCollapsed() == value
		} catch (_: IOException) {
			privateMenuSetFile.failWrite(output)
			false
		}
	}

	fun setCategoryNavigationMode(value: FavouriteCategoryNavigationMode) {
		if (mutableCategoryNavigationMode.value == value) return
		prefs.edit { putString(KEY_CATEGORY_NAVIGATION_MODE, value.name) }
		mutableCategoryNavigationMode.value = value
	}

	/**
	 * Used by the tab Hide + snackbar Undo flow. Remember the type that produced the Hide so Undo
	 * remains scoped to that shelf even when the user switches Manga/Novel before tapping it.
	 */
	fun setVirtualCategoryVisible(space: FavouriteSpace, categoryId: Long, visible: Boolean) {
		val key = ImplicitVirtualCategoryKey(space, categoryId)
		val type = synchronized(implicitHiddenTypes) {
			if (visible) {
				implicitHiddenTypes.remove(key) ?: contentTypeStore.selectedType(space).value
			} else {
				contentTypeStore.selectedType(space).value.also { implicitHiddenTypes[key] = it }
			}
		}
		setVirtualCategoryVisible(space, type, categoryId, visible)
	}

	fun setVirtualCategoryVisible(
		space: FavouriteSpace,
		type: FavouriteContentType,
		categoryId: Long,
		visible: Boolean,
	) {
		if (visible) {
			val key = ImplicitVirtualCategoryKey(space, categoryId)
			synchronized(implicitHiddenTypes) {
				if (implicitHiddenTypes[key] == type) implicitHiddenTypes.remove(key)
			}
		}
		val currentByType = mutableHiddenVirtualCategoryIds.value[space].orEmpty()
		val updated = LinkedHashSet(currentByType[type].orEmpty())
		val changed = if (visible) updated.remove(categoryId) else updated.add(categoryId)
		if (!changed) return
		prefs.edit {
			putStringSet(
				hiddenVirtualCategoryKey(space, type),
				updated.mapTo(LinkedHashSet()) { it.toString() },
			)
		}
		val updatedByType = currentByType.toMutableMap().apply { put(type, updated) }
		mutableHiddenVirtualCategoryIds.value = mutableHiddenVirtualCategoryIds.value.toMutableMap().apply {
			put(space, updatedByType)
		}
	}

	private inline fun update(type: FavouriteContentType, transform: Options.() -> Options) {
		val next = current(type).transform()
		persist(type, next)
		mutableState.value = mutableState.value.toMutableMap().apply { put(type, next) }
	}

	private fun loadAll(): Map<FavouriteContentType, Options> = FavouriteContentType.entries.associateWith(::load)

	private fun loadCategoryNavigationMode(): FavouriteCategoryNavigationMode = runCatching {
		FavouriteCategoryNavigationMode.valueOf(
			prefs.getString(KEY_CATEGORY_NAVIGATION_MODE, null).orEmpty(),
		)
	}.getOrDefault(FavouriteCategoryNavigationMode.TAP_AND_SWIPE)

	private fun loadHiddenVirtualCategoryIds(): Map<FavouriteSpace, Map<FavouriteContentType, Set<Long>>> {
		val legacyGlobal = prefs.getStringSet(KEY_HIDDEN_VIRTUAL_CATEGORY_IDS, emptySet()).orEmpty()
		return FavouriteSpace.entries.associateWith { space ->
			val legacySpaceKey = hiddenVirtualCategoryKey(space)
			val legacySpace = if (prefs.contains(legacySpaceKey)) {
				prefs.getStringSet(legacySpaceKey, emptySet()).orEmpty()
			} else {
				legacyGlobal
			}
			FavouriteContentType.entries.associateWith { type ->
				val typedKey = hiddenVirtualCategoryKey(space, type)
				val raw = if (prefs.contains(typedKey)) {
					prefs.getStringSet(typedKey, emptySet()).orEmpty()
				} else {
					legacySpace
				}
				raw.mapNotNullTo(LinkedHashSet()) { it.toLongOrNull() }
			}
		}
	}

	private fun migrateLegacyHiddenVirtualCategoryIds() {
		val legacyGlobal = prefs.getStringSet(KEY_HIDDEN_VIRTUAL_CATEGORY_IDS, emptySet()).orEmpty()
		prefs.edit {
			for (space in FavouriteSpace.entries) {
				val legacySpaceKey = hiddenVirtualCategoryKey(space)
				val legacySpace = if (prefs.contains(legacySpaceKey)) {
					prefs.getStringSet(legacySpaceKey, emptySet()).orEmpty()
				} else {
					legacyGlobal
				}
				for (type in FavouriteContentType.entries) {
					val typedKey = hiddenVirtualCategoryKey(space, type)
					if (!prefs.contains(typedKey)) {
						putStringSet(typedKey, LinkedHashSet(legacySpace))
					}
				}
				remove(legacySpaceKey)
			}
			remove(KEY_HIDDEN_VIRTUAL_CATEGORY_IDS)
		}
	}

	private fun load(type: FavouriteContentType): Options {
		val prefix = prefix(type)
		val fallbackMode = appSettings.favoritesListMode
		val mode = runCatching {
			ListMode.valueOf(prefs.getString(prefix + KEY_LIST_MODE, null).orEmpty())
		}.getOrDefault(fallbackMode)
		return Options(
			listMode = mode,
			gridColumns = prefs.getInt(prefix + KEY_GRID_COLUMNS, DEFAULT_GRID_COLUMNS)
				.coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS),
			gridSize = prefs.getInt(prefix + KEY_GRID_SIZE, appSettings.gridSize)
				.coerceIn(MIN_GRID_SIZE, MAX_GRID_SIZE),
			titleOverCover = prefs.getBoolean(prefix + KEY_TITLE_OVER_COVER, appSettings.isTitleOverCover),
			gridSpacingIncreased = prefs.getBoolean(
				prefix + KEY_GRID_SPACING_INCREASED,
				appSettings.isGridSpacingIncreased,
			),
			showDownloaded = prefs.getBoolean(prefix + KEY_SHOW_DOWNLOADED, true),
			showUnread = prefs.getBoolean(prefix + KEY_SHOW_UNREAD, true),
			showLocalSource = prefs.getBoolean(prefix + KEY_SHOW_LOCAL_SOURCE, true),
			showLanguage = prefs.getBoolean(prefix + KEY_SHOW_LANGUAGE, true),
			showContinueReading = prefs.getBoolean(prefix + KEY_SHOW_CONTINUE_READING, false),
			showCategoryTabs = prefs.getBoolean(prefix + KEY_SHOW_CATEGORY_TABS, true),
			showCategoryCounts = prefs.getBoolean(prefix + KEY_SHOW_CATEGORY_COUNTS, true),
		)
	}

	private fun persist(type: FavouriteContentType, options: Options) {
		val prefix = prefix(type)
		prefs.edit {
			putString(prefix + KEY_LIST_MODE, options.listMode.name)
			putInt(prefix + KEY_GRID_COLUMNS, options.gridColumns)
			putInt(prefix + KEY_GRID_SIZE, options.gridSize)
			putBoolean(prefix + KEY_TITLE_OVER_COVER, options.titleOverCover)
			putBoolean(prefix + KEY_GRID_SPACING_INCREASED, options.gridSpacingIncreased)
			putBoolean(prefix + KEY_SHOW_DOWNLOADED, options.showDownloaded)
			putBoolean(prefix + KEY_SHOW_UNREAD, options.showUnread)
			putBoolean(prefix + KEY_SHOW_LOCAL_SOURCE, options.showLocalSource)
			putBoolean(prefix + KEY_SHOW_LANGUAGE, options.showLanguage)
			putBoolean(prefix + KEY_SHOW_CONTINUE_READING, options.showContinueReading)
			putBoolean(prefix + KEY_SHOW_CATEGORY_TABS, options.showCategoryTabs)
			putBoolean(prefix + KEY_SHOW_CATEGORY_COUNTS, options.showCategoryCounts)
		}
	}

	private fun prefix(type: FavouriteContentType): String =
		"favourites_display_${type.name.lowercase()}_"

	private fun hiddenVirtualCategoryKey(space: FavouriteSpace): String =
		"${KEY_HIDDEN_VIRTUAL_CATEGORY_IDS}_${space.name.lowercase()}"

	private fun hiddenVirtualCategoryKey(space: FavouriteSpace, type: FavouriteContentType): String =
		"${KEY_HIDDEN_VIRTUAL_CATEGORY_IDS}_${space.name.lowercase()}_${type.name.lowercase()}"

	private data class ImplicitVirtualCategoryKey(
		val space: FavouriteSpace,
		val categoryId: Long,
	)

	companion object {
		const val MIN_GRID_COLUMNS = 2
		const val MAX_GRID_COLUMNS = 6
		const val DEFAULT_GRID_COLUMNS = 3
		const val MIN_GRID_SIZE = 50
		const val MAX_GRID_SIZE = 150

		private const val KEY_LIST_MODE = "list_mode"
		private const val KEY_GRID_COLUMNS = "grid_columns"
		private const val KEY_GRID_SIZE = "grid_size"
		private const val KEY_TITLE_OVER_COVER = "title_over_cover"
		private const val KEY_GRID_SPACING_INCREASED = "grid_spacing_increased"
		private const val KEY_SHOW_DOWNLOADED = "show_downloaded"
		private const val KEY_SHOW_UNREAD = "show_unread"
		private const val KEY_SHOW_LOCAL_SOURCE = "show_local_source"
		private const val KEY_SHOW_LANGUAGE = "show_language"
		private const val KEY_SHOW_CONTINUE_READING = "show_continue_reading"
		private const val KEY_SHOW_CATEGORY_TABS = "show_category_tabs"
		private const val KEY_SHOW_CATEGORY_COUNTS = "show_category_counts"
		internal const val KEY_MENU_SET_COLLAPSED = "favourites_normal_menu_set_collapsed"
		internal const val PRIVATE_MENU_SET_FILE = "miyorare_private_menu_set_layout"
		private const val KEY_CATEGORY_NAVIGATION_MODE = "favourites_category_navigation_mode"
		private const val KEY_HIDDEN_VIRTUAL_CATEGORY_IDS = "favourites_hidden_virtual_category_ids"
	}
}
