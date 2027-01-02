package org.koitharu.kotatsu.alternatives.ui

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import coil3.ImageLoader
import coil3.request.ImageRequest
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.runBlocking
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.alternatives.domain.AutoFixUseCase
import org.koitharu.kotatsu.alternatives.domain.AutoFixUseCase.NoAlternativesException
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.CoroutineIntentService
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.core.util.ext.powerManager
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toBitmapOrNull
import org.koitharu.kotatsu.core.util.ext.withPartialWakeLock
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject
import androidx.appcompat.R as appcompatR

@AndroidEntryPoint
class AutoFixService : CoroutineIntentService() {

	@Inject lateinit var autoFixUseCase: AutoFixUseCase
	@Inject lateinit var coil: ImageLoader
	@Inject lateinit var database: MangaDatabase

	private lateinit var notificationManager: NotificationManagerCompat

	override fun onCreate() {
		super.onCreate()
		notificationManager = NotificationManagerCompat.from(this)
	}

	override suspend fun IntentJobContext.processIntent(intent: Intent) {
		startForeground(this)
		// Current entry points open Settings. A queued legacy service intent has no proven space.
		if (intent.getIntExtra(org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE, -1) != 0) {
			throw org.koitharu.kotatsu.alternatives.domain.BookmarkMigrationException()
		}
		val ids = intent.getLongArrayExtra(DATA_IDS) ?: intent.getStringArrayExtra(DATA_SOURCES)
			?.let { database.getMangaDao().findLibraryMangaIdsBySources(it.asList()).toLongArray() }
			?: error("No manga or sources supplied")
		for (mangaId in ids) {
			powerManager.withPartialWakeLock(TAG) {
				// Auto Fix may migrate membership to a replacement id before the result notification is built.
				// Preserve the pre-migration classification so a Private source can never become public merely
				// because its old id was removed from private_favourites during a successful migration.
				val privateBeforeFix = isPrivateOnly(mangaId)
				val result = runCatchingCancellable {
					autoFixUseCase.invoke(mangaId, org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess.normal)
				}
				if (checkNotificationPermission(CHANNEL_ID)) {
					val notificationId = mangaId.toInt()
					val notification = buildNotification(notificationId, mangaId, result, privateBeforeFix)
					notificationManager.notify(TAG, notificationId, notification)
				}
			}
		}
	}

	override fun IntentJobContext.onError(error: Throwable) {
		if (checkNotificationPermission(CHANNEL_ID)) {
			val notification = runBlocking { buildNotification(startId, null, Result.failure(error)) }
			notificationManager.notify(TAG, startId, notification)
		}
	}

	@SuppressLint("InlinedApi")
	private fun startForeground(jobContext: IntentJobContext) {
		val title = getString(R.string.manga_migration)
		val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_MIN)
			.setName(title)
			.setShowBadge(false)
			.setVibrationEnabled(false)
			.setSound(null, null)
			.setLightsEnabled(false)
			.build()
		notificationManager.createNotificationChannel(channel)

		val notification = NotificationCompat.Builder(this, CHANNEL_ID)
			.setContentTitle(title)
			.setPriority(NotificationCompat.PRIORITY_MIN)
			.setDefaults(0)
			.setSilent(true)
			.setOngoing(true)
			.setProgress(0, 0, true)
			.setSmallIcon(R.drawable.general_notification)
			.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
			.setCategory(NotificationCompat.CATEGORY_PROGRESS)
			.addAction(
				appcompatR.drawable.abc_ic_clear_material,
				getString(android.R.string.cancel),
				jobContext.getCancelIntent(),
			)
			.build()

