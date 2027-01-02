package org.koitharu.kotatsu.sync.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.koitharu.kotatsu.backup.local.data.model.BackupPrimitive
import org.koitharu.kotatsu.backup.local.data.model.BookmarkBackup
import org.koitharu.kotatsu.backup.local.data.model.MangaBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderAchievementBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderJourneyBackup
import org.koitharu.kotatsu.backup.local.data.model.ScrobblingBackup
import org.koitharu.kotatsu.backup.local.data.model.StatsBackup
import org.koitharu.kotatsu.sync.data.model.SyncCategory
import org.koitharu.kotatsu.sync.data.model.SyncConfig
import org.koitharu.kotatsu.sync.data.model.SyncFavourite
import org.koitharu.kotatsu.sync.data.model.SyncFeedEntry
import org.koitharu.kotatsu.sync.data.model.SyncHistory
import org.koitharu.kotatsu.sync.data.model.SyncMangaPrefs
import org.koitharu.kotatsu.sync.data.model.SyncSnapshot
import org.koitharu.kotatsu.sync.data.model.SyncTrack

class SyncMergerTest {

	@Test
	fun normalNotesConvergeWithoutPublishingPrivateTextAndDeletionWinsATie() {
		val initial = org.koitharu.kotatsu.backup.local.data.model.ReadingNoteBackup(
			MANGA_ID, "", "", 0, "Initial", 1, 10,
		)
		val deletion = initial.copy(text = null)
		val updated = initial.copy(text = "Updated", updatedAt = 11)
		val secret = initial.copy(space = 1, text = "PRIVATE_NOTE_SENTINEL", updatedAt = 99)
		val a = SyncSnapshot(normalNotes = listOf(initial, secret))
		val b = SyncSnapshot(normalNotes = listOf(deletion))
		for (order in listOf(listOf(a, b), listOf(b, a))) {
			val snapshot = checkNotNull(SyncMerger.combine(order))
			assertEquals(listOf(deletion), snapshot.normalNotes)
			val reimported = checkNotNull(SyncMerger.combine(order + SyncSnapshot(normalNotes = listOf(updated))))
			assertEquals(listOf(updated), reimported.normalNotes)
			assertFalse(Json.encodeDrivePayload(a, emptySet()).decodeToString().contains("PRIVATE_NOTE_SENTINEL"))
			assertTrue(reimported.scrubPrivateOnly(setOf(MANGA_ID)).normalNotes.isEmpty())
			assertEquals(8, snapshot.withNoteWireVersion().schemaVersion)
			assertEquals(7, SyncSnapshot().withNoteWireVersion().schemaVersion)
			assertTrue(a.copy(schemaVersion = 7).canReplace())
		}
	}

	@Test
	fun concurrentBookmarkEditsConvergeInEitherOrderWithoutPromotingSwipe() {
		fun mark(label: String?, origin: String = "READER", time: Long = 12) = BookmarkBackup(
			manga(), listOf(BookmarkBackup.Item(MANGA_ID, 7, 2, 1, 41, "", 3, .5f, label, origin, updatedAt = time)),
		)
		val edited = mark("B")
		for (other in listOf(mark("A"), mark(null), mark("Z", time = 10), mark(null, "DETAILS_SWIPE", 20))) {
			for ((a, b) in listOf(edited to other, other to edited)) {
				val merged = SyncMerger.mergeBookmarks(listOf(a), listOf(b))
				assertEquals("B", merged.single().bookmarks.single().note)
			}
		}
	}

