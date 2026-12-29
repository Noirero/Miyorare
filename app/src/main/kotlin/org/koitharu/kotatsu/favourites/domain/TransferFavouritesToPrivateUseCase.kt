package org.koitharu.kotatsu.favourites.domain

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.data.ensureCategorySets
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupsRepository
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import java.util.Locale
import javax.inject.Inject

/**
 * Copies Normal favourites into the Private library without copying manga metadata or downloaded files.
 * Normal and Private intentionally share the same manga/local-storage records; only the favourite rows
 * and category rows are separated.
 *
 * The transfer is deliberately two-phase: this class verifies the Private rows first and never removes
 * Normal rows as part of [transfer]. A caller may invoke [removeFromNormal] only after a complete result.
 */
class TransferFavouritesToPrivateUseCase @Inject constructor(
	private val session: dagger.Lazy<PrivateFavouritesSession>,
	private val db: MangaDatabase,
	private val contentTypeStore: FavouriteContentTypeStore,
	private val libraryGroupsRepository: LibraryGroupsRepository,
) {

	private inner class TransferGuard(val access: PrivateFavouritesSession.Access, val requested: Int) {
		var processed = 0

		fun checkAccess() {
			if (!access.isValid()) throw TransferSessionExpired(processed, requested)
		}

		suspend fun write(block: suspend () -> Unit) = db.withTransaction {
			checkAccess()
			block()
			checkAccess()
		}
	}

	private suspend fun <T> authenticated(requested: Int, block: suspend TransferGuard.() -> T): T {
		// First access may initialize the process lifecycle observer, which belongs on Main.
		val guard = withContext(Dispatchers.Main.immediate) { TransferGuard(session.get().Access(), requested) }
		return withContext(Dispatchers.IO) {
			guard.checkAccess()
			guard.block().also { guard.checkAccess() }
		}
	}

	suspend fun getPrivateCategories(): List<PrivateTransferCategory> =
		destinationCategories(FavouriteSpace.PRIVATE, ::PrivateTransferCategory)

	suspend fun getNormalCategories(): List<NormalTransferCategory> =
		destinationCategories(FavouriteSpace.NORMAL, ::NormalTransferCategory)

	private suspend fun <T> destinationCategories(space: FavouriteSpace, choice: (Long, String) -> T) = authenticated(0) {
		val type = contentTypeStore.selectedType.value
		db.withTransaction {
			checkAccess()
			val dao = db.getFavouriteCategorySetsDao()
			val titles = dao.getSets(space.dbValue).associate { it.setId to it.title }
			val assignments = dao.getAssignments(space.dbValue).associate { it.categoryId to it.setId }
			db.getFavouriteCategoriesDao().findAllInSpace(space.dbValue).mapNotNull { category ->
				val id = category.categoryId.toLong()
				if (!contentTypeStore.isCategoryForType(id, type)) return@mapNotNull null
				val setTitle = titles[assignments[id]] ?: return@mapNotNull null
				choice(id, "$setTitle / ${category.title}")
			}
		}
	}

	suspend fun transfer(
		ids: Set<Long>,
		destination: PrivateTransferDestination,
		onProgress: (PrivateTransferProgress) -> Unit = {},
	): PrivateTransferResult = authenticated(ids.size) {
		if (ids.isEmpty()) return@authenticated PrivateTransferResult.EMPTY

		val snapshot = collectNormalSnapshot(ids)
		if (snapshot.mangaIds.isEmpty()) {
			return@authenticated PrivateTransferResult(
				requestedCount = ids.size,
				sourceCount = 0,
				verifiedCount = 0,
				failedCount = 0,
				createdCategoryCount = 0,
			)
		}

		val createdCategories = when (destination) {
			PrivateTransferDestination.PreserveCategories -> {
				val mapping = ensurePrivateCategoryMapping(snapshot.categoryIds)
				copyPreservingCategories(snapshot.mangaIds, mapping, onProgress)
				mapping.createdCount
			}

			is PrivateTransferDestination.PrivateCategories -> {
				checkAccess()
				val targetIds = validatePrivateCategories(destination.categoryIds)
				checkAccess()
				copyToPrivateCategories(snapshot.mangaIds, targetIds, onProgress)
				0
			}
		}

		val verified = findPrivateIds(snapshot.mangaIds)
		PrivateTransferResult(
			requestedCount = ids.size,
			sourceCount = snapshot.mangaIds.size,
			verifiedCount = verified.size,
			failedCount = snapshot.mangaIds.size - verified.size,
			createdCategoryCount = createdCategories,
		)
	}

	suspend fun transferToNormal(
		ids: Set<Long>,
		destination: NormalTransferDestination,
		onProgress: (PrivateTransferProgress) -> Unit = {},
	): NormalTransferResult = authenticated(ids.size) {
		if (ids.isEmpty()) return@authenticated NormalTransferResult.EMPTY

		val snapshot = collectPrivateSnapshot(ids)
		if (snapshot.mangaIds.isEmpty()) {
			return@authenticated NormalTransferResult(
				requestedCount = ids.size,
				sourceCount = 0,
				verifiedCount = 0,
				failedCount = 0,
				createdCategoryCount = 0,
			)
		}

		val createdCategories = when (destination) {
			NormalTransferDestination.PreserveCategories -> {
				val mapping = ensureNormalCategoryMapping(snapshot.categoryIds)
				copyPrivatePreservingCategories(snapshot.mangaIds, mapping, onProgress)
				mapping.createdCount
			}

			is NormalTransferDestination.NormalCategories -> {
				val targetIds = validateNormalCategories(destination.categoryIds)
				copyToNormalCategories(snapshot.mangaIds, targetIds, onProgress)
				0
			}
		}

		val verified = findNormalIds(snapshot.mangaIds)
		NormalTransferResult(
			requestedCount = ids.size,
			sourceCount = snapshot.mangaIds.size,
			verifiedCount = verified.size,
			failedCount = snapshot.mangaIds.size - verified.size,
			createdCategoryCount = createdCategories,
		)
	}

	/** Remove the titles from Private only after a verified Normal copy. Shared downloads stay untouched. */
	suspend fun removeFromPrivate(ids: Set<Long>) = authenticated(ids.size) {
		if (ids.isEmpty()) return@authenticated
		val timestamp = System.currentTimeMillis()
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			write {
				val placeholders = placeholders(chunk.size)
				val args = ArrayList<Any?>(chunk.size + 1).apply {
					add(timestamp)
					addAll(chunk)
				}.toTypedArray()
				db.openHelper.writableDatabase.execSQL(
					"UPDATE private_favourites SET deleted_at = ? WHERE deleted_at = 0 AND manga_id IN ($placeholders)",
					args,
				)
			}
			processed += chunk.size
		}
		write {
			db.getChaptersDao().gc()
			libraryGroupsRepository.repairInvalidGroups(FavouriteSpace.PRIVATE)
		}
	}

	/** Remove the titles from Normal only. Private rows and shared downloaded files remain untouched. */
	suspend fun removeFromNormal(ids: Set<Long>) = authenticated(ids.size) {
		if (ids.isEmpty()) return@authenticated
		val timestamp = System.currentTimeMillis()
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			write {
				val placeholders = placeholders(chunk.size)
				val args = ArrayList<Any?>(chunk.size + 1).apply {
					add(timestamp)
					addAll(chunk)
				}.toTypedArray()
				db.openHelper.writableDatabase.execSQL(
					"UPDATE favourites SET deleted_at = ? WHERE deleted_at = 0 AND manga_id IN ($placeholders)",
					args,
				)
			}
			processed += chunk.size
		}
		write {
			db.getChaptersDao().gc()
			libraryGroupsRepository.repairInvalidGroups()
		}
	}

	private suspend fun collectNormalSnapshot(ids: Set<Long>): NormalSnapshot {
		val mangaIds = LinkedHashSet<Long>(ids.size)
		val categoryIds = LinkedHashSet<Long>()
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			val query = SimpleSQLiteQuery(
				"SELECT manga_id, category_id FROM favourites WHERE deleted_at = 0 AND manga_id IN (${placeholders(chunk.size)})",
				chunk.map { it as Any }.toTypedArray(),
			)
			db.openHelper.readableDatabase.query(query).use { cursor ->
				while (cursor.moveToNext()) {
					mangaIds += cursor.getLong(0)
					categoryIds += cursor.getLong(1)
				}
			}
		}
		return NormalSnapshot(mangaIds, categoryIds)
	}

	private suspend fun TransferGuard.ensurePrivateCategoryMapping(sourceCategoryIds: Set<Long>): CategoryMapping {
		val dao = db.getFavouriteCategoriesDao()
		val normal = dao.findAll()
			.filter { it.categoryId.toLong() in sourceCategoryIds }
			.sortedBy { it.sortKey }
		checkAccess()
		val privateCategories = dao.findAllInSpace(FavouriteSpace.PRIVATE.dbValue).toMutableList()
		val mapping = LinkedHashMap<Long, Long>(normal.size)
		val targetTypes = LinkedHashMap<Long, FavouriteContentType>()
		var createdCount = 0
		val targetSets = HashMap<Long, FavouriteCategorySetEntity>()
		val targetAssignments = db.getFavouriteCategorySetsDao().getAssignments(FavouriteSpace.PRIVATE.dbValue).associateBy { it.categoryId }.toMutableMap()
		val nextPositions = HashMap<Long, Int>()

		write {
			for (source in normal) {
				checkAccess()
				val sourceSetId = checkNotNull(db.getFavouriteCategorySetsDao().getAssignment(source.categoryId.toLong())).setId
				val targetSet = targetSets.getOrPut(sourceSetId) { resolveTransferSet(sourceSetId, FavouriteSpace.PRIVATE) }
				val type = categoryType(source.categoryId.toLong())
				val key = categoryKey(source.title, type)
				val existing = privateCategories.firstOrNull {
					targetAssignments[it.categoryId.toLong()]?.setId == targetSet.setId && categoryKey(it.title, categoryType(it.categoryId.toLong())) == key
				}
				val targetId = if (existing != null) {
					existing.categoryId.toLong()
				} else {
					val clone = FavouriteCategoryEntity(
						categoryId = 0,
						createdAt = source.createdAt,
						sortKey = nextPositions.getOrPut(targetSet.setId) {
							(db.getFavouriteCategorySetsDao().getCategories(targetSet.setId, FavouriteSpace.PRIVATE.dbValue).maxOfOrNull { it.sortKey } ?: -1) + 1
						}.also { nextPositions[targetSet.setId] = it + 1 },
						title = source.title,
						order = source.order,
						track = false,
						downloadNewChapters = false,
						isVisibleInLibrary = source.isVisibleInLibrary,
						deletedAt = 0L,
						space = FavouriteSpace.PRIVATE.dbValue,
					)
					val id = dao.insert(clone)
					val assignment = checkNotNull(db.getFavouriteCategorySetsDao().getAssignment(id)).copy(setId = targetSet.setId)
					db.getFavouriteCategorySetsDao().assign(assignment)
					targetAssignments[id] = assignment
					privateCategories += clone.copy(categoryId = id.toInt())
					createdCount++
					id
				}
				mapping[source.categoryId.toLong()] = targetId
				targetTypes[targetId] = type
			}
		}

		// Content type is preference-backed rather than a Room column. Apply it after the DB transaction.
		for ((targetId, type) in targetTypes) {
			checkAccess()
			contentTypeStore.setCategoryType(targetId, type)
		}
		return CategoryMapping(mapping, createdCount)
	}

	/** Explicit cross-space copying matches placement by title, while creating independent UUIDs.
	 * Category matching is then scoped to that target Set, so same-title categories cannot collapse.
	 * This is a copy operation; neither space shares a persistent Set/category identity with the other.
	 */
	private suspend fun resolveTransferSet(sourceId: Long, targetSpace: FavouriteSpace): FavouriteCategorySetEntity {
		val dao = db.getFavouriteCategorySetsDao()
		val source = checkNotNull(dao.findSet(sourceId))
		require(source.space != targetSpace.dbValue && source.deletedAt == 0L)
		val targets = db.ensureCategorySets(targetSpace)
		targets.firstOrNull { CategorySetIdentity.normalizeTitle(it.title) == CategorySetIdentity.normalizeTitle(source.title) }?.let { return it }
		val now = System.currentTimeMillis()
		val entity = FavouriteCategorySetEntity(syncKey = java.util.UUID.randomUUID().toString(), title = source.title,
			sortKey = (targets.maxOfOrNull { it.sortKey } ?: -1) + 1, createdAt = now, updatedAt = now, space = targetSpace.dbValue)
		return entity.copy(setId = dao.insert(entity))
	}

	private suspend fun TransferGuard.validatePrivateCategories(ids: Set<Long>): Set<Long> {
		require(ids.isNotEmpty()) { "At least one Private category is required" }
		val expectedType = contentTypeStore.selectedType.value
		val dao = db.getFavouriteCategoriesDao()
		return ids.mapTo(LinkedHashSet(ids.size)) { id ->
			checkAccess()
			val category = dao.find(id.toInt())
			require(category.space == FavouriteSpace.PRIVATE.dbValue) { "Category $id is not Private" }
			require(contentTypeStore.isCategoryForType(id, expectedType)) { "Category $id has a different content type" }
			id
		}
	}

	private suspend fun TransferGuard.copyPreservingCategories(
		mangaIds: Set<Long>,
		mapping: CategoryMapping,
		onProgress: (PrivateTransferProgress) -> Unit,
	) {
		require(mapping.ids.isNotEmpty()) { "No active Normal categories were found for the selected manga" }
		for (chunk in mangaIds.chunked(SQL_CHUNK_SIZE)) {
			write {
				val writable = db.openHelper.writableDatabase
				val placeholders = placeholders(chunk.size)
				for ((sourceCategoryId, targetCategoryId) in mapping.ids) {
					val updateArgs = ArrayList<Any?>(chunk.size + 1).apply {
						add(targetCategoryId)
						addAll(chunk)
					}.toTypedArray()
					writable.execSQL(
						"UPDATE private_favourites SET deleted_at = 0 WHERE category_id = ? AND manga_id IN ($placeholders)",
						updateArgs,
					)

					val insertArgs = ArrayList<Any?>(chunk.size + 2).apply {
						add(targetCategoryId)
						add(sourceCategoryId)
						addAll(chunk)
					}.toTypedArray()
					writable.execSQL(
						"""
						INSERT OR IGNORE INTO private_favourites
							(manga_id, category_id, sort_key, pinned, created_at, deleted_at)
						SELECT manga_id, ?, sort_key, pinned, created_at, 0
						FROM favourites
						WHERE deleted_at = 0 AND category_id = ? AND manga_id IN ($placeholders)
						""".trimIndent(),
						insertArgs,
					)
				}
			}
			processed += chunk.size
			onProgress(PrivateTransferProgress(processed, mangaIds.size))
		}
	}

	private suspend fun TransferGuard.copyToPrivateCategories(
		mangaIds: Set<Long>,
		targetCategoryIds: Set<Long>,
		onProgress: (PrivateTransferProgress) -> Unit,
	) {
		for (chunk in mangaIds.chunked(SQL_CHUNK_SIZE)) {
			write {
				val writable = db.openHelper.writableDatabase
				val placeholders = placeholders(chunk.size)
				for (targetCategoryId in targetCategoryIds) {
					val updateArgs = ArrayList<Any?>(chunk.size + 1).apply {
						add(targetCategoryId)
						addAll(chunk)
					}.toTypedArray()
					writable.execSQL(
						"UPDATE private_favourites SET deleted_at = 0 WHERE category_id = ? AND manga_id IN ($placeholders)",
						updateArgs,
					)

					val insertArgs = ArrayList<Any?>(chunk.size + 1).apply {
						add(targetCategoryId)
						addAll(chunk)
					}.toTypedArray()
					writable.execSQL(
						"""
						INSERT OR IGNORE INTO private_favourites
							(manga_id, category_id, sort_key, pinned, created_at, deleted_at)
						SELECT manga_id, ?, 0, 0, MIN(created_at), 0
						FROM favourites
						WHERE deleted_at = 0 AND manga_id IN ($placeholders)
						GROUP BY manga_id
						""".trimIndent(),
						insertArgs,
					)
				}
			}
			processed += chunk.size
			onProgress(PrivateTransferProgress(processed, mangaIds.size))
		}
	}

	private fun TransferGuard.findPrivateIds(ids: Set<Long>): Set<Long> {
		val result = LinkedHashSet<Long>(ids.size)
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			checkAccess()
			val query = SimpleSQLiteQuery(
				"SELECT DISTINCT manga_id FROM private_favourites WHERE deleted_at = 0 AND manga_id IN (${placeholders(chunk.size)})",
				chunk.map { it as Any }.toTypedArray(),
			)
			db.openHelper.readableDatabase.query(query).use { cursor ->
				while (cursor.moveToNext()) result += cursor.getLong(0)
			}
		}
		return result
	}

	private suspend fun TransferGuard.collectPrivateSnapshot(ids: Set<Long>): PrivateSnapshot {
		val mangaIds = LinkedHashSet<Long>(ids.size)
		val categoryIds = LinkedHashSet<Long>()
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			checkAccess()
			val query = SimpleSQLiteQuery(
				"SELECT manga_id, category_id FROM private_favourites WHERE deleted_at = 0 AND manga_id IN (${placeholders(chunk.size)})",
				chunk.map { it as Any }.toTypedArray(),
			)
			db.openHelper.readableDatabase.query(query).use { cursor ->
				while (cursor.moveToNext()) {
					mangaIds += cursor.getLong(0)
					categoryIds += cursor.getLong(1)
				}
			}
		}
		return PrivateSnapshot(mangaIds, categoryIds)
	}

	private suspend fun TransferGuard.ensureNormalCategoryMapping(sourceCategoryIds: Set<Long>): CategoryMapping {
		checkAccess()
		val dao = db.getFavouriteCategoriesDao()
		val sourceCategories = dao.findAllInSpace(FavouriteSpace.PRIVATE.dbValue)
			.filter { it.categoryId.toLong() in sourceCategoryIds }
			.sortedBy { it.sortKey }
		val normalCategories = dao.findAll().toMutableList()
		val mapping = LinkedHashMap<Long, Long>(sourceCategories.size)
		val targetTypes = LinkedHashMap<Long, FavouriteContentType>()
		var createdCount = 0
		val targetSets = HashMap<Long, FavouriteCategorySetEntity>()
		val targetAssignments = db.getFavouriteCategorySetsDao().getAssignments(FavouriteSpace.NORMAL.dbValue).associateBy { it.categoryId }.toMutableMap()
		val nextPositions = HashMap<Long, Int>()

		write {
			for (source in sourceCategories) {
				checkAccess()
				val sourceSetId = checkNotNull(db.getFavouriteCategorySetsDao().getAssignment(source.categoryId.toLong())).setId
				val targetSet = targetSets.getOrPut(sourceSetId) { resolveTransferSet(sourceSetId, FavouriteSpace.NORMAL) }
				val type = categoryType(source.categoryId.toLong())
				val key = categoryKey(source.title, type)
				val existing = normalCategories.firstOrNull {
					targetAssignments[it.categoryId.toLong()]?.setId == targetSet.setId && categoryKey(it.title, categoryType(it.categoryId.toLong())) == key
				}
				val targetId = if (existing != null) {
					existing.categoryId.toLong()
				} else {
					val clone = FavouriteCategoryEntity(
						categoryId = 0,
						createdAt = source.createdAt,
						sortKey = nextPositions.getOrPut(targetSet.setId) {
							(db.getFavouriteCategorySetsDao().getCategories(targetSet.setId, FavouriteSpace.NORMAL.dbValue).maxOfOrNull { it.sortKey } ?: -1) + 1
						}.also { nextPositions[targetSet.setId] = it + 1 },
						title = source.title,
						order = source.order,
						track = false,
						downloadNewChapters = false,
						isVisibleInLibrary = source.isVisibleInLibrary,
						deletedAt = 0L,
						space = FavouriteSpace.NORMAL.dbValue,
					)
					val id = dao.insert(clone)
					val assignment = checkNotNull(db.getFavouriteCategorySetsDao().getAssignment(id)).copy(setId = targetSet.setId)
					db.getFavouriteCategorySetsDao().assign(assignment)
					targetAssignments[id] = assignment
					normalCategories += clone.copy(categoryId = id.toInt())
					createdCount++
					id
				}
				mapping[source.categoryId.toLong()] = targetId
				targetTypes[targetId] = type
			}
		}

		for ((targetId, type) in targetTypes) {
			checkAccess()
			contentTypeStore.setCategoryType(targetId, type)
		}
		return CategoryMapping(mapping, createdCount)
	}

	private suspend fun validateNormalCategories(ids: Set<Long>): Set<Long> {
		require(ids.isNotEmpty()) { "At least one Normal category is required" }
		val expectedType = contentTypeStore.selectedType.value
		val dao = db.getFavouriteCategoriesDao()
		return ids.mapTo(LinkedHashSet(ids.size)) { id ->
			val category = dao.find(id.toInt())
			require(category.space == FavouriteSpace.NORMAL.dbValue) { "Category $id is not Normal" }
			require(contentTypeStore.isCategoryForType(id, expectedType)) { "Category $id has a different content type" }
			id
		}
	}

	private suspend fun TransferGuard.copyPrivatePreservingCategories(
		mangaIds: Set<Long>,
		mapping: CategoryMapping,
		onProgress: (PrivateTransferProgress) -> Unit,
	) {
		require(mapping.ids.isNotEmpty()) { "No active Private categories were found for the selected manga" }
		for (chunk in mangaIds.chunked(SQL_CHUNK_SIZE)) {
			write {
				val writable = db.openHelper.writableDatabase
				val placeholders = placeholders(chunk.size)
				for ((sourceCategoryId, targetCategoryId) in mapping.ids) {
					val updateArgs = ArrayList<Any?>(chunk.size + 1).apply {
						add(targetCategoryId)
						addAll(chunk)
					}.toTypedArray()
					writable.execSQL(
						"UPDATE favourites SET deleted_at = 0 WHERE category_id = ? AND manga_id IN ($placeholders)",
						updateArgs,
					)

					val insertArgs = ArrayList<Any?>(chunk.size + 2).apply {
						add(targetCategoryId)
						add(sourceCategoryId)
						addAll(chunk)
					}.toTypedArray()
					writable.execSQL(
						"""
						INSERT OR IGNORE INTO favourites
							(manga_id, category_id, sort_key, pinned, created_at, deleted_at)
						SELECT manga_id, ?, sort_key, pinned, created_at, 0
						FROM private_favourites
						WHERE deleted_at = 0 AND category_id = ? AND manga_id IN ($placeholders)
						""".trimIndent(),
						insertArgs,
					)
				}
			}
			processed += chunk.size
			onProgress(PrivateTransferProgress(processed, mangaIds.size))
		}
	}

	private suspend fun TransferGuard.copyToNormalCategories(
		mangaIds: Set<Long>,
		targetCategoryIds: Set<Long>,
		onProgress: (PrivateTransferProgress) -> Unit,
	) {
		for (chunk in mangaIds.chunked(SQL_CHUNK_SIZE)) {
			write {
				val writable = db.openHelper.writableDatabase
				val placeholders = placeholders(chunk.size)
				for (targetCategoryId in targetCategoryIds) {
					val updateArgs = ArrayList<Any?>(chunk.size + 1).apply {
						add(targetCategoryId)
						addAll(chunk)
					}.toTypedArray()
					writable.execSQL(
						"UPDATE favourites SET deleted_at = 0 WHERE category_id = ? AND manga_id IN ($placeholders)",
						updateArgs,
					)

					val insertArgs = ArrayList<Any?>(chunk.size + 1).apply {
						add(targetCategoryId)
						addAll(chunk)
					}.toTypedArray()
					writable.execSQL(
						"""
						INSERT OR IGNORE INTO favourites
							(manga_id, category_id, sort_key, pinned, created_at, deleted_at)
						SELECT manga_id, ?, 0, 0, MIN(created_at), 0
						FROM private_favourites
						WHERE deleted_at = 0 AND manga_id IN ($placeholders)
						GROUP BY manga_id
						""".trimIndent(),
						insertArgs,
					)
				}
			}
			processed += chunk.size
			onProgress(PrivateTransferProgress(processed, mangaIds.size))
		}
	}

	private fun TransferGuard.findNormalIds(ids: Set<Long>): Set<Long> {
		val result = LinkedHashSet<Long>(ids.size)
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			checkAccess()
			val query = SimpleSQLiteQuery(
				"SELECT DISTINCT manga_id FROM favourites WHERE deleted_at = 0 AND manga_id IN (${placeholders(chunk.size)})",
				chunk.map { it as Any }.toTypedArray(),
			)
			db.openHelper.readableDatabase.query(query).use { cursor ->
				while (cursor.moveToNext()) result += cursor.getLong(0)
			}
		}
		return result
	}

	private fun categoryType(categoryId: Long): FavouriteContentType =
		if (contentTypeStore.isCategoryForType(categoryId, FavouriteContentType.NOVEL)) {
			FavouriteContentType.NOVEL
		} else {
			FavouriteContentType.MANGA
		}

	private fun categoryKey(title: String, type: FavouriteContentType): String =
		"${title.trim().lowercase(Locale.ROOT)}:${type.name}"

	private fun placeholders(size: Int): String = List(size) { "?" }.joinToString(",")

	private data class NormalSnapshot(
		val mangaIds: LinkedHashSet<Long>,
		val categoryIds: LinkedHashSet<Long>,
	)

	private data class PrivateSnapshot(
		val mangaIds: LinkedHashSet<Long>,
		val categoryIds: LinkedHashSet<Long>,
	)

	private data class CategoryMapping(
		val ids: LinkedHashMap<Long, Long>,
		val createdCount: Int,
	)

	private companion object {
		const val SQL_CHUNK_SIZE = 300
	}
}

