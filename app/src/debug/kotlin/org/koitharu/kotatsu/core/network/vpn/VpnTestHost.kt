package org.koitharu.kotatsu.core.network.vpn

import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.Build
import java.util.function.Consumer
import java.util.function.Supplier

/** Disabled debug component. Only a local instrumentation binder can obtain the service. */
class VpnTestHost : VpnService() {
	@Volatile private var onRevoked: Runnable? = null

	private inner class Local : Binder(), Supplier<VpnService>, Consumer<Runnable> {
		override fun get(): VpnService = this@VpnTestHost
		override fun accept(value: Runnable) { onRevoked = value }
	}

	override fun onBind(intent: Intent) = when {
		intent.action == SERVICE_INTERFACE -> super.onBind(intent)
		intent.action == "org.noirero.miyorare.debug.VPN_TEST" &&
			packageName == "org.noirero.miyorare.debug" &&
			Build.HARDWARE in setOf("ranchu", "goldfish") -> Local()
		else -> null
	}

	override fun onRevoke() {
		onRevoked?.run()
		super.onRevoke()
	}
}
