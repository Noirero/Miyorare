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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.domain.ListSortOrder
import java.io.File
import java.io.FileNotFoundException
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

/** Both content types share navigation within a space. Private choices never enter settings backups. */
@Singleton
class FavouriteNavigationPreferences @Inject constructor(
	@ApplicationContext private val context: Context,
	private val settings: AppSettings,
) {
	private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
	private val normalMode = MutableStateFlow(parseMode(readNormal(MODE)))
	private val normalDownloaded = MutableStateFlow(
		ListSortOrder(readNormal(DOWNLOADED).orEmpty(), settings.allFavoritesSortOrder),
	)
	private val file = AtomicFile(File(context.noBackupFilesDir, PRIVATE_FILE))
	private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
	private var lastWrite: Job? = null
	private val privateMode: MutableStateFlow<FavouriteCategoryNavigationMode>
	private val privateVisible: MutableStateFlow<Boolean>
	private val privateDownloaded: MutableStateFlow<ListSortOrder>
	private val privateAll: MutableStateFlow<ListSortOrder>

	init {
		// Seed all four choices before the first Normal edit, including on an upgrade that opens
		// the sort sheet first. An unreadable record is not a new installation.
		val saved = try {
			JSONObject(file.readFully().decodeToString())
		} catch (_: FileNotFoundException) {
			if (file.baseFile.exists()) null else JSONObject()
		} catch (_: IOException) {
			null
		} catch (_: JSONException) {
			null
		}
		fun missing(key: String) = saved != null && !saved.has(key)
		privateMode = MutableStateFlow(if (missing(MODE)) normalMode.value else parseMode(saved?.opt(MODE)))
		privateVisible = MutableStateFlow(
			if (missing(ALL_VISIBLE)) settings.isAllFavouritesVisible else saved?.opt(ALL_VISIBLE) as? Boolean ?: true,
		)
		privateAll = MutableStateFlow(
			if (missing(ALL_ORDER)) settings.allFavoritesSortOrder else parseOrder(saved?.opt(ALL_ORDER)),
		)
		privateDownloaded = MutableStateFlow(
			if (missing(DOWNLOADED)) normalDownloaded.value else parseOrder(saved?.opt(DOWNLOADED)),
		)
		if (missing(MODE) || missing(ALL_VISIBLE) || missing(ALL_ORDER) || missing(DOWNLOADED)) {
			// Commit the seed before a subsequent Normal edit can change the upgrade defaults.
			if (!write(snapshot())) writer.launch { showSaveError() }
		}
	}

	fun mode(space: FavouriteSpace): StateFlow<FavouriteCategoryNavigationMode> =
		if (space == FavouriteSpace.PRIVATE) privateMode else normalMode

	fun setMode(space: FavouriteSpace, value: FavouriteCategoryNavigationMode) {
		if (space == FavouriteSpace.PRIVATE) return update(privateMode, value)
		prefs.edit { putString(MODE, value.name) }
		normalMode.value = value
	}

	fun allVisible(space: FavouriteSpace): Flow<Boolean> = if (space == FavouriteSpace.PRIVATE) {
		privateVisible
	} else {
		settings.observeAsFlow(AppSettings.KEY_ALL_FAVOURITES_VISIBLE) { isAllFavouritesVisible }
	}

	fun setAllVisible(space: FavouriteSpace, value: Boolean) {
		if (space == FavouriteSpace.PRIVATE) return update(privateVisible, value)
		settings.isAllFavouritesVisible = value
	}

	val privateAllOrder = privateAll.asStateFlow()

	fun allOrder(space: FavouriteSpace): ListSortOrder =
		if (space == FavouriteSpace.PRIVATE) privateAll.value else settings.allFavoritesSortOrder

	fun setAllOrder(space: FavouriteSpace, value: ListSortOrder) {
		if (space == FavouriteSpace.PRIVATE) return update(privateAll, value)
		settings.allFavoritesSortOrder = value
	}

	fun downloadedOrder(space: FavouriteSpace): StateFlow<ListSortOrder> =
		if (space == FavouriteSpace.PRIVATE) privateDownloaded else normalDownloaded

	fun setDownloadedOrder(space: FavouriteSpace, value: ListSortOrder) {
		if (space == FavouriteSpace.PRIVATE) return update(privateDownloaded, value)
		prefs.edit { putString(DOWNLOADED, value.name) }
		normalDownloaded.value = value
	}

	@Synchronized
	private fun <T> update(state: MutableStateFlow<T>, value: T) {
		if (state.value == value) return
		state.value = value
		val bytes = snapshot()
		lastWrite = writer.launch { if (!write(bytes)) showSaveError() }
	}

	private fun snapshot() = JSONObject()
		.put(MODE, privateMode.value.name)
		.put(ALL_VISIBLE, privateVisible.value)
		.put(ALL_ORDER, privateAll.value.name)
		.put(DOWNLOADED, privateDownloaded.value.name)
		.toString().encodeToByteArray()

	private fun write(bytes: ByteArray): Boolean {
		val stream = try {
			file.startWrite()
		} catch (_: IOException) {
			return false
		}
		return try {
			stream.write(bytes)
			file.finishWrite(stream)
			file.readFully().contentEquals(bytes)
		} catch (_: IOException) {
			file.failWrite(stream)
			false
		}
	}

	private suspend fun showSaveError() = withContext(Dispatchers.Main) {
		Toast.makeText(context, R.string.favourites_navigation_save_failed, Toast.LENGTH_LONG).show()
	}

	internal suspend fun awaitPrivateWrites() = synchronized(this) { lastWrite }?.join()

	private fun readNormal(key: String) = try {
		prefs.getString(key, null)
	} catch (_: ClassCastException) {
		null
	}

	private fun parseMode(value: Any?) = FavouriteCategoryNavigationMode.entries.firstOrNull { it.name == value }
		?: FavouriteCategoryNavigationMode.TAP_AND_SWIPE

	private fun parseOrder(value: Any?) = ListSortOrder.entries.firstOrNull { it.name == value } ?: ListSortOrder.NEWEST

	companion object {
		internal const val PRIVATE_FILE = "miyorare_private_favourites_navigation.json"
		private const val MODE = "favourites_category_navigation_mode"
		private const val ALL_VISIBLE = AppSettings.KEY_ALL_FAVOURITES_VISIBLE
		private const val ALL_ORDER = AppSettings.KEY_FAVORITES_ORDER
		private const val DOWNLOADED = "favourites_downloaded_sort_order"
	}
}
