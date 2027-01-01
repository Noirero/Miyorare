package org.koitharu.kotatsu.scrobbling.discord

import android.content.Context
import android.os.Process
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.koitharu.kotatsu.core.prefs.AppSettings
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class DiscordTransportStatus {
	NOT_INSTALLED, SELECT_APP, NOT_TRIED, CONNECTING, TEST_PASSED, READY, CONNECTED,
	WAITING_READER, HIDDEN, PUBLISHING, READY_TIMEOUT, UPDATE_TIMEOUT, UPDATE_REJECTED, ENDED,
	NOT_LOGGED_IN, REJECTED, DISCONNECTED, UPDATE_FAILED, CLOSED,
	CLEARING, CLEAR_FAILED, PRIVATE, INCOGNITO, PEEK, SOURCE, CATEGORY, HOURS, NSFW,
}

internal typealias DiscordReading = suspend () -> DiscordReadingResult?

internal data class DiscordProvider(
	val packageName: String,
	val serviceName: String,
	val uid: Int,
	val label: String = packageName,
)

internal data class DiscordApps(val providers: List<DiscordProvider>, val selected: String?) {
	val packages get() = providers.map { it.packageName }
	val labels get() = providers.map {
		if (it.label == it.packageName) it.label else "${it.label} (${it.packageName})"
	}
}

internal interface DiscordLink {
	fun bind(): Boolean
	fun unbind()
	fun ping(): Boolean
	fun send(frame: String)
	fun close()

	interface Listener {
		fun opened()
		fun frame(json: String)
		fun closed(code: Int)
	}
}

@Singleton
class InstalledDiscordTransport @Inject constructor(
	@ApplicationContext context: Context,
	private val settings: AppSettings,
) {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
	private val session = DiscordSession(
		scope = scope,
		discover = context::discordProviders,
		preference = { settings.confirmedDiscordProvider },
		allowed = { settings.isDiscordRpcEnabled && !settings.isDiscordPaused() },
		failure = settings::recordDiscordFailure,
		pid = Process.myPid(),
		link = { provider, listener -> DiscordBinding(context, scope, provider, listener) },
	)
	val status: StateFlow<DiscordTransportStatus> = session.status
	internal val apps: StateFlow<DiscordApps> = session.apps

	init {
		scope.launch {
			settings.observe(AppSettings.KEY_DISCORD_RPC, AppSettings.KEY_DISCORD_PAUSED_UNTIL, AppSettings.KEY_DISCORD_PROVIDER)
				.drop(1)
				.collect { key ->
					if (key == AppSettings.KEY_DISCORD_PROVIDER) session.refresh()
					session.settingsChanged()
				}
		}
	}

	fun refresh() {
		scope.launch { session.refresh() }
	}

	fun select(packageName: String) {
		scope.launch {
			if (packageName !in apps.value.packages) return@launch
			settings.discordProviderPackage = packageName
			session.refresh()
			session.settingsChanged()
		}
	}

	fun testConnection() {
		scope.launch { session.testConnection() }
	}

	internal fun update(read: DiscordReading, page: Boolean = false) {
		scope.launch { session.update(read, page) }
	}

	internal fun stop(read: DiscordReading) {
		scope.launch { session.stop(read) }
	}

	internal fun waiting(read: DiscordReading) {
		scope.launch { session.waiting(read) }
	}
}

