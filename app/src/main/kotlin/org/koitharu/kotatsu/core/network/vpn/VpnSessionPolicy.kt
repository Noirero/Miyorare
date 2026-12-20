package org.koitharu.kotatsu.core.network.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal enum class VpnFailure {
	INVALID_CONFIG, PERMISSION_DENIED, SERVER_NO_REPLY, HANDSHAKE_FAILED, DNS_FAILED, UNKNOWN,
}

/** Evidence belongs to the current attempt. Interface UP alone or a cached handshake is insufficient. */
internal data class VpnEvidence(
	val tunnelUp: Boolean = false,
	val routeVerified: Boolean = false,
	val freshHandshake: Boolean = false,
	val dnsVerified: Boolean = false,
	val failure: VpnFailure? = null,
) {
	fun evaluate(): VpnFailure? = when {
		failure != null -> failure
		tunnelUp && routeVerified && freshHandshake && dnsVerified -> null
		else -> VpnFailure.UNKNOWN
	}
}

/** Only this pair belongs in a profile's test history. No raw configuration, addresses or errors. */
internal data class VpnLastTest(val finishedAtMillis: Long, val failure: VpnFailure?)

internal enum class VpnTestAction { CHECK_CURRENT, TEST_TEMPORARILY, CONFIRM_INTERRUPTION, BUSY }

internal sealed interface VpnStatus {
	data object Off : VpnStatus
	data object AwaitingDecision : VpnStatus
	data object Connecting : VpnStatus
	data object Testing : VpnStatus
	data object Connected : VpnStatus
	data class Reconnecting(val attempt: Int) : VpnStatus
	data class Failed(val reason: VpnFailure) : VpnStatus

	// This is a policy for callers. It does not establish or enforce a network route.
	val pauseTransfers: Boolean get() = this != Off && this != Connected
	val allowExistingProxy: Boolean get() = this == Off
}

/**
 * One owner dispatcher for commands and callbacks. A session object identifies the connection,
 * even if the same profile is selected again. The transport owns tunnel teardown and must honour
 * cancellation. Recreating a protected session never implicitly starts a connection or goes direct.
 */
internal class VpnSessionPolicy(
	private val scope: CoroutineScope,
	interrupted: Boolean = false,
) {
	internal class Session(val profile: UUID)

	private val current = MutableStateFlow<VpnStatus>(if (interrupted) VpnStatus.AwaitingDecision else VpnStatus.Off)
	val status = current.asStateFlow()
	private var session: Session? = null
	private var recovery: Job? = null
	private var testJob: Job? = null

	fun begin(profile: UUID): Session {
		invalidate()
		current.value = VpnStatus.Connecting
		return Session(profile).also { session = it }
	}

	fun checked(owner: Session, evidence: VpnEvidence) {
		if (owner !== session || current.value != VpnStatus.Connecting) return
		current.value = evidence.evaluate()?.let(VpnStatus::Failed) ?: VpnStatus.Connected
	}

	fun testAction(profile: UUID, downloadsRunning: Boolean, anotherVpnActive: Boolean): VpnTestAction {
		if (testJob != null) return VpnTestAction.BUSY
		return when (current.value) {
			VpnStatus.Connecting, VpnStatus.Testing, is VpnStatus.Reconnecting -> VpnTestAction.BUSY
			VpnStatus.Connected -> if (!anotherVpnActive && profile == session?.profile) {
				VpnTestAction.CHECK_CURRENT
			} else {
				VpnTestAction.CONFIRM_INTERRUPTION
			}
			else -> if (anotherVpnActive || downloadsRunning) {
				VpnTestAction.CONFIRM_INTERRUPTION
			} else {
				VpnTestAction.TEST_TEMPORARILY
			}
		}
	}

	/**
	 * A temporary probe must close its own tunnel before returning. A displaced connection is
	 * never marked healthy without a new verification. A read-only check may reuse a live tunnel.
	 */
	suspend fun testConfig(
		profile: UUID,
		downloadsRunning: Boolean,
		anotherVpnActive: Boolean,
		confirmed: Boolean = false,
		nowMillis: () -> Long = System::currentTimeMillis,
		probe: suspend (reuseCurrent: Boolean) -> VpnEvidence,
	): VpnLastTest? = coroutineScope {
		val prior = current.value
		val action = testAction(profile, downloadsRunning, anotherVpnActive)
		if (action == VpnTestAction.BUSY ||
			(action == VpnTestAction.CONFIRM_INTERRUPTION && !confirmed)
		) return@coroutineScope null

		val reuse = action == VpnTestAction.CHECK_CURRENT
		if (!reuse) invalidate()
		val job = currentCoroutineContext().job
		testJob = job
		if (!reuse) current.value = VpnStatus.Testing
		try {
			val failure = checkVpn { probe(reuse) }
			currentCoroutineContext().ensureActive()
			if (reuse && failure != null) {
				session = null
				current.value = VpnStatus.Failed(failure)
			}
			VpnLastTest(nowMillis(), failure)
		} finally {
			if (testJob === job) {
				testJob = null
				if (!reuse) {
					// Android may already have revoked the previous provider. Never infer that
					// its route or permission returned just because this test has finished.
					current.value = if (prior == VpnStatus.Off && !anotherVpnActive && !downloadsRunning) {
						VpnStatus.Off
					} else {
						VpnStatus.AwaitingDecision
					}
				}
			}
		}
	}

	fun temporaryLoss(owner: Session, attempt: suspend () -> VpnEvidence) {
		if (owner !== session || current.value != VpnStatus.Connected) return
		cancelTest()
		current.value = VpnStatus.Reconnecting(1)
		recovery = scope.launch {
			for ((index, wait) in RETRY_DELAYS_MS.withIndex()) {
				current.value = VpnStatus.Reconnecting(index + 1)
				delay(wait)
				val failure = checkVpn(attempt)
				currentCoroutineContext().ensureActive()
				if (owner !== session) return@launch
				if (failure == null) {
					current.value = VpnStatus.Connected
					return@launch
				}
				if (failure == VpnFailure.INVALID_CONFIG || failure == VpnFailure.PERMISSION_DENIED ||
					index == RETRY_DELAYS_MS.lastIndex
				) {
					current.value = VpnStatus.Failed(failure)
					return@launch
				}
			}
		}
	}

	fun failed(owner: Session, reason: VpnFailure) {
		if (owner !== session) return
		invalidate()
		current.value = VpnStatus.Failed(reason)
	}

	fun turnOff() {
		invalidate()
		current.value = VpnStatus.Off
	}

	private fun invalidate() {
		session = null
		cancelTest()
		recovery?.cancel()
		recovery = null
	}

	private fun cancelTest() {
		val job = testJob
		testJob = null
		job?.cancel()
	}

	private companion object {
		val RETRY_DELAYS_MS = longArrayOf(2_000, 5_000, 15_000)
	}
}

private suspend fun checkVpn(probe: suspend () -> VpnEvidence): VpnFailure? = try {
	// A timeout alone cannot distinguish an unreachable endpoint from a handshake failure.
	val result = withTimeoutOrNull(10_000L) { probe() }
	if (result == null) VpnFailure.UNKNOWN else result.evaluate()
} catch (_: CancellationException) {
	currentCoroutineContext().ensureActive()
	VpnFailure.UNKNOWN
} catch (_: Exception) {
	VpnFailure.UNKNOWN
}
