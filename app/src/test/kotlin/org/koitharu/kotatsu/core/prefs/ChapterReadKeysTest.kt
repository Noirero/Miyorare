package org.koitharu.kotatsu.core.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

class ChapterReadKeysTest {
	@Test fun onlyLegacyNormalKeysArePortable() {
		for (id in listOf(Long.MIN_VALUE, -1L, 0L, 42L, Long.MAX_VALUE)) {
			val normal = chapterReadKey(id, FavouriteSpace.NORMAL)
			assertEquals("chapter_read_overrides_$id", normal)
			assertTrue(normal.isNormalChapterReadKey())
			assertFalse(chapterReadKey(id, FavouriteSpace.PRIVATE).isNormalChapterReadKey())
			assertFalse("${normal}_private".isNormalChapterReadKey())
		}
		assertFalse("chapter_read_overrides_9223372036854775808".isNormalChapterReadKey())
		assertFalse("chapter_read_overrides_private_7".isNormalChapterReadKey())
	}
}
