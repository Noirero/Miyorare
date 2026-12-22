package org.koitharu.kotatsu.core.logs

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.work.WorkInfo
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.diagnostics.DiagnosticPrivacy
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.local.data.CacheDir
import org.koitharu.kotatsu.local.data.LocalStorageManager
import java.time.Instant

// Resolve these only after opt-in. Starting the app must not initialize download or library services.
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface DiagnosticServices {
	fun storage(): LocalStorageManager
	fun downloads(): DownloadWorker.Scheduler
	fun favourites(): FavouritesRepository
}

internal class DiagnosticEnvironment(private val context: Context) {
	private val services by lazy { EntryPointAccessors.fromApplication(context, DiagnosticServices::class.java) }
	private val settings by lazy { AppSettings(context) }
	private val memory = context.getSystemService(ActivityManager::class.java)
	val header = "Miyorare diagnostic recording\n" +
		"version=${BuildConfig.VERSION_NAME} build=${BuildConfig.VERSION_CODE} type=${BuildConfig.BUILD_TYPE} " +
		"android=${Build.VERSION.RELEASE} android_api=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.firstOrNull()} " +
		"cores=${Runtime.getRuntime().availableProcessors()} memory_class_mb=${memory?.memoryClass} " +
		"low_ram=${memory?.isLowRamDevice}\n"

	@Volatile var sizes = "storage_bytes=unknown"
		private set
	@Volatile var queue = "public_queue=unknown"
		private set
	@Volatile var device = "device_sample=unknown"
		private set

	suspend fun measureStorage() {
		val db = context.databaseList().sumOf { context.getDatabasePath(it).length() }
		val storage = services.storage()
		val images = storage.computeCacheSize(CacheDir.THUMBS)
		val downloads = storage.computeStorageSize()
		sizes = "storage_bytes database=$db images=$images downloads=$downloads"
	}

	suspend fun measureQueue() {
		queue = "public_queue=unknown"
		if (settings.isIncognitoModeEnabled) return
		val scheduler = services.downloads()
		val jobs = scheduler.observeWorks().first().filter {
			it.state == WorkInfo.State.FAILED || !it.state.isFinished
		}
		if (jobs.isEmpty()) {
			queue = "public_queue running=0 waiting=0 failed=0"
			return
		}
		val inputs = scheduler.readModelInputs(jobs.map { it.id })
		val excluded = services.favourites().getMemberships(FavouriteSpace.PRIVATE).mapTo(hashSetOf()) { it.mangaId }
		val visible = jobs.filter {
			val task = inputs[it.id]?.data?.let(::DownloadTask) ?: return@filter false
			DiagnosticPrivacy.publicDownload(
				task.favouriteSpace == FavouriteSpace.NORMAL, task.allowDiagnosticExport, task.mangaId in excluded,
			)
		}
		val running = visible.count { it.state == WorkInfo.State.RUNNING }
		val failed = visible.count { it.state == WorkInfo.State.FAILED }
		queue = "public_queue running=$running waiting=${visible.size - running - failed} failed=$failed"
	}

	fun sample() {
		val journal = PerformanceDiagnostics.journal ?: return
		val info = ActivityManager.MemoryInfo()
		memory?.getMemoryInfo(info)
		val power = context.getSystemService(PowerManager::class.java)
		val battery = context.getSystemService(BatteryManager::class.java)
			?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
		val cm = context.getSystemService(ConnectivityManager::class.java)
		val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
		val network = when {
			cm == null -> "unknown"
			caps == null -> "offline"
			caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
			caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
			else -> "other"
		}
		device = "sample=${Instant.now()} free_storage_bytes=${context.filesDir.usableSpace} " +
			"available_memory_bytes=${info.availMem.takeIf { memory != null } ?: "unknown"} " +
			"battery_percent=${battery ?: "unknown"} power_save=${power?.isPowerSaveMode} network=$network\n" +
			"theme=${settings.theme} preset=${settings.miyorareThemePreset.name} amoled=${settings.isAmoledTheme} " +
			"locale=${context.resources.configuration.locales[0].toLanguageTag()} list=${settings.listMode.name} " +
			"quick_filter=${settings.isQuickFilterEnabled} progress=${settings.progressIndicatorMode.name}"
		journal.latestSample = snapshot()
	}

	fun snapshot(): String {
		val publicQueue = if (settings.isIncognitoModeEnabled) "public_queue=unknown" else queue
		return "$device\n$publicQueue\n$sizes\n"
	}
}
