package org.koitharu.kotatsu.local.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfReadingTest {
    @Test fun firstDecisiveChapterPinsShelfButNeverPinsReader() {
        val pending = PdfReading().observe(PdfKind.UNKNOWN)
        assertEquals(LocalContentType.MANGA, pending.shelf)
        val novel = pending.observe(PdfKind.TEXT)
        assertTrue(novel.useText(PdfKind.TEXT))
        val scan = novel.observe(PdfKind.IMAGE)
        assertFalse(scan.useText(PdfKind.IMAGE))
        assertEquals(LocalContentType.NOVEL, scan.shelf)
        assertTrue(scan.observe(PdfKind.TEXT).useText(PdfKind.TEXT))
        val manga = pending.observe(PdfKind.IMAGE).observe(PdfKind.TEXT)
        assertEquals(LocalContentType.MANGA, manga.shelf)
        assertTrue(manga.useText(PdfKind.TEXT))
    }

    @Test fun manualShelfAndModeSurviveLateSamplesIndependently() {
        val manual = PdfReading(manualShelf = LocalContentType.NOVEL, mode = PdfMode.ORIGINAL)
        val detected = manual.observe(PdfKind.IMAGE)
        assertEquals(LocalContentType.NOVEL, detected.shelf)
        assertFalse(detected.useText(PdfKind.TEXT))
        val reflow = detected.copy(mode = PdfMode.REFLOW)
        assertTrue(reflow.useText(PdfKind.TEXT))
        assertFalse(reflow.useText(PdfKind.HYBRID))
        assertFalse(reflow.useText(PdfKind.IMAGE))
        assertEquals(LocalContentType.MANGA, reflow.copy(manualShelf = null).shelf)
    }

    @Test fun boundedSamplingAndUnsafeText() {
        val pages = pdfSamplePages(2001)
        assertEquals(10, pages.distinct().size)
        assertEquals(0, pages.first())
        assertEquals(2000, pages.last())
        assertEquals(listOf(0), pdfSamplePages(1))
        val text = "The visitor opened the library and read a handwritten letter."
        assertEquals(PdfKind.TEXT, classifyPdf(List(5) { text to false }))
        assertEquals(PdfKind.IMAGE, classifyPdf(listOf("" to true)))
        assertEquals(PdfKind.HYBRID, classifyPdf(listOf(text to true)))
        assertEquals(PdfKind.UNKNOWN, classifyPdf(listOf((text + "\uFFFD") to false)))
    }
}
