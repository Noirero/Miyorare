package org.koitharu.kotatsu.local.ui

import androidx.annotation.StringRes
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.local.library.LocalBook

@StringRes
internal fun LocalBook.sourceLabel(): Int = when {
    hasPdf -> R.string.pdf_on_device
    isNovel -> R.string.smart_local_novel_details
    else -> R.string.smart_local_manga_details
}

// Only format the visible title. Keep the indexed name, chapter names and stored Manga intact.
internal fun LocalBook.displayBookTitle(title: String): String {
    if (node.directory || chapters.singleOrNull()?.isPdf != true) return title
    return title.withoutPdfSuffix()
}

internal fun String.withoutPdfSuffix(): String =
    if (endsWith(".pdf", ignoreCase = true)) dropLast(4).ifBlank { this } else this
