package org.koitharu.kotatsu.local.library

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.BreakIterator
import java.util.Locale

internal data class PdfCursor(val chapter: Int = 0, val page: Int = 0, val offset: Int = 0)
internal data class PdfMatch(val chapterId: Long, val title: String, val page: Int, val offset: Int, val snippet: String)
internal data class PdfBatch(val matches: List<PdfMatch>, val next: PdfCursor?, val hasText: Boolean)

internal fun pdfMatches(text: String, query: String, start: Int): Sequence<Int> = sequence {
    if (query.isBlank()) return@sequence
    var from = start
    while (from < text.length) {
        val index = text.indexOf(query, from, ignoreCase = true)
        if (index < 0) break
        yield(index)
        from = index + query.length
    }
}

private val pdfWhitespace = Regex("\\s+")

internal fun String.pdfPreviewText(): String = replace(pdfWhitespace, " ").trim()

/** Expand the preview only. The reader still navigates to the original UTF-16 offset. */
internal fun pdfSnippet(text: String, offset: Int, length: Int, words: BreakIterator): String {
    val left = (offset - 36).coerceAtLeast(0)
    val right = (offset + length + 60).coerceAtMost(text.length)
    val start = if (words.isBoundary(left)) left else words.preceding(left)
    val end = if (words.isBoundary(right)) right else words.following(right)
    return text.substring(start, end).pdfPreviewText()
}

internal class PdfBookSearch(
    private val library: SmartLocalLibrary,
    private val documents: LocalDocuments,
    private val reader: LocalContentReader,
    private val book: LocalBook,
) {
    private val chapters = book.chapters.filter { it.isPdf }

    private suspend fun verify(chapter: LocalChapter) {
        val current = library.book(book.id)
        check(current != null && current.rootUri == book.rootUri)
        val live = current.chapters.first { it.id == chapter.id }.node
        check(live.key == chapter.node.key && live.uri == chapter.node.uri &&
            live.modified == chapter.node.modified && live.size == chapter.node.size)
        val source = documents.stat(documents.root(book.rootUri), chapter.node)
        check(source.key == chapter.node.key && source.modified == chapter.node.modified && source.size == chapter.node.size)
    }

    suspend fun validate(match: PdfMatch) = withContext(Dispatchers.IO) {
        verify(chapters.first { it.id == match.chapterId })
    }

    suspend fun read(query: String, cursor: PdfCursor): PdfBatch = withContext(Dispatchers.IO) {
        require(query.isNotBlank() && Build.VERSION.SDK_INT >= 35)
        val context = currentCoroutineContext()
        val results = ArrayList<PdfMatch>()
        val words = BreakIterator.getWordInstance(Locale.ROOT)
        var hasText = false
        var remaining = 24
        for (index in cursor.chapter until chapters.size) {
            context.ensureActive()
            val chapter = chapters[index]
            verify(chapter)
            val title = chapter.metadataTitle ?: chapter.node.name.substringBeforeLast('.')
            val next = reader.withPdf(documents.root(book.rootUri), chapter.node) { descriptor ->
                PdfDocumentReader.open(descriptor) { renderer ->
                    val first = if (index == cursor.chapter) cursor.page else 0
                    for (page in first until renderer.pageCount) {
                        context.ensureActive()
                        if (remaining-- == 0) return@open PdfCursor(index, page)
                        val text = renderer.openPage(page).use { it.textContents.joinToString("\n") { part -> part.text } }
                        hasText = hasText || text.isNotBlank()
                        val start = if (index == cursor.chapter && page == first) cursor.offset else 0
                        words.setText(text)
                        for (offset in pdfMatches(text, query, start)) {
                            context.ensureActive()
                            if (results.size == 40) return@open PdfCursor(index, page, offset)
                            results += PdfMatch(chapter.id, title, page, offset,
                                pdfSnippet(text, offset, query.length, words))
                        }
                    }
                    null
                }
            }
            verify(chapter)
            if (next != null) return@withContext PdfBatch(results, next, hasText)
            if (remaining == 0 && index < chapters.lastIndex) {
                return@withContext PdfBatch(results, PdfCursor(index + 1), hasText)
            }
        }
        PdfBatch(results, null, hasText)
    }
}
