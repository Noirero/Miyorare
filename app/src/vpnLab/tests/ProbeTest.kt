package org.koitharu.kotatsu.core.network.vpn.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.network.vpn.VpnFailure
import org.koitharu.kotatsu.core.network.vpn.VpnStatus

class ProbeTest {
	@Test
	fun onlyExplicitOffAllowsAnUnboundRequest() {
		for (state in listOf(
			VpnStatus.AwaitingDecision, VpnStatus.Connecting, VpnStatus.Testing,
			VpnStatus.Reconnecting(1), VpnStatus.Failed(VpnFailure.PERMISSION_DENIED),
		)) {
			assertFalse(admit(state, false))
			assertFalse(admit(state, true))
		}
		assertFalse(admit(VpnStatus.Connected, false))
		assertTrue(admit(VpnStatus.Connected, true))
		assertTrue(admit(VpnStatus.Off, false))
	}

	@Test
	fun controlsDistinguishTopLevelImageAndBothLegsOfARedirect() {
		assertEquals(Probe.entries.size, Probe.entries.map { it.port }.distinct().size)
		for (probe in Probe.entries.filterNot { it == Probe.IPV6 || it == Probe.DNS }) {
			val bytes = syn(probe)
			assertEquals(probe, Probe.packet(bytes, bytes.size))
		}
	}

	@Test
	fun unrelatedTrafficFragmentsAndShortReadsDoNotCount() {
		val bytes = syn(Probe.IMAGE)
		for (length in 0 until bytes.size) assertNull(Probe.packet(bytes, length))
		bytes[6] = 1
		assertNull(Probe.packet(bytes, bytes.size))
		bytes[6] = 0
		bytes[33] = 16
		assertNull(Probe.packet(bytes, bytes.size))
		bytes[33] = 2
		bytes[19] = 3
		assertNull(Probe.packet(bytes, bytes.size))
	}

	@Test
	fun ipv6OnlyMatchesTheSyntheticDestination() {
		val bytes = syn(Probe.IPV6)
		assertEquals(Probe.IPV6, Probe.packet(bytes, bytes.size))
		bytes[39] = 3
		assertNull(Probe.packet(bytes, bytes.size))
	}

	@Test
	fun dnsIsOnlyCountedAtTheDummyResolver() {
		val bytes = syn(Probe.DNS)
		bytes[9] = 17
		assertNull(Probe.packet(bytes, bytes.size))
		byteArrayOf(-64, 0, 2, 53).copyInto(bytes, 16)
		assertNull(Probe.packet(bytes, 28))
		val query = bytes + byteArrayOf(6) + "miyo-1".toByteArray() +
			byteArrayOf(4) + "test".toByteArray() + byteArrayOf(0, 0, 1, 0, 1)
		query[33] = 1
		assertEquals(Probe.DNS, Probe.packet(query, query.size))
		for (length in 0 until query.size) assertNull(Probe.packet(query, length))
		query[41] = 65
		assertNull(Probe.packet(query, query.size))
		query[41] = 109
		query[23] = 54
		assertNull(Probe.packet(query, query.size))
	}

	private fun syn(probe: Probe): ByteArray {
		val ipv6 = probe == Probe.IPV6
		val offset = if (ipv6) 40 else 20
		return ByteArray(offset + 20).apply {
			if (ipv6) {
				this[0] = 0x60
				this[6] = 6
				byteArrayOf(32, 1, 13, -72).copyInto(this, 24)
				this[39] = 2
			} else {
				this[0] = 0x45
				this[9] = 6
				byteArrayOf(10, 0, 2, 2).copyInto(this, 16)
			}
			this[offset + 2] = (probe.port shr 8).toByte()
			this[offset + 3] = probe.port.toByte()
			this[offset + 13] = 2
		}
	}
}
