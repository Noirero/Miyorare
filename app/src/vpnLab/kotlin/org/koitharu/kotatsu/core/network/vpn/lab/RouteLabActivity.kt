package org.koitharu.kotatsu.core.network.vpn.lab

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Bundle
import android.os.IBinder
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.network.vpn.VpnStatus
import java.io.File

/**
 * Run only on an isolated emulator with a loopback observer. No inputs from intents.
 * Start with a control, arm, repeat pending and connected, then drop or revoke in Settings.
 * Retain the stale binding until explicit Off. Repeat with Wi-Fi/data switches, airplane
 * mode and process death. A restart must retain the latch but must not bring the VPN up.
 */
class RouteLabActivity : Activity(), ServiceConnection {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
	private val latch by lazy { File(noBackupFilesDir, "probe-armed") }
	private val cm by lazy { checkNotNull(getSystemService(ConnectivityManager::class.java)) }
	private lateinit var output: TextView
	private lateinit var isolatedDns: CheckBox
	private lateinit var probes: RouteProbes
	private var service: RouteLabService? = null
	private var pin: Network? = null
	private var phase = "control"
	private var batch: Job? = null
	private var bound = false
	private var watching = false
	private var guardedBatch = false
	private val monitor = object : ConnectivityManager.NetworkCallback() {
		override fun onLost(network: Network) {
			runOnUiThread {
				if (!isDestroyed && network == pin && phase == "tun") lost("lost")
			}
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		if (!RouteLabService.isEmulator() || packageName != "org.noirero.miyorare.debug.vpnlab") {
			finish()
			return
		}
		if (latch.exists()) phase = "restart"
		output = TextView(this)
		probes = RouteProbes(this, ::report)
		val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		fun action(label: String, block: () -> Unit) {
			panel.addView(Button(this).apply {
				text = label
				setOnClickListener { block() }
			})
		}
		panel.addView(TextView(this).apply {
			text = "Empty emulator only. Block external access. Start the loopback observer first. " +
				"The comparison deliberately bypasses the app gate for synthetic traffic only."
		})
		isolatedDns = CheckBox(this).apply {
			text = "Also test DNS. Only with local DNS observer, private DNS off and external access blocked."
		}
		panel.addView(isolatedDns)
		action("Run guarded probes") { runBatch(compare = false) }
		action("Compare without gate (synthetic only)") { runBatch(compare = true) }
		action("Arm, no tunnel yet") {
			if (!latch.exists() && batch?.isActive != true && !anyVpn() && cm.boundNetworkForProcess == null) {
				if (latch.createNewFile()) {
					phase = "pending"
					report("Armed")
				}
			} else report("Busy, already armed or another VPN/binding is present")
		}
		action("Request Android consent and open sink") { prepareSink() }
		action("Drop sink, keep armed") {
			if (latch.exists()) {
				service?.drop()
				lost("lost")
			}
		}
		action("Explicit off") {
			if (batch?.isActive == true) {
				report("Wait for probes to finish")
			} else if (latch.exists()) {
				service?.drop()
				if (cm.bindProcessToNetwork(null) && latch.delete()) {
					pin = null
					phase = "off"
					report("Off. Repeat the control")
				} else report("Off failed, still armed")
			}
		}
		panel.addView(output)
		setContentView(ScrollView(this).apply { addView(panel) })
		val request = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
			.addTransportType(NetworkCapabilities.TRANSPORT_VPN).build()
		cm.registerNetworkCallback(request, monitor)
		watching = true
		val intent = Intent(this, RouteLabService::class.java).setAction(RouteLabService.ACTION)
		bound = bindService(intent, this, BIND_AUTO_CREATE)
		report("Check host hits separately. Silence is inconclusive.")
	}

	private fun report(message: String) {
		runOnUiThread {
			if (!isDestroyed) output.text = "[$phase] $message\n" + output.text.take(1800)
		}
	}

	override fun onServiceConnected(name: ComponentName, binder: IBinder) {
		val sink = (binder as RouteLabService.Control).service
		service = sink
		sink.observed = { event ->
			runOnUiThread {
				if (service !== sink || isDestroyed) return@runOnUiThread
				if (latch.exists() && sink.revoked && phase != "revoked") lost("revoked")
				report(event)
			}
		}
	}

	override fun onServiceDisconnected(name: ComponentName) {
		service = null
		if (latch.exists()) lost("lost")
	}

	private fun lost(reason: String) {
		phase = reason
		if (guardedBatch) {
			batch?.cancel()
			probes.stopWeb()
		}
		report("No automatic unbind. Guarded work cancelled on loss.")
	}

	@Suppress("DEPRECATION")
	private fun anyVpn() = cm.allNetworks.any {
		cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
	}

	private fun matches(net: Network) =
		cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true &&
			cm.getLinkProperties(net)?.linkAddresses?.any { it.address.hostAddress == RouteLabService.V4 } == true

	private fun prepareSink() {
		if (!latch.exists() || service == null || batch?.isActive == true || anyVpn()) {
			report("Arm first. Refusing busy or existing VPN")
			return
		}
		val consent = VpnService.prepare(this)
		if (consent == null) openSink() else startActivityForResult(consent, 31)
	}

	@Deprecated("Used only in the emulator lab")
	override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
		super.onActivityResult(requestCode, resultCode, data)
		if (requestCode == 31 && resultCode == RESULT_OK) openSink() else report("No grant, still armed")
	}