	@Test
	fun bookmarkDeletionWinsTiesAndSurvivesStaleFilesInBothOrders() {
		fun snapshot(owner: Int?, time: Long) = SyncSnapshot(bookmarks = listOf(BookmarkBackup(
			manga(), listOf(BookmarkBackup.Item(MANGA_ID, 7, 2, 1, 41, "", 3, .5f, "🌱 مرحبا", space = owner, updatedAt = time)),
		)))
		val deleted = SyncSnapshot(normalBookmarkDeletions = mapOf(MANGA_ID to mapOf(7L to 12L)))
		val wire = Json.encodeToString(SyncSnapshot.serializer(), deleted)
		val restored = Json.decodeFromString(SyncSnapshot.serializer(), wire)
		for (other in listOf(snapshot(0, 11), snapshot(0, 12), snapshot(1, 13), snapshot(-1, 14), snapshot(null, 15))) {
			for (order in listOf(listOf(restored, other), listOf(other, restored))) {
				val merged = checkNotNull(SyncMerger.combine(order))
				assertTrue(merged.bookmarks.isEmpty())
				assertEquals(deleted.normalBookmarkDeletions, merged.normalBookmarkDeletions)
			}
		}
		val fresh = checkNotNull(SyncMerger.combine(listOf(snapshot(0, 13), restored)))
		assertEquals("🌱 مرحبا", fresh.bookmarks.single().bookmarks.single().note)
		assertTrue(fresh.scrubPrivateOnly(setOf(MANGA_ID)).normalBookmarkDeletions.isEmpty())
	}

	@Test
	fun `history arbitration keeps deletion on ties and rejects foreign claims in either direction`() {
		fun row(updated: Long, deleted: Long, owner: Int? = 0) =
			SyncHistory(MANGA_ID, 1, updated, 3, 4, 0f, .5f, deleted, 5, manga(), owner)
		val removed = row(3, 10)
		val fresh = row(11, 0)
		val foreign = listOf(row(99, 0, 1), row(100, 101, 1), row(102, 0, null), row(103, 0, -1))
		for (other in listOf(row(2, 0), row(10, 0), fresh)) {
			val expected = if (other === fresh) fresh else removed
			assertSame(expected, SyncMerger.mergeHistory(listOf(removed), foreign + other).single())
			assertSame(expected, SyncMerger.mergeHistory(foreign + other, listOf(removed)).single())
		}
		assertTrue(SyncMerger.mergeHistory(foreign, listOf(removed), propagateDeletions = false).isEmpty())
		val compact = SyncSnapshot(history = foreign + removed).resolveHistoryDeletions(cutoff = 11)
		assertTrue(compact.history.isEmpty())
		assertEquals(mapOf(MANGA_ID to 10L), compact.normalHistoryDeletions)
		val encoded = Json.encodeToString(SyncSnapshot.serializer(), compact)
		assertFalse(encoded.contains("chapter_id"))
		val restored = Json.decodeFromString(SyncSnapshot.serializer(), encoded)
		for (stale in listOf(row(1, 0), row(10, 0))) {
			val duplicate = SyncSnapshot(history = listOf(stale))
			assertTrue(checkNotNull(SyncMerger.combine(listOf(restored, duplicate))).history.isEmpty())
			assertTrue(checkNotNull(SyncMerger.combine(listOf(duplicate, restored))).history.isEmpty())
		}
		assertSame(fresh, restored.copy(history = listOf(fresh)).resolveHistoryDeletions().history.single())
		val protectedIds = setOf(MANGA_ID)
		val privateOnly = SyncSnapshot(history = foreign).scrubPrivateOnly(protectedIds)
		assertTrue(privateOnly.history.isEmpty())
		assertTrue(privateOnly.normalHistoryDeletions.isEmpty())
		for (source in listOf(restored, SyncSnapshot(history = foreign + removed))) {
			val wire = Json.encodeDrivePayload(source, protectedIds).decodeToString()
			assertFalse("chapter_id" in wire || "title" in wire || "page" in wire)
			val safe = Json.decodeFromString(SyncSnapshot.serializer(), wire)
			assertTrue(safe.history.isEmpty())
			assertEquals(mapOf(MANGA_ID to 10L), safe.normalHistoryDeletions)
			val stale = SyncSnapshot(history = listOf(row(2, 0)))
			assertTrue(checkNotNull(SyncMerger.combine(listOf(safe, stale))).history.isEmpty())
		}
	}

