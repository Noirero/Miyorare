package org.koitharu.kotatsu.tracker.work

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.Settings
import androidx.annotation.CheckResult
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import androidx.work.await
import dagger.Lazy
import dagger.Reusable
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.exceptions.CloudFlareException
import org.koitharu.kotatsu.core.exceptions.resolve.CaptchaHandler
import org.koitharu.kotatsu.core.model.ids
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.TriStateOption
import org.koitharu.kotatsu.core.util.MultiMutex
import org.koitharu.kotatsu.core.util.ext.awaitUniqueWorkInfoByName
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.core.util.ext.onEachIndexed
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.trySetForeground
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.parsers.util.toIntUp
import org.koitharu.kotatsu.settings.work.PeriodicWorkScheduler
import org.koitharu.kotatsu.tracker.domain.CheckNewChaptersUseCase
import org.koitharu.kotatsu.tracker.domain.GetTracksUseCase
import org.koitharu.kotatsu.tracker.domain.TrackingRepository
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koitharu.kotatsu.tracker.domain.model.MangaTracking
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import org.koitharu.kotatsu.tracker.work.TrackerNotificationHelper.NotificationInfo
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider
import kotlin.math.roundToInt
import androidx.appcompat.R as appcompatR

@HiltWorker
class TrackWorker @AssistedInject constructor(
	@Assisted context: Context,
	@Assisted workerParams: WorkerParameters,
	private val captchaHandler: CaptchaHandler,
	private val notificationHelper: TrackerNotificationHelper,
	private val settings: AppSettings,
	private val getTracksUseCase: GetTracksUseCase,
	private val checkNewChaptersUseCase: CheckNewChaptersUseCase,
	private val workManager: WorkManager,
	private val favouritesRepository: FavouritesRepository,
	private val processDownload: NewChapterDownload,
	private val tracking: TrackingRepository,
) : CoroutineWorker(context, workerParams) {

	private val notificationManager by lazy { NotificationManagerCompat.from(applicationContext) }

	override suspend fun doWork(): Result {
		notificationHelper.updateChannels()
		// Foreground promotion is presentation/runtime capability only. A one-shot request is a full
		// manual refresh even when Android refuses foreground promotion (for example notification
		// restrictions); never silently fall back to the periodic adaptive batch semantics.
		trySetForeground()
		return try {
			doWorkImpl(isFullRun = TAG_ONESHOT in tags)
		} catch (e: CancellationException) {
			throw e
		} catch (e: Throwable) {
			e.printStackTraceDebug()
			Result.failure()
		} finally {
			withContext(NonCancellable) {
				notificationManager.cancel(WORKER_NOTIFICATION_ID)
			}
		}
	}

	private suspend fun doWorkImpl(isFullRun: Boolean): Result {
		if (!settings.isTrackerEnabled) {
			return Result.success()
		}
		migrateLegacyDownloadStrategy()
		val privateAccess = if (isFullRun) null else checkNewChaptersUseCase.access(FavouriteSpace.PRIVATE)
		val tracks = getTracksUseCase(if (isFullRun) Int.MAX_VALUE else BATCH_SIZE, manual = isFullRun)
		if (tracks.isEmpty()) {
			return Result.success()
		}

		checkUpdatesAsync(tracks, privateAccess)
		return Result.success()
	}

	@CheckResult
	private suspend fun checkUpdatesAsync(tracks: List<MangaTracking>, privateAccess: (() -> Boolean)?) {
		val groupNotifications = mutableListOf<Pair<MangaUpdates.Success, NotificationInfo>>()
		val failures = mutableListOf<MangaUpdates.Failure>()
		var isCancelled = false

		try {
			channelFlow {
				// Different sources may run concurrently, but titles
				// from the same extension are checked sequentially. Several extensions keep mutable
				// request state and sites commonly rate-limit concurrent requests from one source.
				for ((source, sourceTracks) in tracks.groupBy { it.manga.source.name }) {
					launch {
						ChapterCheckLimits.withSource(source) {
							for (track in sourceTracks) {
								send(
									runCatchingCancellable {
										checkNewChaptersUseCase.invoke(track, privateAccess)
									}.getOrElse { error ->
										MangaUpdates.Failure(
											manga = track.manga,
											error = error,
										)
									},
								)
							}
						}
					}
				}
			}.onEachIndexed { index, it ->
				if (TAG_ONESHOT in tags && applicationContext.checkNotificationPermission(WORKER_CHANNEL_ID)) {
					notificationManager.notify(
						WORKER_NOTIFICATION_ID,
						createWorkerNotification(tracks.size, index + 1)
					)
				}

				when (it) {
					is MangaUpdates.Failure -> {
						// A batch may already be running when this manga is moved to Private. Do not let
						// its stale failure affect the outward failed-count or launch a source captcha flow.
						if (tracking.canPublish(it)) {
							failures.add(it)
							val e = it.error
							if (e is CloudFlareException) {
								captchaHandler.handle(e, tryAutoResolve = false)
							}
						}
					}

					is MangaUpdates.Success -> {
						processDownload(it)

						if (applicationContext.checkNotificationPermission(TrackerNotificationHelper.CHANNEL_ID)) {
							val notificationInfo = notificationHelper.createNotification(it)

							if (notificationInfo != null &&
								applicationContext.checkNotificationPermission(TrackerNotificationHelper.CHANNEL_ID) &&
								tracking.canPublish(it)) {
								currentCoroutineContext().ensureActive()
								notificationManager.notify(
									notificationInfo.tag,
									notificationInfo.id,
									notificationInfo.notification
								)

								groupNotifications.add(it to notificationInfo)
							}
						}
					}
				}
			}.collect()

		} catch (e: CancellationException) {
			isCancelled = true
			throw e
		} finally {
			if (!isCancelled) {
				if (groupNotifications.size > 1 &&
					applicationContext.checkNotificationPermission(TrackerNotificationHelper.CHANNEL_ID)) {
					val visible = tracking.publishable(groupNotifications)
					val groupNotification = notificationHelper.createGroupNotification(visible)
					if (groupNotification != null && visible == tracking.publishable(groupNotifications)) {
						currentCoroutineContext().ensureActive()
						notificationManager.notify(
							TAG,
							TrackerNotificationHelper.GROUP_NOTIFICATION_ID,
							groupNotification
						)
					}
				}
				val failedChecks = tracking.publishable(failures.map { it to Unit }).size
				if (failedChecks > 0 &&
					applicationContext.checkNotificationPermission(TrackerNotificationHelper.CHANNEL_ID)) {
					notificationHelper.createFailedChecksNotification(failedChecks)?.let { notification ->
						if (tracking.publishable(failures.map { it to Unit }).size != failedChecks) return@let
						currentCoroutineContext().ensureActive()
						notificationManager.notify(
							TrackerNotificationHelper.TAG_FAILED_CHECKS,
							TrackerNotificationHelper.FAILED_CHECKS_NOTIFICATION_ID,
							notification,
						)
					}
				}
			}
		}
	}

	override suspend fun getForegroundInfo(): ForegroundInfo {
		val channel = NotificationChannelCompat.Builder(
			WORKER_CHANNEL_ID,
			NotificationManagerCompat.IMPORTANCE_LOW,
		)
			.setName(applicationContext.getString(R.string.check_for_new_chapters))
			.setShowBadge(false)
			.setVibrationEnabled(false)
			.setSound(null, null)
			.setLightsEnabled(false)
			.build()
		notificationManager.createNotificationChannel(channel)

		val notification = createWorkerNotification(0, 0)
		return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
			ForegroundInfo(WORKER_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
		} else {
			ForegroundInfo(WORKER_NOTIFICATION_ID, notification)
		}
	}

	private fun createWorkerNotification(max: Int, progress: Int) = NotificationCompat.Builder(
		applicationContext,
		WORKER_CHANNEL_ID,
	).apply {
		setContentTitle(applicationContext.getString(R.string.check_for_new_chapters))
		setPriority(NotificationCompat.PRIORITY_MIN)
		setCategory(NotificationCompat.CATEGORY_SERVICE)
		setDefaults(0)
		setOngoing(false)
		setOnlyAlertOnce(true)
		setSilent(true)
		setContentIntent(
			PendingIntentCompat.getActivity(
				applicationContext,
				0,
				AppRouter.trackerSettingsIntent(applicationContext),
				0,
				false,
			),
		)
		addAction(
			appcompatR.drawable.abc_ic_clear_material,
			applicationContext.getString(android.R.string.cancel),
			workManager.createCancelPendingIntent(id),
		)
		setProgress(max, progress, max == 0)
		setSmallIcon(R.drawable.general_notification)
		setForegroundServiceBehavior(
			if (TAG_ONESHOT in tags) {
				NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE
			} else {
				NotificationCompat.FOREGROUND_SERVICE_DEFERRED
			},
		)
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			val actionIntent = PendingIntentCompat.getActivity(
				applicationContext, SETTINGS_ACTION_CODE,
				Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
					.putExtra(Settings.EXTRA_APP_PACKAGE, applicationContext.packageName)
					.putExtra(Settings.EXTRA_CHANNEL_ID, WORKER_CHANNEL_ID),
				0, false,
			)
			addAction(
				R.drawable.ic_settings,
				applicationContext.getString(R.string.notifications_settings),
				actionIntent,
			)
		}
	}.build()

	private suspend fun migrateLegacyDownloadStrategy() {
		if (settings.consumeLegacyTrackerDownloadStrategy()) {
			favouritesRepository.enableNewChaptersDownloadForTrackedCategories()
		}
	}

	@Reusable
	class Scheduler @Inject constructor(
		private val workManager: WorkManager,
		private val settings: AppSettings,
		private val dbProvider: Provider<MangaDatabase>,
	) : PeriodicWorkScheduler {

		override suspend fun schedule() {
			val frequency = settings.trackerFrequencyFactor
			if (frequency <= 0f) {
				return unschedule()
			}
			val constraints = createConstraints()
			val runCount = dbProvider.get().getTracksDao().getTracksCount()
			val runsPerFullCheck = (runCount / BATCH_SIZE.toFloat()).toIntUp().coerceAtLeast(1)
			val interval = (18 / runsPerFullCheck / frequency).roundToInt().coerceAtLeast(2)
			val request = PeriodicWorkRequestBuilder<TrackWorker>(interval.toLong(), TimeUnit.HOURS)
				.setConstraints(constraints)
				.addTag(TAG)
				.setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES)
				.build()
			workManager
				.enqueueUniquePeriodicWork(TAG, ExistingPeriodicWorkPolicy.UPDATE, request)
				.await()
		}

		override suspend fun unschedule() {
			workManager
				.cancelUniqueWork(TAG)
				.await()
		}

		override suspend fun isScheduled(): Boolean {
			return workManager
				.awaitUniqueWorkInfoByName(TAG)
				.any { !it.state.isFinished }
		}

		fun startNow() {
			val constraints = Constraints.Builder()
				.setRequiredNetworkType(NetworkType.CONNECTED)
				.build()
			val request = OneTimeWorkRequestBuilder<TrackWorker>()
				.setConstraints(constraints)
				.addTag(TAG_ONESHOT)
				.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
				.build()
			// Unique + KEEP so a double tap (or swipe-refresh + menu) cannot run two full checks at once
			workManager.enqueueUniqueWork(TAG_ONESHOT, ExistingWorkPolicy.KEEP, request)
		}

		suspend fun stopNow() {
			workManager.cancelAllWorkByTag(TAG_ONESHOT).await()
			// The "stop" menu action is also shown while a background periodic pass is running.
			// WorkManager cannot stop a single iteration, so cancel the periodic chain and
			// re-schedule it to keep future automatic checks alive.
			if (workManager.awaitUniqueWorkInfoByName(TAG).any { it.state == WorkInfo.State.RUNNING }) {
				workManager.cancelUniqueWork(TAG).await()
				schedule()
			}
		}

		fun observeIsRunning(): Flow<Boolean> {
			val query = WorkQuery.Builder.fromTags(listOf(TAG, TAG_ONESHOT)).build()
			return workManager.getWorkInfosFlow(query)
				.map { works ->
					works.any { x -> isTrackerWorkActive(x.state, x.tags) }
				}
		}

		private fun createConstraints() = Constraints.Builder()
			.setRequiredNetworkType(if (settings.isTrackerWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
			.build()
	}

	private companion object {

		const val WORKER_CHANNEL_ID = "track_worker"
		const val WORKER_NOTIFICATION_ID = 35
		const val TAG = "tracking"
		const val TAG_ONESHOT = TAG_ONESHOT_VALUE
		val BATCH_SIZE = if (BuildConfig.DEBUG) 20 else 46
		const val SETTINGS_ACTION_CODE = 5
	}
}

