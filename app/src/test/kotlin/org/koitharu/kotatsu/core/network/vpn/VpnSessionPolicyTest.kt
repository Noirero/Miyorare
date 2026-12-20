package org.koitharu.kotatsu.core.network.vpn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class VpnSessionPolicyTest {
	private val first = UUID(0L, 1L)
	private val second = UUID(0L, 2L)
	private val verified = VpnEvidence(tunnelUp = true, routeVerified = true, freshHandshake = true, dnsVerified = true,
		route = VpnRoute(javax.net.SocketFactory.getDefault(), { emptyList() }, { true }),
	)

	@Test
	fun interruptionAndStartupNeverClaimProtectionOrReconnectOnTheirOwn() = runTest {
		val vpn = VpnSessionPolicy(this, interrupted = true)
		advanceUntilIdle()
		assertEquals(VpnStatus.AwaitingDecision, vpn.status.value)
		assertTrue(vpn.status.value.pauseTransfers)
		assertFalse(vpn.status.value.allowExistingProxy)
		vpn.turnOff()
		assertEquals(VpnStatus.Off, vpn.status.value)
		assertFalse(vpn.status.value.pauseTransfers)
		assertTrue(vpn.status.value.allowExistingProxy)
	}

	@Test
	fun unverifiedConnectionsCannotReleaseTransfers() = runTest {
		val vpn = VpnSessionPolicy(this)
		for (incomplete in listOf(
			verified.copy(tunnelUp = false), verified.copy(routeVerified = false),
			verified.copy(freshHandshake = false), verified.copy(dnsVerified = false),
		)) {
			val session = vpn.begin(first)
			assertEquals(VpnStatus.Connecting, vpn.status.value)
			assertTrue(vpn.status.value.pauseTransfers)
			vpn.checked(session, incomplete)
			assertEquals(VpnStatus.Failed(VpnFailure.UNKNOWN), vpn.status.value)
			assertTrue(vpn.status.value.pauseTransfers)
			assertFalse(vpn.status.value.allowExistingProxy)
		}
	}

	@Test
	fun burstsOfNetworkChangesUseOnlyOneBoundedRetrySequence() = runTest {
		val (vpn, session) = connected()
		val starts = mutableListOf<Long>()
		repeat(100) {
			vpn.temporaryLoss(session) {
				starts += currentTime
				assertEquals(VpnStatus.Reconnecting(starts.size), vpn.status.value)
				assertTrue(vpn.status.value.pauseTransfers)
				VpnEvidence(failure = VpnFailure.SERVER_NO_REPLY)
			}
		}
		assertTrue(vpn.status.value.pauseTransfers)
		advanceTimeBy(2_000)
		assertTrue(starts.isEmpty())
		runCurrent()
		assertEquals(listOf(2_000L), starts)
		repeat(50) { vpn.temporaryLoss(session) { verified } }
		advanceUntilIdle()
		assertEquals(listOf(2_000L, 7_000L, 22_000L), starts)
		assertEquals(VpnStatus.Failed(VpnFailure.SERVER_NO_REPLY), vpn.status.value)
		assertTrue(vpn.status.value.pauseTransfers)
		assertFalse(vpn.status.value.allowExistingProxy)
		vpn.temporaryLoss(session) { verified }
		advanceUntilIdle()
		assertTrue(vpn.status.value.pauseTransfers)
	}

	@Test
	fun timedOutAttemptsTerminateWithoutInventingAReason() = runTest {
		val (vpn, session) = connected()
		vpn.temporaryLoss(session) { delay(60_000); verified }
		advanceUntilIdle()
		assertEquals(52_000L, currentTime)
		assertEquals(VpnStatus.Failed(VpnFailure.UNKNOWN), vpn.status.value)
	}

	@Test
	fun onlyVerifiedRecoveryResumesTransfersAndKeepsProxyOff() = runTest {
		val (vpn, session) = connected()
		var calls = 0
		vpn.temporaryLoss(session) {
			if (++calls == 1) verified.copy(freshHandshake = false) else verified
		}
		advanceTimeBy(6_999)
		assertTrue(vpn.status.value.pauseTransfers)
		advanceUntilIdle()
		assertEquals(2, calls)
		assertEquals(VpnStatus.Connected, vpn.status.value)
		assertFalse(vpn.status.value.pauseTransfers)
		assertFalse(vpn.status.value.allowExistingProxy)
	}

	@Test
	fun permissionLossAndInvalidProfilesStopWithoutFurtherAttempts() = runTest {
		for (reason in listOf(VpnFailure.PERMISSION_DENIED, VpnFailure.INVALID_CONFIG)) {
			val (vpn, session) = connected()
			var calls = 0
			vpn.temporaryLoss(session) {
				calls++
				VpnEvidence(failure = reason)
			}
			advanceUntilIdle()
			assertEquals(1, calls)
			assertEquals(VpnStatus.Failed(reason), vpn.status.value)
		}
	}

	@Test
	fun turningOffCancelsScheduledWorkAndInvalidatesOldCallbacks() = runTest {
		val (vpn, session) = connected()
		var calls = 0
		vpn.temporaryLoss(session) { calls++; verified }
		advanceTimeBy(1_999)
		vpn.turnOff()
		vpn.checked(session, verified)
		vpn.temporaryLoss(session) { calls++; verified }
		advanceUntilIdle()
		assertEquals(0, calls)
		assertEquals(VpnStatus.Off, vpn.status.value)
	}

	@Test
	fun lateSuccessCannotUndoOffOrResumeANewerSession() = runTest {
		for (restart in listOf(false, true)) {
			val (vpn, session) = connected()
			val release = CompletableDeferred<Unit>()
			var started = false
			vpn.temporaryLoss(session) {
				withContext(NonCancellable) {
					started = true
					release.await()
					verified
				}
			}
			advanceTimeBy(2_001)
			assertTrue(started)
			vpn.turnOff()
			if (restart) vpn.begin(first)
			release.complete(Unit)
			advanceUntilIdle()
			assertEquals(if (restart) VpnStatus.Connecting else VpnStatus.Off, vpn.status.value)
		}
	}

	@Test
	fun replacingSessionOrRevokingPermissionInvalidatesOlderWork() = runTest {
		val (vpn, old) = connected()
		vpn.temporaryLoss(old) { verified }
		val current = vpn.begin(second)
		vpn.failed(old, VpnFailure.UNKNOWN)
		vpn.checked(current, verified)
		vpn.temporaryLoss(current) { verified }
		vpn.failed(current, VpnFailure.PERMISSION_DENIED)
		advanceUntilIdle()
		assertEquals(VpnStatus.Failed(VpnFailure.PERMISSION_DENIED), vpn.status.value)
		assertTrue(vpn.status.value.pauseTransfers)
	}

	@Test
	fun testingAnotherProfileOrInterruptingDownloadsRequiresConfirmation() = runTest {
		val (vpn, session) = connected()
		assertEquals(VpnTestAction.CHECK_CURRENT, vpn.testAction(first, true, false))
		assertEquals(VpnTestAction.CONFIRM_INTERRUPTION, vpn.testAction(second, false, false))
		assertEquals(VpnStatus.Connected, vpn.status.value)
		vpn.temporaryLoss(session) { verified }
		assertEquals(VpnTestAction.BUSY, vpn.testAction(second, false, false))
		vpn.turnOff()
		assertEquals(VpnTestAction.CONFIRM_INTERRUPTION, vpn.testAction(first, true, false))
		assertEquals(VpnTestAction.CONFIRM_INTERRUPTION, vpn.testAction(first, false, true))
		assertEquals(VpnTestAction.TEST_TEMPORARILY, vpn.testAction(first, false, false))
	}

	@Test
	fun testsUseCompletionTimeAndPreserveOnlyTypedOutcomes() = runTest {
		val vpn = VpnSessionPolicy(this)
		for (reason in VpnFailure.entries) {
			val result = vpn.testConfig(first, false, false) { VpnEvidence(failure = reason) }
			assertEquals(reason, result?.failure)
		}
		val good = vpn.testConfig(first, false, false, nowMillis = { currentTime }) { reuse ->
			assertFalse(reuse)
			assertTrue(vpn.status.value.pauseTransfers)
			delay(125)
			verified
		}
		assertEquals(125L, requireNotNull(good).finishedAtMillis)
		assertNull(good.failure)
		val bad = vpn.testConfig(first, false, false, nowMillis = { currentTime }) {
			throw IOException("PrivateKey = dummy-only 192.0.2.99 2001:db8::55")
		}
		assertEquals(VpnLastTest(125L, VpnFailure.UNKNOWN), bad)
		assertFalse(bad.toString().contains("dummy"))
		assertFalse(bad.toString().contains("192.0.2.99"))
		assertFalse(bad.toString().contains("2001:db8"))
	}

	@Test
	fun cancellingATestDoesNotReplaceItsPreviousOutcome() = runTest {
		val vpn = VpnSessionPolicy(this)
		val previous = VpnLastTest(12, VpnFailure.DNS_FAILED)
		var last = previous
		val job = launch {
			last = vpn.testConfig(first, false, false) {
				delay(500)
				verified
			} ?: previous
		}
		runCurrent()
		job.cancel()
		advanceUntilIdle()
		assertEquals(previous, last)
		assertEquals(VpnStatus.Off, vpn.status.value)
	}

	@Test
	fun disruptionRequiresConfirmationAndDoesNotActivateTheTestedProfile() = runTest {
		val (vpn, old) = connected()
		var calls = 0
		assertNull(vpn.testConfig(second, true, false) { calls++; verified })
		assertEquals(0, calls)
		assertEquals(VpnStatus.Connected, vpn.status.value)
		val result = vpn.testConfig(second, true, false, confirmed = true) { reuse ->
			assertFalse(reuse)
			assertEquals(VpnStatus.Testing, vpn.status.value)
			assertTrue(vpn.status.value.pauseTransfers)
			assertFalse(vpn.status.value.allowExistingProxy)
			verified
		}
		assertNull(requireNotNull(result).failure)
		vpn.checked(old, verified)
		assertEquals(VpnStatus.AwaitingDecision, vpn.status.value)
		assertTrue(vpn.status.value.pauseTransfers)
	}

	@Test
	fun aConfirmedDisruptiveProbeCannotSilentlyResumeOverTheDefaultNetwork() = runTest {
		for (otherVpn in listOf(false, true)) {
			val vpn = VpnSessionPolicy(this)
			val result = vpn.testConfig(first, !otherVpn, otherVpn, confirmed = true) {
				VpnEvidence(failure = VpnFailure.PERMISSION_DENIED)
			}
			assertEquals(VpnFailure.PERMISSION_DENIED, result?.failure)
			assertEquals(VpnStatus.AwaitingDecision, vpn.status.value)
			assertTrue(vpn.status.value.pauseTransfers)
			assertFalse(vpn.status.value.allowExistingProxy)
			vpn.turnOff()
			assertTrue(vpn.status.value.allowExistingProxy)
		}
	}

	@Test
	fun currentProfileTestReusesConnectionAndBlocksConcurrentProbes() = runTest {
		val (vpn, _) = connected()
		val running = launch {
			vpn.testConfig(first, true, false) { reuse ->
				assertTrue(reuse)
				delay(200)
				verified
			}
		}
		runCurrent()
		assertFalse(vpn.status.value.pauseTransfers)
		assertEquals(VpnTestAction.BUSY, vpn.testAction(first, true, false))
		assertNull(vpn.testConfig(second, true, false, confirmed = true) { throw AssertionError() })
		running.join()
		assertEquals(VpnStatus.Connected, vpn.status.value)
		vpn.testConfig(first, false, false) { VpnEvidence(failure = VpnFailure.DNS_FAILED) }
		assertEquals(VpnStatus.Failed(VpnFailure.DNS_FAILED), vpn.status.value)
	}

	@Test
	fun offInvalidatesALateProbeAndDoesNotPublishItsResult() = runTest {
		val vpn = VpnSessionPolicy(this)
		var result: VpnLastTest? = null
		launch {
			result = vpn.testConfig(first, false, false) {
				withContext(NonCancellable) {
					delay(100)
					verified
				}
			}
		}
		runCurrent()
		assertEquals(VpnStatus.Testing, vpn.status.value)
		vpn.turnOff()
		advanceUntilIdle()
		assertNull(result)
		assertEquals(VpnStatus.Off, vpn.status.value)
	}

	private suspend fun TestScope.connected(): Pair<VpnSessionPolicy, VpnSessionPolicy.Session> {
		val vpn = VpnSessionPolicy(this)
		val session = vpn.begin(first)
		vpn.checked(session, verified)
		assertEquals(VpnStatus.Connected, vpn.status.value)
		return vpn to session
	}
}
