package org.koitharu.kotatsu.core.network.vpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import java.util.UUID

/** Session commands and callback ownership are serialized on the main thread. */
internal class VpnController private constructor(private val app: Context) {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
	private val policy = VpnNetwork.policy
	private val store = VpnProfiles(app)
	val catalog = store.catalog
	val testId = testing.asStateFlow()
	val notice = MutableStateFlow<Int?>(null)
	val saving = MutableStateFlow(false)
	private val pending = MutableStateFlow<UUID?>(null)
	val active = pending.asStateFlow()
	private var command: Job? = null
	private var monitor: Job? = null
	private var session: VpnSessionPolicy.Session? = null
	private var route: WireGuardRoute? = null
	private var permissionId: UUID? = null
	@Volatile private var generation = 0L

	init {
		edit { store.load() }
		scope.launch {
			display.collect { status ->
				VpnStatusService.showDecision(app, status)
				if (status is VpnStatus.Failed) {
					monitor?.cancel()
					route?.close()
					route = null
				}
			}
		}
	}

	private fun edit(block: () -> Unit) {
		if (saving.value) return
		saving.value = true
		notice.value = null
		scope.launch {
			try {
				withContext(Dispatchers.IO) { block() }
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				notice.value = R.string.miyorare_vpn_save_error
			} finally {
				saving.value = false
			}
		}
	}

	fun add(country: String, read: () -> ByteArray) {
		edit {
			val config = try {
				val raw = read()
				try { VpnConfig.parse(raw, app.packageName) } finally { raw.fill(0) }
			} catch (_: Exception) {
				notice.value = R.string.miyorare_vpn_invalid
				return@edit
			}
			store.add(country, config)
		}
	}

	fun delete(profile: UUID) {
		if (pending.value == profile || testing.value == profile) {
			notice.value = R.string.miyorare_vpn_active_delete
		} else edit { store.delete(profile) }
	}

	fun select(profile: UUID) {
		if (policy.status.value == VpnStatus.Off) edit { store.select(profile) }
	}

	/** Tests that might disturb another tunnel or a download are always confirmed in the UI. */
	fun request(profile: UUID, test: Boolean, prompt: (Intent, UUID) -> Unit) {
		if (saving.value || testing.value != null || permissionId != null ||
			catalog.value.profiles.none { it.id == profile }
		) return
		notice.value = null
		if (test && pending.value == profile && policy.status.value == VpnStatus.Connected) {
			val current = route ?: return
			monitor?.cancel()
			testing.value = profile
			val ticket = generation
			command = scope.launch { runTest(ticket, profile, null, current) }
			return
		}
		cancelCommands()
		if (test) testing.value = profile
		pending.value = profile
		val owner = policy.begin(profile, requestPermission = true)
		session = owner
		route?.close()
		route = null
		val id = UUID.randomUUID()
		permissionId = id
		try {
			val intent = VpnService.prepare(app)
			if (intent == null) permission(id, Activity.RESULT_OK) else prompt(intent, id)
		} catch (_: Exception) {
			permission(id, Activity.RESULT_CANCELED)
		}
	}

	fun permission(id: UUID, result: Int) {
		if (permissionId != id) return
		permissionId = null
		val owner = session ?: return
		val profile = owner.profile
		val test = testing.value != null
		val ticket = generation
		val granted = result == Activity.RESULT_OK && runCatching { VpnService.prepare(app) == null }.getOrDefault(false)
		if (!granted) {
			policy.permission(owner, false)
			if (test) command = scope.launch {
				saveTest(ticket, profile, VpnLastTest(System.currentTimeMillis(), VpnFailure.PERMISSION_DENIED))
			}
			return
		}
		if (!test) policy.permission(owner, true)
		try {
			app.startForegroundService(Intent(app, VpnStatusService::class.java))
		} catch (_: Exception) {
			foregroundFailed()
			return
		}
		command = scope.launch {
			if (test) {
				runTest(ticket, profile, owner, null)
				return@launch
			}
			val result = checkVpn {
				val blocked = policy.drain()
				if (blocked != null) return@checkVpn VpnEvidence(failure = blocked)
				withContext(Dispatchers.IO) { store.select(profile) }
				attempt(owner)
			}
			policy.checked(owner, result)
		}
	}

