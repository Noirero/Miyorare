package org.koitharu.kotatsu.download.ui.worker

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import dagger.Reusable
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import org.koitharu.kotatsu.core.network.vpn.VpnNetwork
import org.koitharu.kotatsu.core.network.vpn.transfer
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.internal.closeQuietly
import okio.IOException
import okio.buffer
import okio.sink
import okio.use
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.image.BitmapDecoderCompat
import org.koitharu.kotatsu.core.model.ids
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.core.network.imageproxy.ImageProxyInterceptor
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.Throttler
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.core.util.ext.awaitFinishedWorkInfosByTag
import org.koitharu.kotatsu.core.util.ext.awaitUpdateWork
import org.koitharu.kotatsu.core.util.ext.awaitWorkInfosByTag
import org.koitharu.kotatsu.core.util.ext.deleteAwait
import org.koitharu.kotatsu.core.util.ext.deleteWork
import org.koitharu.kotatsu.core.util.ext.deleteWorks
import org.koitharu.kotatsu.core.util.ext.ensureSuccess
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.getWorkInputData
import org.koitharu.kotatsu.core.util.ext.getWorkSpec
import org.koitharu.kotatsu.core.util.ext.readWorkSpecInputs
import org.koitharu.kotatsu.core.util.ext.openSource
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toFileOrNull
import org.koitharu.kotatsu.core.util.ext.toMimeType
import org.koitharu.kotatsu.core.util.ext.toMimeTypeOrNull
import org.koitharu.kotatsu.core.util.ext.withTicker
import org.koitharu.kotatsu.core.util.ext.writeAllCancellable
import org.koitharu.kotatsu.core.util.progress.RealtimeEtaEstimator
import org.koitharu.kotatsu.download.domain.ChapterPublications
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.domain.DownloadPhase
import org.koitharu.kotatsu.download.domain.DownloadProgress
import org.koitharu.kotatsu.download.domain.DownloadObservation
import org.koitharu.kotatsu.download.domain.DownloadState
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.downloadAddition
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.ExhentaiDownloadedCopy
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageCache
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.PageCache
import org.koitharu.kotatsu.local.data.findSavedMangaInRoot
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.mihon.getResumableImageStream
import org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.util.ifNullOrEmpty
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.domain.PageLoader
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import org.koitharu.kotatsu.core.diagnostics.DownloadEvent
import org.koitharu.kotatsu.local.data.output.LocalMangaZipOutput