/** Share the same six slots and per-source serialization across overlapping update requests. */
internal object ChapterCheckLimits {
	private val sources = MultiMutex<String>()
	private val slots = Semaphore(6)

	suspend fun <T> withSource(source: String, block: suspend () -> T): T =
		sources.withLock(source) { slots.withPermit { block() } }
}

/** Shared by scheduled tracking and a user-initiated Normal category check. */
class NewChapterDownload @Inject constructor(
	private val settings: AppSettings,
	private val tracking: TrackingRepository,
	private val downloadDestinationStore: DownloadDestinationStore,
	private val downloadSchedulerLazy: Lazy<DownloadWorker.Scheduler>,
) {
	suspend operator fun invoke(
		mangaUpdates: MangaUpdates.Success,
		enqueue: (suspend (Manga, DownloadTask) -> Unit)? = null,
		authorized: suspend () -> Boolean = { true },
	) {
		if (!mangaUpdates.isValid || mangaUpdates.newChapters.isEmpty()) return
		// Recheck Normal membership after the network response, including moves to Private.
		if (!tracking.canPublish(mangaUpdates, download = true)) return
		val task = DownloadTask(
			mangaId = mangaUpdates.manga.id,
			isPaused = false,
			isSilent = false,
			chaptersIds = mangaUpdates.newChapters.ids().toLongArray(),
			destination = downloadDestinationStore.effectiveRoot(FavouriteSpace.NORMAL),
			format = null,
			allowMeteredNetwork = settings.allowDownloadOnMeteredNetwork != TriStateOption.DISABLED,
			favouriteSpace = FavouriteSpace.NORMAL,
			allowDiagnosticExport = !settings.isIncognitoModeEnabled,
		)
		suspend fun admit(): Boolean {
			val allowed = authorized() && tracking.canPublish(mangaUpdates, download = true)
			currentCoroutineContext().ensureActive()
			return allowed
		}
		if (enqueue != null) {
			if (admit()) enqueue(mangaUpdates.manga, task)
		} else {
			downloadSchedulerLazy.get().schedule(setOf(mangaUpdates.manga to task), ::admit)
		}
	}
}

internal fun isTrackerWorkActive(state: WorkInfo.State, tags: Set<String>): Boolean {
	return state == WorkInfo.State.RUNNING ||
		(TAG_ONESHOT_VALUE in tags && !state.isFinished)
}

private const val TAG_ONESHOT_VALUE = "tracking_oneshot"
