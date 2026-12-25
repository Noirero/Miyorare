package org.koitharu.kotatsu.scrobbling.discord

import android.content.Context
import android.os.Process
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.koitharu.kotatsu.core.prefs.AppSettings
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class DiscordTransportStatus {
	NOT_INSTALLED, SELECT_APP, NOT_TRIED, CONNECTING, TEST_PASSED, CONNECTED,
	NOT_LOGGED_IN, REJECTED, DISCONNECTED, UPDATE_FAILED, CLOSED,
}

interface DiscordPresenceTransport {
	suspend fun update(presence: DiscordPresence)
	suspend fun clear()
}

internal data class DiscordProvider(val packageName: String, val serviceName: String, val uid: Int)

internal data class DiscordApps(val packages: List<String>, val selected: String?)

internal interface DiscordLink {
	fun bind(): Boolean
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
	settings: AppSettings,
) : DiscordPresenceTransport {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
	private val prefs = context.getSharedPreferences("discord_provider", Context.MODE_PRIVATE)
	private val session = DiscordSession(
		scope = scope,
		discover = context::discordProviders,
		preference = { prefs.getString("package", null) },
		allowed = { settings.isDiscordRpcEnabled && !settings.isDiscordPaused() },
		failure = settings::recordDiscordFailure,
		pid = Process.myPid(),
		link = { provider, listener -> DiscordBinding(context, scope, provider, listener) },
	)
	val status: StateFlow<DiscordTransportStatus> = session.status
	internal val apps: StateFlow<DiscordApps> = session.apps

	init {
		scope.launch {
			settings.observe(AppSettings.KEY_DISCORD_RPC, AppSettings.KEY_DISCORD_PAUSED_UNTIL)
				.drop(1) // AppSettings emits an initial snapshot before preference changes.
				.collect { session.settingsChanged() }
		}
	}

	fun refresh() {
		scope.launch { session.refresh() }
	}

	fun select(packageName: String) {
		scope.launch {
			if (packageName !in apps.value.packages) return@launch
			session.clear()
			prefs.edit().putString("package", packageName).apply()
			session.refresh()
		}
	}

	fun testConnection() {
		scope.launch { session.testConnection() }
	}

	override suspend fun update(presence: DiscordPresence) {
		scope.launch { session.update(presence) }
	}

	override suspend fun clear() {
		scope.launch { session.clear() }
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
	private val link: (DiscordProvider, DiscordLink.Listener) -> DiscordLink,
) {
	val status = MutableStateFlow(DiscordTransportStatus.NOT_TRIED)
	val apps = MutableStateFlow(DiscordApps(emptyList(), null))
	private var provider: DiscordProvider? = null
	private var active: Attempt? = null
	private var latest: DiscordPresence? = null
	private var timer: Job? = null
	private var retries = 0
	private var stopped = false
	private var published = false
	private var lastFailure: DiscordFailureEntry? = null

	fun refresh() {
		val providers = runCatching { discover() }.getOrElse {
			clear()
			provider = null
			apps.value = DiscordApps(emptyList(), null)
			status.value = DiscordTransportStatus.DISCONNECTED
			record(DiscordFailureCode.DISCONNECTED)
			return
		}
		// Advertising the action alone is not consent to receive reading details.
		val preferred = preference() ?: "com.discord"
		val selected = providers.firstOrNull { it.packageName == preferred }
		apps.value = DiscordApps(providers.map { it.packageName }, selected?.packageName)
		if (selected != provider) {
			clear()
			provider = selected
			status.value = DiscordTransportStatus.NOT_TRIED
		}
		if (selected == null) {
			status.value = if (providers.isEmpty()) {
				DiscordTransportStatus.NOT_INSTALLED
			} else {
				DiscordTransportStatus.SELECT_APP
			}
		}
	}

	fun update(presence: DiscordPresence) {
		if (!allowed()) return clear()
		if (stopped) return
		if (active == null && timer == null) refresh()
		if (provider == null) {
			if (status.value == DiscordTransportStatus.NOT_INSTALLED) record(DiscordFailureCode.NOT_INSTALLED)
			return
		}
		latest = presence
		if (active?.connected == true) publish()
		else if (active == null && timer == null) connect()
	}

	fun testConnection() {
		refresh()
		if (provider == null) {
			if (status.value == DiscordTransportStatus.NOT_INSTALLED) record(DiscordFailureCode.NOT_INSTALLED)
			return
		}
		val current = active
		if (current != null) {
			if (!current.connected) return
			if (runCatching { current.binding.ping() }.getOrDefault(false)) {
				status.value = DiscordTransportStatus.CONNECTED
				return
			}
		}
		clear()
		connect(testOnly = true)
	}

	fun settingsChanged() {
		if (!allowed()) clear()
	}

	fun clear() {
		stopped = false
		retries = 0
		latest = null
		if (published) {
			runCatching { send(null) }.onFailure { record(DiscordFailureCode.CLEAR_FAILED) }
		}
		if (active != null || timer != null) status.value = DiscordTransportStatus.CLOSED
		release()
	}

	private fun connect(testOnly: Boolean = false) {
		val target = provider ?: return
		if (latest != null && !allowed()) return clear()
		status.value = DiscordTransportStatus.CONNECTING
		val attempt = Attempt(target, testOnly)
		active = attempt
		timer = scope.launch {
			delay(5_000)
			if (active === attempt && !attempt.connected) disconnected()
		}
		if (!runCatching { attempt.binding.bind() }.getOrDefault(false)) disconnected()
	}

	private inner class Attempt(target: DiscordProvider, val testOnly: Boolean) : DiscordLink.Listener {
		val binding = link(target, this)
		private var opened = false
		private var ready = false
		val connected get() = opened && ready

		private fun dispatch(action: () -> Unit) {
			scope.launch { if (active === this@Attempt) action() }
		}

		override fun opened() = dispatch {
			opened = true
			if (ready) connected()
		}

		override fun frame(json: String) = dispatch {
			val event = runCatching { JSONObject(json) }.getOrNull() ?: return@dispatch
			when (event.optString("evt")) {
				"READY" -> if (!ready) {
					ready = true
					if (opened) connected()
				}
				"ERROR" -> if (!ready) {
					rejected(DiscordIpcProtocol.notLoggedIn(event))
				} else {
					status.value = DiscordTransportStatus.UPDATE_FAILED
					record(DiscordFailureCode.UPDATE_FAILED)
				}
			}
		}

		override fun closed(code: Int) = dispatch {
			if (!ready && code == 4006) rejected(true) else disconnected()
		}
	}

	private fun connected() {
		timer?.cancel()
		timer = null
		if (active?.testOnly == true) {
			release()
			status.value = DiscordTransportStatus.TEST_PASSED
			if (latest != null) connect()
		} else {
			publish()
		}
	}

	private fun publish() {
		if (!allowed()) return clear()
		try {
			send(checkNotNull(latest))
			published = true
			status.value = DiscordTransportStatus.CONNECTED
		} catch (_: Exception) {
			disconnected()
		}
	}

	private fun send(presence: DiscordPresence?) {
		checkNotNull(active).binding.send(
			DiscordIpcProtocol.setActivityPayload(presence, pid, UUID.randomUUID().toString()),
		)
	}

	private fun release() {
		timer?.cancel()
		timer = null
		val attempt = active
		active = null
		published = false
		runCatching { attempt?.binding?.close() }
	}

	private fun rejected(notLoggedIn: Boolean) {
		release()
		stopped = latest != null
		latest = null
		status.value = if (notLoggedIn) DiscordTransportStatus.NOT_LOGGED_IN else DiscordTransportStatus.REJECTED
		record(if (notLoggedIn) DiscordFailureCode.NOT_LOGGED_IN else DiscordFailureCode.REJECTED)
	}

	private fun disconnected() {
		release()
		status.value = DiscordTransportStatus.DISCONNECTED
		record(DiscordFailureCode.DISCONNECTED)
		if (latest == null) return
		if (retries >= 3 || !allowed()) {
			stopped = true
			latest = null
			return
		}
		val wait = DiscordReconnectBackoff.delayMillis(++retries)
		timer = scope.launch {
			delay(wait)
			timer = null
			refresh()
			if (latest != null) connect()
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
				.put("name", presence.activityName)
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
