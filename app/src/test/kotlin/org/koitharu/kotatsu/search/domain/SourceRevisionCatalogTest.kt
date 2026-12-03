package org.koitharu.kotatsu.search.domain

import org.junit.Assert.*
import org.junit.Test

class SourceRevisionCatalogTest {
	@Test
	fun replacementAndEligibilityAbaRetireOnlyAffectedTickets() {
		val catalog = SourceRevisionCatalog<String>()
		val a = SourceRevisionCatalog.Candidate("a", Any())
		val b = SourceRevisionCatalog.Candidate("b", Any())
		catalog.reconcile(mapOf("a" to a, "b" to b))
		val first = requireNotNull(catalog.capture("a"))
		val unaffected = requireNotNull(catalog.capture("b"))
		val revision = catalog.revision.value
		catalog.reconcile(mapOf("a" to a, "b" to b))
		assertEquals(revision, catalog.revision.value)
		assertSame(first, catalog.capture("a"))
		catalog.retire("a")
		assertNull(catalog.capture("a"))
		catalog.reconcile(mapOf("a" to a, "b" to b))
		val again = requireNotNull(catalog.capture("a"))
		assertTrue(again.generation > first.generation)
		assertSame(unaffected, catalog.capture("b"))
		assertFalse(catalog.publishIfCurrent(first) { fail("Obsolete ticket committed") })
		assertFalse(catalog.publishIfRevisionCurrent(revision) { fail("Obsolete catalog published") })
		val replacement = SourceRevisionCatalog.Candidate("a", Any())
		catalog.reconcile(mapOf("a" to replacement, "b" to b))
		assertFalse(catalog.isCurrent(again))
		assertSame(unaffected, catalog.capture("b"))
		assertTrue(catalog.publishIfCurrent(unaffected) { })
	}
}
