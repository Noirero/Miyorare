package org.koitharu.kotatsu.core.network.vpn.lab

import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Bound while the lab activity exists. Deliberately no transport, config files or forwarding. */
class RouteLabService : VpnService() {
	internal inner class Control : Binder() {
		val service get() = this@RouteLabService
	}

	private val descriptor = AtomicReference<ParcelFileDescriptor?>()
	val running get() = descriptor.get() != null
	@Volatile var revoked = false
		private set
	@Volatile internal var observed: ((String) -> Unit)? = null

	override fun onBind(intent: Intent) =
		if (intent.action == ACTION && supported()) Control() else super.onBind(intent)

	@Synchronized
	internal fun establishSink() {
		check(supported() && !running && prepare(this) == null)
		val tun = checkNotNull(
			Builder()
				.setSession("Miyorare test sink")
				.addAllowedApplication(packageName)
				.addAddress(V4, 32)
				.addAddress("2001:db8::1", 128)
				.addDnsServer("192.0.2.53")
				.addRoute("0.0.0.0", 0)
				.addRoute("::", 0)
				.setBlocking(false)
				.establish(),
		)
		descriptor.set(tun)
		revoked = false
		thread(name = "lab-sink", isDaemon = true) {
			try {
				val packet = ByteArray(65535)
				while (descriptor.get() === tun) {
					val length = try {
						Os.read(tun.fileDescriptor, packet, 0, packet.size)
					} catch (e: ErrnoException) {
						if (e.errno != OsConstants.EAGAIN) throw e
						Thread.sleep(20)
						continue
					}
					if (length <= 0) break
					Probe.packet(packet, length)?.let { observed?.invoke("TUN ${it.name}") }
				}
			} catch (_: ErrnoException) {
				// Closure during revocation is expected. A current descriptor lost its observer.
			} finally {
				if (descriptor.compareAndSet(tun, null)) {
					tun.close()
					observed?.invoke("TUN reader failed")
				}
			}
		}
	}

	@Synchronized
	internal fun drop() {
		descriptor.getAndSet(null)?.close()
	}

	@Synchronized
	override fun onRevoke() {
		revoked = true
		drop()
		observed?.invoke("Android onRevoke")
		super.onRevoke()
	}

	override fun onDestroy() {
		drop()
		super.onDestroy()
	}

	internal fun supported() = packageName == "org.noirero.miyorare.debug.vpnlab" && isEmulator()

	companion object {
		internal const val V4 = "192.0.2.1"
		internal const val ACTION = "org.noirero.miyorare.debug.vpnlab.CONTROL"
		internal fun isEmulator() = Build.HARDWARE in setOf("ranchu", "goldfish") &&
			(Build.PRODUCT.startsWith("sdk") || Build.PRODUCT.startsWith("aosp"))
	}
}
