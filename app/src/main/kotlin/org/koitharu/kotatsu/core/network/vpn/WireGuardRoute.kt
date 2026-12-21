package org.koitharu.kotatsu.core.network.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.InetEndpoint
import com.wireguard.config.Peer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Query the root NS record through the profile's DNS. No user hostname or IP lookup service. */
internal object VpnDns {
	private val random = SecureRandom()

	fun question(): ByteArray = byteArrayOf(
		random.nextInt(256).toByte(), random.nextInt(256).toByte(),
		1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 1,
	)

	fun matches(q: ByteArray, reply: ByteArray, size: Int): Boolean {
		if (size !in 29..reply.size || q.size != 17 || reply[0] != q[0] || reply[1] != q[1]) return false
		if (reply[2].toInt() and 0xfa != 0x80 || reply[3].toInt() and 0xf != 0 ||
			reply[4].toInt() != 0 || reply[5].toInt() != 1 ||
			(reply[6].toInt() == 0 && reply[7].toInt() == 0) ||
			(12..16).any { reply[it] != q[it] }) return false
		// Accept only a complete IN NS answer for the root, literal or compressed.
		val pos = when {
			reply[17].toInt() == 0 -> 18
			reply[17].toInt() == -64 && reply[18].toInt() == 12 -> 19
			else -> return false
		}
		fun word(at: Int) = (reply[at].toInt() and 255) * 256 + (reply[at + 1].toInt() and 255)
		val length = word(pos + 8)
		return word(pos) == 2 && word(pos + 2) == 1 && length >= 2 && size >= pos + 10 + length
	}

	suspend fun check(network: Network, server: InetAddress): Boolean = suspendCancellableCoroutine { next ->
		Dispatchers.IO.dispatch(EmptyCoroutineContext) {
			val ok = try {
				DatagramSocket().use { socket ->
					next.invokeOnCancellation { socket.close() }
					network.bindSocket(socket)
					socket.connect(server, 53)
					socket.soTimeout = 1800
					val query = question()
					socket.send(DatagramPacket(query, query.size))
					val answer = DatagramPacket(ByteArray(1536), 1536)
					socket.receive(answer)
					matches(query, answer.data, answer.length)
				}
			} catch (_: Exception) { false }
			next.resume(ok)
		}
	}
}

internal fun fitsProfile(links: LinkProperties, config: Config): Boolean {
	val iface = config.`interface`
	val routes = links.routes.filter { it.isDefaultRoute && it.`interface` == links.interfaceName }
	return links.interfaceName != null &&
		iface.addresses.all { a -> links.linkAddresses.any { it.address == a.address } } &&
		links.dnsServers.containsAll(iface.dnsServers) &&
		config.peers.single().allowedIps.filter { it.mask == 0 }.all { prefix ->
			routes.any { it.destination.address.javaClass == prefix.address.javaClass }
		}
}