/** All state transitions run on the transport's serial dispatcher, including Binder callbacks. */
internal class DiscordSession(
	private val scope: CoroutineScope,
	private val discover: () -> List<DiscordProvider>,
	private val preference: () -> String?,
	private val allowed: () -> Boolean,
	private val failure: (DiscordFailureCode) -> Unit,
	private val pid: Int,
	private val worker: () -> CoroutineDispatcher = { discordBinderIo.limitedParallelism(1) },
	private val link: (DiscordProvider, DiscordLink.Listener) -> DiscordLink,
) {
	val status = MutableStateFlow(DiscordTransportStatus.NOT_TRIED)
	val apps = MutableStateFlow(DiscordApps(emptyList(), null))
	private var provider: DiscordProvider? = null
	private var active: Attempt? = null
	private var sequence = 0L
	private val removals = mutableSetOf<Attempt>()
	private val failedRemovals = mutableMapOf<Pair<String, Int>, Long>()
	// Losing the binding does not prove the last activity disappeared. Keep only
	// recipient and sequence while the normal reconnect budget is still available.
	private val disconnectedCards = mutableMapOf<Pair<String, Int>, Long>()
	// A new connection, probe or update failure says nothing about an older card.
	private var phase = DiscordTransportStatus.NOT_TRIED
		set(value) {
			field = value
			refreshStatus()
		}
	private var latest: DiscordReading? = null
	private var suppressed: DiscordReading? = null
	private var resolving: Job? = null
	private var renewal: Job? = null
	private var pageDelay: Job? = null
	private var pagePending = false
	// The worker must still own this publication when it reaches the Binder queue head.
	@Volatile private var nonce: String? = null
	private var pendingCoverStart: Long? = null
	private var logoOnlyStart: Long? = null
	private var timer: Job? = null
	private var retries = 0
	private var backingOff = false
	private var stopped = false
	private var probing = false
	private var awaitingPage = false
	private var published = false
	private var lastFailure: DiscordFailureEntry? = null

	private fun refreshStatus() {
		status.value = when {
			failedRemovals.isNotEmpty() -> DiscordTransportStatus.CLEAR_FAILED
			removals.isNotEmpty() -> DiscordTransportStatus.CLEARING
			else -> phase
		}
	}

	fun refresh() {
		val providers = runCatching { discover() }.getOrElse {
			clear()
			provider = null
			apps.value = DiscordApps(emptyList(), null)
			phase = DiscordTransportStatus.DISCONNECTED
			record(DiscordFailureCode.DISCONNECTED)
			return
		}
		// Advertising the action alone is not consent to receive reading details.
		val preferred = preference() ?: "com.discord"
		val selected = providers.firstOrNull { it.packageName == preferred }
		apps.value = DiscordApps(providers, selected?.packageName)
		if (selected != provider) {
			clear()
			provider = selected
			phase = DiscordTransportStatus.NOT_TRIED
		}
		if (selected == null) {
			phase = if (providers.isEmpty()) {
				DiscordTransportStatus.NOT_INSTALLED
			} else {
				DiscordTransportStatus.SELECT_APP
			}
		}
	}

	fun update(read: DiscordReading, page: Boolean = false) {
		if (latest != null && latest !== read) clear()
		if (!allowed()) return clear()
		if (provider != null && provider?.packageName != (preference() ?: "com.discord")) refresh()
		if (stopped) return
		awaitingPage = false
		if (probing && active?.connected == true) {
			timer?.cancel()
			timer = null
			probing = false
		}
		suppressed = null
		if (latest == null) phase = DiscordTransportStatus.WAITING_READER
		latest = read
		if (page && pageDelay != null) pagePending = true
		else resolve()
	}

	fun stop(read: DiscordReading) {
		if (latest === read || suppressed === read) clear()
	}

	fun waiting(read: DiscordReading) {
		if (!allowed()) return clear()
		if (!probing) clear()
		awaitingPage = true
		latest = read
		phase = DiscordTransportStatus.WAITING_READER
	}

	fun settingsChanged() {
		if (!allowed()) clear()
		else if (latest == null && !probing) testConnection()
	}

	// Never replay a formatted card: privacy, the schedule and the page can change during a bind.
	private fun resolve() {
		val read = latest ?: return
		resolving?.cancel()
		resolving = scope.launch(start = CoroutineStart.UNDISPATCHED) {
			val presence = try {
				withTimeout(10_000) { read() }
			} catch (e: Exception) {
				if (e is CancellationException && e !is TimeoutCancellationException) throw e
				if (!isActive || latest !== read) return@launch
				clear()
				phase = DiscordTransportStatus.UPDATE_FAILED
				record(DiscordFailureCode.UPDATE_FAILED)
				return@launch
			}
			if (!isActive || latest !== read) return@launch
			if (!allowed()) return@launch clear()
			if (presence !is DiscordPresence) {
				clear()
				suppressed = read
				phase = when (presence) {
					DiscordSuppression.PRIVATE -> DiscordTransportStatus.PRIVATE
					DiscordSuppression.INCOGNITO -> DiscordTransportStatus.INCOGNITO
					DiscordSuppression.PEEK -> DiscordTransportStatus.PEEK
					DiscordSuppression.SOURCE -> DiscordTransportStatus.SOURCE
					DiscordSuppression.CATEGORY -> DiscordTransportStatus.CATEGORY
					DiscordSuppression.HOURS -> DiscordTransportStatus.HOURS
					DiscordSuppression.NSFW -> DiscordTransportStatus.NSFW
					else -> DiscordTransportStatus.HIDDEN
				}
				return@launch
			}
			// The same reader can become Private while open. A rejected generic card
			// must not leave the previous detailed activity without a removal request.
			if (presence.isGeneric) reportDisconnectedCards()
			if (presence.isGeneric && active?.sentDetails == true) {
				clear()
				latest = read
			}
			if (backingOff) return@launch
			if (provider != null && provider?.packageName != (preference() ?: "com.discord")) {
				refresh()
				return@launch
			}
			if (active?.connected == true) {
				publish(presence)
			} else if (active == null && timer == null) {
				refresh()
				if (provider == null) {
					recordMissingProvider()
					return@launch
				}
				latest = read
				connect()
			}
		}
	}

	fun testConnection() {
		refresh()
		if (provider == null) {
			recordMissingProvider()
			return
		}
		val current = active
		if (current != null) {
			if (current.connected) current.ping()
			return
		}
		val reading = latest
		val waiting = awaitingPage
		clear()
		latest = reading
		awaitingPage = waiting
		probing = true
		connect()
	}

	private fun recordMissingProvider() {
		when (phase) {
			DiscordTransportStatus.NOT_INSTALLED -> record(DiscordFailureCode.NOT_INSTALLED)
			DiscordTransportStatus.SELECT_APP -> record(DiscordFailureCode.SELECT_APP)
			else -> Unit
		}
	}

	private fun reportDisconnectedCards() {
		if (disconnectedCards.isEmpty()) return
		for ((recipient, order) in disconnectedCards) {
			failedRemovals[recipient] = maxOf(order, failedRemovals[recipient] ?: 0L)
		}
		disconnectedCards.clear()
		refreshStatus()
		record(DiscordFailureCode.CLEAR_FAILED)
	}

	fun clear() {
		reportDisconnectedCards()
		stopped = false
		awaitingPage = false
		probing = false
		retries = 0
		latest = null
		if (suppressed != null) {
			suppressed = null
			phase = DiscordTransportStatus.CLOSED
		}
		logoOnlyStart = null
		val attempt = active
		if (published && attempt != null) {
			cancelPending()
			active = null
			published = false
			removals.add(attempt)
			phase = DiscordTransportStatus.CLEARING
			attempt.removeActivity()
			return
		}
		when (phase) {
			DiscordTransportStatus.READY, DiscordTransportStatus.CONNECTING,
			DiscordTransportStatus.WAITING_READER, DiscordTransportStatus.PUBLISHING -> phase = DiscordTransportStatus.CLOSED
			else -> Unit
		}
		release()
	}

	private fun connect() {
		val target = provider ?: return
		if (latest != null && !allowed()) return clear()
		phase = DiscordTransportStatus.CONNECTING
		val attempt = Attempt(target)
		active = attempt
		timer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
			delay(5_000)
			if (active === attempt && !attempt.connected) {
				release()
				phase = DiscordTransportStatus.READY_TIMEOUT
				record(DiscordFailureCode.READY_TIMEOUT)
				retry()
			}
		}
		if (!runCatching { attempt.binding.bind() }.getOrDefault(false)) disconnected()
	}

	private inner class Attempt(target: DiscordProvider) : DiscordLink.Listener {
		val recipient = target.packageName to target.uid
		val order = ++sequence
		var sentDetails = false
			private set
		val binding = link(target, this)
		private val calls = worker()
		private var sending: Job? = null
		private var pinging: Job? = null
		private var pingDeadline: Job? = null
		private var clearNonce: String? = null
		@Volatile private var removalSent = false
		private var deadline: Job? = null
		private var opened = false
		private var ready = false
		val connected get() = opened && ready

		private fun dispatch(action: () -> Unit) {
			scope.launch { if (active === this@Attempt || clearNonce != null) action() }
		}

		fun ping() {
			if (pinging != null) return
			pingDeadline = scope.launch(start = CoroutineStart.UNDISPATCHED) {
				delay(5_000)
				if (active === this@Attempt) disconnected()
			}
			pinging = scope.launch(calls) {
				val call = coroutineContext[Job]
				val alive = runCatching { binding.ping() }.getOrDefault(false)
				scope.launch result@{
					if (active !== this@Attempt || pinging !== call) return@result
					pingDeadline?.cancel()
					pinging = null
					if (!alive) disconnected() else if (probing) holdReady()
				}
			}
		}

		// Keep wire order within a connection. Cancel queued frames; an in-flight call may
		// still return after its ACK, timeout, or replacement.
		fun send(card: DiscordPresence?, id: String) {
			val frame = DiscordIpcProtocol.setActivityPayload(card, pid, id)
			if (card != null && !card.isGeneric) sentDetails = true
			sending?.cancel()
			sending = scope.launch(calls) {
				try {
					if (card == null) {
						removalSent = true
					} else {
						if ((preference() ?: "com.discord") != recipient.first || !allowed()) {
							dispatch { if (nonce == id) clear() }
							return@launch
						}
						if (!isActive || nonce != id) return@launch
					}
					binding.send(frame)
				} catch (_: Exception) {
					dispatch {
						if (clearNonce == id) finishRemoval(false)
						else if (active === this@Attempt && nonce == id) disconnected()
					}
				}
			}
		}

		fun cancelCalls() {
			sending?.cancel()
			pinging?.cancel()
			pingDeadline?.cancel()
			pinging = null
		}

		fun close() {
			cancelCalls()
			runCatching { binding.unbind() }
			scope.launch(calls) { runCatching { binding.close() } }
		}

		// A successful send only means the service took the frame. Keep its callback alive
		// until the matching removal reply, even after the reader scope has gone away.
		fun removeActivity() {
			val id = UUID.randomUUID().toString()
			clearNonce = id
			deadline = scope.launch(start = CoroutineStart.UNDISPATCHED) {
				delay(10_000)
				finishRemoval(false)
			}
			send(null, id)
		}

		private fun finishRemoval(accepted: Boolean) {
			deadline?.cancel()
			clearNonce = null
			close()
			val pending = removals.remove(this)
			if (!accepted && (pending || removalSent)) record(DiscordFailureCode.CLEAR_FAILED)
			if (!pending) return
			if (accepted) {
				confirmReplacement()
				if (phase == DiscordTransportStatus.CLEARING) phase = DiscordTransportStatus.ENDED
			} else {
				failedRemovals[recipient] = maxOf(order, failedRemovals[recipient] ?: 0L)
			}
			refreshStatus()
		}

		// Only a matching ACK for the same recipient supersedes older removals.
		// Stop queued sends; already dispatched Binder calls can still report their outcome.
		fun confirmReplacement() {
			if ((disconnectedCards[recipient] ?: 0L) < order) disconnectedCards.remove(recipient)
			if ((failedRemovals[recipient] ?: 0L) < order) failedRemovals.remove(recipient)
			removals.removeAll { prior ->
				if (prior.recipient != recipient || prior.order >= order) return@removeAll false
				prior.cancelCalls()
				true
			}
		}

		override fun opened() = dispatch {
			if (clearNonce != null) return@dispatch
			opened = true
			if (ready) connected()
		}

		override fun frame(json: String) = dispatch {
			val event = runCatching { JSONObject(json) }.getOrNull() ?: return@dispatch
			if (clearNonce != null) {
				if (event.optString("nonce") == clearNonce && event.optString("cmd") == "SET_ACTIVITY") {
					finishRemoval(event.isNull("evt") && event.has("data") && event.isNull("data"))
				}
				return@dispatch
			}
			when (event.optString("evt")) {
				"READY" -> if (!ready) {
					ready = true
					if (opened) connected()
				}
				"ERROR" -> if (!ready) {
					rejected(DiscordIpcProtocol.notLoggedIn(event))
				} else if (nonce != null && (event.isNull("nonce") || matches(event))) {
					updateFailed(DiscordFailureCode.UPDATE_REJECTED, rebind = retries > 0)
				} else if (probing && nonce == null) {
					rejected(DiscordIpcProtocol.notLoggedIn(event))
				}
				else -> if (event.isNull("evt") && matches(event)) {
					if (event.optJSONObject("data") == null) updateFailed(DiscordFailureCode.UPDATE_FAILED)
					else acknowledged()
				}
			}
		}

		private fun matches(event: JSONObject) = nonce != null &&
			event.optString("cmd") == "SET_ACTIVITY" && event.optString("nonce") == nonce

		override fun closed(code: Int) = dispatch {
			if (clearNonce != null) finishRemoval(false)
			else if (!ready && code == 4006) rejected(true) else disconnected()
		}
	}

	private fun connected() {
		timer?.cancel()
		timer = null
		if (latest != null && !awaitingPage) {
			resolve()
		} else if (allowed()) {
			holdReady()
		} else {
			probing = false
			release()
			phase = DiscordTransportStatus.TEST_PASSED
		}
	}

	// Let a reader reuse the live READY connection. The probe itself never sends an activity.
	private fun holdReady() {
		timer?.cancel()
		phase = if (awaitingPage) DiscordTransportStatus.WAITING_READER else DiscordTransportStatus.READY
		timer = scope.launch {
			delay(60_000)
			probing = false
			release()
			phase = if (awaitingPage) DiscordTransportStatus.WAITING_READER else DiscordTransportStatus.TEST_PASSED
		}
	}

	private fun publish(presence: DiscordPresence) {
		probing = false
		timer?.cancel()
		renewal?.cancel()
		pageDelay?.cancel()
		pagePending = false
		try {
			phase = DiscordTransportStatus.PUBLISHING
			// DiscordRpc keeps the start time stable across page turns and renewals for one manga.
			if (presence.startedAtMillis != logoOnlyStart) logoOnlyStart = null
			val card = if (logoOnlyStart != null) presence.copy(largeImageUrl = null, largeText = null) else presence
			val id = UUID.randomUUID().toString()
			nonce = id
			pendingCoverStart = card.startedAtMillis.takeIf { card.largeImageUrl != null }
			published = true
			timer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
				delay(10_000)
				updateFailed(DiscordFailureCode.UPDATE_TIMEOUT)
			}
			pageDelay = scope.launch {
				delay(16_000)
				pageDelay = null
				if (pagePending) resolve()
			}
			renewal = scope.launch {
				delay(120_000)
				resolve()
			}
			checkNotNull(active).send(card, id)
		} catch (_: Exception) {
			disconnected()
		}
	}

	private fun acknowledged() {
		timer?.cancel()
		timer = null
		nonce = null
		pendingCoverStart = null
		retries = 0
		active?.confirmReplacement()
		phase = DiscordTransportStatus.CONNECTED
	}

	private fun cancelPending() {
		active?.cancelCalls()
		backingOff = false
		resolving?.cancel()
		renewal?.cancel()
		pageDelay?.cancel()
		pageDelay = null
		pagePending = false
		timer?.cancel()
		timer = null
		nonce = null
		pendingCoverStart = null
	}

	private fun release() {
		cancelPending()
		val attempt = active
		if (published && attempt != null) disconnectedCards[attempt.recipient] = attempt.order
		active = null
		published = false
		attempt?.close()
	}

	private fun rejected(notLoggedIn: Boolean) {
		release()
		reportDisconnectedCards()
		probing = false
		stopped = latest != null
		phase = if (notLoggedIn) DiscordTransportStatus.NOT_LOGGED_IN else DiscordTransportStatus.REJECTED
		record(if (notLoggedIn) DiscordFailureCode.NOT_LOGGED_IN else DiscordFailureCode.REJECTED)
	}

	private fun disconnected() {
		release()
		phase = DiscordTransportStatus.DISCONNECTED
		record(DiscordFailureCode.DISCONNECTED)
		retry()
	}

	private fun updateFailed(code: DiscordFailureCode, rebind: Boolean = true) {
		if (pendingCoverStart != null) {
			logoOnlyStart = pendingCoverStart
			cancelPending()
			resolve() // Recheck the reader and privacy gates before sending a fresh card.
			return
		}
		// Keep the binding available for clear, but never schedule another retry of the fallback.
		if (rebind && logoOnlyStart == null) release() else cancelPending()
		phase = when (code) {
			DiscordFailureCode.UPDATE_TIMEOUT -> DiscordTransportStatus.UPDATE_TIMEOUT
			DiscordFailureCode.UPDATE_REJECTED -> DiscordTransportStatus.UPDATE_REJECTED
			else -> DiscordTransportStatus.UPDATE_FAILED
		}
		record(code)
		if (logoOnlyStart == null) retry() else reportDisconnectedCards()
	}

	private fun retry() {
		if (latest == null && !probing) return
		if (retries >= 3 || (!probing && !allowed())) {
			reportDisconnectedCards()
			probing = false
			retries = 0
			if (latest != null) {
				stopped = true
				// Re-arm on a later reader event, without waking Discord on a timer.
				timer = scope.launch {
					delay(60_000)
					timer = null
					stopped = false
				}
			}
			return
		}
		val wait = DiscordReconnectBackoff.delayMillis(++retries)
		backingOff = true
		timer = scope.launch {
			delay(wait)
			timer = null
			backingOff = false
			if (latest != null && !awaitingPage) resolve() else if (probing) connect()
		}
	}

	private fun record(code: DiscordFailureCode) {
		val now = System.currentTimeMillis()
		val previous = lastFailure
		if (previous?.code == code && now - previous.timeMillis < 60_000L) return
		lastFailure = DiscordFailureEntry(now, code)
		runCatching { failure(code) }
	}
}

