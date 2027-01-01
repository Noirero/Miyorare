package org.koitharu.kotatsu.history.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryInlineSearchPredicateTest {
	@Test fun `empty and whitespace queries do not constrain history`() {
		assertNull(historyTitleSearchPredicate(""))
		assertNull(historyTitleSearchPredicate("   "))
	}

	@Test fun `original alternate and edited titles match the same row before pagination`() {
		val predicate = historyTitleSearchPredicate("  Naruto  ")
		assertNotNull(predicate)
		assertEquals(
			"(manga.title LIKE '%Naruto%' ESCAPE char(92) OR manga.alt_title LIKE '%Naruto%' ESCAPE char(92) " +
				"OR EXISTS(SELECT 1 FROM preferences p WHERE p.manga_id = manga.manga_id " +
				"AND p.title_override LIKE '%Naruto%' ESCAPE char(92)))",
			predicate,
		)
	}

	@Test fun `user supplied SQL and LIKE characters cannot change the predicate`() {
		val predicate = historyTitleSearchPredicate("O'Brien%_\\")
		assertNotNull(predicate)
		assertTrue(predicate!!.contains("O''Brien"))
		assertTrue(predicate.contains("\\%"))
		assertTrue(predicate.contains("\\_"))
		assertTrue(predicate.contains("ESCAPE char(92)"))
		assertTrue(predicate.contains("p.title_override LIKE '%O''Brien\\%\\_\\\\%' ESCAPE char(92)"))
		assertFalse(predicate.contains("O'Brien%_"))
	}
}
