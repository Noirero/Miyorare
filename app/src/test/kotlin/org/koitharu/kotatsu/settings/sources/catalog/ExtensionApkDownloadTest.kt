package org.koitharu.kotatsu.settings.sources.catalog

import okhttp3.Call
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files

class ExtensionApkDownloadTest {
	@Test fun successPublishesOnlyTheCompleteApkAndRemovesTheTemporaryFile() {
		val directory = Files.createTempDirectory("extension-apk").toFile()
		try {
			val destination = directory.resolve("extension_test.apk")
			downloadExtensionApk(call(response("complete APK".toResponseBody())), destination)
			assertEquals("complete APK", destination.readText())
			assertEquals(listOf(destination), directory.listFiles()!!.toList())
		} finally {
			directory.deleteRecursively()
		}
	}

	@Test fun interruptedBodyRemovesPartialFileWithoutPublishingAnApk() {
		val directory = Files.createTempDirectory("extension-apk").toFile()
		try {
			var sent = false
			var closed = false
			val input = object : Source {
				override fun read(sink: Buffer, byteCount: Long): Long {
					if (sent) throw IOException("Canceled")
					sent = true
					sink.writeUtf8("partial")
					return 7L
				}
				override fun timeout() = Timeout.NONE
				override fun close() { closed = true }
			}
			val stream = input.buffer()
			val body = object : okhttp3.ResponseBody() {
				override fun contentType(): okhttp3.MediaType? = null
				override fun contentLength() = -1L
				override fun source() = stream
			}
			val failure = runCatching { downloadExtensionApk(call(response(body)), directory.resolve("extension_test.apk")) }
			assertTrue(failure.exceptionOrNull() is IOException)
			assertEquals("Canceled", failure.exceptionOrNull()?.message)
			assertTrue(sent)
			assertTrue(closed)
			assertTrue(directory.listFiles()!!.isEmpty())
		} finally {
			directory.deleteRecursively()
		}
	}

	@Test fun failedHttpResponseDoesNotCreateApkOrTemporaryFile() {
		val directory = Files.createTempDirectory("extension-apk").toFile()
		try {
			val failure = runCatching {
				downloadExtensionApk(call(response("unavailable".toResponseBody(), code = 503)), directory.resolve("extension_test.apk"))
			}
			assertEquals("HTTP 503", failure.exceptionOrNull()?.message)
			assertTrue(directory.listFiles()!!.isEmpty())
		} finally {
			directory.deleteRecursively()
		}
	}

	private fun response(body: okhttp3.ResponseBody, code: Int = 200) = Response.Builder()
		.request(Request.Builder().url("https://extensions.invalid/test.apk").build())
		.protocol(Protocol.HTTP_1_1)
		.code(code)
		.message("Test")
		.body(body)
		.build()

	private fun call(response: Response): Call = Proxy.newProxyInstance(
		Call::class.java.classLoader, arrayOf(Call::class.java),
	) { _, method, _ ->
		when (method.name) {
			"execute" -> response
			else -> error("Unexpected network operation ${method.name}")
		}
	} as Call
}
