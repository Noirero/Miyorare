package org.koitharu.kotatsu.favourites.domain

import android.content.Context
import android.util.AtomicFile
import android.widget.Toast
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.koitharu.kotatsu.R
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
 * Normal retains the original per-type keys. Private starts with both effective layouts once,
 * before either shelf can be edited, and keeps subsequent changes outside portable preferences.
 */
@Singleton
class FavouriteDisplayPreferences @Inject constructor(
	@ApplicationContext private val context: Context,
	private val appSettings: AppSettings,
	private val contentTypeStore: FavouriteContentTypeStore,
) {

	@Serializable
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
		// Local previously used the legacy list mode, global scale and automatic columns.
		val localListMode: ListMode,
		val localGridSize: Int,
		val localGridColumns: Int?,
	)

	private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
	// Keep Private layout out of both settings/source export and Android backup/transfer.
	private val privateMenuSetFile = AtomicFile(File(context.noBackupFilesDir, PRIVATE_MENU_SET_FILE))
	private val menuSetStates = mapOf(
		FavouriteSpace.NORMAL to MutableStateFlow(runCatching { prefs.getBoolean(KEY_MENU_SET_COLLAPSED, false) }.getOrDefault(false)),
		FavouriteSpace.PRIVATE to MutableStateFlow(readPrivateMenuSetCollapsed() ?: false),
	)

	fun menuSetCollapsed(space: FavouriteSpace): StateFlow<Boolean> = menuSetStates.getValue(space).asStateFlow()
	private val normal = MutableStateFlow(FavouriteContentType.entries.associateWith(::load))
	private val privateFile = AtomicFile(File(context.noBackupFilesDir, PRIVATE_DISPLAY_FILE))
	private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
	private val privateLayouts = MutableStateFlow(loadPrivateLayouts())
	private var lastWrite: Job? = null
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

	fun state(space: FavouriteSpace): StateFlow<Map<FavouriteContentType, Options>> = when (space) {
		FavouriteSpace.NORMAL -> normal
		FavouriteSpace.PRIVATE -> privateLayouts
	}

	fun current(type: FavouriteContentType, space: FavouriteSpace = FavouriteSpace.NORMAL): Options =
		state(space).value.getValue(type)

	fun currentHiddenVirtualCategoryIds(space: FavouriteSpace, type: FavouriteContentType): Set<Long> =
		hiddenVirtualCategoryIds.value[space]?.get(type).orEmpty()

	fun setListMode(type: FavouriteContentType, value: ListMode, space: FavouriteSpace = FavouriteSpace.NORMAL) =
		update(space, type) { copy(listMode = value) }

	fun setLocalListMode(type: FavouriteContentType, value: ListMode, space: FavouriteSpace) =
		update(space, type) { copy(localListMode = value) }

	fun setLocalGridSize(type: FavouriteContentType, value: Int, space: FavouriteSpace) = update(space, type) {
		copy(localGridSize = value.coerceIn(MIN_GRID_SIZE, MAX_GRID_SIZE))
	}

	fun setLocalGridColumns(type: FavouriteContentType, value: Int?, space: FavouriteSpace) = update(space, type) {
		copy(localGridColumns = value?.coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS))
	}

	fun setGridColumns(type: FavouriteContentType, value: Int, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(gridColumns = value.coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS))
	}

	fun setGridSize(type: FavouriteContentType, value: Int, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(gridSize = value.coerceIn(MIN_GRID_SIZE, MAX_GRID_SIZE))
	}

	fun setTitleOverCover(type: FavouriteContentType, value: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(titleOverCover = value)
	}

	fun setGridSpacingIncreased(type: FavouriteContentType, value: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(gridSpacingIncreased = value)
	}

	fun setShowDownloaded(type: FavouriteContentType, value: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(showDownloaded = value)
	}

	fun setShowUnread(type: FavouriteContentType, value: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(showUnread = value)
	}

	fun setShowLocalSource(type: FavouriteContentType, value: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(showLocalSource = value)
	}

	fun setShowLanguage(type: FavouriteContentType, value: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(showLanguage = value)
	}

	fun setShowContinueReading(type: FavouriteContentType, value: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(showContinueReading = value)
	}

	fun setShowCategoryTabs(type: FavouriteContentType, value: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
		copy(showCategoryTabs = value)
	}

	fun setShowCategoryCounts(type: FavouriteContentType, value: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) = update(space, type) {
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

	@Synchronized
	private fun update(space: FavouriteSpace, type: FavouriteContentType, transform: Options.() -> Options) {
		val current = current(type, space)
		val next = current.transform()
		if (space == FavouriteSpace.NORMAL) {
			persist(type, next)
			normal.value = normal.value + (type to next)
		} else if (next != current) {
			val snapshot = privateLayouts.value + (type to next)
			privateLayouts.value = snapshot
			// A drag can emit many sizes. Serialize writes and skip superseded snapshots.
			lastWrite = writer.launch {
				if (privateLayouts.value === snapshot && !writePrivateLayouts(snapshot)) {
					showSaveError()
				}
			}
		}
	}

	internal suspend fun awaitPrivateWrites() = synchronized(this) { lastWrite }?.join()

	private suspend fun showSaveError() = withContext(Dispatchers.Main) {
		Toast.makeText(context, R.string.favourites_layout_save_failed, Toast.LENGTH_LONG).show()
	}

	private fun loadPrivateLayouts(): Map<FavouriteContentType, Options> {
		val saved: Map<String, JsonElement> = try {
			Json.parseToJsonElement(privateFile.readFully().decodeToString()).jsonObject
		} catch (_: java.io.FileNotFoundException) {
			emptyMap()
		} catch (_: IOException) {
			return FavouriteContentType.entries.associateWith { defaultLayout() }
		} catch (_: IllegalArgumentException) {
			return FavouriteContentType.entries.associateWith { defaultLayout() }
		}
		val layouts = FavouriteContentType.entries.associateWith { type ->
			val entry = saved[type.name] ?: return@associateWith normal.value.getValue(type)
			try {
				val layout = Json.decodeFromJsonElement<Options>(entry)
				layout.copy(
					gridColumns = layout.gridColumns.coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS),
					gridSize = layout.gridSize.coerceIn(MIN_GRID_SIZE, MAX_GRID_SIZE),
					localGridColumns = layout.localGridColumns?.coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS),
					localGridSize = layout.localGridSize.coerceIn(MIN_GRID_SIZE, MAX_GRID_SIZE),
				)
			} catch (_: IllegalArgumentException) {
				defaultLayout()
			}
		}
		if (layouts.keys.any { it.name !in saved } && !writePrivateLayouts(layouts)) {
			writer.launch { showSaveError() }
		}
		return layouts
	}

	private fun defaultLayout() = Options(
		listMode = ListMode.GRID, gridColumns = DEFAULT_GRID_COLUMNS, gridSize = 100,
		titleOverCover = true, gridSpacingIncreased = false, showDownloaded = true, showUnread = true,
		showLocalSource = true, showLanguage = true, showContinueReading = false,
		showCategoryTabs = true, showCategoryCounts = true,
		localListMode = ListMode.GRID, localGridSize = 100, localGridColumns = null,
	)

	private fun writePrivateLayouts(layouts: Map<FavouriteContentType, Options>): Boolean {
		val bytes = Json.encodeToString(layouts.mapKeys { it.key.name }).encodeToByteArray()
		val output = try {
			privateFile.startWrite()
		} catch (_: IOException) {
			return false
		}
		return try {
			output.write(bytes)
			privateFile.finishWrite(output)
			privateFile.readFully().contentEquals(bytes)
		} catch (_: IOException) {
			privateFile.failWrite(output)
			false
		}
	}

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
			localListMode = runCatching {
				ListMode.valueOf(prefs.getString(prefix + KEY_LOCAL_LIST_MODE, null).orEmpty())
			}.getOrDefault(fallbackMode),
			localGridSize = prefs.getInt(prefix + KEY_LOCAL_GRID_SIZE, appSettings.gridSize)
				.coerceIn(MIN_GRID_SIZE, MAX_GRID_SIZE),
			localGridColumns = prefs.getInt(prefix + KEY_LOCAL_GRID_COLUMNS, 0)
				.takeIf { it in MIN_GRID_COLUMNS..MAX_GRID_COLUMNS },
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
			putString(prefix + KEY_LOCAL_LIST_MODE, options.localListMode.name)
			putInt(prefix + KEY_LOCAL_GRID_SIZE, options.localGridSize)
			putInt(prefix + KEY_LOCAL_GRID_COLUMNS, options.localGridColumns ?: 0)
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
		private const val KEY_LOCAL_LIST_MODE = "local_list_mode"
		private const val KEY_LOCAL_GRID_SIZE = "local_grid_size"
		private const val KEY_LOCAL_GRID_COLUMNS = "local_grid_columns"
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
		internal const val PRIVATE_DISPLAY_FILE = "miyorare_private_favourites_display.json"
		private const val KEY_CATEGORY_NAVIGATION_MODE = "favourites_category_navigation_mode"
		private const val KEY_HIDDEN_VIRTUAL_CATEGORY_IDS = "favourites_hidden_virtual_category_ids"
	}
}
