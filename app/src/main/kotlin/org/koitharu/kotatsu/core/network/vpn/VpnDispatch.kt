package org.koitharu.kotatsu.core.network.vpn

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.WeakHashMap
import javax.net.SocketFactory

internal class VpnPaused : IOException("Network transfer paused")

/** A route is a capability for one live Android network. Never substitute the default network. */
internal class VpnRoute(
	val sockets: SocketFactory,
	val resolve: (String) -> List<InetAddress>,
	val live: () -> Boolean,
)

internal interface NetworkParticipant {
	val controlled: Boolean get() = true
	fun interrupt()
	fun idle(): Boolean
	fun resume() = Unit
}

/**
 * Call under the map's lock or on its owning thread. GC can clear a weak key even
 * there. Avoid keys.toList()'s size == 1 shortcut, which calls next() unchecked.
 * The iterator pins each live key from hasNext() until we add it to the snapshot.
 */
internal fun <K : Any> WeakHashMap<K, *>.liveKeys(): List<K> {
	val snapshot = ArrayList<K>()
	for (key in keys) snapshot.add(key)
	return snapshot
}

/**
 * One admission point for the host and the separately loaded runtime. Transitions are serialized
 * by the session owner. Never call extension code or close a socket under the admission lock.
 */
internal class VpnDispatch {
	private val lock = Any()
	private val managed = WeakHashMap<OkHttpClient, OkHttpClient>()
	private val guarded = WeakHashMap<OkHttpClient, Unit>()
	private val sockets = WeakHashMap<Socket, Unit>()
	private val dispatchers = WeakHashMap<Dispatcher, Unit>()
	private val pools = WeakHashMap<ConnectionPool, Unit>()
	private val participants = WeakHashMap<NetworkParticipant, Unit>()
	private val calls = WeakHashMap<Call, Long>()
	private var resolving = 0
	private var pendingMarker: File? = null
	@Volatile private var persisted = true
	@Volatile private var path: VpnRoute? = null
	private val state = MutableStateFlow<VpnStatus>(VpnStatus.Off)
	val status = state.asStateFlow()

	@Volatile var generation = 0L
		private set

	val direct get() = status.value == VpnStatus.Off
	val allowed get() = direct || (status.value == VpnStatus.Connected && path?.live() == true)

	// A zero-byte latch only. Never serialize a route, profile, content or a connected state.
	// Called once, before providers, Hilt and scheduled transfers can open connections.
	fun restore(noBackup: File) {
		check(pendingMarker == null)
		val marker = File(noBackup, "vpn-pending")
		pendingMarker = marker
		if (marker.exists()) interrupt(VpnStatus.AwaitingDecision)
	}

	private fun mark(held: Boolean): Boolean {
		val marker = pendingMarker ?: return true
		return try {
			if (held) marker.isFile || marker.createNewFile() else !marker.exists() || marker.delete()
		} catch (_: IOException) {
			false
		} catch (_: SecurityException) {
			false
		}
	}

	fun requireAccess() {
		if (!allowed) throw VpnPaused()
	}

	suspend fun awaitAccess() {
		status.first { allowed }
	}

	fun register(participant: NetworkParticipant) {
		val held = synchronized(lock) {
			participants[participant] = Unit
			!allowed
		}
		if (!participant.controlled && !direct) {
			interrupt(VpnStatus.Failed(VpnFailure.LEGACY_PACK))
		} else if (held) participant.interrupt()
	}

	/** Track original clients too: a caller may still own a reference or a pooled connection. */
	private fun observe(client: OkHttpClient) {
		synchronized(lock) {
			dispatchers[client.dispatcher] = Unit
			pools[client.connectionPool] = Unit
		}
	}

	private class Drain(
		val sockets: List<Socket>,
		val dispatchers: List<Dispatcher>,
		val pools: List<ConnectionPool>,
		val participants: List<NetworkParticipant>,
		val calls: List<Call>,
	)

	private fun snapshotLocked() = Drain(
		sockets.liveKeys(), dispatchers.liveKeys(), pools.liveKeys(),
		participants.liveKeys(), calls.liveKeys(),
	)

	@Volatile private var interruptedCleanly = true

	fun interrupt(next: VpnStatus) {
		require(next.pauseTransfers)
		val drain = synchronized(lock) {
			path = null
			generation++
			state.value = next
			interruptedCleanly = false
			snapshotLocked()
		}
		persisted = mark(true)
		var clean = true
		fun stop(action: () -> Unit) {
			try { action() } catch (_: Exception) { clean = false }
		}
		// Covers streaming bodies retained after execute() has left the dispatcher.
		for (socket in drain.sockets) stop { socket.close() }
		for (call in drain.calls) stop { call.cancel() }
		for (dispatcher in drain.dispatchers) stop { dispatcher.cancelAll() }
		for (port in drain.participants) stop { port.interrupt() }
		for (pool in drain.pools) stop { pool.evictAll() }
		interruptedCleanly = clean
	}

	val supportsControl: Boolean
		get() = synchronized(lock) { participants.liveKeys() }.all { it.controlled }