@HiltWorker
class DownloadWorker @AssistedInject constructor(
	@Assisted appContext: Context,
	@Assisted params: WorkerParameters,
	@MangaHttpClient private val okHttp: OkHttpClient,
	@PageCache private val cache: LocalStorageCache,
	private val database: MangaDatabase,
	private val localMangaRepository: LocalMangaRepository,
	private val destinationStore: DownloadDestinationStore,
	private val mangaLock: MangaLock,
	private val mangaDataRepository: MangaDataRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val settings: AppSettings,
	private val performanceSettings: DownloadPerformanceSettings,
	private val concurrencyController: DownloadConcurrencyController,
	@LocalStorageChanges private val localStorageChanges: MutableSharedFlow<LocalManga?>,
	private val slowdownDispatcher: DownloadSlowdownDispatcher,
	private val imageProxyInterceptor: ImageProxyInterceptor,
	notificationFactoryFactory: DownloadNotificationFactory.Factory,
) : CoroutineWorker(appContext, params) {

	private val task = DownloadTask(params.inputData)
	private val notificationFactory = notificationFactoryFactory.create(uuid = params.id, space = task.favouriteSpace, isSilent = task.isSilent)
	private val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

	@Volatile
	private var lastPublishedState: DownloadState? = null
	private val currentState: DownloadState
		get() = checkNotNull(lastPublishedState)

	private val etaEstimator = RealtimeEtaEstimator()
	private val notificationThrottler = Throttler(150)
	private val statePublishMutex = Mutex()
	private val tempFiles = DownloadTempFiles()

	private var committedExhentaiPath: String? = null

	override suspend fun doWork(): Result {
		DownloadObservation.start(id, runAttemptCount)
		setForeground(getForegroundInfo())
		observeDownload { "foreground_ready" }
		// Register pause controls immediately after the foreground card becomes visible. Previously the
		// receiver was installed only after a chapter-bearing DB lookup and privacy setup, leaving a
		// startup window where tapping Pause in the notification could be lost.
		val pausingHandle = PausingHandle()
		if (DownloadPauseStore.getPaused(applicationContext, id) ?: task.isPaused) {
			pausingHandle.pause()
		}
		val pausingReceiver = PausingReceiver(id, pausingHandle)
		ContextCompat.registerReceiver(
			applicationContext,
			pausingReceiver,
			PausingReceiver.createIntentFilter(id),
			ContextCompat.RECEIVER_NOT_EXPORTED,
		)
		observeDownload { "metadata_begin" }
		val manga = mangaDataRepository.findMangaById(task.mangaId, withChapters = true) ?: run {
			observeDownload { "worker_result=missing_metadata" }
			DownloadPauseStore.clear(applicationContext, id)
			runCatching { applicationContext.unregisterReceiver(pausingReceiver) }
			return Result.failure()
		}
		observeDownload { "metadata_end" }
		val privacyRefreshJob = CoroutineScope(currentCoroutineContext()).launch {
			launch {
				database.getPrivateFavouritesDao()
					.observePrivateOnly(manga.id)
					.distinctUntilChanged()
					.collect { refreshNotificationForPrivacy() }
			}
			launch {
				settings.observe(AppSettings.KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS)
					.drop(1)
					.collect { refreshNotificationForPrivacy() }
			}
		}
		publishState(DownloadState(manga = manga, isIndeterminate = true, isPaused = pausingHandle.isPaused || VpnNetwork.gate.status.value.pauseTransfers))
		return try {
			withContext(pausingHandle) {
				val pauseStateJob = launch {
					pausingHandle.pauseState.drop(1).combine(VpnNetwork.gate.status) { manual, status ->
						manual || status.pauseTransfers
					}.distinctUntilChanged().collect { paused ->
						publishState(
							currentState.copy(
								isPaused = paused,
								eta = if (paused) -1L else currentState.eta,
								isStuck = if (paused) false else currentState.isStuck,
							),
						)
					}
				}
				try {
					observeDownload { "permit_wait" }
					concurrencyController.withPermit(performanceSettings.parallelSourceLimit) {
						observeDownload { "permit_acquired" }
						checkIsPaused()
						downloadMangaImpl(manga, task)
					}
				} finally {
					pauseStateJob.cancel()
				}
			}
			clearResumeMangaDir(manga.id)
			// Resume-cache housekeeping must never delay the first page request. Clean it only after
			// this download has finished its user-visible transfer.
			pruneResumeCache()
			DownloadPauseStore.clear(applicationContext, id)
			val state = currentState.toWorkData()
			observeDownload { "worker_result=success" }
			val receipt = committedExhentaiPath
			Result.success(if (receipt == null) state else androidx.work.Data.Builder()
				.putAll(state).putString(EXHENTAI_COMMITTED_PATH, receipt).build())
		} catch (_: CancellationException) {
			observeDownload { "worker_result=cancelled" }
			withContext(NonCancellable) {
				val notification = notificationFactory.create(currentState.copy(isStopped = true))
				notificationManager.notify(id.hashCode(), notification)
			}
			Result.failure(currentState.copy(eta = -1L, isStuck = false).toWorkData())
		} catch (e: Exception) {
			observeDownload { "worker_result=failure" }
			e.printStackTraceDebug()
			DownloadPauseStore.clear(applicationContext, id)
			Result.failure(
				currentState.copy(
					error = e,
					errorMessage = e.getDisplayMessage(applicationContext.resources),
					eta = -1L,
					isStuck = false,
				).toWorkData(),
			)
		} finally {
			privacyRefreshJob.cancelAndJoin()
			runCatching { applicationContext.unregisterReceiver(pausingReceiver) }
			notificationManager.cancel(id.hashCode())
		}
	}

	override suspend fun getForegroundInfo(): ForegroundInfo {
		val initialState = lastPublishedState ?: mangaDataRepository
			.findMangaById(task.mangaId, withChapters = false)
			?.let { manga ->
				DownloadState(
					manga = manga,
					isIndeterminate = true,
					isPaused = VpnNetwork.gate.status.value.pauseTransfers ||
						(DownloadPauseStore.getPaused(applicationContext, id) ?: task.isPaused),
				).also { lastPublishedState = it }
			}
		val notification = notificationFactory.create(initialState)
		return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
			ForegroundInfo(
				id.hashCode(),
				notification,
				ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
			)
		} else {
			ForegroundInfo(id.hashCode(), notification)
		}
	}

	private suspend fun downloadMangaImpl(subject: Manga, task: DownloadTask) {
		var manga = subject
		val diagnostic = DownloadObservation.exportFor(task) { isPublicForDiagnostics(subject.id) }
		var expectedArchivePages = 0
		observeDownload { "manga_lock_wait" }
		mangaLock.withLock(manga) {
			observeDownload { "root_begin" }
			val requestedRoot = task.destination ?: destinationStore.effectiveRoot(task.favouriteSpace)
			val destination = localMangaRepository.getOutputDir(manga, requestedRoot)
			checkNotNull(destination) { applicationContext.getString(R.string.cannot_find_available_storage) }
			if (task.favouriteSpace == FavouriteSpace.PRIVATE) destinationStore.invalidateUnusedFallback()
			check(destinationStore.effectiveRoot(task.favouriteSpace)?.canonicalFile == destination.canonicalFile &&
				destinationStore.physicalBoundary(task.favouriteSpace)?.allowsFile(destination, owned = true) == true) {
				applicationContext.getString(R.string.cannot_find_available_storage)
			}
			observeDownload { "root_end" }
			var output: LocalMangaOutput? = null
			var isCompleted = false
			var isExhentai = false
			try {
				if (manga.isLocal) {
					manga = localMangaRepository.getRemoteManga(manga)
						?: error("Cannot obtain remote manga instance")
				}
				isExhentai = ExhentaiDownloadedCopy.isOfficial(manga)
				if (isExhentai && runAttemptCount > 0) {
					val recovered = localMangaRepository.findExhentaiInRoots(
						manga, listOf(destination), withDetails = false, space = task.favouriteSpace, request = id,
					)
					if (recovered != null) {
						withContext(NonCancellable) {
							registerExhentaiArtifact(manga, task, recovered.file)
							committedExhentaiPath = recovered.file.canonicalPath
						}
						publishState(currentState.copy(localManga = recovered, totalChapters = 1, downloadedChapters = 1,
							isIndeterminate = false, isFinalizing = false))
						isCompleted = true
						return@withLock
					}
				}
				if (isExhentai && !task.downloadSeparateCopy && !manga.chapters.isNullOrEmpty() &&
					publishExistingExhentaiCopy(manga, destination, task)) {
					isCompleted = true
					return@withLock
				}
				val repo = mangaRepositoryFactory.create(manga.source)
				val mangaDetails = if (manga.chapters.isNullOrEmpty() || manga.description.isNullOrEmpty()) {
					observeDownload { "details_begin" }
					networkRead { repo.getDetails(manga) }.also { observeDownload { "details_end" } }
				} else {
					observeDownload { "details_cached" }
					manga
				}
				val format = task.format ?: settings.preferredDownloadFormat
				val chaptersToSkip = if (isExhentai) mutableSetOf<Long>() else getDoneChapters(mangaDetails, destination).toMutableSet()
				if (isExhentai && task.downloadSeparateCopy) {
					check(org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily.galleryId(mangaDetails.publicUrl, mangaDetails.url)?.let { it > 0 } == true) {
						"Cannot identify the ExHentai gallery for a separate copy"
					}
				}
				if (isExhentai && !task.downloadSeparateCopy && mangaDetails !== manga &&
					publishExistingExhentaiCopy(mangaDetails, destination, task)) {
					isCompleted = true
					return@withLock
				}
				output = if (isExhentai) {
					// Keep the reservation reachable by finally even if cancellation occurs on the IO return.
					withContext(NonCancellable) {
						LocalMangaOutput.createExhentaiArchive(
							destination, mangaDetails, format, task.appendGalleryIdToChapterFile,
							org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership.Receipt(task.favouriteSpace, id),
						)
					}
				} else {
					LocalMangaOutput.getOrCreate(destination, mangaDetails, format) { target ->
						checkDestination(task, target, preparing = true)
					}
				}
				if (!isExhentai) checkDestination(task, output.rootFile)
				if (isExhentai) currentCoroutineContext().ensureActive()
				val coverUrl = mangaDetails.largeCoverUrl.ifNullOrEmpty { mangaDetails.coverUrl }
				if (!coverUrl.isNullOrEmpty()) {
					observeDownload { "cover_begin" }
					networkRead { downloadFile(coverUrl, destination, repo) }.let { file ->
						output.addCover(file, getMediaType(coverUrl, file))
						file.deleteAwait()
					}
					observeDownload { "cover_end" }
				}
				val chapters = getChapters(mangaDetails, task)
				// Resolve page lists before transferring images so the progress denominator is stable.
				// The previous chapterCount * activeChapterPages formula changed max whenever chapter
				// lengths differed, which made the bar jump and reach near-100% far too early.
				val pagesByChapterId = LinkedHashMap<Long, List<MangaPage>>(chapters.size)
				var resolvedTotalPages = 0
				val resolutionStartedAt = SystemClock.elapsedRealtime()
				var resolutionBudgetExceeded = false
				for ((chapterIndex, chapter) in chapters.withIndex()) {
					if (resolvedTotalPages > 0 && SystemClock.elapsedRealtime() - resolutionStartedAt >= BATCH_RESOLUTION_BUDGET_MS) {
						resolutionBudgetExceeded = true
						break
					}
					checkIsPaused()
					if (chapter.value.id in chaptersToSkip) continue
					// Page-list resolution can be slow on remote sources. Publish the chapter being
					// resolved with ETA disabled so a batch never looks frozen while runFailsafe retries.
					publishState(
						currentState.copy(
							totalChapters = chapters.size,
							currentChapter = chapterIndex,
							overallTotalPages = resolvedTotalPages,
							isIndeterminate = resolvedTotalPages == 0,
							isFinalizing = false,
							phase = DownloadPhase.RESOLVING,
							phaseChapter = chapterIndex + 1,
							requestedChapters = chapters.size,
							retryAttempt = 0,
							eta = -1L,
							isStuck = false,
						),
					)
					observeDownload { "pages_begin chapter=${chapterIndex + 1}" }
					val resolvedPages = runFailsafe { repo.getPages(chapter.value) }
					observeDownload { "pages_end chapter=${chapterIndex + 1} count=${resolvedPages?.size ?: -1}" }
					if (resolvedPages == null) continue
					if (resolvedPages.isEmpty()) {
						clearResumeChapterDir(mangaDetails.id, chapter.value.id)
						continue
					}
					pagesByChapterId[chapter.value.id] = resolvedPages
					resolvedTotalPages += resolvedPages.size
					// Expose a useful 0/N denominator immediately after every resolved chapter.
					// N is refined monotonically as more chapters resolve; image transfer still uses
					// the final total below, preserving #441's heterogeneous-chapter accounting.
					publishState(
						currentState.copy(
							totalChapters = chapters.size,
							currentChapter = chapterIndex,
							totalPages = resolvedPages.size,
							overallTotalPages = resolvedTotalPages,
							completedPagesBeforeChapter = 0,
							currentPage = 0,
							isIndeterminate = false,
							isFinalizing = false,
							phase = DownloadPhase.RESOLVING,
							phaseChapter = chapterIndex + 1,
							retryAttempt = 0,
							eta = -1L,
							isStuck = false,
						),
					)
				}
				var overallTotalPages = resolvedTotalPages
				var completedProgressPages = 0
				var completedRequestedChapters = 0
				for ((chapterIndex, chapter) in chapters.withIndex()) {
					checkIsPaused()
					if (chaptersToSkip.remove(chapter.value.id)) {
						completedRequestedChapters++
						clearResumeChapterDir(mangaDetails.id, chapter.value.id)
						publishState(currentState.copy(downloadedChapters = currentState.downloadedChapters + 1))
						continue
					}
					var pages = pagesByChapterId[chapter.value.id]
					if (pages == null && resolutionBudgetExceeded) {
						// The eager resolution budget expired. Resume the old responsive behaviour:
						// resolve the next chapter only when we reach it, then immediately transfer it.
						publishState(
							currentState.copy(
								phase = DownloadPhase.RESOLVING,
								phaseChapter = chapterIndex + 1,
								requestedChapters = chapters.size,
								retryAttempt = 0,
								eta = -1L,
								isStuck = false,
							),
						)
						observeDownload { "pages_begin chapter=${chapterIndex + 1}" }
						pages = runFailsafe { repo.getPages(chapter.value) }
						observeDownload { "pages_end chapter=${chapterIndex + 1} count=${pages?.size ?: -1}" }
						if (pages == null) continue
						if (pages.isEmpty()) {
							clearResumeChapterDir(mangaDetails.id, chapter.value.id)
							continue
						}
						pagesByChapterId[chapter.value.id] = pages
						overallTotalPages += pages.size
					}
					pages ?: continue
					if (diagnostic?.active == true &&
						isPublicForDiagnostics(mangaDetails.id)
					) {
						diagnostic.record(DownloadEvent.PAGES_RESOLVED, pages.size, pages.size)
					}
					val resumeDir = getResumeChapterDir(mangaDetails.id, chapter.value.id)
					val downloadedPages = arrayOfNulls<DownloadedPage>(pages.size)
					val pageCounter = AtomicInteger(0)
					// Publish 0/N as soon as the source returns its page list. Previously Downloads stayed
					// indeterminate until the first image finished, which looked like the worker had not started.
					publishState(
						currentState.copy(
							totalChapters = chapters.size,
							currentChapter = chapterIndex,
							totalPages = pages.size,
							overallTotalPages = overallTotalPages,
							completedPagesBeforeChapter = completedProgressPages,
							currentPage = 0,
							isIndeterminate = false,
							isFinalizing = false,
							phase = DownloadPhase.DOWNLOADING,
							phaseChapter = chapterIndex + 1,
							retryAttempt = 0,
							eta = -1L,
							isStuck = false,
						),
					)
					observeDownload { "transfer_begin chapter=${chapterIndex + 1} pages=${pages.size}" }
					channelFlow {
						val semaphore = Semaphore(performanceSettings.parallelPageLimit)
						for ((pageIndex, page) in pages.withIndex()) {
							checkIsPaused()
							launch {
								val downloadedPage = semaphore.withPermit {
									runFailsafe {
										val url = repo.getPageUrl(page)
										val cachedFile = cache[url]
										if (cachedFile != null) {
											DownloadedPage(url, cachedFile, getMediaType(url, cachedFile))
										} else {
											val file = downloadFile(
												url = url,
												destination = resumeDir,
												repo = repo,
												page = page,
												resumeKey = buildResumeKey(pageIndex, page),
											)
											DownloadedPage(url, file, getMediaType(url, file))
										}
									}
								}
								if (downloadedPage != null) {
									// Release the network permit before serialized archive I/O. Otherwise a slow
									// CBZ/EPUB write occupies a download slot and makes parallel downloads stall.
									// Materialize each successful page while downloads are still flowing. Waiting
									// until N/N to copy every page into the CBZ created a second full I/O pass
									// that looked like the old "stuck at 100%" behaviour on device.
									checkNotNull(output).addPage(
											chapter = chapter,
											file = downloadedPage.file,
											pageNumber = pageIndex,
											type = downloadedPage.type,
										)
									downloadedPages[pageIndex] = downloadedPage
									// Progress is success-based and now also means the page is already inside
										// the temporary chapter archive, not merely present in the resume cache.
									send(pageIndex)
								}
							}
						}
					}.map {
						DownloadProgress(
							totalChapters = chapters.size,
							currentChapter = chapterIndex,
							totalPages = pages.size,
							currentPage = pageCounter.incrementAndGet(),
						)
					}.withTicker(500L, TimeUnit.MILLISECONDS).collect { progress ->
						publishState(
							currentState.copy(
								totalChapters = progress.totalChapters,
								currentChapter = progress.currentChapter,
								totalPages = progress.totalPages,
								overallTotalPages = overallTotalPages,
								completedPagesBeforeChapter = completedProgressPages,
								currentPage = progress.currentPage,
								isIndeterminate = false,
								isFinalizing = false,
								eta = etaEstimator.getEta(),
								isStuck = etaEstimator.isStuck(),
							),
						)
					}

					observeDownload { "transfer_end chapter=${chapterIndex + 1} written=${pageCounter.get()}" }
					if (diagnostic?.active == true &&
						isPublicForDiagnostics(mangaDetails.id)
					) {
						diagnostic.record(DownloadEvent.TRANSFER_FINISHED, pages.size, pageCounter.get())
					}
					if (downloadedPages.any { it == null }) {
						// Successful pages may already be inside a temporary archive. Explicitly discard
						// the chapter so finish() can never publish a partial CBZ as complete.
						output.discardChapter(chapter.value)
						clearResumeChapterDir(mangaDetails.id, chapter.value.id)
						completedProgressPages += pages.size
						continue
					}
					// The page counter already represents pages materialized into the temporary CBZ.
					// Keep N/N determinate while the chapter stream is closed/renamed instead of flashing
					// a separate Processing state between every chapter.
					publishState(
						currentState.copy(
							totalPages = pages.size,
							currentPage = pages.size,
							isIndeterminate = false,
							isFinalizing = false,
							eta = -1L,
							isStuck = false,
						),
					)
					if (!isExhentai) checkDestination(task, output.rootFile)
					val accounting = accountStagedChapter(output.flushChapter(chapter.value))
					// Completion means every requested page is staged. SINGLE_CBZ/EPUB intentionally
					// return false until finish(), so flushChapter() is not a success/failure signal.
					if (accounting.requestedChapterCompleted) {
						completedRequestedChapters++
						if (diagnostic != null) expectedArchivePages += pages.size
					}
					if (accounting.durableArtifactAvailable && !isExhentai) {
						recordDownloadOwnership(mangaDetails.id, task, output.rootFile)
					}
					clearResumeChapterDir(mangaDetails.id, chapter.value.id)
					completedProgressPages += pages.size
					publishState(
						currentState.copy(
							downloadedChapters = currentState.downloadedChapters + 1,
							isFinalizing = false,
						),
					)
				}
				check(completedRequestedChapters > 0) {
					"No requested chapter produced a downloadable artifact"
				}
				publishState(currentState.copy(isIndeterminate = true, isFinalizing = true, phase = DownloadPhase.FINALIZING, retryAttempt = 0, eta = -1L, isStuck = false))
				observeDownload { "finalize_begin" }
				if (!isExhentai) checkDestination(task, output.rootFile)
				output.mergeWithExisting()
				if (!isExhentai) checkDestination(task, output.rootFile)
				output.finish()
				observeDownload { "output_finish_return" }
				val localManga = if (isExhentai) {
					withContext(NonCancellable) {
						registerExhentaiArtifact(mangaDetails, task, checkNotNull(output.committedFile)).also {
							committedExhentaiPath = it.file.canonicalPath
						}
					}
				} else {
					recordDownloadOwnership(mangaDetails.id, task, output.rootFile)
					val localManga = LocalMangaParser(output.rootFile).getManga(withDetails = false)
					localMangaRepository.rememberDownloadedIdentity(mangaDetails, localManga)
					if (task.chaptersIds?.size == 1) publishedDirectory?.let {
						ChapterPublications.publish(mangaDetails.id, task.favouriteSpace, localManga, it)
					}
					localStorageChanges.emit(localManga)
					localManga
				}
				observeDownload { "artifact_indexed chapters=$completedRequestedChapters" }
				if (diagnostic?.active == true &&
					isPublicForDiagnostics(mangaDetails.id)
				) {
					diagnostic.record(DownloadEvent.ARCHIVE_INDEXED, expectedArchivePages, -1)
					val archive = output as? LocalMangaZipOutput
					if (isExhentai && archive != null) {
						val actual = runCatchingCancellable { archive.readCommittedPageCount() }.getOrNull()
						diagnostic.archiveCount(expectedArchivePages, actual)
					}
				}
				publishState(
					currentState.copy(
						localManga = localManga,
						downloadedChapters = completedRequestedChapters,
						isFinalizing = false,
						eta = -1L,
						isStuck = false,
					),
				)
				isCompleted = true
			} catch (e: Exception) {
				if (e !is CancellationException) {
					publishState(
						currentState.copy(error = e, errorMessage = e.getDisplayMessage(applicationContext.resources)),
					)
				}
				throw e
			} finally {
				withContext(NonCancellable) {
					publishedDirectory?.let { runCatching { android.system.Os.close(it) } }
					publishedDirectory = null
					runCatchingCancellable {
						output?.let {
							if (!isExhentai) checkDestination(task, it.rootFile)
							it.cleanup()
						}
					}.onFailure(Throwable::printStackTraceDebug)
					output?.closeQuietly()
					val committed = output?.committedFile
					if (!isCompleted && isExhentai && committed != null) {
						runCatchingCancellable { registerExhentaiArtifact(manga, task, committed) }
							.onFailure(Throwable::printStackTraceDebug)
					} else if (!isCompleted && !isExhentai && output != null && output.rootFile.exists()) {
						runCatchingCancellable {
							checkDestination(task, output.rootFile)
							val owner = database.getFavouriteDownloadIndexDao().findEntry(task.favouriteSpace.dbValue, manga.id)
							if (owner?.path != output.rootFile.canonicalPath) return@runCatchingCancellable
							val localManga = LocalMangaParser(output.rootFile).getManga(withDetails = false)
							// mangaDetails is scoped to the try block; the resolved remote seed keeps the same
							// stable manga id and is sufficient for identity recovery during cleanup.
							localMangaRepository.rememberDownloadedIdentity(manga, localManga)
							localStorageChanges.emit(localManga)
						}.onFailure(Throwable::printStackTraceDebug)
					}
					// The destination can be shared by active workers, including their archive staging.
					// Cover transfer failures/cancellation must clean only this worker's scratch files.
					withContext(Dispatchers.IO) {
						runCatchingCancellable { tempFiles.close() }.onFailure(Throwable::printStackTraceDebug)
					}
				}
			}
		}
	}

	private suspend fun registerExhentaiArtifact(manga: Manga, task: DownloadTask, file: File): LocalManga =
		registerCommittedExhentaiArtifact(
			manga, task, file, id, database, localMangaRepository, localStorageChanges,
		)

	private suspend fun publishExistingExhentaiCopy(manga: Manga, destination: File, task: DownloadTask): Boolean {
		val saved = findCompletedExhentaiCopy(manga, destination, task.favouriteSpace) ?: return false
		val requested = getChapters(manga, task)
		val savedIds = saved.manga.chapters.orEmpty().mapTo(HashSet()) { it.id }
		if (requested.isEmpty() || requested.any { it.value.id !in savedIds }) return false
		publishState(currentState.copy(
			localManga = saved,
			totalChapters = requested.size,
			downloadedChapters = requested.size,
			isIndeterminate = false,
			isFinalizing = false,
		))
		localMangaRepository.publishExhentaiDownload(manga.id, task.favouriteSpace, saved)
		return true
	}

	private suspend fun findCompletedExhentaiCopy(manga: Manga, root: File, space: FavouriteSpace): LocalManga? {
		val dao = database.getFavouriteDownloadIndexDao()
		val rootPath = root.canonicalFile.toPath()
		val owned = dao.findEntry(space.dbValue, manga.id)?.path?.let(::File)
		if (owned != null && owned.canonicalFile.toPath().startsWith(rootPath)) {
			localMangaRepository.findExhentaiAtPath(manga, owned, withDetails = true, space = space)?.let { match ->
				if (match.verified) return match.local
			}
		}
		val candidate = localMangaRepository.findExhentaiInRoots(manga, listOf(root), withDetails = true, space = space)
			?: return null
		// Imported ComicInfo proves which gallery can be read, not that its image set is
		// complete. Only a receipt/index-verified copy may satisfy a new download task.
		return localMangaRepository.findExhentaiAtPath(
			manga, candidate.file, withDetails = true, space = space,
		)?.takeIf { it.verified }?.local
	}

	/** Only an unclaimed, occupied name in a shared root can be skipped during selection. */
	private suspend fun checkDestination(task: DownloadTask, file: File, preparing: Boolean = false): Boolean {
		val boundary = checkNotNull(destinationStore.physicalBoundary(task.favouriteSpace, forDownloads = true))
		val active = checkNotNull(destinationStore.effectiveRoot(task.favouriteSpace)).canonicalFile
		val path = file.canonicalPath
		val owners = database.getFavouriteDownloadIndexDao().findEntriesByPaths(listOf(path, file.absolutePath))
		val known = owners.any { it.mangaId == task.mangaId }
		val conflicts = owners.filter { it.mangaId != task.mangaId }.map { it.mangaId }
		if (conflicts.isNotEmpty()) {
			val sources = database.getMangaDao().findSourceNamesByIds(conflicts)
			check(sources.size == conflicts.size && sources.all { it.source == org.koitharu.kotatsu.core.model.LocalMangaSource.name })
		}
		check(active.isDirectory && file.canonicalFile.toPath().startsWith(active.toPath()) &&
			boundary.allowsTarget(file, owned = true) &&
			owners.none { it.space != task.favouriteSpace.dbValue }) {
			applicationContext.getString(R.string.cannot_find_available_storage)
		}
		if (preparing && !boundary.canPrepareTarget(file, known)) {
			check(owners.isEmpty()) { applicationContext.getString(R.string.cannot_find_available_storage) }
			return false
		}
		return true
	}

	// Keep the directory open between chapter flushes. Its inode cannot be reused while pinned.
	private var publishedDirectory: java.io.FileDescriptor? = null

	private suspend fun recordDownloadOwnership(mangaId: Long, task: DownloadTask, file: File) {
		checkDestination(task, file)
		val pinned = publishedDirectory
		val continuous = pinned != null && ChapterPublications.sameDirectory(pinned, file.path)
		persistDownloadOwner(database, mangaId, task.favouriteSpace, file, strict = true,
			destinations = destinationStore, continuous = continuous,
			singleChapter = pinned == null && task.chaptersIds?.size == 1)
		if (pinned == null && file.isDirectory) {
			publishedDirectory = runCatching {
				android.system.Os.open(file.path, android.system.OsConstants.O_RDONLY, 0)
			}.getOrNull()
		}
	}

	internal suspend fun <R> networkRead(block: suspend () -> R): R =
		VpnNetwork.gate.transfer(::checkIsPaused, block)

	private suspend fun <R> runFailsafe(block: suspend () -> R): R? {
		checkIsPaused()
		var retriesRemaining = MAX_FAILSAFE_RETRIES
		var ordinaryRetryIndex = 0
		while (true) {
			try {
				return networkRead(block)
			} catch (e: IOException) {
				val retryDelay = if (e is TooManyRequestExceptions) {
					e.getRetryDelay()
				} else {
					DOWNLOAD_ERROR_DELAY * (1L shl ordinaryRetryIndex.coerceAtMost(MAX_BACKOFF_SHIFT))
				}
				if (retriesRemaining <= 0 || retryDelay < 0 || retryDelay > MAX_RETRY_DELAY) {
					val pausingHandle = PausingHandle.current()
					if (pausingHandle.skipAllErrors()) return null
					publishState(
						currentState.copy(
							isPaused = true,
							error = e,
							errorMessage = e.getDisplayMessage(applicationContext.resources),
							eta = -1L,
							isStuck = false,
						),
					)
					retriesRemaining = MAX_FAILSAFE_RETRIES
					ordinaryRetryIndex = 0
					pausingHandle.pause()
					try {
						pausingHandle.awaitResumed()
						if (pausingHandle.skipCurrentError()) return null
					} finally {
						publishState(currentState.copy(isPaused = false, error = null, errorMessage = null))
					}
				} else {
					retriesRemaining--
					if (e !is TooManyRequestExceptions) ordinaryRetryIndex++
					val attempt = MAX_FAILSAFE_RETRIES - retriesRemaining
					val previousPhase = currentState.phase
					publishState(
						currentState.copy(
							phase = DownloadPhase.RETRYING,
							retryAttempt = attempt,
							eta = -1L,
							isStuck = false,
						),
					)
					delayPausable(retryDelay)
					publishState(currentState.copy(phase = previousPhase, retryAttempt = 0, eta = -1L, isStuck = false))
				}
			}
		}
	}

	private suspend fun delayPausable(delayMs: Long) {
		var remaining = delayMs
		val pausingHandle = PausingHandle.current()
		while (remaining > 0L) {
			pausingHandle.yield()
			val slice = minOf(remaining, PAUSE_POLL_INTERVAL_MS)
			delay(slice)
			remaining -= slice
		}
	}

	private suspend fun checkIsPaused() {
		VpnNetwork.gate.awaitAccess()
		val pausingHandle = PausingHandle.current()
		if (pausingHandle.isPaused) {
			publishState(currentState.copy(isPaused = true, eta = -1L, isStuck = false))
			try {
				pausingHandle.awaitResumed()
			} finally {
				publishState(currentState.copy(isPaused = VpnNetwork.gate.status.value.pauseTransfers))
			}
		}
	}

	private suspend fun getMediaType(url: String, file: File): MimeType? = runInterruptible(Dispatchers.IO) {
		BitmapDecoderCompat.probeMimeType(file)?.let { return@runInterruptible it }
		MimeTypes.getMimeTypeFromUrl(url)
	}

	internal suspend fun downloadFile(
		url: String,
		destination: File,
		repo: MangaRepository,
		page: MangaPage? = null,
		resumeKey: String? = null,
	): File {
		val pausingHandle = PausingHandle.current()
		pausingHandle.yield()
		if (!destination.exists()) {
			check(destination.mkdirs() || destination.isDirectory) { "Cannot create download directory $destination" }
		}
		val readyFile = resumeKey?.let { File(destination, "$it.ready") }
		if (readyFile != null && readyFile.isFile && readyFile.length() > 0L) return readyFile
		if (readyFile != null && readyFile.exists()) readyFile.delete()
		val partialFile = resumeKey?.let { File(destination, "$it.part") }

		if (url.startsWith("content:", ignoreCase = true) || url.startsWith("file:", ignoreCase = true)) {
			val uri = url.toUri()
			val cr = applicationContext.contentResolver
			val ext = uri.toFileOrNull()?.let { MimeTypes.getNormalizedExtension(it.name) }
				?: cr.getType(uri)?.toMimeTypeOrNull()?.let { MimeTypes.getExtension(it) }
			val file = partialFile ?: tempFiles.create(destination, ext)
			try {
				cr.openSource(uri).use { input ->
					file.sink(append = false).buffer().use { sink ->
						sink.writeAllCancellable(input, pausingHandle::yield)
					}
				}
			} catch (e: Exception) {
				if (partialFile == null) file.delete()
				throw e
			}
			return if (readyFile != null) finalizeResumeFile(file, readyFile) else file
		}

		val source = repo.source
		val existingSize = partialFile?.takeIf { it.isFile }?.length() ?: 0L
		slowdownDispatcher.delay(source)
		pausingHandle.yield()
		val response = (if (page != null) {
			if (existingSize > 0L) repo.getResumableImageStream(url, page, existingSize)
			else repo.getImageStream(url, page)
		} else {
			repo.getCoverStream(url)
		}) ?: run {
			val imageHeaders = page?.let { repo.getImageRequestHeaders(url, it) }
			val baseRequest = PageLoader.createPageRequest(url, source, imageHeaders)
			val request = if (existingSize > 0L) {
				baseRequest.newBuilder().header("Range", "bytes=$existingSize-").build()
			} else {
				baseRequest
			}
			imageProxyInterceptor.interceptPageRequest(request, okHttp)
		}

		if (existingSize > 0L && response.code == HTTP_RANGE_NOT_SATISFIABLE && partialFile != null) {
			response.closeQuietly()
			partialFile.delete()
			return downloadFile(url, destination, repo, page, resumeKey)
		}

		return response.ensureSuccess().use { r ->
			val body = r.body
			val file = partialFile ?: tempFiles.create(
				destination = destination,
				extension = MimeTypes.getExtension(body.contentType()?.toMimeType()),
			)
			try {
				val append = existingSize > 0L && r.code == HTTP_PARTIAL_CONTENT
				file.sink(append = append).buffer().use { sink ->
					sink.writeAllCancellable(body.source(), pausingHandle::yield)
				}
			} catch (e: Exception) {
				if (partialFile == null) file.delete()
				throw e
			}
			if (readyFile != null) finalizeResumeFile(file, readyFile) else file
		}
	}

	private suspend fun finalizeResumeFile(partial: File, ready: File): File = runInterruptible(Dispatchers.IO) {
		ready.delete()
		if (!partial.renameTo(ready)) {
			partial.copyTo(ready, overwrite = true)
			partial.delete()
		}
		ready.setLastModified(System.currentTimeMillis())
		ready
	}

	private fun buildResumeKey(pageIndex: Int, page: MangaPage): String = "$pageIndex-${page.id}"

	private fun getResumeChapterDir(mangaId: Long, chapterId: Long): File =
		File(getResumeMangaDir(mangaId), chapterId.toString()).also { dir ->
			check(dir.exists() || dir.mkdirs()) { "Cannot create resume directory $dir" }
		}

	private fun getResumeMangaDir(mangaId: Long): File = File(
		File(applicationContext.cacheDir, RESUME_CACHE_DIR),
		mangaId.toString(),
	)

	private suspend fun clearResumeChapterDir(mangaId: Long, chapterId: Long) = runInterruptible(Dispatchers.IO) {
		File(getResumeMangaDir(mangaId), chapterId.toString()).deleteRecursively()
	}

	private suspend fun clearResumeMangaDir(mangaId: Long) = runInterruptible(Dispatchers.IO) {
		getResumeMangaDir(mangaId).deleteRecursively()
	}

	private suspend fun pruneResumeCache() = runInterruptible(Dispatchers.IO) {
		val root = File(applicationContext.cacheDir, RESUME_CACHE_DIR)
		if (!root.isDirectory) return@runInterruptible
		val cutoff = System.currentTimeMillis() - RESUME_CACHE_TTL
		root.walkBottomUp().forEach { file ->
			when {
				file.isFile && file.lastModified() < cutoff -> file.delete()
				file.isDirectory && file != root && file.list()?.isEmpty() == true -> file.delete()
			}
		}
	}

	private suspend fun refreshNotificationForPrivacy() = statePublishMutex.withLock {
		val state = lastPublishedState ?: return@withLock
		val notification = notificationFactory.create(state)
		if (state.isFinalState) {
			if (!notificationFactory.isSilent) {
				notificationManager.notify(id.toString(), id.hashCode(), notification)
			}
		} else {
			notificationManager.notify(id.hashCode(), notification)
		}
	}

	private suspend fun publishState(state: DownloadState) = statePublishMutex.withLock {
		val previousState = lastPublishedState
		lastPublishedState = state
		if (previousState?.isParticularProgress == true && state.isParticularProgress) {
			etaEstimator.onProgressChanged(state.progress, state.max)
		} else {
			etaEstimator.reset()
			notificationThrottler.reset()
		}
		val notification = notificationFactory.create(state)
		if (state.isFinalState) {
			if (!notificationFactory.isSilent) {
				notificationManager.notify(id.toString(), id.hashCode(), notification)
			}
		} else if (notificationThrottler.throttle()) {
			notificationManager.notify(id.hashCode(), notification)
		}
		observeDownload { "progress_begin phase=${state.phase} chapter=${state.phaseChapter} progress=${state.progress}/${state.max}" }
		setProgress(state.toWorkData())
		observeDownload { "progress_end phase=${state.phase} chapter=${state.phaseChapter} progress=${state.progress}/${state.max}" }
	}

	private suspend fun isPublicForDiagnostics(mangaId: Long): Boolean =
		task.favouriteSpace == FavouriteSpace.NORMAL && !settings.isIncognitoModeEnabled &&
			runCatchingCancellable { !database.getPrivateFavouritesDao().isPrivateOnly(mangaId) }.getOrDefault(false)

	private inline fun observeDownload(message: () -> String) {
		if (DownloadObservation.tracks(id)) DownloadObservation.record(id, message())
	}

	private suspend fun getDoneChapters(manga: Manga, destination: File) = runCatchingCancellable {
		val primary = localMangaRepository.findSavedMangaInRoot(manga, destination, withDetails = true, space = task.favouriteSpace)
		localMangaRepository.chapterCopies(manga, task.favouriteSpace, listOf(destination), primary)
			?.manga
			?.chapters
			?.ids()
	}.getOrNull().orEmpty()

	private fun getChapters(manga: Manga, task: DownloadTask): List<IndexedValue<MangaChapter>> {
		val chapters = checkNotNull(manga.chapters) { "Chapters list must not be null" }
		val chaptersIdsSet = task.chaptersIds?.toMutableSet()
		val result = ArrayList<IndexedValue<MangaChapter>>((chaptersIdsSet ?: chapters).size)
		val counters = HashMap<String?, Int>()
		for (chapter in chapters) {
			val index = counters[chapter.branch] ?: 0
			counters[chapter.branch] = index + 1
			if (chaptersIdsSet != null && !chaptersIdsSet.remove(chapter.id)) continue
			result.add(IndexedValue(index, chapter))
		}
		if (chaptersIdsSet != null) {
			check(chaptersIdsSet.isEmpty()) {
				"${chaptersIdsSet.size} of ${task.chaptersIds.size} requested chapters not found in manga"
			}
		}
		check(result.isNotEmpty()) { "Chapters list must not be empty" }
		return result
	}

	@Reusable
	class Scheduler @Inject constructor(
		@ApplicationContext private val context: Context,
		private val mangaDataRepository: MangaDataRepository,
		private val workManager: WorkManager,
	) {

		fun observeWorks(): Flow<List<WorkInfo>> = workManager.getWorkInfosByTagFlow(TAG)

		internal suspend fun readModelInputs(ids: List<UUID>) = workManager.readWorkSpecInputs(ids)

		@SuppressLint("RestrictedApi")
		suspend fun getInputData(id: UUID): Data? {
			val spec = workManager.getWorkSpec(id) ?: return null
			return Data.Builder()
				.putAll(spec.input)
				.putLong(DownloadState.DATA_TIMESTAMP, spec.scheduleRequestedAt)
				.build()
		}

		suspend fun getTask(workId: UUID): DownloadTask? =
			workManager.getWorkInputData(workId)?.let { DownloadTask(it) }

		suspend fun cancel(id: UUID) {
			DownloadPauseStore.clear(context, id)
			workManager.cancelWorkById(id).await()
		}

		suspend fun cancelAll() {
			DownloadPauseStore.clearAll(context)
			workManager.cancelAllWorkByTag(TAG)
		}

		fun pause(id: UUID) {
			DownloadPauseStore.setPaused(context, id, true)
			context.sendBroadcast(PausingReceiver.getPauseIntent(context, id))
		}

		fun resume(id: UUID) {
			DownloadPauseStore.setPaused(context, id, false)
			context.sendBroadcast(PausingReceiver.getResumeIntent(context, id))
		}

		fun skip(id: UUID) = context.sendBroadcast(PausingReceiver.getSkipIntent(context, id))

		fun skipAll(id: UUID) = context.sendBroadcast(PausingReceiver.getSkipAllIntent(context, id))

		suspend fun delete(id: UUID) {
			DownloadPauseStore.clear(context, id)
			workManager.deleteWork(id)
		}

		suspend fun delete(ids: Collection<UUID>) {
			val wm = workManager
			val cancellationOperations = ids.map { id ->
				DownloadPauseStore.clear(context, id)
				wm.cancelWorkById(id)
			}
			for (operation in cancellationOperations) operation.await()
			wm.deleteWorks(ids)
		}

		suspend fun removeCompleted() {
			val finishedWorks = workManager.awaitFinishedWorkInfosByTag(TAG)
			finishedWorks.forEach { DownloadPauseStore.clear(context, it.id) }
			workManager.deleteWorks(finishedWorks.mapToSet { it.id })
		}

		suspend fun updateConstraints(allowMeteredNetwork: Boolean) {
			val constraints = createConstraints(allowMeteredNetwork)
			val works = workManager.awaitWorkInfosByTag(TAG)
			for (work in works) {
				if (work.state.isFinished) continue
				val inputData = workManager.getWorkInputData(work.id) ?: continue
				val request = OneTimeWorkRequestBuilder<DownloadWorker>()
					.setConstraints(constraints)
					.addTag(TAG)
					.keepResultsForAtLeast(30, TimeUnit.DAYS)
					.setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
					.setInputData(inputData)
					.setId(work.id)
					.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
					.build()
				workManager.awaitUpdateWork(request)
			}
		}

		suspend fun schedule(tasks: Collection<Pair<Manga, DownloadTask>>, admit: suspend () -> Boolean = { true }) {
			if (tasks.isEmpty()) return
			val requests = LinkedHashMap<String, androidx.work.OneTimeWorkRequest>(tasks.size)
			for ((manga, task) in tasks) {
				mangaDataRepository.storeManga(manga, replaceExisting = true)
				val request = OneTimeWorkRequestBuilder<DownloadWorker>()
					.setConstraints(createConstraints(task.allowMeteredNetwork))
					.addTag(TAG)
					.keepResultsForAtLeast(30, TimeUnit.DAYS)
					.setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
					.setInputData(task.toData())
					.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
					.build()
				requests.putIfAbsent(task.uniqueWorkName(), request)
			}
			val operations = requests.mapNotNull { (uniqueName, request) ->
				if (!admit()) return@mapNotNull null
				workManager.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.KEEP, request)
			}
			for (operation in operations) operation.await()
		}

		private fun createConstraints(allowMeteredNetwork: Boolean) = Constraints.Builder()
			.setRequiredNetworkType(if (allowMeteredNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED)
			.build()
	}

	private data class DownloadedPage(
		val url: String,
		val file: File,
		val type: MimeType?,
	)

	private companion object {
		const val MAX_FAILSAFE_RETRIES = 3
		const val BATCH_RESOLUTION_BUDGET_MS = 10_000L
		const val MAX_BACKOFF_SHIFT = 2
		const val DOWNLOAD_ERROR_DELAY = 2_000L
		const val MAX_RETRY_DELAY = 7_200_000L
		const val HTTP_PARTIAL_CONTENT = 206
		const val HTTP_RANGE_NOT_SATISFIABLE = 416
		const val RESUME_CACHE_DIR = "download-resume"
		const val RESUME_CACHE_TTL = 7L * 24L * 60L * 60L * 1_000L
		const val PAUSE_POLL_INTERVAL_MS = 100L
		const val TAG = "download"
	}
}

