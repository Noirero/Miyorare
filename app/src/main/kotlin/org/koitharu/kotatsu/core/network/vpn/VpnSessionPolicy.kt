package org.koitharu.kotatsu.core.network.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal enum class VpnFailure {
	INVALID_CONFIG, PERMISSION_DENIED, SERVER_NO_REPLY, HANDSHAKE_FAILED, DNS_FAILED, LEGACY_PACK, NOT_IDLE, UNKNOWN,
}

/** Evidence belongs to the current attempt. Interface UP alone or a cached handshake is insufficient. */
internal data class VpnEvidence(
	val tunnelUp: Boolean = false,
	val routeVerified: Boolean = false,
	val freshHandshake: Boolean = false,
	val dnsVerified: Boolean = false,
	val failure: VpnFailure? = null,
	val route: VpnRoute? = null,
) {
	fun evaluate(): VpnFailure? = when {
		failure != null -> failure
		tunnelUp && routeVerified && freshHandshake && dnsVerified && route?.live() == true -> null
		else -> VpnFailure.UNKNOWN
	}
}

/** Only this pair belongs in a profile's test history. No raw configuration, addresses or errors. */
internal data class VpnLastTest(val finishedAtMillis: Long, val failure: VpnFailure?)

internal enum class VpnTestAction { CHECK_CURRENT, TEST_TEMPORARILY, CONFIRM_INTERRUPTION, BUSY }

