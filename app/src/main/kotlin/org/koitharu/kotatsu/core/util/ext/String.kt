package org.koitharu.kotatsu.core.util.ext

import android.content.Context
import androidx.collection.arraySetOf
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.parsers.util.ellipsize
import java.text.Normalizer
import java.util.UUID


fun String.toUUIDOrNull(): UUID? = try {
	UUID.fromString(this)
} catch (e: IllegalArgumentException) {
	e.printStackTraceDebug()
	null
}

fun String.transliterate(skipMissing: Boolean): String {
	val cyr = charArrayOf(
		'а', 'б', 'в', 'г', 'д', 'е', 'ж', 'з', 'и', 'й', 'к', 'л', 'м', 'н', 'о', 'п',
		'р', 'с', 'т', 'у', 'ф', 'х', 'ц', 'ч', 'ш', 'щ', 'ъ', 'ы', 'ь', 'э', 'ю', 'я', 'ё', 'ў',
	)
	val lat = arrayOf(
		"a", "b", "v", "g", "d", "e", "zh", "z", "i", "y", "k", "l", "m", "n", "o", "p",
		"r", "s", "t", "u", "f", "h", "ts", "ch", "sh", "sch", "", "i", "", "e", "ju", "ja", "jo", "w",
	)
	return buildString(length + 5) {
		for (c in this@transliterate) {
			val p = cyr.binarySearch(c.lowercaseChar())
			if (p in lat.indices) {
				if (c.isUpperCase()) {
					append(lat[p].uppercase())
				} else {
					append(lat[p])
				}
			} else if (!skipMissing) {
				append(c)
			}
		}
	}
}

fun String.toFileNameSafe(): String = this.transliterate(false)
	.replace(Regex("[^a-z0-9_\\-]", arraySetOf(RegexOption.IGNORE_CASE)), " ")
	.replace(Regex("\\s+"), "_")

/** 255-byte filesystem component limit minus room for ".cbz"/"_1" suffixes. */
const val MAX_CONTAINER_NAME_BYTES = 240

private val invalidContainerFileNameChars = Regex("[\\/:*?\"<>]")
private val repeatedContainerWhitespace = Regex("\\s+")

/**
 * Name for newly created download containers. Plainly truncated to a filesystem-safe
 * byte budget (no ellipsis, no hash) and never dot-prefixed, so long titles download
 * instead of failing folder creation and new folders are never hidden from scanners.
 * Read-side title matching must derive the same bounded form; see
 * EhentaiLegacyDownloadResolver.titleKeys.
 */
fun String.toBoundedContainerFileName(): String =
	sanitizeContainerFileName(stripLeadingDots = true).truncateToUtf8ByteBudget()

/** Sanitized container name without the byte bound; legacy lookup candidates only. */
fun String.sanitizeContainerFileName(stripLeadingDots: Boolean): String {
	val sanitized = Normalizer.normalize(this, Normalizer.Form.NFC)
		.replace("|", " _ ")
		.replace(invalidContainerFileNameChars, "_")
		.replace(repeatedContainerWhitespace, " ")
		.trim()
		.trimEnd('.')
		.trim()
	return (if (stripLeadingDots) sanitized.trimStart('.').trim() else sanitized)
		.ifEmpty { "Untitled" }
}

fun String.truncateToUtf8ByteBudget(maxBytes: Int = MAX_CONTAINER_NAME_BYTES): String {
	if (toByteArray(Charsets.UTF_8).size <= maxBytes) return this
	val result = StringBuilder()
	var bytes = 0
	var index = 0
	while (index < length) {
		val codePoint = codePointAt(index)
		val charCount = Character.charCount(codePoint)
		val byteCount = when {
			codePoint < 0x80 -> 1
			codePoint < 0x800 -> 2
			codePoint < 0x10000 -> 3
			else -> 4
		}
		if (bytes + byteCount > maxBytes) break
		result.append(this, index, index + charCount)
		bytes += byteCount
		index += charCount
	}
	return result.toString().trimEnd(' ', '.').ifEmpty { "Untitled" }
}

fun CharSequence.sanitize(): CharSequence {
	return filterNot { c -> c.isReplacement() }
}

fun Char.isReplacement() = this in '\uFFF0'..'\uFFFF'

fun <T> Collection<T>.joinToStringWithLimit(context: Context, limit: Int, transform: ((T) -> String)): String {
	if (size == 1) {
		return transform(first()).ellipsize(limit)
	}
	return buildString(limit + 6) {
		for ((i, item) in this@joinToStringWithLimit.withIndex()) {
			val str = transform(item)
			when {
				i == 0 -> append(str.ellipsize(limit - 4))
				length + str.length > limit -> {
					append(", ")
					append(context.getString(R.string.list_ellipsize_pattern, this@joinToStringWithLimit.size - i))
					break
				}

				else -> append(", ").append(str)
			}
		}
	}
}

fun String.isHttpUrl() = startsWith("https://", ignoreCase = true) || startsWith("http://", ignoreCase = true)
