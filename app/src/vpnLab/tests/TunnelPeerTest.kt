package org.koitharu.kotatsu.core.network.vpn.lab

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class TunnelPeerTest {
	private val seen = mutableListOf<String>()
	private val peer = TunnelPeer { seen.add(it) }

	@Test
	fun udpAndTcpQueriesMustMatchBothTypesExactly() {
		for (type in listOf(1, 28)) {
			val dns = DnsFixture.question(type)
			val udp = request(Probe.DNS, dns, tcp = false)
			assertEquals(Probe.DNS, Probe.packet(udp, udp.size))
			val reply = answer(udp)
			assertArrayEquals(DnsFixture.negativeAnswer(dns), reply.copyOfRange(28, reply.size))
			val tcp = request(Probe.DNS, byteArrayOf(0, 30) + dns)
			val stream = answer(tcp)
			assertArrayEquals(byteArrayOf(0, 30) + DnsFixture.negativeAnswer(dns), stream.copyOfRange(40, stream.size))
			assertEquals(32 + 42, ByteBuffer.wrap(stream).getInt(28))
		}
		assertEquals(listOf("UDP1", "TCP1", "UDP28", "TCP28"), seen)
	}

	@Test
	fun unrelatedOrTruncatedPacketsAreNotEvidence() {
		val question = DnsFixture.question(1)
		val dns = request(Probe.DNS, question, tcp = false)
		for (size in 0 until dns.size) assertNull(peer.reply(dns, size))
		dns[19] = 2
		assertNull(peer.reply(dns, dns.size))
		dns[19] = 53
		dns[41] = 65
		assertNull(peer.reply(dns, dns.size))
		val stream = request(Probe.DNS, byteArrayOf(0, 29) + question)
		assertNull(peer.reply(stream, stream.size))
		assertTrue(seen.isEmpty())
	}

	@Test
	fun tcpHandshakeDoesNotCountAsACompletedRedirect() {
		val target = request(Probe.TARGET, "GET /vpn-final HTTP/1.1\r\n\r\n".toByteArray())
		assertNull(peer.reply(target, target.size))
		val syn = request(Probe.REDIRECT, byteArrayOf()).apply { this[33] = 2 }
		val handshake = answer(syn)
		assertEquals(0x12, handshake[33].toInt())
		assertEquals(43, ByteBuffer.wrap(handshake).getInt(28))
		assertTrue(seen.isEmpty())
		val redirect = request(Probe.REDIRECT, "GET / HTTP/1.1\r\n\r\n".toByteArray())
		assertTrue(answer(redirect).decodeToString().contains("302 Found\r\nLocation: http://192.0.2.2:18610/vpn-final"))
		assertEquals(listOf("HTTP302"), seen)
		assertTrue(answer(target).decodeToString().contains("200 OK"))
		assertEquals(listOf("HTTP302", "FINAL_GET"), seen)
	}

	private fun request(probe: Probe, data: ByteArray, tcp: Boolean = true): ByteArray {
		val start = if (tcp) 52 else 28 // include TCP options in the request
		val packet = ByteBuffer.allocate(start + data.size)
		packet.put(0x45).put(0).putShort(packet.capacity().toShort())
		packet.put(9, if (tcp) 6 else 17)
		packet.position(12)
		packet.putInt(0xc0000201.toInt()).putInt(if (probe == Probe.DNS) 0xc0000235.toInt() else 0xc0000202.toInt())
		packet.putShort(12345).putShort(probe.port.toShort())
		if (tcp) {
			packet.putInt(42).putInt(1001).put(0x80.toByte()).put(0x18)
		} else packet.putShort((8 + data.size).toShort())
		packet.position(start)
		return packet.put(data).array()
	}

	private fun answer(request: ByteArray): ByteArray {
		val bytes = checkNotNull(peer.reply(request, request.size))
		val pseudoHeader = bytes.copyOfRange(12, 20) + byteArrayOf(0, bytes[9], 0, (bytes.size - 20).toByte())
		assertEquals(65535, sum(bytes.take(20)))
		assertEquals(65535, sum(pseudoHeader.toList() + bytes.drop(20)))
		return bytes
	}

	private fun sum(bytes: List<Byte>): Int = bytes.chunked(2).fold(0) { sum, word ->
		val next = sum + (word.first().toInt() and 255) * 256 + (word.getOrElse(1) { 0 }.toInt() and 255)
		next % 65536 + next / 65536
	}
}
