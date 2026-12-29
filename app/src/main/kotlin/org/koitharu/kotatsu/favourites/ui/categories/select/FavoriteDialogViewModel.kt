package org.koitharu.kotatsu.favourites.ui.categories.select

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.google.android.material.checkbox.MaterialCheckBox
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.require
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.favourites.ui.categories.select.model.MangaCategoryItem
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import javax.inject.Inject

@HiltViewModel
class FavoriteDialogViewModel @Inject constructor(
	private val savedStateHandle: SavedStateHandle,
	private val favouritesRepository: FavouritesRepository,
	settings: AppSettings,
	private val contentTypeStore: FavouriteContentTypeStore,
	private val setSelection: org.koitharu.kotatsu.favourites.domain.FavouriteSetSelectionStore,
	session: dagger.Lazy<PrivateFavouritesSession>,
	@ApplicationContext appContext: Context,
) : BaseViewModel() {

	val manga = savedStateHandle.require<List<ParcelableManga>>(AppRouter.KEY_MANGA_LIST).map {
		it.manga
	}
	val favouriteSpace: FavouriteSpace = FavouriteSpace.fromArgument(
		savedStateHandle[EXTRA_FAVOURITE_SPACE] ?: FavouriteSpace.NORMAL.dbValue,
	)
	internal val privateAccess = if (favouriteSpace == FavouriteSpace.PRIVATE) session.get().Access() else null
	internal fun hasAccess() = privateAccess?.isValid() != false

	init {
		if (!hasAccess()) viewModelScope.cancel()
	}

	private val privatePages = mutableMapOf<Long, Int>()

	internal fun discardPrivateSelection() {
		if (privateAccess == null) return
		viewModelScope.cancel()
		pendingChanges.value = emptyMap()
		privatePages.clear()
		selectedSet.value = null
		searchQuery.value = ""
		savedStateHandle.remove<LongArray>("pending_category_changes")
		savedStateHandle.remove<Long>(DIALOG_SET_ID)
	}
	val contentType = if (manga.firstOrNull()?.isNovelContent == true) {
		FavouriteContentType.NOVEL
	} else {
		FavouriteContentType.MANGA
	}
	val searchQuery = MutableStateFlow("")
	val sets = favouritesRepository.observeSets(favouriteSpace)
		.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
	private val selectedSet = MutableStateFlow<org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity?>(null)

	/**
	 * The Set viewed in this dialog. It is local to the dialog: seeded from the global
	 * selection, and [selectSet] changes it without touching the global selection.
	 */
	val activeSet: StateFlow<org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity?> = selectedSet.asStateFlow()

	init {
		launchJob {
			selectedSet.value = savedStateHandle.get<Long>(DIALOG_SET_ID)?.takeIf { privateAccess == null }
				?.let { favouritesRepository.resolveSet(it, favouriteSpace) }
				?: setSelection.observe(favouriteSpace, flowOf(contentType)).first()
		}
	}

	private val activeCategoryIds = activeSet.filterNotNull().flatMapLatest {
		favouritesRepository.observeCategoriesInSet(it.setId, favouriteSpace).map { categories -> it.setId to categories }
	}.stateIn(viewModelScope, SharingStarted.Eagerly, null)


	fun selectSet(set: org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity) {
		if (!hasAccess() || isSaving.value) return
		searchQuery.value = ""
		if (privateAccess == null) savedStateHandle[DIALOG_SET_ID] = set.setId
		selectedSet.value = set
	}
	fun getPage(setId: Long): Int = if (privateAccess != null) privatePages[setId] ?: 0
		else savedStateHandle["set_page:$setId"] ?: 0

	fun rememberPage(setId: Long, page: Int) {
		if (!hasAccess() || searchQuery.value.isNotBlank()) return
		if (privateAccess != null) privatePages[setId] = page else savedStateHandle["set_page:$setId"] = page
	}

	private val isSingleNormalFavourite = favouriteSpace == FavouriteSpace.NORMAL && manga.size == 1
	private val categoryMemory = appContext.getSharedPreferences(CATEGORY_MEMORY_PREFS, Context.MODE_PRIVATE)
	private val restoredCategoryIds = MutableStateFlow<Set<Long>>(emptySet())

	private val pendingChanges = MutableStateFlow<Map<Long, Boolean>>(
		if (privateAccess != null) emptyMap() else
			(savedStateHandle.get<LongArray>("pending_category_changes") ?: longArrayOf()).associate { kotlin.math.abs(it) to (it > 0) },
	)
	val isSaving = MutableStateFlow(false)
	val onSaved = MutableEventFlow<Boolean>()
	private val savedContent = combine(
		favouritesRepository.observeCategories(favouriteSpace),
		settings.observeAsFlow(AppSettings.KEY_TRACKER_ENABLED) { isTrackerEnabled },
		contentTypeStore.novelCategoryIds,
	) { categories, tracker, _ ->
		mapList(
			categories.filter { contentTypeStore.isCategoryForType(it.id, contentType) },
			tracker && favouriteSpace == FavouriteSpace.NORMAL,
		)
	}.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState))

	/**
	 * Dialog content tagged with the Set it belongs to, in a single flow. The UI must never
	 * compose one Set's categories under another Set's identity: [activeSet] updates
	 * synchronously while this combine runs on [Dispatchers.Default], so without the tag a
	 * stale list could be composed under the new Set and its page count would clamp (and
	 * then overwrite) that Set's remembered page.
	 */
	val content = combine(savedContent, pendingChanges, activeCategoryIds, searchQuery, activeSet) { saved, pending, scoped, query, set ->
		if (scoped == null || scoped.first != set?.setId) {
			return@combine FavoriteDialogContent(set?.setId, listOf(LoadingState))
		}
		val ids = scoped.second.mapTo(HashSet()) { it.id }
		saved.filter { model ->
			model !is MangaCategoryItem || (model.category.id in ids && model.category.title.contains(query.trim(), ignoreCase = true))
		}.map { model ->
			val item = model as? MangaCategoryItem ?: return@map model
			val checked = pending[item.category.id] ?: return@map item
			item.copy(
				checkedState = if (checked) {
					MaterialCheckBox.STATE_CHECKED
				} else {
					MaterialCheckBox.STATE_UNCHECKED
				},
			)
		}.let { FavoriteDialogContent(set?.setId, it) }
	}.stateIn(
		viewModelScope + Dispatchers.Default,
		SharingStarted.Eagerly,
		FavoriteDialogContent(null, listOf(LoadingState)),
	)

	/** Saved memberships of the selected manga in Sets other than the one being viewed. */
	val otherSetMemberships: StateFlow<List<OtherSetMembership>> = combine(
		savedContent,
		activeCategoryIds,
		sets.flatMapLatest { setList ->
			if (setList.isEmpty()) {
				flowOf(emptyMap())
			} else {
				combine(setList.map { set ->
					favouritesRepository.observeCategoriesInSet(set.setId, favouriteSpace)
						.map { categories -> set to categories }
				}) { pairs ->
					buildMap {
						for ((set, categories) in pairs) {
							for (category in categories) put(category.id, set)
						}
					}
				}
			}
		},
	) { saved, scoped, setByCategory ->
		if (scoped == null) {
			emptyList()
		} else {
			val viewedIds = scoped.second.mapTo(HashSet()) { it.id }
			saved.filterIsInstance<MangaCategoryItem>()
				.filter { it.checkedState != MaterialCheckBox.STATE_UNCHECKED && it.category.id !in viewedIds }
				.mapNotNull { item ->
					setByCategory[item.category.id]?.let { OtherSetMembership(item.category.title, it.title) }
				}
				.distinct()
		}
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptyList())

	fun setChecked(categoryId: Long, isChecked: Boolean) {
		if (!hasAccess() || isSaving.value) return
		pendingChanges.update { it + (categoryId to isChecked) }
		if (privateAccess != null) return
		savedStateHandle["pending_category_changes"] = pendingChanges.value.map { (id, checked) -> if (checked) id else -id }.toLongArray()
	}

	fun save(openCategoryManagement: Boolean = false) {
		if (!hasAccess() || !isSaving.compareAndSet(expect = false, update = true)) return
		val pending = pendingChanges.value
		val restored = restoredCategoryIds.value
		val changes = LinkedHashMap<Long, Boolean>(restored.size + pending.size).apply {
			for (categoryId in restored) put(categoryId, true)
			putAll(pending)
		}
		launchJob(Dispatchers.Default) {
			try {
				favouritesRepository.updateCategoryMemberships(
					mangas = manga,
					changes = changes,
					space = favouriteSpace,
					authorize = ::hasAccess,
				)
				if (isSingleNormalFavourite) {
					val mangaId = manga.single().id
					val active = favouritesRepository.getCategoriesIds(mangaId, favouriteSpace)
					val remembered = active.filterTo(LinkedHashSet()) { contentTypeStore.isCategoryForType(it, contentType) }
					rememberCategories(mangaId, remembered)
				}
				withContext(Dispatchers.Main.immediate) {
					pendingChanges.value = emptyMap()
					savedStateHandle["pending_category_changes"] = longArrayOf()
				}
				restoredCategoryIds.value = emptySet()
				if (openCategoryManagement) prepareCategoryManagement()
				onSaved.call(openCategoryManagement)
			} finally {
				isSaving.value = false
			}
		}
	}

	fun prepareCategoryManagement() {
		contentTypeStore.setSelectedType(contentType, favouriteSpace)
	}

	private suspend fun mapList(
		categories: List<FavouriteCategory>,
		tracker: Boolean,
	): List<ListModel> {
		if (categories.isEmpty()) {
			restoredCategoryIds.value = emptySet()
			return listOf(
				EmptyState(
					icon = 0,
					textPrimary = R.string.empty_favourite_categories,
					textSecondary = 0,
					actionStringRes = 0,
				),
			)
		}

		val selectedIds = manga.mapTo(HashSet(manga.size)) { it.id }
		val selectedCount = selectedIds.size
		val validCategoryIds = categories.mapTo(HashSet(categories.size)) { it.id }
		var rememberedForRestore: Set<Long> = emptySet()
		val countsByCategory: Map<Long, Int> = if (isSingleNormalFavourite) {
			val mangaId = selectedIds.single()
			val activeCategoryIds = favouritesRepository.getCategoriesIds(mangaId, favouriteSpace)
			val effectiveCategoryIds = if (activeCategoryIds.isEmpty()) {
				readRememberedCategories(mangaId).filterTo(LinkedHashSet()) { it in validCategoryIds }.also {
					rememberedForRestore = it
				}
			} else {
				activeCategoryIds
			}
			effectiveCategoryIds.associateWith { 1 }
		} else {
			favouritesRepository.getCategoryCountsForMangaIds(selectedIds, favouriteSpace)
		}
		restoredCategoryIds.value = rememberedForRestore

		return categories.map { cat ->
			MangaCategoryItem(
				category = cat,
				checkedState = when (countsByCategory[cat.id] ?: 0) {
					0 -> MaterialCheckBox.STATE_UNCHECKED
					selectedCount -> MaterialCheckBox.STATE_CHECKED
					else -> MaterialCheckBox.STATE_INDETERMINATE
				},
				isTrackerEnabled = tracker,
			)
		}
	}

	private fun rememberCategories(mangaId: Long, categoryIds: Set<Long>) {
		val editor = categoryMemory.edit()
		if (categoryIds.isEmpty()) {
			editor.remove(mangaId.toString())
		} else {
			editor.putStringSet(
				mangaId.toString(),
				categoryIds.mapTo(HashSet(categoryIds.size)) { it.toString() },
			)
		}
		editor.apply()
	}

	private fun readRememberedCategories(mangaId: Long): Set<Long> = categoryMemory
		.getStringSet(mangaId.toString(), emptySet())
		.orEmpty()
		.mapNotNullTo(LinkedHashSet()) { it.toLongOrNull() }

	private companion object {
		const val CATEGORY_MEMORY_PREFS = "normal_favourite_category_memory"
		const val DIALOG_SET_ID = "dialog_set_id"
	}
}

data class OtherSetMembership(val categoryTitle: String, val setTitle: String)

data class FavoriteDialogContent(val setId: Long?, val items: List<ListModel>)