	@Test
	fun `tracking progress and confirmed score merge independently`() {
		val baseline = ScrobblingBackup(1, 2, MANGA_ID, 3, chapter = 10, rating = 0.8f, scoreAccountId = 11, scoreUpdatedAt = 300)
		val oldReplay = baseline.copy(chapter = 20, rating = 0.2f, scoreAccountId = null, scoreUpdatedAt = 0)
		val result = SyncMerger.mergeScrobblings(listOf(baseline), listOf(oldReplay)).single()
		assertEquals(20, result.chapter)
		assertEquals(0.8f, result.rating)
		assertEquals(300L, result.scoreUpdatedAt)
		val cleared = baseline.copy(chapter = 5, rating = 0f, scoreUpdatedAt = 400)
		val merged = SyncMerger.mergeScrobblings(listOf(result), listOf(cleared)).single()
		assertEquals(20, merged.chapter)
		assertEquals(0f, merged.rating)
		assertEquals(400L, merged.scoreUpdatedAt)
		val otherAccount = cleared.copy(scoreAccountId = 22, rating = 0.4f)
		assertNull(SyncMerger.mergeScrobblings(listOf(result), listOf(otherAccount)).single().rating)
		assertEquals(SyncSnapshot.TRACKING_SCORE_SCHEMA_VERSION, SyncSnapshot(scrobblings = listOf(merged)).withNoteWireVersion().schemaVersion)
		assertEquals(SyncSnapshot.FEED_SCHEMA_VERSION, SyncSnapshot().withNoteWireVersion().schemaVersion)
	}

	@Test
	fun `shared titles retain Normal membership without unowned personal data on Drive`() {
		val snapshot = SyncSnapshot(
			favourites = listOf(favourite(0)),
			bookmarks = listOf(BookmarkBackup(manga(), listOf(BookmarkBackup.Item(MANGA_ID, 1, 2, 1, 0, "", 3, 0f, "note")))),
			scrobblings = listOf(ScrobblingBackup(1, 2, MANGA_ID, 3, comment = "comment", rating = 0.8f)),
			config = SyncConfig(
				settings = mapOf("epub_book_settings.$MANGA_ID.reader" to BackupPrimitive.StringValue("hidden")),
				mangaPrefs = listOf(SyncMangaPrefs(MANGA_ID, 1, 0f, 0f, false, false, false,
					titleOverride = "title override", coverData = "cover data")),
			),
		)
		var skipped = false
		val json = Json { encodeDefaults = true }
		val bytes = json.encodeDrivePayload(snapshot, emptySet(), personalBlocked = setOf(MANGA_ID)) { skipped = true }
		val safe = json.decodeFromString<SyncSnapshot>(bytes.decodeToString())
		assertTrue(skipped)
		assertEquals(MANGA_ID, safe.favourites.single().mangaId)
		assertTrue(safe.bookmarks.isEmpty() && safe.scrobblings.isEmpty())
		assertTrue(checkNotNull(safe.config).settings.isEmpty())
		assertTrue(checkNotNull(safe.config).mangaPrefs.isEmpty())
		assertSame(snapshot, snapshot.scrubPrivateOnly(emptySet()))
	}

