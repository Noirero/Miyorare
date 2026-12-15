package org.koitharu.kotatsu.local.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfBookSearchTest {
    @Test fun multipleMatchesRetainOriginalUtf16Offsets() {
        val text = "📖 Bücher, BÜCHER — buku buku"
        assertEquals(listOf(3, 11), pdfMatches(text, "bücher", 0).toList())
        assertEquals(listOf(11), pdfMatches(text, "Bücher", 9).toList())
        assertEquals(2, pdfMatches(text, "buku", 0).count())
        assertTrue(pdfMatches(text, "absent", 0).none())
        assertTrue(pdfMatches(text, "", 0).none())
    }

    @Test fun continuationDoesNotDropMatchesOnTheSamePage() {
        val text = "abc ".repeat(100)
        val first = pdfMatches(text, "abc", 0).take(40).toList()
        val remaining = pdfMatches(text, "abc", 160).toList()
        assertEquals((0 until 400 step 4).toList(), first + remaining)
    }
}
