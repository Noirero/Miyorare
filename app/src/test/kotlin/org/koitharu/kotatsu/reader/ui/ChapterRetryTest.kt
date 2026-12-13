package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.*
import org.junit.Test

class ChapterRetryTest {
    @Test fun guardIncludesPreloadedBookmarksButNotSliderSeeks() {
        assertTrue(requiresBookmarkGuard(true, 1, 2))
        assertTrue(requiresBookmarkGuard(true, null, 2))
        assertFalse(requiresBookmarkGuard(true, 2, 2))
        assertFalse(requiresBookmarkGuard(false, 1, 2))
    }

    @Test fun retryExpiresOnNewRequestOrChapterChange() {
        val retry = ChapterRetry(3, 1, 2, 7, 0, false, true)
        assertTrue(retry.isCurrent(3, 1))
        assertFalse(retry.isCurrent(4, 1))
        assertFalse(retry.isCurrent(3, 2))
    }
}