	@Test
	fun `Drive strips legacy private settings even without owners and rechecks pin values at upload`() {
		val json = Json { encodeDefaults = true }
		val pins = "fav_pinned_order_42"
		val group = "fav_pinned_order_${1L shl 61}"
		val local = mapOf(
			pins to BackupPrimitive.StringValue("101,102,103,102,-7"),
			group to BackupPrimitive.StringValue("102"),
			"chapter_page_reset_stamp_101_1" to BackupPrimitive.LongValue(-3),
		)
		val old = SyncSnapshot(config = SyncConfig(revision = 9, settings = local + mapOf(
			"discord_private_behaviour" to BackupPrimitive.StringValue("GENERIC"),
			"discord_rpc" to BackupPrimitive.BoolValue(true),
			"discord_provider_package" to BackupPrimitive.StringValue("org.example.chat"),
			"details_chapter_options_v1_novel_private_grouping" to BackupPrimitive.StringValue("blocked"),
			"chapter_page_reset_stamp_101_1_1" to BackupPrimitive.LongValue(1),
			"fav_pinned_order_0" to BackupPrimitive.LongValue(102),
		)))
		val safe = old.normalConfigOnly(emptySet())
		assertEquals(local, safe.config?.settings)
		assertSame(safe, safe.scrubPrivateOnly(emptySet()))
		val wire = json.encodeDrivePayload(old, emptySet()).decodeToString()
		assertEquals(local, json.decodeFromString<SyncSnapshot>(wire).config?.settings)
		val combined = checkNotNull(SyncMerger.combine(listOf(SyncSnapshot(), safe)))
		val payload = json.encodeDrivePayload(combined, setOf(102L)).decodeToString()
		val received = checkNotNull(json.decodeFromString<SyncSnapshot>(payload).config)
		assertEquals(9L, received.revision)
		assertEquals(local + (pins to BackupPrimitive.StringValue("101,103,-7")), received.settings)
		assertEquals(local[pins], old.config?.settings?.get(pins))
	}

	@Test
	fun `Drive strips private chapter flags even for a shared title and a remote-only config`() {
		val normal = "chapter_read_overrides_-72"
		val flags = BackupPrimitive.StringSetValue(setOf("17:1"))
		val remote = SyncSnapshot(config = SyncConfig(settings = mapOf(
			normal to flags, "${normal}_1" to BackupPrimitive.StringSetValue(setOf("17:0")),
		)))
		val json = Json { encodeDefaults = true }
		val payload = json.encodeDrivePayload(remote, emptySet()).decodeToString()
		assertTrue("${normal}_1" in checkNotNull(remote.partitionFavouriteDeletions().config).settings)
		assertFalse("17:0" in payload)
		val received = json.decodeFromString<SyncSnapshot>(payload)
		assertEquals(mapOf(normal to flags), received.config?.settings)
		assertSame(received, received.scrubPrivateOnly(emptySet()))
	}

	@Test
	fun `final Drive payload removes private metadata and propagates only the deletion key`() {
		val json = Json { encodeDefaults = true }
		val removed = favourite(200).copy(isPinned = true, sortKey = 7)
		val snapshot = SyncSnapshot(
			favourites = listOf(removed, favourite(0).copy(categoryId = 3)),
			history = listOf(SyncHistory(MANGA_ID, 1, 2, 3, 4, 0f, 0f, 0, 5, manga())),
			bookmarks = listOf(BookmarkBackup(manga(), emptyList())),
			scrobblings = listOf(ScrobblingBackup(1, 2, MANGA_ID, 3, comment = "fixture")),
			tracks = listOf(SyncTrack(MANGA_ID, 2, 1, 1, 1, 0, manga = manga())),
			feed = listOf(feed("fixture")),
			stats = listOf(StatsBackup(MANGA_ID, 1, 500, 5, 1, true)),
			readerJourney = listOf(ReaderJourneyBackup(MANGA_ID, 2, false, 0, 1, 10, 1, 1, true)),
			config = SyncConfig(mangaPrefs = listOf(SyncMangaPrefs(MANGA_ID, 1, 0f, 0f, false, false, false, titleOverride = "fixture"))),
		)
		assertSame(snapshot, snapshot.scrubPrivateOnly(emptySet()))
		val payload = json.encodeDrivePayload(snapshot, setOf(MANGA_ID)).decodeToString()
		val wire = json.parseToJsonElement(payload).jsonObject
		for (name in listOf("favourites", "history", "bookmarks", "scrobblings", "tracks", "feed", "stats", "reader_journey")) {
			assertTrue(name, wire.getValue(name).jsonArray.isEmpty())
		}
		assertTrue(wire.getValue("config").jsonObject.getValue("manga_prefs").jsonArray.isEmpty())
		assertEquals(setOf("manga_id", "category_id", "deleted_at"),
			wire.getValue("favourite_deletions").jsonArray.single().jsonObject.keys)
		assertFalse(listOf("fixture", "example.com", "TEST", "Manga").any { it in payload })
		val received = json.decodeFromString<SyncSnapshot>(payload).expandFavouriteDeletions().favourites
		val key = received.single()
		assertEquals(removed.mangaId, key.mangaId)
		assertEquals(removed.categoryId, key.categoryId)
		assertEquals(removed.deletedAt, key.deletedAt)
		assertNull(key.manga)
		val live = favourite(0)
		assertEquals(key, SyncMerger.mergeFavourites(listOf(live), received).single())
		assertEquals(live, SyncMerger.mergeFavourites(listOf(live), received, false).single())
		assertEquals(key, SyncMerger.mergeFavourites(listOf(removed), received).single())
		assertEquals(key, SyncMerger.mergeFavourites(received, listOf(removed)).single())
		val newer = live.copy(createdAt = 201)
		assertEquals(newer, SyncMerger.mergeFavourites(listOf(newer), received).single())
	}

