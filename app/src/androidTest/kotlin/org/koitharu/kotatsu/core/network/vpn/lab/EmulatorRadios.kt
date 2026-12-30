package org.koitharu.kotatsu.core.network.vpn.lab

// Network IDs change on reconnect. Compare the radio settings, association and
// transports instead. Never include the network name in test output.
internal data class RadioState(
	val airplane: String,
	val wifiSetting: String,
	val mobileData: String,
	val wifiEnabled: Boolean?,
	val association: String?,
	val transports: Set<String>,
	val active: String?,
) {
	override fun toString() = "airplane=$airplane wifi_on=$wifiSetting mobile_data=$mobileData " +
		"wifiEnabled=$wifiEnabled associated=${association != null} transports=$transports active=$active"
}

internal class EmulatorRadios(
	private val snapshot: () -> RadioState,
	private val shell: (String) -> String,
	private val now: () -> Long,
	private val sleep: (Long) -> Unit,
	private val log: (String) -> Unit,
) {
	fun exercise(checkHeld: (String) -> Unit) {
		val initial = snapshot()
		log("Radio baseline: $initial")
		check(initial.airplane == "0" && initial.wifiSetting in setOf("0", "1") &&
			initial.wifiEnabled == (initial.wifiSetting == "1") &&
			initial.mobileData in setOf("0", "1", "null") && initial.active != "unknown" &&
			("wifi" !in initial.transports || initial.wifiEnabled == true)
		) { "Cannot safely exercise emulator radios: $initial" }
		var failure: Throwable? = null
		try {
			if ("wifi" in initial.transports) {
				shell("svc wifi disable")
				await("Wi-Fi to cellular", now() + 5000) {
					"wifi" !in it.transports && "cellular" in it.transports
				}
				checkHeld("Wi-Fi disabled")
			}
			shell("cmd connectivity airplane-mode enable")
			await("airplane on", now() + 5000) {
				it.airplane == "1" && "cellular" !in it.transports && "wifi" !in it.transports
			}
			checkHeld("airplane")
		} catch (error: Throwable) {
			failure = error
			throw error
		} finally {
			try {
				restore(initial)
			} catch (error: Throwable) {
				failure?.let { error.addSuppressed(it) }
				throw error
			}
		}
		checkHeld("network-restored")
	}

	private fun restore(initial: RadioState) {
		val deadline = now() + 20000
		val airplane = runCatching {
			shell("cmd connectivity airplane-mode disable")
			await("airplane off", now() + 5000) { it.airplane == initial.airplane }
		}
		// Still attempt Wi-Fi cleanup and readback if the airplane command failed.
		val wifi = runCatching {
			shell(if (initial.wifiEnabled == true) "svc wifi enable" else "svc wifi disable")
		}
		var scanned = false
		var previous: RadioState? = null
		await("emulator network restored; expected $initial", deadline) { state ->
			if (!scanned && state.wifiEnabled == true && "wifi" in initial.transports && "wifi" !in state.transports) {
				// Prompt network selection without adding or replacing a saved network.
				shell("cmd wifi start-scan")
				scanned = true
			}
			if (state != previous) log("Radio readback: $state associationMatches=${state.association == initial.association}")
			val stable = previous == initial && state == initial
			previous = state
			stable
		}
		airplane.getOrThrow()
		wifi.getOrThrow()
	}

	private fun await(label: String, deadline: Long, matches: (RadioState) -> Boolean) {
		while (true) {
			val state = snapshot()
			if (matches(state)) {
				log("$label observed: $state")
				return
			}
			check(now() < deadline) { "Missing Android VPN evidence: $label; actual $state" }
			sleep(100)
		}
	}
}
