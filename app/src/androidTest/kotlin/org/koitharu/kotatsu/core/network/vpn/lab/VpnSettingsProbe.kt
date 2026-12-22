package org.koitharu.kotatsu.core.network.vpn.lab

import android.app.Notification
import android.os.Process
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runEmptyComposeUiTest
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.android.testing.HiltAndroidRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.network.vpn.VpnController
import org.koitharu.kotatsu.core.network.vpn.VpnNetwork
import org.koitharu.kotatsu.core.network.vpn.VpnProfiles
import org.koitharu.kotatsu.core.network.vpn.VpnStatus
import org.koitharu.kotatsu.core.network.vpn.VpnStatusService
import org.koitharu.kotatsu.core.network.vpn.indicator
import org.koitharu.kotatsu.core.network.vpn.vpnSettingsIntent
import org.koitharu.kotatsu.core.parser.EmptyMangaRepository
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.download.ui.worker.PausingHandle
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.settings.SettingsActivity
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.UUID

@OptIn(ExperimentalTestApi::class)
internal fun verifyVpnSettings(hilt: HiltAndroidRule, warmClient: () -> Unit) {
	val instrumentation = InstrumentationRegistry.getInstrumentation()
	val context = instrumentation.targetContext
	if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
	instrumentation.runOnMainSync { hilt.inject() }
	runBlocking { withContext(Dispatchers.IO) { warmClient() } }
	val pid = Process.myPid()
	val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
	val peer = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 65).toByte() })
	val input = """
		[Interface]
		PrivateKey = $key
		Address = 192.0.2.3/32
		DNS = 192.0.2.53
		IncludedApplications = com.example.other
		[Peer]
		PublicKey = $peer
		AllowedIPs = 0.0.0.0/0, ::/0
		Endpoint = 192.0.2.2:51820
	""".trimIndent()
	val profiles = VpnProfiles(context)
	val controller = VpnController.get(context)
	fun waitSaved() = runBlocking { withTimeout(15000) { controller.saving.first { !it } } }
	waitSaved()
	val before = controller.catalog.value
	check(before.profiles.isEmpty() && VpnNetwork.gate.direct)
	// Do not request system consent or start the dummy peer on any network.
	try {
		instrumentation.runOnMainSync { controller.add("ID") { input.encodeToByteArray() } }
		waitSaved()
		val id = controller.catalog.value.profiles.single().id
		val stored = profiles.config(id)
		check(stored.`interface`.includedApplications == setOf(context.packageName))
		check(stored.`interface`.excludedApplications.isEmpty())
		val file = File(context.noBackupFilesDir, "vpn-profiles-v1")
		check(file.isFile && !file.readBytes().decodeToString().contains(key))
		check(!controller.catalog.value.toString().contains(key))
		runEmptyComposeUiTest {
			ActivityScenario.launch<SettingsActivity>(context.vpnSettingsIntent()).use { scenario ->
				fun label(res: Int) = onNodeWithText(context.getString(res), useUnmergedTree = true)
				fun awaitLabel(res: Int) {
					waitUntil(timeoutMillis = 10000) {
						onAllNodesWithText(context.getString(res), useUnmergedTree = true)
							.fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1
					}
					label(res).assertExists()
				}
				awaitLabel(R.string.miyorare_vpn_off)
				label(R.string.miyorare_vpn_test).assertExists()
				assertVpnLayoutSeparated()
				onNodeWithText(key, substring = true, useUnmergedTree = true).assertDoesNotExist()
				val policy = VpnNetwork.policy
				val states = listOf(VpnStatus.WaitingPermission, VpnStatus.Connecting, VpnStatus.Reconnecting(1),
					VpnStatus.Testing, VpnStatus.Failed(org.koitharu.kotatsu.core.network.vpn.VpnFailure.DNS_FAILED),
					VpnStatus.AwaitingDecision)
				for (state in states) {
					scenario.onActivity { policy.network.interrupt(state) }
					awaitLabel(state.indicator().label)
					assertVpnLayoutSeparated()
					val visible = VpnController.displayNow
					check(visible == state)
					val notification = VpnStatusService.notification(context, visible)
					check(notification.smallIcon.resId == state.indicator().icon)
					check(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString() ==
						context.getString(state.indicator().label))
					label(R.string.miyorare_vpn_connected).assertDoesNotExist()
				}
				scenario.onActivity { policy.turnOff() }
				awaitLabel(R.string.miyorare_vpn_off)
				check(Process.myPid() == pid)
			}
		}
		evidence("VPN settings: app-only import, encrypted no-backup storage, pending states and same PID")
	} finally {
		instrumentation.runOnMainSync {
			VpnNetwork.policy.turnOff()
			controller.catalog.value.profiles.singleOrNull()?.let { controller.delete(it.id) }
		}
		waitSaved()
		profiles.load()
		check(profiles.catalog.value == before)
	}
}

