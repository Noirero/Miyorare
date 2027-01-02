package org.koitharu.kotatsu.core.db

import androidx.room.Room
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.nav.RatingRoute
import org.koitharu.kotatsu.details.data.ChapterPersonalKey
import org.koitharu.kotatsu.details.data.ChapterPersonalRepository
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.core.db.migrations.Migration46To47
import org.koitharu.kotatsu.core.db.migrations.Migration47To48
import org.koitharu.kotatsu.core.db.migrations.Migration56To57
import org.koitharu.kotatsu.backup.local.data.MiyorareAutoBackupAgent
import org.koitharu.kotatsu.backup.local.data.RestoreQuarantine
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.stats.data.preparePendingStats
import java.io.File

@RunWith(AndroidJUnit4::class)
class MangaDatabaseTest {

	private val context = InstrumentationRegistry.getInstrumentation().targetContext
	private val migrations = getDatabaseMigrations(context)

	@Test
	fun scopedRatingEditsAndReplayDoNotOverwriteTheOtherRoomOrNotes() = runBlocking {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val manga = SampleData.manga
			val key = ChapterPersonalKey(manga.source.name, "/fixture")
			database.getMangaDao().upsert(manga.toEntity())
			val ratings = database.getChapterRatingsDao()
			val repository = ChapterPersonalRepository(database)

			listOf(
				launch { ratings.edit(manga.id, FavouriteSpace.NORMAL.dbValue, key, 2) },
				launch { ratings.edit(manga.id, FavouriteSpace.PRIVATE.dbValue, key, 5) },
				launch {
					repository.set(manga, key, null, "Normal note", BookmarkAccess.normal, ratingChanged = false)
					database.getReadingNotesDao().edit(manga.id, key.source, key.url, FavouriteSpace.PRIVATE.dbValue, "Private note")
				},
			).joinAll()
			val oldNormal = checkNotNull(ratings.find(manga.id, 0, key.source, key.url))
			assertEquals(2, oldNormal.rating)
			assertEquals(5, ratings.find(manga.id, 1, key.source, key.url)?.rating)
			assertNull(repository.get(manga.id, key, BookmarkAccess.normal).rating)
			repository.set(
				manga, key, null, "stale editor value", BookmarkAccess.normal,
				ratingsAllowed = true, noteChanged = false,
			)
			ratings.restore(oldNormal)
			assertNull(ratings.find(manga.id, 0, key.source, key.url)?.rating)
			assertEquals(5, ratings.find(manga.id, 1, key.source, key.url)?.rating)
			assertEquals("Normal note", repository.get(manga.id, key, BookmarkAccess.normal).note)
			assertEquals("Private note", database.getReadingNotesDao().find(manga.id, key.source, key.url, 1)?.text)
		} finally {
			database.close()
		}
	}

	@Test
	fun trackerRefreshAndLegacyBackupKeepTheLastConfirmedScore() = runBlocking {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val dao = database.getScrobblingDao()
			val legacy = ScrobblingEntity(1, 2, 31, 32, "read", 3, null, 0.8f)
			dao.upsert(legacy)
			assertTrue(dao.find(1, 31)?.hasVerifiedScore() == false)
			assertTrue(dao.confirmScore(legacy, 33, 0.8f, 400))
			dao.saveProviderResponse(legacy.copy(rating = 0.2f, chapter = 8))
			assertTrue(dao.restoreProgress(legacy.copy(rating = 0.1f, chapter = 9)))
			assertTrue(dao.restoreProgress(legacy.copy(rating = 0.4f, chapter = 10, scoreAccountId = 34, scoreUpdatedAt = 500)))
			assertTrue(dao.restoreProgress(legacy.copy(rating = 0.5f, chapter = 4, scoreAccountId = 33, scoreUpdatedAt = 300)))
			assertEquals(legacy.copy(chapter = 10, scoreAccountId = 33, scoreUpdatedAt = 400), dao.find(1, 31))
			assertTrue(dao.confirmScore(legacy, 33, 0f, 600))
			assertTrue(dao.restoreProgress(legacy.copy(chapter = 11, scoreAccountId = 33, scoreUpdatedAt = 550)))
			assertEquals(0f, checkNotNull(dao.find(1, 31)).rating, 0f)
			assertEquals(11, dao.find(1, 31)?.chapter)
		} finally {
			database.close()
		}
	}

	@Test
	fun ratingRouteProofIsIndependentOfLegacyNavigationExtras() {
		val old = SavedStateHandle(mapOf(EXTRA_FAVOURITE_SPACE to FavouriteSpace.NORMAL.dbValue))
		assertNull(RatingRoute.read(old))
		val forged = SavedStateHandle(mapOf("personal_rating_route" to android.os.Binder()))
		assertNull(RatingRoute.read(forged))
		FavouriteSpace.entries.forEach { space ->
			RatingRoute.write(old, space)
			assertEquals(space, RatingRoute.read(old))
		}
	}

	@Test
	fun v62UpgradePreservesLegacyChapterNoteAndRatingWithoutCreatingPrivateRows() = runTest {
		val dir = java.nio.file.Files.createTempDirectory(context.noBackupFilesDir.toPath(), "notes-test").toFile()
		val file = dir.resolve("kotatsu-db")
		val agent = agentFor(dir)
		fun open() = Room.databaseBuilder(context, MangaDatabase::class.java, file.path)
			.addMigrations(*getDatabaseMigrations(agent)).build()
		val text = "مرحبا 🌱\nRead later"
		val prefs = agent.getSharedPreferences("manga_notes", 0)
		val key = "-62873109"
		val oldPreference = prefs.getString(key, null)
		check(prefs.edit().putString(key, text).commit())
		try {
			val fixture = open()
			try {
				val sql = fixture.openHelper.writableDatabase
				sql.execSQL("DROP TABLE reading_notes")
				sql.execSQL("DROP TABLE chapter_ratings")
				sql.execSQL("INSERT INTO manga(manga_id,title,url,public_url,rating,nsfw,cover_url,source) VALUES (1,'Book','u','u',0,0,'','x')")
				sql.execSQL("INSERT INTO chapter_personal(manga_id,source,url,rating,note) VALUES (1,'x','/1',4,?)", arrayOf(text))
				sql.execSQL("DROP TABLE room_master_table")
				sql.version = 62
			} finally { fixture.close() }
			repeat(2) {
				val db = open()
				try {
					val sql = db.openHelper.writableDatabase
					assertEquals(DATABASE_VERSION, sql.version)
					migrations.single { it.startVersion == 62 }.migrate(sql)
					migrations.last().migrate(sql)
					val legacy = db.getChapterPersonalDao().find(1, "x", "/1")
					assertEquals(text, legacy?.note)
					assertEquals(null, legacy?.rating)
					assertEquals(4, db.getChapterRatingsDao().find(1, 0, "x", "/1")?.rating)
					assertEquals(null, db.getChapterRatingsDao().find(1, 1, "x", "/1"))
					assertEquals(text, db.getReadingNotesDao().find(1, "x", "/1", 0)?.text)
					assertEquals(text, db.getReadingNotesDao().find(key.toLong(), "", "", 0)?.text)
					assertEquals(2, db.getReadingNotesDao().count(0))
					assertEquals(0, db.getReadingNotesDao().count(1))
				} finally { db.close() }
			}
			assertTrue(dir.listFiles().orEmpty().any { it.name.startsWith("pre-notes-") && it.resolve("verified").isFile })
		} finally {
			prefs.edit().apply { if (oldPreference == null) remove(key) else putString(key, oldPreference) }.commit()
			dir.deleteRecursively()
		}
	}

	@Test
	fun v61BookmarkUpgradeRetriesAfterIndexFailureWithLabelsAndRowOrderIntact() = runTest {
		val dir = java.nio.file.Files.createTempDirectory(context.noBackupFilesDir.toPath(), "bookmark-test").toFile()
		val file = dir.resolve("kotatsu-db")
		val agent = agentFor(dir)
		fun open() = Room.databaseBuilder(context, MangaDatabase::class.java, file.path)
			.addMigrations(*getDatabaseMigrations(agent)).build()
		val label = "🌱مرحبا & < >".repeat(512)
		try {
			val fixture = open()
			try {
				val sql = fixture.openHelper.writableDatabase
				sql.execSQL("DROP TABLE bookmark_deletions")
				sql.execSQL("DROP TABLE bookmarks")
				sql.execSQL("""CREATE TABLE bookmarks(manga_id INTEGER NOT NULL, page_id INTEGER NOT NULL,
					chapter_id INTEGER NOT NULL, page INTEGER NOT NULL, scroll INTEGER NOT NULL, image TEXT NOT NULL,
					created_at INTEGER NOT NULL, percent REAL NOT NULL, note TEXT, origin TEXT NOT NULL DEFAULT 'READER',
					PRIMARY KEY(manga_id,page_id), FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE)""")
				sql.execSQL("INSERT INTO manga(manga_id,title,url,public_url,rating,nsfw,cover_url,source) VALUES (1,'Book','u','u',0,0,'','x')")
				sql.execSQL("INSERT INTO bookmarks VALUES (1,44,13,6,411,'x',1,0.5,?,'READER')", arrayOf(label))
				sql.execSQL("INSERT INTO bookmarks VALUES (1,2,18,7,19,'y',2,0.5,NULL,'DETAILS_SWIPE')")
				sql.execSQL("CREATE INDEX index_bookmarks_space_percent ON manga(manga_id)")
				sql.execSQL("DROP TABLE room_master_table")
				sql.version = 61
			} finally { fixture.close() }
			val interrupted = open()
			try {
				assertTrue(runCatching { interrupted.openHelper.writableDatabase }.isFailure)
			} finally { interrupted.close() }
			val recovery = dir.listFiles().orEmpty().first { it.resolve("verified").isFile }.resolve("database")
			for (source in listOf(file, recovery)) {
				android.database.sqlite.SQLiteDatabase.openDatabase(source.path, null, 0).use { old ->
					assertEquals(61, old.version)
					old.rawQuery("SELECT note FROM bookmarks ORDER BY rowid", null).use {
						assertEquals(2, it.count)
						check(it.moveToFirst())
						assertEquals(label, it.getString(0))
					}
					if (source == file) old.execSQL("DROP INDEX index_bookmarks_space_percent")
				}
			}
			val db = open()
			try {
				val sql = db.openHelper.writableDatabase
				assertEquals(DATABASE_VERSION, sql.version)
				migrations.single { it.startVersion == 61 }.migrate(sql)
				migrations.last().migrate(sql)
				val dao = db.getBookmarksDao()
				assertEquals(0, dao.count(1))
				assertEquals(2, dao.count(0))
				assertEquals(label, dao.findForMangaPage(1, 44, 0)?.note)
				assertEquals("DETAILS_SWIPE", dao.findForMangaPage(1, 2, 0)?.origin)
				sql.query("SELECT page_id FROM bookmarks WHERE space = 0 ORDER BY percent, rowid DESC").use {
					check(it.moveToFirst())
					assertEquals(2L, it.getLong(0))
				}
			} finally { db.close() }
		} finally { dir.deleteRecursively() }
	}

	@Test
	fun historyUpgradeRetainsOwnersStatsAndRecoveryCopy() = runTest {
		for (version in listOf(50, 60)) {
			val dir = java.nio.file.Files.createTempDirectory(context.noBackupFilesDir.toPath(), "history-test").toFile()
			val file = dir.resolve("kotatsu-db")
			val agent = agentFor(dir)
			fun open() = Room.databaseBuilder(context, MangaDatabase::class.java, file.path)
				.addMigrations(*getDatabaseMigrations(agent)).build()
			try {
				val fixture = open()
				try {
					val sql = fixture.openHelper.writableDatabase
					sql.execSQL("DROP TABLE chapter_ratings")
					sql.execSQL("DROP TABLE bookmark_deletions")
					sql.execSQL("DROP TABLE bookmarks")
					sql.execSQL("""CREATE TABLE bookmarks(manga_id INTEGER NOT NULL, page_id INTEGER NOT NULL,
						chapter_id INTEGER NOT NULL, page INTEGER NOT NULL, scroll INTEGER NOT NULL, image TEXT NOT NULL,
						created_at INTEGER NOT NULL, percent REAL NOT NULL, note TEXT, origin TEXT NOT NULL DEFAULT 'READER',
						PRIMARY KEY(manga_id,page_id), FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE)""")
					sql.execSQL("CREATE INDEX index_bookmarks_manga_id ON bookmarks(manga_id)")
					sql.execSQL("CREATE INDEX index_bookmarks_page_id ON bookmarks(page_id)")
					sql.execSQL("DROP TABLE stats")
					sql.execSQL("DROP TABLE history")
					val owner = if (version == 60) ", space INTEGER NOT NULL DEFAULT 0" else ""
					sql.execSQL("""CREATE TABLE history (manga_id INTEGER NOT NULL PRIMARY KEY,
						created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, chapter_id INTEGER NOT NULL,
						page INTEGER NOT NULL, scroll REAL NOT NULL, percent REAL NOT NULL,
						deleted_at INTEGER NOT NULL, chapters INTEGER NOT NULL $owner,
						FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE)""")
					if (version == 60) sql.execSQL("CREATE INDEX index_history_space ON history(space)")
					sql.execSQL("""CREATE TABLE stats (manga_id INTEGER NOT NULL, started_at INTEGER NOT NULL,
						duration INTEGER NOT NULL, pages INTEGER NOT NULL, chapters INTEGER NOT NULL,
						verified_normal INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(manga_id, started_at),
						FOREIGN KEY(manga_id) REFERENCES history(manga_id) ON DELETE CASCADE)""")
					sql.execSQL("INSERT INTO favourite_categories VALUES (1,1,0,'A','A',0,0,0,0,0),(2,1,0,'B','A',0,0,0,0,1)")
					for (id in 1..6) {
						sql.execSQL("""INSERT INTO manga(manga_id,title,url,public_url,rating,nsfw,cover_url,source)
							VALUES ($id,'Book$id','/$id','/$id',0,0,'','LOCAL')""")
						sql.execSQL(
							"INSERT INTO chapter_personal (manga_id,source,url,rating,note) VALUES (?,'LOCAL','/rated',?,?)",
							arrayOf<Any>(id, id.coerceAtMost(5), "Legacy chapter note $id"),
						)
						if (id in listOf(1, 3, 4)) sql.execSQL("""INSERT INTO favourites
							(manga_id,category_id,sort_key,pinned,created_at,deleted_at) VALUES ($id,1,$id,0,1,${if (id == 4) 50 else 0})""")
						if (id in listOf(2, 3, 5)) sql.execSQL("""INSERT INTO private_favourites
							(manga_id,category_id,sort_key,pinned,created_at,deleted_at) VALUES ($id,2,$id,0,1,0)""")
						val suffix = when {
							version == 50 -> ""
							id == 2 -> ",1"
							id == 6 -> ",-1"
							else -> ",0"
						}
						sql.execSQL("INSERT INTO history VALUES ($id,1,${id * 10},42,7,0.25,0.5,0,10$suffix)")
						sql.execSQL("INSERT INTO bookmarks VALUES ($id,88,42,7,321,'image',10,0.5,'🌿 نص & <$id>', 'READER')")
						sql.execSQL("INSERT INTO stats VALUES ($id,1,50,6,2,${if (id == 2) 0 else 1})")
					}
					if (version == 50) {
						for (column in listOf("preserved_to_manga_id", "simple_migration_preserved")) {
							sql.execSQL("ALTER TABLE manga DROP COLUMN $column")
						}
						for (column in listOf("enabled", "red", "green", "blue", "alpha", "mode")) {
							sql.execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_$column")
						}
						sql.execSQL("DROP TABLE chapter_progress")
						sql.execSQL("ALTER TABLE bookmarks DROP COLUMN origin")
						sql.execSQL("DROP TABLE private_chapter_cache")
						sql.execSQL("ALTER TABLE stats DROP COLUMN verified_normal")
						for (table in listOf("reader_journey_chapters", "reader_journey_achievements", "reader_journey_profile")) {
							sql.execSQL("DROP TABLE $table")
						}
						Migration46To47().migrate(sql)
						Migration47To48().migrate(sql)
					} else {
						sql.preparePendingStats()
						sql.execSQL("INSERT INTO pending_normal_stats VALUES (2,2,75,4,1)")
						// Fail late, after both copies and table swaps, inside SQLiteOpenHelper's transaction.
						sql.execSQL("CREATE INDEX index_history_space_deleted_at_updated_at_manga_id ON manga(manga_id)")
					}
					sql.execSQL("DROP TABLE room_master_table")
					sql.version = version
				} finally { fixture.close() }
				if (version == 60) {
					val interrupted = open()
					try {
						assertTrue(runCatching { interrupted.openHelper.writableDatabase }.isFailure)
					} finally { interrupted.close() }
					val recovery = dir.listFiles().orEmpty().first { it.resolve("verified").isFile }.resolve("database")
					for (source in listOf(file, recovery)) {
						android.database.sqlite.SQLiteDatabase.openDatabase(source.path, null, 0).use { old ->
							assertEquals(60, old.version)
							old.rawQuery("SELECT COUNT(*) FROM stats JOIN history USING(manga_id)", null).use {
								check(it.moveToFirst()); assertEquals(6, it.getInt(0))
							}
							if (source == file) old.execSQL("DROP INDEX index_history_space_deleted_at_updated_at_manga_id")
						}
					}
				}
				repeat(2) {
					val db = open()
					try {
						val sql = db.openHelper.writableDatabase
						assertEquals(DATABASE_VERSION, sql.version)
						migrations.single { it.startVersion == 60 }.migrate(sql)
						migrations.single { it.startVersion == 61 }.migrate(sql)
						migrations.last().migrate(sql)
						val bookmarks = db.getBookmarksDao()
						assertEquals(6, bookmarks.count(0))
						assertEquals(0, bookmarks.count(1))
						val ratings = db.getChapterRatingsDao()
						assertEquals(6, ratings.countRated(0))
						assertEquals(0, ratings.countRated(1))
						for (id in 1L..6L) {
							assertEquals(id.toInt().coerceAtMost(5), ratings.find(id, 0, "LOCAL", "/rated")?.rating)
							assertEquals("Legacy chapter note $id", db.getReadingNotesDao().find(id, "LOCAL", "/rated", 0)?.text)
							assertEquals(org.koitharu.kotatsu.bookmarks.data.BookmarkEntity(
								id, 88, 42, 7, 321, "image", 10, .5f, "🌿 نص & <$id>", space = 0,
							), bookmarks.findAll(id, 0).single())
						}
						val dao = db.getHistoryDao()
						val normal = if (version == 50) listOf(6L, 5L, 4L, 3L, 2L, 1L) else listOf(5L, 4L, 3L, 1L)
						assertEquals(normal, dao.findAll(0, 10, 0).map { it.history.mangaId })
						assertEquals(if (version == 50) emptyList<Long>() else listOf(2L), dao.findAll(0, 10, 1).map { it.history.mangaId })
						for (id in 1L..6L) {
							val owner = if (version == 50) 0 else when (id) { 2L -> 1; 6L -> -1; else -> 0 }
							val row = checkNotNull(dao.find(id, owner))
							assertEquals(org.koitharu.kotatsu.history.data.HistoryEntity(id, 1, id * 10, 42, 7, .25f, .5f, 0, 10, owner), row)
							val stats = db.getStatsDao().findAll(id).single()
							assertEquals(org.koitharu.kotatsu.stats.data.StatsEntity(id, 1, 50, 6, 2, version == 60 && id != 2L), stats)
						}
						sql.query("SELECT COUNT(*) FROM history").use { check(it.moveToFirst()); assertEquals(6, it.getInt(0)) }
						if (version == 60) {
							sql.query("SELECT started_at FROM pending_normal_stats WHERE manga_id=2").use {
								check(it.moveToFirst()); assertEquals(2L, it.getLong(0))
							}
							sql.query("SELECT sql FROM sqlite_master WHERE name='restore_normal_stats'").use {
								check(it.moveToFirst()); assertTrue(it.getString(0).contains("NEW.space = 0"))
							}
						}
						sql.query("PRAGMA foreign_key_check").use { assertTrue(!it.moveToFirst()) }
					} finally { db.close() }
				}
			} finally { dir.deleteRecursively() }
		}
	}

	@Test
	fun upgradeFrom59RetriesAfterInterruptedWriteAndConservesFeed() = runTest {
		val dir = java.nio.file.Files.createTempDirectory(context.noBackupFilesDir.toPath(), "feed-test").toFile()
		val file = dir.resolve("kotatsu-db")
		val isolated = agentFor(dir)
		fun open() = Room.databaseBuilder(context, MangaDatabase::class.java, file.path)
			.addMigrations(*getDatabaseMigrations(isolated)).build()
		try {
			val fixture = open()
			try {
				val sql = fixture.openHelper.writableDatabase
				for (table in listOf("feed_counters", "feed_quarantine", "feed_deletions", "track_logs", "tracks")) {
					sql.execSQL("DROP TABLE $table")
				}
				sql.execSQL("DROP TABLE chapter_ratings")
				sql.execSQL("""CREATE TABLE tracks(manga_id INTEGER NOT NULL PRIMARY KEY, last_chapter_id INTEGER NOT NULL,
					chapters_new INTEGER NOT NULL, last_check_time INTEGER NOT NULL, last_chapter_date INTEGER NOT NULL,
					last_result INTEGER NOT NULL, last_error TEXT, FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE)""")
				sql.execSQL("""CREATE TABLE track_logs(id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, manga_id INTEGER NOT NULL,
					chapters TEXT NOT NULL, chapter_ids TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL, unread INTEGER NOT NULL,
					FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE)""")
				sql.execSQL("CREATE INDEX index_track_logs_manga_id ON track_logs(manga_id)")
				sql.execSQL("""INSERT INTO manga(manga_id,title,url,public_url,rating,nsfw,cover_url,source)
					VALUES (1,'Fixture','/fixture','/fixture',0,0,'','FIXTURE')""")
				sql.execSQL("INSERT INTO chapter_personal VALUES (1, 'FIXTURE', '/chapter/41', 4, 'Legacy note')")
				sql.execSQL("""INSERT INTO history(manga_id,created_at,updated_at,chapter_id,page,scroll,percent,deleted_at,chapters,space)
					VALUES (1,2,3,41,5,0,0,0,6,0)""")
				sql.execSQL("INSERT INTO tracks VALUES(1,41,37,3,2,1,NULL)")
				sql.execSQL("INSERT INTO track_logs VALUES(8,1,'same','41',1,1),(9,1,'same','41',1,0)")
				sql.execSQL("CREATE TRIGGER fail_feed BEFORE UPDATE ON tracks BEGIN SELECT RAISE(ABORT,'interrupt'); END")
				sql.execSQL("PRAGMA user_version = 59")
			} finally {
				fixture.close()
			}
			val interrupted = open()
			try {
				assertTrue(runCatching { interrupted.openHelper.writableDatabase }.isFailure)
			} finally {
				interrupted.close()
			}
			val recovery = dir.listFiles().orEmpty().first { it.resolve("verified").isFile }.resolve("database")
			for (source in listOf(file, recovery)) {
				android.database.sqlite.SQLiteDatabase.openDatabase(source.path, null, 0).use { db ->
					assertEquals(59, db.version)
					db.rawQuery("SELECT chapters_new FROM tracks", null).use { check(it.moveToFirst()); assertEquals(37, it.getInt(0)) }
					db.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE name='feed_counters'", null).closeAfterReading()
					if (source == file) db.execSQL("DROP TRIGGER fail_feed")
				}
			}
			repeat(2) {
				val db = open()
				try {
					val dao = db.getTrackLogsDao()
					assertEquals(0, dao.count())
					assertEquals(0, dao.observeUnreadCount().first())
					assertTrue(dao.observeAll(20, emptySet()).first().isEmpty())
					assertTrue(dao.observeAllPrivate(20, emptySet()).first().isEmpty())
					assertTrue(dao.findAllForSync().isEmpty() && dao.findFirstForBackup(10).isEmpty())
					assertTrue(db.getTracksDao().findAllForSync().isEmpty() && db.getTracksDao().findFirstForBackup(10).isEmpty())
					assertEquals(0, db.getTracksDao().findNewChapters(1))
					assertEquals(0, db.getTracksDao().findNewChapters(1, 1))
					dao.clear(0)
					dao.gc()
					dao.trim(0)
					db.getTracksDao().clearCounters(0)
					db.getMangaDao().cleanup(emptySet())
					val rows = dao.findAllForManga(1)
					assertEquals(listOf("legacy:8", "legacy:9"), rows.map { it.eventId })
					assertEquals(listOf(true, false), rows.map { it.isUnread })
					assertTrue(rows.all { it.space == -1 && it.chapters == "same" && it.chapterIds == "41" && it.createdAt == 1L })
					assertEquals(41L, db.getHistoryDao().find(1, 0)?.chapterId)
					assertEquals(4, db.getChapterRatingsDao().find(1, 0, "FIXTURE", "/chapter/41")?.rating)
					assertEquals(null, db.getChapterRatingsDao().find(1, 1, "FIXTURE", "/chapter/41"))
					assertEquals("Legacy note", db.getReadingNotesDao().find(1, "FIXTURE", "/chapter/41", 0)?.text)
					db.openHelper.writableDatabase.query("SELECT count FROM feed_counters WHERE space=-1").use {
						check(it.moveToFirst()); assertEquals(37, it.getInt(0))
					}
				} finally {
					db.close()
				}
			}
			val staged = dir.resolve("projected")
			agentFor(dir).prepareNormalCopy(file, dir.resolve("scratch"), staged)
			android.database.sqlite.SQLiteDatabase.openDatabase(staged.path, null, 0).use { db ->
				for (table in listOf("tracks", "track_logs", "feed_counters", "feed_quarantine", "feed_deletions")) {
					db.rawQuery("SELECT COUNT(*) FROM $table", null).closeAfterReading()
				}
			}
		} finally {
			dir.deleteRecursively()
		}
	}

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
				assertEquals(null, installed.getHistoryDao().find(7, 1))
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
			sql.execSQL("""INSERT INTO bookmarks(manga_id,page_id,chapter_id,page,scroll,image,created_at,percent,note,space)
				VALUES (1,10,8,1,55,'image',1,0.4,'public label',0)""")
			sql.execSQL("INSERT INTO reading_notes VALUES (1,'','',0,'Public note',1,2)")
			sql.execSQL("""INSERT INTO chapters(manga_id,chapter_id,name,number,volume,url,upload_date,source,`index`)
				VALUES (1,8,'Public chapter',1,0,'/public',1,'x',0)""")
			sql.execSQL("INSERT INTO chapter_ratings VALUES (1,0,'x','/public',3,4)")
			if (mixed) {
				sql.execSQL("""INSERT INTO bookmarks(manga_id,page_id,chapter_id,page,scroll,image,created_at,percent,note,space)
					VALUES (1,10,8,1,90,'image',1,0.4,'SyntheticSecret',1)""")
				sql.execSQL("INSERT INTO bookmark_deletions VALUES (1,20,1,50)")
				sql.execSQL("INSERT INTO reading_notes VALUES (1,'','',1,'SyntheticPrivateNote',1,3)")
				sql.execSQL("INSERT INTO chapter_ratings VALUES (1,1,'x','/public',5,7)")
				sql.execSQL("INSERT INTO chapter_ratings VALUES (1,1,'x','/SyntheticPrivateRating',5,6)")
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
				assertEquals(0, installed.getHistoryDao().find(1, 0)?.space)
				assertEquals("public label", installed.getBookmarksDao().findAll(1, 0).single().note)
				assertEquals("Public note", installed.getReadingNotesDao().find(1, "", "", 0)?.text)
				assertEquals(0, installed.getReadingNotesDao().count(1))
				assertEquals(3, installed.getChapterRatingsDao().find(1, 0, "x", "/public")?.rating)
				assertEquals(0, installed.getChapterRatingsDao().countRated(1))
				assertEquals(0, installed.getBookmarksDao().count(1))
				assertEquals(null, installed.getBookmarksDao().deletedAt(1, 20, 1))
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
