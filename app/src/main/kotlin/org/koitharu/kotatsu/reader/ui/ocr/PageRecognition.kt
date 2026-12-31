package org.koitharu.kotatsu.reader.ui.ocr

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Process
import com.googlecode.tesseract.android.TessBaseAPI
import com.googlecode.tesseract.android.TessBaseAPI.PageIteratorLevel.RIL_BLOCK
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

internal enum class Script(val code: String, val bytes: Int, val sha: String) {
	VERTICAL("jpn_vert", 3037480, "bf1e2640954691797e2dc14f38533e601b59ee37958698ae0f0b81dc6f09c71b"),
	JAPANESE("jpn", 2471260, "1f5de9236d2e85f5fdf4b3c500f2d4926f8d9449f28f5394472d9e8d83b91b4d"),
	ENGLISH("eng", 4113088, "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"),
}

internal data class PageImage(
	val uri: Uri, val width: Int, val height: Int, val cropX: Int, val cropY: Int,
)

internal object PageRecognition {
	val supported: Boolean
		get() = supportsPageOcr(Build.SUPPORTED_ABIS.firstOrNull(), Process.is64Bit())
	private val lock = Mutex()
	private const val MODELS = "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/88169441a5a6de8aa40939d709b3db1ab4270774/"
	private val downloads by lazy { OkHttpClient.Builder().followRedirects(false).build() }
	private fun root(context: Context) = File(context.noBackupFilesDir, "ocr-models")
	private fun file(context: Context, script: Script) = File(root(context), "tessdata/${script.code}.traineddata")

	private fun verified(file: File, script: Script): Boolean {
		if (file.length() != script.bytes.toLong()) return false
		val hash = MessageDigest.getInstance("SHA-256")
		file.inputStream().buffered().use { input ->
			val buffer = ByteArray(8192)
			while (true) {
				val count = input.read(buffer)
				if (count < 0) break
				hash.update(buffer, 0, count)
			}
		}
		return hash.digest().joinToString("") { "%02x".format(it) } == script.sha
	}

	suspend fun available(context: Context, script: Script) = withContext(Dispatchers.IO) {
		verified(file(context, script), script)
	}

	suspend fun install(context: Context, script: Script) = withContext(Dispatchers.IO) {
		lock.withLock {
			val file = file(context, script)
			if (verified(file, script)) return@withLock
			file.parentFile?.mkdirs()
			val temp = File(file.parentFile, "${file.name}.part")
			try {
				val request = Request.Builder().url(MODELS + file.name).build()
				downloads.newCall(request).execute().use { response ->
					check(response.isSuccessful)
					val input = response.body.byteStream()
					temp.outputStream().use { output ->
						val data = ByteArray(8192)
						var total = 0
						while (true) {
							currentCoroutineContext().ensureActive()
							val count = input.read(data)
							if (count < 0) break
							total += count
							check(total <= script.bytes)
							output.write(data, 0, count)
						}
					}
				}
				currentCoroutineContext().ensureActive()
				check(verified(temp, script) && temp.renameTo(file))
			} finally {
				temp.delete()
			}
		}
	}

