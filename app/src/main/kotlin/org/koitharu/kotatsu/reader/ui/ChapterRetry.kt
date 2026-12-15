package org.koitharu.kotatsu.reader.ui

internal fun requiresBookmarkGuard(bookmark: Boolean, current: Long?, target: Long) =
    bookmark && current != target

internal data class ChapterRetry(
    val serial: Long,
    val origin: Long?,
    val target: Long,
    val page: Int,
    val scroll: Int,
    val resume: Boolean,
    val peek: Boolean?,
    val bookmarkImageId: Long? = null,
) {
    // Chapter contents may change while the jump or an empty-chapter retry is pending.
    fun bookmarkScroll(loadedId: Long?) = if (bookmarkImageId == null || loadedId == bookmarkImageId) scroll else 0

    fun isCurrent(latest: Long, chapter: Long?) = serial == latest && origin == chapter
}