	@Test
	fun `partially readable snapshot contributes safe rows alongside canonical but cannot replace it`() {
		val good = ReaderJourneyBackup(11, 12, false, 0, 1, 10, 1, 1, true)
		val bad = ReaderJourneyBackup(13, 14, false, 0, 1, 999, 1, 1, true)
		val damaged = SyncSnapshot(readerJourney = listOf(good, bad), stats = listOf(StatsBackup(11, 1, 500, 5, 1, true)))
		val canonical = SyncSnapshot(readerJourney = listOf(ReaderJourneyBackup(15, 16, false, 0, 1, 10, 1, 1, true)))
		assertFalse(damaged.canReplace())
		for (files in listOf(listOf(damaged, canonical), listOf(canonical, damaged))) {
			val readable = (files + SyncSnapshot(schemaVersion = 5)).readableSnapshots()
			assertEquals(files, readable)
			val merged = checkNotNull(SyncMerger.combine(readable.map { it.normalJourneyOnly() }))
			assertEquals(setOf(11L, 15L), merged.readerJourney.map { it.mangaId }.toSet())
			assertEquals(11L, merged.stats.single().mangaId)
			assertEquals(listOf(canonical), files.filter { it.canReplace() })
		}
		val row = Json.encodeToString(ReaderJourneyBackup.serializer(), good)
		val recovered = Json.recoverJourneyRows("""{"schema":6,"reader_journey":[{},$row]}""")
		assertEquals(11L, checkNotNull(recovered).readerJourney.single().mangaId)
	}

	@Test
	fun `legacy and duplicate snapshots cannot restore or relay unverified Journey records`() {
		val old = SyncSnapshot(
			schemaVersion = 5,
			readerJourney = listOf(ReaderJourneyBackup(10, 20, false, 0, 4, 13, 1, 4)),
			readerAchievements = listOf(ReaderAchievementBackup("FIRST_CHAPTER", 1)),
			stats = listOf(StatsBackup(10, 1, 500, 5)),
		)
		val normal = ReaderJourneyBackup(10, 20, false, 0, 1, 10, 9, 9, verifiedNormal = true)
		val clean = SyncSnapshot(readerJourney = listOf(normal))
		for (stale in listOf(old, old.copy(schemaVersion = SyncSnapshot.SCHEMA_VERSION))) {
			val only = checkNotNull(SyncMerger.combine(listOf(stale)))
			assertEquals(emptyList<ReaderJourneyBackup>(), only.readerJourney)
			assertEquals(emptyList<ReaderAchievementBackup>(), only.readerAchievements)
			assertEquals(emptyList<StatsBackup>(), only.stats)
			for (files in listOf(listOf(stale, clean), listOf(clean, stale))) {
				val merged = checkNotNull(SyncMerger.combine(files))
				assertEquals(10L, merged.readerJourney.single().awardedXp)
				assertEquals(9L, merged.readerJourney.single().firstCompletedAt)
				assertSame(merged, merged.normalJourneyOnly())
				assertEquals(0, merged.normalJourneyOnly(setOf(10L)).readerJourney.size)
			}
		}
		assertEquals(13L, old.readerJourney.single().awardedXp)
	}

