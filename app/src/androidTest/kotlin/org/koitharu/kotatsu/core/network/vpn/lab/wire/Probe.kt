package org.koitharu.kotatsu.core.network.vpn.lab

import org.koitharu.kotatsu.core.network.vpn.VpnStatus

// One port per path. A SYN in the TUN and a hit on the host are independent observations.
// The dummy tunnel NEVER forwards packets. A host hit while armed is therefore a bypass.
// Absence of a hit alone is inconclusive, even if a connection timed out.
internal enum class Probe(val port: Int) {
	MANGA(18601),
	INDEPENDENT(18602),
	COIL(18603),
	DOWNLOAD(18604),
	TRACKER(18605),
	UPDATE(18606),
	WEB(18607),
	IMAGE(18608),
	REDIRECT(18609),
	TARGET(18610),
	IPV6(18611),
	DNS(53),
	IPV4(18612),
	PACK(18613);

	fun url(phase: String) = "http://10.0.2.2:$port/$phase"

	companion object {
		private val host = byteArrayOf(10, 0, 2, 2)
		private val resolver = byteArrayOf(192.toByte(), 0, 2, 53)
		private val probeLabel = "miyo-".toByteArray()
		private val zone = byteArrayOf(4, 116, 101, 115, 116, 0) // .test.
		private val v6 = byteArrayOf(32, 1, 13, -72, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2)

		// Only classify the known synthetic destinations. No payload, user IPs or hostnames retained.
		fun packet(bytes: ByteArray, size: Int, destination: ByteArray = host): Probe? {
			require(destination.size == 4)
			if (size !in 20..bytes.size) return null
			fun at(i: Int) = bytes[i].toInt() and 255
			fun word(i: Int) = at(i) * 256 + at(i + 1)
			fun matches(offset: Int, address: ByteArray) =
				address.indices.all { bytes[offset + it] == address[it] }
			val offset: Int
			val protocol: Int
			val ipv6 = at(0) shr 4 == 6
			if (ipv6) {
				if (size < 40 || !matches(24, v6)) return null
				offset = 40
				protocol = at(6)
			} else {
				if (at(0) shr 4 != 4 || word(6) and 0x1fff != 0) return null
				offset = (at(0) and 15) * 4
				protocol = at(9)
			}
			if (offset < 20 || offset + 8 > size) return null
			val port = word(offset + 2)
			if (protocol != 6 && protocol != 17) return null
			if (!ipv6 && port == DNS.port && matches(16, resolver)) {
				// Only synthetic UDP questions. Unrelated resolver traffic is not evidence.
				val question = offset + 8 + 12
				if (protocol != 17 || question >= size || word(question - 8) != 1 ||
					at(question - 10) and 128 != 0
				) return null
				val length = at(question)
				val suffix = question + 1 + length
				if (length !in 6..63 || suffix + zone.size + 4 > size) return null
				if (!matches(question + 1, probeLabel) || !matches(suffix, zone)) return null
				return DNS
			}
			if (protocol != 6 || size < offset + 20 || at(offset + 13) and 2 == 0) return null
			if (ipv6) return IPV6.takeIf { port == it.port }
			if (!matches(16, destination)) return null
			return entries.find { it != IPV6 && it != DNS && it.port == port }
		}
	}
}

// A guard for experiments only. The service is a sink, never a verified internet connection.
// An armed restart has no live route and must not become an implicit opt-out.
internal fun admit(status: VpnStatus, liveBinding: Boolean): Boolean = when (status) {
	VpnStatus.Off -> true
	VpnStatus.Connected -> liveBinding
	else -> false
}
