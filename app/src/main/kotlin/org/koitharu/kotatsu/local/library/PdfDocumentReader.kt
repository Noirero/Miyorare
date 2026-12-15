package org.koitharu.kotatsu.local.library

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
                renderer.openPage(index).use { page -> text(page) to page.imageContents.isNotEmpty() }
            })
        }
    }

    @RequiresApi(35)
    private fun text(page: PdfRenderer.Page): String = buildString {
        for (part in page.textContents) {
            if (length + part.text.length > 65536) return "\uFFFD"
            if (isNotEmpty()) append('\n')
            append(part.text)
        }
    }

    fun readPage(descriptor: ParcelFileDescriptor, index: Int): String? {
        if (Build.VERSION.SDK_INT < 35) return null
        return open(descriptor) { renderer ->
            renderer.openPage(index).use { page ->
                if (page.imageContents.isNotEmpty()) null else text(page).takeIf(::readablePdfText)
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
