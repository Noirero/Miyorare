package org.koitharu.kotatsu.favourites.domain

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity
import org.koitharu.kotatsu.favourites.data.FavouriteMembershipTime
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.ensureCategorySets
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupsRepository
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import java.util.Locale
import javax.inject.Inject

/** Copy memberships first. Only a verified copy can authorize a separate source removal. */
class TransferFavouritesToPrivateUseCase @Inject constructor(
	private val session: dagger.Lazy<PrivateFavouritesSession>,
	private val db: MangaDatabase,
	private val contentTypeStore: FavouriteContentTypeStore,
	private val libraryGroupsRepository: LibraryGroupsRepository,
) {
	suspend fun getPrivateCategories(type: FavouriteContentType) = withContext(Dispatchers.IO) {
		check(session.get().isUnlocked.value)
		val categories = choices(FavouriteSpace.PRIVATE, type)
		check(session.get().isUnlocked.value)
		categories
	}

	suspend fun getNormalCategories(type: FavouriteContentType) = withContext(Dispatchers.IO) {
		choices(FavouriteSpace.NORMAL, type)
	}

	private fun choices(space: FavouriteSpace, type: FavouriteContentType) = buildList {
		val query = "SELECT c.category_id, c.title, s.title ${activeCategories(space)} " +
			"ORDER BY s.sort_key, s.sync_key, c.sort_key, c.category_id"
		db.openHelper.readableDatabase.query(query).use { cursor ->
			while (cursor.moveToNext()) {
				val id = cursor.getLong(0)
				if (contentTypeStore.isCategoryForType(id, type)) {
					add(TransferCategory(id, cursor.getString(1), cursor.getString(2)))
				}
			}
		}
	}

	suspend fun transfer(
		ids: Set<Long>,
		destination: PrivateTransferDestination,
		onProgress: (PrivateTransferProgress) -> Unit = {},
	): TransferResult = withContext(Dispatchers.IO) {
		when (destination) {
			PrivateTransferDestination.PreserveCategories -> copy(ids, FavouriteSpace.NORMAL, null, null, onProgress)
			is PrivateTransferDestination.PrivateCategories ->
				copy(ids, FavouriteSpace.NORMAL, destination.categoryIds, destination.type, onProgress)
		}
	}

	suspend fun transferToNormal(
		ids: Set<Long>,
		destination: NormalTransferDestination,
		onProgress: (PrivateTransferProgress) -> Unit = {},
	): TransferResult = withContext(Dispatchers.IO) {
		when (destination) {
			NormalTransferDestination.PreserveCategories -> copy(ids, FavouriteSpace.PRIVATE, null, null, onProgress)
			is NormalTransferDestination.NormalCategories ->
				copy(ids, FavouriteSpace.PRIVATE, destination.categoryIds, destination.type, onProgress)
		}
	}

	private suspend fun copy(
		ids: Set<Long>,
		source: FavouriteSpace,
		selected: Set<Long>?,
		type: FavouriteContentType?,
		onProgress: (PrivateTransferProgress) -> Unit,
	): TransferResult {
		val target = source.other
		val chosen = selected?.toSet()
		fun checkAccess() {
			if (chosen != null && target == FavouriteSpace.PRIVATE) check(session.get().isUnlocked.value)
		}
		checkAccess()
		val original = memberships(source, ids)
		if (original.isEmpty()) return TransferResult(ids.size, source, original, emptyMap(), emptyMap(), 0)
		val mapping = if (chosen == null) {
			ensureCategoryMapping(original.values.flatMapTo(HashSet()) { it }, source)
		} else {
			require(chosen.isNotEmpty())
			CategoryMapping(emptyMap(), chosen.associateWith { requireNotNull(type) }, 0)
		}
		val required = original.mapValues { (_, categories) ->
			chosen ?: categories.mapTo(LinkedHashSet(), mapping.ids::getValue)
		}
		var processed = 0
		// Keep one visibility barrier across bounded writer transactions, including cancellation.
		PrivateFavouritesIsolation.withConditionalSearchVisibilityMutation { begin ->
			for (chunk in original.keys.chunked(SQL_CHUNK_SIZE)) {
				db.withTransaction {
					checkAccess()
					val active = memberships(source, chunk)
					check(chunk.all { active[it] == original[it] })
					val targets = chosen ?: chunk.flatMapTo(HashSet()) { required.getValue(it) }
					check(validTargets(target, mapping.types, targets).size == targets.size)
					val before = memberships(target, chunk)
					if (chunk.any { !before[it].orEmpty().containsAll(required.getValue(it)) }) {
						checkAccess()
						begin()
						if (chosen == null) {
							val byCategory = LinkedHashMap<Long, MutableList<Long>>()
							for ((id, categories) in active) for (category in categories) {
								byCategory.getOrPut(category) { ArrayList() }.add(id)
							}
							for ((category, pairs) in byCategory) {
								copyPairs(source, pairs, category, mapping.ids.getValue(category))
							}
						} else {
							for (category in chosen) copyPairs(source, chunk, null, category)
						}
					}
					checkAccess()
					val copied = memberships(target, chunk)
					check(chunk.all { copied[it].orEmpty().containsAll(required.getValue(it)) })
				}
				processed += chunk.size
				onProgress(PrivateTransferProgress(processed, original.size))
			}
		}
		// Earlier chunks may have changed while a later chunk was committing.
		return db.withTransaction {
			checkAccess()
			val valid = validTargets(target, mapping.types)
			val copied = memberships(target, original.keys)
			val verified = required.filter { (id, expected) ->
				valid.containsAll(expected) && copied[id].orEmpty().containsAll(expected)
			}
			TransferResult(ids.size, source, original, verified, mapping.types, mapping.createdCount)
		}
	}

	private fun copyPairs(source: FavouriteSpace, ids: List<Long>, from: Long?, to: Long) {
		val writable = db.openHelper.writableDatabase
		// ids is already restricted to the source category for PreserveCategories.
		val args = arrayOf<Any>(to, *ids.toTypedArray())
		writable.execSQL(
			"UPDATE ${source.other.table} SET deleted_at = 0 WHERE category_id = ? AND deleted_at != 0 " +
				"AND manga_id IN (${placeholders(ids.size)})",
			args,
		)
		val fields = if (from == null) "0, 0, MIN(f.created_at)" else "f.sort_key, f.pinned, f.created_at"
		val scope = if (from == null) "GROUP BY f.manga_id" else "AND f.category_id = ?"
		writable.execSQL(
			"""
			INSERT OR IGNORE INTO ${source.other.table}
				(manga_id, category_id, sort_key, pinned, created_at, deleted_at)
			SELECT f.manga_id, ?, $fields, 0
			FROM ${source.table} f INNER JOIN favourite_categories c ON c.category_id = f.category_id
			WHERE c.space = ${source.dbValue} AND c.deleted_at = 0 AND f.deleted_at = 0
				AND f.manga_id IN (${placeholders(ids.size)}) $scope
			""".trimIndent(),
			if (from == null) args else args + from,
		)
	}

	private fun memberships(space: FavouriteSpace, ids: Collection<Long>): Map<Long, Set<Long>> {
		val result = LinkedHashMap<Long, MutableSet<Long>>()
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			val query = SimpleSQLiteQuery(
				"""
				SELECT f.manga_id, f.category_id FROM ${space.table} f
				INNER JOIN favourite_categories c ON c.category_id = f.category_id
				WHERE c.space = ${space.dbValue} AND c.deleted_at = 0 AND f.deleted_at = 0
					AND f.manga_id IN (${placeholders(chunk.size)})
				""".trimIndent(),
				chunk.toTypedArray(),
			)
			db.openHelper.readableDatabase.query(query).use { cursor ->
				while (cursor.moveToNext()) result.getOrPut(cursor.getLong(0)) { LinkedHashSet() }.add(cursor.getLong(1))
			}
		}
		return result
	}

	private fun activeCategories(space: FavouriteSpace) = """
		FROM favourite_categories c
		INNER JOIN favourite_category_set_assignments a ON a.category_id = c.category_id
		INNER JOIN favourite_category_sets s ON s.set_id = a.set_id AND s.space = c.space
		WHERE c.space = ${space.dbValue} AND c.deleted_at = 0 AND s.deleted_at = 0
	""".trimIndent()

	private fun validTargets(
		space: FavouriteSpace, types: Map<Long, FavouriteContentType>, ids: Set<Long> = types.keys,
	): Set<Long> = buildSet {
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			val query = SimpleSQLiteQuery(
				"SELECT c.category_id ${activeCategories(space)} AND c.category_id IN (${placeholders(chunk.size)})",
				chunk.toTypedArray(),
			)
			db.openHelper.readableDatabase.query(query).use { cursor ->
				while (cursor.moveToNext()) {
					val id = cursor.getLong(0)
					if (contentTypeStore.isCategoryForType(id, types.getValue(id))) add(id)
				}
			}
		}
	}

	/** File removal cannot join Room. Check before touching files and again before changing membership. */
	suspend fun verifyNormalRemoval(result: TransferResult) = withContext(Dispatchers.IO) {
		db.withTransaction { verifyRemoval(result, FavouriteSpace.NORMAL) }
	}

	suspend fun removeFromNormal(result: TransferResult) = remove(result, FavouriteSpace.NORMAL)
	suspend fun removeFromPrivate(result: TransferResult) = remove(result, FavouriteSpace.PRIVATE)

	private suspend fun verifyRemoval(result: TransferResult, source: FavouriteSpace) {
		check(result.source == source && result.isComplete)
		val ids = result.verifiedIds
		check(memberships(source, ids) == result.original)
		val valid = validTargets(source.other, result.types)
		val copies = memberships(source.other, ids)
		check(result.verified.all { (id, expected) ->
			valid.containsAll(expected) && copies[id].orEmpty().containsAll(expected)
		})
	}

	private suspend fun remove(result: TransferResult, source: FavouriteSpace) = withContext(Dispatchers.IO) {
		PrivateFavouritesIsolation.withConditionalSearchVisibilityTransaction(db) { begin ->
			verifyRemoval(result, source)
			val timestamp = FavouriteMembershipTime.next()
			begin()
			for (chunk in result.verifiedIds.chunked(SQL_CHUNK_SIZE)) {
				db.openHelper.writableDatabase.execSQL(
					"UPDATE ${source.table} SET deleted_at = ? WHERE deleted_at = 0 " +
						"AND manga_id IN (${placeholders(chunk.size)}) AND category_id IN " +
						"(SELECT category_id FROM favourite_categories WHERE space = ${source.dbValue} AND deleted_at = 0)",
					arrayOf<Any>(timestamp, *chunk.toTypedArray()),
				)
			}
		}
		db.getChaptersDao().gc()
		libraryGroupsRepository.repairInvalidGroups(source)
	}

	private suspend fun ensureCategoryMapping(sourceCategoryIds: Set<Long>, sourceSpace: FavouriteSpace): CategoryMapping {
		val target = sourceSpace.other
		val dao = db.getFavouriteCategoriesDao()
		val sets = db.getFavouriteCategorySetsDao()
		val mapping = LinkedHashMap<Long, Long>()
		val types = LinkedHashMap<Long, FavouriteContentType>()
		val created = LinkedHashSet<Long>()
		db.withTransaction {
			val sources = dao.findAllInSpace(sourceSpace.dbValue).filter { it.categoryId.toLong() in sourceCategoryIds }
			check(sources.size == sourceCategoryIds.size)
			val categories = dao.findAllInSpace(target.dbValue).toMutableList()
			val targetSets = HashMap<Long, FavouriteCategorySetEntity>()
			val assignments = sets.getAssignments(target.dbValue).associateBy { it.categoryId }.toMutableMap()
			val nextPositions = HashMap<Long, Int>()
			for (source in sources) {
				val sourceId = source.categoryId.toLong()
				val sourceSetId = checkNotNull(sets.getAssignment(sourceId)).setId
				val targetSet = targetSets.getOrPut(sourceSetId) { resolveTransferSet(sourceSetId, target) }
				val type = categoryType(sourceId)
				val key = categoryKey(source.title, type)
				val existing = categories.firstOrNull {
					val id = it.categoryId.toLong()
					assignments[id]?.setId == targetSet.setId && categoryKey(it.title, types[id] ?: categoryType(id)) == key
				}
				val targetId = existing?.categoryId?.toLong() ?: run {
					val clone = source.copy(
						categoryId = 0,
						sortKey = nextPositions.getOrPut(targetSet.setId) {
							(sets.getCategories(targetSet.setId, target.dbValue).maxOfOrNull { it.sortKey } ?: -1) + 1
						}.also { nextPositions[targetSet.setId] = it + 1 },
						track = false,
						downloadNewChapters = false,
						space = target.dbValue,
					)
					val id = dao.insert(clone)
					val assignment = checkNotNull(sets.getAssignment(id)).copy(setId = targetSet.setId)
					sets.assign(assignment)
					assignments[id] = assignment
					categories += clone.copy(categoryId = id.toInt())
					created += id
					id
				}
				mapping[sourceId] = targetId
				types[targetId] = type
			}
		}
		// Category types live in preferences. Never overwrite an existing category's type.
		for (id in created) contentTypeStore.setCategoryType(id, types.getValue(id))
		return CategoryMapping(mapping, types, created.size)
	}

	private suspend fun resolveTransferSet(sourceId: Long, targetSpace: FavouriteSpace): FavouriteCategorySetEntity {
		val dao = db.getFavouriteCategorySetsDao()
		val source = checkNotNull(dao.findSet(sourceId))
		require(source.space == targetSpace.other.dbValue && source.deletedAt == 0L)
		val targets = db.ensureCategorySets(targetSpace)
		targets.firstOrNull { CategorySetIdentity.normalizeTitle(it.title) == CategorySetIdentity.normalizeTitle(source.title) }?.let { return it }
		val now = System.currentTimeMillis()
		val entity = FavouriteCategorySetEntity(syncKey = java.util.UUID.randomUUID().toString(), title = source.title,
			sortKey = (targets.maxOfOrNull { it.sortKey } ?: -1) + 1, createdAt = now, updatedAt = now, space = targetSpace.dbValue)
		return entity.copy(setId = dao.insert(entity))
	}

	private fun categoryType(id: Long) = if (contentTypeStore.isCategoryForType(id, FavouriteContentType.NOVEL)) {
		FavouriteContentType.NOVEL
	} else FavouriteContentType.MANGA

	private fun categoryKey(title: String, type: FavouriteContentType): String =
		"${title.trim().lowercase(Locale.ROOT)}:${type.name}"

	private fun placeholders(size: Int): String = List(size) { "?" }.joinToString(",")

	private val FavouriteSpace.other get() = if (this == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
	private val FavouriteSpace.table get() = if (this == FavouriteSpace.NORMAL) "favourites" else "private_favourites"

	private data class CategoryMapping(
		val ids: Map<Long, Long>,
		val types: Map<Long, FavouriteContentType>,
		val createdCount: Int,
	)

	private companion object {
		const val SQL_CHUNK_SIZE = 300
	}
}

sealed interface PrivateTransferDestination {
	data object PreserveCategories : PrivateTransferDestination
	data class PrivateCategories(val categoryIds: Set<Long>, val type: FavouriteContentType) : PrivateTransferDestination
}

sealed interface NormalTransferDestination {
	data object PreserveCategories : NormalTransferDestination
	data class NormalCategories(val categoryIds: Set<Long>, val type: FavouriteContentType) : NormalTransferDestination
}

data class TransferCategory(val id: Long, val title: String, val setTitle: String)

data class PrivateTransferProgress(val processed: Int, val total: Int)

class TransferResult internal constructor(
	val requestedCount: Int,
	internal val source: FavouriteSpace,
	internal val original: Map<Long, Set<Long>>,
	internal val verified: Map<Long, Set<Long>>,
	internal val types: Map<Long, FavouriteContentType>,
	val createdCategoryCount: Int,
) {
	val sourceCount get() = original.size
	val verifiedIds get() = verified.keys
	val verifiedCount get() = verified.size
	val failedCount get() = requestedCount - verifiedCount
	val isComplete get() = requestedCount > 0 && failedCount == 0
}
