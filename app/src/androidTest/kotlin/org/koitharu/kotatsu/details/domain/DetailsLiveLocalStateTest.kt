package org.koitharu.kotatsu.details.domain

import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelStore
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.bookmarks.domain.BookmarksRepository
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.data.ChapterPersonalRepository
import org.koitharu.kotatsu.details.data.ChapterProgressRepository
import org.koitharu.kotatsu.local.library.LocalContentReader
import org.koitharu.kotatsu.details.data.ChapterPersonalKey
import org.koitharu.kotatsu.details.data.ChapterPersonalMetadata
import org.koitharu.kotatsu.details.ui.mapChapters
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.details.ui.renameableChapterFile
import org.koitharu.kotatsu.details.ui.pager.ChaptersPagesViewModel
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.domain.DeleteLocalMangaUseCase
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.longHashCode
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject

/** Uses the real interactor, persisted index, filesystem and ViewModel event/remapping flows. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class DetailsLiveLocalStateTest {

	@get:Rule var hiltRule = HiltAndroidRule(this)

	@Inject lateinit var interactor: DetailsInteractor
	@Inject lateinit var localIndex: LocalMangaIndex
	@Inject lateinit var localRepository: LocalMangaRepository
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var bookmarksRepository: BookmarksRepository
	@Inject lateinit var historyRepository: HistoryRepository
	@Inject lateinit var scheduler: DownloadWorker.Scheduler
	@Inject lateinit var destinations: DownloadDestinationStore
	@Inject lateinit var deleteLocal: DeleteLocalMangaUseCase
	@Inject lateinit var mangaDataRepository: MangaDataRepository
	@Inject lateinit var repositories: MangaRepository.Factory
	@Inject lateinit var chapterPersonalRepository: ChapterPersonalRepository
	@Inject lateinit var chapterProgressRepository: ChapterProgressRepository
    @Inject lateinit var localContentReader: LocalContentReader

	private val context = InstrumentationRegistry.getInstrumentation().targetContext
	private val events = MutableSharedFlow<LocalManga?>()
	private val viewModels = ViewModelStore()
	private lateinit var root: File
	private lateinit var privateRoot: File
	private var previousPrivateRoot: String? = null
	private var previousNormalRoot: String? = null
	private var previousPrivateLegacyRoots: Set<String>? = null
	private var previousNormalLegacyRoots: Set<String>? = null
	private val indexIds = HashSet<Long>()

	@Before
	fun setUp() {
		// HiltTestApplication does not provide the production WorkManager configuration.
		runCatching { WorkManager.getInstance(context) }.getOrElse {
			WorkManager.initialize(context, Configuration.Builder().build())
			WorkManager.getInstance(context)
		}
		hiltRule.inject()
		root = temporaryDirectory(context.cacheDir)
		privateRoot = temporaryDirectory(context.cacheDir)
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		previousPrivateRoot = prefs.getString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, null)
		previousNormalRoot = prefs.getString(AppSettings.KEY_LOCAL_STORAGE, null)
		previousPrivateLegacyRoots = prefs.getStringSet("private_download_legacy_roots", null)?.toSet()
		previousNormalLegacyRoots = prefs.getStringSet("normal_download_legacy_roots", null)?.toSet()
		prefs.edit(commit = true) {
			putString(AppSettings.KEY_LOCAL_STORAGE, root.path)
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path)
			remove("private_download_legacy_roots")
			remove("normal_download_legacy_roots")
		}
	}

	@After
	fun tearDown() = runBlocking {
		InstrumentationRegistry.getInstrumentation().runOnMainSync { viewModels.clear() }
		for (id in indexIds) localIndex.delete(id)
		PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
			if (previousPrivateRoot == null) remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT)
			else putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, previousPrivateRoot)
			if (previousNormalRoot == null) remove(AppSettings.KEY_LOCAL_STORAGE)
			else putString(AppSettings.KEY_LOCAL_STORAGE, previousNormalRoot)
			if (previousPrivateLegacyRoots == null) remove("private_download_legacy_roots")
			else putStringSet("private_download_legacy_roots", previousPrivateLegacyRoots)
			if (previousNormalLegacyRoots == null) remove("normal_download_legacy_roots")
			else putStringSet("normal_download_legacy_roots", previousNormalLegacyRoots)
		}
		root.deleteRecursively()
		privateRoot.deleteRecursively()
		Unit
	}

	@Test
	fun personalEditorPersistsToTheSharedRepositoryAndUpdatesBothLiveConsumers() = runBlocking {
		val manga = remote()
		val initial = MangaDetails(manga)
		val first = viewModel(initial)
		val second = TestViewModel(FavouriteSpace.NORMAL).also {
			viewModels.put("second-personal-consumer", it)
			it.mangaDetails.value = initial
		}
		val key = ChapterPersonalKey.of(requireNotNull(manga.chapters).first())
		try {
			val item = awaitChapters(first) { true }.single { it.personalKey == key }
			val original = ChapterPersonalMetadata(2, "Existing note")
			chapterPersonalRepository.set(manga, key, original.rating, original.note, BookmarkAccess.normal, ratingsAllowed = true)
			awaitChapters(first) { list -> list.any { it.personalKey == key && it.personalMetadata == original } }
			awaitChapters(second) { list -> list.any { it.personalKey == key && it.personalMetadata == original } }

			// Even a stale row must load the current stored metadata before editing.
			InstrumentationRegistry.getInstrumentation().runOnMainSync { first.editChapterPersonal(item) }
			val editor = withTimeout(5_000L) { requireNotNull(first.chapterPersonalEditor.first { it != null }) }
			assertEquals(original, editor.personalMetadata)
			InstrumentationRegistry.getInstrumentation().runOnMainSync { first.saveChapterPersonal(4, "Updated https://example.com") }
			withTimeout(5_000L) { first.isSavingChapterPersonal.first { !it } }
			val updated = ChapterPersonalMetadata(4, "Updated https://example.com")
			assertEquals(updated, chapterPersonalRepository.get(manga.id, key, BookmarkAccess.normal, ratingsAllowed = true))
			awaitChapters(first) { list -> list.any { it.personalKey == key && it.personalMetadata == updated } }
			val secondItem = awaitChapters(second) { list -> list.any { it.personalKey == key && it.personalMetadata == updated } }
				.single { it.personalKey == key }

			InstrumentationRegistry.getInstrumentation().runOnMainSync { second.editChapterPersonal(secondItem) }
			withTimeout(5_000L) { second.chapterPersonalEditor.first { it != null } }
			InstrumentationRegistry.getInstrumentation().runOnMainSync { second.dismissChapterPersonalEditor() }
			assertEquals(updated, chapterPersonalRepository.get(manga.id, key, BookmarkAccess.normal, ratingsAllowed = true))

			InstrumentationRegistry.getInstrumentation().runOnMainSync { second.editChapterPersonal(secondItem) }
			withTimeout(5_000L) { second.chapterPersonalEditor.first { it != null } }
			InstrumentationRegistry.getInstrumentation().runOnMainSync { second.saveChapterPersonal(null, null) }
			withTimeout(5_000L) { second.isSavingChapterPersonal.first { !it } }
			awaitChapters(first) { list -> list.all { it.personalMetadata.isEmpty } }
			awaitChapters(second) { list -> list.all { it.personalMetadata.isEmpty } }
			assertEquals(0, first.reloads.get())
			assertEquals(0, second.reloads.get())
		} finally {
			chapterPersonalRepository.set(manga, key, null, null, BookmarkAccess.normal, ratingsAllowed = true)
		}
	}

	@Test
	fun indexedLocalIdDifferentFromRemoteUpdatesLocalSnapshotAndChapterMapping() = runBlocking {
		cbz(root, 1)
		val remote = remote()
		val event = LocalMangaParser(root).getManga(withDetails = false)
		assertNotEquals(remote.id, event.manga.id)
		register(remote, event)
		val initial = MangaDetails(remote)
		val vm = viewModel(initial)

		emit(event)
		val updated = awaitLocal(vm)
		val items = awaitChapters(vm) { it.downloadedIds() == setOf(1L) }

		assertNotSame(initial, updated)
		assertEquals(root, updated.local?.file)
		assertTrue(items.single { it.chapter.id == 1L }.isDownloaded)
		assertEquals(0, vm.reloads.get())
	}

	@Test
	fun unrelatedLocalEventWithSameTitleLeavesDetailsUnchanged() = runBlocking {
		cbz(root, 1)
		val remote = remote()
		register(remote, LocalMangaParser(root).getManga(withDetails = false))
		val unrelatedRoot = File(root, "unrelated").apply { mkdir() }
		cbz(unrelatedRoot, 1)
		val unrelated = LocalMangaParser(unrelatedRoot).getManga(withDetails = false).let {
			it.copy(manga = it.manga.copy(title = remote.title))
		}
		val initial = MangaDetails(remote)
		val vm = viewModel(initial)

		assertSame(initial, interactor.updateLocal(initial, unrelated))
		emit(unrelated)
		emit(null) // Serial collection barrier; no local container exists in this Details snapshot.

		assertSame(initial, vm.mangaDetails.value)
		assertEquals(0, vm.reloads.get())
	}

	@Test
	fun unrelatedEventWithoutPersistedIdentityLeavesDetailsUnchanged() = runBlocking {
		cbz(root, 1)
		val remote = remote()
		val unrelated = LocalMangaParser(root).getManga(withDetails = false)
		val initial = MangaDetails(remote)
		val vm = viewModel(initial)
		assertFalse(remote.id in localIndex)

		assertSame(initial, interactor.updateLocal(initial, unrelated))
		emit(unrelated)
		emit(null)

		assertSame(initial, vm.mangaDetails.value)
		assertEquals(0, vm.reloads.get())
	}

	@Test
	fun partialDeletionReplacesConcreteSnapshotAndRemapsDownloadedFlagsWithoutRefresh() = runBlocking {
		val victim = cbz(root, 1)
		val survivor = cbz(root, 2)
		val remote = remote()
		val before = concrete(remote, listOf(victim, survivor))
		val initial = MangaDetails(remote).copy(localManga = before)
		val vm = viewModel(initial)
		awaitChapters(vm) { it.downloadedIds() == setOf(1L, 2L) }
		assertTrue(victim.delete())
		val event = concrete(remote, listOf(survivor))

		emit(event)
		val updated = withTimeout(5_000L) {
			vm.mangaDetails.first { it?.local?.manga?.chapters?.size == 1 }
		}
		val items = awaitChapters(vm) { it.downloadedIds() == setOf(2L) }

		assertNotSame(before.manga.chapters, updated?.local?.manga?.chapters)
		assertFalse(items.single { it.chapter.id == 1L }.isDownloaded)
		assertTrue(items.single { it.chapter.id == 2L }.isDownloaded)
		assertEquals(0, vm.reloads.get())
	}

	@Test
	fun officialExhentaiOnlyAcceptsScopedDownloadEvents() = runBlocking {
		PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
			remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT)
		}
		assertEquals(destinations.effectiveRoot(FavouriteSpace.NORMAL), destinations.effectiveRoot(FavouriteSpace.PRIVATE))
		val source = MangaSource("TSUKI:MIYORARE:miyorare-global:EXHENTAI")
		val seed = remote()
		val chapter = seed.chapters.orEmpty().first().copy(source = source)
		val gallery = seed.copy(source = source, chapters = listOf(chapter))
		val file = cbz(root, 1)
		val parsed = LocalMangaParser(file).getManga(withDetails = false)
		val saved = parsed.copy(manga = parsed.manga.copy(chapters = listOf(
			chapter.copy(source = LocalMangaSource, url = file.toUri().toString()),
		)))
		val normal = viewModel(MangaDetails(gallery), FavouriteSpace.NORMAL)
		val private = viewModel(MangaDetails(gallery), FavouriteSpace.PRIVATE)
		withTimeout(5_000L) {
			normal.chapters.first { it.size == 1 }
			private.chapters.first { it.size == 1 }
			events.subscriptionCount.first { it >= 2 }
			emit(saved.copy(manga = saved.manga.copy(id = gallery.id)))
			while (private.mangaDetails.value?.local == null) {
				localRepository.publishExhentaiDownload(gallery.id, FavouriteSpace.PRIVATE, saved)
				kotlinx.coroutines.yield()
			}
			assertEquals(file.canonicalFile, private.mangaDetails.value?.local?.file?.canonicalFile)
			assertEquals(null, normal.mangaDetails.value?.local)
			assertEquals(0, private.reloads.get())
		}
	}

	@Test
	fun localExhentaiCopyIsVisibleBeforeSlowRemoteMetadataAndSurvivesItsArrival() = runBlocking {
		val gallery = remote()
		val file = cbz(root, 1)
		val local = LocalMangaParser(file).getManga(withDetails = false)
		val allowRemote = CompletableDeferred<Unit>()
		val early = CompletableDeferred<Unit>()
		val source = flow {
			emit(MangaDetails(gallery))
			allowRemote.await()
			emit(MangaDetails(gallery.copy(title = "Fresh metadata")).copy(isLoaded = true))
		}
		val snapshots = async {
			source.withEarlyLocalCopy(flow {
				emit(null)
				emit(local)
			}).onEach {
				if (!it.isLoaded && it.local == local) early.complete(Unit)
			}.toList()
		}
		try {
			withTimeout(5_000L) { early.await() }
			assertFalse(allowRemote.isCompleted)
		} finally {
			allowRemote.complete(Unit)
		}
		val final = snapshots.await().last()
		assertEquals("Fresh metadata", final.sourceManga.title)
		assertEquals(local, final.local)
	}

	@Test
	fun firstDownloadIsAcceptedThroughAliasDespiteStaleNonEmptyRemoteIndexRow() = runBlocking {
		cbz(root, 1)
		val remote = remote()
		val oldRoot = File(root, "older-copy").apply { mkdir() }
		cbz(oldRoot, 1)
		val old = LocalMangaParser(oldRoot).getManga(withDetails = false)
		localIndex.put(old.copy(manga = old.manga.copy(id = remote.id)))
		val event = LocalMangaParser(root).getManga(withDetails = false)
		register(remote, event)
		val vm = viewModel(MangaDetails(remote))

		emit(event)
		assertEquals(root, awaitLocal(vm).local?.file)
		awaitChapters(vm) { it.downloadedIds() == setOf(1L) }
		assertEquals(0, vm.reloads.get())
	}

	@Test
	fun persistedRemoteIndexRowWithoutAliasRetainsLegacyIdentityFallback() = runBlocking {
		cbz(root, 1)
		val remote = remote()
		val event = LocalMangaParser(root).getManga(withDetails = false)
		localIndex.put(event.copy(manga = event.manga.copy(id = remote.id)))
		indexIds += remote.id
		val vm = viewModel(MangaDetails(remote))

		emit(event)
		assertEquals(root, awaitLocal(vm).local?.file)
		awaitChapters(vm) { it.downloadedIds() == setOf(1L) }
		assertEquals(0, vm.reloads.get())
	}

	@Test
	fun sameRemoteIdFromPrivateRootCannotChangeNormalDetails() = runBlocking {
		cbz(root, 1)
		val remote = remote()
		val initial = MangaDetails(remote).copy(localManga = concrete(remote, listOf(File(root, "Chapter 1.cbz"))))
		val privateFile = cbz(privateRoot, 2)
		val otherSpace = concrete(remote, listOf(privateFile), container = privateRoot)
		val vm = viewModel(initial)

		emit(otherSpace)
		emit(null) // Root still exists, so this barrier must leave the current snapshot untouched.

		assertSame(initial, vm.mangaDetails.value)
		assertEquals(0, vm.reloads.get())
	}

	@Test
	fun sameRemoteIdFromNormalRootCannotChangePrivateDetails() = runBlocking {
		val privateFile = cbz(privateRoot, 1)
		val remote = remote()
		val initial = MangaDetails(remote).copy(localManga = concrete(remote, listOf(privateFile), privateRoot))
		val normalFile = cbz(root, 2)
		val vm = viewModel(initial, FavouriteSpace.PRIVATE)

		emit(concrete(remote, listOf(normalFile)))
		emit(null)

		assertSame(initial, vm.mangaDetails.value)
		assertEquals(0, vm.reloads.get())
	}

	@Test
	fun privateDestinationNestedUnderNormalRootStillCannotChangeNormalDetails() = runBlocking {
		val normalFile = cbz(root, 1)
		val nestedPrivate = File(root, "private-destination").apply { mkdir() }
		PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, nestedPrivate.path)
		}
		val remote = remote()
		val initial = MangaDetails(remote).copy(localManga = concrete(remote, listOf(normalFile)))
		val privateFile = cbz(nestedPrivate, 2)
		val vm = viewModel(initial)

		emit(concrete(remote, listOf(privateFile), nestedPrivate))
		emit(null)

		assertSame(initial, vm.mangaDetails.value)
	}

	@Test
	fun normalDestinationNestedUnderPrivateRootStillCannotChangePrivateDetails() = runBlocking {
		val privateFile = cbz(privateRoot, 1)
		val nestedNormal = File(privateRoot, "normal-destination").apply { mkdir() }
		PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
			putString(AppSettings.KEY_LOCAL_STORAGE, nestedNormal.path)
		}
		val remote = remote()
		val initial = MangaDetails(remote).copy(localManga = concrete(remote, listOf(privateFile), privateRoot))
		val normalFile = cbz(nestedNormal, 2)
		val vm = viewModel(initial, FavouriteSpace.PRIVATE)

		emit(concrete(remote, listOf(normalFile), nestedNormal))
		emit(null)

		assertSame(initial, vm.mangaDetails.value)
	}

	@Test
	fun nullEventWithExistingRootDoesNotReloadOrClearLocalMarkers() = runBlocking {
		val file = cbz(root, 1)
		val remote = remote()
		val initial = MangaDetails(remote).copy(localManga = concrete(remote, listOf(file)))
		val vm = viewModel(initial)

		emit(null)
		emit(null)

		assertSame(initial, vm.mangaDetails.value)
		assertEquals(0, vm.reloads.get())
	}

	@Test
	fun nullEventWithRemovedRootRestoresOnlineChaptersAndKeepsSourceCoverWithoutReload() = runBlocking {
		assertLastCopyRemoval(sourceCover = "https://example.invalid/cover.jpg")
	}

	@Test
	fun removingLastDownloadClearsLocalCoverWhenSourceHasNoArtwork() = runBlocking {
		assertLastCopyRemoval(sourceCover = null)
	}

	private suspend fun assertLastCopyRemoval(sourceCover: String?) {
		val file = cbz(root, 1)
		val remote = remote().copy(coverUrl = sourceCover, largeCoverUrl = null)
		val localCover = "${file.toUri()}#1.jpg"
		val local = concrete(remote.copy(coverUrl = localCover), listOf(file))
		val online = MangaDetails(remote).copy(isLoaded = true, description = "Source metadata")
		val vm = viewModel(online.copy(localManga = local))
		val before = awaitChapters(vm) { it.downloadedIds() == setOf(1L) }
		val downloaded = before.single { it.chapter.id == 1L }
		assertEquals(LocalMangaSource, downloaded.chapter.source)
		assertFalse(downloaded.canDownload)
		assertEquals(sourceCover ?: localCover, withTimeout(5_000L) { vm.coverUrl.first { it != null } })

		assertTrue(root.deleteRecursively())
		val otherSpace = concrete(remote, listOf(cbz(privateRoot, 2)), privateRoot)

		emit(null)
		emit(otherSpace) // Serial barrier; this concrete event is rejected by the space boundary.

		assertEquals(0, vm.reloads.get())
		assertEquals(online, vm.mangaDetails.value)
		val after = awaitChapters(vm) { it.downloadedIds().isEmpty() }
		assertEquals(before.map { it.personalKey }, after.map { it.personalKey })
		assertEquals(
			remote.chapters.orEmpty().associate { it.id to it.url },
			after.associate { it.chapter.id to it.chapter.url },
		)
		assertTrue(after.all { it.chapter.source == remote.source && it.canDownload })
		assertTrue(after.none { it.isDownloading || it.isDownloaded })
		assertEquals(sourceCover, vm.mangaDetails.value?.coverUrl)
		withTimeout(5_000L) { vm.coverUrl.first { it == sourceCover } }
	}

	@Test
	fun renamedOrphanReattachesToCanonicalChapterAndResolvesPagesOffline() = runBlocking {
		val remote = remote()
		val old = File(root, "Chapter 1 END.cbz")
		check(cbz(root, 1).renameTo(old))
		val originalBytes = old.readBytes()
		val other = cbz(root, 2)

		suspend fun lookup() = localRepository.findSavedMangaAtPath(remote, root, rememberIdentity = false)
		fun MangaDetails.rows() = mapChapters(
			currentChapterId = -1L, newCount = 0, branch = null, bookmarks = emptyList(),
			isGrid = false, isDownloadedOnly = false,
		)

		val before = MangaDetails(remote).copy(localManga = requireNotNull(lookup()))
		val oldRow = before.rows().single { it.chapter.title == "Chapter 1 END" }
		val onlineRow = before.rows().single { it.chapter.title == "Chapter 1" }
		assertFalse(onlineRow.isDownloaded)
		assertEquals(null, before.renameableChapterFile(onlineRow))
		assertEquals(old, before.renameableChapterFile(oldRow))

		val otherCopy = concrete(remote, listOf(cbz(privateRoot, 1)), privateRoot)
		val wrongRoot = runCatching {
			localRepository.renameChapterDownload(remote, root, old, "Chapter 1") { otherCopy }
		}
		assertTrue(wrongRoot.isFailure)
		assertTrue(old.isFile)
		assertTrue(localRepository.renameChapterDownload(remote, root, old, "Chapter 1") { lookup() })

		val rows = MangaDetails(remote).copy(localManga = requireNotNull(lookup())).rows()
		assertEquals(listOf("Chapter 1", "Chapter 2"), rows.map { it.chapter.title })
		assertEquals(setOf(1L, 2L), rows.downloadedIds())
		assertEquals(LocalMangaSource, rows.first().chapter.source)
		val pageUri = localRepository.getPages(rows.first().chapter).single().url.toUri()
		assertEquals("1.jpg", pageUri.fragment)
		assertEquals(File(root, "Chapter 1.cbz").canonicalFile, File(checkNotNull(pageUri.path)).canonicalFile)
		assertTrue(originalBytes.contentEquals(File(root, "Chapter 1.cbz").readBytes()))
		assertFalse(old.exists())
		assertTrue(other.isFile)
	}

	private suspend fun register(remote: Manga, event: LocalManga) {
		indexIds += remote.id
		localIndex.registerDownloadAlias(remote.id, event.manga.id, event.file)
	}

	private fun remote(): Manga {
		val source = MangaSource("MIHON_424242")
		return SampleData.mangaDetails.copy(
			id = "remote:${root.path}".longHashCode(), title = "Details live-state regression", source = source,
			chapters = List(2) { index ->
				SampleData.chapter.copy(
					id = index + 1L, title = "Chapter ${index + 1}", number = index + 1f, volume = 0,
					url = "https://example.invalid/chapter/${index + 1}", source = source, branch = null, scanlator = null,
				)
			},
		)
	}

	private fun concrete(remote: Manga, files: List<File>, container: File = root): LocalManga = LocalManga(
		remote.copy(
			url = container.toUri().toString(), publicUrl = container.toUri().toString(), source = LocalMangaSource,
			chapters = remote.chapters.orEmpty().mapNotNull { chapter ->
				files.singleOrNull { it.name == "${chapter.title}.cbz" }?.let { file ->
					chapter.copy(url = file.toUri().toString(), source = LocalMangaSource)
				}
			},
		), container,
	)

	private fun temporaryDirectory(parent: File): File = File.createTempFile("details-live-", ".dir", parent).apply {
		check(delete() && mkdir())
	}

	private fun cbz(parent: File, chapter: Int): File = File(parent, "Chapter $chapter.cbz").apply {
		ZipOutputStream(outputStream()).use { zip ->
			zip.putNextEntry(ZipEntry("1.jpg"))
			zip.write(byteArrayOf(1, 2, 3))
			zip.closeEntry()
		}
	}

	private suspend fun emit(event: LocalManga?) = withTimeout(5_000L) {
		events.subscriptionCount.first { it > 0 }
		events.emit(event)
	}

	private suspend fun awaitLocal(vm: TestViewModel): MangaDetails = withTimeout(5_000L) {
		requireNotNull(vm.mangaDetails.first { it?.local != null })
	}

	private suspend fun awaitChapters(vm: TestViewModel, predicate: (List<ChapterListItem>) -> Boolean) =
		withTimeout(5_000L) { vm.chapters.first { it.size == 2 && predicate(it) } }

	private fun List<ChapterListItem>.downloadedIds(): Set<Long> = filter { it.isDownloaded }.mapTo(HashSet()) { it.chapter.id }

	private fun viewModel(initial: MangaDetails, space: FavouriteSpace = FavouriteSpace.NORMAL): TestViewModel =
		TestViewModel(space).also {
			viewModels.put("details-${space.name}", it)
			it.mangaDetails.value = initial
		}

	private inner class TestViewModel(space: FavouriteSpace) : ChaptersPagesViewModel(
		settings, interactor, bookmarksRepository, historyRepository, scheduler, destinations, space,
		deleteLocal, events, mangaDataRepository, repositories, chapterPersonalRepository,
		chapterProgressRepository, localContentReader,
		ratingRouteSpace = space,
	) {
		val reloads = AtomicInteger()
		override fun reload() { reloads.incrementAndGet() }
	}
}
