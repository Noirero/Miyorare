package org.koitharu.kotatsu.core

import android.app.Application
import org.koitharu.kotatsu.core.network.vpn.VpnNetwork
import androidx.lifecycle.ProcessLifecycleOwner
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import androidx.annotation.WorkerThread
import androidx.appcompat.app.AppCompatDelegate
import androidx.hilt.work.HiltWorkerFactory
import androidx.preference.PreferenceManager
import androidx.room.InvalidationTracker
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.internal.platform.PlatformRegistry
import org.acra.ACRA
import org.acra.config.dialog
import org.acra.data.StringFormat
import org.acra.ktx.initAcra
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.logs.AppLogger
import org.koitharu.kotatsu.core.os.AppValidator
import org.koitharu.kotatsu.core.os.RomCompat
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.RestoredPreferencePolicy
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.ui.dialog.CrashDialogActivity
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.domain.FavouriteDownloadOwnershipIndex
import org.koitharu.kotatsu.favourites.domain.LegacyFavouriteDownloadReconciler
import org.koitharu.kotatsu.favourites.domain.ExhentaiPresenceDiscovery
import org.koitharu.kotatsu.favourites.domain.ExhentaiPresenceLifecycleObserver
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.parsers.util.suspendlazy.getOrNull
import org.koitharu.kotatsu.settings.sources.catalog.EXTENSION_APK_PREFIX
import org.koitharu.kotatsu.settings.work.WorkScheduleManager
import org.koitharu.kotatsu.tsuki.EhentaiSessionManager
import org.koitharu.kotatsu.widget.common.WidgetThemeWatcher

@dagger.hilt.android.migration.CustomInject
@HiltAndroidApp
open class BaseApp : Application(), Configuration.Provider {

	@Inject
	lateinit var databaseObserversProvider: Provider<Set<@JvmSuppressWildcards InvalidationTracker.Observer>>

	@Inject
	lateinit var activityLifecycleCallbacks: Set<@JvmSuppressWildcards ActivityLifecycleCallbacks>

	@Inject
	lateinit var database: Provider<MangaDatabase>

	@Inject
	lateinit var settings: AppSettings

	@Inject
	lateinit var appLogger: AppLogger

	@Inject
	lateinit var workerFactory: HiltWorkerFactory

	@Inject
	lateinit var appValidator: AppValidator

	@Inject
	lateinit var workScheduleManager: WorkScheduleManager

	@Inject
	lateinit var localMangaIndexProvider: Provider<LocalMangaIndex>

	@Inject
	lateinit var favouriteDownloadOwnershipIndexProvider: Provider<FavouriteDownloadOwnershipIndex>

	@Inject
	lateinit var legacyFavouriteDownloadReconcilerProvider: Provider<LegacyFavouriteDownloadReconciler>

	@Inject
	lateinit var exhentaiPresenceDiscoveryProvider: Provider<ExhentaiPresenceDiscovery>

	@Inject
	@LocalStorageChanges
	lateinit var localStorageChanges: MutableSharedFlow<LocalManga?>

	@Inject
	lateinit var ehentaiSessionManager: EhentaiSessionManager

	private val widgetThemeWatcher by lazy { WidgetThemeWatcher(this) }

	override val workManagerConfiguration: Configuration
		get() = Configuration.Builder()
			.setWorkerFactory(workerFactory)
			.build()

	// Only the PDF compatibility service has an isolated UID. It receives descriptors over
	// Binder and must never initialize the database, preferences, network or background work.
	protected val isIsolatedPdfWorker: Boolean get() = !android.os.Process.isApplicationUid(android.os.Process.myUid())

