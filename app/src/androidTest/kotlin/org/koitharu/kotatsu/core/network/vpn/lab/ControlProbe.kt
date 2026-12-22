package org.koitharu.kotatsu.core.network.vpn.lab

import okhttp3.OkHttpClient
import okhttp3.Request
import org.koitharu.kotatsu.core.network.vpn.RuntimeNetworkBinding
import org.koitharu.kotatsu.core.network.vpn.VpnNetwork
import org.koitharu.kotatsu.core.network.vpn.VpnStatus
import java.io.Closeable
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Cross the actual pack's loader. A second host client would also see the host Gradle transform. */
internal fun packRequest(binding: RuntimeNetworkBinding): (String) -> Unit {
	check(binding.controlled)
	val port = binding.javaClass.getDeclaredField("port").apply { isAccessible = true }.get(binding)!!
	val client = port.javaClass.getMethod("getClient").invoke(port)!!
	val loader = client.javaClass.classLoader!!
	check(client.javaClass !== OkHttpClient::class.java)
	val builder = loader.loadClass("okhttp3.Request\$Builder")
	val build = builder.getMethod("build")
	val url = builder.getMethod("url", String::class.java)
	val newCall = client.javaClass.getMethod("newCall", loader.loadClass("okhttp3.Request"))
	val execute = loader.loadClass("okhttp3.Call").getMethod("execute")
	return { address ->
		val request = build.invoke(url.invoke(builder.getConstructor().newInstance(), address))
		try {
			val call = newCall.invoke(client, request)
			(execute.invoke(call) as Closeable).close()
		} catch (failure: InvocationTargetException) {
			throw failure.targetException
		}
	}
}

/** Require a real initial GET, then FIN/reset, failed call and no second connection. */
internal fun verifyOldConnectionClosed(name: String, request: (String) -> Unit) {
	val policy = VpnNetwork.policy
	val local = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
	ServerSocket(0, 4, local).use { server ->
		server.soTimeout = 8000
		val address = "http://127.0.0.1:${server.localPort}/before"
		val task = FutureTask { runCatching { request(address) }.exceptionOrNull() }
		Thread(task).apply { isDaemon = true }.start()
		try {
			server.accept().use { socket ->
				socket.soTimeout = 5000
				val input = socket.getInputStream().bufferedReader()
				check(input.readLine().startsWith("GET /before "))
				while (!input.readLine().isNullOrEmpty()) Unit
				val session = policy.begin(UUID.randomUUID(), requestPermission = true)
				check(policy.status.value == VpnStatus.WaitingPermission)
				val end = try { input.read() } catch (_: SocketException) { -1 }
				check(end == -1) { "$name sent data after hold" }
				runCatching {
					socket.getOutputStream().write("HTTP/1.1 302 Found\r\nLocation: /after\r\nContent-Length: 0\r\n\r\n".toByteArray())
				}
				check(task.get(5, TimeUnit.SECONDS) is IOException) { "$name accepted a late result" }
				policy.permission(session, false)
				check(runCatching { request(address) }.exceptionOrNull() is IOException)
				server.soTimeout = 300
				check(runCatching { server.accept().close() }.exceptionOrNull() is SocketTimeoutException)
				evidence("$name initial GET, peer close, no follow-up connection during hold or after denial")
			}
		} finally {
			task.cancel(true)
			policy.turnOff()
		}
	}
}

internal fun OkHttpClient.loopbackRequest(address: String) {
	newCall(Request.Builder().url(address).build()).execute().use { it.body.string() }
}
