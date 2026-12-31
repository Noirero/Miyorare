package org.koitharu.kotatsu.favourites.domain

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity
import org.koitharu.kotatsu.favourites.data.FavouriteMembershipTime
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.ensureCategorySets
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupsRepository
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/** Copy category memberships first. Only the verified result can remove the original selection. */
class TransferFavouritesToPrivateUseCase @Inject constructor(
	private val session: dagger.Lazy<PrivateFavouritesSession>,
	private val db: MangaDatabase,
	private val contentTypeStore: FavouriteContentTypeStore,
	private val libraryGroupsRepository: LibraryGroupsRepository,
) {
	private inner class TransferGuard(val access: PrivateFavouritesSession.Access, val requested: Int) {
		var processed = 0

		suspend fun checkAccess() {
			currentCoroutineContext().ensureActive()
			if (!access.isValid()) throw TransferSessionExpired(processed, requested)
		}

		suspend fun <T> write(block: suspend () -> T) = PrivateFavouritesIsolation.withSearchVisibilityTransaction(db) {
			checkAccess()
			block().also { checkAccess() }
		}
	}

	private suspend fun <T> authenticated(requested: Int, block: suspend TransferGuard.() -> T): T {
		val guard = withContext(Dispatchers.Main.immediate) { TransferGuard(session.get().Access(), requested) }
		return withContext(Dispatchers.IO) {
			guard.checkAccess()
			contentTypeStore.awaitPrivateRestore()
			guard.checkAccess()
			guard.block().also { guard.checkAccess() }
		}
	}

	internal suspend fun getPrivateCategories(type: FavouriteContentType? = null) =
		destinationCategories(FavouriteSpace.PRIVATE, type)

	internal suspend fun getNormalCategories(type: FavouriteContentType? = null) =
		destinationCategories(FavouriteSpace.NORMAL, type)

	private suspend fun destinationCategories(space: FavouriteSpace, type: FavouriteContentType?) = authenticated(0) {
		db.withTransaction {
			checkAccess()
			val selected = type ?: contentTypeStore.selectedType(space.other).value
			categories(space).values.filter { it.type == selected }
		}
	}

	internal suspend fun transfer(
		ids: Set<Long>,
		destination: PrivateTransferDestination,
		onProgress: (PrivateTransferProgress) -> Unit = {},
	) = copy(ids.toSet(), FavouriteSpace.NORMAL,
		(destination as? PrivateTransferDestination.PrivateCategories)?.selection, onProgress)

	internal suspend fun transferToNormal(
		ids: Set<Long>,
		destination: NormalTransferDestination,
		onProgress: (PrivateTransferProgress) -> Unit = {},
	) = copy(ids.toSet(), FavouriteSpace.PRIVATE,
		(destination as? NormalTransferDestination.NormalCategories)?.selection, onProgress)

	private val FavouriteSpace.other get() = if (this == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
	private val FavouriteSpace.table get() = if (this == FavouriteSpace.NORMAL) "favourites" else "private_favourites"

	private suspend fun categories(space: FavouriteSpace): Map<Long, TransferCategory> {
		val dao = db.getFavouriteCategorySetsDao()
		val sets = dao.getSets(space.dbValue).associateBy { it.setId }
		val assignments = dao.getAssignments(space.dbValue).associateBy { it.categoryId }
		return db.getFavouriteCategoriesDao().findAllInSpace(space.dbValue).mapNotNull { category ->
			val id = category.categoryId.toLong()
			val assignment = assignments[id] ?: return@mapNotNull null
			val set = sets[assignment.setId] ?: return@mapNotNull null
			val type = if (id in contentTypeStore.novelCategoryIds.value) FavouriteContentType.NOVEL else FavouriteContentType.MANGA
			id to TransferCategory(id, category, assignment.categorySyncKey, set, type)
		}.toMap()
	}

	// Include every active source row, even an orphan. A missing category/Set must prevent removal.
	private suspend fun TransferGuard.rows(space: FavouriteSpace, ids: Collection<Long>): Map<Long, Map<Long, Long>> {
		val rows = mutableMapOf<Long, MutableMap<Long, Long>>()
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			checkAccess()
			val query = SimpleSQLiteQuery(
				"SELECT manga_id, category_id, created_at FROM ${space.table} WHERE deleted_at = 0 " +
					"AND manga_id IN (${placeholders(chunk.size)})", chunk.toTypedArray(),
			)
			db.openHelper.readableDatabase.query(query).use { cursor ->
				while (cursor.moveToNext()) {
					rows.getOrPut(cursor.getLong(0)) { mutableMapOf() }[cursor.getLong(1)] = cursor.getLong(2)
				}
			}
		}
		return rows
	}

	private data class Plan(
		val from: FavouriteSpace,
		val source: Map<Long, Map<Long, Long>>,
		val originals: Map<Long, TransferCategory>,
		val targets: Map<Long, TransferCategory>,
		val mapping: Map<Long, Long>?,
		val created: Set<Long>,
	) {
		fun expected(id: Long): Set<Long> = if (mapping == null) targets.keys
			else source.getValue(id).keys.mapTo(mutableSetOf(), mapping::getValue)
	}

	private suspend fun TransferGuard.copyPlan(
		from: FavouriteSpace,
		source: Map<Long, Map<Long, Long>>,
		selection: TransferSelection?,
	): Plan {
		val originals = categories(from).let { all -> source.values.flatMap { it.keys }.distinct().associateWith(all::getValue) }
		val type = originals.values.map { it.type }.distinct().single()
		val to = from.other
		val targets = categories(to)
		if (selection != null) {
			require(selection.ids.isNotEmpty())
			val selected = selection.ids.associateWith(targets::getValue)
			require(selected.values.all { it.type == type })
			require(selection.shown == null || selection.shown == selected)
			return Plan(from, source, originals, selected, null, emptySet())
		}

		val setsDao = db.getFavouriteCategorySetsDao()
		val sets = db.ensureCategorySets(to).toMutableList()
		val mapping = mutableMapOf<Long, Long>()
		val created = mutableSetOf<Long>()
		for (original in originals.values.sortedBy { it.category.sortKey }) {
			checkAccess()
			val name = CategorySetIdentity.normalizeTitle(original.set.title)
			val matches = sets.filter { CategorySetIdentity.normalizeTitle(it.title) == name }
			require(matches.size <= 1)
			val set = matches.firstOrNull() ?: run {
				val now = System.currentTimeMillis()
				val newSet = FavouriteCategorySetEntity(
					syncKey = UUID.randomUUID().toString(), title = original.set.title,
					sortKey = (sets.maxOfOrNull { it.sortKey } ?: -1) + 1, createdAt = now, updatedAt = now, space = to.dbValue,
				)
				newSet.copy(setId = setsDao.insert(newSet)).also(sets::add)
			}
			val existing = targets.values.filter {
				it.set.setId == set.setId && it.type == type &&
					it.category.title.trim().equals(original.category.title.trim(), ignoreCase = true)
			}
			require(existing.size <= 1)
			val target = existing.firstOrNull()?.id ?: run {
				val position = (setsDao.getCategories(set.setId, to.dbValue).maxOfOrNull { it.sortKey } ?: -1) + 1
				val id = db.getFavouriteCategoriesDao().insert(original.category.copy(
					categoryId = 0, space = to.dbValue, sortKey = position, track = false, downloadNewChapters = false,
				))
				setsDao.assign(checkNotNull(setsDao.getAssignment(id)).copy(setId = set.setId))
				created += id
				id
			}
			check(target !in mapping.values)
			mapping[original.id] = target
		}
		val mapped = categories(to).let { all -> mapping.values.associateWith { all.getValue(it).copy(type = type) } }
		return Plan(from, source, originals, mapped, mapping, created)
	}

	private suspend fun TransferGuard.copyBatch(plan: Plan, chunk: List<Long>) {
		val writable = db.openHelper.writableDatabase
		val from = plan.from.table
		val to = plan.from.other.table
		val byCategory = plan.mapping?.let {
			val groups = mutableMapOf<Long, MutableList<Long>>()
			for (id in chunk) for (category in plan.source.getValue(id).keys) {
				groups.getOrPut(category) { mutableListOf() } += id
			}
			groups
		}
		val sources = plan.mapping?.entries?.associate { it.value to it.key }
		for (target in plan.targets.keys) {
			checkAccess()
			val sourceCategory = sources?.getValue(target)
			val ids = if (sourceCategory == null) chunk else byCategory?.get(sourceCategory) ?: continue
			val params = arrayOf<Any>(target, *ids.toTypedArray())
			val inBatch = "manga_id IN (${placeholders(ids.size)})"
			writable.execSQL("UPDATE $to SET deleted_at = 0 WHERE category_id = ? AND $inBatch", params)
			val select = if (sourceCategory == null) {
				"SELECT manga_id, ?, 0, 0, MIN(created_at), 0 FROM $from WHERE deleted_at = 0 AND $inBatch GROUP BY manga_id"
			} else {
				"SELECT manga_id, ?, sort_key, pinned, created_at, 0 FROM $from WHERE deleted_at = 0 AND $inBatch AND category_id = ?"
			}
			writable.execSQL(
				"INSERT OR IGNORE INTO $to (manga_id, category_id, sort_key, pinned, created_at, deleted_at) $select",
				if (sourceCategory == null) params else params + sourceCategory,
			)
		}
	}

	private suspend fun TransferGuard.verify(plan: Plan, ids: Collection<Long>, checkSource: Boolean = true) {
		checkAccess()
		if (checkSource) {
			val originals = categories(plan.from)
			check(plan.originals.all { (id, category) -> originals[id] == category })
			check(rows(plan.from, ids) == ids.associateWith(plan.source::getValue))
		}
		val targets = categories(plan.from.other)
		check(plan.targets.all { (id, category) -> targets[id] == category })
		val actual = rows(plan.from.other, ids)
		check(ids.all { id -> actual[id]?.keys?.containsAll(plan.expected(id)) == true })
		checkAccess()
	}

	private suspend fun copy(
		ids: Set<Long>,
		from: FavouriteSpace,
		selection: TransferSelection?,
		onProgress: (PrivateTransferProgress) -> Unit,
	): TransferResult = authenticated(ids.size) {
		val (source, plan) = write {
			val snapshot = rows(from, ids)
			snapshot to if (ids.isEmpty() || ids != snapshot.keys) null else copyPlan(from, snapshot, selection)
		}
		if (plan == null) return@authenticated TransferResult(ids.size, source.size, 0, 0)
		// Category types live outside Room. Only assign newly created categories, then read back.
		for (id in plan.created) {
			checkAccess()
			val target = plan.targets.getValue(id)
			if (!contentTypeStore.isCategoryForType(target.id, target.type)) contentTypeStore.setCategoryType(target.id, target.type)
		}
		for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
			write {
				check(rows(from, chunk) == chunk.associateWith(source::getValue))
				copyBatch(plan, chunk)
				verify(plan, chunk)
			}
			processed += chunk.size
			onProgress(PrivateTransferProgress(processed, requested))
		}
		db.withTransaction { verify(plan, ids) }
		TransferResult(requested, source.size, ids.size, plan.created.size) { delete ->
			withContext(Dispatchers.IO) {
				var removed = 0
				if (delete != null) {
					check(from == FavouriteSpace.NORMAL)
					for (id in ids) {
						db.withTransaction { verify(plan, ids) }
						checkAccess()
						check(delete(id) {
							db.withTransaction { verify(plan, ids) }
							checkAccess()
						} == 1)
						removed++
					}
				}
				write {
					verify(plan, ids)
					val timestamp = FavouriteMembershipTime.next()
					for (chunk in ids.chunked(SQL_CHUNK_SIZE)) {
						checkAccess()
						db.openHelper.writableDatabase.execSQL(
							"UPDATE ${from.table} SET deleted_at = ? WHERE deleted_at = 0 AND manga_id IN (${placeholders(chunk.size)})",
							arrayOf<Any>(timestamp, *chunk.toTypedArray()),
						)
					}
					db.getChaptersDao().gc()
					libraryGroupsRepository.repairInvalidGroups(from)
					check(rows(from, ids).isEmpty())
					verify(plan, ids, checkSource = false)
				}
				removed
			}
		}
	}

	private fun placeholders(size: Int) = List(size) { "?" }.joinToString(",")

	private companion object {
		const val SQL_CHUNK_SIZE = 300
	}
}

