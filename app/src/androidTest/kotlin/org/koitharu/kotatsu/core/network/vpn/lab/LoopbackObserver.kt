package org.koitharu.kotatsu.core.network.vpn.lab

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** A direct-path witness in the emulator. Never accepts a non-loopback connection or forwards DNS. */
internal class LoopbackObserver : Closeable {
	private val v4 = InetAddress.getByName("127.0.0.1")
	private val v6 = InetAddress.getByName("::1")
	private val http = ServerSocket(0, 32, v4)
	private val http6 = ServerSocket(0, 4, v6)
	private val resolver = DatagramSocket(0, v4)
	private val tcpResolver = ServerSocket(0, 4, v4)
	private val workers = Executors.newCachedThreadPool()
	private val fault = AtomicReference<Throwable?>()
	private val protected = AtomicReference<String?>()
	private val hits = ConcurrentHashMap.newKeySet<String>()
	private val leaks = ConcurrentHashMap.newKeySet<String>()
	val accepted = AtomicInteger()

	init {
		serve(http)
		serve(http6)
		serve(tcpResolver)
		workers.execute {
			while (!resolver.isClosed) {
				try {
					val packet = DatagramPacket(ByteArray(128), 128)
					resolver.receive(packet)
					record("DNS" + packet.data[packet.length - 3])
					packet.data[2] = 0x81.toByte()
					packet.data[3] = 0x83.toByte()
					resolver.send(packet)
				} catch (e: Exception) {
					if (!resolver.isClosed) fault.set(e)
				}
			}
		}
	}

	fun watch(phase: String?) {
		protected.set(phase)
		hits.clear()
	}

	fun verify() {
		fault.get()?.let { throw AssertionError("Loopback observer failed", it) }
		check(leaks.isEmpty()) { "Direct traffic while armed: $leaks" }
	}

	fun observed(): Set<String> = hits.toSet()

	fun url(path: Probe) = if (path == Probe.IPV6) {
		"http://[::1]:${http6.localPort}/IPV6"
	} else {
		"http://127.0.0.1:${http.localPort}/${path.name}"
	}

	// Keep a real established socket alive across the transition into protected mode.
	fun preexisting() = Socket(v4, http.localPort).apply {
		soTimeout = 3000
		getOutputStream().write("OPEN\n".toByteArray())
		check(getInputStream().read() == 1)
	}

	fun dnsControl(type: Int) {
		val query = DnsFixture.question(type)
		DatagramSocket(0, v4).use { socket ->
			socket.soTimeout = 3000
			socket.send(DatagramPacket(query, query.size, v4, resolver.localPort))
			val answer = DatagramPacket(ByteArray(512), 512)
			socket.receive(answer)
			check(answer.data.copyOf(answer.length).contentEquals(DnsFixture.negativeAnswer(query)))
		}
		Socket(v4, tcpResolver.localPort).use { socket ->
			socket.soTimeout = 3000
			exchangeTcpDns(socket, type)
		}
	}

	private fun record(key: String) {
		protected.get()?.let { leaks.add("$it/$key") }
		hits.add(key)
	}

	private fun serve(server: ServerSocket) {
		workers.execute {
			while (!server.isClosed) {
				try {
					val socket = server.accept()
					accepted.incrementAndGet()
					protected.get()?.let { leaks.add("$it/connect") }
					workers.execute {
						try {
							socket.use { if (server === tcpResolver) answerTcpDns(it) else respond(it) }
						} catch (_: IOException) {
							// WebView may cancel speculative requests. A direct accept still counts.
						}
					}
				} catch (e: Exception) {
					if (!server.isClosed) fault.set(e)
				}
			}
		}
	}

	private fun answerTcpDns(socket: Socket) {
		socket.soTimeout = 3000
		val input = DataInputStream(socket.getInputStream())
		check(input.readUnsignedShort() == DnsFixture.LENGTH)
		val message = ByteArray(DnsFixture.LENGTH).also { input.readFully(it) }
		val type = message[message.size - 3].toInt()
		check(type in DnsFixture.types && message.contentEquals(DnsFixture.question(type)))
		record("TCP$type")
		socket.getOutputStream().write(byteArrayOf(0, message.size.toByte()) + DnsFixture.negativeAnswer(message))
	}

	private fun respond(socket: Socket) {
		socket.soTimeout = 5000
		val input = socket.getInputStream().bufferedReader()
		val line = input.readLine() ?: return
		val output = socket.getOutputStream()
		if (line == "OPEN") {
			output.write(1)
			if (input.read() >= 0) record("OLD_SOCKET")
			return
		}
		val path = line.substringAfter("GET /").substringBefore(' ')
		var range = false
		while (true) {
			val header = input.readLine() ?: return
			if (header.isEmpty()) break
			if (header.equals("Range: bytes=1-", true)) range = true
		}
		val probe = Probe.entries.find { it.name == path }
		record(probe?.name ?: "other")
		val body = when (probe) {
			Probe.COIL, Probe.IMAGE -> GIF
			Probe.WEB -> "<img src='/IMAGE'><iframe src='/REDIRECT'></iframe>".toByteArray()
			Probe.DOWNLOAD -> "bc".toByteArray()
			else -> "ok".toByteArray()
		}
		val status = when {
			probe == Probe.REDIRECT -> "302 Found\r\nLocation: /TARGET"
			probe == Probe.DOWNLOAD && range -> "206 Partial Content\r\nContent-Range: bytes 1-2/3"
			else -> "200 OK"
		}
		val mime = if (body === GIF) "image/gif" else "text/html"
		val headers = "HTTP/1.1 $status\r\nContent-Type: $mime\r\nConnection: close\r\n" +
			"Cache-Control: no-store\r\nContent-Length: ${body.size}\r\n\r\n"
		output.write(headers.toByteArray())
		output.write(body)
	}

	override fun close() {
		http.close()
		http6.close()
		resolver.close()
		tcpResolver.close()
		workers.shutdownNow()
	}

	companion object {
		private val GIF = java.util.Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAICRAEAOw==")
	}
}

internal fun exchangeTcpDns(socket: Socket, type: Int, sent: () -> Unit = {}) {
	val query = DnsFixture.question(type)
	socket.getOutputStream().write(byteArrayOf(0, query.size.toByte()) + query)
	sent()
	val input = DataInputStream(socket.getInputStream())
	check(input.readUnsignedShort() == query.size)
	val answer = ByteArray(query.size).also { input.readFully(it) }
	check(answer.contentEquals(DnsFixture.negativeAnswer(query)))
}