internal sealed interface VpnStatus {
	data object Off : VpnStatus
	data object AwaitingDecision : VpnStatus
	data object WaitingPermission : VpnStatus
	data object Connecting : VpnStatus
	data object Testing : VpnStatus
	data object Connected : VpnStatus
	data class Reconnecting(val attempt: Int) : VpnStatus
	data class Failed(val reason: VpnFailure) : VpnStatus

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
	val network: VpnDispatch = VpnDispatch(),
) {
	internal class Session(val profile: UUID)

	val status = network.status
	init { if (interrupted) network.interrupt(VpnStatus.AwaitingDecision) }
	private var session: Session? = null
	private var recovery: Job? = null
	private var testJob: Job? = null

	fun begin(profile: UUID, requestPermission: Boolean = false): Session {
		invalidate()
		network.interrupt(if (requestPermission) VpnStatus.WaitingPermission else VpnStatus.Connecting)
		return Session(profile).also { session = it }
	}

	fun permission(owner: Session, granted: Boolean) {
		if (owner !== session || status.value != VpnStatus.WaitingPermission) return
		if (granted) network.interrupt(VpnStatus.Connecting) else failed(owner, VpnFailure.PERMISSION_DENIED)
	}

	internal suspend fun drain(): VpnFailure? = when {
		!network.supportsControl -> VpnFailure.LEGACY_PACK
		!network.awaitIdle(5000) -> VpnFailure.NOT_IDLE
		else -> null
	}

	suspend fun checked(owner: Session, evidence: VpnEvidence) {
		if (owner !== session || status.value != VpnStatus.Connecting) return
		val token = network.generation
		val failure = evidence.evaluate() ?: drain()
		if (owner !== session || token != network.generation) return
		if (failure != null || !network.connect(token, checkNotNull(evidence.route))) {
			failed(owner, failure ?: VpnFailure.UNKNOWN)
		}
	}

	fun testAction(profile: UUID, downloadsRunning: Boolean, anotherVpnActive: Boolean): VpnTestAction {
		if (testJob != null) return VpnTestAction.BUSY
		return when (status.value) {
			VpnStatus.WaitingPermission, VpnStatus.Connecting, VpnStatus.Testing, is VpnStatus.Reconnecting -> VpnTestAction.BUSY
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
	 * Release a temporary tunnel only after checking its live evidence. A displaced connection is
	 * never marked healthy without a new verification. A read-only check may reuse a live tunnel.
	 */
	suspend fun testConfig(
		profile: UUID,
		downloadsRunning: Boolean = false,
		anotherVpnActive: Boolean = false,
		confirmed: Boolean = false,
		nowMillis: () -> Long = System::currentTimeMillis,
		permissionOwner: Session? = null,
		releaseTemporary: () -> Unit = {},
		probe: suspend (reuseCurrent: Boolean) -> VpnEvidence,
	): VpnLastTest? = coroutineScope {
		val prior = status.value
		val action = if (permissionOwner != null) {
			if (permissionOwner !== session || permissionOwner.profile != profile ||
				prior != VpnStatus.WaitingPermission || testJob != null || !confirmed
			) return@coroutineScope null
			VpnTestAction.CONFIRM_INTERRUPTION
		} else testAction(profile, downloadsRunning, anotherVpnActive)
		if (action == VpnTestAction.BUSY ||
			(action == VpnTestAction.CONFIRM_INTERRUPTION && !confirmed)
		) return@coroutineScope null

		val reuse = action == VpnTestAction.CHECK_CURRENT
		if (!reuse) invalidate()
		val job = currentCoroutineContext().job
		testJob = job
		if (!reuse) network.interrupt(VpnStatus.Testing)
		try {
			val failure = checkVpn {
				val blocked = if (reuse) null else drain()
				if (blocked == null) probe(reuse) else VpnEvidence(failure = blocked)
			}.evaluate()
			currentCoroutineContext().ensureActive()
			if (reuse && failure != null) {
				session = null
				network.interrupt(VpnStatus.Failed(failure))
			}
			VpnLastTest(nowMillis(), failure)
		} finally {
			if (!reuse) releaseTemporary()
			if (testJob === job) {
				testJob = null
				if (!reuse) {
					// Android may already have revoked the previous provider. Never infer that
					// its route or permission returned just because this test has finished.
					if (prior == VpnStatus.Off && !anotherVpnActive && !downloadsRunning) {
						network.off()
					} else {
						network.interrupt(VpnStatus.AwaitingDecision)
					}
				}
			}
		}
	}

	fun temporaryLoss(owner: Session, attempt: suspend () -> VpnEvidence) {
		if (owner !== session || status.value != VpnStatus.Connected) return
		cancelTest()
		network.interrupt(VpnStatus.Reconnecting(1))
		recovery = scope.launch {
			for ((index, wait) in RETRY_DELAYS_MS.withIndex()) {
				if (index != 0) network.interrupt(VpnStatus.Reconnecting(index + 1))
				delay(wait)
				val token = network.generation
				val evidence = checkVpn {
					val blocked = drain()
					if (blocked == null) attempt() else VpnEvidence(failure = blocked)
				}
				currentCoroutineContext().ensureActive()
				if (owner !== session) return@launch
				val reason = evidence.evaluate()
				if (reason == null && network.connect(token, checkNotNull(evidence.route))) return@launch
				val failure = reason ?: VpnFailure.UNKNOWN
				if (failure == VpnFailure.INVALID_CONFIG || failure == VpnFailure.PERMISSION_DENIED ||
					failure == VpnFailure.LEGACY_PACK ||
					index == RETRY_DELAYS_MS.lastIndex
				) {
					network.interrupt(VpnStatus.Failed(failure))
					return@launch
				}
			}
		}
	}

	fun failed(owner: Session, reason: VpnFailure) {
		if (owner !== session) return
		failClosed(reason)
	}

	/** Service failure also invalidates a temporary test, which has no connection owner. */
	fun failClosed(reason: VpnFailure) {
		invalidate()
		network.interrupt(VpnStatus.Failed(reason))
	}

	fun hold() {
		invalidate()
		network.interrupt(VpnStatus.AwaitingDecision)
	}

	fun turnOff() {
		invalidate()
		network.off()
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

internal suspend fun checkVpn(probe: suspend () -> VpnEvidence): VpnEvidence = try {
	// A timeout alone cannot distinguish an unreachable endpoint from a handshake failure.
	val result = withTimeoutOrNull(10_000L) { probe() }
	result ?: VpnEvidence(failure = VpnFailure.UNKNOWN)
} catch (_: CancellationException) {
	currentCoroutineContext().ensureActive()
	VpnEvidence(failure = VpnFailure.UNKNOWN)
} catch (_: Exception) {
	VpnEvidence(failure = VpnFailure.UNKNOWN)
}
