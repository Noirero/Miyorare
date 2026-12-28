package org.koitharu.kotatsu.core.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.migrations.Migration46To47
import org.koitharu.kotatsu.core.db.migrations.Migration47To48
import org.koitharu.kotatsu.core.db.migrations.Migration56To57
import org.koitharu.kotatsu.backup.local.data.normalBackupStatements

@RunWith(AndroidJUnit4::class)
class MangaDatabaseTest {

	private val context = InstrumentationRegistry.getInstrumentation().targetContext
	private val migrations = getDatabaseMigrations(context)

	@Test
	fun versions() {
		assertEquals(1, migrations.first().startVersion)
		repeat(migrations.size) { i ->
			assertEquals(i + 1, migrations[i].startVersion)
			assertEquals(i + 2, migrations[i].endVersion)
		}
		assertEquals(DATABASE_VERSION, migrations.last().endVersion)
	}

	@Test
	fun journeyUpgradeKeepsMixedBalanceAndExcludesItFromAndroidBackup() = runTest {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val sql = database.openHelper.writableDatabase
			for (table in listOf("reader_journey_chapters", "reader_journey_achievements", "reader_journey_profile")) {
				sql.execSQL("DROP TABLE $table")
			}
			sql.execSQL("ALTER TABLE stats DROP COLUMN verified_normal")
			Migration46To47().migrate(sql)
			Migration47To48().migrate(sql)
			sql.execSQL("INSERT INTO reader_journey_chapters VALUES (7,8,0,0,4,13,100,200)")
			sql.execSQL("INSERT INTO reader_journey_profile VALUES (0,100,1,1,0,200)")
			sql.execSQL("INSERT INTO reader_journey_achievements VALUES ('FIRST_CHAPTER',100)")
			Migration56To57().migrate(sql)
			migrations.filter { it.startVersion >= 57 }.forEach { it.migrate(sql) }
			val dao = database.getReaderJourneyDao()
			assertEquals(100L, dao.getProfile()?.totalXp)
			assertEquals(87L, dao.getProfile()?.carriedXp)
			assertTrue(dao.getAllAchievements().isEmpty())
			assertTrue(dao.normalAwardsForExport().isEmpty())
			assertEquals(0, dao.awardCompletion(7, 8, false, 0, 10, 201).xp)
			dao.awardCompletion(8, 9, false, 0, 10, 250, privateRead = true)
			dao.awardCompletion(8, 9, false, 0, 10, 260)
			dao.rebuildProfileFromLedger()
			assertEquals(110L, dao.getProfile()?.totalXp)
			normalBackupStatements(57).forEach { sql.execSQL(it) }
			assertEquals(10L, dao.getProfile()?.totalXp)
			assertEquals(260L, dao.normalAwardsForExport().single().firstCompletedAt)
			assertTrue(dao.legacyAwards().isEmpty())
		} finally {
			database.close()
		}
	}

	@Test
	fun currentSchemaOpens() {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			assertTrue(database.openHelper.writableDatabase.isOpen)
		} finally {
			database.close()
		}
	}

	@Test
	fun prePopulate() = runTest {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java)
			.addCallback(DatabasePrePopulateCallback(context.resources))
			.build()
		try {
			assertEquals(
				listOf(context.getString(R.string.read_later)),
				database.getFavouriteCategoriesDao().findAll().map { category -> category.title },
			)
		} finally {
			database.close()
		}
	}
}