	suspend fun read(context: Context, page: PageImage, script: Script) = withContext(Dispatchers.Default) {
		lock.withLock {
			check(supported)
			require(page.uri.scheme == "file" || page.uri.scheme == "content")
			val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
			fun decode() = context.contentResolver.openInputStream(page.uri)?.use { BitmapFactory.decodeStream(it, null, options) }
			decode()
			val w = options.outWidth
			val h = options.outHeight
			require(w in 1..32768 && h in 1..32768 && h <= w * 5)
			require(page.cropX + page.width <= w && page.cropY + page.height <= h)
			options.inJustDecodeBounds = false
			options.inSampleSize = 1
			while (maxOf(w, h) / options.inSampleSize > 2048) options.inSampleSize *= 2
			val bitmap = checkNotNull(decode())
			val width = bitmap.width
			val height = bitmap.height
			val gray = try {
				require(width in 1..2049 && height in 1..2049)
				val pixels = ByteArray(width * height)
				val row = IntArray(width)
				for (y in 0 until height) {
					bitmap.getPixels(row, 0, width, 0, y, width, 1)
					for (x in row.indices) {
						val rgb = row[x]
						pixels[y * width + x] = (((rgb shr 16 and 255) * 77 + (rgb shr 8 and 255) * 150 +
							(rgb and 255) * 29) shr 8).toByte()
					}
				}
				pixels
			} finally {
				bitmap.recycle()
			}
			currentCoroutineContext().ensureActive()
			val vertical = script == Script.VERTICAL
			val areas = textRegions(gray, width, height, vertical)
			val api = TessBaseAPI()
			try {
				check(api.init(root(context).absolutePath, script.code))
				api.pageSegMode = if (vertical) TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK_VERT_TEXT
					else TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK
				api.setImage(gray, width, height, 1, width)
				val result = mutableListOf<Block>()
				fun addBlock(rect: Block, text: String) {
					fun x(n: Int) = (n * w / width - page.cropX).coerceIn(0, page.width)
					fun y(n: Int) = (n * h / height - page.cropY).coerceIn(0, page.height)
					val block = Block(x(rect.left), y(rect.top), x(rect.right), y(rect.bottom), text)
					if (block.left < block.right && block.top < block.bottom) result.add(block)
					check(result.size <= 64)
				}
				for (area in areas) {
					currentCoroutineContext().ensureActive()
					api.setRectangle(area.left, area.top, area.right - area.left, area.bottom - area.top)
					if (api.getUTF8Text().isNullOrBlank()) {
						if (vertical && area.isTallColumn()) {
							currentCoroutineContext().ensureActive()
							val column = rotateColumn(gray, width, area)
							val lineWidth = area.bottom - area.top
							val lineHeight = area.right - area.left
							// jpn_vert reads a counterclockwise line. Raw line bypasses block rejection.
							api.setImage(column, lineWidth, lineHeight, 1, lineWidth)
							api.pageSegMode = TessBaseAPI.PageSegMode.PSM_RAW_LINE
							val value = api.getUTF8Text()?.trim().orEmpty()
							api.setImage(gray, width, height, 1, width)
							api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK_VERT_TEXT
							if (value.isNotEmpty()) addBlock(area, value)
						}
						continue
					}
					val iterator = api.resultIterator ?: continue
					try {
						iterator.begin()
						do {
							val text = iterator.getUTF8Text(RIL_BLOCK)?.trim().orEmpty()
							if (text.isBlank()) continue
							val rect = iterator.getBoundingRect(RIL_BLOCK) ?: continue
							addBlock(Block(rect.left, rect.top, rect.right, rect.bottom, ""), text)
						} while (iterator.next(RIL_BLOCK))
					} finally {
						iterator.delete()
					}
				}
				readingOrder(result, vertical)
			} finally {
				api.recycle()
			}
		}
	}
}

internal fun supportsPageOcr(abi: String?, process64: Boolean) = process64 && abi == "arm64-v8a"

internal fun Block.isTallColumn() = bottom - top >= 2 * (right - left)

internal fun rotateColumn(gray: ByteArray, stride: Int, area: Block): ByteArray {
	val column = ByteArray((area.bottom - area.top) * (area.right - area.left))
	var index = 0
	for (x in area.right - 1 downTo area.left) {
		for (y in area.top until area.bottom) column[index++] = gray[y * stride + x]
	}
	return column
}

// Group nearby ink into candidate text regions. Keep frame lines and large artwork out of the
// component list; the recognizer always sees the original pixels inside each rectangle.
internal fun textRegions(gray: ByteArray, w: Int, h: Int, vertical: Boolean): List<Block> {
	val seen = BooleanArray(gray.size)
	val queue = IntArray(gray.size)
	val boxes = mutableListOf<Block>()
	val dx = w / if (vertical) 60 else 24
	val dy = w / if (vertical) 24 else 60
	for (start in gray.indices) {
		if (seen[start] || (gray[start].toInt() and 255) >= 145) continue
		var left = start % w
		var right = left
		var top = start / w
		var bottom = top
		var count = 0
		fun visit(index: Int) {
			if (!seen[index] && (gray[index].toInt() and 255) < 145) {
				seen[index] = true
				queue[count++] = index
			}
		}
		visit(start)
		var cursor = 0
		while (cursor < count) {
			val i = queue[cursor++]
			val x = i % w
			left = minOf(left, x)
			right = maxOf(right, x)
			bottom = maxOf(bottom, i / w)
			if (x > 0) visit(i - 1)
			if (x < w - 1) visit(i + 1)
			if (i >= w) visit(i - w)
			if (i < gray.size - w) visit(i + w)
		}
		if (count < 8 || maxOf(right - left, bottom - top) > w / 10) continue
		for (i in boxes.indices.reversed()) {
			val other = boxes[i]
			if (left > other.right + dx || other.left > right + dx ||
				top > other.bottom + dy || other.top > bottom + dy) continue
			left = minOf(left, other.left)
			right = maxOf(right, other.right)
			top = minOf(top, other.top)
			bottom = maxOf(bottom, other.bottom)
			boxes.removeAt(i)
		}
		check(boxes.size < 512)
		boxes.add(Block(left, top, right, bottom, ""))
	}
	return boxes.filter { maxOf(it.right - it.left, it.bottom - it.top) >= 16 }.map {
		Block(maxOf(0, it.left - 6), maxOf(0, it.top - 6), minOf(w, it.right + 7), minOf(h, it.bottom + 7), "")
	}.also { check(it.size <= 64) }
}
