package org.koitharu.kotatsu.scrobbling.discord

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class DiscordTransportStatus {
	NOT_INSTALLED,
	READY,
	CONNECTED,
	NOT_LOGGED_IN,
	REJECTED,
	DISCONNECTED,
}

interface DiscordPresenceTransport {
	suspend fun update(presence: DiscordPresence)
	suspend fun clear()
	fun status(): DiscordTransportStatus
}

/**
 * Direct local transport to the Discord app installed on this device.
 *
 * Miyorare opens the Discord client's local RPC socket (`discord-ipc-0..9`
 * in the abstract socket namespace), handshakes with Miyorare's own public
 * application id, and sends SET_ACTIVITY frames. The signed-in Discord app
 * attributes the presence to its own account, so no account credential, no
 * sign-in inside Miyorare, and no bundled SDK component are involved, which
 * also keeps the app size unchanged.
 *
 * This local interface is provided by the Discord app and can change or stop
 * working when Discord updates; every failure is surfaced honestly through
 * [status] and the coarse failure history instead of being hidden.
 */
@Singleton
class InstalledDiscordTransport @Inject constructor(
	@ApplicationContext private val context: Context,
	private val settings: AppSettings,
) : DiscordPresenceTransport {

	private val mutex = Mutex()
	private var socket: LocalSocket? = null
	private var lastStatus: DiscordTransportStatus? = null
	private var lastFailureRecordedAt = 0L

	override fun status(): DiscordTransportStatus {
		if (!isDiscordInstalled()) return DiscordTransportStatus.NOT_INSTALLED
		return lastStatus ?: DiscordTransportStatus.READY
	}

	override suspend fun update(presence: DiscordPresence) {
		send(presence, isClear = false)
	}

	override suspend fun clear() {
		// Nothing was published through a live connection: nothing to clear,
		// and opening Discord just to clear would be surprising.
		if (socket == null) return
		send(null, isClear = true)
	}

	private suspend fun send(presence: DiscordPresence?, isClear: Boolean) {
		if (!isDiscordInstalled()) {
			lastStatus = DiscordTransportStatus.NOT_INSTALLED
			recordFailure(DiscordFailureCode.NOT_INSTALLED)
			return
		}
		mutex.withLock {
			var lastError: Exception? = null
			for (attempt in 0..MAX_ATTEMPTS) {
				if (attempt > 0) delay(DiscordReconnectBackoff.delayMillis(attempt))
				try {
					withContext(Dispatchers.IO) { sendLocked(presence) }
					lastStatus = DiscordTransportStatus.CONNECTED
					return
				} catch (e: DiscordRpcRejectedException) {
					closeLocked()
					lastStatus = if (e.notLoggedIn) {
						DiscordTransportStatus.NOT_LOGGED_IN
					} else {
						DiscordTransportStatus.REJECTED
					}
					recordFailure(
						if (e.notLoggedIn) {
							DiscordFailureCode.NOT_LOGGED_IN
						} else {
							DiscordFailureCode.REJECTED
						},
					)
					return
				} catch (e: Exception) {
					lastError = e
					closeLocked()
				}
			}
			lastStatus = DiscordTransportStatus.DISCONNECTED
			recordFailure(
				if (isClear) DiscordFailureCode.CLEAR_FAILED else DiscordFailureCode.UPDATE_FAILED,
			)
			if (lastError != null) {
				// Coarse state only; reading data and socket payloads are
				// never logged.
			}
		}
	}

	private fun sendLocked(presence: DiscordPresence?) {
		val active = socket ?: connectLocked().also { socket = it }
		val payload = DiscordIpcProtocol.setActivityPayload(
			presence = presence,
			pid = Process.myPid(),
			nonce = UUID.randomUUID().toString(),
		)
		writeFrame(active, DiscordIpcProtocol.OP_FRAME, payload)
		val response = readFrame(active)
		DiscordIpcProtocol.checkResponse(response)
	}

	private fun connectLocked(): LocalSocket {
		val applicationId = context.getString(R.string.discord_app_id)
		var lastError: Exception? = null
		for (index in 0..9) {
			val candidate = LocalSocket()
			try {
				candidate.connect(
					LocalSocketAddress(
						"discord-ipc-$index",
						LocalSocketAddress.Namespace.ABSTRACT,
					),
				)
				candidate.soTimeout = SOCKET_TIMEOUT_MILLIS
				writeFrame(
					candidate,
					DiscordIpcProtocol.OP_HANDSHAKE,
					DiscordIpcProtocol.handshakePayload(applicationId),
				)
				DiscordIpcProtocol.checkReady(readFrame(candidate))
				return candidate
			} catch (e: DiscordRpcRejectedException) {
				runCatching { candidate.close() }
				throw e
			} catch (e: Exception) {
				lastError = e
				runCatching { candidate.close() }
			}
		}
		throw IOException("Discord local RPC socket unavailable", lastError)
	}

	private fun writeFrame(socket: LocalSocket, opcode: Int, payload: String) {
		socket.outputStream.write(DiscordIpcProtocol.frame(opcode, payload))
		socket.outputStream.flush()
	}

	private fun readFrame(socket: LocalSocket): String {
		val input = DataInputStream(socket.inputStream)
		val header = ByteArray(8)
		input.readFully(header)
		val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
		buffer.int // opcode
		val length = buffer.int
		if (length < 0 || length > MAX_FRAME_BYTES) {
			throw IOException("Invalid Discord RPC frame length")
		}
		val body = ByteArray(length)
		input.readFully(body)
		return body.toString(Charsets.UTF_8)
	}

	private fun closeLocked() {
		runCatching { socket?.close() }
		socket = null
	}

	private fun isDiscordInstalled(): Boolean = DISCORD_PACKAGES.any { pkg ->
		runCatching {
			@Suppress("DEPRECATION")
			context.packageManager.getPackageInfo(pkg, 0)
		}.isSuccess
	}

	private fun recordFailure(code: DiscordFailureCode) {
		val now = System.currentTimeMillis()
		if (now - lastFailureRecordedAt < FAILURE_RECORD_THROTTLE_MILLIS) return
		lastFailureRecordedAt = now
		runCatching { settings.recordDiscordFailure(code) }
	}

	private companion object {
		const val MAX_ATTEMPTS = 2
		const val SOCKET_TIMEOUT_MILLIS = 5_000
		const val MAX_FRAME_BYTES = 1_048_576
		const val FAILURE_RECORD_THROTTLE_MILLIS = 60_000L
		val DISCORD_PACKAGES = listOf("com.discord")
	}
}