/** Committed batches only. No verification or source removal is implied. */
internal class TransferSessionExpired(val processed: Int, val requested: Int) : IllegalStateException()

sealed interface PrivateTransferDestination {
	data object PreserveCategories : PrivateTransferDestination
	data class PrivateCategories(val categoryIds: Set<Long>) : PrivateTransferDestination
}

sealed interface NormalTransferDestination {
	data object PreserveCategories : NormalTransferDestination
	data class NormalCategories(val categoryIds: Set<Long>) : NormalTransferDestination
}

data class NormalTransferCategory(
	val id: Long,
	val title: String,
)

data class NormalTransferResult(
	val requestedCount: Int,
	val sourceCount: Int,
	val verifiedCount: Int,
	val failedCount: Int,
	val createdCategoryCount: Int,
) {
	val isComplete: Boolean
		get() = sourceCount > 0 && failedCount == 0 && verifiedCount == sourceCount

	companion object {
		val EMPTY = NormalTransferResult(0, 0, 0, 0, 0)
	}
}

data class PrivateTransferCategory(
	val id: Long,
	val title: String,
)

data class PrivateTransferProgress(
	val processed: Int,
	val total: Int,
)

data class PrivateTransferResult(
	val requestedCount: Int,
	val sourceCount: Int,
	val verifiedCount: Int,
	val failedCount: Int,
	val createdCategoryCount: Int,
) {
	val isComplete: Boolean
		get() = sourceCount > 0 && failedCount == 0 && verifiedCount == sourceCount

	companion object {
		val EMPTY = PrivateTransferResult(0, 0, 0, 0, 0)
	}
}