internal const val EXHENTAI_COMMITTED_PATH = "exhentai_committed_path"

// Keep the real worker registration path testable without starting network work or a foreground
// service. The no-op production seam preserves the original verification/publication ordering.
internal suspend fun registerCommittedExhentaiArtifact(
	manga: Manga,
	task: DownloadTask,
	file: File,
	request: UUID,
	database: MangaDatabase,
	localMangaRepository: LocalMangaRepository,
	localStorageChanges: MutableSharedFlow<LocalManga?>,
	beforeOwnershipRegistration: suspend () -> Unit = {},
): LocalManga = localMangaRepository.exhentaiRemovalMutex.withLock {
	// Worker callers already hold MangaLock. Share the confirmed/local removal boundary
	// from archive verification through durable ownership, alias and event publication.
	// Page transfers and archive staging remain outside this critical section.
	val local = checkNotNull(
		ExhentaiDownloadedCopy.find(manga, file, withDetails = true, space = task.favouriteSpace, request = request)?.local,
	) {
		"Committed ExHentai archive cannot be read"
	}
	beforeOwnershipRegistration()
	recordArtifactOwnership(database, manga.id, task, file, strict = true)
	localMangaRepository.rememberDownloadedIdentity(manga, local)
	localStorageChanges.emit(local)
	localMangaRepository.publishExhentaiDownload(manga.id, task.favouriteSpace, local)
	local
}

