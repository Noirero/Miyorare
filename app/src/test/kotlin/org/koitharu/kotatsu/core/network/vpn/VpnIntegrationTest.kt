package org.koitharu.kotatsu.core.network.vpn

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.R
import java.io.File
import java.util.Base64
import java.util.UUID
import javax.crypto.KeyGenerator

class VpnIntegrationTest {
	private val secret = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 13).toByte() })
	private val input = """
		[Interface]
		PrivateKey = $secret
		Address = 192.0.2.1/32
		DNS = 192.0.2.53
		ExcludedApplications = org.example.reader
		[Peer]
		PublicKey = ${Base64.getEncoder().encodeToString(ByteArray(32) { (it + 49).toByte() })}
		AllowedIPs = 0.0.0.0/0, ::/0
		Endpoint = 192.0.2.5:51820
	""".trimIndent()

	@Test fun importForcesAppOnlyAndRejectsSplitOrIncompleteProfiles() {
		fun parse(value: String) = VpnConfig.parse(value.encodeToByteArray(), "org.example.reader")
		val config = parse(input)
		assertEquals(setOf("org.example.reader"), config.`interface`.includedApplications)
		assertTrue(config.`interface`.excludedApplications.isEmpty())
		// WireGuard KeyPair has reference equality. Compare canonical fields without printing keys.
		val canonical = config.toWgQuickString()
		assertTrue(canonical == parse(canonical).toWgQuickString())
		for (invalid in listOf(input + "\n" + input, input.replace("DNS = 192.0.2.53", ""),
			input.replace("0.0.0.0/0", "192.0.2.0/24"), input.substringBefore("Endpoint"),
			input.replace("192.0.2.53", "127.0.0.1"), input.replace(secret, "bad"))) {
			assertTrue(runCatching { parse(invalid) }.isFailure)
		}
		assertTrue(runCatching { VpnConfig.read(ByteArray(VpnConfig.LIMIT + 1).inputStream()) }.isFailure)
	}

	@Test fun sealedProfilesNeverExposeSecretOrAcceptModifiedStorage() {
		val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
		val envelope = VpnEnvelope { key }
		val bytes = input.encodeToByteArray()
		val encrypted = envelope.seal(bytes)
		assertFalse(encrypted.contentEquals(envelope.seal(bytes)))
		assertFalse(encrypted.decodeToString().contains(secret))
		assertArrayEquals(bytes, envelope.open(encrypted))
		encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
		assertTrue(runCatching { envelope.open(encrypted) }.isFailure)
	}

	@Test fun onlyMetadataReachesSettingsAndStorageIsOutsideBackupsAndDiagnostics() {
		val metadata = VpnCatalog(listOf(VpnProfile(UUID.randomUUID(), "ID", VpnLastTest(10, null))))
		assertFalse(metadata.toString().contains(secret))
		val root = File("src/main/kotlin/org/koitharu/kotatsu/core/network/vpn")
		val storage = File(root, "VpnProfiles.kt").readText()
		assertTrue(storage.contains("context.noBackupFilesDir"))
		assertTrue(storage.contains("AndroidKeyStore"))
		for (file in root.listFiles().orEmpty().filter { it.extension == "kt" }) {
			assertFalse(file.readText().contains("SharedPreferences"))
			assertFalse(file.readText().contains("Log."))
			assertFalse(file.readText().contains("printStackTrace"))
			assertFalse(file.readText().contains("Diagnostic"))
		}
	}

	@Test fun onlyVerifiedStateShowsProtectedIconAndAllTransitionsAreExplicit() {
		val statuses = listOf(VpnStatus.AwaitingDecision, VpnStatus.WaitingPermission, VpnStatus.Connecting,
			VpnStatus.Reconnecting(2), VpnStatus.Testing, VpnStatus.Failed(VpnFailure.UNKNOWN))
		for (status in statuses) {
			assertNotEquals(R.drawable.ic_shield, status.indicator().icon)
			assertTrue(status.pauseTransfers)
			assertFalse(status.allowExistingProxy)
		}
		assertEquals(VpnStatus.Testing, visibleVpnStatus(VpnStatus.Connected, true))
		assertEquals(R.drawable.ic_shield, VpnStatus.Connected.indicator().icon)
		for ((dir, warning) in listOf("values" to "Not protected", "values-in" to "Belum terlindungi")) {
			val lines = File("src/main/res/$dir/miyorare_vpn.xml").readLines()
			for (label in listOf("permission", "connecting", "reconnecting", "testing", "failed", "awaiting")) {
				assertTrue(lines.single { it.contains("\"miyorare_vpn_$label\"") }.contains(warning))
			}
		}
	}

	@Test fun dnsCheckRequiresAnswerToThisQuestionAndRejectsErrors() {
		val query = VpnDns.question()
		val reply = query + byteArrayOf(0, 0, 2, 0, 1, 0, 0, 0, 60, 0, 3, 1, 97, 0)
		reply[2] = 0x81.toByte()
		reply[3] = 0x80.toByte()
		reply[7] = 1
		assertTrue(VpnDns.matches(query, reply, reply.size))
		assertFalse(VpnDns.matches(query, reply, 17))
		assertFalse(VpnDns.matches(query, reply, reply.size - 1))
		assertFalse(VpnDns.matches(query, reply.copyOf().apply { set(19, 1) }, reply.size))
		reply[3] = 3
		assertFalse(VpnDns.matches(query, reply, reply.size))
		reply[3] = 0
		reply[0] = (reply[0].toInt() xor 1).toByte()
		assertFalse(VpnDns.matches(query, reply, reply.size))
	}

	@Test fun temporaryRouteIsVerifiedWhileLiveThenRetiredWithoutOpeningTheGate() = runTest {
		val policy = VpnSessionPolicy(this)
		val id = UUID.randomUUID()
		val owner = policy.begin(id, true)
		var alive = true
		val result = policy.testConfig(id, confirmed = true, permissionOwner = owner, releaseTemporary = {
			alive = false
		}) { reuse ->
			assertFalse(reuse)
			assertFalse(policy.network.allowed)
			VpnEvidence(true, true, true, true, route = VpnRoute(javax.net.SocketFactory.getDefault(), { emptyList() }, { alive }))
		}
		assertNotNull(result)
		assertNull(result?.failure)
		assertFalse(alive)
		assertEquals(VpnStatus.AwaitingDecision, policy.status.value)
		assertFalse(policy.network.allowed)
	}

	@Test fun serviceFailureDuringTemporaryTestRemainsClosedUntilOff() = runTest {
		val policy = VpnSessionPolicy(this)
		val id = UUID.randomUUID()
		val owner = policy.begin(id, true)
		val running = async(start = CoroutineStart.UNDISPATCHED) {
			policy.testConfig(id, confirmed = true, permissionOwner = owner) { awaitCancellation() }
		}
		assertEquals(VpnStatus.Testing, policy.status.value)
		policy.failClosed(VpnFailure.UNKNOWN)
		running.join()
		assertTrue(running.isCancelled)
		assertEquals(VpnStatus.Failed(VpnFailure.UNKNOWN), policy.status.value)
		assertFalse(policy.network.allowed)
		policy.turnOff()
		assertTrue(policy.network.direct)
	}

	@Test fun pendingPermissionCannotOpenDirectAccessOrPublishStaleTestResults() = runTest {
		val policy = VpnSessionPolicy(this)
		val id = UUID.randomUUID()
		val old = policy.begin(id, true)
		val current = policy.begin(id, true)
		assertNull(policy.testConfig(id, false, false, true, permissionOwner = old) { error("stale") })
		assertEquals(VpnStatus.WaitingPermission, policy.status.value)
		val outcome = policy.testConfig(id, false, false, true, permissionOwner = current) {
			assertEquals(VpnStatus.Testing, policy.status.value)
			VpnEvidence(failure = VpnFailure.DNS_FAILED)
		}
		assertEquals(VpnFailure.DNS_FAILED, outcome?.failure)
		assertEquals(VpnStatus.AwaitingDecision, policy.status.value)
		assertFalse(policy.network.allowed)
		policy.turnOff()
		assertTrue(policy.network.direct)
	}
}
