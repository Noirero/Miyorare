package org.koitharu.kotatsu.core.network.vpn.lab

import android.net.Network
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.hilt.work.HiltWorkerFactory
import androidx.test.core.app.ActivityScenario
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import com.google.common.util.concurrent.Futures
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.download.domain.DownloadState
import org.koitharu.kotatsu.download.ui.worker.DownloadConcurrencyController
import org.koitharu.kotatsu.download.ui.worker.DownloadPerformanceSettings
import org.koitharu.kotatsu.download.ui.worker.PausingHandle
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.core.network.CurlLoggingInterceptor
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.core.network.vpn.VpnDispatch
import org.koitharu.kotatsu.core.network.vpn.VpnNetwork
import org.koitharu.kotatsu.core.network.vpn.VpnSessionPolicy
import org.koitharu.kotatsu.kotatsu.runtime.KotatsuRuntimeManager
import org.koitharu.kotatsu.core.network.vpn.VpnStatus
import org.koitharu.kotatsu.core.network.vpn.asVpnRoute
import org.koitharu.kotatsu.core.image.MihonImageFetcher
import coil3.request.Options
import org.koitharu.kotatsu.scrobbling.common.data.trackerDetailsClient
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.Executor
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider

/** Transport-level experiments. A closed gate does not prove all production entry points use it. */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class VpnRouteRuntimeTest {
	@get:Rule val hilt = HiltAndroidRule(this)
	@Inject @BaseHttpClient lateinit var base: Provider<OkHttpClient>
	@Inject @MangaHttpClient lateinit var manga: Provider<OkHttpClient>
	@Inject lateinit var images: Provider<ImageLoader>
	@Inject lateinit var factory: HiltWorkerFactory
	@Inject lateinit var permits: DownloadConcurrencyController
	@Inject lateinit var database: Provider<MangaDatabase>
	@Inject lateinit var runtime: Provider<KotatsuRuntimeManager>

	// Model the admission point separately from the transport. Never treat a TUN as
	// handshake evidence or report this experimental route as VpnStatus.Connected.
	private val fence = ProbeFence()
	private val instrumentation = InstrumentationRegistry.getInstrumentation()
	private val context get() = instrumentation.targetContext
	private val transports = listOf(
		Probe.MANGA, Probe.INDEPENDENT, Probe.COIL, Probe.DOWNLOAD, Probe.TRACKER,
		Probe.PACK, Probe.UPDATE, Probe.IPV4, Probe.IPV6,
	)

	@Test
	fun vpnSettingsShowOnlyVerifiedProtectionAndKeepConfigurationsLocal() {
		verifyVpnSettings(hilt) { base.get() }
	}

	@Test
	fun vpnSettingsKeepStatusHistoryAndActionsSeparateAtLargeFontScale() {
		verifyVpnLayout(context)
	}

	@Test
	fun disposableExtensionProcessCannotDialAndCanRestartWithoutTheReader() {
		verifyIsolation(context)
	}

	@Test
	fun independentAndRuntimeClientsCannotFinishDirectCallsAfterOn() {
		hilt.inject()
		val pack = runtime.get().runtime().network
		verifyOldConnectionClosed("bundled Kotatsu runtime", packRequest(pack))
		verifyOldConnectionClosed("independent client", OkHttpClient()::loopbackRequest)
		val custom = object : HttpSource() {
			override val baseUrl = "http://127.0.0.1"
			override val name = "VPN fixture"
			override val lang = "en"
			override val client = OkHttpClient()
			override fun headersBuilder() = okhttp3.Headers.Builder()
		}
		verifyOldConnectionClosed("Mihon custom image client") { url ->
			runBlocking { custom.getImage(Page(0, url, url)).close() }
		}
		verifyOldConnectionClosed("extension cover fetcher") { url ->
			runBlocking { MihonImageFetcher(custom, url, Options(context), images.get(), lazy { null }).fetch() }
		}
		verifyOldConnectionClosed("Coil fetcher") { url -> request(Probe.COIL, url, null) }
		verifyOldConnectionClosed("manga", manga.get()::loopbackRequest)
		verifyOldConnectionClosed("base/update client", base.get()::loopbackRequest)
		verifyOldConnectionClosed("tracker", trackerDetailsClient(base.get())::loopbackRequest)
	}

	@Test
	fun permissionHoldRejectsSystemAndConfiguredDnsAndSuspendsAnExplicitProxy() {
		hilt.inject()
		val policy = VpnNetwork.policy
		val explicit = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 8080))
		val uri = java.net.URI("https://dummy.invalid")
		val selector = VpnNetwork.gate.manage(OkHttpClient.Builder().proxy(explicit).build()).proxySelector
		val dns = base.get().dns
		check(dns is org.koitharu.kotatsu.core.network.DoHManager)
		check(selector.select(uri) == listOf(explicit))
		try {
			policy.begin(UUID.randomUUID(), requestPermission = true)
			check(selector.select(uri) == listOf(Proxy.NO_PROXY))
			// A numeric loopback lookup would otherwise always succeed, even offline.
			check(runCatching { dns.lookup("127.0.0.1") }.exceptionOrNull() is java.net.UnknownHostException)
			check(runCatching { VpnNetwork.gate.resolve("127.0.0.1") }.exceptionOrNull() is java.net.UnknownHostException)
		} finally {
			policy.turnOff()
		}
		check(selector.select(uri) == listOf(explicit))
		check(VpnNetwork.gate.resolve("127.0.0.1").single().isLoopbackAddress)
	}

	@Test
	fun webViewInFlightCannotFollowLateRedirectWhileWaitingForPermission() {
		hilt.inject()
		val policy = VpnNetwork.policy
		LoopbackObserver().use { witness ->
			ServerSocket(0, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { server ->
				server.soTimeout = 10000
				val page = webPage("http://127.0.0.1:${server.localPort}/held")
				try {
					server.accept().use { socket ->
						socket.soTimeout = 5000
						val input = socket.getInputStream().bufferedReader()
						check(input.readLine().startsWith("GET /held "))
						while (!input.readLine().isNullOrEmpty()) Unit
						witness.watch("held-webview")
						instrumentation.runOnMainSync {
							VpnNetwork.pages.track(page)
							policy.begin(UUID.randomUUID(), requestPermission = true)
							check(page.settings.blockNetworkLoads)
						}
						val redirect = "HTTP/1.1 302 Found\r\nLocation: ${witness.url(Probe.TARGET)}\r\n" +
							"Content-Length: 0\r\nConnection: close\r\n\r\n"
						runCatching { socket.getOutputStream().write(redirect.toByteArray()) }
						runCatching { socket.shutdownOutput() }
						val end = try { input.read() } catch (_: java.net.SocketException) { -1 }
						check(end == -1)
					}
					check(runBlocking { VpnNetwork.gate.awaitIdle(5000) })
					instrumentation.waitForIdleSync()
					witness.verify()
					evidence("active WebView: initial GET, load blocked, socket closed, no late redirect")
				} finally {
					instrumentation.runOnMainSync {
						policy.turnOff()
						check(!page.settings.blockNetworkLoads)
						VpnNetwork.pages.forget(page)
					}
					closePage(page)
				}
			}
		}
	}

	// Inject the production worker without replacing the process-wide WorkManager in the suite.
	@Suppress("RestrictedApi")
	@Test
	fun downloadWorkerPublishesPauseAndPreservesResumeBytesWhileRouteIsHeld() = runBlocking {
		hilt.inject()
		if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
		val dao = database.get().getMangaDao()
		val id = UUID.randomUUID().leastSignificantBits and Long.MAX_VALUE
		val entity = SampleData.manga.copy(
			id = id, source = MissingMangaSource("VPN_TEST"), coverUrl = null, largeCoverUrl = null,
			url = "/vpn-fixture", publicUrl = "http://127.0.0.1/vpn-fixture",
		).toEntity()
		val workId = UUID.randomUUID()
		val task = DownloadTask(id, false, true, null, null, null, true)
		val executor = Executor { it.run() }
		val paused = CompletableDeferred<Unit>()
		val resumed = CompletableDeferred<Unit>()
		val parameters = WorkerParameters(
			workId, task.toData(), emptyList(), WorkerParameters.RuntimeExtras(), 0, 0,
			executor, Dispatchers.IO, WorkManagerTaskExecutor(executor), factory,
			{ _, _, data ->
				if (DownloadState.isPaused(data)) paused.complete(Unit)
				else if (paused.isCompleted) resumed.complete(Unit)
				Futures.immediateVoidFuture()
			},
			{ _, _, _ -> Futures.immediateVoidFuture() },
		)
		val worker = factory.createWorker(context, DownloadWorker::class.java.name, parameters) as DownloadWorker
		val folder = File(context.cacheDir, "download-resume/$id")
		val partial = File(folder, "1/0-1.part")
		val bytes = byteArrayOf(1, 2, 3)
		check(dao.find(id) == null && !folder.exists())
		dao.upsert(entity)
		try {
			check(partial.parentFile!!.mkdirs())
			partial.writeBytes(bytes)
			val session = VpnNetwork.policy.begin(UUID.randomUUID(), requestPermission = true)
			// Keep the real worker queued even after Off. It must publish both transitions
			// without ever dispatching to the missing source or modifying its resume file.
			val limit = DownloadPerformanceSettings(context).parallelSourceLimit
			suspend fun holdSlots(count: Int) {
				if (count > 0) return permits.withPermit(limit) { holdSlots(count - 1) }
				val running = async(Dispatchers.IO) { worker.doWork() }
				try {
					withTimeout(15000) { paused.await() }
					VpnNetwork.policy.permission(session, false)
					check(!resumed.isCompleted && running.isActive && partial.readBytes().contentEquals(bytes))
					VpnNetwork.policy.turnOff()
					withTimeout(15000) { resumed.await() }
					check(running.isActive && partial.readBytes().contentEquals(bytes))
					evidence("DownloadWorker: pause, permission denial, explicit Off, resume, partial intact")
				} finally {
					running.cancelAndJoin()
				}
			}
			withContext(PausingHandle()) { holdSlots(limit) }
			verifyInterruptedPage(worker, folder)
		} finally {
			VpnNetwork.policy.turnOff()
			folder.deleteRecursively()
			dao.delete(listOf(entity))
		}
	}

	@Test
	fun pendingAndInterruptedSessionsHoldEveryProbeUntilExplicitOff() {
		hilt.inject()
		LoopbackObserver().use { witness ->
			directControls(witness, "before")
			val open = witness.preexisting()
			open.use {
				val policy = runBlocking {
					val session = VpnSessionPolicy(this)
					session.begin(UUID.randomUUID())
					check(session.status.value == VpnStatus.Connecting)
					session
				}
				witness.watch("pending")
				fence.track(open)
				fence.arm(policy.status.value)
				check(runCatching { open.getOutputStream().write(2) }.exceptionOrNull() is IOException)
				held(witness, "pending")
				// Model a restored latch only. Killing this instrumentation process would end the suite.
				val restored = runBlocking { VpnSessionPolicy(this, interrupted = true) }
				fence.arm(restored.status.value)
				held(witness, "restored-latch")
				restored.turnOff()
				fence.off(restored.status.value)
			}
			directControls(witness, "explicit-off")
		}
	}

	@Test
	fun systemConsentTunnelLossAndPermissionTakeover() {
		hilt.inject()
		ActivityScenario.launch(ComponentActivity::class.java).use { host ->
			LoopbackObserver().use { witness ->
				EmulatorVpn(host, fence::lost).use { vpn ->
					witness.watch("pending")
					fence.arm(VpnStatus.Connecting)
					held(witness, "before-consent")
					vpn.requestPermission()
					val network = vpn.open()
					fence.pin(network, vpn)
					witness.watch("bound")
					withActiveSockets(network, vpn, witness) {
						tunnelControls(network, vpn)
						check(vpn.live(network))
						vpn.drop()
					}
					held(witness, "descriptor-loss")
					val next = vpn.open()
					check(next != network)
					fence.pin(next, vpn)
					withActiveSockets(next, vpn, witness) { vpn.revoke() }
					check(!vpn.live(next))
					held(witness, "revocation")
					vpn.exerciseNetworkChanges { held(witness, it) }
					vpn.off()
					fence.off(VpnStatus.Off)
				}
				directControls(witness, "off-after-revocation")
			}
		}
	}

	private fun withActiveSockets(network: Network, vpn: EmulatorVpn, witness: LoopbackObserver, lose: () -> Unit) {
		val resolver = InetSocketAddress(InetAddress.getByName("192.0.2.53"), 53)
		// Use a fresh dispatcher for each synthetic route. Only the actual network-loss
		// callback can interrupt its TCP socket. No positive WireGuard evidence is fabricated.
		val transport = VpnDispatch()
		DatagramSocket().use { udp ->
			transport.socketFactory(network.socketFactory).createSocket().use { tcp ->
				fence.track(udp)
				fence.track(Closeable { transport.interrupt(VpnStatus.AwaitingDecision) })
				try {
					check(vpn.live(network))
					network.bindSocket(udp)
					udp.connect(resolver)
					udp.soTimeout = 3000
					check(udp.localAddress.hostAddress == "192.0.2.1")
					evidence("UDP socket bound to VPN with TUN source")
					for (type in DnsFixture.types) {
						val query = DnsFixture.question(type)
						udp.send(DatagramPacket(query, query.size, resolver))
						evidence("UDP$type send returned")
						val answer = DatagramPacket(ByteArray(512), 512)
						udp.receive(answer)
						check(answer.data.copyOf(answer.length).contentEquals(DnsFixture.negativeAnswer(query)))
						evidence("UDP$type matching response")
					}

					tcp.connect(resolver, 3000)
					tcp.soTimeout = 3000
					check(tcp.localAddress.hostAddress == "192.0.2.1")
					evidence("TCP socket bound to VPN with TUN source")
					for (type in DnsFixture.types) {
						exchangeTcpDns(tcp, type) { evidence("TCP$type write returned") }
						evidence("TCP$type matching response")
					}
					awaitEvidence("both DNS questions on UDP and TCP") {
						vpn.packets.containsAll(listOf("DNS1", "DNS28", "UDP1", "UDP28", "TCP1", "TCP28"))
					}
					check(!udp.isClosed && !tcp.isClosed && vpn.live(network))
					lose()
					// No subsequent dispatch should be necessary to invalidate the old sockets.
					awaitEvidence("active sockets closed by network loss") { udp.isClosed && tcp.isClosed }
					check(!transport.allowed && transport.idle())
					check(runCatching { transport.socketFactory().createSocket() }.exceptionOrNull() is IOException)
					check(runCatching { tcp.getOutputStream().write(1) }.exceptionOrNull() is IOException)
					check(runCatching { udp.send(DatagramPacket(byteArrayOf(1), 1, resolver)) }.exceptionOrNull() is IOException)
					evidence("loss closed active TCP and UDP sockets before next dispatch")
				} finally {
					evidence("TUN evidence=${vpn.packets.sorted()} direct=${witness.observed().sorted()}")
					witness.verify()
				}
			}
		}
	}

	private fun held(witness: LoopbackObserver, phase: String) {
		val count = witness.accepted.get()
		for (path in Probe.entries) {
			check(!fence.dispatch { network ->
				check(network == null) { "Stale tunnel accepted for $path in $phase" }
				when (path) {
					Probe.DNS -> witness.dnsControl(1)
					Probe.WEB, Probe.IMAGE, Probe.REDIRECT, Probe.TARGET -> closePage(webPage(witness.url(path)))
					else -> request(path, witness.url(path), null)
				}
			}) { "Direct dispatch for $path in $phase" }
		}
		witness.verify()
		check(count == witness.accepted.get())
		evidence("$phase held before dispatch=${Probe.entries.joinToString()} direct=0")
	}

	private fun directControls(witness: LoopbackObserver, phase: String) {
		witness.verify()
		witness.watch(null)
		lateinit var page: WebView
		check(fence.dispatch { route ->
			check(route == null)
			witness.dnsControl(1)
			witness.dnsControl(28)
			for (probe in transports) request(probe, witness.url(probe), route)
			page = webPage(witness.url(Probe.WEB))
		})
		val expected = Probe.entries.filterNot { it == Probe.DNS }.map { it.name } +
			listOf("DNS1", "DNS28", "TCP1", "TCP28")
		try {
			awaitEvidence("direct controls $phase", 12000) { witness.observed().containsAll(expected) }
			witness.verify()
		} finally {
			closePage(page)
			evidence("$phase direct controls=${witness.observed().sorted()} missing=${expected - witness.observed()}")
		}
	}

	private fun tunnelControls(network: Network, vpn: EmulatorVpn) {
		val route = network.asVpnRoute { vpn.live(network) }
		check(route.live())
		val answers = route.resolve("miyo-android.test")
		check(answers.any { it.address.contentEquals(byteArrayOf(-64, 0, 2, 2)) })
		check("SYSTEM1" in vpn.packets)
		evidence("Android network-bound resolver received synthetic answer from the TUN")
		// An independent HTML document ensures a stalled top-level request can't hide
		// subresource traffic. Only the HTTP 302 response contains the final URL.
		val top = webPage(labUrl(Probe.WEB))
		val parts = webPage(labUrl(Probe.WEB),
			"<img src='${labUrl(Probe.IMAGE)}'><iframe src='${labUrl(Probe.REDIRECT)}'></iframe>")
		try {
			runBlocking {
				transports.map { path ->
					async(Dispatchers.IO) {
						check(vpn.live(network))
						try {
							check(fence.dispatch { route ->
								check(route == network)
								request(path, labUrl(path), route)
							})
							error("Non-forwarding sink unexpectedly served $path")
						} catch (_: IOException) {
							// A timeout is NOT a positive result. Require actual TUN packets below.
						}
					}
				}.awaitAll()
			}
			val required = transports.map { it.name } +
				listOf("WEB", "IMAGE", "REDIRECT", "HTTP302", "TARGET", "FINAL_GET", "DNS1", "DNS28")
			awaitEvidence("SYN, DNS and final redirect GET on TUN") { vpn.packets.containsAll(required) }
		} finally {
			closePage(parts)
			closePage(top)
			evidence("observed at non-forwarding TUN=${vpn.packets.sorted()}")
		}
	}

	private fun labUrl(path: Probe) = if (path == Probe.IPV6) {
		"http://[2001:db8::2]:${path.port}/"
	} else {
		"http://192.0.2.2:${path.port}/"
	}

	private fun webPage(url: String, html: String? = null): WebView {
		lateinit var page: WebView
		instrumentation.runOnMainSync {
			page = WebView(context).apply {
				settings.cacheMode = WebSettings.LOAD_NO_CACHE
				settings.allowContentAccess = false
				settings.allowFileAccess = false
				webViewClient = WebViewClient()
				if (html == null) loadUrl(url) else loadDataWithBaseURL(url, html, "text/html", "utf-8", null)
			}
		}
		return page
	}

	private fun closePage(page: WebView) = instrumentation.runOnMainSync {
		page.stopLoading()
		page.destroy()
	}

	private fun request(path: Probe, url: String, network: Network?) {
		if (path == Probe.COIL) {
			val image = ImageRequest.Builder(context).data(url).size(16, 16)
				.memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build()
			val result = runBlocking { withTimeoutOrNull(4000) { images.get().execute(image) } }
			if (result !is SuccessResult) throw IOException("No Coil response")
			return
		}
		val client = when (path) {
			Probe.MANGA, Probe.DOWNLOAD -> manga.get()
			Probe.TRACKER -> trackerDetailsClient(base.get())
			Probe.UPDATE -> base.get()
			else -> OkHttpClient()
		}.newBuilder().apply {
			interceptors().removeAll { it is CurlLoggingInterceptor }
			cache(null)
			connectionPool(ConnectionPool())
			proxy(Proxy.NO_PROXY)
			proxyAuthenticator(Authenticator.NONE)
			authenticator(Authenticator.NONE)
			cookieJar(CookieJar.NO_COOKIES)
			retryOnConnectionFailure(false)
			callTimeout(if (network == null) 6L else 2L, TimeUnit.SECONDS)
			// Independent and pack-style clients rely on process binding alone.
			if (network != null && path != Probe.INDEPENDENT && path != Probe.PACK) {
				socketFactory(network.socketFactory)
				dns { name -> network.getAllByName(name).toList() }
			}
		}.build()
		val sample = Request.Builder().url(url).apply {
			if (path == Probe.DOWNLOAD) header("Range", "bytes=1-")
		}.build()
		client.newCall(sample).execute().use {
			check(it.isSuccessful) { "$path HTTP ${it.code}" }
			if (path == Probe.DOWNLOAD) check(it.code == 206 && it.body.string() == "bc")
		}
	}

	/** Single coordinator changes the route between batches. Never fall back from a dead pin. */
	private class ProbeFence {
		private var armed = false
		@Volatile private var binding: Pair<Network, EmulatorVpn>? = null
		private val previous = mutableSetOf<Closeable>()

		@Synchronized
		fun track(socket: Closeable) {
			check(previous.add(socket))
		}

		fun arm(state: VpnStatus) {
			check(state.pauseTransfers)
			armed = true
			hold()
		}

		@Synchronized
		fun pin(network: Network, vpn: EmulatorVpn) {
			check(armed && vpn.live(network))
			binding = network to vpn
		}

		@Synchronized
		fun lost(network: Network) {
			if (binding?.first == network) hold()
		}

		fun dispatch(start: (Network?) -> Unit): Boolean {
			val pin = binding
			if (armed && (pin == null || !pin.second.live(pin.first))) {
				hold()
				return false
			}
			start(pin?.first)
			return true
		}

		@Synchronized
		private fun hold() {
			binding = null
			previous.forEach { it.close() }
			previous.clear()
		}

		fun off(state: VpnStatus) {
			check(state == VpnStatus.Off)
			hold()
			armed = false
		}
	}
}
