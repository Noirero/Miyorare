package org.koitharu.kotatsu.core.network.vpn.lab

import java.nio.ByteBuffer

/**
 * Local peer for three synthetic ports inside the test TUN. No network I/O or forwarding.
 * Only the fixture's small, single-segment requests get answers. A missing or unrecognised
 * exchange must fail the caller's positive evidence check.
 */
internal class TunnelPeer(private val record: (String) -> Unit) {
	private var redirected = false

	fun reply(packet: ByteArray, size: Int): ByteArray? {
		if (size < 28 || size > packet.size || packet[0] != 0x45.toByte()) return null
		val request = ByteBuffer.wrap(packet, 0, size)
		if (request.getInt(12) != CLIENT || request.getShort(6).toInt() and 0x3fff != 0) return null
		val port = request.getShort(22).toInt() and 0xffff
		val dns = port == Probe.DNS.port && request.getInt(16) == RESOLVER
		val web = (port == Probe.REDIRECT.port || port == Probe.TARGET.port) && request.getInt(16) == WEB
		if (!dns && !web) return null

		if (dns && packet[9].toInt() == 17) {
			val answer = dnsAnswer(packet, 28, size, "UDP") ?: return null
			return response(request, tcp = false, answer)
		}
		if (size < 40 || packet[9].toInt() != 6) return null
		val flags = packet[33].toInt()
		if (flags and 0x05 != 0) return null // FIN or RST
		if (flags and 2 != 0) return response(request, tcp = true, byteArrayOf(), syn = true)
		val start = 20 + ((packet[32].toInt() and 0xf0) ushr 2)
		if (flags and 16 == 0 || start < 40 || start >= size) return null

		val answer = if (dns) {
			if (size < start + 2 || request.getShort(start).toInt() != size - start - 2) return null
			val message = dnsAnswer(packet, start + 2, size, "TCP") ?: return null
			byteArrayOf(0, message.size.toByte()) + message
		} else {
			val line = String(packet, start, minOf(64, size - start), Charsets.US_ASCII).substringBefore("\r\n")
			val status = when {
				port == Probe.REDIRECT.port && line == "GET / HTTP/1.1" -> {
					redirected = true
					record("HTTP302")
					"302 Found\r\nLocation: http://192.0.2.2:${Probe.TARGET.port}/vpn-final"
				}
				redirected && port == Probe.TARGET.port && line == "GET /vpn-final HTTP/1.1" -> {
					record("FINAL_GET")
					"200 OK"
				}
				else -> return null
			}
			"HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n".toByteArray()
		}
		return response(request, tcp = true, answer, payloadSize = size - start, finish = web)
	}

	private fun dnsAnswer(packet: ByteArray, start: Int, end: Int, transport: String): ByteArray? {
		// Compare the entire question independently of the existing packet classifier.
		if (end - start >= 35 && transport == "UDP") {
			// Android generates its own transaction ID, may vary case and append EDNS.
			// Answer only our single exact synthetic name and never reflect extra records.
			val q = packet.copyOfRange(start, start + 35)
			val name = String(q, 12, 19, Charsets.US_ASCII)
			val type = q[32].toInt() and 255
			if (!name.equals("\u000cmiyo-android\u0004test\u0000", ignoreCase = true) ||
				q[2].toInt() and 0xf8 != 0 || q[4].toInt() != 0 || q[5].toInt() != 1 ||
				q[31].toInt() != 0 || type !in DnsFixture.types || q[33].toInt() != 0 || q[34].toInt() != 1
			) return null
			q[2] = 0x81.toByte()
			q[3] = 0x80.toByte()
			q.fill(0, 6, 12)
			q[7] = 1
			val address = if (type == 1) byteArrayOf(-64, 0, 2, 2) else
				byteArrayOf(32, 1, 13, -72, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2)
			record("SYSTEM$type")
			return q + byteArrayOf(-64, 12, 0, type.toByte(), 0, 1, 0, 0, 0, 0, 0, address.size.toByte()) + address
		}
		if (end - start != DnsFixture.LENGTH) return null
		val message = packet.copyOfRange(start, end)
		val type = message[message.size - 3].toInt()
		if (type !in DnsFixture.types || !message.contentEquals(DnsFixture.question(type))) return null
		record("$transport$type")
		return DnsFixture.negativeAnswer(message)
	}

	private fun response(
		request: ByteBuffer,
		tcp: Boolean,
		payload: ByteArray,
		syn: Boolean = false,
		payloadSize: Int = 0,
		finish: Boolean = false,
	): ByteArray {
		val length = (if (tcp) 20 else 8) + payload.size
		val bytes = ByteArray(20 + length)
		val reply = ByteBuffer.wrap(bytes)
		reply.put(0x45).put(0).putShort(bytes.size.toShort()).putInt(0)
		reply.put(64).put(request[9]).putShort(0).putInt(request.getInt(16)).putInt(CLIENT)
		reply.putShort(request.getShort(22)).putShort(request.getShort(20))
		if (tcp) {
			reply.putInt(if (syn) 1000 else request.getInt(28))
			reply.putInt(request.getInt(24) + if (syn) 1 else payloadSize)
			reply.put(0x50).put(when {
				syn -> 0x12 // SYN + ACK
				finish -> 0x19 // PSH + ACK + FIN
				else -> 0x18 // PSH + ACK, keep the DNS socket open for the loss test
			}.toByte())
			reply.putShort(8192).putInt(0)
		} else {
			reply.putShort(length.toShort()).putShort(0)
		}
		reply.put(payload)
		reply.putShort(10, checksum(bytes, 0, 20))
		// IPv4 pseudo-header (addresses, protocol, transport length) and transport segment.
		val sum = checksum(bytes, 12, bytes.size, length + bytes[9])
		reply.putShort(if (tcp) 36 else 26, if (!tcp && sum.toInt() == 0) -1 else sum)
		return bytes
	}

	private fun checksum(bytes: ByteArray, start: Int, end: Int, initial: Int = 0): Short {
		var sum = initial
		for (i in start until end step 2) {
			sum += (bytes[i].toInt() and 255) shl 8
			if (i + 1 < end) sum += bytes[i + 1].toInt() and 255
		}
		while (sum > 65535) sum = (sum and 65535) + (sum ushr 16)
		return sum.inv().toShort()
	}

	private companion object {
		val CLIENT = 0xc0000201.toInt() // 192.0.2.1
		val WEB = 0xc0000202.toInt()
		val RESOLVER = 0xc0000235.toInt()
	}
}

internal object DnsFixture {
	val types = listOf(1, 28)
	const val LENGTH = 30

	// miyo-ci.test. A or AAAA, no user data and no system resolver.
	fun question(type: Int) = byteArrayOf(
		42, type.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 7,
	) + "miyo-ci".toByteArray() + byteArrayOf(4) + "test".toByteArray() +
		byteArrayOf(0, 0, type.toByte(), 0, 1)

	fun negativeAnswer(query: ByteArray) = query.copyOf().apply {
		this[2] = 0x81.toByte()
		this[3] = 0x83.toByte()
	}
}