	@Test
	fun `deletion safety keeps the live remote favorite`() {
		val localDeletion = favourite(deletedAt = 300L)
		val remoteLive = favourite(deletedAt = 0L)

		val result = SyncMerger.mergeFavourites(
			local = listOf(localDeletion),
			remote = listOf(remoteLive),
			propagateDeletions = false,
		)

		assertEquals(1, result.size)
		assertSame(remoteLive, result.single())
	}

	@Test
	fun `deletions still propagate when safety is disabled`() {
		val localDeletion = favourite(deletedAt = 300L)
		val remoteLive = favourite(deletedAt = 0L)

		val result = SyncMerger.mergeFavourites(
			local = listOf(localDeletion),
			remote = listOf(remoteLive),
			propagateDeletions = true,
		)

		assertEquals(1, result.size)
		assertSame(localDeletion, result.single())
	}

	@Test
	fun `deletion safety removes category tombstones from the cloud result`() {
		val deletion = category(deletedAt = 300L)

		val result = SyncMerger.mergeCategories(
			local = listOf(deletion),
			remote = emptyList(),
			propagateDeletions = false,
		)

		assertEquals(emptyList<SyncCategory>(), result)
	}

	@Test
	fun `remote category colliding on id is remapped, not merged into a different category`() {
		// Phone: "Reading" is id 1. Tablet: "Manhwa" is id 1 with a favourite in it.
		val localReading = category(deletedAt = 0L).copy(categoryId = 1, title = "Reading")
		val remoteManhwa = category(deletedAt = 0L).copy(categoryId = 1, title = "Manhwa", createdAt = 999L)
		val remoteFavourite = favourite(deletedAt = 0L).copy(categoryId = 1L)

		val (categories, favourites) = SyncMerger.remapRemoteCategories(
			remoteCategories = listOf(remoteManhwa),
			remoteFavourites = listOf(remoteFavourite),
			localCategories = listOf(localReading),
		)

		val manhwa = categories.single()
		assertEquals("Manhwa", manhwa.title)
		assertEquals(2, manhwa.categoryId) // moved off the colliding id
		assertEquals(2L, favourites.single().categoryId) // favourite follows its category

		// And the id-keyed merge now keeps BOTH categories instead of clobbering "Reading".
		val merged = SyncMerger.mergeCategories(listOf(localReading), categories)
		assertEquals(setOf("Reading", "Manhwa"), merged.mapTo(HashSet()) { it.title })
	}

	@Test
	fun `same-titled category on two devices converges onto the local id`() {
		val local = category(deletedAt = 0L).copy(categoryId = 3, title = "Reading")
		val remote = category(deletedAt = 0L).copy(categoryId = 7, title = " reading ")
		val remoteFavourite = favourite(deletedAt = 0L).copy(categoryId = 7L)

		val (categories, favourites) = SyncMerger.remapRemoteCategories(
			remoteCategories = listOf(remote),
			remoteFavourites = listOf(remoteFavourite),
			localCategories = listOf(local),
		)

		assertEquals(3, categories.single().categoryId)
		assertEquals(3L, favourites.single().categoryId)
	}

	@Test
	fun `remap is identity when id spaces already agree`() {
		val local = category(deletedAt = 0L).copy(categoryId = 2, title = "Reading")
		val remote = category(deletedAt = 0L).copy(categoryId = 2, title = "Reading")
		val remoteFavourites = listOf(favourite(deletedAt = 0L))

		val (categories, favourites) = SyncMerger.remapRemoteCategories(
			remoteCategories = listOf(remote),
			remoteFavourites = remoteFavourites,
			localCategories = listOf(local),
		)

		assertSame(remote, categories.single())
		assertSame(remoteFavourites, favourites)
	}

