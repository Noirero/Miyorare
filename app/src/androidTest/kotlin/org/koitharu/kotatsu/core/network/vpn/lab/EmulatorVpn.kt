package org.koitharu.kotatsu.core.network.vpn.lab

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import java.util.function.Supplier
import kotlin.concurrent.thread

internal fun evidence(text: String) {
	Log.i("MiyoVpnProbe", text)
}

internal fun awaitEvidence(label: String, timeout: Long = 8000, predicate: () -> Boolean) {
	val deadline = SystemClock.elapsedRealtime() + timeout
	while (!predicate()) {
		check(SystemClock.elapsedRealtime() < deadline) { "Missing Android VPN evidence: $label" }
		SystemClock.sleep(50)
	}
}

/** Instrumented UID owns the real Android VPN. No test key, packet forwarding or app-op grants. */
internal class EmulatorVpn(
	private val host: ActivityScenario<ComponentActivity>,
	private val onLoss: (Network) -> Unit,
) : Closeable, ServiceConnection {
	private val instrumentation = InstrumentationRegistry.getInstrumentation()
	private val context = instrumentation.targetContext
	private val manager = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
	private val component = ComponentName(context, "org.koitharu.kotatsu.core.network.vpn.VpnTestHost")
	private val pm = context.packageManager
	private val connected = CountDownLatch(1)
	private val revoked = CountDownLatch(1)
	private val tun = AtomicReference<ParcelFileDescriptor?>()
	private var bound = false
	private var enabled = false
	@Volatile private var pinned: Network? = null
	private var observing = false
	private val ready = ConcurrentHashMap.newKeySet<Network>()
	private val callback = object : ConnectivityManager.NetworkCallback() {
		override fun onLinkPropertiesChanged(network: Network, links: LinkProperties) {
			// Polling allNetworks can see an address before netd installs its routes.
			// Use the ordered callback, and require positive packet evidence after binding.
			val routes = links.routes.filter { it.isDefaultRoute && it.`interface` == links.interfaceName }
			if (links.interfaceName != null &&
				links.linkAddresses.any { it.address.hostAddress == "192.0.2.1" } &&
				links.dnsServers.any { it.hostAddress == "192.0.2.53" } &&
				routes.any { it.destination.address is Inet4Address } &&
				routes.any { it.destination.address is Inet6Address }
			) {
				if (ready.add(network)) evidence("VPN callback: both default routes and test DNS present")
			} else if (ready.remove(network)) onLoss(network)
		}

		override fun onLost(network: Network) {
			ready.remove(network)
			onLoss(network)
			evidence("VPN callback: lost")
		}
	}
	private lateinit var service: VpnService
	val packets = ConcurrentHashMap.newKeySet<String>()

	@Suppress("DEPRECATION")
	private fun networks() = manager.allNetworks.filter {
		manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
	}

	@Suppress("DEPRECATION")
	fun requestPermission() {
		check(Build.VERSION.SDK_INT == 35 && "x86_64" in Build.SUPPORTED_ABIS &&
			Build.HARDWARE in setOf("ranchu", "goldfish") && context.packageName == "org.noirero.miyorare.debug"
		) { "Use a disposable Android 15 x86_64 emulator, never a personal device" }
		check(networks().isEmpty() && manager.boundNetworkForProcess == null) { "Existing VPN/binding" }
		check(pm.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
		val info = pm.getServiceInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
		check(!info.enabled && !info.exported && info.permission == "android.permission.BIND_VPN_SERVICE")
		pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
		enabled = true
		val consent = VpnService.prepare(context)
		if (consent != null) {
			evidence("permission=requested via VpnService.prepare")
			host.onActivity { it.startActivityForResult(consent, 320) }
			acceptSystemDialog()
		} else {
			evidence("permission=existing Android consent")
		}
		awaitEvidence("Android grant") { VpnService.prepare(context) == null }
		evidence("permission=confirmed by Android")
		val intent = Intent("org.noirero.miyorare.debug.VPN_TEST").setComponent(component)
		bound = context.bindService(intent, this, Context.BIND_AUTO_CREATE)
		check(bound && connected.await(6, TimeUnit.SECONDS)) { "Could not bind test VPN host" }
		manager.registerNetworkCallback(
			NetworkRequest.Builder().clearCapabilities().addTransportType(NetworkCapabilities.TRANSPORT_VPN).build(),
			callback,
		)
		observing = true
	}

	private fun acceptSystemDialog() {
		val automation = instrumentation.uiAutomation
		var clicked = false
		try {
			awaitEvidence("system VPN consent button", 12000) {
				val root = automation.rootInActiveWindow ?: return@awaitEvidence false
				if (root.packageName?.toString() != "com.android.vpndialogs") return@awaitEvidence false
				val button = root.findAccessibilityNodeInfosByViewId("android:id/button1")
					.firstOrNull { it.isVisibleToUser && it.isEnabled && it.isClickable }
					?: root.findAccessibilityNodeInfosByText(context.getString(android.R.string.ok))
						.firstOrNull { it.isVisibleToUser && it.isEnabled && it.isClickable }
				clicked = button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
				clicked
			}
		} finally {
			evidence("system dialog positive action=$clicked")
		}
	}

	@Suppress("UNCHECKED_CAST")
	override fun onServiceConnected(name: ComponentName, binder: IBinder) {
		service = (binder as Supplier<*>).get() as VpnService
		(binder as Consumer<Runnable>).accept(Runnable {
			pinned?.let(onLoss)
			tun.getAndSet(null)?.close()
			evidence("onRevoke=received")
			revoked.countDown()
		})
		connected.countDown()
	}

	override fun onServiceDisconnected(name: ComponentName) {
		pinned?.let(onLoss)
		tun.getAndSet(null)?.close()
	}

	fun open(): Network {
		check(tun.get() == null && VpnService.prepare(context) == null)
		packets.clear()
		val descriptor = checkNotNull(service.Builder()
			.setSession("Miyorare CI test sink")
			.addAllowedApplication(context.packageName)
			.addAddress("192.0.2.1", 32)
			.addAddress("2001:db8::1", 128)
			.addDnsServer("192.0.2.53")
			.addRoute("0.0.0.0", 0)
			.addRoute("::", 0)
			.setBlocking(false)
			.establish()) { "Android declined the TUN" }
		tun.set(descriptor)
		thread(name = "vpn-test-sink", isDaemon = true) { observe(descriptor) }
		var current: Network? = null
		awaitEvidence("VPN callback with address, IPv4/IPv6 default routes and DNS") {
			current = networks().singleOrNull { it != pinned && it in ready }
			current != null
		}
		val network = checkNotNull(current)
		check(manager.bindProcessToNetwork(network))
		pinned = network
		check(live(network))
		evidence("TUN established for target UID only, process bound")
		return network
	}

	fun live(network: Network): Boolean = tun.get() != null && manager.boundNetworkForProcess == network &&
		network in ready && network in networks() && revoked.count != 0L

	private fun observe(descriptor: ParcelFileDescriptor) {
		val bytes = ByteArray(65535)
		val destination = byteArrayOf(-64, 0, 2, 2)
		val peer = TunnelPeer { id ->
			if (packets.add(id)) evidence("TUN exchange=$id")
		}
		while (tun.get() === descriptor) {
			val size = try {
				Os.read(descriptor.fileDescriptor, bytes, 0, bytes.size)
			} catch (error: ErrnoException) {
				if (error.errno == OsConstants.EAGAIN) {
					SystemClock.sleep(10)
					continue
				}
				if (tun.get() === descriptor) evidence("TUN read error errno=${error.errno}")
				break
			}
			if (size <= 0 || tun.get() !== descriptor) break
			val reply = peer.reply(bytes, size)
			if (reply != null) {
				try {
					if (Os.write(descriptor.fileDescriptor, reply, 0, reply.size) != reply.size) {
						evidence("incomplete test TUN reply")
					}
				} catch (error: ErrnoException) {
					if (tun.get() === descriptor) evidence("TUN reply error errno=${error.errno}")
				}
			}
			val probe = Probe.packet(bytes, size, destination) ?: continue
			val id = if (probe == Probe.DNS) {
				// Parse the first uncompressed question only, never log packet bytes.
				val offset = (bytes[0].toInt() and 15) * 4 + 20
				val type = bytes[offset + bytes[offset].toInt() + 8].toInt() and 255
				"DNS$type"
			} else probe.name
			if (packets.add(id)) evidence("TUN observed=$id")
		}
	}

	fun drop() {
		val old = checkNotNull(pinned)
		tun.getAndSet(null)?.close()
		awaitEvidence("VPN gone after closing descriptor") { old !in ready && old !in networks() }
		evidence("descriptor closed, network lost, no explicit unbind")
	}

	@Suppress("DEPRECATION")
	fun revoke() {
		// A second package requests its own consent. Calling prepare() again from the
		// first package here could automatically reclaim the VPN and mask the revocation.
		val second = Intent().setClassName(
			instrumentation.context.packageName,
			"org.koitharu.kotatsu.core.network.vpn.lab.SecondVpnConsentActivity",
		)
		host.onActivity { it.startActivityForResult(second, 321) }
		acceptSystemDialog()
		check(revoked.await(8, TimeUnit.SECONDS)) { "Missing OS onRevoke callback" }
		awaitEvidence("route removed on takeover") { pinned !in networks() }
	}

	/** Only reached on the disposable emulator after genuine revocation. Restore both radios. */
	@Suppress("DEPRECATION")
	fun exerciseNetworkChanges(checkHeld: (String) -> Unit) {
		fun shell(command: String): String {
			val result = instrumentation.uiAutomation.executeShellCommand(command)
			return ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().use { it.readText().trim() }
		}
		fun has(type: Int) = manager.allNetworks.any {
			manager.getNetworkCapabilities(it)?.hasTransport(type) == true
		}
		fun waitFor(label: String, predicate: () -> Boolean) {
			val end = SystemClock.elapsedRealtime() + 5000
			while (!predicate() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
			evidence("$label observed=${predicate()}")
		}
		check(revoked.count == 0L && networks().isEmpty())
		if (shell("settings get global airplane_mode_on") != "0") {
			evidence("airplane baseline unknown, no radio changes")
			return
		}
		val wifi = has(NetworkCapabilities.TRANSPORT_WIFI)
		val online = manager.activeNetwork != null
		try {
			if (wifi) {
				shell("svc wifi disable")
				waitFor("Wi-Fi to cellular") {
					!has(NetworkCapabilities.TRANSPORT_WIFI) && has(NetworkCapabilities.TRANSPORT_CELLULAR)
				}
				checkHeld("Wi-Fi disabled")
			} else evidence("Wi-Fi transport absent at baseline")
			shell("cmd connectivity airplane-mode enable")
			waitFor("airplane on") {
				shell("settings get global airplane_mode_on") == "1" &&
					!has(NetworkCapabilities.TRANSPORT_CELLULAR) && !has(NetworkCapabilities.TRANSPORT_WIFI)
			}
			checkHeld("airplane")
		} finally {
			shell("cmd connectivity airplane-mode disable")
			if (wifi) shell("svc wifi enable")
			awaitEvidence("emulator network restored", 20000) {
				shell("settings get global airplane_mode_on") == "0" &&
					(!online || manager.activeNetwork != null) &&
					(!wifi || has(NetworkCapabilities.TRANSPORT_WIFI))
			}
			evidence("emulator network restored")
		}
		checkHeld("network-restored")
	}

	fun off() {
		tun.getAndSet(null)?.close()
		if (pinned != null) check(manager.bindProcessToNetwork(null))
		pinned = null
	}

	override fun close() {
		try {
			off()
		} finally {
			if (observing) manager.unregisterNetworkCallback(callback)
			if (bound) context.unbindService(this)
			if (enabled) {
				pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
				evidence("test service restored to disabled manifest default")
			}
		}
	}
}
