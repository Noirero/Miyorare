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
	fun currentSchemaOpens() {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			assertTrue(database.openHelper.writableDatabase.isOpen)
		} finally {
			database.close()
		}
	}

	@Test
	fun unscopedXpSurvivesUpgradeWithoutBecomingPrivateOrPublicHistory() = runTest {
		val name = "journey-upgrade-test"
		context.deleteDatabase(name)
		try {
			val initial = Room.databaseBuilder(context, MangaDatabase::class.java, name).build()
			try {
				initial.openHelper.writableDatabase.apply {
					execSQL("DROP TABLE private_journey_chapters")
					execSQL("ALTER TABLE reader_journey_chapters DROP COLUMN verified_normal")
					execSQL("INSERT INTO reader_journey_chapters VALUES (11,22,0,0,2,11,100,200)")
					execSQL("INSERT INTO reader_journey_profile VALUES (0,1100,1,1,0,200)")
					execSQL("DROP TABLE room_master_table")
					version = 56
				}
			} finally {
				initial.close()
			}
			repeat(2) {
				val upgraded = Room.databaseBuilder(context, MangaDatabase::class.java, name)
					.addMigrations(*migrations).build()
				try {
					val dao = upgraded.getReaderJourneyDao()
					dao.rebuildProfileFromLedger()
					assertEquals(1100L, dao.normalHistory().carriedXp)
					assertTrue(dao.normalHistory().recent.isEmpty())
					assertTrue(dao.normalAwardsForExport().isEmpty())
					assertEquals(0L, dao.privateHistory().total)
					assertEquals(11L, dao.getAllChapterAwards().single().awardedXp)
				} finally {
					upgraded.close()
				}
			}
		} finally {
			context.deleteDatabase(name)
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
