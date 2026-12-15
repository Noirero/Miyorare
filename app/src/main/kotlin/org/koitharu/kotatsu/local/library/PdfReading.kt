package org.koitharu.kotatsu.local.library

enum class PdfKind { UNKNOWN, TEXT, IMAGE, HYBRID }
enum class PdfMode { AUTO, ORIGINAL, REFLOW }

data class PdfReading(
    val detectedShelf: LocalContentType? = null,
    val manualShelf: LocalContentType? = null,
    val mode: PdfMode = PdfMode.AUTO,
) {
    val shelf get() = manualShelf ?: detectedShelf ?: LocalContentType.MANGA

    fun observe(kind: PdfKind): PdfReading {
        if (detectedShelf != null || kind == PdfKind.UNKNOWN) return this
        return copy(detectedShelf = if (kind == PdfKind.TEXT) LocalContentType.NOVEL else LocalContentType.MANGA)
    }

    fun useText(kind: PdfKind) = kind == PdfKind.TEXT && mode != PdfMode.ORIGINAL
}

internal fun pdfSamplePages(count: Int): List<Int> {
    if (count <= 10) return (0 until count).toList()
    return List(10) { (it * (count - 1L) / 9).toInt() }
}

internal fun readablePdfText(text: String): Boolean {
    if (text.length !in 1..65536 || '\uFFFD' in text) return false
    return text.any { it.isLetterOrDigit() } && text.none {
        it.category == CharCategory.PRIVATE_USE || it.isISOControl() && !it.isWhitespace()
    }
}

internal fun classifyPdf(samples: List<Pair<String, Boolean>>): PdfKind {
    if (samples.isEmpty()) return PdfKind.UNKNOWN
    val hasImages = samples.any { it.second }
    val hasText = samples.any { it.first.isNotBlank() }
    if (hasImages) return if (hasText) PdfKind.HYBRID else PdfKind.IMAGE
    if (!hasText || samples.any { it.first.isNotBlank() && !readablePdfText(it.first) }) return PdfKind.UNKNOWN
    val prose = samples.count { it.first.count(Char::isLetter) >= 40 }
    return if (prose * 2 > samples.size) PdfKind.TEXT else PdfKind.UNKNOWN
}