	override fun onCreate() {
		super.onCreate()
		if (isIsolatedPdfWorker) return
		dagger.hilt.android.migration.CustomInjection.inject(this)
		PlatformRegistry.applicationContext = this // TODO replace with OkHttp.initialize
		if (ACRA.isACRASenderServiceProcess()) {
			return
		}
		// A category refresh lives only as long as its in-memory job.
		org.koitharu.kotatsu.favourites.ui.container.RefreshNotifications(this).clear()
		// Link handling is no longer a setting; re-enable the alias for users who turned it off before.
		val linksAlias = ComponentName(this, "org.koitharu.kotatsu.details.ui.DetailsByLinkActivity")
		if (packageManager.getComponentEnabledSetting(linksAlias) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
			packageManager.setComponentEnabledSetting(
				linksAlias,
				PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
				PackageManager.DONT_KILL_APP,
			)
		}
		AppCompatDelegate.setDefaultNightMode(settings.theme)
		settings.subscribe(widgetThemeWatcher)
		// Keep default platform security provider.
		setupActivityLifecycleCallbacks()
		appLogger.initialize()
		cleanupDownloadedExtensionApks()
		processLifecycleScope.launch(Dispatchers.IO) {
			// Credentials are restored silently from app-private encrypted storage; never log values.
			runCatching { ehentaiSessionManager.prepareForRuntime() }
		}
		processLifecycleScope.launch {
			ACRA.errorReporter.putCustomData("isOriginalApp", appValidator.isOriginalApp.getOrNull().toString())
			ACRA.errorReporter.putCustomData("isMiui", RomCompat.isMiui.getOrNull().toString())
		}
		processLifecycleScope.launch(Dispatchers.Default) {
			setupDatabaseObservers()
		}
		processLifecycleScope.launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
			localStorageChanges.collect(localMangaIndexProvider.get())
		}
		processLifecycleScope.launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
			// Incremental only: this records emitted download paths and never scans storage at startup.
			localStorageChanges.collect(favouriteDownloadOwnershipIndexProvider.get())
		}
		processLifecycleScope.launch(Dispatchers.IO) {
			// One-shot indexed compatibility repair; ordinary Favourites never scans storage.
			runCatchingCancellable { legacyFavouriteDownloadReconcilerProvider.get().reconcileOnce() }
				.onFailure(Throwable::printStackTraceDebug)
		}
		ProcessLifecycleOwner.get().lifecycle.addObserver(
			ExhentaiPresenceLifecycleObserver(
				scope = processLifecycleScope,
				prefs = PreferenceManager.getDefaultSharedPreferences(this),
				scan = { full ->
					// Resolve the lazy scanner and Room dependencies off the main thread as before.
					withContext(Dispatchers.IO) { exhentaiPresenceDiscoveryProvider.get().run(full) }
				},
			),
		)
		workScheduleManager.init()
	}

	override fun attachBaseContext(base: Context) {
		super.attachBaseContext(base)
		if (isIsolatedPdfWorker) return
		VpnNetwork.gate.restore(base.noBackupFilesDir)
		initializeInstallDefaults(base)
		if (ACRA.isACRASenderServiceProcess()) {
			return
		}
		// Repair the known type collision before Hilt, providers, or worker scheduling read settings.
		if (!RestoredPreferencePolicy.repairAutoUpdateExtensions(PreferenceManager.getDefaultSharedPreferences(base))) {
			android.util.Log.w("BaseApp", "Could not persist restored preference repair; will retry on next startup")
		}
		// Restore classification metadata before providers, Hilt consumers, or activities resolve sources.
		// This reads the existing preference only; it does not start an extension scan.
		MihonExtensionManager.restoreNovelIdentity(PreferenceManager.getDefaultSharedPreferences(base))
		initAcra {
			buildConfigClass = BuildConfig::class.java
			reportFormat = StringFormat.JSON
			
			dialog {
				// CrashDialogActivity brings its own title/text/buttons
				reportDialogClass = CrashDialogActivity::class.java
			}
		}
	}

	/**
	 * Modern is the default only for a genuinely fresh install. Existing installs without the new
	 * preference are pinned to Classic once so an upgrade never changes the user's established UI.
	 * An already saved Classic/Modern choice always wins.
	 */
	private fun initializeInstallDefaults(context: Context) {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		if (prefs.contains(MiyorareAppearance.KEY_DESIGN_STYLE)) return

		val hadExistingPreferences = prefs.all.isNotEmpty()
		val isFreshPackageInstall = runCatching {
			context.packageManager.getPackageInfo(context.packageName, 0).let { packageInfo ->
				packageInfo.firstInstallTime == packageInfo.lastUpdateTime
			}
		}.getOrDefault(false)
		val fresh = !hadExistingPreferences && isFreshPackageInstall
		if (fresh) DownloadDestinationStore.initializeUnusedFallback(context)
		val defaultStyle = if (fresh) MiyorareDesignStyle.MODERN else MiyorareDesignStyle.CLASSIC

		// Persist synchronously because this runs before Hilt/AppSettings and Activity theme reads.
		prefs.edit()
			.putString(MiyorareAppearance.KEY_DESIGN_STYLE, defaultStyle.name)
			.commit()
	}

	@WorkerThread
	private fun setupDatabaseObservers() {
		val tracker = database.get().invalidationTracker
		databaseObserversProvider.get().forEach {
			tracker.addObserver(it)
		}
	}

	private fun setupActivityLifecycleCallbacks() {
		activityLifecycleCallbacks.forEach {
			registerActivityLifecycleCallbacks(it)
		}
	}

	private fun cleanupDownloadedExtensionApks() {
		runCatching {
			// Filter names before allocating File objects and stat'ing unrelated cache entries.
			cacheDir.listFiles { _, name -> name.startsWith(EXTENSION_APK_PREFIX) }?.forEach { file ->
				if (file.isFile) {
					file.delete()
				}
			}
			// Older builds downloaded extensions into the external files dir; drop the leftovers.
			getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
				?.listFiles { _, name -> name.endsWith(".apk", ignoreCase = true) }
				?.forEach { file ->
					if (file.isFile) {
						file.delete()
					}
				}
		}
	}
}