		jobContext.setForeground(
			FOREGROUND_NOTIFICATION_ID,
			notification,
			ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
		)
	}

	private suspend fun buildNotification(
		notificationId: Int,
		mangaId: Long?,
		result: Result<Pair<Manga, Manga?>>,
		privateBeforeFix: Boolean = false,
	): Notification {
		val privacyMangaId = result.getOrNull()?.second?.id ?: mangaId
		val privateNotification = privateBeforeFix || privacyMangaId?.let { id -> isPrivateOnly(id) } == true
		val notification = NotificationCompat.Builder(this, CHANNEL_ID)
			.setPriority(NotificationCompat.PRIORITY_DEFAULT)
			.setDefaults(0)
			.setSilent(true)
			.setAutoCancel(true)
		if (privateNotification) notification.setVisibility(NotificationCompat.VISIBILITY_SECRET)

		result.onSuccess { (seed, replacement) ->
			if (privateNotification) {
				notification
					.setSubText(null)
					.setContentTitle(getString(if (replacement != null) R.string.migration_completed else R.string.manga_migration))
					.setContentText(getString(if (replacement != null) R.string.migration_completed else R.string.manga_migration))
					.setSmallIcon(R.drawable.general_notification)
				return@onSuccess
			}
			if (replacement != null) {
				notification.setLargeIcon(
					coil.execute(
						ImageRequest.Builder(this)
							.data(replacement.coverUrl)
							.mangaSourceExtra(replacement.source)
							.build(),
					).toBitmapOrNull(),
				)
				notification.setSubText(replacement.title)
				val intent = AppRouter.detailsIntent(this, replacement)
				notification.setContentIntent(
					PendingIntentCompat.getActivity(
						this,
						notificationId,
						intent,
						PendingIntent.FLAG_UPDATE_CURRENT,
						false,
					),
				).setVisibility(
					if (replacement.isNsfw()) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PUBLIC,
				)
				notification
					.setContentTitle(getString(R.string.migration_completed))
					.setContentText(
						getString(
							R.string.manga_replaced,
							seed.title,
							seed.source.getTitle(this),
							replacement.title,
							replacement.source.getTitle(this),
						),
					)
					.setSmallIcon(R.drawable.general_notification)
			} else {
				notification
					.setContentTitle(getString(R.string.manga_migration))
					.setContentText(getString(R.string.no_fix_required, seed.title))
					.setSmallIcon(R.drawable.general_notification)
			}
		}.onFailure { error ->
			notification
				.setContentTitle(getString(R.string.error_occurred))
				.setContentText(
					if (privateNotification) {
						getString(R.string.error_occurred)
					} else if (error is AutoFixUseCase.NeedsReviewException) {
						getString(R.string.migration_review)
					} else if (error is AutoFixUseCase.CandidateDiscoveryIncompleteException) {
						getString(R.string.migration_incomplete)
					} else if (error is NoAlternativesException) {
						getString(R.string.migration_no_replacement)
					} else {
						error.getDisplayMessage(resources)
					},
				).setSmallIcon(R.drawable.general_notification)
		}

		if (result.isFailure && mangaId != null) {
			notification.setContentIntent(PendingIntentCompat.getActivity(
				this, notificationId,
				Intent(this, org.koitharu.kotatsu.settings.SettingsActivity::class.java)
					.setAction(AppRouter.ACTION_MIGRATION_REVIEW).putExtra(AppRouter.KEY_ID, mangaId),
				PendingIntent.FLAG_UPDATE_CURRENT, false,
			))
		}
		if (privateBeforeFix || (privacyMangaId != null && isPrivateOnly(privacyMangaId))) {
			val titleRes = when {
				result.isFailure -> R.string.error_occurred
				result.getOrNull()?.second != null -> R.string.migration_completed
				else -> R.string.manga_migration
			}
			return NotificationCompat.Builder(this, CHANNEL_ID)
				.setPriority(NotificationCompat.PRIORITY_DEFAULT)
				.setDefaults(0)
				.setSilent(true)
				.setAutoCancel(true)
				.setVisibility(NotificationCompat.VISIBILITY_SECRET)
				.setContentTitle(getString(titleRes))
				.setContentText(getString(titleRes))
				.setSmallIcon(R.drawable.general_notification)
				.build()
		}
		return notification.build()
	}

	/** One SQL snapshot prevents TOCTOU between Private and Normal membership checks. */
	private suspend fun isPrivateOnly(mangaId: Long): Boolean = runCatchingCancellable {
		database.getPrivateFavouritesDao().isPrivateOnly(mangaId)
	}.getOrDefault(true)

	companion object {
		private const val DATA_IDS = "ids"
		private const val DATA_SOURCES = "sources"
		private const val TAG = "auto_fix"
		private const val CHANNEL_ID = "auto_fix"
		private const val FOREGROUND_NOTIFICATION_ID = 38

		/** Legacy Fix actions now enter the explicit migration UI instead of mutating in background. */
		fun start(context: Context, mangaIds: Collection<Long>): Boolean {
			if (mangaIds.isEmpty()) return false
			return try {
				val singleId = mangaIds.singleOrNull()
				val intent = Intent(context, org.koitharu.kotatsu.settings.SettingsActivity::class.java)
					.setAction(if (singleId != null) AppRouter.ACTION_MIGRATION_REVIEW else AppRouter.ACTION_MIGRATION)
					.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
				if (singleId != null) intent.putExtra(AppRouter.KEY_ID, singleId)
				context.startActivity(intent)
				true
			} catch (e: Exception) {
				e.printStackTraceDebug()
				false
			}
		}

		/** Source-wide legacy entry points route to the migration hub so scope remains user-selected. */
		fun startForSources(context: Context, sources: Collection<String>): Boolean {
			if (sources.isEmpty()) return false
			return try {
				context.startActivity(
					Intent(context, org.koitharu.kotatsu.settings.SettingsActivity::class.java)
						.setAction(AppRouter.ACTION_MIGRATION)
						.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
				)
				true
			} catch (e: Exception) {
				e.printStackTraceDebug()
				false
			}
		}
	}
}