	@Test
	fun `legacy private and withheld events never arbitrate or upload as Normal`() {
		val normal = feed("shared")
		val old = SyncSnapshot(schemaVersion = 6, feed = listOf(normal))
		assertFalse(old.canReplace())
		assertTrue(old.normalFeedOnly().feed.isEmpty())
		val unknown = SyncFeedEntry(MANGA_ID, "legacy", createdAt = 10, isUnread = false, manga = manga())
		val hidden = SyncFeedEntry(MANGA_ID, "private", createdAt = 10, isUnread = false,
			manga = manga(), space = 1, eventId = normal.eventId)
		val mixed = SyncSnapshot(feed = listOf(normal, hidden, unknown),
			tracks = listOf(SyncTrack(MANGA_ID, 1, 99, 3, 4, 0, manga = manga())))
		assertSame(normal, SyncMerger.mergeFeed(listOf(normal), listOf(hidden, unknown)).single())
		assertTrue(mixed.normalFeedOnly(setOf(MANGA_ID)).feed.isEmpty())
		val bytes = Json { encodeDefaults = true }.encodeDrivePayload(mixed, emptySet())
		val received = Json.decodeFromString<SyncSnapshot>(bytes.decodeToString())
		assertEquals(7, received.schemaVersion)
		assertTrue(received.tracks.isEmpty())
		assertEquals(normal.eventId, received.feed.single().eventId)
		assertEquals(1, SyncMerger.mergeFeed(emptyList(), received.feed, setOf("$MANGA_ID:shared")).size)
		assertTrue(SyncMerger.mergeFeed(emptyList(), received.feed, setOf(normal.eventId)).isEmpty())
	}

	@Test
	fun `same feed event detected on two devices is merged once`() {
		val local = feed(chapters = "Chapter 11\nChapter 12", createdAt = 200L, unread = true)
		val remote = feed(chapters = " chapter 12 \nCHAPTER 11", createdAt = 100L, unread = false)

		val result = SyncMerger.mergeFeed(listOf(local), listOf(remote))

		assertEquals(1, result.size)
		assertEquals(100L, result.single().createdAt)
		assertFalse(result.single().isUnread)
	}

	@Test
	fun `same feed event keeps available chapter ids`() {
		val local = feed(
			chapters = "Chapter 11\nChapter 12",
			chapterIds = "",
			createdAt = 100L,
		)
		val remote = feed(
			chapters = "chapter 12\nchapter 11",
			chapterIds = "111\n222",
			createdAt = 200L,
		)

		val result = SyncMerger.mergeFeed(listOf(local), listOf(remote))

		assertEquals("111\n222", result.single().chapterIds)
	}

	@Test
	fun `different feed chapter events remain separate`() {
		val result = SyncMerger.mergeFeed(
			local = listOf(feed(chapters = "Chapter 11")),
			remote = listOf(feed(chapters = "Chapter 12")),
		)

		assertEquals(2, result.size)
	}

	@Test
	fun `same Reader Journey completion from two devices does not double XP`() {
		val local = journey(chapterId = 10L, completionCount = 1, awardedXp = 10L, lastCompletedAt = 100L)
		val remote = journey(chapterId = 10L, completionCount = 1, awardedXp = 10L, lastCompletedAt = 200L)

		val result = SyncMerger.mergeReaderJourney(listOf(local), listOf(remote))

		assertEquals(1, result.size)
		assertEquals(10L, result.single().awardedXp)
		assertEquals(1, result.single().completionCount)
		assertEquals(100L, result.single().firstCompletedAt)
		assertEquals(200L, result.single().lastCompletedAt)
	}

	@Test
	fun `Reader Journey merge keeps strongest reread state without addition`() {
		val local = journey(chapterId = 10L, completionCount = 2, awardedXp = 11L, lastCompletedAt = 200L)
		val remote = journey(chapterId = 10L, completionCount = 4, awardedXp = 13L, lastCompletedAt = 400L)

		val result = SyncMerger.mergeReaderJourney(listOf(local), listOf(remote)).single()

		assertEquals(4, result.completionCount)
		assertEquals(13L, result.awardedXp)
		assertEquals(400L, result.lastCompletedAt)
	}