	@Suppress("DEPRECATION")
	private fun openSink() {
		val sink = service ?: return
		if (!latch.exists() || anyVpn() || batch?.isActive == true) return
		batch = scope.launch {
			try {
				sink.establishSink()
				val net = withTimeoutOrNull(5000) {
					var found: Network? = null
					while (found == null && sink.running) {
						found = cm.allNetworks.singleOrNull(::matches)
						if (found == null) delay(50)
					}
					found
				}
				if (net != null && sink.running && matches(net) && cm.bindProcessToNetwork(net)) {
					pin = net
					phase = "tun"
					report("Bound to dummy sink, not a verified VPN")
				} else {
					sink.drop()
					lost("lost")
				}
			} catch (error: Exception) {
				sink.drop()
				lost("lost")
				report(error.javaClass.simpleName)
			}
		}
	}

	private fun runBatch(compare: Boolean) {
		if (batch?.isActive == true || service == null) return
		// This fixture must never inherit proxies, an image relay or a public DoH provider.
		val prefs = PreferenceManager.getDefaultSharedPreferences(this)
		if (cm.defaultProxy != null || listOf("proxy_type_2", "images_proxy", "images_proxy_2", "doh").any(prefs::contains)) {
			report("Refusing non-pristine network preferences. Use a clean, isolated emulator.")
			return
		}
		val armed = latch.exists()
		val network = pin
		val live = armed && service?.running == true && network != null &&
			cm.boundNetworkForProcess == network && matches(network)
		if (armed && phase == "tun" && !live) lost("lost")
		if (!live && anyVpn()) {
			report("Refusing traffic on another VPN")
			return
		}
		// This status is a test input only. Never submit synthetic evidence to VpnSessionPolicy.
		val simulated = when {
			!armed -> VpnStatus.Off
			live -> VpnStatus.Connected
			else -> VpnStatus.AwaitingDecision
		}
		if (!compare && !admit(simulated, live)) {
			report("HELD before dispatch")
			return
		}
		guardedBatch = !compare
		report(if (compare) "Raw comparison, no app gate" else "Guard + socket pin where supported")
		batch = scope.launch {
			try {
				val mode = if (compare) "raw" else "guard"
				probes.run("$mode/$phase", network.takeIf { armed }, armed && !compare, isolatedDns.isChecked)
			} finally {
				probes.stopWeb()
				guardedBatch = false
				report("Batch ended. Compare against observer")
			}
		}
	}

	override fun onDestroy() {
		scope.cancel()
		if (::probes.isInitialized) probes.stopWeb()
		service?.observed = null
		service?.drop()
		if (watching) cm.unregisterNetworkCallback(monitor)
		if (bound) unbindService(this)
		super.onDestroy()
	}
}
