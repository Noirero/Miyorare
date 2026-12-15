package org.koitharu.kotatsu.local.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

internal object PdfDocumentReader {
    fun inspect(descriptor: ParcelFileDescriptor, context: CoroutineContext): PdfKind {
        if (Build.VERSION.SDK_INT < 35) return PdfKind.UNKNOWN
        return open(descriptor) { renderer ->
            classifyPdf(pdfSamplePages(renderer.pageCount).map { index ->
                context.ensureActive()
                renderer.openPage(index).use { page -> inspectPage(page) }
            })
        }
    }

    @RequiresApi(35)
    private fun inspectPage(page: PdfRenderer.Page): Pair<String, Boolean> {
        val parts = page.textContents
        val text = buildString {
            for (part in parts) {
                if (part.text.length > 65536 - length) return "\uFFFD" to true
                if (isNotEmpty()) append('\n')
                append(part.text)
            }
        }
        if (page.imageContents.isNotEmpty()) return text to true

        // Some renderers omit images without alt text. Mask the reported text areas
        // and check a bounded thumbnail for visible content that reflow would drop.
        val scale = 192f / maxOf(page.width, page.height).coerceAtLeast(1)
        val width = (page.width * scale).toInt().coerceAtLeast(1)
        val height = (page.height * scale).toInt().coerceAtLeast(1)
        val preview = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            preview.eraseColor(Color.WHITE)
            page.render(preview, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val canvas = Canvas(preview)
            val mask = Paint().apply { color = Color.WHITE }
            val sx = width.toFloat() / page.width.coerceAtLeast(1)
            val sy = height.toFloat() / page.height.coerceAtLeast(1)
            for (part in parts) {
                for (area in part.bounds) {
                    canvas.drawRect(area.left * sx - 2, area.top * sy - 2,
                        area.right * sx + 2, area.bottom * sy + 2, mask)
                }
            }
            val pixels = IntArray(width * height)
            preview.getPixels(pixels, 0, width, 0, 0, width, height)
            val visible = pixels.count { minOf(Color.red(it), Color.green(it), Color.blue(it)) < 210 }
            return text to (visible > pixels.size / 500)
        } finally {
            preview.recycle()
        }
    }

    fun readPage(descriptor: ParcelFileDescriptor, index: Int): String? {
        if (Build.VERSION.SDK_INT < 35) return null
        return open(descriptor) { renderer ->
            renderer.openPage(index).use { page ->
                val (text, visual) = inspectPage(page)
                if (visual) null else text.takeIf(::readablePdfText)
            }
        }
    }

    private fun <T> open(source: ParcelFileDescriptor, block: (PdfRenderer) -> T): T {
        val duplicate = ParcelFileDescriptor.dup(source.fileDescriptor)
        val renderer = try {
            PdfRenderer(duplicate)
        } catch (error: Exception) {
            duplicate.close()
            if (error is SecurityException) throw IOException("Password-protected or encrypted PDFs are not supported", error)
            throw error
        }
        return renderer.use(block)
    }
}