	private suspend fun runTest(ticket: Long, id: UUID, owner: VpnSessionPolicy.Session?, current: WireGuardRoute?) {
		try {
			// The UI always confirms before requesting permission. Only a test with
			// its own permission ticket may displace a connection or hold downloads.
			val result = policy.testConfig(
				id, confirmed = owner != null, permissionOwner = owner,
				releaseTemporary = {
					if (ticket == generation) {
						route?.close()
						route = null
					}
				},
			) { reuse ->
				if (reuse) checkNotNull(current).verify() else attempt(checkNotNull(owner))
			}
			if (result != null && ticket == generation) {
				if (owner != null) {
					session = null
					pending.value = null
				}
				saveTest(ticket, id, result)
			}
		} finally {
			if (ticket == generation) {
				testing.value = null
				if (current != null && route === current && policy.status.value == VpnStatus.Connected) {
					session?.let { watch(it, current) }
				}
			}
		}
	}

	private suspend fun saveTest(ticket: Long, id: UUID, result: VpnLastTest) {
		try {
			withContext(Dispatchers.IO) { store.record(id, result) { ticket == generation } }
		} catch (e: CancellationException) {
			throw e
		} catch (_: Exception) {
			if (ticket == generation) notice.value = R.string.miyorare_vpn_save_error
		} finally {
			if (ticket == generation) testing.value = null
		}
	}

	private suspend fun attempt(owner: VpnSessionPolicy.Session): VpnEvidence {
		if (session !== owner || VpnService.prepare(app) != null) return VpnEvidence(failure = VpnFailure.PERMISSION_DENIED)
		route?.close()
		val next = WireGuardRoute(app) { lost -> scope.launch { handleLoss(owner, lost) } }
		route = next
		var keep = false
		try {
			val config = withContext(Dispatchers.IO) { store.config(owner.profile) }
			val evidence = next.start(config)
			currentCoroutineContext().ensureActive()
			keep = session === owner && evidence.evaluate() == null
			if (keep && testing.value == null) watch(owner, next)
			return evidence
		} finally {
			if (!keep) {
				next.close()
				if (route === next) route = null
			}
		}
	}

	private fun watch(owner: VpnSessionPolicy.Session, current: WireGuardRoute) {
		monitor?.cancel()
		monitor = scope.launch {
			while (route === current) {
				delay(60_000L)
				if (testing.value == null && checkVpn { current.verify() }.evaluate() != null) {
					handleLoss(owner, current)
					return@launch
				}
			}
		}
	}

	private fun handleLoss(owner: VpnSessionPolicy.Session, current: WireGuardRoute) {
		if (session !== owner || route !== current || policy.status.value != VpnStatus.Connected) return
		monitor?.cancel()
		current.close()
		route = null
		if (runCatching { VpnService.prepare(app) != null }.getOrDefault(true)) {
			policy.failed(owner, VpnFailure.PERMISSION_DENIED)
		} else {
			policy.temporaryLoss(owner) { attempt(owner) }
		}
	}

	fun foregroundFailed() {
		if (policy.status.value == VpnStatus.Off || policy.status.value == VpnStatus.AwaitingDecision) return
		val id = testing.value
		policy.failClosed(VpnFailure.UNKNOWN)
		cancelCommands()
		route?.close()
		route = null
		session = null
		if (id != null) command = scope.launch {
			saveTest(generation, id, VpnLastTest(System.currentTimeMillis(), VpnFailure.UNKNOWN))
		}
	}

	fun off() {
		cancelCommands()
		val old = route
		route = null
		session = null
		pending.value = null
		// Keep managed traffic held until native teardown finishes, including a late UP.
		policy.hold()
		old?.close()
		command = scope.launch {
			WireGuardRoute.awaitShutdown()
			policy.turnOff()
		}
	}

	private fun cancelCommands() {
		generation++
		permissionId = null
		command?.cancel()
		monitor?.cancel()
		testing.value = null
	}

	companion object {
		// Observe without opening the encrypted catalog on an ordinary app launch.
		private val testing = MutableStateFlow<UUID?>(null)
		val displayNow get() = visibleVpnStatus(VpnNetwork.gate.status.value, testing.value != null)
		val display = VpnNetwork.gate.status.combine(testing) { _, _ -> displayNow }.distinctUntilChanged()

		@Volatile private var instance: VpnController? = null
		fun get(context: Context): VpnController = instance ?: synchronized(this) {
			instance ?: VpnController(context.applicationContext).also { instance = it }
		}
	}
}
