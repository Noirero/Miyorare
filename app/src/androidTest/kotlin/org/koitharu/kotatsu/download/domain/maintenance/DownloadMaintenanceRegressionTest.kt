package org.koitharu.kotatsu.download.domain.maintenance

import android.content.SharedPreferences
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.backup.local.data.LocalBackupRepository
import org.koitharu.kotatsu.backup.local.domain.BackupSection
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.ui.list.DownloadSizeResolver
import org.koitharu.kotatsu.download.ui.list.observeDownloadChapterInvalidations
import org.koitharu.kotatsu.download.ui.list.DownloadItemModel
import org.koitharu.kotatsu.download.ui.list.DownloadRemovalFeedback
import org.koitharu.kotatsu.download.ui.list.DownloadsViewModel
import org.koitharu.kotatsu.download.ui.worker.DownloadPerformanceSettings
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.download.ui.worker.persistDownloadOwner
import org.koitharu.kotatsu.download.ui.worker.EXHENTAI_COMMITTED_PATH
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.ui.mapChapters
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.ExhentaiPresenceDiscovery
import org.koitharu.kotatsu.favourites.domain.DownloadScanMode
import org.koitharu.kotatsu.favourites.domain.RefreshCategoryTitles
import org.koitharu.kotatsu.favourites.domain.RefreshCounts
import org.koitharu.kotatsu.favourites.domain.RefreshMode
import org.koitharu.kotatsu.favourites.domain.FavouriteDownloadOwnershipIndex
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.domain.NormalTransferDestination
import org.koitharu.kotatsu.favourites.domain.PrivateTransferDestination
import org.koitharu.kotatsu.favourites.domain.TransferFavouritesToPrivateUseCase
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.local.data.LegacyChapterDownloadCompat
import org.koitharu.kotatsu.local.data.LocalDownloadScanner
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.findSavedMangaInRoot
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.local.domain.DownloadedMangaResolver
import org.koitharu.kotatsu.local.library.OnDeviceReaderPageLoaderTestEntryPoint
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import org.koitharu.kotatsu.core.prefs.DownloadFormat
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.domain.DeleteLocalMangaUseCase
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class DownloadMaintenanceRegressionTest {
	@get:Rule val hilt = HiltAndroidRule(this)
	@Inject lateinit var schedulerProvider: Provider<DownloadWorker.Scheduler>
	@Inject lateinit var mangaRepositories: MangaRepository.Factory
	@Inject lateinit var sizeResolver: DownloadSizeResolver
	@Inject lateinit var performanceSettings: DownloadPerformanceSettings
	@Inject lateinit var maintenance: DownloadMaintenanceUseCase
	@Inject lateinit var recovery: org.koitharu.kotatsu.local.data.NormalFolderRecovery
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var backup: LocalBackupRepository
	@Inject lateinit var exhentaiPresenceDiscovery: ExhentaiPresenceDiscovery
	@Inject lateinit var destinationStore: DownloadDestinationStore
	@Inject lateinit var db: MangaDatabase
	@Inject lateinit var data: MangaDataRepository
	@Inject lateinit var index: LocalMangaIndex
	@Inject lateinit var local: LocalMangaRepository
	@Inject lateinit var resolver: DownloadedMangaResolver
	@Inject lateinit var deleteLocal: DeleteLocalMangaUseCase
	@Inject lateinit var favourites: FavouritesRepository
	@Inject internal lateinit var categoryRefresh: RefreshCategoryTitles
	@Inject lateinit var transfer: TransferFavouritesToPrivateUseCase
	@Inject lateinit var sessionProvider: Provider<PrivateFavouritesSession>
	@Inject lateinit var ownershipIndex: FavouriteDownloadOwnershipIndex
	@Inject lateinit var classifier: org.koitharu.kotatsu.favourites.domain.DownloadedContentClassifier
	@Inject @org.koitharu.kotatsu.local.data.LocalStorageChanges lateinit var events: kotlinx.coroutines.flow.MutableSharedFlow<LocalManga?>
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
	private lateinit var root: File
	private lateinit var prefs: SharedPreferences
	private lateinit var savedPrefs: Map<String, *>
	private val ids = HashSet<Long>()

	@Before fun setUp() = runBlocking {
		// Shard runs may start with this class: the Hilt graph needs WorkManager,
		// which HiltTestApplication does not initialize.
		if (!WorkManager.isInitialized()) {
			WorkManager.initialize(context, Configuration.Builder().build())
		}
		hilt.inject()
		db.clearAllTables()
		root = File(context.cacheDir, "download-maintenance-${System.nanoTime()}").canonicalFile.apply { check(mkdirs()) }
		prefs = PreferenceManager.getDefaultSharedPreferences(context)
		savedPrefs = prefs.all.toMap()
		prefs.edit(commit = true) {
			putString(AppSettings.KEY_LOCAL_STORAGE, root.path)
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, File(root, "private").path)
			remove("normal_download_legacy_roots")
			remove("private_download_legacy_roots")
		}
		File(root, "private").mkdirs()
		Unit
	}

	@After fun tearDown() = runBlocking {
		if (!::savedPrefs.isInitialized) {
			if (::root.isInitialized) root.deleteRecursively()
			return@runBlocking
		}
		for (id in ids) index.delete(id)
		prefs.edit(commit = true) {
			clear()
			for ((key, value) in savedPrefs) when (value) {
				is String -> putString(key, value)
				is Int -> putInt(key, value)
				is Long -> putLong(key, value)
				is Boolean -> putBoolean(key, value)
				is Float -> putFloat(key, value)
				is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
			}
		}
		root.deleteRecursively()
		assertEquals(savedPrefs, prefs.all)
		Unit
	}

	@Test fun bulkListOnlyKeepsFilesOwnershipAndActiveWork() = runBlocking {
		verifyBulkRemoval(deleteFiles = false)
	}

	@Test fun bulkWithFilesRemovesOnlyTheSelectedReceiptOnASharedRoot() = runBlocking {
		verifyBulkRemoval(deleteFiles = true)
	}

	@Test fun bulkWithFilesKeepsAmbiguousDuplicateExhentaiJobs() = runBlocking {
		verifyBulkRemoval(deleteFiles = true, withDuplicate = true)
	}

	@Test fun bulkWithFilesKeepsFirstGroupCommittedWhenSecondCannotBeDeleted() = runBlocking {
		if (!WorkManager.isInitialized()) {
			WorkManager.initialize(context, Configuration.Builder().build())
		}
		val scheduler = schedulerProvider.get()
		val wm = WorkManager.getInstance(context)
		val owner = db.getFavouriteDownloadIndexDao()
		val vm = DownloadsViewModel(SavedStateHandle(), scheduler, data, mangaRepositories,
			events, local, deleteLocal, favourites, sizeResolver, performanceSettings)
		val fixtures = (812401L..812403L).associate { gid ->
			val manga = galleryFixture(gid)
			val destination = folder("removal-$gid")
			val request = newRemovalWork(manga, FavouriteSpace.NORMAL, destination)
			gid to Triple(manga, destination, request)
		}
		val workIds = fixtures.values.mapTo(HashSet()) { it.third.id }
		try {
			val files = fixtures.mapValues { (_, fixture) ->
				val (manga, destination, request) = fixture
				data.storeManga(manga, replaceExisting = true, detailsFetched = true)
				val file = writeGalleryFixture(manga, false, byteArrayOf(41, 42),
					receipt = ExhentaiChapterOwnership.Receipt(FavouriteSpace.NORMAL, request.id),
					destination = destination)
				owner.upsert(FavouriteDownloadIndexEntity(manga.id, FavouriteSpace.NORMAL.dbValue, file.canonicalPath))
				val work = OneTimeWorkRequest.Builder(RemovalHistoryFixtureWorker::class.java)
					.setId(request.id)
					.addTag("download")
					.setInputData(Data.Builder().putAll(request.input)
						.putString(EXHENTAI_COMMITTED_PATH, file.canonicalPath).build())
					.build()
				wm.enqueue(work).await()
				file
			}
			val before = files.mapValues { (_, file) -> file.readBytes() }
			withTimeout(30_000) {
				val rows = vm.items.first { items ->
					items.filterIsInstance<DownloadItemModel>().count {
						it.selectionId in fixtures.keys && it.workState == WorkInfo.State.SUCCEEDED
					} == 3
				}.filterIsInstance<DownloadItemModel>().filter { it.selectionId in fixtures.keys }
				// All three are terminal and in one date bucket. Select the second in
				// the same display order that supplies the batch, not enqueue order.
				val (first, second, third) = rows.map { it.selectionId }
				val blockedDir = checkNotNull(files.getValue(second).parentFile)
				assertTrue(blockedDir.setWritable(false, false))
				try {
					assertFalse("Fixture must deny unlink in the second folder", blockedDir.canWrite())
					val feedback = awaitRemovalFeedback(vm, fixtures.keys, deleteFiles = true)
					assertEquals(DownloadRemovalFeedback(1, 0, 0, true, failed = 1, notAttempted = 1), feedback)
				} finally {
					check(blockedDir.setWritable(true, true))
				}
				val history = scheduler.observeWorks().first()
					.filter { it.id in workIds }.associateBy { it.id }
				assertFalse(files.getValue(first).exists())
				assertNull(owner.findEntry(FavouriteSpace.NORMAL.dbValue, first))
				assertFalse(history.containsKey(fixtures.getValue(first).third.id))
				for (kept in listOf(second, third)) {
					val file = files.getValue(kept)
					assertArrayEquals(before.getValue(kept), file.readBytes())
					assertEquals(file.canonicalPath, owner.findEntry(FavouriteSpace.NORMAL.dbValue, kept)?.path)
					assertEquals(WorkInfo.State.SUCCEEDED, history[fixtures.getValue(kept).third.id]?.state)
				}
			}
		} finally {
			vm.viewModelScope.cancel()
			scheduler.delete(workIds)
		}
	}

	private suspend fun awaitRemovalFeedback(
		vm: DownloadsViewModel,
		selectedIds: Set<Long>,
		deleteFiles: Boolean,
	): DownloadRemovalFeedback = kotlinx.coroutines.coroutineScope {
		val observed = CompletableDeferred<DownloadRemovalFeedback>()
		val collector = launch(start = CoroutineStart.UNDISPATCHED) {
			checkNotNull(vm.onRemovalDone.first { it != null }).consume { observed.complete(it) }
		}
		try {
			vm.remove(selectedIds, deleteFiles = deleteFiles)
			observed.await()
		} finally {
			collector.cancel()
		}
	}

	private suspend fun verifyBulkRemoval(deleteFiles: Boolean, withDuplicate: Boolean = false) {
		// Only the bulk-removal fixture needs real WorkManager under HiltTestApplication.
		if (!WorkManager.isInitialized()) {
			WorkManager.initialize(context, Configuration.Builder().build())
		}
		val scheduler = schedulerProvider.get()
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, root.path) }
		val manga = galleryFixture(812391)
		val activeManga = galleryFixture(812392)
		data.storeManga(manga, replaceExisting = true, detailsFetched = true)
		data.storeManga(activeManga, replaceExisting = true, detailsFetched = true)
		val normal = newRemovalWork(manga, FavouriteSpace.NORMAL)
		val privateCopy = newRemovalWork(manga, FavouriteSpace.PRIVATE)
		val active = newRemovalWork(activeManga, FavouriteSpace.NORMAL)
		val duplicateManga = galleryFixture(812393)
		val duplicate = if (withDuplicate) List(2) {
			newRemovalWork(duplicateManga, FavouriteSpace.NORMAL)
		} else emptyList()
		if (withDuplicate) data.storeManga(duplicateManga, replaceExisting = true, detailsFetched = true)
		val duplicateIds = duplicate.mapTo(HashSet()) { it.id }
		val ids = setOf(normal.id, privateCopy.id, active.id) + duplicateIds
		val owner = db.getFavouriteDownloadIndexDao()
		val vm = DownloadsViewModel(SavedStateHandle(), scheduler, data, mangaRepositories,
			events, local, deleteLocal, favourites, sizeResolver, performanceSettings)
		try {
			val selected = writeGalleryFixture(manga, false, byteArrayOf(11, 12),
				receipt = ExhentaiChapterOwnership.Receipt(FavouriteSpace.NORMAL, normal.id))
			val retained = writeGalleryFixture(manga, true, byteArrayOf(21, 22),
				receipt = ExhentaiChapterOwnership.Receipt(FavouriteSpace.PRIVATE, privateCopy.id))
			assertNotEquals(selected.canonicalPath, retained.canonicalPath)
			val selectedBefore = selected.readBytes()
			val retainedBefore = retained.readBytes()
			owner.upsert(FavouriteDownloadIndexEntity(manga.id, FavouriteSpace.NORMAL.dbValue, selected.canonicalPath))
			owner.upsert(FavouriteDownloadIndexEntity(manga.id, FavouriteSpace.PRIVATE.dbValue, retained.canonicalPath))
			val duplicateFile = duplicate.firstOrNull()?.let { request ->
				writeGalleryFixture(duplicateManga, false, byteArrayOf(31, 32),
					receipt = ExhentaiChapterOwnership.Receipt(FavouriteSpace.NORMAL, request.id))
					.also {
						owner.upsert(FavouriteDownloadIndexEntity(duplicateManga.id, FavouriteSpace.NORMAL.dbValue, it.canonicalPath))
					}
			}
			val duplicateBefore = duplicateFile?.readBytes()
			val wm = WorkManager.getInstance(context)
			for ((request, file) in listOf(normal to selected, privateCopy to retained, active to null) +
				duplicate.map { it to duplicateFile }) {
				// The synthetic worker returns the persisted input plus the real committed path.
				// It performs no download and has no network or filesystem side effects.
				val work = OneTimeWorkRequest.Builder(RemovalHistoryFixtureWorker::class.java)
					.setId(request.id)
					.addTag("download") // Same queue tag used by Scheduler.observeWorks().
					.setInputData(Data.Builder().putAll(request.input)
						.putString(EXHENTAI_COMMITTED_PATH, file?.canonicalPath).build())
					.apply { if (file == null) setInitialDelay(1, TimeUnit.DAYS) }
					.build()
				wm.enqueue(work).await()
			}
			fun List<WorkInfo>.state(id: UUID) = firstOrNull { it.id == id }?.state
			withTimeout(30_000) {
				scheduler.observeWorks().first {
					it.state(normal.id) == WorkInfo.State.SUCCEEDED &&
						it.state(privateCopy.id) == WorkInfo.State.SUCCEEDED &&
						it.state(active.id) == WorkInfo.State.ENQUEUED &&
						duplicateIds.all { id -> it.state(id) == WorkInfo.State.SUCCEEDED }
				}
				vm.items.first { items ->
					val rows = items.filterIsInstance<DownloadItemModel>()
					rows.any { it.workIds == setOf(normal.id) && it.workState == WorkInfo.State.SUCCEEDED } &&
						rows.any { it.workIds == setOf(active.id) && !it.workState.isFinished } &&
						(!withDuplicate || rows.any { it.workIds == duplicateIds && it.workState.isFinished })
				}
				val selectedIds = setOf(manga.id, activeManga.id) +
					(if (withDuplicate) setOf(duplicateManga.id) else emptySet())
				val feedback = awaitRemovalFeedback(vm, selectedIds, deleteFiles)
				assertEquals(1, feedback.removed)
				assertEquals(1, feedback.active)
				assertEquals(if (withDuplicate) 1 else 0, feedback.ambiguous)
				val after = scheduler.observeWorks().first { it.state(normal.id) == null }
				assertEquals(setOf(privateCopy.id, active.id) + duplicateIds, after.map { it.id }.toSet().intersect(ids))
				assertEquals(WorkInfo.State.SUCCEEDED, after.state(privateCopy.id))
				assertEquals(WorkInfo.State.ENQUEUED, after.state(active.id))
			}
			if (deleteFiles) {
				assertFalse(selected.exists())
				assertNull(owner.findEntry(FavouriteSpace.NORMAL.dbValue, manga.id))
			} else {
				assertArrayEquals(selectedBefore, selected.readBytes())
				assertEquals(selected.canonicalPath, owner.findEntry(FavouriteSpace.NORMAL.dbValue, manga.id)?.path)
			}
			if (duplicateFile != null) {
				assertArrayEquals(checkNotNull(duplicateBefore), duplicateFile.readBytes())
				assertEquals(duplicateFile.canonicalPath, owner.findEntry(FavouriteSpace.NORMAL.dbValue, duplicateManga.id)?.path)
			}
			assertArrayEquals(retainedBefore, retained.readBytes())
			assertEquals(retained.canonicalPath, owner.findEntry(FavouriteSpace.PRIVATE.dbValue, manga.id)?.path)
			val opened = local.findExhentaiAtPath(manga, retained, withDetails = true,
				space = FavouriteSpace.PRIVATE, request = privateCopy.id)
			assertEquals(retained.canonicalFile, opened?.local?.file?.canonicalFile)
			assertTrue(opened?.local?.manga?.chapters.orEmpty().any { it.id == manga.chapters.orEmpty().single().id })
		} finally {
			vm.viewModelScope.cancel()
			scheduler.delete(ids)
		}
	}

	private fun newRemovalWork(manga: Manga, space: FavouriteSpace, destination: File = root): RemovalWork =
		RemovalWork(UUID.randomUUID(), DownloadTask(
			mangaId = manga.id, isPaused = false, isSilent = true,
			chaptersIds = manga.chapters.orEmpty().map { it.id }.toLongArray(),
			destination = destination, format = DownloadFormat.MULTIPLE_CBZ,
			allowMeteredNetwork = true, favouriteSpace = space,
		).toData())

	private data class RemovalWork(val id: UUID, val input: Data)

	@Test fun globalDeletionRefreshesChapterStatusOnTheSameCollector() = runBlocking {
		val manga = galleryFixture(812381)
		val file = writeGalleryFixture(manga, false, byteArrayOf(81, 82))
		val chapterId = manga.chapters.orEmpty().single().id
		val initial = CompletableDeferred<Boolean>()
		val observed = async {
			val flags = ArrayList<Boolean>()
			observeDownloadChapterInvalidations(events, manga.id, listOf(root)).take(2).collect {
				val downloaded = local.findSavedMangaInRoot(manga, root)?.manga?.chapters.orEmpty()
					.any { it.id == chapterId }
				flags += downloaded
				initial.complete(downloaded)
			}
			flags
		}
		try {
			kotlinx.coroutines.withTimeout(10_000) {
				assertTrue(initial.await())
				assertTrue(local.deleteExhentaiDestinationCopy(LocalManga(manga, file)))
				assertEquals(listOf(true, false), observed.await())
			}
		} finally {
			observed.cancel()
		}
	}

	@Test fun sizeResolverDoesNotCrossSpacesInASharedRoot() = runBlocking {
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, root.path) }
		val manga = remote()
		data.storeManga(manga, replaceExisting = true, detailsFetched = true)
		val normalFile = chapterFile(folder("downloads/normal-copy"), "Chapter.cbz")
		val privateFile = chapterFile(folder("downloads/private-copy"), "Chapter.cbz")
		val dao = db.getFavouriteDownloadIndexDao()
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		val sizeResolver = DownloadSizeResolver(db, local, destinationStore)
		val request = UUID.randomUUID()
		val normalTask = sizeTask(manga, normal)
		val privateTask = sizeTask(manga, privateSpace)
		dao.upsert(FavouriteDownloadIndexEntity(manga.id, normal.dbValue, normalFile.canonicalPath))
		assertNull(sizeResolver.findSizeArtifact(request, manga, privateTask, null, privateSpace))
		dao.upsert(FavouriteDownloadIndexEntity(manga.id, privateSpace.dbValue, privateFile.canonicalPath))
		assertEquals(normalFile.canonicalFile, sizeResolver.findSizeArtifact(request, manga, normalTask, null, normal))
		assertEquals(privateFile.canonicalFile, sizeResolver.findSizeArtifact(request, manga, privateTask, null, privateSpace))
		assertNull(sizeResolver.findSizeArtifact(request, manga, normalTask, null, privateSpace))
		dao.upsert(FavouriteDownloadIndexEntity(manga.id, privateSpace.dbValue, normalFile.canonicalPath))
		assertNull(sizeResolver.findSizeArtifact(request, manga, normalTask, null, normal))
		assertNull(sizeResolver.findSizeArtifact(request, manga, privateTask, null, privateSpace))
	}

	@Test fun sizeResolverRejectsAnotherReceiptForTheSameGallery() = runBlocking {
		val galleryId = 812380L
		val manga = offlineExhentaiGallery(galleryId)
		data.storeManga(manga, replaceExisting = true, detailsFetched = true)
		val space = FavouriteSpace.NORMAL
		val requestA = UUID.randomUUID()
		val requestB = UUID.randomUUID()
		val fileA = writeGalleryFixture(manga, false, byteArrayOf(1), receipt = ExhentaiChapterOwnership.Receipt(space, requestA))
		val receiptB = ExhentaiChapterOwnership.Receipt(space, requestB)
		val fileB = writeGalleryFixture(manga, true, byteArrayOf(2, 3), receipt = receiptB)
		assertNotEquals(fileA.canonicalFile, fileB.canonicalFile)
		assertEquals(receiptB, (ExhentaiChapterOwnership.inspect(fileB) as? ExhentaiChapterOwnership.Evidence.Owned)?.receipt)
		// The space index can point to the newer copy; the older job still owns its exact receipt.
		db.getFavouriteDownloadIndexDao().upsert(
			FavouriteDownloadIndexEntity(manga.id, space.dbValue, fileB.canonicalPath),
		)
		val sizeResolver = DownloadSizeResolver(db, local, destinationStore)
		val task = sizeTask(manga, space, separateCopy = true)
		assertEquals(fileA.canonicalFile, sizeResolver.findSizeArtifact(requestA, manga, task, fileA.path, space))
		assertEquals(fileB.canonicalFile, sizeResolver.findSizeArtifact(requestB, manga, task, fileB.path, space))
		assertNull(sizeResolver.findSizeArtifact(requestA, manga, task, fileB.path, space))
		assertNull(sizeResolver.findSizeArtifact(requestA, manga, task, null, space))
		assertTrue(fileA.delete())
		assertNull(sizeResolver.findSizeArtifact(requestA, manga, task, fileA.path, space))
	}

	private fun sizeTask(manga: Manga, space: FavouriteSpace, separateCopy: Boolean = false) = DownloadTask(
		mangaId = manga.id, isPaused = false, isSilent = false, chaptersIds = null,
		destination = root, format = null, allowMeteredNetwork = true, favouriteSpace = space,
		downloadSeparateCopy = separateCopy,
	)

	@Test fun currentSourceLayoutRemainsSidecarFreeAndSecondRunDoesNotMutate() = runBlocking {
		val remote = remote()
		val folder = folder("downloads/Source (EN)/Maintenance")
		val cbz = chapterFile(folder, "Chapter 1.cbz")
		register(remote, folder)
		val before = cbz.readBytes()
		maintenance.run()
		assertFalse(File(folder, "index.json").exists())
		assertArrayEquals(before, cbz.readBytes())
		assertEquals(folder.canonicalPath, db.getFavouriteDownloadIndexDao().findEntry(0, remote.id)?.path)
		maintenance.run()
		assertEquals(DownloadMaintenanceStatus.HEALTHY, result(folder).status)
		assertFalse(File(folder, "index.json").exists())
		assertArrayEquals(before, cbz.readBytes())
		assertEquals(remote.source.name, data.findMangaById(remote.id, true)?.source?.name)
	}

	@Test fun canonicalDiscoveryCoversCurrentAndHistoricalContainersAndReportsMissingRoots() {
		val paths = listOf("downloads/Source (EN)/Current", "downloads/00.Novel/Source (EN)/Novel", "Source/Legacy", "Source (en)/Previous", "Direct")
		val folders = paths.map { folder(it).also { f -> chapterFile(f, "Chapter 1.cbz") } }
		val unavailable = ArrayList<File>()
		val missing = File(root, "missing")
		val scanned = LocalDownloadScanner.scan(listOf(root, missing), unavailable::add)
		assertTrue(scanned.map { it.canonicalPath }.containsAll(folders.map { it.canonicalPath }))
		assertEquals(listOf(missing), unavailable)
	}

	@Test fun interruptedRootKeepsIndexedBookAndRescanFindsNewBooks() = runBlocking {
		val source = folder("downloads/Legacy")
		val book = folder("downloads/Legacy/Book")
		val chapter = File(book, "Chapter 1.cbz").also(::writeOfflinePage)
		val before = chapter.readBytes()
		val dao = db.getLocalMangaIndexDao()
		val remote = remote()
		val metadata = MangaIndex(null).apply { setMangaInfo(remote) }.toString()
		File(book, "index.json").writeText(metadata)
		val id = remote.id
		index.update()
		assertEquals(book.path, dao.findPath(id))

		val duplicate = folder("private/downloads/Copy")
		File(duplicate, "index.json").writeText(metadata)
		writeOfflinePage(File(duplicate, "Chapter 1.cbz"))
		assertEquals(id, LocalMangaParser(duplicate).getManga(false).manga.id)
		val added = folder("downloads/Legacy/Added")
		writeOfflinePage(File(added, "Chapter 1.cbz"))
		val addedId = LocalMangaParser(added).getManga(false).manga.id
		ids += addedId
		try {
			assertTrue(source.setReadable(false, false))
			assertFalse(source.canRead())
			index.update()
			assertEquals(book.path, dao.findPath(id))
			assertNull(dao.findPath(addedId))
		} finally {
			assertTrue(source.setReadable(true, false))
		}
		assertTrue(duplicate.renameTo(File(duplicate.parentFile, ".offline")))
		index.update()
		assertEquals(book.path, dao.findPath(id))
		assertEquals(added.path, dao.findPath(addedId))
		assertArrayEquals(before, chapter.readBytes())
	}

	@Test fun mandatoryPartialMatchCannotInstallAnIndexHidingPhysicalChapters() = runBlocking {
		val remote = remote()
		val folder = folder("Direct")
		chapterFile(folder, "Chapter 1.cbz")
		val unmatched = chapterFile(folder, "Unrecognized.cbz")
		val old = MangaIndex(null).apply { setMangaInfo(remote); addChapter(IndexedValue(0, remote.chapters!!.single()), "Chapter 1.cbz") }
		val indexFile = File(folder, "index.json").apply { writeText(old.toString()) }
		val before = indexFile.readBytes()
		val physical = LocalMangaParser(folder, true).getManga(true)
		val linked = LegacyChapterDownloadCompat.linkToRemote(remote, physical)
		val plan = DownloadIndexRepair.plan(folder, indexFile.readText(), remote, physical, linked)
		assertFalse(plan.complete)
		assertNull(plan.content)
		maintenance.run()
		assertArrayEquals(before, indexFile.readBytes())
		assertTrue(unmatched.isFile)
		assertEquals(DownloadMaintenanceStatus.UNRESOLVED, result(folder).status)
	}

	@Test fun staleIndexRetainsOfflineOnlyChapterAndCoverWhileDroppingMissingMapping() = runBlocking {
		val remote = remote()
		val offline = remote.chapters!!.single().copy(id = 107, title = "Removed chapter")
		val missing = offline.copy(id = 108)
		val folder = folder("Legacy")
		chapterFile(folder, "Chapter 1.cbz")
		chapterFile(folder, "Removed chapter.cbz")
		File(folder, "cover.jpg").writeBytes(byteArrayOf(1, 2, 3))
		val old = MangaIndex(null).apply {
			setMangaInfo(remote)
			addChapter(IndexedValue(0, remote.chapters!!.single()), "Chapter 1.cbz")
			addChapter(IndexedValue(1, offline), "Removed chapter.cbz")
			addChapter(IndexedValue(2, missing), "Missing.cbz")
			setCoverEntry("cover.jpg")
		}
		val indexFile = File(folder, "index.json").apply { writeText(old.toString()) }
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		maintenance.run()
		val repaired = MangaIndex(indexFile.readText())
		assertEquals(setOf(101L, 107L), repaired.getMangaInfo()!!.chapters!!.map { it.id }.toSet())
		assertEquals("cover.jpg", repaired.getCoverEntry())
		val first = indexFile.readBytes()
		maintenance.run()
		assertArrayEquals(first, indexFile.readBytes())
	}

	@Test fun corruptIndexRequiresCompleteIndependentEvidence() = runBlocking {
		val remote = remote()
		val folder = folder("downloads/Maintenance")
		chapterFile(folder, "Chapter 1.cbz")
		register(remote, folder)
		val indexFile = File(folder, "index.json").apply { writeText("{broken") }
		maintenance.run()
		assertEquals(remote.id, MangaIndex(indexFile.readText()).getMangaInfo()?.id)
		assertEquals(1, LocalMangaParser(folder).getManga(true).manga.chapters?.size)
	}

	@Test fun corruptPartialIndexRemainsByteIdentical() = runBlocking {
		val folder = folder("Unresolved")
		chapterFile(folder, "unknown.cbz")
		val indexFile = File(folder, "index.json").apply { writeText("{broken") }
		maintenance.run()
		assertEquals("{broken", indexFile.readText())
		assertEquals(DownloadMaintenanceReason.CORRUPT_INDEX, result(folder).reason)
	}

	@Test fun offlineProviderWithPersistedMetadataNeedsNoNetworkAndRetainsRemovedArtifact() = runBlocking {
		val remote = remote()
		val folder = folder("downloads/Maintenance")
		chapterFile(folder, "Chapter 1.cbz")
		chapterFile(folder, "Removed chapter.cbz")
		register(remote, folder)
		maintenance.run()
		assertFalse(File(folder, "index.json").exists())
		assertEquals(2, LocalMangaParser(folder).getManga(true).manga.chapters?.size)
		assertEquals(2, local.findSavedMangaAtPath(remote, folder, rememberIdentity = false)?.manga?.chapters?.size)
	}

	@Test fun ambiguousBranchBasenameDoesNotSelectFirstRemoteChapter() = runBlocking {
		val one = remote().chapters!!.single().copy(branch = "A")
		val two = one.copy(id = 102, branch = "B")
		val remote = remote().copy(chapters = listOf(one, two))
		val folder = folder("Branches")
		chapterFile(folder, "Chapter 1.cbz")
		val physical = LocalMangaParser(folder).getManga(true)
		val linked = LegacyChapterDownloadCompat.linkToRemote(remote, physical)
		assertFalse(linked.manga.chapters!!.any { it.id == one.id || it.id == two.id })
	}

	@Test fun legacyHashedAndScanlatorNamesUseTheSharedMatcher() = runBlocking {
		val remote = remote().let { it.copy(chapters = listOf(it.chapters!!.single().copy(scanlator = "Group"))) }
		val chapter = remote.chapters!!.single()
		val hash = MessageDigest.getInstance("MD5").digest(chapter.url.toByteArray()).take(3).joinToString("") { "%02x".format(it.toInt() and 255) }
		for ((i, name) in listOf("Group_Chapter 1_$hash.cbz", "Group_Chapter 1 ($hash).cbz", "Chapter 1.cbz", "Group _ Chapter 1.cbz").withIndex()) {
			val folder = folder("Naming$i")
			chapterFile(folder, name)
			val linked = LegacyChapterDownloadCompat.linkToRemote(remote, LocalMangaParser(folder).getManga(true))
			assertEquals(chapter.id, linked.manga.chapters!!.single().id)
		}
	}

	@Test fun unavailablePrivateStorageKeepsItsOwnershipRow() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val missing = File(root, "disconnected")
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, missing.path) }
		val oldPath = File(missing, "downloads/Maintenance").path
		db.getFavouriteDownloadIndexDao().upsert(FavouriteDownloadIndexEntity(remote.id, 1, oldPath))
		maintenance.run()
		assertEquals(oldPath, db.getFavouriteDownloadIndexDao().findEntry(1, remote.id)?.path)
		assertEquals(DownloadMaintenanceStatus.UNAVAILABLE_STORAGE, result(missing).status)
	}

	@Test fun sharedRootWithoutOwnershipDoesNotCreateNormalOrPrivateRows() = runBlocking {
		val remote = remote()
		prefs.edit(commit = true) { remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT) }
		val folder = folder("downloads/Maintenance")
		chapterFile(folder, "Chapter 1.cbz")
		register(remote, folder)
		maintenance.run()
		assertTrue(db.getFavouriteDownloadIndexDao().findEntries(listOf(remote.id)).isEmpty())
		assertEquals(DownloadMaintenanceReason.OWNERSHIP_UNKNOWN, result(folder).reason)
	}

	@Test fun restoreInSameDedicatedFolderRechecksOfflineChaptersAndFinishesScan() = runBlocking {
		checkRestoredDownload(null)
	}

	@Test fun restoreWithForeignAppHistoryStillOpensTheActiveDownloadOffline() = runBlocking {
		val old = File(root, "Android/data/other.app/files/manga")
		prefs.edit(commit = true) { putStringSet("normal_download_legacy_roots", setOf(old.path)) }
		checkRestoredDownload(old)
	}

	private suspend fun checkRestoredDownload(old: File?) {
		val remote = remote()
		val copy = folder("downloads/Maintenance")
		val staging = old?.let {
			File(copy, "incomplete.cbz.tmp").apply {
				writeText("preserve")
				check(setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)))
			}
		}
		val chapter = File(copy, "Chapter 1.cbz")
		writeOfflinePage(chapter)
		val before = chapter.readBytes()
		File(copy, "index.json").writeText(MangaIndex(null).apply {
			setMangaInfo(remote)
			addChapter(IndexedValue(0, remote.chapters!!.single()), chapter.name)
		}.toString())
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val category = favourites.createCategory(
			"Restore", org.koitharu.kotatsu.list.domain.ListSortOrder.NEWEST, false, false, true, FavouriteSpace.NORMAL,
		)
		favourites.updateCategoryMemberships(listOf(remote), mapOf(category.id to true), FavouriteSpace.NORMAL)
		val owners = db.getFavouriteDownloadIndexDao()
		owners.upsert(FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.NORMAL.dbValue, copy.path))
		val sections = buildSet {
			add(BackupSection.CATEGORIES)
			add(BackupSection.FAVOURITES)
			if (old != null) add(BackupSection.SETTINGS)
		}
		val bytes = ByteArrayOutputStream()
		ZipOutputStream(bytes).use { backup.createBackup(it, null, sections) }
		db.clearAllTables()
		if (old != null) prefs.edit(commit = true) {
			remove("normal_download_legacy_roots")
			remove(AppSettings.KEY_LOCAL_STORAGE)
		}
		val restored = ZipInputStream(bytes.toByteArray().inputStream()).use { backup.restoreBackup(it, sections, null) }
		assertTrue(restored.failures.toString(), restored.isAllSuccess)
		assertEquals(copy.path, owners.findEntry(FavouriteSpace.NORMAL.dbValue, remote.id)?.path)
		if (old != null) {
			assertEquals(root, destinationStore.effectiveRoot(FavouriteSpace.NORMAL))
			assertTrue(old in destinationStore.readableRoots(FavouriteSpace.NORMAL))
			assertEquals(DownloadMaintenanceReason.STORAGE_UNAVAILABLE, result(old).reason)
			assertEquals(DownloadMaintenanceReason.VERIFIED, result(copy).reason)
		}
		maintenance.run()
		val state = maintenance.state.value
		assertFalse(state.running)
		assertTrue(state.scanned > 0 && state.scanned == state.total)
		assertEquals(DownloadMaintenanceReason.VERIFIED, result(copy).reason)
		val saved = requireNotNull(resolver.findSavedManga(remote, FavouriteSpace.NORMAL))
		assertEquals(101L, saved.manga.chapters!!.single().id)
		assertNull(resolver.findSavedManga(remote, FavouriteSpace.PRIVATE))
		if (old != null) {
			assertFalse(old.exists())
			assertEquals("preserve", requireNotNull(staging).readText())
			assertEquals(DownloadMaintenanceReason.STORAGE_UNAVAILABLE, result(old).reason)
			assertFalse(state.result!!.items.any { it.reason == DownloadMaintenanceReason.CANCELLED })
			val details = MangaDetails(remote).copy(localManga = saved)
			val row = details.mapChapters(-1L, 0, null, emptyList(), false, false).single { it.chapter.id == 101L }
			assertTrue(row.isDownloaded)
			assertEquals(LocalMangaSource, row.chapter.source)
			assertOfflinePage(row.chapter)
		}
		assertArrayEquals(before, chapter.readBytes())
	}

	private fun writeOfflinePage(chapter: File) {
		ZipOutputStream(chapter.outputStream()).use { zip ->
			zip.putNextEntry(ZipEntry("1.png"))
			val image = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888)
			image.eraseColor(android.graphics.Color.GREEN)
			assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, zip))
			image.recycle()
		}
	}

	private suspend fun assertOfflinePage(chapter: MangaChapter) {
		val page = local.getPages(chapter).single()
		assertEquals(LocalMangaSource, page.source)
		ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
			lateinit var entry: OnDeviceReaderPageLoaderTestEntryPoint
			scenario.onActivity { activity ->
				entry = EntryPointAccessors.fromActivity(activity, OnDeviceReaderPageLoaderTestEntryPoint::class.java)
			}
			val loader = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { entry.pageLoader() }
			val uri = withTimeout(30_000) { loader.loadPage(page, force = true) }
			val image = requireNotNull(context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) })
			assertEquals(3, image.width)
			assertEquals(2, image.height)
			assertEquals(android.graphics.Color.GREEN, image.getPixel(0, 0))
			image.recycle()
		}
	}

	// Use the real destination preferences and isolate this install's one-shot setup state.
	private fun setupDestinations(fresh: Boolean): DownloadDestinationStore {
		val isolated = object : android.content.ContextWrapper(context) {
			override fun getNoBackupFilesDir() = folder("install")
		}
		if (fresh) DownloadDestinationStore.initializeUnusedFallback(isolated)
		return DownloadDestinationStore(isolated, settings)
	}

	@Test fun selectingNormalBeforePrivateKeepsTheOriginalSidecarFreeChapter() = runBlocking {
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		val sd = folder("card")
		val original = folder("card/downloads/Maintenance")
		val archive = File(original, "Chapter 1.cbz")
		writeOfflinePage(archive)
		val bytes = archive.readBytes()
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		prefs.edit(commit = true) { remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT) }
		val first = setupDestinations(fresh = true)
		first.setRoot(normal, sd)
		assertFalse(requireNotNull(first.physicalBoundary(normal)).allowsFile(original))
		val sections = setOf(BackupSection.SETTINGS)
		val snapshot = ByteArrayOutputStream()
		ZipOutputStream(snapshot).use { backup.createBackup(it, null, sections) }
		prefs.edit(commit = true) { remove(AppSettings.KEY_LOCAL_STORAGE) }
		ZipInputStream(snapshot.toByteArray().inputStream()).use {
			val restored = backup.restoreBackup(it, sections, null)
			assertTrue(restored.failures.toString(), restored.isAllSuccess)
		}
		// Recreate the store between selections, as on a process restart.
		val next = setupDestinations(fresh = false)
		assertEquals(sd, next.effectiveRoot(normal))
		next.setRoot(privateSpace, folder("vault"))
		assertFalse(sd in next.readableRoots(privateSpace))
		val saved = requireNotNull(resolver.findSavedManga(remote, normal, forExhentaiDetails = true))
		assertEquals(original, saved.file.canonicalFile)
		val chapter = saved.manga.chapters!!.single()
		assertEquals(archive, DownloadIndexRepair.artifact(original, chapter))
		assertOfflinePage(chapter)
		assertNull(resolver.findSavedManga(remote, privateSpace, forExhentaiDetails = true))
		val boundary = requireNotNull(next.physicalBoundary(normal))
		LocalMangaOutput.getOrCreate(sd, remote, DownloadFormat.MULTIPLE_CBZ) {
			boundary.canPrepareTarget(it, owned = false)
		}.use { assertEquals(original, it.rootFile) }
		assertFalse(File(sd, "downloads/Maintenance_1").exists())
		assertArrayEquals(bytes, archive.readBytes())
	}

	@Test fun movingPrivateRestoresDownloadLookupWithoutChangingTheStrictBoundary() {
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		for (case in listOf("upgrade", "worker", "explicit", "follow", "history", "restore", "changed")) {
			val sd = folder("$case/card")
			prefs.edit(commit = true) {
				remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT)
				putString(AppSettings.KEY_LOCAL_STORAGE, root.path)
				remove("private_download_legacy_roots")
			}
			val store = setupDestinations(fresh = case != "upgrade")
			if (case != "restore") store.setRoot(normal, sd)
			when (case) {
				"worker" -> store.invalidateUnusedFallback()
				"explicit" -> store.setRoot(privateSpace, sd)
				"follow" -> store.setRoot(privateSpace, null)
				"history" -> prefs.edit(commit = true) { putStringSet("private_download_legacy_roots", setOf(sd.path)) }
				"restore" -> prefs.edit(commit = true) { putString(AppSettings.KEY_LOCAL_STORAGE, sd.path) }
				"changed" -> prefs.edit(commit = true) { putString(AppSettings.KEY_LOCAL_STORAGE, folder("changed/other").path) }
			}
			val active = requireNotNull(store.effectiveRoot(normal))
			val book = File(active, "downloads/Maintenance").apply { check(mkdirs()) }
			store.setRoot(privateSpace, folder("$case/vault"))
			val boundary = requireNotNull(store.physicalBoundary(normal))
			assertTrue(case, active in store.readableRoots(privateSpace))
			assertFalse(case, boundary.allowsFile(book))
			assertFalse(case, boundary.canPrepareTarget(book, owned = false))
			assertTrue(case, boundary.allowsFile(book, owned = true))
			val downloads = requireNotNull(store.physicalBoundary(normal, forDownloads = true))
			assertTrue(case, downloads.allowsFile(book))
			assertTrue(case, downloads.canPrepareTarget(book, owned = false))
			assertFalse(case, requireNotNull(store.physicalBoundary(privateSpace, forDownloads = true)).allowsFile(book))
		}
	}

	@Test fun upgradeReusesOriginalDespitePrivateHistory() = runBlocking {
		checkOriginalAfterPrivateMoves(restored = false)
	}

	@Test fun restoredNormalReusesOriginalDespitePrivateHistory() = runBlocking {
		checkOriginalAfterPrivateMoves(restored = true)
	}

	private suspend fun checkOriginalAfterPrivateMoves(restored: Boolean) {
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val owners = db.getFavouriteDownloadIndexDao()
		val sd = folder("card")
		val original = folder("card/downloads/Maintenance")
		val archive = File(original, "Chapter 1.cbz")
		writeOfflinePage(archive)
		val before = archive.readBytes()
		prefs.edit(commit = true) {
			remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT)
			if (restored) putString(AppSettings.KEY_LOCAL_STORAGE, sd.path)
		}
		val store = setupDestinations(fresh = restored)
		if (!restored) store.setRoot(normal, sd)
		store.setRoot(privateSpace, folder("vault"))
		assertTrue(sd in store.readableRoots(privateSpace))
		assertNull(owners.findEntry(normal.dbValue, remote.id))
		val saved = requireNotNull(resolver.findSavedManga(remote, normal, forExhentaiDetails = true))
		assertEquals(original, saved.file.canonicalFile)
		val row = MangaDetails(remote).copy(localManga = saved).mapChapters(-1, 0, null, emptyList(), false, false).single()
		assertTrue(row.isDownloaded)
		assertOfflinePage(row.chapter)
		assertEquals(original.path, owners.findEntry(normal.dbValue, remote.id)?.path)
		assertTrue(remote.id in classifier.getDownloadedIds(normal, listOf(remote.id)))
		assertFalse(remote.id in classifier.getDownloadedIds(privateSpace, listOf(remote.id)))
		assertNull(resolver.findSavedManga(remote, privateSpace, forExhentaiDetails = true))
		val boundary = requireNotNull(store.physicalBoundary(normal, forDownloads = true))
		LocalMangaOutput.getOrCreate(sd, remote, DownloadFormat.MULTIPLE_CBZ) {
			boundary.canPrepareTarget(it, owned = false)
		}.use { assertEquals(original, it.rootFile.canonicalFile) }
		assertFalse(File(original.parentFile, "Maintenance_1").exists())
		assertArrayEquals(before, archive.readBytes())
		assertTrue(sd in store.readableRoots(privateSpace))
	}

	@Test fun newChapterGoesToOriginalAndNumberedChaptersRemainReadableAfterPublication() = runBlocking {
		val normal = FavouriteSpace.NORMAL
		val base = remote()
		val remote = base.copy(chapters = (1..3).map { n ->
			base.chapters!!.single().copy(id = 100L + n, title = "Chapter $n", number = n.toFloat(),
				url = "https://example.invalid/chapter/$n")
		})
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		prefs.edit(commit = true) { putStringSet("private_download_legacy_roots", setOf(root.path)) }
		val original = folder("downloads/Maintenance")
		val numbered = folder("downloads/Maintenance_1")
		val first = File(original, "Chapter 1.cbz").also(::writeOfflinePage)
		val second = File(numbered, "Chapter 2.cbz").also(::writeOfflinePage)
		val before = listOf(first, second).associateWith { it.readBytes() }
		val owners = db.getFavouriteDownloadIndexDao()
		owners.upsert(FavouriteDownloadIndexEntity(remote.id, normal.dbValue, numbered.path))
		val primary = local.findSavedMangaInRoot(remote, root, space = normal)
		val done = local.chapterCopies(remote, normal, listOf(root), primary)
		assertEquals(setOf(101L, 102L), done?.manga?.chapters?.map { it.id }?.toSet())
		val boundary = requireNotNull(destinationStore.physicalBoundary(normal, forDownloads = true))
		val page = File(root, "page.png")
		java.util.zip.ZipFile(first).use { zip ->
			zip.getInputStream(zip.getEntry("1.png")).use { page.writeBytes(it.readBytes()) }
		}
		LocalMangaOutput.getOrCreate(root, remote, DownloadFormat.MULTIPLE_CBZ) {
			boundary.canPrepareTarget(it, owned = it.canonicalPath == numbered.path)
		}.use { output ->
			assertEquals(original, output.rootFile.canonicalFile)
			val next = remote.chapters!!.last()
			output.addPage(IndexedValue(2, next), page, 0, MimeType("image/png"))
			assertTrue(output.flushChapter(next))
			output.finish()
			persistDownloadOwner(db, remote.id, normal, output.rootFile, strict = true, destinations = destinationStore)
		}
		assertTrue(File(original, "Chapter 3.cbz").isFile)
		assertFalse(File(numbered, "Chapter 3.cbz").exists())
		assertFalse(File(root, "downloads/Maintenance_2").exists())
		assertEquals(original.path, owners.findEntry(normal.dbValue, remote.id)?.path)
		val reopened = requireNotNull(resolver.findSavedManga(remote, normal, forExhentaiDetails = true))
		val chapters = reopened.manga.chapters.orEmpty()
		assertEquals(listOf(101L, 102L, 103L), chapters.map { it.id }.sorted())
		assertOfflinePage(chapters.single { it.id == 102L })
		assertOfflinePage(chapters.single { it.id == 103L })
		before.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
	}

	@Test fun privateDownloadRemainsOfflineOnlyInPrivateAfterNormalMoves() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val vault = folder("private")
		val book = folder("private/downloads/Maintenance")
		writeOfflinePage(File(book, "Chapter 1.cbz"))
		prefs.edit(commit = true) { putStringSet("normal_download_legacy_roots", setOf(vault.path)) }
		assertNull(resolver.findSavedManga(remote, FavouriteSpace.NORMAL, forExhentaiDetails = true))
		val saved = requireNotNull(resolver.findSavedManga(remote, FavouriteSpace.PRIVATE, forExhentaiDetails = true))
		assertEquals(book, saved.file.canonicalFile)
		assertOfflinePage(saved.manga.chapters!!.single())
		assertNull(resolver.findSavedManga(remote, FavouriteSpace.NORMAL, forExhentaiDetails = true))
		assertFalse(File(book.parentFile, "Maintenance_1").exists())
	}

	@Test fun privateFirstKeepsNormalOutsidePrivateHistoryOnUpgrade() = runBlocking {
		prefs.edit(commit = true) { remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT) }
		val store = setupDestinations(fresh = false)
		store.setRoot(FavouriteSpace.PRIVATE, folder("vault"))
		val sd = folder("card")
		store.setRoot(FavouriteSpace.NORMAL, sd)
		val original = folder("card/downloads/Maintenance")
		writeOfflinePage(File(original, "Chapter 1.cbz"))
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		assertFalse(sd in store.readableRoots(FavouriteSpace.PRIVATE))
		assertTrue(local.acceptsDownload(remote, FavouriteSpace.NORMAL, original))
		assertFalse(local.acceptsDownload(remote, FavouriteSpace.PRIVATE, original))
		assertNull(recovery.review(original))
	}

	@Test fun originalWinsClassicDuplicateBeforeConfirmationAndAddsChaptersWithoutAnotherCopy() = runBlocking {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.CLASSIC)
		assertTrue(settings.saveMangaDetailsVisualStyle(MangaDetailsVisualStyle.CLASSIC))
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val original = folder("downloads/Maintenance")
		val numbered = folder("downloads/Maintenance_1")
		val first = File(original, "Chapter 1.cbz")
		val second = File(numbered, first.name)
		writeOfflinePage(first)
		first.copyTo(second)
		val before = first.readBytes()
		val owners = db.getFavouriteDownloadIndexDao()
		val row = FavouriteDownloadIndexEntity(remote.id, normal.dbValue, numbered.path)
		owners.upsert(row)
		prefs.edit(commit = true) { putStringSet("private_download_legacy_roots", setOf(root.path)) }
		suspend fun chapters(manga: Manga) = requireNotNull(resolver.findSavedManga(manga, null, forExhentaiDetails = true))
			.let { MangaDetails(manga).copy(localManga = it).mapChapters(-1, 0, null, emptyList(), false, true) }
			.filter { it.isDownloaded }.map { it.chapter }
		val grant = destinationStore.originalCopyGrant(remote.id)
		try {
			assertFalse(grant.exists())
			assertEquals(first, DownloadIndexRepair.artifact(original, chapters(remote).single()))
			val review = requireNotNull(recovery.review(original))
			assertFalse(recovery.confirm(review) { false })
			assertFalse(grant.exists())
			val boundary = requireNotNull(destinationStore.physicalBoundary(normal, forDownloads = true))
			LocalMangaOutput.getOrCreate(root, remote, DownloadFormat.MULTIPLE_CBZ) {
				boundary.canPrepareTarget(it, owned = row.path == it.canonicalPath)
			}.use { assertEquals(original, it.rootFile) }
			// A pre-existing confirmation still works, but the original no longer depends on it.
			assertTrue(recovery.confirm(review) { true })
			val chapter = chapters(remote).single()
			assertEquals(first, DownloadIndexRepair.artifact(original, chapter))
			assertOfflinePage(chapter)
			assertNull(resolver.findSavedManga(remote, privateSpace, forExhentaiDetails = true))
			assertEquals(row, owners.findEntry(normal.dbValue, remote.id))
			assertEquals(numbered, resolver.findSavedManga(remote, normal)?.file?.canonicalFile)
			assertFalse(File(root, "downloads/Maintenance_2").exists())
			assertArrayEquals(before, first.readBytes())
			assertArrayEquals(before, second.readBytes())
			val extra = remote.chapters!!.single().copy(id = 102, number = 2f, title = "Chapter 2", url = "https://example.invalid/2")
			val updated = remote.copy(chapters = remote.chapters.orEmpty() + extra)
			data.storeManga(updated, replaceExisting = true, detailsFetched = true)
			writeOfflinePage(File(original, "Chapter 2.cbz"))
			assertFalse(recovery.confirm(review) { true })
			assertEquals(setOf(101L, 102L), chapters(updated).map { it.id }.toSet())
			assertTrue(recovery.confirm(requireNotNull(recovery.review(original))) { true })
			assertEquals(setOf(101L, 102L), chapters(updated).map { it.id }.toSet())
			val primary = local.findSavedMangaInRoot(updated, root, space = normal)
			assertEquals(setOf(101L, 102L), local.chapterCopies(updated, normal, listOf(root), primary)?.manga?.chapters?.map { it.id }?.toSet())
			owners.upsert(row.copy(space = privateSpace.dbValue, path = first.path))
			val filtered = chapters(updated)
			assertEquals(second, DownloadIndexRepair.artifact(numbered, filtered.single { it.id == 101L }))
			assertEquals(File(original, "Chapter 2.cbz"), DownloadIndexRepair.artifact(original, filtered.single { it.id == 102L }))
			owners.upsert(row.copy(space = privateSpace.dbValue, path = original.path))
			assertNull(recovery.review(original))
			assertEquals(listOf(101L), chapters(updated).map { it.id })
			assertEquals(row, owners.findEntry(normal.dbValue, remote.id))
		} finally {
			grant.delete()
		}
	}

	@Test fun reviewRejectsPrivateOwnerNestedRootAndChangedSelection() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val original = folder("downloads/Maintenance")
		val chapter = File(original, "Chapter 1.cbz")
		writeOfflinePage(chapter)
		prefs.edit(commit = true) { putStringSet("private_download_legacy_roots", setOf(root.path)) }
		val review = requireNotNull(recovery.review(original))
		val owners = db.getFavouriteDownloadIndexDao()
		val row = FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.PRIVATE.dbValue, chapter.path)
		owners.upsert(row)
		assertFalse(recovery.confirm(review) { true })
		owners.upsert(row.copy(path = original.path))
		assertNull(recovery.review(original))
		assertNull(resolver.findSavedManga(remote, FavouriteSpace.NORMAL, forExhentaiDetails = true))
		assertEquals(original, resolver.findSavedManga(remote, FavouriteSpace.PRIVATE, forExhentaiDetails = true)?.file?.canonicalFile)
		owners.delete(row.space, row.mangaId)
		for (privateRoot in listOf(root, original.parentFile!!, original)) {
			prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path) }
			assertNull(recovery.review(original))
			assertFalse(recovery.confirm(review) { true })
		}
		assertNull(owners.findEntry(FavouriteSpace.NORMAL.dbValue, remote.id))
	}

	@Test fun classicReadsOriginalAndNumberedChaptersWithoutTransferringOwnership() = runBlocking {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.CLASSIC)
		assertTrue(settings.saveMangaDetailsVisualStyle(MangaDetailsVisualStyle.CLASSIC))
		assertEquals(MangaDetailsVisualStyle.CLASSIC, settings.observeMangaDetailsVisualStyle().first())
		val base = remote()
		val remote = base.copy(title = "Offline Fixture_!", chapters = (6..13).map { n ->
			base.chapters!!.single().copy(id = n.toLong(), title = "Chapter $n", number = n.toFloat(),
				url = "https://example.invalid/chapter/$n")
		})
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val first = folder("downloads/${remote.title}")
		val second = folder("downloads/${remote.title}_1")
		val old = setOf(8L, 9L, 11L, 12L, 13L)
		val recent = setOf(6L, 7L, 10L)
		for (id in old) writeOfflinePage(File(first, "Chapter $id.cbz"))
		for (id in recent) chapterFile(second, "Chapter $id.cbz")
		chapterFile(first, "Chapter 10.cbz")
		val before = listOf(first, second).flatMap { it.listFiles()!!.toList() }.associateWith { it.readBytes() }
		val owners = db.getFavouriteDownloadIndexDao()
		val row = FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.NORMAL.dbValue, second.path)
		owners.upsert(row)
		suspend fun chapters(space: FavouriteSpace?) = resolver.findSavedManga(remote, space, forExhentaiDetails = true)
			?.let { MangaDetails(remote).copy(localManga = it).mapChapters(-1, 0, null, emptyList(), false, true) }
			.orEmpty().filter { it.isDownloaded }.map { it.chapter }
		val merged = chapters(FavouriteSpace.NORMAL)
		assertEquals(8, merged.size)
		assertEquals(old + recent, merged.map { it.id }.toSet())
		assertEquals(old + recent, chapters(null).map { it.id }.toSet())
		assertTrue(chapters(FavouriteSpace.PRIVATE).isEmpty())
		val legacy = merged.single { it.id == 8L }
		assertEquals(File(first, "Chapter 8.cbz"), DownloadIndexRepair.artifact(first, legacy))
		assertOfflinePage(legacy)
		assertEquals(File(first, "Chapter 10.cbz"), DownloadIndexRepair.artifact(first, merged.single { it.id == 10L }))
		assertEquals(recent, resolver.findSavedManga(remote, FavouriteSpace.NORMAL)!!.manga.chapters!!.map { it.id }.toSet())
		assertEquals(row, owners.findEntry(row.space, row.mangaId))
		// The old Private destination cannot hide the original. An actual Private owner still can.
		prefs.edit(commit = true) { putStringSet("private_download_legacy_roots", setOf(root.path)) }
		assertEquals(old + recent, chapters(FavouriteSpace.NORMAL).map { it.id }.toSet())
		assertTrue(chapters(FavouriteSpace.PRIVATE).isEmpty())
		owners.upsert(FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.PRIVATE.dbValue, first.path))
		assertEquals(old + 10L, chapters(FavouriteSpace.PRIVATE).map { it.id }.toSet())
		assertEquals(recent, chapters(FavouriteSpace.NORMAL).map { it.id }.toSet())
		before.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
	}

	@Test fun staleNumberedPathDoesNotHideRenamedDedicatedFolderOrForceAnotherCopy() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val numbered = folder("downloads/Maintenance_1")
		writeOfflinePage(File(numbered, "Chapter 1.cbz"))
		val row = FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.NORMAL.dbValue, numbered.path)
		val owners = db.getFavouriteDownloadIndexDao()
		owners.upsert(row)
		val original = File(root, "downloads/Maintenance")
		assertTrue(numbered.renameTo(original))
		val copy = requireNotNull(resolver.findSavedManga(remote, FavouriteSpace.NORMAL, forExhentaiDetails = true))
		assertEquals(original, copy.file.canonicalFile)
		assertEquals(101L, copy.manga.chapters!!.single().id)
		assertNull(resolver.findSavedManga(remote, FavouriteSpace.PRIVATE, forExhentaiDetails = true))
		assertEquals(row, owners.findEntry(row.space, remote.id))
		val indexFile = File(original, "index.json").apply {
			writeText(MangaIndex(null).apply {
				setMangaInfo(remote)
				addChapter(IndexedValue(0, remote.chapters!!.single()), "Chapter 1.cbz")
			}.toString())
		}
		val cover = File(original, "cover.jpg").apply { writeText("preserve") }
		val before = original.listFiles()!!.associateWith { it.readBytes() }
		val boundary = requireNotNull(destinationStore.physicalBoundary(FavouriteSpace.NORMAL))
		val output = LocalMangaOutput.getOrCreate(root, remote, DownloadFormat.MULTIPLE_CBZ) {
			boundary.canPrepareTarget(it, owned = false)
		}
		try {
			assertEquals(original, output.rootFile)
			val next = remote.chapters!!.single().copy(id = 102L, title = "Chapter 2", number = 2f)
			output.addPage(IndexedValue(1, next), cover, 0, MimeType("image/jpeg"))
			assertTrue(output.flushChapter(next))
			output.finish()
		} finally {
			output.close()
		}
		assertTrue(indexFile.isFile && File(original, "Chapter 2.cbz").isFile)
		assertFalse(numbered.exists())
		before.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
	}

	@Test fun unknownTemporaryFileStillPreventsIndexRepair() = runBlocking {
		val remote = remote()
		val book = folder("downloads/Maintenance")
		val archive = chapterFile(book, "Chapter 1.cbz")
		val sidecar = File(book, "index.json").apply {
			writeText(MangaIndex(null).apply {
				setMangaInfo(remote)
				addChapter(IndexedValue(0, remote.chapters!!.single()), archive.name)
			}.toString())
		}
		val original = sidecar.readBytes()
		val extra = File(book, "unknown.tmp").apply { writeText("keep") }
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		maintenance.run()
		assertEquals(DownloadMaintenanceReason.PARTIAL_MATCH, result(book).reason)
		assertArrayEquals(original, sidecar.readBytes())
		assertEquals("keep", extra.readText())
		assertNull(db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, remote.id))
	}

	@Test fun activelySharedCopiesStayUntouchedWhenWritingAndReopeningANewCopy() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, root.path) }
		val old = folder("downloads/Maintenance")
		val first = chapterFile(old, "Chapter 1.cbz")
		val second = chapterFile(old.parentFile!!, "Maintenance_1.cbz")
		val before = listOf(first, second).map { it.readBytes() }
		val cover = File(old, "cover.jpg").apply { writeText("preserve") }
		val boundary = requireNotNull(destinationStore.physicalBoundary(FavouriteSpace.NORMAL, forDownloads = true))
		assertNull(local.findSavedMangaInRoot(remote, root))
		val output = LocalMangaOutput.getOrCreate(root, remote, DownloadFormat.MULTIPLE_CBZ) {
			boundary.canPrepareTarget(it, owned = false)
		}
		val target = output.rootFile
		try {
			assertEquals(File(root, "downloads/Maintenance_2"), target)
			val page = File(root, "page.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
			val chapter = remote.chapters!!.single()
			output.addPage(IndexedValue(0, chapter), page, 0, MimeType("image/jpeg"))
			assertTrue(output.flushChapter(chapter))
			output.finish()
		} finally {
			output.close()
		}
		persistDownloadOwner(db, remote.id, FavouriteSpace.NORMAL, target, strict = true, destinations = destinationStore)
		assertEquals(target, local.findSavedMangaInRoot(remote, root)?.file?.canonicalFile)
		assertNull(local.findSavedMangaInRoot(remote, root, space = FavouriteSpace.PRIVATE))
		assertArrayEquals(before[0], first.readBytes())
		assertArrayEquals(before[1], second.readBytes())
		assertEquals("preserve", cover.readText())
	}

	@Test fun concurrentTriggersShareOneRunAndDoNotPublishDuplicateRows() = runBlocking {
		val remote = remote()
		val folder = folder("downloads/Maintenance")
		chapterFile(folder, "Chapter 1.cbz")
		register(remote, folder)
		val first = async(start = CoroutineStart.UNDISPATCHED) { maintenance.run() }
		val second = async(start = CoroutineStart.UNDISPATCHED) { maintenance.run() }
		first.await(); second.await()
		assertFalse(maintenance.state.value.running)
		assertEquals(1, db.getFavouriteDownloadIndexDao().findEntries(listOf(remote.id)).size)
		assertEquals(1, maintenance.state.value.result!!.items.count { it.path == folder.path })
	}

	@Test fun backupHintDoesNotOverrideStoredIdentityOfAnotherManga() = runBlocking {
		val hinted = remote()
		val actualChapter = hinted.chapters!!.single().copy(id = 102, url = "https://example.invalid/chapter/other")
		val actual = hinted.copy(id = 950_011L, title = "Other", chapters = listOf(actualChapter))
		ids += actual.id
		data.storeManga(hinted, replaceExisting = true, detailsFetched = true)
		data.storeManga(actual, replaceExisting = true, detailsFetched = true)
		val folder = folder("downloads/Source (EN)/Other")
		chapterFile(folder, "Chapter 1.cbz")
		val stored = MangaIndex(null).apply {
			setMangaInfo(actual)
			addChapter(IndexedValue(0, actualChapter), "Chapter 1.cbz")
		}
		File(folder, "index.json").writeText(stored.toString())

		maintenance.run(listOf(DownloadPathHint(hinted.id, FavouriteSpace.NORMAL, folder)))

		assertNull(db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, hinted.id))
		assertEquals(
			folder.canonicalPath,
			db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, actual.id)?.path,
		)
	}

	@Test fun restoreHintWaitsForRunningMaintenanceInsteadOfBeingDropped() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val folder = folder("downloads/RestoredElsewhere")
		chapterFile(folder, "Chapter 1.cbz")
		val first = async(start = CoroutineStart.UNDISPATCHED) { maintenance.run() }
		val second = async(start = CoroutineStart.UNDISPATCHED) {
			maintenance.run(listOf(DownloadPathHint(remote.id, FavouriteSpace.NORMAL, folder)))
		}
		first.await(); second.await()
		assertEquals(
			folder.canonicalPath,
			db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, remote.id)?.path,
		)
	}

	@Test fun novelPerChapterEpubKeepsEmbeddedIdentityWithoutDirectorySidecar() = runBlocking {
		val source = MissingMangaSource("LN_MAINTENANCE_TEST")
		val remote = remote().let { it.copy(source = source, chapters = it.chapters!!.map { ch -> ch.copy(source = source) }) }
		data.storeManga(remote.copy(chapters = null), replaceExisting = true, detailsFetched = false)
		val folder = folder("downloads/00.Novel/Source (EN)/Maintenance")
		val epub = File(folder, "Chapter 1.epub")
		val embedded = MangaIndex(null).apply { setMangaInfo(remote); addChapter(IndexedValue(0, remote.chapters!!.single()), "OEBPS/chapter.xhtml") }
		ZipOutputStream(epub.outputStream()).use { zip ->
			for ((name, text) in listOf("index.json" to embedded.toString(), "OEBPS/chapter.xhtml" to "<html><body>Offline</body></html>")) {
				zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
			}
		}
		val before = epub.readBytes()
		maintenance.run()
		assertTrue(result(folder).status in setOf(DownloadMaintenanceStatus.HEALTHY, DownloadMaintenanceStatus.REPAIRED))
		assertFalse(File(folder, "index.json").exists())
		assertArrayEquals(before, epub.readBytes())
		val chapter = LocalMangaParser(folder).getManga(true).manga.chapters!!.single()
		assertEquals(101L, chapter.id)
		assertEquals("OEBPS/chapter.xhtml", chapter.url.toUri().fragment)
	}

	@Test fun unavailableProviderReportsMissingMetadataInsteadOfFalseSuccess() = runBlocking {
		val remote = remote().copy(chapters = null)
		val folder = folder("downloads/Maintenance")
		chapterFile(folder, "Chapter 1.cbz")
		register(remote, folder)
		maintenance.run()
		assertEquals(DownloadMaintenanceStatus.UNRESOLVED, result(folder).status)
		assertEquals(DownloadMaintenanceReason.PROVIDER_UNAVAILABLE, result(folder).reason)
		assertFalse(File(folder, "index.json").exists())
	}

	@Test fun cancellationBeforeAtomicCommitRestoresPreviousIndex() {
		val file = File(root, "index.json").apply { writeText("previous") }
		val result = runCatching { DownloadIndexRepair.write(file, "replacement") { throw kotlinx.coroutines.CancellationException("cancel") } }
		assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
		assertEquals("previous", file.readText())
		assertFalse(File(root, "index.json.new").exists())
	}

	@Test fun normalAndPrivateCopiesKeepIndependentOwnership() = runBlocking {
		val remote = remote()
		val normal = folder("downloads/Maintenance")
		val privateFolder = folder("private/downloads/Maintenance")
		chapterFile(normal, "Chapter 1.cbz")
		chapterFile(privateFolder, "Chapter 1.cbz")
		register(remote, normal)
		// Both explicit ownership rows are legitimate even though the global alias has one path.
		db.getFavouriteDownloadIndexDao().upsert(listOf(
			FavouriteDownloadIndexEntity(remote.id, 0, normal.path),
			FavouriteDownloadIndexEntity(remote.id, 1, privateFolder.path),
		))
		val collector = launch(start = CoroutineStart.UNDISPATCHED) {
			events.take(2).collect { value -> if (value != null) index.emit(value) }
		}
		maintenance.run()
		kotlinx.coroutines.withTimeout(30_000) { collector.join() }
		assertEquals(normal.path, index.getDownloadAliasPaths(listOf(remote.id))[remote.id])
		assertEquals(normal.path, db.getFavouriteDownloadIndexDao().findEntry(0, remote.id)?.path)
		assertEquals(privateFolder.path, db.getFavouriteDownloadIndexDao().findEntry(1, remote.id)?.path)
		assertFalse(File(normal, "index.json").exists())
		assertFalse(File(privateFolder, "index.json").exists())
	}

	@Test fun conflictingSourceIdentityLeavesIndexAndOwnershipUntouched() = runBlocking {
		val remote = remote()
		val folder = folder("downloads/Maintenance")
		chapterFile(folder, "Chapter 1.cbz")
		register(remote, folder)
		val other = remote.copy(id = remote.id + 1, source = MissingMangaSource("MAINTENANCE_TEST_PLUS"))
		val indexFile = File(folder, "index.json").apply { writeText(MangaIndex(null).apply {
			setMangaInfo(other); addChapter(IndexedValue(0, other.chapters!!.single()), "Chapter 1.cbz")
		}.toString()) }
		val before = indexFile.readBytes()
		maintenance.run()
		assertArrayEquals(before, indexFile.readBytes())
		assertEquals(DownloadMaintenanceReason.SOURCE_MISMATCH, result(folder).reason)
		assertTrue(db.getFavouriteDownloadIndexDao().findEntries(listOf(remote.id)).isEmpty())
	}

	@Test fun duplicateTitleFoldersWithoutDurableIdentityRemainAmbiguous() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val one = folder("downloads/Maintenance")
		val two = folder("Maintenance")
		chapterFile(one, "Chapter 1.cbz")
		chapterFile(two, "Chapter 1.cbz")
		maintenance.run()
		assertEquals(DownloadMaintenanceStatus.AMBIGUOUS, result(one).status)
		assertEquals(DownloadMaintenanceStatus.AMBIGUOUS, result(two).status)
		assertTrue(db.getFavouriteDownloadIndexDao().findEntries(listOf(remote.id)).isEmpty())
	}

	@Test fun metadataRecoveryUsesOfflineEvidenceAndValidatesProviderResponses() = runBlocking {
		val remote = remote()
		var calls = 0
		val cached = DownloadMaintenanceMetadata.resolve(remote, null) { calls++; error("network must not run") }
		assertEquals(0, calls)
		assertEquals(remote, cached.manga)
		val fromIndex = DownloadMaintenanceMetadata.resolve(remote.copy(chapters = null), remote) { calls++; error("network must not run") }
		assertEquals(remote, fromIndex.manga)
		assertEquals(0, calls)
		val fetched = DownloadMaintenanceMetadata.resolve(remote.copy(chapters = null), null) { calls++; remote }
		assertTrue(fetched.fetched)
		assertEquals(1, calls)
		val failed = DownloadMaintenanceMetadata.resolve(remote.copy(chapters = null), null) { throw java.io.IOException("offline") }
		assertEquals(DownloadMaintenanceReason.PROVIDER_UNAVAILABLE, failed.failure)
		val mismatch = DownloadMaintenanceMetadata.resolve(remote.copy(chapters = null), null) { remote.copy(id = remote.id + 1) }
		assertEquals(DownloadMaintenanceReason.METADATA_UNAVAILABLE, mismatch.failure)
	}

	@Test fun recreatedViewModelOwnerKeepsProgressAndResult() = runBlocking {
		val remote = remote()
		val folder = folder("downloads/Maintenance")
		chapterFile(folder, "Chapter 1.cbz")
		register(remote, folder)
		val store = androidx.lifecycle.ViewModelStore()
		val factory = object : androidx.lifecycle.ViewModelProvider.Factory {
			@Suppress("UNCHECKED_CAST")
			override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = org.koitharu.kotatsu.settings.DownloadMaintenanceViewModel(maintenance, exhentaiPresenceDiscovery) as T
		}
		val first = androidx.lifecycle.ViewModelProvider(store, factory)[org.koitharu.kotatsu.settings.DownloadMaintenanceViewModel::class.java]
		val recreated = androidx.lifecycle.ViewModelProvider(store, factory)[org.koitharu.kotatsu.settings.DownloadMaintenanceViewModel::class.java]
		assertSame(first, recreated)
		InstrumentationRegistry.getInstrumentation().runOnMainSync { first.start(); recreated.start() }
		kotlinx.coroutines.withTimeout(30_000) { maintenance.state.first { !it.running && it.result != null } }
		assertSame(first.state, recreated.state)
		assertEquals(1, recreated.state.value.result!!.items.count { it.path == folder.path })
		InstrumentationRegistry.getInstrumentation().runOnMainSync { store.clear() }
	}

	@Test fun providerRemapCannotRewriteAValidLegacyChapterIdentity() = runBlocking {
		val oldRemote = remote()
		val folder = folder("LegacyStable")
		chapterFile(folder, "Chapter 1.cbz")
		val old = MangaIndex(null).apply { setMangaInfo(oldRemote); addChapter(IndexedValue(0, oldRemote.chapters!!.single()), "Chapter 1.cbz") }
		val physical = DownloadIndexRepair.restoreValidMappings(folder, old, LocalMangaParser(folder, true).getManga(true))
		val changedRemote = oldRemote.copy(chapters = oldRemote.chapters!!.map { it.copy(id = 999) })
		val linked = LegacyChapterDownloadCompat.linkToRemote(changedRemote, physical)
		val plan = DownloadIndexRepair.plan(folder, old.toString(), changedRemote, physical, linked)
		assertTrue(plan.complete)
		assertNull(plan.content)
	}

	@Test fun atomicFailureLeavesPreviousValidIndexUntouched() {
		val index = File(root, "index.json").apply { writeText("previous") }
		// AtomicFile cannot create its .new file when a directory occupies that name.
		File(root, "index.json.new").mkdir()
		assertTrue(runCatching { DownloadIndexRepair.write(index, "replacement") }.isFailure)
		assertEquals("previous", index.readText())
	}


	/**
	 * A global local_index row/alias represents only one copy. Space-owned rows must still let
	 * Details resolve both physical copies and present their chapters as downloaded.
	 */
	@Test fun duplicateMangaIdCopiesUseSpaceOwnershipBeforeGlobalLocalIndex() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val normal = folder("downloads/Source (EN)/Maintenance")
		val privateCopy = folder("private/downloads/Source (EN)/Maintenance")
		chapterFile(normal, "Chapter 1.cbz")
		chapterFile(privateCopy, "Chapter 1.cbz")

		// Deliberately keep only the Private path in the global index and alias.
		index.rememberVerifiedPath(remote.id, privateCopy)
		val localPrivate = LocalMangaParser(privateCopy, true).getManga(true)
		index.registerDownloadAlias(remote.id, localPrivate.manga.id, privateCopy)
		db.getFavouriteDownloadIndexDao().upsert(listOf(
			FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.NORMAL.dbValue, normal.path),
			FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.PRIVATE.dbValue, privateCopy.path),
		))
		assertEquals(privateCopy.path, db.getLocalMangaIndexDao().findPath(remote.id))
		for ((space, expectedPath) in listOf(FavouriteSpace.NORMAL to normal, FavouriteSpace.PRIVATE to privateCopy)) {
			val resolved = requireNotNull(resolver.findSavedManga(remote, space)) { "Missing $space copy" }
			assertEquals(expectedPath, resolved.file.canonicalFile)
			assertTrue(resolved.manga.chapters.orEmpty().any { it.id == 101L && it.source == LocalMangaSource })
			val rows = MangaDetails(remote).copy(localManga = resolved).mapChapters(
				currentChapterId = -1L,
				newCount = 0,
				branch = null,
				bookmarks = emptyList(),
				isGrid = false,
				isDownloadedOnly = false,
			)
			assertTrue("Downloaded icon missing in $space: $rows", rows.any { it.chapter.id == 101L && it.isDownloaded })
		}
	}

	@Test fun normalTransferReadsOnlyTheSelectedPrivateFolder() = checkTransferFolder(FavouriteSpace.NORMAL)

	@Test fun privateTransferReadsOnlyTheSelectedNormalFolder() = checkTransferFolder(FavouriteSpace.PRIVATE)

	@Test fun sharedSidecarFreeCopyIsReadableFromBothSpacesUntilTheLastChapterDisappears() =
		checkReconciledCopies(shared = true)

	@Test fun separateSidecarFreeCopiesSurviveLossOfOnlyOneDestination() = checkReconciledCopies(shared = false)

	private fun checkReconciledCopies(shared: Boolean) = runBlocking {
		val book = remote()
		data.storeManga(book, replaceExisting = true, detailsFetched = true)
		val normal = folder("normal")
		val privateRoot = if (shared) normal else folder("private")
		prefs.edit(commit = true) {
			putString(AppSettings.KEY_LOCAL_STORAGE, normal.path)
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path)
		}
		val copies = FavouriteSpace.entries.associateWith { space ->
			val category = favourites.createCategory("Copies", org.koitharu.kotatsu.list.domain.ListSortOrder.NEWEST,
				false, false, true, space, favourites.getSets(space).first().setId)
			favourites.updateCategoryMemberships(listOf(book), mapOf(category.id to true), space)
			File(destinationStore.effectiveRoot(space), "downloads/Maintenance").apply { mkdirs() }
		}
		val bytes = copies.values.distinct().associateWith { copy ->
			File(copy, "Chapter 1.cbz").also(::writeOfflinePage).readBytes()
		}
		suspend fun checkStatus(space: FavouriteSpace, present: Boolean) {
			assertEquals(present, book.id in classifier.getKnownDownloadedIds(space, listOf(book.id)))
			assertEquals(present, favourites.getDownloadedEntries(space).any { it.mangaId == book.id })
		}
		for (space in FavouriteSpace.entries) checkStatus(space, false)
		maintenance.run()
		val owners = db.getFavouriteDownloadIndexDao()
		for ((space, copy) in copies) {
			checkStatus(space, true)
			val saved = requireNotNull(resolver.findSavedManga(book, space, forExhentaiDetails = true))
			assertEquals(copy, saved.file.canonicalFile)
			val rows = MangaDetails(book).copy(localManga = saved).mapChapters(-1L, 0, null, emptyList(), false, false)
			assertTrue(rows.any { it.chapter.id == 101L && it.isDownloaded })
			assertOfflinePage(saved.manga.chapters!!.single())
			assertArrayEquals(bytes.getValue(copy), File(copy, "Chapter 1.cbz").readBytes())
			assertFalse(File(copy, "index.json").exists())
		}
		assertTrue(owners.findEntries(listOf(book.id)).isEmpty())
		for ((space, copy) in copies) {
			if (!File(copy, "Chapter 1.cbz").exists()) continue
			owners.upsert(FavouriteDownloadIndexEntity(book.id, space.dbValue, copy.path))
			check(File(copy, "Chapter 1.cbz").delete())
			if (!shared) check(copy.delete())
			val offline = File(root, "offline")
			prefs.edit(commit = true) { putStringSet("normal_download_legacy_roots", setOf(offline.path)) }
			maintenance.run()
			assertEquals(copy.path, owners.findEntry(space.dbValue, book.id)?.path)
			checkStatus(space, true)
			check(offline.isDirectory || offline.mkdir())
			maintenance.run()
			assertNull(owners.findEntry(space.dbValue, book.id))
			for ((target, folder) in copies) checkStatus(target, File(folder, "Chapter 1.cbz").exists())
			assertNull(local.destinationReadCopy(book, space))
			check(offline.delete())
		}
	}

	@Test fun sharedNovelChaptersUseTheEmbeddedIdentityWithoutChangingTheReceipt() = runBlocking {
		val source = MissingMangaSource("LN_MAINTENANCE_TEST")
		val book = remote().let { it.copy(source = source, chapters = it.chapters!!.map { ch -> ch.copy(source = source) }) }
		data.storeManga(book, replaceExisting = true, detailsFetched = true)
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, root.path) }
		val copy = folder("downloads/00.Novel/Source (EN)/Maintenance")
		val file = File(copy, "Chapter 1.epub")
		val embedded = MangaIndex(null).apply {
			setMangaInfo(book)
			addChapter(IndexedValue(0, book.chapters!!.single()), "OEBPS/chapter.xhtml")
		}
		ZipOutputStream(file.outputStream()).use { zip ->
			for ((name, text) in listOf("index.json" to embedded.toString(), "OEBPS/chapter.xhtml" to "<html>Offline</html>")) {
				zip.putNextEntry(ZipEntry(name))
				zip.write(text.toByteArray())
				zip.closeEntry()
			}
		}
		val before = file.readBytes()
		val owners = db.getFavouriteDownloadIndexDao()
		val receipt = FavouriteDownloadIndexEntity(book.id, FavouriteSpace.NORMAL.dbValue, copy.path)
		owners.upsert(receipt)
		for (space in FavouriteSpace.entries) {
			val category = favourites.createCategory("Novel", org.koitharu.kotatsu.list.domain.ListSortOrder.NEWEST,
				false, false, true, space, favourites.getSets(space).first().setId)
			favourites.updateCategoryMemberships(listOf(book), mapOf(category.id to true), space)
			assertTrue(book.id in classifier.getKnownDownloadedIds(space, listOf(book.id)))
			assertTrue(favourites.getDownloadedEntries(space).any { it.mangaId == book.id })
			val saved = requireNotNull(resolver.findSavedManga(book, space, forExhentaiDetails = true))
			val chapter = saved.manga.chapters!!.single()
			assertEquals(LocalMangaSource, chapter.source)
			assertEquals(101L, chapter.id)
			val url = chapter.url.toUri()
			assertEquals(file.canonicalPath, url.path)
			ZipFile(file).use { zip ->
				val entry = requireNotNull(zip.getEntry(requireNotNull(url.fragment)))
				assertEquals("<html>Offline</html>", zip.getInputStream(entry).bufferedReader().use { it.readText() })
			}
		}
		assertEquals(listOf(receipt), owners.findEntriesByPath(copy.path))
		assertArrayEquals(before, file.readBytes())
		owners.delete(receipt.space, book.id)
		maintenance.run()
		for (space in FavouriteSpace.entries) {
			assertTrue(book.id in classifier.getKnownDownloadedIds(space, listOf(book.id)))
			assertTrue(favourites.getDownloadedEntries(space).any { it.mangaId == book.id })
			val saved = requireNotNull(resolver.findSavedManga(book, space, forExhentaiDetails = true))
			assertEquals(file.path, saved.manga.chapters!!.single().url.toUri().path)
		}
		assertTrue(owners.findEntries(listOf(book.id)).isEmpty())
		assertArrayEquals(before, file.readBytes())
		check(file.delete())
		maintenance.run()
		for (space in FavouriteSpace.entries) {
			assertFalse(book.id in classifier.getKnownDownloadedIds(space, listOf(book.id)))
			assertFalse(favourites.getDownloadedEntries(space).any { it.mangaId == book.id })
		}
	}

	private fun checkTransferFolder(from: FavouriteSpace) = runBlocking {
		lateinit var session: PrivateFavouritesSession
		InstrumentationRegistry.getInstrumentation().runOnMainSync { session = sessionProvider.get() }
		val unlocked = session.isUnlocked.value
		try {
			session.unlock()
			val to = FavouriteSpace.entries.single { it != from }
			val book = remote()
			data.storeManga(book, replaceExisting = true, detailsFetched = true)
			val category = favourites.createCategory("Transfer", org.koitharu.kotatsu.list.domain.ListSortOrder.NEWEST,
				false, false, true, from, favourites.getSets(from).first().setId)
			favourites.updateCategoryMemberships(listOf(book), mapOf(category.id to true), from)
			val original = folder("original")
			val empty = folder("empty")
			val independent = folder("independent")
			fun select(space: FavouriteSpace, path: File) = prefs.edit(commit = true) {
				putString(if (space == FavouriteSpace.NORMAL) AppSettings.KEY_LOCAL_STORAGE
					else DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, path.path)
			}
			select(from, original)
			select(to, empty)
			val stored = folder("original/downloads/Source (EN)/Maintenance")
			val chapter = File(stored, "Chapter 1.cbz")
			writeOfflinePage(chapter)
			val bytes = chapter.readBytes()
			val dao = db.getFavouriteDownloadIndexDao()
			val receipt = FavouriteDownloadIndexEntity(book.id, from.dbValue, stored.path)
			dao.upsert(receipt)
			val result = if (from == FavouriteSpace.NORMAL) {
				transfer.transfer(setOf(book.id), PrivateTransferDestination.PreserveCategories)
			} else transfer.transferToNormal(setOf(book.id), NormalTransferDestination.PreserveCategories)
			assertTrue(result.isComplete)
			suspend fun checkDestination(expected: File?) {
				val present = expected != null
				assertEquals(present, favourites.getDownloadedEntries(to).any { it.mangaId == book.id })
				assertEquals(present, book.id in classifier.getKnownDownloadedIds(to, listOf(book.id)))
				val saved = resolver.findSavedManga(book, to, forExhentaiDetails = true)
				assertEquals(expected, saved?.file?.canonicalFile)
				val rows = MangaDetails(book).copy(localManga = saved).mapChapters(-1L, 0, null, emptyList(), false, false)
				assertEquals(present, rows.any { it.chapter.id == 101L && it.isDownloaded })
				if (saved != null) assertOfflinePage(saved.manga.chapters!!.single())
				assertArrayEquals(bytes, chapter.readBytes())
				assertEquals(receipt, dao.findEntry(from.dbValue, book.id))
			}
			checkDestination(null)
			result.removeSource()
			assertFalse(favourites.isFavorite(book.id, from))
			assertTrue(favourites.isFavorite(book.id, to))
			checkDestination(null)
			select(to, original)
			checkDestination(stored)
			assertNull(dao.findEntry(to.dbValue, book.id))
			assertNull(resolver.findSavedManga(book, to))
			select(to, empty)
			checkDestination(null)
			val second = folder("independent/downloads/Source (EN)/Maintenance")
			writeOfflinePage(File(second, "Chapter 1.cbz"))
			dao.upsert(FavouriteDownloadIndexEntity(book.id, to.dbValue, second.path))
			select(to, independent)
			checkDestination(second)
			select(to, original)
			checkDestination(stored)
			assertEquals(second.path, dao.findEntry(to.dbValue, book.id)?.path)
			// Retain the destination's own prior folder across an A → B → A change.
			select(to, empty)
			prefs.edit(commit = true) {
				putStringSet(if (to == FavouriteSpace.NORMAL) "normal_download_legacy_roots"
					else "private_download_legacy_roots", setOf(independent.path))
			}
			maintenance.run()
			checkDestination(second)
			select(to, independent)
			checkDestination(second)
			assertEquals(second.path, dao.findEntry(to.dbValue, book.id)?.path)
		} finally {
			if (unlocked) session.unlock() else session.lock()
		}
	}

	/** A shared read must not promote a file into a worker or deletion target. */
	@Test fun sharedRootRequiresExplicitOwnershipEvenWhenGlobalIndexAndAliasExist() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		prefs.edit(commit = true) { remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT) }
		val copy = folder("downloads/Source (EN)/Maintenance")
		chapterFile(copy, "Chapter 1.cbz")
		index.rememberVerifiedPath(remote.id, copy)
		val parsed = LocalMangaParser(copy, true).getManga(true)
		index.registerDownloadAlias(remote.id, parsed.manga.id, copy)
		db.getFavouriteDownloadIndexDao().upsert(
			FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.NORMAL.dbValue, copy.path),
		)
		assertNotNull(resolver.findSavedManga(remote, FavouriteSpace.NORMAL))
		assertNull("Shared-root Local index/alias must not leak into Private", resolver.findSavedManga(remote, FavouriteSpace.PRIVATE))

		// Positive control: the same layout must also work with a sole Private owner.
		val dao = db.getFavouriteDownloadIndexDao()
		dao.delete(FavouriteSpace.NORMAL.dbValue, remote.id)
		db.getFavouriteDownloadIndexDao().upsert(
			FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.PRIVATE.dbValue, copy.path),
		)
		val privateResolved = requireNotNull(resolver.findSavedManga(remote, FavouriteSpace.PRIVATE))
		assertEquals(copy, privateResolved.file.canonicalFile)
		assertTrue(MangaDetails(remote).copy(localManga = privateResolved).mapChapters(
			-1L, 0, null, emptyList(), false, false,
		).any { it.chapter.id == 101L && it.isDownloaded })
		assertNull(resolver.findSavedManga(remote, FavouriteSpace.NORMAL))

		dao.upsert(FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.NORMAL.dbValue, copy.path))
		val owners = dao.findEntriesByPath(copy.path).toSet()
		assertEquals(2, owners.size)
		for (space in FavouriteSpace.entries) {
			assertNull(resolver.findSavedManga(remote, space))
			assertFalse(local.delete(parsed.manga, space))
		}
		assertEquals(owners, dao.findEntriesByPath(copy.path).toSet())
		assertTrue(copy.isDirectory)
	}

	/**
	 * The configured root is readable while a nested source directory cannot be traversed.
	 * Such a scan is incomplete and must not remove an otherwise owned download.
	 */
	@Test fun unreadableSubtreeNeverProvesDownloadMissing() = runBlocking {
		val remote = remote()
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val category = favourites.createCategory(
			"Partial scan ${remote.id}", org.koitharu.kotatsu.list.domain.ListSortOrder.NEWEST,
			false, false, true, FavouriteSpace.NORMAL,
		)
		favourites.updateCategoryMemberships(listOf(remote), mapOf(category.id to true), FavouriteSpace.NORMAL)

		val source = folder("downloads/Source (EN)")
		val owned = folder("downloads/Source (EN)/Maintenance")
		chapterFile(owned, "Chapter 1.cbz")
		// This unenumerated candidate must not be pruned merely because the root itself is readable.
		// A complete successful scan would prove it missing; a failed subtree traversal cannot.
		val uncertainPath = File(source, "Unenumerated")
		assertFalse(uncertainPath.exists())
		db.getFavouriteDownloadIndexDao().upsert(
			FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.NORMAL.dbValue, uncertainPath.path),
		)
		assertTrue(root.canRead())
		try {
			assertTrue("Cannot build unreadable-subtree fixture", source.setReadable(false, false))
			assertFalse("Fixture still readable, cannot test an incomplete scan", source.canRead())
			assertFalse("Missing candidate must be absent for a meaningful absence-policy test", uncertainPath.exists())
			val unavailable = ArrayList<File>()
			LocalDownloadScanner.scan(listOf(root), unavailable::add)
			assertTrue("Nested subtree failure must make root scan incomplete", root in unavailable)
			maintenance.run()
			assertEquals(uncertainPath.path, db.getFavouriteDownloadIndexDao().findEntry(
				FavouriteSpace.NORMAL.dbValue, remote.id,
			)?.path)
		} finally {
			assertTrue("Cannot restore test directory permissions", source.setReadable(true, false))
		}
	}


	/**
	 * Reproduces the reported physical-file-present / chapter-icon-false divergence:
	 * a legacy index knows chapter 1, while chapter 2's valid CBZ exists beside it.
	 * Details must not let an incomplete sidecar hide a verified physical chapter.
	 */
	@Test fun legacyIndexMustNotHideAdditionalDownloadedChapterInDetails() = runBlocking {
		val base = remote()
		val second = requireNotNull(base.chapters).single().copy(
			id = 102L, title = "Chapter 2", number = 2f, url = "https://example.invalid/chapter/2",
		)
		val remote = base.copy(chapters = requireNotNull(base.chapters) + second)
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val folder = folder("downloads/Source (EN)/Maintenance")
		chapterFile(folder, "Chapter 1.cbz")
		val chapter2 = chapterFile(folder, "Chapter 2.cbz")
		val legacyIndex = MangaIndex(null).apply {
			setMangaInfo(remote.copy(chapters = listOf(requireNotNull(remote.chapters).first())))
			addChapter(IndexedValue(0, requireNotNull(remote.chapters).first()), "Chapter 1.cbz")
		}
		val indexFile = File(folder, "index.json").apply { writeText(legacyIndex.toString()) }
		val originalIndex = indexFile.readBytes()
		db.getFavouriteDownloadIndexDao().upsert(
			FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.NORMAL.dbValue, folder.path),
		)
		val physical = LocalMangaParser(folder, ignoreDirectoryIndex = true).getManga(withDetails = true)
		assertTrue("Index-free parse omitted Chapter 2: ${physical.manga.chapters}",
			physical.manga.chapters.orEmpty().any { it.url.contains("Chapter%202") || it.title?.contains("Chapter 2") == true })
		val linked = LegacyChapterDownloadCompat.linkToRemote(remote, physical)
		assertTrue("Legacy matcher did not link the physical Chapter 2: ${linked.manga.chapters}",
			linked.manga.chapters.orEmpty().any { it.id == second.id && it.source == LocalMangaSource })

		val resolved = requireNotNull(resolver.findSavedManga(remote, FavouriteSpace.NORMAL))
		val rows = MangaDetails(remote).copy(localManga = resolved).mapChapters(
			-1L, 0, null, emptyList(), false, false,
		)
		assertTrue("Physical chapter 2 exists but Details presents not-downloaded: $rows",
			rows.any { it.chapter.id == second.id && it.isDownloaded })
		assertTrue(chapter2.isFile)
		assertArrayEquals("A read-only Details lookup must not rewrite the user's index", originalIndex, indexFile.readBytes())
	}

	@Test fun fullTitleExhentaiDownloadMapsToLocalPages() = runBlocking {
		val gallery = offlineExhentaiGallery(812301L)
		// The ownership row references the persisted manga, as it does for a real download.
		data.storeManga(gallery, replaceExisting = true, detailsFetched = true)
		val receipt = org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership.Receipt(
			FavouriteSpace.NORMAL, java.util.UUID.randomUUID(),
		)
		val cbz = writeGalleryFixture(gallery, appendId = false, bytes = byteArrayOf(1, 2, 3), receipt = receipt)
		assertEquals(gallery.title, cbz.parentFile?.name)
		assertEquals("Chapter.cbz", cbz.name)
		db.getFavouriteDownloadIndexDao().upsert(
			FavouriteDownloadIndexEntity(gallery.id, FavouriteSpace.NORMAL.dbValue, cbz.canonicalPath),
		)
		assertExhentaiLocalRead(gallery, cbz, null)
		assertExhentaiLocalRead(gallery, cbz, FavouriteSpace.NORMAL)
	}

	@Test fun compactOnlyExhentaiDownloadWithoutIdentityRemainsLocalOnly() = runBlocking {
		val gallery = offlineExhentaiGallery(812302L)
		// A legacy compact title and Chapter.cbz alone never prove an online gallery identity.
		val cbz = chapterFile(folder("downloads/Offline gallery × Fixture"), "Chapter.cbz")
		assertLocalCbzReadable(cbz)
		assertNull(resolver.findSavedManga(gallery, null))
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.NORMAL))
		assertFalse(deleteLocal.deleteExhentaiCopy(gallery, FavouriteSpace.NORMAL))
	}

	@Test fun scansPreserveOfflineReadingOfLegacyGalleryWithoutGrantingOwnership() = runBlocking {
		val gallery = offlineExhentaiGallery(812398L)
		val space = FavouriteSpace.NORMAL
		data.storeManga(gallery, replaceExisting = true, detailsFetched = true)
		val category = favourites.createCategory("Offline", org.koitharu.kotatsu.list.domain.ListSortOrder.NEWEST,
			false, false, true, space)
		favourites.updateCategoryMemberships(listOf(gallery), mapOf(category.id to true), space)
		val cbz = chapterFile(folder("downloads/ExHentai (OTHER)/Offline gallery × Fixture"), "Chapter.cbz")
		val original = cbz.readBytes()
		for (mode in DownloadScanMode.entries) {
			var counts = RefreshCounts(0)
			categoryRefresh.run(setOf(gallery.id), space, category.id, RefreshMode.DOWNLOADS, { true }, scanMode = mode) {
				counts = it
			}
			assertEquals(1, counts.done)
			assertEquals(0, counts.failed)
			if (mode != DownloadScanMode.THOROUGH) {
				assertEquals(setOf(gallery.id), classifier.getKnownDownloadedIds(space, listOf(gallery.id)))
			}
			assertTrue(db.getFavouriteDownloadIndexDao().findEntries(listOf(gallery.id)).isEmpty())
			assertExhentaiLocalRead(gallery, cbz, space)
			assertArrayEquals(original, cbz.readBytes())
		}
	}

	@Test fun compactExhentaiUnderOfficialSourceCanBeReadByTitleButNotDeleted() = runBlocking {
		val gallery = offlineExhentaiGallery(812305L)
		// Owner-approved title fallback enables reading without inventing gallery ownership.
		val cbz = chapterFile(folder("downloads/ExHentai (OTHER)/Offline gallery × Fixture"), "Chapter.cbz")
		assertLocalCbzReadable(cbz)
		assertExhentaiLocalRead(gallery, cbz, null)
		assertExhentaiLocalRead(gallery, cbz, FavouriteSpace.NORMAL)
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))
		assertTrue(runCatching { deleteLocal.deleteExhentaiCopy(gallery, FavouriteSpace.NORMAL, expectedFile = cbz) }
			.exceptionOrNull() is java.io.IOException)
		assertTrue(cbz.exists())
	}

	@Test fun sameTitleCannotBorrowOrDeleteAnOwnedExhentaiArchive() = runBlocking {
		val owner = offlineExhentaiGallery(812309L)
		val other = offlineExhentaiGallery(812310L)
		val space = FavouriteSpace.NORMAL
		val receipt = ExhentaiChapterOwnership.Receipt(space, java.util.UUID.randomUUID())
		val cbz = writeGalleryFixture(owner, false, byteArrayOf(1, 2, 3), receipt = receipt)
		data.storeManga(owner, replaceExisting = true, detailsFetched = true)
		db.getFavouriteDownloadIndexDao().upsert(FavouriteDownloadIndexEntity(owner.id, space.dbValue, cbz.canonicalPath))
		val bytes = cbz.readBytes()
		val sibling = File(cbz.parentFile, "keep.txt").apply { writeText("keep") }

		assertNull(resolver.findSavedManga(other, space))
		assertFalse(deleteLocal.deleteExhentaiCopy(other, space, expectedFile = cbz))
		assertArrayEquals(bytes, cbz.readBytes())
		assertExhentaiLocalRead(owner, cbz, space)
		assertTrue(deleteLocal.deleteExhentaiCopy(owner, space, expectedFile = cbz))
		assertFalse(cbz.exists())
		assertTrue(sibling.exists())
	}

	@Test fun sharedDestinationLegacyCopyCanBeReadButCannotBeDeletedWithoutIdentity() = runBlocking {
		prefs.edit(commit = true) { remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT) }
		val gallery = offlineExhentaiGallery(812313L)
		val space = FavouriteSpace.NORMAL
		data.storeManga(gallery, replaceExisting = true, detailsFetched = true)
		val cbz = chapterFile(folder("downloads/ExHentai (OTHER)/Offline gallery × Fixture"), "Chapter.cbz")
		assertNull(resolver.findSavedManga(gallery, space))
		db.getFavouriteDownloadIndexDao().upsert(FavouriteDownloadIndexEntity(gallery.id, space.dbValue, cbz.canonicalPath))
		assertExhentaiLocalRead(gallery, cbz, space)
		assertTrue(runCatching { deleteLocal.deleteExhentaiCopy(gallery, space, expectedFile = cbz) }.exceptionOrNull() is java.io.IOException)
		assertTrue(cbz.exists())
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))
	}

	@Test fun exactReceiptFindsExhentaiArchiveOutsideConfiguredRoots() = runBlocking {
		val gallery = offlineExhentaiGallery(812314L)
		val space = FavouriteSpace.NORMAL
		val selected = folder("alternate")
		prefs.edit(commit = true) {
			putString(AppSettings.KEY_LOCAL_STORAGE, folder("configured").path)
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, folder("private").path)
		}
		val receipt = ExhentaiChapterOwnership.Receipt(space, java.util.UUID.randomUUID())
		val cbz = writeGalleryFixture(gallery, false, byteArrayOf(1, 2, 3), receipt = receipt, destination = selected)
		data.storeManga(gallery, replaceExisting = true, detailsFetched = true)
		assertNull(resolver.findSavedManga(gallery, space))
		db.getFavouriteDownloadIndexDao().upsert(FavouriteDownloadIndexEntity(gallery.id, space.dbValue, cbz.canonicalPath))
		// A matching receipt and persisted row do not make files outside the selected
		// active destination visible. Selecting that destination restores the exact copy.
		assertNull(resolver.findSavedManga(gallery, space))
		assertLocalCbzReadable(cbz)
		destinationStore.setRoot(space, selected)
		assertExhentaiLocalRead(gallery, cbz, space)
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))
	}

	@Test fun singleCbzPublicationDoesNotReplaceNormalOwnershipForAPrivateTask() = runBlocking {
		val gallery = offlineExhentaiGallery(812315L)
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		val normalReceipt = ExhentaiChapterOwnership.Receipt(normal, UUID.randomUUID())
		val privateReceipt = ExhentaiChapterOwnership.Receipt(privateSpace, UUID.randomUUID())
		val normalFile = writeGalleryFixture(gallery, false, byteArrayOf(1), DownloadFormat.SINGLE_CBZ, normalReceipt)
		val privateFile = writeGalleryFixture(gallery, false, byteArrayOf(2), DownloadFormat.SINGLE_CBZ,
			privateReceipt, destination = File(root, "private"))
		data.storeManga(gallery, replaceExisting = true, detailsFetched = true)
		val dao = db.getFavouriteDownloadIndexDao()
		val normalRow = FavouriteDownloadIndexEntity(gallery.id, normal.dbValue, normalFile.canonicalPath)
		val privateRow = FavouriteDownloadIndexEntity(gallery.id, privateSpace.dbValue, privateFile.canonicalPath)
		dao.upsert(listOf(normalRow, privateRow))
		val publication = checkNotNull(local.findExhentaiAtPath(
			gallery, privateFile, withDetails = true, space = privateSpace, request = privateReceipt.request,
		)).local
		assertEquals(gallery.id, publication.manga.id)
		ownershipIndex.emit(publication)

		assertEquals(normalRow, dao.findEntry(normal.dbValue, gallery.id))
		assertEquals(privateRow, dao.findEntry(privateSpace.dbValue, gallery.id))
		assertExhentaiLocalRead(gallery, normalFile, normal)
		assertExhentaiLocalRead(gallery, privateFile, privateSpace)
	}

	@Test fun singleCbzInAHistoricalSharedRootUsesTheReceiptAfterPrivateMoves() = runBlocking {
		val gallery = offlineExhentaiGallery(812316L)
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		prefs.edit(commit = true) { putStringSet("private_download_legacy_roots", setOf(root.path)) }
		val receipt = ExhentaiChapterOwnership.Receipt(normal, UUID.randomUUID())
		val cbz = writeGalleryFixture(gallery, false, byteArrayOf(1), DownloadFormat.SINGLE_CBZ, receipt)
		data.storeManga(gallery, replaceExisting = true, detailsFetched = true)
		val dao = db.getFavouriteDownloadIndexDao()
		val normalRow = FavouriteDownloadIndexEntity(gallery.id, normal.dbValue, cbz.canonicalPath)
		dao.upsert(normalRow)
		val publication = checkNotNull(local.findExhentaiAtPath(
			gallery, cbz, withDetails = true, space = normal, request = receipt.request,
		)).local
		ownershipIndex.emit(publication)
		assertNull(dao.findEntry(privateSpace.dbValue, gallery.id))

		// Earlier builds could already have inferred this stale row. The scoped receipt
		// proves which space may read the existing file without reassigning it.
		val staleRow = normalRow.copy(space = privateSpace.dbValue)
		dao.upsert(staleRow)
		assertExhentaiLocalRead(gallery, cbz, normal)
		assertNull(resolver.findSavedManga(gallery, privateSpace))
		assertEquals(staleRow, dao.findEntry(privateSpace.dbValue, gallery.id))

		val foreign = offlineExhentaiGallery(812317L)
		data.storeManga(foreign, replaceExisting = true, detailsFetched = true)
		dao.upsert(staleRow.copy(mangaId = foreign.id))
		assertNull(resolver.findSavedManga(gallery, normal))
	}

	@Test fun unownedFullTitleIsReadOnlyAndCompactOutsideExhentaiNeedsExactOwnership() = runBlocking {
		val gallery = offlineExhentaiGallery(812312L)
		val compact = chapterFile(folder("downloads/Offline gallery × Fixture"), "Chapter.cbz")
		val full = chapterFile(folder("downloads/ExHentai (OTHER)/${gallery.title}"), "Chapter.cbz")
		assertLocalCbzReadable(full)
		assertLocalCbzReadable(compact)
		assertExhentaiLocalRead(gallery, full, FavouriteSpace.NORMAL)
		assertTrue(runCatching { deleteLocal.deleteExhentaiCopy(gallery, FavouriteSpace.NORMAL, expectedFile = full) }
			.exceptionOrNull() is java.io.IOException)
		assertTrue(full.exists())
		assertTrue(full.delete())
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.NORMAL))
		// A persisted exact gallery+space ownership row restores read access, not delete authority.
		data.storeManga(gallery, replaceExisting = true, detailsFetched = true)
		db.getFavouriteDownloadIndexDao().upsert(
			FavouriteDownloadIndexEntity(gallery.id, FavouriteSpace.NORMAL.dbValue, compact.canonicalPath),
		)
		assertExhentaiLocalRead(gallery, compact, FavouriteSpace.NORMAL)
		assertTrue(runCatching { deleteLocal.deleteExhentaiCopy(gallery, FavouriteSpace.NORMAL, expectedFile = compact) }
			.exceptionOrNull() is java.io.IOException)
		assertTrue(compact.exists())
	}

	@Test fun replacingExhentaiArchiveAtSamePathRechecksCurrentArtifact() = runBlocking {
		val gallery = offlineExhentaiGallery(812303L)
		val space = FavouriteSpace.NORMAL
		data.storeManga(gallery, replaceExisting = true, detailsFetched = true)
		// The same physical destination can be shared by Normal and Private.
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, root.path) }
		val receipt = org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership.Receipt(
			space, java.util.UUID.randomUUID(),
		)
		val cbz = writeGalleryFixture(gallery, appendId = false, bytes = byteArrayOf(1, 2, 3), receipt = receipt)
		val ownership = FavouriteDownloadIndexEntity(gallery.id, space.dbValue, cbz.canonicalPath)
		val dao = db.getFavouriteDownloadIndexDao()
		dao.upsert(ownership)
		assertExhentaiLocalRead(gallery, cbz, null)
		assertExhentaiLocalRead(gallery, cbz, space)

		// Keep the folder, filename and recorded path. Change only the physical ZIP.
		val oldBytes = cbz.readBytes()
		chapterFile(checkNotNull(cbz.parentFile), cbz.name)
		assertFalse(oldBytes.contentEquals(cbz.readBytes()))
		assertExhentaiLocalRead(gallery, cbz, null)
		assertExhentaiLocalRead(gallery, cbz, space)
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))
		assertEquals(ownership, dao.findEntry(space.dbValue, gallery.id))

		// A replacement with a different gallery marker must invalidate the recorded path.
		ZipOutputStream(cbz.outputStream()).use { zip ->
			zip.setComment(org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership.comment(812304L))
			zip.putNextEntry(ZipEntry("other-gallery.jpg"))
			zip.write(byteArrayOf(4, 5, 6))
			zip.closeEntry()
		}
		val replacement = cbz.readBytes()
		assertNull(resolver.findSavedManga(gallery, null))
		assertNull(resolver.findSavedManga(gallery, space))
		assertFalse(deleteLocal.deleteExhentaiCopy(gallery, space, expectedFile = cbz))
		assertArrayEquals(replacement, cbz.readBytes())
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))
		assertEquals(ownership, dao.findEntry(space.dbValue, gallery.id))
	}

	@Test fun unmarkedExhentaiWithSharedActiveRootNeedsSpaceOwnership() = runBlocking {
		// Private follows Normal, so both lookups can see the same candidate path.
		prefs.edit(commit = true) { remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT) }
		assertOverlappingExhentaiRequiresOwnership(812307L, sharedActiveDestination = true)
	}

	@Test fun unmarkedExhentaiWithOverlappingHistoricalRootNeedsSpaceOwnership() = runBlocking {
		// Active destinations are distinct, but this copy is inside a Private historical root.
		prefs.edit(commit = true) {
			putStringSet("private_download_legacy_roots", setOf(root.path))
		}
		assertOverlappingExhentaiRequiresOwnership(812308L, sharedActiveDestination = false)
	}

	private suspend fun assertOverlappingExhentaiRequiresOwnership(gid: Long, sharedActiveDestination: Boolean) {
		val gallery = offlineExhentaiGallery(gid)
		val directory = folder("downloads/ExHentai (OTHER)/Offline gallery × Fixture")
		val cbz = chapterFile(directory, "Chapter.cbz")
		register(gallery, directory)
		val dao = db.getFavouriteDownloadIndexDao()
		// Path/title and a persisted Local alias are only discovery hints, never gallery proof.
		assertNull(local.findExhentaiAtPath(gallery, directory, withDetails = true))
		assertLocalCbzReadable(cbz)

		// Browse must not recover the same unowned file via the global Local index.
		assertNull(resolver.findSavedManga(gallery, null))
		// A matching Local alias and a readable archive do not establish space ownership.
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.NORMAL))
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))
		// Read-only Details can discover a valid CBZ in the active destination without
		// creating a space ownership row. A historical root must stay invisible.
		assertEquals(cbz.canonicalFile,
			resolver.findSavedManga(gallery, FavouriteSpace.NORMAL, forExhentaiDetails = true)?.file?.canonicalFile)
		if (sharedActiveDestination) {
			assertEquals(cbz.canonicalFile,
				resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE, forExhentaiDetails = true)?.file?.canonicalFile)
		} else {
			assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE, forExhentaiDetails = true))
		}
		assertTrue(dao.findEntries(listOf(gallery.id)).isEmpty())

		dao.upsert(FavouriteDownloadIndexEntity(gallery.id, FavouriteSpace.PRIVATE.dbValue, cbz.canonicalPath))
		// An ownership row does not override the active destination. A shared active
		// root may be read; an isolated Private root must not see the Normal CBZ.
		if (sharedActiveDestination) {
			assertExhentaiLocalRead(gallery, cbz, FavouriteSpace.PRIVATE)
		} else {
			assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))
		}
		assertNull(resolver.findSavedManga(gallery, null))
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.NORMAL))
		destinationStore.setRoot(FavouriteSpace.PRIVATE, root)
		assertExhentaiLocalRead(gallery, cbz, FavouriteSpace.PRIVATE)
		destinationStore.setRoot(FavouriteSpace.PRIVATE, File(root, "private"))
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))

		dao.delete(FavouriteSpace.PRIVATE.dbValue, gallery.id)
		dao.upsert(FavouriteDownloadIndexEntity(gallery.id, FavouriteSpace.NORMAL.dbValue, cbz.canonicalPath))
		assertExhentaiLocalRead(gallery, cbz, FavouriteSpace.NORMAL)
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))
	}

	@Test fun compareV1424IndexedFallbackWithCurrentExhentaiResolver() = runBlocking {
		val gallery = offlineExhentaiGallery(812306L)
		val chapter = requireNotNull(gallery.chapters).single()
		// Neither deterministic source paths nor legacy language buckets find this copy.
		// Both routes get the same bytes and the same persisted remote-to-local alias.
		val directory = folder("downloads/Archived/Offline gallery × Fixture")
		val cbz = chapterFile(directory, "Chapter.cbz")
		val bytes = cbz.readBytes()
		register(gallery, directory)
		assertEquals(directory, index.findIndexedPath(gallery.id)?.canonicalFile)
		assertTrue(db.getFavouriteDownloadIndexDao().findEntries(listOf(gallery.id)).isEmpty())
		assertEquals(org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership.Evidence.Unmarked,
			org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership.inspect(cbz))

		// Exercise the v1.4.24 index-hit branch using its unchanged chapter compatibility helpers.
		// This is not execution of the v1.4.24 APK or its complete resolver.
		val indexed = checkNotNull(index.get(gallery.id, withDetails = true))
		val migrated = index.linkMigratedDownloadChapters(gallery.id, indexed)
		val old = org.koitharu.kotatsu.local.data.LegacySplitChapterCompat.linkToRemote(gallery, migrated)
			?: LegacyChapterDownloadCompat.linkToRemote(gallery, migrated)
		val details = MangaDetails(gallery).copy(localManga = old)
		assertTrue(details.mapChapters(-1L, 0, chapter.branch, emptyList(), false, false)
			.any { it.chapter.id == chapter.id && it.isDownloaded })
		val offline = details.allChapters.single { it.id == chapter.id }
		assertEquals(LocalMangaSource, offline.source)
		assertTrue(local.getPages(offline).isNotEmpty())

		// The old local parser can read the archive, but the online resolver must not
		// turn an unverified indexed alias into evidence of gallery ownership.
		assertLocalCbzReadable(cbz)
		assertNull(local.findExhentaiAtPath(gallery, directory, withDetails = true))
		assertNull(resolver.findSavedManga(gallery, null))
		assertNull(resolver.findSavedManga(gallery, FavouriteSpace.PRIVATE))
		assertArrayEquals(bytes, cbz.readBytes())
	}

	private fun offlineExhentaiGallery(gid: Long): Manga = galleryFixture(gid).let { gallery ->
		gallery.copy(
			title = "[Circle (Artist)] Offline gallery × Fixture [Chinese] [Translation Group] [Digital]",
			chapters = listOf(requireNotNull(gallery.chapters).single().copy(branch = "Chinese", scanlator = null)),
		)
	}

	private suspend fun assertLocalCbzReadable(cbz: File) {
		val before = cbz.readBytes()
		val parsed = LocalMangaParser(cbz).getManga(withDetails = true)
		val chapter = checkNotNull(parsed.manga.chapters).single()
		assertEquals(LocalMangaSource, chapter.source)
		assertTrue("An XML-free imported CBZ must remain readable in Local", local.getPages(chapter).isNotEmpty())
		assertArrayEquals("Read-only discovery must not rewrite a CBZ", before, cbz.readBytes())
	}

	private suspend fun assertExhentaiLocalRead(gallery: Manga, cbz: File, space: FavouriteSpace?) {
		val bytes = cbz.readBytes()
		val directory = checkNotNull(cbz.parentFile)
		val entries = directory.list().orEmpty().toSet()
		val chapter = requireNotNull(gallery.chapters).single()
		val saved = checkNotNull(resolver.findSavedManga(gallery, space)) {
			"Resolver returned no local artifact for ${cbz.name} in $space"
		}
		assertEquals(cbz.canonicalFile, saved.file.canonicalFile)
		val details = MangaDetails(gallery).copy(localManga = saved)
		val rows = details.mapChapters(-1L, 0, chapter.branch, emptyList(), false, false)
		assertTrue("Details did not mark the gallery chapter as downloaded in $space",
			rows.any { it.chapter.id == chapter.id && it.isDownloaded })
		val readerChapter = details.allChapters.single { it.id == chapter.id }
		assertEquals(LocalMangaSource, readerChapter.source)
		assertEquals(cbz.canonicalFile, File(java.net.URI(readerChapter.url.substringBefore('#'))).canonicalFile)
		assertTrue("Local CBZ must provide pages without calling the extension", local.getPages(readerChapter).isNotEmpty())
		assertArrayEquals(bytes, cbz.readBytes())
		assertEquals(entries, directory.list().orEmpty().toSet())
	}

	@Test fun fullExhentaiTitleFindsLegacyFileOnlyWithinRequestedRoot() = runBlocking {
		val seed = remote()
		val source = MissingMangaSource(EhentaiSourceFamily.OFFICIAL_SOURCE_NAME)
		val gallery = "/g/210/token/"
		val chapter = seed.chapters!!.single().copy(title = "Chapter", source = source, url = gallery)
		val remote = seed.copy(
			title = "[Circle] Aaaa (29) [English]",
			source = source,
			url = gallery,
			publicUrl = "https://e-hentai.org$gallery",
			chapters = listOf(chapter),
		)
		// A missing installed parser has no Tsuki source directory metadata. Use the historical
		// direct layout for this offline fixture, without installing a plugin or fetching metadata.
		val legacyFolder = folder("downloads/Aaaa")
		val cbz = chapterFile(legacyFolder, "Chapter.cbz")
		val original = cbz.readBytes()
		// Legacy title cleanup provides candidate discovery, not gallery verification.
		assertLocalCbzReadable(cbz)
		assertNull(local.findSavedMangaInRoot(remote, root))
		assertNull(local.findSavedMangaInRoot(remote, File(root, "private")))
		assertArrayEquals(original, cbz.readBytes())
		assertEquals(setOf("Chapter.cbz"), legacyFolder.list().orEmpty().toSet())
	}

	@Test fun sameTitleExhentaiCopiesResolveByArtifactAndDeleteIndependently() = runBlocking {
		val a = galleryFixture(812310)
		val b = galleryFixture(812311)
		val first = writeGalleryFixture(a, false, byteArrayOf(11, 12))
		assertNull(local.findSavedMangaInRoot(b, root))
		val second = writeGalleryFixture(b, true, byteArrayOf(21, 22))
		assertEquals(first.parentFile, second.parentFile)
		assertEquals("Chapter.cbz", first.name)
		assertTrue(second.name.contains("812311"))
		val owner = db.getFavouriteDownloadIndexDao()
		val space = FavouriteSpace.NORMAL
		for ((manga, file) in listOf(a to first, b to second)) {
			data.storeManga(manga, replaceExisting = true, detailsFetched = true)
			owner.upsert(FavouriteDownloadIndexEntity(mangaId = manga.id, space = space.dbValue, path = file.canonicalPath))
			assertEquals(file.canonicalFile, local.findSavedMangaInRoot(manga, root)?.file?.canonicalFile)
			assertEquals(file.canonicalFile, resolver.findSavedManga(manga, space)?.file?.canonicalFile)
		}
		fun contents(file: File) = ZipFile(file).use { zip ->
			zip.getInputStream(zip.entries().nextElement()).use { it.readBytes() }
		}
		assertArrayEquals(byteArrayOf(21, 22), contents(second))
		assertTrue(deleteLocal.deleteExhentaiCopy(b, space, second))
		assertFalse(second.exists())
		assertArrayEquals(byteArrayOf(11, 12), contents(first))
		assertEquals(first.canonicalFile, resolver.findSavedManga(a, space)?.file?.canonicalFile)
		assertNull(local.findSavedMangaInRoot(b, root))
	}

	@Test fun recordedLegacyOwnershipBlocksAnotherGalleryFromBorrowingTheFile() = runBlocking {
		val a = galleryFixture(812320)
		val b = galleryFixture(812321)
		val directory = folder("downloads/Same title")
		val cbz = chapterFile(directory, "Chapter.cbz")
		val before = cbz.readBytes()
		// Neither gallery can borrow a title-only archive before ownership is recorded.
		assertLocalCbzReadable(cbz)
		assertNull(local.findSavedMangaInRoot(b, root))
		assertNull(local.findSavedMangaInRoot(a, root))
		data.storeManga(a, replaceExisting = true, detailsFetched = true)
		db.getFavouriteDownloadIndexDao().upsert(FavouriteDownloadIndexEntity(
			mangaId = a.id, space = FavouriteSpace.NORMAL.dbValue, path = directory.canonicalPath,
		))
		// An exact gallery+space directory row allows read-only recovery of the unique CBZ.
		assertEquals(cbz.canonicalFile, resolver.findSavedManga(a, FavouriteSpace.NORMAL)?.file?.canonicalFile)
		assertNull(local.findSavedMangaInRoot(b, root))
		assertNull(resolver.findSavedManga(b, FavouriteSpace.NORMAL))
		assertTrue(runCatching { deleteLocal.deleteExhentaiCopy(a, FavouriteSpace.NORMAL, expectedFile = cbz) }
			.exceptionOrNull() is java.io.IOException)
		assertArrayEquals(before, cbz.readBytes())
	}

	@Test fun plainExhentaiCopiesKeepIndependentPathsOnASharedRoot() = runBlocking {
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, root.path) }
		val a = galleryFixture(812330)
		val b = galleryFixture(812331)
		val first = writeGalleryFixture(a, false, byteArrayOf(31, 32))
		val second = writeGalleryFixture(b, false, byteArrayOf(41, 42))
		assertEquals("Chapter.cbz", first.name)
		assertEquals(first.name, second.name)
		assertNotEquals(first.parentFile, second.parentFile)
		val owners = db.getFavouriteDownloadIndexDao()
		for ((manga, space, file) in listOf(
			Triple(a, FavouriteSpace.NORMAL, first), Triple(b, FavouriteSpace.PRIVATE, second),
		)) {
			data.storeManga(manga, replaceExisting = true, detailsFetched = true)
			owners.upsert(FavouriteDownloadIndexEntity(mangaId = manga.id, space = space.dbValue, path = file.canonicalPath))
			val saved = resolver.findSavedManga(manga, space)
			assertEquals(file.canonicalFile, saved?.file?.canonicalFile)
			assertEquals(file.toUri().toString(), saved?.manga?.chapters?.single()?.url)
		}
		assertNull(resolver.findSavedManga(a, FavouriteSpace.PRIVATE))
		assertNull(resolver.findSavedManga(b, FavouriteSpace.NORMAL))
		val firstBytes = first.readBytes()
		assertTrue(deleteLocal.deleteExhentaiCopy(b, FavouriteSpace.PRIVATE, second))
		assertFalse(second.exists())
		assertArrayEquals(firstBytes, first.readBytes())
		assertEquals(first.canonicalPath, owners.findEntry(FavouriteSpace.NORMAL.dbValue, a.id)?.path)
	}

	@Test fun embeddedLegacyArchiveIdentityOverridesTheChapterBasename() = runBlocking {
		val a = galleryFixture(812350)
		val b = galleryFixture(812351)
		val single = writeGalleryFixture(a, false, byteArrayOf(71, 72), DownloadFormat.SINGLE_CBZ)
		val directory = folder("downloads/Same title")
		val legacy = File(directory, "Chapter.cbz")
		check(single.renameTo(legacy))
		val before = legacy.readBytes()
		assertNull(local.findSavedMangaInRoot(b, root))
		assertEquals(legacy.canonicalFile, local.findSavedMangaInRoot(a, root)?.file?.canonicalFile)
		assertArrayEquals(before, legacy.readBytes())
	}

	@Test fun publishedPlainExhentaiArchiveIsRecoveredWithoutAnAlias() = runBlocking {
		val a = galleryFixture(812340)
		val b = galleryFixture(812341)
		val first = writeGalleryFixture(a, false, byteArrayOf(51, 52))
		val second = writeGalleryFixture(b, false, byteArrayOf(61, 62))
		assertNotEquals(first.parentFile, second.parentFile)
		val recovered = local.findSavedMangaInRoot(b, root)
		assertEquals(second.canonicalFile, recovered?.file?.canonicalFile)
		java.util.zip.ZipFile(checkNotNull(recovered).file).use { zip ->
			assertArrayEquals(byteArrayOf(61, 62), zip.getInputStream(zip.entries().nextElement()).use { it.readBytes() })
		}
		assertNull(local.findSavedMangaInRoot(galleryFixture(812342), root))
	}

	@Test fun sharedRootRecoveryUsesTheArchiveReceiptNotThePath() = runBlocking {
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, root.path) }
		val manga = galleryFixture(812360)
		val request = java.util.UUID.randomUUID()
		val receipt = org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership.Receipt(FavouriteSpace.PRIVATE, request)
		val bytes = byteArrayOf(81, 82)
		val file = writeGalleryFixture(manga, false, bytes, receipt = receipt)
		assertNull(db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.PRIVATE.dbValue, manga.id))
		assertNull(resolver.findSavedManga(manga, FavouriteSpace.NORMAL))
		assertEquals(file.canonicalFile, resolver.findSavedManga(manga, FavouriteSpace.PRIVATE)?.file?.canonicalFile)
		assertNull(local.findExhentaiInRoots(manga, listOf(root), false, FavouriteSpace.PRIVATE, java.util.UUID.randomUUID()))
		val recovered = local.findExhentaiInRoots(manga, listOf(root), false, FavouriteSpace.PRIVATE, request)
		assertEquals(file.canonicalFile, recovered?.file?.canonicalFile)
		ZipFile(checkNotNull(recovered).file).use { zip ->
			assertArrayEquals(bytes, zip.getInputStream(zip.entries().nextElement()).use { it.readBytes() })
		}
	}

	@Test fun staleExhentaiTaskCannotDeleteAnArchiveAtAReusedPath() = runBlocking {
		val manga = galleryFixture(812370)
		val space = FavouriteSpace.NORMAL
		val oldRequest = java.util.UUID.randomUUID()
		val newRequest = java.util.UUID.randomUUID()
		fun receipt(id: java.util.UUID) =
			org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership.Receipt(space, id)
		val old = writeGalleryFixture(manga, false, byteArrayOf(91), receipt = receipt(oldRequest))
		check(old.delete())
		check(old.parentFile?.delete() == true)
		val replacement = writeGalleryFixture(manga, false, byteArrayOf(92), receipt = receipt(newRequest))
		assertEquals(old.canonicalFile, replacement.canonicalFile)
		data.storeManga(manga, replaceExisting = true, detailsFetched = true)
		val dao = db.getFavouriteDownloadIndexDao()
		dao.upsert(FavouriteDownloadIndexEntity(mangaId = manga.id, space = space.dbValue, path = replacement.canonicalPath))
		val before = replacement.readBytes()
		val failure = runCatching {
			deleteLocal.deleteOwnedDownloadAtRoot(manga, root, space, old, oldRequest)
		}.exceptionOrNull()
		assertTrue(failure is java.io.IOException)
		assertArrayEquals(before, replacement.readBytes())
		assertEquals(replacement.canonicalPath, dao.findEntry(space.dbValue, manga.id)?.path)
		deleteLocal.deleteOwnedDownloadAtRoot(manga, root, space, replacement, newRequest)
		assertFalse(replacement.exists())
	}

	@Test fun exhentaiReservationCannotReplaceAFileCreatedAfterReservation() {
		val directory = folder("reservations")
		val victim = byteArrayOf(3, 4, 5)
		org.koitharu.kotatsu.local.data.output.ExhentaiNewArchive.reserve(directory, "Gallery", "Chapter.cbz", false).use {
			it.staging.writeBytes(byteArrayOf(1, 2))
			it.target.writeBytes(victim)
			assertTrue(runCatching { it.commit() }.isFailure)
			assertArrayEquals(victim, it.target.readBytes())
		}
		assertEquals(setOf("Chapter.cbz"), File(directory, "Gallery").list().orEmpty().toSet())
	}

	private fun galleryFixture(gid: Long): Manga {
		val url = "https://exhentai.org/g/$gid/token/"
		val source = MissingMangaSource(EhentaiSourceFamily.OFFICIAL_SOURCE_NAME)
		return SampleData.manga.copy(id = gid, title = "Same title", url = url, publicUrl = url, source = source,
			chapters = listOf(SampleData.chapter.copy(id = gid + 1000000, title = "Chapter", url = url, source = source)))
	}

	private suspend fun writeGalleryFixture(
		manga: Manga,
		appendId: Boolean,
		bytes: ByteArray,
		format: DownloadFormat = DownloadFormat.MULTIPLE_CBZ,
		receipt: org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership.Receipt? = null,
			destination: File = root,
	): File {
		val page = File(root, "fixture.jpg").apply { writeBytes(bytes) }
		val output = LocalMangaOutput.createExhentaiArchive(destination, manga, format, appendId, receipt)
		try {
			val chapter = requireNotNull(manga.chapters).single()
			output.addPage(IndexedValue(0, chapter), page, 0, org.koitharu.kotatsu.core.util.MimeTypes.getMimeTypeFromExtension(page.name))
			output.flushChapter(chapter)
			output.finish()
			return checkNotNull(output.committedFile)
		} finally {
			output.close()
			page.delete()
		}
	}

	private fun remote(): Manga {
		val source = MissingMangaSource("MAINTENANCE_TEST")
		ids += 950_010L
		return SampleData.manga.copy(id = 950_010L, title = "Maintenance", source = source,
			chapters = listOf(SampleData.chapter.copy(id = 101, title = "Chapter 1", number = 1f, scanlator = null, branch = null, source = source, url = "https://example.invalid/chapter/1")))
	}
	private fun folder(path: String) = File(root, path).canonicalFile.apply { check(mkdirs() || isDirectory) }
	private fun chapterFile(folder: File, name: String): File = File(folder, name).apply {
		ZipOutputStream(outputStream()).use { zip -> zip.putNextEntry(ZipEntry("1.jpg")); zip.write(byteArrayOf(1, 2, 3)); zip.closeEntry() }
	}
	private suspend fun register(remote: Manga, folder: File) {
		data.storeManga(remote, replaceExisting = true, detailsFetched = true)
		val physical = LocalMangaParser(folder, true).getManga(true)
		ids += physical.manga.id
		index.registerDownloadAlias(remote.id, physical.manga.id, folder)
	}
	private fun result(file: File) = maintenance.state.value.result!!.items.single { it.path == file.canonicalPath }
}

/** Only populates WorkManager terminal history; never runs a real download. */
class RemovalHistoryFixtureWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
	override suspend fun doWork(): Result = Result.success(inputData)
}