private suspend fun recordArtifactOwnership(
	database: MangaDatabase,
	mangaId: Long,
	task: DownloadTask,
	file: File,
	strict: Boolean,
) = persistDownloadOwner(database, mangaId, task.favouriteSpace, file, strict)

internal suspend fun persistDownloadOwner(
	database: MangaDatabase,
	mangaId: Long,
	space: FavouriteSpace,
	file: File,
	strict: Boolean,
	destinations: DownloadDestinationStore? = null,
	continuous: Boolean = false,
	singleChapter: Boolean = false,
) {
	val result = runCatching {
		val path = runCatching { file.canonicalPath }.getOrNull()
		val dao = database.getFavouriteDownloadIndexDao()
		PrivateFavouritesIsolation.withConditionalSearchVisibilityTransaction(database) { beginMutation ->
			if (path == null || !file.exists() || !file.canRead()) {
				beginMutation()
				return@withConditionalSearchVisibilityTransaction
			}
			val current = dao.findEntry(space.dbValue, mangaId)
			if (dao.findEntriesByPath(path).any { it.space != space.dbValue }) {
				beginMutation()
				error("Conflicting download ownership")
			}
			if (current?.path == path) {
				val continued = continuous || singleChapter && destinations != null &&
					ChapterPublications.previous(mangaId, space, path)?.matches(database, destinations) == true
				if (!continued) beginMutation()
			} else {
				if (current != null ||
					database.downloadAddition(mangaId, path, destinations, firstOwner = space)?.owners?.isEmpty() != true) {
					beginMutation()
				}
				dao.upsert(FavouriteDownloadIndexEntity(mangaId, space.dbValue, path))
			}
		}
	}.onFailure { error ->
		// Preserve cancellation propagation for the extracted registration helper.
		if (error is CancellationException) throw error
		error.printStackTraceDebug()
	}
	if (strict) result.getOrThrow()
}