/** Exactly one native owner at a time. A timed-out native call must retire before the next UP. */
internal class WireGuardRoute(
	private val app: Context,
	private val onLost: (WireGuardRoute) -> Unit,
) : Tunnel {
	private val cm = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
	private val closed = AtomicBoolean()
	private val lost = AtomicBoolean()
	@Volatile private var liveNetwork: Network? = null
	@Volatile private var up = false
	@Volatile private var started = 0L
	private var registered = false
	private var watchingUpstream = false
	@Volatile private var backend: GoBackend? = null
	private lateinit var config: Config

	override fun getName() = "Miyorare"

	override fun onStateChange(newState: Tunnel.State) {
		up = newState == Tunnel.State.UP
		if (!up) lost()
	}

	private fun lost() {
		if (!closed.get() && lost.compareAndSet(false, true)) onLost(this)
	}

	private val callback = object : ConnectivityManager.NetworkCallback() {
		override fun onLost(network: Network) {
			if (network == liveNetwork) lost()
		}

		override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
			if (network == liveNetwork && !fitsProfile(linkProperties, config)) lost()
		}
	}

	// The TUN can outlive every physical network (e.g. airplane mode). Do not wait
	// for the periodic DNS check before pausing transfers when the last one is lost.
	private val upstream = object : ConnectivityManager.NetworkCallback() {
		private val networks = mutableSetOf<Network>()

		override fun onAvailable(network: Network) {
			networks.add(network)
		}

		override fun onLost(network: Network) {
			if (networks.remove(network) && networks.isEmpty() && up) lost()
		}
	}

	private fun ours(network: Network): Boolean {
		val caps = cm.getNetworkCapabilities(network) ?: return false
		return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
			(Build.VERSION.SDK_INT < 30 || caps.ownerUid == Process.myUid()) &&
			cm.getLinkProperties(network)?.let { fitsProfile(it, config) } == true
	}

	private fun live() = !closed.get() && !lost.get() && up && liveNetwork != null

	// Keep blocking native setup and teardown ordered even when the requesting coroutine is cancelled.
	private suspend fun <T> serial(block: () -> T): T = suspendCancellableCoroutine { next ->
		executor.execute {
			if (next.isActive) {
				try {
					next.resumeWith(Result.success(block()))
				} catch (_: Exception) {
					next.resumeWithException(IllegalStateException())
				} catch (_: LinkageError) {
					next.resumeWithException(IllegalStateException())
				}
			}
		}
	}

	@Suppress("DEPRECATION")
	suspend fun start(input: Config): VpnEvidence {
		// Retire the previous provider before resolving a replacement or sampling Android networks.
		awaitShutdown()
		// Resolve an endpoint hostname once before establishing the TUN. Pass numeric addresses
		// to GoBackend so its hostname retry logging never sees a profile's endpoint name.
		config = numericEndpoint(input) ?: return VpnEvidence(failure = VpnFailure.SERVER_NO_REPLY)
		currentCoroutineContext().ensureActive()
		if (VpnService.prepare(app) != null) return VpnEvidence(failure = VpnFailure.PERMISSION_DENIED)
		val previous = cm.allNetworks.toSet()
		cm.registerNetworkCallback(NetworkRequest.Builder()
			.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
			.addTransportType(NetworkCapabilities.TRANSPORT_VPN).build(), callback)
		registered = true
		cm.registerNetworkCallback(NetworkRequest.Builder()
			.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
			.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), upstream)
		watchingUpstream = true
		serial {
			check(!closed.get())
			val engine = GoBackend(app)
			backend = engine
			started = System.currentTimeMillis()
			check(engine.setState(this, Tunnel.State.UP, config) == Tunnel.State.UP)
		}
		while (up && !lost.get() && !closed.get()) {
			val network = cm.allNetworks.firstOrNull { it !in previous && ours(it) }
			if (network != null) {
				liveNetwork = network
				return verify()
			}
			delay(80)
		}
		return VpnEvidence(failure = VpnFailure.UNKNOWN)
	}

	suspend fun verify(): VpnEvidence {
		val network = liveNetwork ?: return VpnEvidence(failure = VpnFailure.UNKNOWN)
		if (!live() || !ours(network)) return VpnEvidence(failure = VpnFailure.UNKNOWN)
		val servers = config.`interface`.dnsServers
		var answered = false
		// A DNS query also generates real tunnel traffic for peers without persistent keepalive.
		for (server in servers.take(3)) {
			answered = VpnDns.check(network, server)
			if (answered) break
		}
		val handshake = serial {
			val engine = checkNotNull(backend)
			check(engine.getState(this) == Tunnel.State.UP)
			engine.getStatistics(this).peer(config.peers.single().publicKey)?.latestHandshakeEpochMillis() ?: 0L
		}
		if (handshake < started) return VpnEvidence(failure = VpnFailure.HANDSHAKE_FAILED)
		if (!answered) return VpnEvidence(failure = VpnFailure.DNS_FAILED)
		if (!live() || !ours(network) || VpnService.prepare(app) != null) return VpnEvidence(failure = VpnFailure.UNKNOWN)
		return VpnEvidence(true, true, true, true, route = network.asVpnRoute(::live))
	}

	fun close() {
		if (!closed.compareAndSet(false, true)) return
		if (registered) runCatching { cm.unregisterNetworkCallback(callback) }
		if (watchingUpstream) runCatching { cm.unregisterNetworkCallback(upstream) }
		executor.execute {
			val engine = backend ?: return@execute
			runCatching { engine.setState(this, Tunnel.State.DOWN, null) }
			backend = null
			// DOWN calls stopSelf. Let Android deliver onDestroy and retire GoBackend's
			// static service reference before a queued replacement uses it.
			val drained = CountDownLatch(1)
			Handler(Looper.getMainLooper()).post { drained.countDown() }
			drained.await(2, TimeUnit.SECONDS)
		}
	}

	private suspend fun numericEndpoint(input: Config): Config? {
		val peer = input.peers.single()
		val endpoint = peer.endpoint.get()
		val resolved = suspendCancellableCoroutine<InetEndpoint?> { continuation ->
			// DNS resolution can outlive a timeout. This job has no authority to start a tunnel.
			val job = resolver.submit {
				continuation.resumeWith(runCatching { endpoint.resolved.orElse(null) })
			}
			continuation.invokeOnCancellation { job.cancel(true) }
		} ?: return null
		val target = Peer.Builder().setPublicKey(peer.publicKey).setEndpoint(resolved).addAllowedIps(peer.allowedIps)
		peer.preSharedKey.ifPresent { target.setPreSharedKey(it) }
		peer.persistentKeepalive.ifPresent { target.setPersistentKeepalive(it) }
		return Config.Builder().setInterface(input.`interface`).addPeer(target.build()).build()
	}

	companion object {
		suspend fun awaitShutdown() = suspendCancellableCoroutine<Unit> { next ->
			executor.execute { next.resume(Unit) }
		}

		private val executor = Executors.newSingleThreadExecutor()
		private val resolver = Executors.newFixedThreadPool(2)
	}
}
