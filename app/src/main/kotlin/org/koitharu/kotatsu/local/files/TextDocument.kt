package org.koitharu.kotatsu.local.files

import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE

internal const val TEXT_LIMIT = 64 * 1024
internal class TextTooLarge : IOException()
internal class UnsupportedText : IOException()
internal class ExchangeUnavailable : IOException()

internal object TextExchange {
	private val available by lazy {
		try {
			System.loadLibrary("miyorare_text")
			true
		} catch (_: UnsatisfiedLinkError) {
			false
		}
	}
	private external fun swap(first: ByteArray, second: ByteArray): Boolean

	fun exchange(first: File, second: File) {
		if (!available || !swap((first.path + '\u0000').toByteArray(), (second.path + '\u0000').toByteArray())) {
			throw ExchangeUnavailable()
		}
	}
}

internal class TextDocument(
	val item: DiskItem,
	val text: String,
	val charset: Charset,
	val writable: Boolean,
	val journalUnavailable: Boolean,
	private val original: ByteArray,
	private val prefix: Int,
	private val access: FileAccess,
) {
	fun verifyReopen(next: TextDocument) {
		access.checkMounted()
		check(item == next.item && original.contentEquals(next.original))
	}

	fun encodedSize(value: String) = value.toByteArray(charset).size + prefix

	fun encode(value: String): ByteArray {
		if (value.length > TEXT_LIMIT) throw TextTooLarge()
		value.checkText()
		val encoded = charset.newEncoder().encode(CharBuffer.wrap(value))
		if (encoded.remaining() + prefix > TEXT_LIMIT) throw TextTooLarge()
		return original.copyOf(prefix).plus(ByteArray(encoded.remaining()).also { encoded.get(it) })
	}

	fun checkOrigin(current: FileAccess) {
		current.checkStorage()
		val file = item.file
		check(current.allows(file) && access.volumeId(file) == current.volumeId(file))
		if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) {
			access.checkCurrent()
			check(file.parentFile?.canRead() == true)
		} else check(file.canRead() && !current.stat(file).directory)
	}

	fun verifySource(current: FileAccess) {
		check(writable)
		access.checkStorage()
		current.checkStorage()
		current.verify(item, writing = true)
		check(current.canEdit(item) && matches(item.file))
	}

	fun matches(file: File) = original.contentEquals(file.readBytesLimited(item.size))

	fun publish(current: FileAccess, stage: DiskItem, bytes: ByteArray, exchange: (File, File) -> Unit) {
		check(stage.identity != null && current.stat(stage.file) == stage)
		check(stage.file.readBytesLimited(stage.size).contentEquals(bytes))
		verifySource(current)
		exchange(stage.file, item.file)
	}
}

internal fun File.writeNewText(bytes: ByteArray, created: () -> Unit = {}) {
	FileChannel.open(toPath(), CREATE_NEW, WRITE, NOFOLLOW_LINKS).use {
		created()
		val data = ByteBuffer.wrap(bytes)
		while (data.hasRemaining()) it.write(data)
		it.force(true)
	}
	check(readBytesLimited(bytes.size.toLong()).contentEquals(bytes))
}

private fun String.checkText() {
	if (any { it.isISOControl() && it !in "\t\r\n" }) throw UnsupportedText()
}

private fun File.readBytesLimited(size: Long): ByteArray {
	if (size > TEXT_LIMIT) throw TextTooLarge()
	val bytes = ByteArray(size.toInt())
	Files.newInputStream(toPath(), NOFOLLOW_LINKS).use { input ->
		var offset = 0
		while (offset < bytes.size) {
			val n = input.read(bytes, offset, bytes.size - offset)
			check(n > 0)
			offset += n
		}
		check(input.read() == -1)
	}
	return bytes
}

private fun FileAccess.canEdit(item: DiskItem) = allows(item.file, writing = true) && !managed(item.file) &&
	item.file.canWrite() && item.file.parentFile?.canWrite() == true

private fun ByteArray.encoding(): Pair<Charset, Int> = when {
	size >= 3 && this[0] == 0xef.toByte() && this[1] == 0xbb.toByte() &&
		this[2] == 0xbf.toByte() -> Charsets.UTF_8 to 3
	size >= 2 && this[0] == 0xff.toByte() && this[1] == 0xfe.toByte() -> Charsets.UTF_16LE to 2
	size >= 2 && this[0] == 0xfe.toByte() && this[1] == 0xff.toByte() -> Charsets.UTF_16BE to 2
	else -> Charsets.UTF_8 to 0
}

internal fun File.readTextPreview(): Pair<String, Boolean> {
	try {
		PushbackInputStream(Files.newInputStream(toPath(), NOFOLLOW_LINKS), 3).use { input ->
			val start = ByteArray(3)
			var n = 0
			while (n < start.size) {
				val byte = input.read()
				if (byte < 0) break
				start[n++] = byte.toByte()
			}
			val (charset, skip) = start.copyOf(n).encoding()
			input.unread(start, skip, n - skip)
			val reader = InputStreamReader(input, charset.newDecoder())
			val buffer = CharArray(TEXT_LIMIT + 1)
			var size = 0
			while (size < buffer.size) {
				val count = reader.read(buffer, size, buffer.size - size)
				if (count < 0) break
				size += count
			}
			val limited = size > TEXT_LIMIT
			if (limited) size = if (buffer[TEXT_LIMIT - 1].isHighSurrogate()) TEXT_LIMIT - 1 else TEXT_LIMIT
			return String(buffer, 0, size).also { it.checkText() } to limited
		}
	} catch (_: CharacterCodingException) {
		throw UnsupportedText()
	}
}

internal fun FileAccess.openText(item: DiskItem, protected: Boolean = false, journalUnavailable: Boolean = false): TextDocument {
	check(!item.directory)
	checkStorage()
	verify(item)
	val bytes = item.file.readBytesLimited(item.size)
	val (charset, prefix) = bytes.encoding()
	val text = try {
		charset.newDecoder().decode(ByteBuffer.wrap(bytes, prefix, bytes.size - prefix)).toString()
	} catch (_: CharacterCodingException) {
		throw UnsupportedText()
	}
	text.checkText()
	verify(item)
	return TextDocument(item, text, charset, !protected && !journalUnavailable && canEdit(item),
		journalUnavailable, bytes, prefix, this)
}
