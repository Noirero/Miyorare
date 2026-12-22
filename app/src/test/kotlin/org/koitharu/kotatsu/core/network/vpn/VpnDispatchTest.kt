package org.koitharu.kotatsu.core.network.vpn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import org.miyorare.kotatsu.runtime.network.RuntimeNetworkControl
import java.io.IOException
import java.lang.ref.Reference
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketException
import java.net.URI
import java.net.UnknownHostException
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

class VpnDispatchTest {
	class Pack {
		val control = RuntimeNetworkControl(CookieJar.NO_COOKIES)
		fun networkControlV2(): Any = control
	}

	private val profile = UUID.randomUUID()
	private val local = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
	private fun evidence(live: () -> Boolean = { true }) =
		VpnEvidence(true, true, true, true, route = VpnRoute(SocketFactory.getDefault(), { listOf(local) }, live))

	private class Port : NetworkParticipant {
		var stops = 0
		override fun interrupt() { stops++ }
		override fun idle() = true
	}

	// JVM only. Clear a real weak entry before it reaches the reference queue, without
	// depending on GC timing. Access the map only during single-threaded setup.
	private fun VpnDispatch.participantEntries(): WeakHashMap<*, *> =
		javaClass.getDeclaredField("participants").apply { isAccessible = true }.get(this) as WeakHashMap<*, *>

	@Test fun clearedSingletonCannotBreakDrainOrReopenDirectAccess() {
		val gate = VpnDispatch()
		val socket = gate.socketFactory().createSocket()
		val port = Port()
		gate.register(port)
		val entries = gate.participantEntries()
		val entry = entries.entries.iterator().next() as Reference<*>
		assertSame(port, entry.get())
		entry.clear()
		assertEquals(1, entries.size)
		assertFalse(entries.keys.iterator().hasNext())

		gate.interrupt(VpnStatus.Testing)
		assertTrue(socket.isClosed)
		assertFalse(gate.allowed)
		assertThrows(VpnPaused::class.java) { gate.requireAccess() }
		assertTrue(gate.supportsControl)
		assertTrue(gate.idle())
		assertTrue(gate.connect(gate.generation, evidence().route!!))
		assertFalse(gate.direct)
		gate.off()
		assertTrue(gate.direct)
		assertEquals(0, port.stops)
	}

	@Test fun cancellationAllowsConcurrentRegistrationAndWeakRemovalWithoutChangingTheDrain() {
		val gate = VpnDispatch()
		val original = Port()
		val late = Port()
		gate.register(original)
		val entry = gate.participantEntries().entries.iterator().next() as Reference<*>
		val entered = CountDownLatch(1)
		val cancelling = CountDownLatch(1)
		val release = CountDownLatch(1)
		val client = gate.manage(OkHttpClient.Builder()
			.eventListener(object : EventListener() {
				override fun canceled(call: Call) {
					cancelling.countDown()
					check(release.await(10, TimeUnit.SECONDS))
				}
			})
			.addInterceptor {
				entered.countDown()
				check(release.await(10, TimeUnit.SECONDS))
				throw IOException("interrupted")
			}.build())
		val call = client.newCall(Request.Builder().url("https://dummy.invalid/").build())
		val request = FutureTask { runCatching { call.execute().close() } }
		val drain = FutureTask { gate.interrupt(VpnStatus.Reconnecting(1)) }
		Thread(request).start()
		try {
			assertTrue(entered.await(5, TimeUnit.SECONDS))
			Thread(drain).start()
			assertTrue(cancelling.await(5, TimeUnit.SECONDS))
			// The original is already in the drain. Retire its registration and take a
			// fresh snapshot on another thread while the real OkHttp callback is blocked.
			entry.clear()
			assertTrue(entry.enqueue())
			val update = FutureTask {
				gate.register(late)
				gate.supportsControl
			}
			Thread(update).start()
			assertTrue(update.get(5, TimeUnit.SECONDS))
			assertFalse(gate.allowed)
			assertEquals(1, late.stops)
		} finally {
			release.countDown()
		}
		drain.get(5, TimeUnit.SECONDS)
		assertTrue(request.get(5, TimeUnit.SECONDS).exceptionOrNull() is IOException)
		assertTrue(call.isCanceled())
		assertTrue(gate.idle())
		assertEquals(1, original.stops)
		assertEquals(1, late.stops)
		gate.interrupt(VpnStatus.AwaitingDecision)
		assertEquals(1, original.stops)
		assertEquals(2, late.stops)
	}