	@Test
	fun `different Reader Journey chapters remain separate`() {
		val result = SyncMerger.mergeReaderJourney(
			local = listOf(journey(chapterId = 10L)),
			remote = listOf(journey(chapterId = 11L)),
		)

		assertEquals(setOf(10L, 11L), result.mapTo(HashSet()) { it.chapterId })
	}


	@Test
	fun `Reader achievement merge keeps earliest unlock and never duplicates`() {
		val local = ReaderAchievementBackup("CHAPTERS_100", 300L)
		val remote = ReaderAchievementBackup("CHAPTERS_100", 200L)

		val result = SyncMerger.mergeReaderAchievements(listOf(local), listOf(remote))

		assertEquals(1, result.size)
		assertEquals("CHAPTERS_100", result.single().achievementId)
		assertEquals(200L, result.single().unlockedAt)
	}

	@Test
	fun `different Reader achievements remain separate`() {
		val result = SyncMerger.mergeReaderAchievements(
			local = listOf(ReaderAchievementBackup("FIRST_CHAPTER", 100L)),
			remote = listOf(ReaderAchievementBackup("FIRST_NOVEL", 200L)),
		)

		assertEquals(setOf("FIRST_CHAPTER", "FIRST_NOVEL"), result.mapTo(HashSet()) { it.achievementId })
	}

	@Test
	fun `schema one snapshots remain readable`() {
		val snapshot = Json.decodeFromString<SyncSnapshot>("""{"schema":1}""")
		val prefs = Json.decodeFromString<SyncMangaPrefs>(
			"""
			{
				"manga_id": 1,
				"mode": 0,
				"cf_brightness": 0.0,
				"cf_contrast": 0.0,
				"cf_invert": false,
				"cf_grayscale": false,
				"cf_book": false,
				"cover_override": "file:///old-device/cover.jpg"
			}
			""".trimIndent(),
		)

		assertEquals(1, snapshot.schemaVersion)
		assertEquals(emptyList<SyncFeedEntry>(), snapshot.feed)
		assertEquals(emptyList<ReaderJourneyBackup>(), snapshot.readerJourney)
		assertEquals(emptyList<ReaderAchievementBackup>(), snapshot.readerAchievements)
		assertNull(prefs.coverData)
	}

	private fun favourite(deletedAt: Long) = SyncFavourite(
		mangaId = MANGA_ID,
		categoryId = 2L,
		sortKey = 0,
		isPinned = false,
		createdAt = 100L,
		deletedAt = deletedAt,
		manga = manga(),
	)

	private fun category(deletedAt: Long) = SyncCategory(
		categoryId = 2,
		createdAt = 100L,
		sortKey = 0,
		title = "Reading",
		order = "NEWEST",
		track = true,
		downloadNewChapters = false,
		isVisibleInLibrary = true,
		deletedAt = deletedAt,
	)

	private fun feed(
		chapters: String,
		chapterIds: String = "",
		createdAt: Long = 100L,
		unread: Boolean = true,
	) = SyncFeedEntry(
		space = 0,
		eventId = java.util.UUID.nameUUIDFromBytes(chapters.lines().map { it.trim().lowercase() }.sorted().toString().toByteArray()).toString(),
		mangaId = MANGA_ID,
		chapters = chapters,
		chapterIds = chapterIds,
		createdAt = createdAt,
		isUnread = unread,
		manga = manga(),
	)

	private fun journey(
		chapterId: Long,
		completionCount: Int = 1,
		awardedXp: Long = 10L,
		lastCompletedAt: Long = 100L,
	) = ReaderJourneyBackup(
		mangaId = MANGA_ID,
		chapterId = chapterId,
		isNovel = false,
		readingUnits = 0,
		completionCount = completionCount,
		awardedXp = awardedXp,
		firstCompletedAt = 100L,
		lastCompletedAt = lastCompletedAt,
	)

	private fun manga() = MangaBackup(
		id = MANGA_ID,
		title = "Manga",
		url = "/manga",
		publicUrl = "https://example.com/manga",
		coverUrl = "https://example.com/cover.jpg",
		source = "TEST",
	)

	private companion object {

		const val MANGA_ID = 1L
	}
}
