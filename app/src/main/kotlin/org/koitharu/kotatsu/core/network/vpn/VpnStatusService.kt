package org.koitharu.kotatsu.core.network.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.settings.SettingsActivity

internal const val OPEN_VPN = "org.noirero.miyorare.OPEN_VPN"

internal fun Context.vpnSettingsIntent() = Intent(this, SettingsActivity::class.java).setAction(OPEN_VPN)

internal fun visibleVpnStatus(status: VpnStatus, testing: Boolean): VpnStatus =
	if (testing && status == VpnStatus.Connected) VpnStatus.Testing else status

/** An in-app indicator also works when notification permission is withheld. No reader overlay. */
internal fun AppCompatActivity.installVpnIndicator() {
	var current: MenuItem? = null
	var indicator = VpnStatus.Off.indicator()
	addMenuProvider(object : MenuProvider {
		override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
			current = if (indicator.label == R.string.miyorare_vpn_off) null else {
				menu.add(Menu.NONE, R.string.miyorare_vpn_name, Menu.CATEGORY_SECONDARY, indicator.label)
					.setIcon(indicator.icon).apply { setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM) }
			}
		}

		override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
			if (menuItem !== current) return false
			startActivity(vpnSettingsIntent())
			return true
		}
	}, this, Lifecycle.State.STARTED)
	lifecycleScope.launch {
		repeatOnLifecycle(Lifecycle.State.STARTED) {
			VpnController.display.collect { next ->
				if (indicator != next.indicator()) {
					indicator = next.indicator()
					invalidateMenu()
				}
			}
		}
	}
}

class VpnStatusService : Service() {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
	private var observer: Job? = null

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		val controller = VpnController.get(this)
		observer?.cancel()
		try {
			ensureChannel(this)
			startForeground(ID, notification(this, VpnController.displayNow))
		} catch (_: RuntimeException) {
			controller.foregroundFailed()
			stopSelf(startId)
			return START_NOT_STICKY
		}
		observer = scope.launch {
			VpnController.display.takeWhile { status ->
				status != VpnStatus.Off && status !is VpnStatus.Failed && status != VpnStatus.AwaitingDecision
			}.collect { status ->
				try {
					getSystemService(NotificationManager::class.java)?.notify(ID, notification(this@VpnStatusService, status))
				} catch (_: RuntimeException) {
					controller.foregroundFailed()
				}
			}
			stopForeground(STOP_FOREGROUND_REMOVE)
			stopSelf(startId)
		}
		return START_NOT_STICKY
	}

	override fun onDestroy() {
		scope.cancel()
		super.onDestroy()
	}

	internal companion object {
		private const val CHANNEL = "miyorare-vpn"
		private const val ID = 0x56504E
		private const val DECISION_ID = ID + 1

		private fun ensureChannel(context: Context): NotificationManager {
			val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
			manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.miyorare_vpn_name),
				NotificationManager.IMPORTANCE_LOW))
			return manager
		}

		// Failure and permission prompts may have no running service. Keep a separate dismissible
		// notice until the next decision, without leaving a stale ongoing Connected notification.
		fun showDecision(context: Context, status: VpnStatus) {
			try {
				val manager = context.getSystemService(NotificationManager::class.java) ?: return
				if (status is VpnStatus.Failed || status == VpnStatus.AwaitingDecision ||
					status == VpnStatus.WaitingPermission
				) {
					if (manager.areNotificationsEnabled()) {
						ensureChannel(context).notify(DECISION_ID, notification(context, status, ongoing = false))
					}
				} else {
					manager.cancel(DECISION_ID)
				}
			} catch (_: RuntimeException) {
				// Notifications are optional. The in-app indicator remains available without permission.
			}
		}

		fun notification(context: Context, status: VpnStatus, ongoing: Boolean = true): Notification {
			val indicator = status.indicator()
			return Notification.Builder(context, CHANNEL)
				.setSmallIcon(indicator.icon)
				.setContentTitle(context.getString(R.string.miyorare_vpn_name))
				.setContentText(context.getString(indicator.label))
				.setOngoing(ongoing)
				.setOnlyAlertOnce(true)
				.setShowWhen(false)
				.setContentIntent(PendingIntent.getActivity(context, ID, context.vpnSettingsIntent(), PendingIntent.FLAG_IMMUTABLE))
				.build()
		}
	}
}