	@Test fun independentPackAndHostLoseOldConnectionsBeforeRedirect() = runBlocking {
		for (packClient in listOf(true, false)) {
			val policy = VpnSessionPolicy(this)
			val gate = policy.network
			val pack = Pack()
			val binding = RuntimeNetworkBinding.attach(pack, gate) {}
			val client = if (packClient) pack.control.client else gate.manage(OkHttpClient())
			ServerSocket(0, 4, local).use { server ->
				server.soTimeout = 5000
				val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/first").build()
				val result = FutureTask {
					runCatching { client.newCall(request).execute().use { it.body.string() } }
				}
				Thread(result).start()
				server.accept().use { socket ->
					socket.soTimeout = 5000
					val input = socket.getInputStream().bufferedReader()
					assertTrue(input.readLine().startsWith("GET /first "))
					while (!input.readLine().isNullOrEmpty()) Unit
					val session = policy.begin(profile, requestPermission = true)
					assertEquals(VpnStatus.WaitingPermission, policy.status.value)
					// The server must observe an actual close, not merely an absent UI response.
					assertEquals(-1, try { input.read() } catch (_: SocketException) { -1 })
					runCatching {
						socket.getOutputStream().write("HTTP/1.1 302 Found\r\nLocation: /next\r\nContent-Length: 0\r\n\r\n".toByteArray())
					}
					assertTrue(result.get(5, TimeUnit.SECONDS).exceptionOrNull() is IOException)
					assertTrue(gate.awaitIdle(3000))
					assertTrue(binding.idle())
					assertEquals(0, client.connectionPool.connectionCount())
					policy.permission(session, false)
					assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
					server.soTimeout = 250
					assertThrows(java.net.SocketTimeoutException::class.java) { server.accept().close() }
				}
			}
		}
	}

	@Test fun startupReadsOnlyThePendingMarkerAndRequiresExplicitOff() = runTest {
		val dir = java.nio.file.Files.createTempDirectory("vpn-test").toFile()
		try {
			val first = VpnSessionPolicy(this)
			first.network.restore(dir)
			assertTrue(first.network.direct)
			first.begin(profile, requestPermission = true)
			assertEquals(0L, dir.listFiles()!!.single().length())
			val next = VpnSessionPolicy(this)
			next.network.restore(dir)
			assertEquals(VpnStatus.AwaitingDecision, next.status.value)
			assertThrows(IOException::class.java) { next.network.requireAccess() }
			next.turnOff()
			val after = VpnDispatch()
			after.restore(dir)
			assertTrue(after.direct)
			assertTrue(dir.listFiles()!!.isEmpty())
		} finally {
			dir.deleteRecursively()
		}
	}

	@Test fun legacyPackCannotAttestToShutdownAndExplicitOffRestoresUse() = runTest {
		val policy = VpnSessionPolicy(this)
		val legacy = RuntimeNetworkBinding.attach(Any(), policy.network) {}
		assertFalse(legacy.controlled)
		assertTrue(policy.network.direct)
		val owner = policy.begin(profile)
		assertFalse(policy.network.awaitIdle(100))
		policy.checked(owner, evidence())
		assertEquals(VpnStatus.Failed(VpnFailure.LEGACY_PACK), policy.status.value)
		assertFalse(policy.network.allowed)
		policy.turnOff()
		assertTrue(policy.network.direct)
		assertFalse(legacy.idle())
	}