internal class TransferSessionExpired(val processed: Int, val requested: Int) : IllegalStateException()

internal data class TransferCategory(
	val id: Long,
	val category: FavouriteCategoryEntity,
	val key: String,
	val set: FavouriteCategorySetEntity,
	val type: FavouriteContentType,
) {
	val title get() = "${set.title} / ${category.title}"
}

internal class TransferSelection(ids: Set<Long>, shown: List<TransferCategory>? = null) {
	val ids = ids.toSet()
	val shown = shown?.filter { it.id in ids }?.associateBy { it.id }
}

internal sealed interface PrivateTransferDestination {
	data object PreserveCategories : PrivateTransferDestination
	class PrivateCategories(ids: Set<Long>, shown: List<TransferCategory>? = null) : PrivateTransferDestination {
		val selection = TransferSelection(ids, shown)
	}
}

internal sealed interface NormalTransferDestination {
	data object PreserveCategories : NormalTransferDestination
	class NormalCategories(ids: Set<Long>, shown: List<TransferCategory>? = null) : NormalTransferDestination {
		val selection = TransferSelection(ids, shown)
	}
}

internal data class PrivateTransferProgress(val processed: Int, val total: Int)

internal typealias TransferDeletion = suspend (Long, suspend () -> Unit) -> Int

internal class TransferResult(
	val requestedCount: Int,
	val sourceCount: Int,
	val verifiedCount: Int,
	val createdCategoryCount: Int,
	private val remove: (suspend (TransferDeletion?) -> Int)? = null,
) {
	private val consumed = AtomicBoolean()
	val isComplete get() = requestedCount > 0 && requestedCount == sourceCount && sourceCount == verifiedCount && remove != null

	suspend fun removeSource(delete: TransferDeletion? = null): Int {
		check(isComplete && consumed.compareAndSet(false, true))
		return checkNotNull(remove)(delete)
	}
}