	fun idle(): Boolean {
		val drain = synchronized(lock) {
			if (!interruptedCleanly || !persisted || resolving != 0) return false
			snapshotLocked()
		}
		return drain.sockets.all { it.isClosed } &&
			drain.dispatchers.all { it.runningCallsCount() == 0 && it.queuedCallsCount() == 0 } &&
			drain.pools.all { pool ->
				// Responses can release their connection after cancelAll returned.
				pool.evictAll()
				pool.connectionCount() == 0
			} &&
			drain.participants.all { runCatching { it.idle() }.getOrDefault(false) }
	}

	suspend fun awaitIdle(timeoutMillis: Long): Boolean = withTimeoutOrNull(timeoutMillis) {
		while (!idle()) delay(20)
		true
	} == true

	fun connect(token: Long, network: VpnRoute): Boolean {
		if (!idle() || !network.live()) return false
		val ports = synchronized(lock) {
			if (token != generation || !status.value.pauseTransfers || !network.live()) return false
			path = network
			state.value = VpnStatus.Connected
			participants.liveKeys()
		}
		ports.forEach { it.resume() }
		return true
	}

	fun off() {
		if (direct) return
		interrupt(VpnStatus.AwaitingDecision)
		if (!mark(false)) return
		persisted = true
		val ports = synchronized(lock) {
			state.value = VpnStatus.Off
			participants.liveKeys()
		}
		ports.forEach { it.resume() }
	}

	/** Both entry and return must belong to the same generation, including DNS fallback. */
	fun resolve(name: String, original: Dns = Dns.SYSTEM): List<InetAddress> {
		val token: Long
		val route: VpnRoute?
		synchronized(lock) {
			if (!allowed) throw UnknownHostException("Network transfer paused")
			token = generation
			route = path
			resolving++
		}
		try {
			val addresses = route?.resolve(name) ?: original.lookup(name)
			if (token != generation || !allowed) throw UnknownHostException("Network changed")
			return addresses
		} finally {
			synchronized(lock) { resolving-- }
		}
	}

	fun socketFactory(original: SocketFactory = SocketFactory.getDefault()): SocketFactory = object : SocketFactory() {
		override fun createSocket(): Socket {
			val token: Long
			val factory: SocketFactory
			synchronized(lock) {
				requireAccess()
				token = generation
				factory = path?.sockets ?: original
			}
			val socket = factory.createSocket()
			synchronized(lock) {
				if (token == generation && allowed) {
					sockets[socket] = Unit
					return socket
				}
			}
			socket.close()
			throw VpnPaused()
		}

		override fun createSocket(host: String, port: Int) = createSocket(resolve(host).first(), port)
		override fun createSocket(host: String, port: Int, local: InetAddress?, localPort: Int) =
			createSocket(resolve(host).first(), port, local, localPort)
		override fun createSocket(address: InetAddress, port: Int) = createSocket(address, port, null, 0)
		override fun createSocket(address: InetAddress, port: Int, local: InetAddress?, localPort: Int): Socket {
			val socket = createSocket()
			try {
				if (local != null || localPort != 0) socket.bind(InetSocketAddress(local, localPort))
				socket.connect(InetSocketAddress(address, port))
				return socket
			} catch (error: Exception) {
				socket.close()
				throw error
			}
		}
	}

	fun selector(original: ProxySelector?, explicit: Proxy? = null) = object : ProxySelector() {
		override fun select(uri: URI): List<Proxy> {
			if (!direct) return listOf(Proxy.NO_PROXY)
			return explicit?.let { listOf(it) } ?: original?.select(uri) ?: listOf(Proxy.NO_PROXY)
		}
		override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) {
			if (direct) original?.connectFailed(uri, sa, ioe)
		}
	}

	private inner class Admission : Interceptor {
		val owner get() = this@VpnDispatch
		override fun intercept(chain: Interceptor.Chain): Response {
			val token = synchronized(lock) {
				requireAccess()
				calls.getOrPut(chain.call()) { generation }.also { if (it != generation) throw VpnPaused() }
			}
			val response = chain.proceed(chain.request())
			if (token != generation || !allowed) {
				response.close()
				throw VpnPaused()
			}
			return response
		}
	}

	fun manage(client: OkHttpClient): OkHttpClient {
		synchronized(lock) {
			if (guarded.containsKey(client)) return client
			managed[client]?.let { return it }
		}
		observe(client)
		val check = Admission()
		val originalDns = client.dns
		return client.newBuilder().apply {
			interceptors().removeAll { it is Admission && it.owner === this@VpnDispatch }
			networkInterceptors().removeAll { it is Admission && it.owner === this@VpnDispatch }
			interceptors().add(0, check)
			networkInterceptors().add(0, check)
			socketFactory(this@VpnDispatch.socketFactory(client.socketFactory))
			dns { resolve(it, originalDns) }
			proxy(null)
			proxySelector(selector(client.proxySelector, client.proxy))
		}.build().also { result ->
			observe(result)
			synchronized(lock) {
				guarded[result] = Unit
				managed[client] = result
			}
		}
	}
}
