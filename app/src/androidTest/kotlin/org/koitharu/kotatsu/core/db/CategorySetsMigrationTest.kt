package org.koitharu.kotatsu.core.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.db.migrations.Migration60To61
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.migrations.Migration49To50
import org.koitharu.kotatsu.core.db.migrations.Migration50To51
import org.koitharu.kotatsu.core.db.migrations.Migration51To52
import org.koitharu.kotatsu.core.db.migrations.Migration52To53
import org.koitharu.kotatsu.core.db.migrations.Migration53To54
import org.koitharu.kotatsu.core.db.migrations.Migration54To55
import org.koitharu.kotatsu.core.db.migrations.Migration55To56
import org.koitharu.kotatsu.core.db.migrations.Migration56To57
import org.koitharu.kotatsu.core.db.migrations.Migration57To58
import org.koitharu.kotatsu.core.db.migrations.Migration58To59
import org.koitharu.kotatsu.core.db.migrations.Migration59To60
import org.koitharu.kotatsu.favourites.data.*
import org.koitharu.kotatsu.favourites.domain.CategorySetIdentity

@RunWith(AndroidJUnit4::class)
class CategorySetsMigrationTest {
	private val context = InstrumentationRegistry.getInstrumentation().targetContext

	@Test fun upgradePreservesRowsMembershipsDuplicatesAndRestart() = runBlocking {
		val name = "category-sets-upgrade-test"
		context.deleteDatabase(name)
		val categories = listOf(
			category(41, 0, "Favorite", 7), category(42, 0, " favorite ", 9),
			category(43, 1, "Private", 2), category(44, 0, "Deleted", 11).copy(deletedAt = 55),
		)
		val contentTypes = org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore(context)
		contentTypes.setCategoryType(42, org.koitharu.kotatsu.favourites.domain.FavouriteContentType.NOVEL)
		val manga = SampleData.manga.toEntity()
		val normal = listOf(FavouriteEntity(manga.id, 41, 2, true, 123, 0), FavouriteEntity(manga.id, 42, 3, false, 124, 0), FavouriteEntity(manga.id, 44, 4, false, 125, 55))
		val private = PrivateFavouriteEntity(manga.id, 43, 8, true, 126, 0)
		try {
			val initial = Room.databaseBuilder(context, MangaDatabase::class.java, name).build()
			initial.getMangaDao().upsert(manga, emptyList())
			for (c in categories) initial.getFavouriteCategoriesDao().insert(c)
			initial.getFavouritesDao().insert(normal)
			initial.getPrivateFavouritesDao().insert(listOf(private))
			// Construct the actual v49 schema from this modern fixture:
            // remove both the v50 category-set tables and the v52 preservation column.
			initial.openHelper.writableDatabase.apply {
				execSQL("DROP TABLE favourite_category_set_assignments")
				execSQL("DROP TABLE favourite_category_sets")
                execSQL("ALTER TABLE manga DROP COLUMN simple_migration_preserved")
                execSQL("ALTER TABLE manga DROP COLUMN preserved_to_manga_id")
                execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_enabled")
                execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_red")
                execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_green")
                execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_blue")
                execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_alpha")
                execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_mode")
				execSQL("DROP TABLE chapter_progress")
                // v49 has no v55 bookmark-origin column.
                execSQL("ALTER TABLE bookmarks DROP COLUMN origin")
				execSQL("DROP TABLE room_master_table")
				version = 49
			}
			initial.close()
			repeat(2) {
				val migrated = Room.databaseBuilder(context, MangaDatabase::class.java, name)
					.addMigrations(Migration49To50(), Migration50To51(), Migration51To52(), Migration52To53(), Migration53To54(), Migration54To55(), Migration55To56(), Migration56To57(), Migration57To58(), Migration58To59(), Migration59To60(context), Migration60To61(context), org.koitharu.kotatsu.core.db.migrations.Migration61To62(context), org.koitharu.kotatsu.core.db.migrations.Migration62To63(context))
					.build()
				try {
					assertTrue(migrated.openHelper.writableDatabase.isOpen) // Room validates the migrated schema.
                    assertNull(migrated.getMangaDao().preservedDestination(manga.id))
					assertEquals(categories, (migrated.getFavouriteCategoriesDao().findAllForSync() + migrated.getFavouriteCategoriesDao().findAllInSpace(1)).sortedBy { it.categoryId })
					assertEquals(normal.toSet(), migrated.getFavouritesDao().findAllForSync().toSet())
					assertEquals(55L, migrated.getFavouriteCategoriesDao().findAllForSync().first { it.categoryId == 44 }.deletedAt)
					assertTrue(contentTypes.isCategoryForType(42, org.koitharu.kotatsu.favourites.domain.FavouriteContentType.NOVEL))
					assertEquals(listOf(private), migrated.getPrivateFavouritesDao().findAll(43).map { it.favourite })
					val dao = migrated.getFavouriteCategorySetsDao()
					for (space in 0..1) {
						val sets = dao.getSets(space)
						assertEquals(1, sets.size)
						assertEquals(CategorySetIdentity.defaultSet(space), sets.single().syncKey)
						assertEquals(categories.filter { it.space == space }.map { it.categoryId.toLong() }.toSet(), dao.getAssignments(space).map { it.categoryId }.toSet())
						assertTrue(dao.getAssignments(space).all { a -> a.setId == sets.single().setId })
					}
					assertEquals(CategorySetIdentity.legacyCategory(0, "Favorite"), dao.getAssignment(41)?.categorySyncKey)
					assertEquals(CategorySetIdentity.legacyCategory(0, "Favorite", 1), dao.getAssignment(42)?.categorySyncKey)
				} finally { migrated.close() }
			}
		} finally { context.deleteDatabase(name); contentTypes.removeCategories(listOf(42)) }
	}

	@Test fun emptyUpgradeCreatesBothDefaultSets() {
		val db = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val sql = db.openHelper.writableDatabase
			sql.execSQL("DROP TABLE favourite_category_set_assignments")
			sql.execSQL("DROP TABLE favourite_category_sets")
			Migration49To50().migrate(sql)
			runBlocking { assertEquals(2, db.getFavouriteCategorySetsDao().getSets(0).size + db.getFavouriteCategorySetsDao().getSets(1).size) }
		} finally { db.close() }
	}

	private fun category(id: Int, space: Int, title: String, order: Int) = FavouriteCategoryEntity(id, 123, order, title, "NEWEST", true, true, true, 0, space)
}