/** Exercise the real worker's HTTP path separately from its queued WorkManager state test. */
internal suspend fun verifyInterruptedPage(worker: DownloadWorker, folder: File) = withContext(Dispatchers.IO) {
	val pageBytes = ByteArray(262144) { ((it * 53 + it / 17) % 256).toByte() }
	val repo = EmptyMangaRepository(MissingMangaSource("VPN_TEST"))
	val partial = File(folder, "0-2.part")
	val ready = File(folder, "0-2.ready")
	val pause = PausingHandle()
	val policy = VpnNetwork.policy
	fun Socket.headers(): List<String> {
		soTimeout = 5000
		val input = getInputStream().bufferedReader()
		val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
		check(headers.first().startsWith("GET /page "))
		return headers
	}
	ServerSocket(0, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { server ->
		val address = "http://127.0.0.1:${server.localPort}/page"
		val page = MangaPage(id = 2L, url = address, preview = null, source = repo.source)
		server.soTimeout = 10000
		val transfer = async(pause) {
			worker.networkRead { worker.downloadFile(address, folder, repo, page, "0-2") }
		}
		try {
			server.accept().use { first ->
				check(first.headers().none { it.startsWith("Range:", true) })
				val out = first.getOutputStream()
				out.write("HTTP/1.1 200 OK\r\nContent-Length: ${pageBytes.size}\r\n\r\n".toByteArray())
				out.write(pageBytes, 0, 98304)
				out.flush()
				withTimeout(8000) { while (partial.length() < 65536) delay(10) }
				val session = policy.begin(UUID.randomUUID(), requestPermission = true)
				check(try { first.getInputStream().read() } catch (_: SocketException) { -1 } == -1)
				check(policy.network.awaitIdle(5000))
				policy.permission(session, false)
			}
			server.soTimeout = 350
			fun held() {
				check(runCatching { server.accept().close() }.exceptionOrNull() is SocketTimeoutException)
				check(transfer.isActive && !ready.exists())
			}
			held()
			val prefix = partial.readBytes()
			val offset = prefix.size
			check(offset in 65536..98304 && prefix.contentEquals(pageBytes.copyOf(offset)))
			pause.pause()
			policy.turnOff()
			held()
			check(partial.readBytes().contentEquals(prefix))
			server.soTimeout = 10000
			pause.resume()
			server.accept().use { next ->
				check(next.headers().any { it.equals("Range: bytes=$offset-", true) })
				val out = next.getOutputStream()
				out.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $offset-${pageBytes.lastIndex}/${pageBytes.size}\r\n" +
					"Content-Length: ${pageBytes.size - offset}\r\nConnection: close\r\n\r\n").toByteArray())
				out.write(pageBytes, offset, pageBytes.size - offset)
				out.flush()
			}
			check(withTimeout(8000) { transfer.await() } == ready)
			check(!partial.exists() && ready.readBytes().contentEquals(pageBytes))
			evidence("DownloadWorker HTTP: held at $offset bytes, manual pause, Range 206, exact final bytes")
		} finally {
			pause.resume()
			policy.turnOff()
			transfer.cancelAndJoin()
		}
	}
}
