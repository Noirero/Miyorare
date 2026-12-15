package org.koitharu.kotatsu.local.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.BreakIterator
import java.util.Locale

class PdfBookSearchTest {
    @Test fun multipleMatchesRetainOriginalUtf16Offsets() {
        val text = "📖 Bücher, BÜCHER — buku buku"
        assertEquals(listOf(3, 11), pdfMatches(text, "bücher", 0).toList())
        assertEquals(listOf(11), pdfMatches(text, "Bücher", 9).toList())
        assertEquals(2, pdfMatches(text, "buku", 0).count())
        assertTrue(pdfMatches(text, "absent", 0).none())
        assertTrue(pdfMatches(text, "", 0).none())
    }

    @Test fun previewUsesWholeWordsAndLeavesTheSourceOffsetAlone() {
        val left = "pembukaan " + "kata ".repeat(6)
        val right = " akhir".repeat(9) + " penutup"
        val text = "📖 $left" + "BuKu\tbaru" + right + " selesai"
        val query = "buku\tbaru"
        val offset = pdfMatches(text, query, 0).single()
        val words = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(text) }
        val snippet = pdfSnippet(text, offset, query.length, words)
        assertEquals(left + "BuKu baru" + right, snippet)
        assertEquals("BuKu\tbaru", text.substring(offset, offset + query.length))
        assertEquals(listOf(left.length), pdfMatches(snippet, query.pdfPreviewText(), 0).toList())
    }

    @Test fun previewAtPageEdgesKeepsTheFullMatchingWord() {
        val text = "Bücher"
        val words = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(text) }
        assertEquals(text, pdfSnippet(text, 0, 3, words))
        assertEquals(text, pdfSnippet(text, 3, 3, words))
    }

    @Test fun continuationDoesNotDropMatchesOnTheSamePage() {
        val text = "abc ".repeat(100)
        val first = pdfMatches(text, "abc", 0).take(40).toList()
        val remaining = pdfMatches(text, "abc", 160).toList()
        assertEquals((0 until 400 step 4).toList(), first + remaining)
    }
}
