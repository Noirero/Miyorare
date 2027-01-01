package org.koitharu.kotatsu.backup.local.data

import org.koitharu.kotatsu.backup.local.data.model.ReaderJourneyBackup
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.data.FavouriteCategorySetAssignmentEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.ensureCategorySets
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import java.util.UUID

/** Import only active Private memberships and the pre-split ledger. Leave history, security
 * preferences, automation, Normal records and the rest of the snapshot alone. */
internal suspend fun MangaDatabase.recoverPrivateRows(
	source: MangaDatabase,
	batch: String,
	authorized: () -> Boolean,
) {
	val privateDao = getPrivateFavouritesDao()
	val space = FavouriteSpace.PRIVATE
	PrivateFavouritesIsolation.withSearchVisibilityTransaction(this) {
		check(authorized() && !privateDao.isIsolationDisabled())
		val categories = source.getFavouriteCategoriesDao().findAllInSpace(space.dbValue)
		val ids = mutableMapOf<Long, Long>()
		val sets = getFavouriteCategorySetsDao()
		val set = if (categories.isEmpty()) null else ensureCategorySets(space).first()
		for (category in categories) {
			// A crash between the Room commit and the receipt must not duplicate categories.
			val key = UUID.nameUUIDFromBytes(("$batch-" + category.categoryId).toByteArray()).toString()
			val existing = sets.findCategoryByKey(key, space.dbValue)
			val id = if (existing == null) {
				val newId = getFavouriteCategoriesDao().insert(
					category.copy(categoryId = 0, track = false, downloadNewChapters = false, isVisibleInLibrary = false),
				)
				sets.assign(FavouriteCategorySetAssignmentEntity(newId, checkNotNull(set).setId, key, category.createdAt))
				newId
			} else {
				check(existing.deletedAt == 0L)
				existing.categoryId.toLong()
			}
			ids[category.categoryId.toLong()] = id
		}
		source.getPrivateFavouritesDao().dump().collect { item ->
			val category = ids.getValue(item.favourite.categoryId)
			val manga = item.manga
			val existing = getMangaDao().find(manga.id)?.manga
			if (existing == null) {
				getMangaDao().upsert(
					manga.copy(chaptersInitialized = false, preservedToMangaId = null, simpleMigrationPreserved = false),
				)
			} else {
				check(existing.source == manga.source && existing.url == manga.url)
			}
			privateDao.upsert(item.favourite.copy(categoryId = category))
		}
		val old = source.getReaderJourneyDao()
		val carry = old.getProfile()?.carriedXp ?: 0L
		val awards = old.legacyAwards()
		check(categories.isNotEmpty() || carry > 0 || awards.isNotEmpty())
		require(carry in 0..Long.MAX_VALUE / 2 && awards.all { ReaderJourneyBackup(it).isValid() })
		if (carry > 0 || awards.isNotEmpty()) {
			getReaderJourneyDao().mergeChapterAwards(awards)
			getReaderJourneyDao().rebuildProfileFromLedger(carry)
		}
		check(!privateDao.isIsolationDisabled() && authorized())
	}
}