object DiscordIpcProtocol {
	fun notLoggedIn(event: JSONObject): Boolean {
		val data = event.optJSONObject("data") ?: return false
		val message = data.optString("message")
		return data.optInt("code") == 4006 || message.contains("not logged in", ignoreCase = true) ||
			message.contains("not signed in", ignoreCase = true)
	}

	fun setActivityPayload(presence: DiscordPresence?, pid: Int, nonce: String): String {
		val args = JSONObject().put("pid", pid)
		if (presence == null) {
			args.put("activity", JSONObject.NULL)
		} else {
			val activity = JSONObject()
				.put("name", DEFAULT_DISCORD_NAME)
				.put("type", presence.activity.type)
				.put("status_display_type", presence.memberDisplay.field)
				.put("details", presence.details)
			presence.state?.let { activity.put("state", it) }
			if (presence.startedAtMillis > 0L) {
				activity.put(
					"timestamps",
					JSONObject().put("start", presence.startedAtMillis),
				)
			}
			val assets = JSONObject().put("large_image", presence.largeImageUrl ?: DISCORD_LOGO)
			if (presence.largeImageUrl == null) {
				assets.put("large_text", "Miyorare")
			} else {
				presence.largeText?.let { assets.put("large_text", it) }
				assets.put("small_image", DISCORD_LOGO).put("small_text", "Miyorare")
			}
			activity.put("assets", assets)
			if (presence.buttons.isNotEmpty()) {
				val buttons = org.json.JSONArray()
				for (button in presence.buttons) {
					buttons.put(JSONObject().put("label", button.label).put("url", button.url))
				}
				activity.put("buttons", buttons)
			}
			args.put("activity", activity)
		}
		return JSONObject()
			.put("cmd", "SET_ACTIVITY")
			.put("args", args)
			.put("nonce", nonce)
			.toString()
	}
}
