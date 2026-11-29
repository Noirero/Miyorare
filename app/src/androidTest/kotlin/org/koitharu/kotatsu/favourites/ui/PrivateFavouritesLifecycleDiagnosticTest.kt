package org.koitharu.kotatsu.favourites.ui

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteHeadingPreferences
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.main.ui.protect.ProtectActivity
import java.io.File
import javax.inject.Inject
import javax.inject.Provider

/** Diagnostic only. Run on an isolated debug emulator, never a personal installation. */
@HiltAndroidTest
class PrivateFavouritesLifecycleDiagnosticTest {

	private val instrumentation = InstrumentationRegistry.getInstrumentation()
	private val context = instrumentation.targetContext
	private val securityDirectory = File.createTempFile("private-lifecycle-", ".fixture", context.cacheDir).apply {
		check(delete() && mkdir())
	}

	// Use the actual security implementation with a test-owned backing directory. Do not overwrite
	// an existing PIN or restore disk behind a live security-store singleton.
	@BindValue @JvmField val security = PrivateFavouritesSecurityStore(object : ContextWrapper(context) {
		override fun getNoBackupFilesDir(): File = securityDirectory
	})

	@get:Rule val hilt = HiltAndroidRule(this)
	@Inject lateinit var settings: AppSettings
	@Inject @BaseHttpClient lateinit var prewarmedBaseHttpClient: OkHttpClient
	@Inject lateinit var sessionProvider: Provider<PrivateFavouritesSession>

	private lateinit var session: PrivateFavouritesSession
	private val process get() = ProcessLifecycleOwner.get().lifecycle
	private val monitor get() = ActivityLifecycleMonitorRegistry.getInstance()
	private val trace = mutableListOf<String>()
	private val stages = linkedMapOf<Activity, Stage>()
	private val resumedActivities = mutableSetOf<Activity>()
	private val privatePreCreateUnlocked = mutableMapOf<Activity, Boolean>()
	private var stopCount = 0
	private var pauseHost: MainActivity? = null
	private var pendingUnlock = false
	private var pauseStopCount = -1

	private fun <T> onMain(block: () -> T): T {
		check(Looper.myLooper() != Looper.getMainLooper())
		var result: Result<T>? = null
		instrumentation.runOnMainSync { result = runCatching(block) }
		return checkNotNull(result).getOrThrow()
	}

	private fun record(event: String) {
		check(Looper.myLooper() == Looper.getMainLooper())
		val line = "${trace.size + 1} t=${SystemClock.elapsedRealtimeNanos()} thread=main $event " +
			"process=${process.currentState} stops=$stopCount unlocked=${session.isUnlocked.value} " +
			"protection=${security.protection} configured=${security.isConfigured} session=${System.identityHashCode(session)}"
		trace.add(line)
		Log.i(TAG, line)
	}

	private fun requireState(condition: Boolean, message: String) {
		if (!condition) throw AssertionError("$message\n${trace.joinToString("\n")}")
	}

	private fun await(message: String, condition: () -> Boolean) {
		val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
		do {
			if (onMain(condition)) return
			SystemClock.sleep(40)
		} while (SystemClock.uptimeMillis() < deadline)
		onMain { requireState(condition(), message) }
	}

	private val processObserver = LifecycleEventObserver { _, event ->
		if (event == Lifecycle.Event.ON_STOP) stopCount++
		// Observer ordering is not assumed. Assertions sample state later, after dispatch returns.
		record("process callback $event")
	}

	private val activityObserver = ActivityLifecycleCallback { activity, stage ->
		if (activity is MainActivity || activity is FavouritesActivity || activity is ProtectActivity) {
			stages[activity] = stage
			if (stage == Stage.RESUMED) resumedActivities.add(activity)
			if (stage == Stage.PRE_ON_CREATE && activity is FavouritesActivity) {
				privatePreCreateUnlocked[activity] = session.isUnlocked.value
			}
			val identity = when {
				stage == Stage.CREATED && activity is FavouritesActivity -> activity.privateSession === session
				stage == Stage.CREATED && activity is ProtectActivity -> activity.privateSession === session
				else -> null
			}
			record("${activity.javaClass.simpleName} ${System.identityHashCode(activity)} $stage sameSession=$identity")
		}
		if (activity === pauseHost && stage == Stage.PAUSED &&
			process.currentState.isAtLeast(Lifecycle.State.STARTED) && !session.isUnlocked.value &&
			monitor.getActivitiesInStage(Stage.RESUMED).none { it !== activity }
		) {
			pauseHost = null
			pauseStopCount = stopCount
			record("A before unlock at last host pause")
			session.unlock()
			pendingUnlock = session.isUnlocked.value
			record("A after unlock at last host pause")
		}
	}