	@Test fun closedGateRejectsDnsAndSocketsAndCannotBeReopenedByStaleEvidence() = runTest {
		val policy = VpnSessionPolicy(this)
		val gate = policy.network
		val previous = gate.generation
		val socket = gate.socketFactory().createSocket()
		val owner = policy.begin(profile, requestPermission = true)
		assertTrue(socket.isClosed)
		assertThrows(IOException::class.java) { gate.socketFactory().createSocket() }
		assertThrows(UnknownHostException::class.java) { gate.resolve("dummy.invalid") { error("direct DNS") } }
		assertFalse(gate.connect(previous, evidence().route!!))
		policy.checked(owner, evidence())
		assertFalse(gate.allowed)
		policy.permission(owner, true)
		var live = true
		policy.checked(owner, evidence { live })
		assertTrue(gate.allowed)
		assertEquals(listOf(local), gate.resolve("dummy.invalid") { error("fallback") })
		val active = gate.socketFactory().createSocket()
		live = false
		assertThrows(IOException::class.java) { gate.requireAccess() }
		assertThrows(UnknownHostException::class.java) { gate.resolve("dummy.invalid") }
		policy.failed(owner, VpnFailure.PERMISSION_DENIED)
		assertTrue(active.isClosed)
		assertFalse(gate.direct)
	}

	@Test fun proxyRouteIsSuspendedUntilExplicitOff() = runTest {
		val policy = VpnSessionPolicy(this)
		val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(local, 8080))
		val selector = policy.network.selector(null, proxy)
		val uri = URI("https://dummy.invalid")
		assertEquals(listOf(proxy), selector.select(uri))
		val session = policy.begin(profile)
		assertEquals(listOf(Proxy.NO_PROXY), selector.select(uri))
		policy.checked(session, evidence())
		assertEquals(listOf(Proxy.NO_PROXY), selector.select(uri))
		policy.failed(session, VpnFailure.DNS_FAILED)
		assertEquals(listOf(Proxy.NO_PROXY), selector.select(uri))
		policy.turnOff()
		assertEquals(listOf(proxy), selector.select(uri))
	}

	@Test fun blockedParticipantCannotReleaseTransfersAndALateDrainCannotUndoOff() = runTest {
		val policy = VpnSessionPolicy(this)
		var stopped = false
		val port = object : NetworkParticipant {
			override fun interrupt() = Unit
			override fun idle() = stopped
		}
		policy.network.register(port)
		val first = policy.begin(profile)
		policy.checked(first, evidence())
		assertEquals(VpnStatus.Failed(VpnFailure.NOT_IDLE), policy.status.value)
		assertFalse(policy.network.allowed)
		val retry = policy.begin(profile)
		val pending = async { policy.checked(retry, evidence()) }
		yield()
		assertFalse(pending.isCompleted)
		policy.turnOff()
		stopped = true
		pending.await()
		assertTrue(port.idle())
		assertEquals(VpnStatus.Off, policy.status.value)
	}

	@Test fun lookupInProgressCannotPublishAfterTransition() = runBlocking {
		val policy = VpnSessionPolicy(this)
		val entered = CountDownLatch(1)
		val release = CountDownLatch(1)
		val result = FutureTask {
			runCatching {
				policy.network.resolve("dummy.invalid") {
					entered.countDown()
					check(release.await(5, TimeUnit.SECONDS))
					listOf(local)
				}
			}
		}
		Thread(result).start()
		assertTrue(entered.await(5, TimeUnit.SECONDS))
		policy.begin(profile)
		assertFalse(policy.network.idle())
		release.countDown()
		assertTrue(result.get(5, TimeUnit.SECONDS).exceptionOrNull() is UnknownHostException)
		assertTrue(policy.network.idle())
	}

	@Test fun interruptedDownloadWaitsForRouteAndUserPauseIndependently() = runTest {
		val policy = VpnSessionPolicy(this)
		val user = CompletableDeferred<Unit>()
		var calls = 0
		val transfer = async {
			policy.network.transfer({ if (calls > 0) user.await() }) {
				if (++calls == 1) {
					policy.begin(profile)
					throw IOException("closed")
				}
				"resumed"
			}
		}
		yield()
		assertEquals(1, calls)
		assertFalse(transfer.isCompleted)
		policy.turnOff()
		yield()
		assertEquals(1, calls)
		user.complete(Unit)
		assertEquals("resumed", transfer.await())
		assertEquals(2, calls)
		val ordinary = IOException("ordinary")
		assertSame(ordinary, runCatching { policy.network.transfer({}) { throw ordinary } }.exceptionOrNull())
	}
}
