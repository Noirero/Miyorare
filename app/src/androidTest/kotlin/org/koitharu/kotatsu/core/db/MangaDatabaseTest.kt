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
import org.koitharu.kotatsu.backup.local.data.MiyorareAutoBackupAgent
import org.koitharu.kotatsu.backup.local.data.RestoreQuarantine
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import java.io.File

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
	fun upgradeFrom58KeepsUnknownCachesAndPreservesPrivateHistoryEvidence() = runTest {
		val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "cache-origin").toFile()
		val path = File(dir, "fixture").path
		try {
			val old = Room.databaseBuilder(context, MangaDatabase::class.java, path).build()
			try {
				val sql = old.openHelper.writableDatabase
				sql.execSQL("DROP TABLE private_chapter_cache")
				// 1 and 2 model a Normal cache and an unread Private import. Both have
				// the same ownership evidence in v58: no history and no membership.
				for (id in 1..6) {
					sql.execSQL("""INSERT INTO manga(manga_id,title,url,public_url,rating,nsfw,cover_url,source)
						VALUES ($id,'Fixture','/fixture','/fixture',0,0,'','FIXTURE')""")
					sql.execSQL("""INSERT INTO chapters(manga_id,chapter_id,name,number,volume,url,upload_date,source,`index`)
						VALUES ($id,1,'Unread',1,0,'/fixture/1',0,'FIXTURE',0)""")
				}
				sql.execSQL("""INSERT INTO history(manga_id,created_at,updated_at,chapter_id,page,scroll,percent,deleted_at,chapters,space)
					VALUES (3,1,1,1,0,0,0,0,1,1), (4,1,1,1,0,0,0,2,1,1),
						(5,1,1,1,0,0,0,0,1,0), (6,1,1,1,0,0,0,0,1,0)""")
				sql.execSQL("PRAGMA user_version = 58")
			} finally {
				old.close()
			}
			val upgraded = Room.databaseBuilder(context, MangaDatabase::class.java, path).addMigrations(*migrations).build()
			try {
				val dao = upgraded.getMangaDao()
				assertEquals(setOf(3L, 4L), dao.privateCacheOnlyIds().toSet())
				assertEquals(5L, dao.findFirstForBackup(1).single().manga.id)
				assertEquals(6L, dao.findAllForBackup(5L, 10).single().manga.id)
				assertEquals(listOf(5L, 6L), dao.findAllForBackup(0L, 10).map { it.manga.id })
				upgraded.getHistoryDao().gc(3L)
				assertEquals(listOf(5L, 6L), dao.findFirstForBackup(10).map { it.manga.id })
				for (id in 1L..2L) assertEquals("/fixture/1", upgraded.getChaptersDao().findAll(id).single().url)
				assertEquals(4, upgraded.getChaptersDao().findAll(listOf(1L, 2L, 3L, 4L)).size)
				upgraded.getChaptersDao().replaceAll(4L, emptyList())
				assertEquals(listOf(3L), dao.privateCacheOnlyIds())
			} finally {
				upgraded.close()
			}
		} finally {
			dir.deleteRecursively()
		}
	}

	@Test
	fun journeyUpgradeKeepsMixedBalanceAndExcludesItFromAndroidBackup() = runTest {
		val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "journey").toFile()
		val source = File(dir, "source")
		val database = Room.databaseBuilder(context, MangaDatabase::class.java, source.path)
			.setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).build()
		val agent = agentFor(dir)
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
			sql.execSQL("PRAGMA user_version = 56")
			sql.query("PRAGMA wal_checkpoint(TRUNCATE)").closeAfterReading()
			sql.execSQL("INSERT INTO favourite_categories VALUES (3,1,0,'private-secret','A',0,0,0,0,1)")
			sql.execSQL("INSERT INTO manga(manga_id,title,url,public_url,rating,nsfw,cover_url,source) VALUES (7,'secret-title','u','u',0,0,'','x')")
			sql.execSQL("INSERT INTO private_favourites(manga_id,category_id,sort_key,pinned,created_at,deleted_at) VALUES (7,3,1,0,1,0)")
			sql.execSQL("INSERT INTO history(manga_id,created_at,updated_at,chapter_id,page,scroll,percent,deleted_at,chapters,space) VALUES (7,1,1,8,1,0,0,0,1,1)")
			sql.execSQL("INSERT INTO chapter_progress VALUES (7,'x','private-url',1,1,0,10)")
			val restored = agent.getDatabasePath("kotatsu-db")
			for (suffix in listOf("-wal", "")) {
				val part = File(source.path + suffix)
				assertTrue(part.length() > 0)
				agent.receive(part, "kotatsu-db$suffix")
				assertTrue(!restored.exists())
			}
			agent.finishDatabaseRestore()
			assertTrue(restored.isFile)
			val batch = RestoreQuarantine.list(agent).single()
			assertEquals(RestoreQuarantine.State.AVAILABLE, batch.state())
			val installed = Room.databaseBuilder(context, MangaDatabase::class.java, restored.path).build()
			try {
				val security = PrivateFavouritesSecurityStore(agent)
				assertTrue(!security.isConfigured)
				assertTrue(!batch.recover(agent, installed, security) { true })
				security.protection = PrivateFavouritesProtection.NONE
				assertTrue(!batch.recover(agent, installed, security) { true })
				security.protection = PrivateFavouritesProtection.BIOMETRIC
				assertTrue(!batch.recover(agent, installed, security) { false })
				assertTrue(!PrivateFavouritesIsolation.isDisabled(installed))
				try {
					PrivateFavouritesIsolation.setDisabled(installed, true)
					assertTrue(!batch.recover(agent, installed, security) { true })
				} finally {
					PrivateFavouritesIsolation.setDisabled(installed, false)
					assertTrue(!PrivateFavouritesIsolation.isDisabled(installed))
				}
				var checks = 0
				assertTrue(!batch.recover(agent, installed, security) { ++checks < 3 })
				assertEquals(3, checks)
				var confirmations = 0
				assertTrue(!batch.recover(agent, installed, security) {
					if (++confirmations == 3) {
						security.protection = PrivateFavouritesProtection.NONE
						security.protection = PrivateFavouritesProtection.BIOMETRIC
					}
					true
				})
				assertEquals(3, confirmations)
				assertEquals(RestoreQuarantine.State.AVAILABLE, batch.state())
				assertTrue(installed.getPrivateFavouritesDao().findMemberships().isEmpty())
				assertTrue(installed.getFavouriteCategoriesDao().findAllInSpace(1).isEmpty())
				assertEquals(null, installed.getMangaDao().find(7))
				assertEquals(null, installed.getReaderJourneyDao().getProfile())
				assertTrue(batch.recover(agent, installed, security) { true })
				assertEquals(100L, installed.getReaderJourneyDao().getProfile()?.totalXp)
				assertEquals(87L, installed.getReaderJourneyDao().getProfile()?.carriedXp)
				assertTrue(installed.getReaderJourneyDao().normalAwardsForExport().isEmpty())
				assertEquals(1, installed.getPrivateFavouritesDao().findMemberships().size)
				assertTrue(installed.getFavouriteCategoriesDao().findAll().isEmpty())
				assertEquals(null, installed.getHistoryDao().find(7))
				assertTrue(!batch.recover(agent, installed, security) { true })
				assertEquals(RestoreQuarantine.State.RECOVERED, RestoreQuarantine.list(agent).single().state())
				assertRetained(dir, source, "kotatsu-db", wal = true)
			} finally {
				installed.close()
			}
			sql.execSQL("PRAGMA user_version = $DATABASE_VERSION")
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
			val clean = File(dir, "clean")
			agent.prepareNormalCopy(source, File(dir, "scratch"), clean)
			assertTrue(!clean.readBytes().decodeToString().contains("private-secret"))
			val copy = Room.databaseBuilder(context, MangaDatabase::class.java, clean.path).build()
			try {
				val normal = copy.getReaderJourneyDao()
				assertEquals(10L, normal.getProfile()?.totalXp)
				assertEquals(260L, normal.normalAwardsForExport().single().firstCompletedAt)
				assertTrue(normal.legacyAwards().isEmpty())
				for (table in listOf("history", "manga", "private_favourites", "favourite_categories", "chapter_progress")) {
					copy.openHelper.readableDatabase.query("SELECT * FROM $table").use { assertEquals(0, it.count) }
				}
				assertEquals(110L, dao.getProfile()?.totalXp)
			} finally {
				copy.close()
			}
		} finally {
			database.close()
			dir.deleteRecursively()
		}
	}

	private fun agentFor(dir: File) = object : MiyorareAutoBackupAgent() {
		init { attachBaseContext(this@MangaDatabaseTest.context) }
		override fun getDatabasePath(name: String) = dir.resolve(name)
		override fun getNoBackupFilesDir() = dir
	}

	private fun MiyorareAutoBackupAgent.receive(file: File, name: String, size: Long = file.length()) {
		android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use {
			onRestoreFile(it, size, getDatabasePath(name), android.app.backup.BackupAgent.TYPE_FILE, 0, 0)
		}
	}

	private fun assertRetained(dir: File, source: File, name: String, wal: Boolean) {
		val batch = dir.resolve("android-restore").listFiles()!!.single()
		for (suffix in if (wal) listOf("", "-wal") else listOf("")) {
			val part = batch.resolve(name + suffix)
			assertTrue(File(source.path + suffix).readBytes().contentEquals(part.readBytes()))
			assertEquals(0, android.system.Os.stat(part.path).st_mode and 63)
		}
	}

	@Test
	fun androidRestoreProjectsBothNamesWithAndWithoutWal() = runTest {
		for (name in listOf("kotatsu-db", "miyorare-normal-copy")) {
			for (wal in listOf(false, true)) {
				for (mixed in listOf(false, true)) checkProjection(name, wal, mixed)
			}
		}
	}

	private suspend fun checkProjection(name: String, wal: Boolean, mixed: Boolean) {
		val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "projection").toFile()
		val agent = agentFor(dir)
		val live = agent.getDatabasePath("kotatsu-db")
		val source = dir.resolve("source")
		val database = Room.databaseBuilder(context, MangaDatabase::class.java, source.path)
			.setJournalMode(if (wal) androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING else androidx.room.RoomDatabase.JournalMode.TRUNCATE)
			.build()
		try {
			val sql = database.openHelper.writableDatabase
			if (wal) sql.query("PRAGMA wal_checkpoint(TRUNCATE)").closeAfterReading()
			sql.execSQL("INSERT INTO manga(manga_id,title,url,public_url,rating,nsfw,cover_url,source) VALUES (1,'Public','u','u',0,0,'','x')")
			sql.execSQL("INSERT INTO history(manga_id,created_at,updated_at,chapter_id,page,scroll,percent,deleted_at,chapters,space) VALUES (1,1,1,8,1,0,0,0,1,0)")
			if (mixed) {
				sql.execSQL("INSERT INTO favourite_categories VALUES (3,1,0,'SyntheticVault','A',0,0,0,0,1)")
				sql.execSQL("INSERT INTO manga(manga_id,title,url,public_url,rating,nsfw,cover_url,source) VALUES (2,'SyntheticHidden','v','v',0,0,'','x')")
				sql.execSQL("INSERT INTO private_favourites VALUES (2,3,1,0,1,0)")
			}
			if (wal) {
				val part = File(source.path + "-wal")
				assertTrue(part.length() > 0)
				agent.receive(part, name + "-wal")
			}
			agent.receive(source, name)
			assertTrue(!live.exists())
			agent.finishDatabaseRestore()
			assertTrue("$name WAL=$wal mixed=$mixed", live.isFile)
			assertTrue(!live.readBytes().decodeToString().contains("Synthetic"))
			assertRetained(dir, source, name, wal)
			val installed = Room.databaseBuilder(context, MangaDatabase::class.java, live.path).build()
			try {
				assertEquals("Public", installed.getMangaDao().find(1)?.manga?.title)
				assertEquals(0, installed.getHistoryDao().find(1)?.space)
				assertEquals(null, installed.getMangaDao().find(2))
				assertTrue(installed.getPrivateFavouritesDao().findMemberships().isEmpty())
				assertTrue(installed.getFavouriteCategoriesDao().findAllInSpace(1).isEmpty())
				val expected = if (mixed) RestoreQuarantine.State.AVAILABLE else RestoreQuarantine.State.NORMAL_ONLY
				assertEquals(expected, RestoreQuarantine.list(agent).single().state())
			} finally {
				installed.close()
			}
		} finally {
			database.close()
			dir.deleteRecursively()
		}
	}

	@Test
	fun androidRestoreRetainsRejectedInputsAndNeverReplacesLiveData() = runTest {
		for (name in listOf("kotatsu-db", "miyorare-normal-copy")) {
			for (failure in listOf("corrupt", "migration", "partial", "mixed", "occupied", "ambiguous")) {
				val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "rejected").toFile()
				try {
					val agent = agentFor(dir)
					val source = dir.resolve("source")
					val live = agent.getDatabasePath("kotatsu-db")
					if (failure == "corrupt") {
						source.writeText("invalid")
					} else {
						val db = Room.databaseBuilder(context, MangaDatabase::class.java, source.path).build()
						try {
							val sql = db.openHelper.writableDatabase
							if (failure == "ambiguous") {
								sql.execSQL("INSERT INTO manga(manga_id,title,url,public_url,rating,nsfw,cover_url,source) VALUES (2,'Fixture','u','u',0,0,'','x')")
								sql.execSQL("INSERT INTO history(manga_id,created_at,updated_at,chapter_id,page,scroll,percent,deleted_at,chapters,space) VALUES (2,1,1,8,1,0,0,0,1,0)")
								sql.execSQL("INSERT INTO chapter_progress VALUES (2,'x','private-url',1,1,0,10)")
							}
							if (failure == "migration") {
								sql.execSQL("DROP TABLE reader_journey_chapters")
								sql.execSQL("PRAGMA user_version = 56")
							}
						} finally {
							db.close()
						}
					}
					if (failure == "occupied") live.writeText("unchanged")
					if (failure == "mixed") agent.receive(source, if (name == "kotatsu-db") "miyorare-normal-copy" else "kotatsu-db")
					agent.receive(source, name, source.length() + if (failure == "partial") 1L else 0L)
					agent.finishDatabaseRestore()
					if (failure == "occupied") assertEquals("unchanged", live.readText()) else assertTrue(!live.exists())
					val batch = RestoreQuarantine.list(agent).single()
					val incomplete = failure in listOf("partial", "mixed")
					assertEquals(if (incomplete) RestoreQuarantine.State.INCOMPLETE else RestoreQuarantine.State.HELD, batch.state())
					if (failure != "occupied") {
						val security = PrivateFavouritesSecurityStore(agent)
						security.protection = PrivateFavouritesProtection.BIOMETRIC
						val empty = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
						try {
							assertTrue(!batch.recover(agent, empty, security) { true })
						} finally {
							empty.close()
						}
					}
					assertRetained(dir, source, name, wal = false)
				} finally {
					dir.deleteRecursively()
				}
			}
		}
	}

	private fun android.database.Cursor.closeAfterReading() = use { assertTrue(it.moveToFirst() && it.getInt(0) == 0) }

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
