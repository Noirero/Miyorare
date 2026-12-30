package org.koitharu.kotatsu.core.network.vpn.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic cleanup paths. Only VpnRouteRuntimeTest changes real emulator radios. */
class EmulatorRadiosTest {
	private val cellular = RadioState("0", "0", "1", false, null, setOf("cellular"), "cellular")
	private val searching = cellular.copy(wifiEnabled = true, wifiSetting = "1")
	private val connected = searching.copy(association = "test-network", transports = setOf("cellular", "wifi"), active = "wifi")

	private inner class Guest(initial: RadioState, val reconnectAfter: Long = 0) {
		var state = initial
		var time = 0L
		val commands = mutableListOf<String>()
		val phases = mutableListOf<String>()
		val logs = mutableListOf<String>()
		val radios = EmulatorRadios(
			snapshot = {
				if ("cmd wifi start-scan" in commands && time >= reconnectAfter) state = connected
				state
			},
			shell = { command ->
				commands += command
				state = when (command) {
					"svc wifi disable" -> cellular
					"cmd connectivity airplane-mode enable" -> cellular.copy(airplane = "1", transports = emptySet(), active = null)
					"cmd connectivity airplane-mode disable" -> cellular
					"svc wifi enable" -> searching
					"cmd wifi start-scan" -> state
					else -> error(command)
				}
				""
			},
			now = { time }, sleep = { time += it }, log = { logs += it },
		)
	}

	@Test
	fun restoresConnectedDisconnectedAndDisabledWifiExactly() {
		for (initial in listOf(connected, searching, cellular)) {
			val guest = Guest(initial)
			guest.radios.exercise { guest.phases += it }
			assertEquals(initial, guest.state)
			assertEquals("network-restored", guest.phases.last())
			assertTrue(guest.logs.none { "test-network" in it })
		}
	}

	@Test
	fun failureAtEitherTransitionStillRestoresTheOriginalState() {
		for (phase in listOf("Wi-Fi disabled", "airplane")) {
			val guest = Guest(connected)
			val original = AssertionError(phase)
			val result = runCatching { guest.radios.exercise { if (it == phase) throw original } }
			assertSame(original, result.exceptionOrNull())
			assertEquals(connected, guest.state)
			assertTrue(guest.logs.last().contains("emulator network restored"))
		}
	}

	@Test
	fun waitsForSlowWifiEvenAfterCellularIsBack() {
		val guest = Guest(connected, 15000)
		guest.radios.exercise { guest.phases += it }
		assertTrue(guest.time in 15000L..20000L)
		assertEquals(connected, guest.state)
		assertEquals(1, guest.commands.count { it == "cmd wifi start-scan" })
	}

	@Test
	fun missingWifiFailsWithBothStatesAndOriginalFailure() {
		val guest = Guest(connected, Long.MAX_VALUE)
		val original = AssertionError("mid-test")
		val failure = checkNotNull(runCatching {
			guest.radios.exercise { if (it == "airplane") throw original }
		}.exceptionOrNull())
		assertTrue(failure.message.orEmpty().contains("active=wifi"))
		assertTrue(failure.message.orEmpty().contains("active=cellular"))
		assertEquals(20000L, guest.time)
		assertSame(original, failure.suppressed.single())
	}

	@Test
	fun unknownOrInconsistentBaselineFailsBeforeAnyWrite() {
		for (initial in listOf(connected.copy(airplane = "null"), connected.copy(wifiEnabled = false))) {
			val guest = Guest(initial)
			assertTrue(runCatching { guest.radios.exercise {} }.isFailure)
			assertTrue(guest.commands.isEmpty())
		}
	}
}