	private fun privateIntent() = Intent(context, FavouritesActivity::class.java)
		.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)

	private fun closeObservedActivities() = onMain {
		stages.filterValues { it != Stage.DESTROYED }.keys.toList().forEach { activity ->
			if (!activity.isFinishing && !activity.isDestroyed) activity.finish()
		}
	}

	@After fun deleteFixtureDirectory() {
		check(securityDirectory.deleteRecursively())
	}

	@Test fun pendingStopRelocksAndForegroundReturnsToNormalWithProtection() {
		check(context.packageName == "org.noirero.miyorare.debug") { "Disposable debug installation required" }
		hilt.inject()
		check(::prewarmedBaseHttpClient.isInitialized)
		onMain {
			if (!WorkManager.isInitialized()) {
				WorkManager.initialize(context, Configuration.Builder().build())
			}
		}
		val oldOnboarding = settings.isOnboardingCompleted
		val oldStyle = settings.miyorareDesignStyle
		val oldNav = settings.mainNavItems
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val headingKey = FavouriteHeadingPreferences.KEY_COLLAPSED
		val oldHeading = if (prefs.contains(headingKey)) prefs.getBoolean(headingKey, false) else null
		var observersRegistered = false
		var testFailure: Throwable? = null
		try {
			check(!security.isConfigured && !security.hasPin)
			security.setPin("2468") // Synthetic fixture credential; never logged.
			security.protection = PrivateFavouritesProtection.PIN
			settings.isOnboardingCompleted = true
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			settings.mainNavItems = listOf(NavItem.HISTORY, NavItem.FAVORITES, NavItem.EXPLORE, NavItem.UPDATED)
			check(prefs.edit().putBoolean(headingKey, false).commit())
			onMain {
				session = sessionProvider.get()
				requireState(security.isConfigured && security.protection == PrivateFavouritesProtection.PIN, "PIN fixture not configured")
				session.lock()
				process.addObserver(processObserver)
				monitor.addLifecycleCallback(activityObserver)
				observersRegistered = true
			}
			await("Initial process did not settle in background") { process.currentState == Lifecycle.State.CREATED }

			// A: force the suspected ordering using the real last-activity pause and real process stop.
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { host ->
				host.onActivity { activity ->
					activity.bottomNav?.selectedItemId = R.id.nav_history
					requireState(process.currentState == Lifecycle.State.RESUMED && !session.isUnlocked.value, "A requires foreground and locked initial session")
					pauseHost = activity
				}
			}
			onMain { requireState(pendingUnlock && pauseStopCount >= 0, "A did not unlock before process stop") }
			await("A did not receive genuine process stop and relock") {
				stopCount == pauseStopCount + 1 && process.currentState == Lifecycle.State.CREATED && !session.isUnlocked.value
			}
			onMain {
				record("A relock confirmed after dispatch, before Private launch")
				context.startActivity(privateIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
			}
			await("A authentication redirect not observed") {
				stages.any { (a, s) -> a is FavouritesActivity && s == Stage.DESTROYED } &&
				monitor.getActivitiesInStage(Stage.RESUMED).any { it is ProtectActivity }
			}
			onMain {
				val privateActivity = stages.keys.filterIsInstance<FavouritesActivity>().single()
				val protect = monitor.getActivitiesInStage(Stage.RESUMED).filterIsInstance<ProtectActivity>().single()
				requireState(privateActivity.privateSession === session && protect.privateSession === session, "A session identity mismatch")
				requireState(protect.privateSecurity === security, "A security-store identity mismatch")
				requireState(protect.intent.getBooleanExtra(ProtectActivity.EXTRA_PRIVATE_FAVOURITES, false), "A wrong authentication destination")
				requireState(privatePreCreateUnlocked[privateActivity] == false, "A did not enter Private with a locked session")
				requireState(privateActivity !in resumedActivities, "A unexpectedly resumed Private")
				requireState(!session.isUnlocked.value && security.isConfigured && security.protection == PrivateFavouritesProtection.PIN, "A redirect must keep configured protection and session locked")
				requireState(protect.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0, "A secure authentication window missing")
				record("A expected redirect confirmed; Private destroyed without resume")
			}
			closeObservedActivities()
			await("A cleanup did not settle") { process.currentState == Lifecycle.State.CREATED && !session.isUnlocked.value }

			// B: retain a genuinely resumed host, avoid CLEAR_TASK, and navigate using the actual title.
			var bStopCount = -1
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { host ->
				host.onActivity { activity ->
					activity.bottomNav?.selectedItemId = R.id.nav_history
					activity.supportFragmentManager.executePendingTransactions()
					requireState(activity.bottomNav?.selectedItemId == R.id.nav_history, "B previous tab must be History")
					requireState(process.currentState == Lifecycle.State.RESUMED && !session.isUnlocked.value, "B requires foreground and locked initial session")
					bStopCount = stopCount
					record("B before foreground unlock")
					session.unlock()
					requireState(session.isUnlocked.value, "B unlock failed")
					record("B after foreground unlock, starting Private from host")
					activity.startActivity(privateIntent())
				}
				await("B Private did not resume") {
					monitor.getActivitiesInStage(Stage.RESUMED).any { it is FavouritesActivity }
				}
				onMain {
					val activity = monitor.getActivitiesInStage(Stage.RESUMED).filterIsInstance<FavouritesActivity>().single()
					requireState(activity.privateSession === session, "B session identity mismatch")
					requireState(privatePreCreateUnlocked[activity] == true, "B did not enter Private with an unlocked session")
					requireState(stopCount == bStopCount && session.isUnlocked.value && security.isConfigured && security.protection == PrivateFavouritesProtection.PIN, "B intervening stop/relock or protection changed")
					requireState(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0, "B secure window missing")
					activity.supportFragmentManager.executePendingTransactions()
					val workspace = activity.supportFragmentManager.fragments.filterIsInstance<PrivateWorkspaceFragment>().firstOrNull()
					requireState(workspace != null, "B Private workspace missing")
					checkNotNull(workspace).childFragmentManager.executePendingTransactions()
					val title = activity.findViewById<TextView>(R.id.text_favourites_title)
					requireState(title?.isShown == true, "B title not visible")
					record("B Private resumed; clicking visible title")
					requireState(checkNotNull(title).performClick(), "B title click was not handled")
				}
				await("B Private title did not return to Normal Favorites") {
					monitor.getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>()
						.any { it.bottomNav?.selectedItemId == R.id.nav_favorites }
				}
				onMain {
					requireState(stopCount == bStopCount && session.isUnlocked.value, "B unexpected relock before destination")
					requireState(stages.keys.filterIsInstance<ProtectActivity>().size == 1, "B unexpected authentication redirect")
					record("B Normal Favorites destination confirmed")
				}
			}
			closeObservedActivities()
			await("B genuine background did not lock protected session") {
				stopCount > bStopCount && process.currentState == Lifecycle.State.CREATED && !session.isUnlocked.value
			}
			onMain { record("B genuine background relock confirmed; paired assertions complete") }
		} catch (failure: Throwable) {
			testFailure = failure
			throw failure
		} finally {
			try {
				try {
					if (observersRegistered) {
						try {
							onMain { pauseHost = null }
							closeObservedActivities()
							await("Diagnostic activities did not settle during cleanup") {
								stages.values.all { it == Stage.DESTROYED } && process.currentState == Lifecycle.State.CREATED
							}
						} finally {
							onMain {
								monitor.removeLifecycleCallback(activityObserver)
								process.removeObserver(processObserver)
								session.lock()
								// This singleton belongs to the disposable Hilt test component.
								process.removeObserver(session)
							}
						}
					}
				} finally {
					settings.isOnboardingCompleted = oldOnboarding
					settings.setMiyorareDesignStyle(oldStyle)
					settings.mainNavItems = oldNav
					val edit = prefs.edit()
					if (oldHeading == null) edit.remove(headingKey) else edit.putBoolean(headingKey, oldHeading)
					check(edit.commit())
				}
			} catch (cleanupFailure: Throwable) {
				val original = testFailure
				if (original == null) throw cleanupFailure
				original.addSuppressed(cleanupFailure)
			}
		}
	}

	private companion object {
		const val TAG = "PrivateLifecycleAB"
		const val TIMEOUT_MS = 8_000L
	}
}