class DiscordRpcRejectedException(
	val notLoggedIn: Boolean,
	message: String,
) : IOException(message)

/**
 * Wire format of the local RPC interface: a little-endian opcode and length
 * followed by a UTF-8 JSON payload. Pure functions so tests can pin the
 * framing and payloads without a device.
 */
object DiscordIpcProtocol {

	const val OP_HANDSHAKE = 0
	const val OP_FRAME = 1

	fun frame(opcode: Int, payload: String): ByteArray {
		val body = payload.toByteArray(Charsets.UTF_8)
		return ByteBuffer.allocate(8 + body.size)
			.order(ByteOrder.LITTLE_ENDIAN)
			.putInt(opcode)
			.putInt(body.size)
			.put(body)
			.array()
	}

	fun handshakePayload(applicationId: String): String = JSONObject()
		.put("v", 1)
		.put("client_id", applicationId)
		.toString()

	fun setActivityPayload(presence: DiscordPresence?, pid: Int, nonce: String): String {
		val args = JSONObject().put("pid", pid)
		if (presence == null) {
			args.put("activity", JSONObject.NULL)
		} else {
			val activity = JSONObject()
				.put("name", "Miyorare")
				.put("type", 0)
				.put("details", presence.details)
			presence.state?.let { activity.put("state", it) }
			if (presence.startedAtMillis > 0L) {
				activity.put(
					"timestamps",
					JSONObject().put("start", presence.startedAtMillis),
				)
			}
			val assets = JSONObject()
			presence.largeImageUrl?.let { assets.put("large_image", it) }
			presence.largeText?.let { assets.put("large_text", it) }
			if (assets.length() > 0) activity.put("assets", assets)
			if (presence.buttonLabel != null && presence.buttonUrl != null) {
				activity.put(
					"buttons",
					org.json.JSONArray().put(
						JSONObject()
							.put("label", presence.buttonLabel)
							.put("url", presence.buttonUrl),
					),
				)
			}
			args.put("activity", activity)
		}
		return JSONObject()
			.put("cmd", "SET_ACTIVITY")
			.put("args", args)
			.put("nonce", nonce)
			.toString()
	}

	/** Throws when the handshake answer is not a READY dispatch. */
	fun checkReady(payload: String) {
		val json = JSONObject(payload)
		if (json.optString("evt") == "READY") return
		throw rejected(json)
	}

	/** Throws when a command answer carries an ERROR event. */
	fun checkResponse(payload: String) {
		val json = JSONObject(payload)
		if (json.optString("evt") == "ERROR") throw rejected(json)
	}

	private fun rejected(json: JSONObject): DiscordRpcRejectedException {
		val data = json.optJSONObject("data")
		val code = data?.optInt("code", -1) ?: -1
		val message = data?.optString("message").orEmpty()
		// 4006 is the local RPC "not authenticated" error: the installed
		// app is present but has no signed-in account to attribute to.
		return DiscordRpcRejectedException(
			notLoggedIn = code == 4006,
			message = "Discord RPC rejected ($code): $message",
		)
	}
}
