package org.koitharu.kotatsu.local.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.local.library.LocalTreeScanner.Node
import org.koitharu.kotatsu.local.ui.displayBookTitle
import org.koitharu.kotatsu.local.ui.sourceLabel
import java.io.File

class LocalContentTypeTest {

    @Test
    fun epubOnlyBookIsNovel() {
        val book = book("Novel", listOf("Volume 1.EPUB", "Volume 2.epub"))

        assertEquals(LocalContentType.NOVEL, book.contentType)
        assertTrue(book.isNovel)
    }

    @Test
    fun comicBookIsManga() {
        val book = book("Comic", listOf("Chapter 1.cbz", "Chapter 2.zip"))

        assertEquals(LocalContentType.MANGA, book.contentType)
        assertFalse(book.isNovel)
    }

    @Test
    fun routeSelectionUsesTheSameCapabilityAuthority() {
        val source = source("org/koitharu/kotatsu/local/library/LocalLibraryModels.kt")
        val toManga = source.substringAfter("funtoManga(").substringBefore("data class LocalLibrarySnapshot")

        assertTrue(
            "Smart Local routing must derive EPUB vs comic route from LocalBook.isNovel",
            toManga.contains("if(isNovel)"),
        )
        assertTrue(
            "Novel Smart Local route must remain book.epub",
            toManga.contains("\"book.epub\""),
        )
        assertTrue(
            "Comic Smart Local route must remain book",
            toManga.contains("\"book\""),
        )
        assertFalse(
            "Routing must not duplicate EPUB extension detection outside the content-type authority",
            toManga.contains("extension("),
        )
    }

    @Test
    fun emptyOrMixedDefensiveStateNeverClaimsNovelCapability() {
        assertEquals(LocalContentType.MANGA, book("Empty", emptyList()).contentType)
        assertEquals(LocalContentType.MANGA, book("Mixed", listOf("1.epub", "2.cbz")).contentType)
    }

    @Test
    fun pdfSourceIsIndependentOfShelfAndReader() {
        val pdf = book("Book", listOf("Book.pdf"))
        val text = pdf.copy(pdfReading = PdfReading().observe(PdfKind.TEXT))
        assertTrue(text.isNovel)
        assertEquals(R.string.pdf_on_device, text.sourceLabel())
        for (shelf in LocalContentType.entries) {
            val reading = PdfReading(manualShelf = shelf, mode = PdfMode.ORIGINAL)
            assertEquals(R.string.pdf_on_device, pdf.copy(pdfReading = reading).sourceLabel())
        }
        assertEquals(R.string.smart_local_novel_details, book("Book", listOf("Book.epub")).sourceLabel())
        assertEquals(R.string.smart_local_manga_details, book("Book", listOf("Book.cbz")).sourceLabel())
    }

    @Test
    fun onlyStandalonePdfTitlesLoseTheLastExtension() {
        val name = "Vol.2.PdF"
        val volume = book(name, listOf(name))
        val pdf = volume.copy(node = volume.chapters.single().node)
        assertEquals("Vol.2", pdf.displayBookTitle(name))
        assertEquals("Custom title", pdf.displayBookTitle("Custom title"))
        assertEquals(name, pdf.title)
        assertEquals(name, pdf.node.name)
        assertEquals(name, volume.displayBookTitle(name))
        assertEquals(name, book(name, listOf("1.pdf", "2.pdf")).displayBookTitle(name))
        val epub = book("Book.epub", listOf("Book.epub"))
        assertEquals(name, epub.copy(node = epub.chapters.single().node).displayBookTitle(name))
    }

    private fun book(name: String, chapterNames: List<String>): LocalBook {
        val root = node("root", "file:///root", "root", directory = true)
        val book = node("book-$name", "file:///root/$name", name, directory = true)
        val chapters = chapterNames.mapIndexed { index, chapterName ->
            LocalChapter(node("chapter-$index", "file:///root/$name/$chapterName", chapterName, directory = false), emptyList())
        }
        return LocalBook(
            rootUri = root.uri,
            node = book,
            chapters = chapters,
            sidecars = emptyList(),
            title = name,
            authors = emptySet(),
            description = null,
            cover = null,
            ignored = 0,
            addedAt = 0L,
            scannedAt = 0L,
            newChapters = 0,
        )
    }

    private fun node(key: String, uri: String, name: String, directory: Boolean) =
        Node(key, uri, name, directory, 0L, 0L)

    private fun source(relativePath: String): String = sequenceOf(
        File("src/main/kotlin", relativePath),
        File("app/src/main/kotlin", relativePath),
    ).firstOrNull(File::isFile)?.readText()
        // Keep line comments intact: Smart Local routes contain :// inside string literals, so a
        // regex that strips // comments would accidentally truncate the production URL itself.
        ?.replace(Regex("""\s+"""), "")
        ?: error("Cannot find production source: $relativePath")
}
