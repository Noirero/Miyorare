package org.koitharu.kotatsu.local.files

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID

internal const val TEXT_LIMIT = 64 * 1024
internal class TextTooLarge : IOException()
internal class UnsupportedText : IOException()

internal class TextDocument(
	val item: DiskItem,
	val text: String,
	val charset: Charset,
	val writable: Boolean,
	private val original: ByteArray,
	private val prefix: Int,
	private val access: FileAccess,
) {
	fun verifyReopen(next: TextDocument) {
		access.checkMounted()
		check(item == next.item && original.contentEquals(next.original))
	}

	private fun encode(value: String): ByteArray {
		if (value.length > TEXT_LIMIT) throw TextTooLarge()
		value.checkText()
		val encoded = charset.newEncoder().encode(CharBuffer.wrap(value))
		if (encoded.remaining() + prefix > TEXT_LIMIT) throw TextTooLarge()
		return original.copyOf(prefix).plus(ByteArray(encoded.remaining()).also { encoded.get(it) })
	}

	fun save(value: String, current: FileAccess, publish: (() -> Unit) -> Unit) {
		check(writable)
		val bytes = encode(value)
		val file = item.file
		fun verifySource() {
			access.checkStorage()
			current.checkStorage()
			current.verify(item, writing = true)
			check(current.canEdit(item) && original.contentEquals(file.readBytesLimited(item.size)))
		}
		verifySource()
		val target = file.toPath()
		val stage = target.resolveSibling(TEMP + UUID.randomUUID())
		val channel = FileChannel.open(stage, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
		var moved = false
		try {
			channel.use {
				val data = ByteBuffer.wrap(bytes)
				while (data.hasRemaining()) it.write(data)
				it.force(true)
			}
			check(stage.toFile().readBytesLimited(bytes.size.toLong()).contentEquals(bytes))
			verifySource()
			publish {
				// Never fall back to truncating or unlinking the original.
				Files.move(stage, target, ATOMIC_MOVE, REPLACE_EXISTING)
				moved = true
			}
			check(moved)
		} finally {
			if (!moved && file.parentFile?.canonicalFile == file.parentFile) Files.deleteIfExists(stage)
		}
	}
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

internal fun FileAccess.openText(item: DiskItem, protected: Boolean = false): TextDocument {
	check(!item.directory)
	checkStorage()
	verify(item)
	val bytes = item.file.readBytesLimited(item.size)
	val (charset, prefix) = when {
		bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() &&
			bytes[2] == 0xbf.toByte() -> Charsets.UTF_8 to 3
		bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> Charsets.UTF_16LE to 2
		bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> Charsets.UTF_16BE to 2
		else -> Charsets.UTF_8 to 0
	}
	val text = try {
		charset.newDecoder().decode(ByteBuffer.wrap(bytes, prefix, bytes.size - prefix)).toString()
	} catch (_: CharacterCodingException) {
		throw UnsupportedText()
	}
	text.checkText()
	verify(item)
	return TextDocument(item, text, charset, !protected && canEdit(item), bytes, prefix, this)
}
