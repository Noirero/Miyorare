package org.koitharu.kotatsu.search.domain

import org.junit.Assert.*
import org.junit.Test

class SearchSessionOutcomesTest {
	private data class Validity(val policy: Long, val ticket: Any)
	private fun store() = SearchSessionOutcomes<Validity, List<String>> { a, b ->
		a.policy == b.policy && a.ticket === b.ticket
	}

	@Test fun completedEmptyIsTerminalAndScopeSpecific() {
		val outcomes = store()
		val validity = Validity(1, Any())
		outcomes.record(false, "same", validity, emptyList())
		outcomes.record(true, "same", validity, listOf("novel"))
		assertNotNull(outcomes.retained(false, "same", validity))
		assertTrue(outcomes.retained(false, "same", validity)!!.isEmpty())
		assertEquals(listOf("novel"), outcomes.retained(true, "same", validity))
		assertNull("Unfinished source is not a completion", outcomes.retained(false, "unfinished", validity))
	}

	@Test fun stalePolicyAndExecutableReplacementCannotRestoreOutcome() {
		val outcomes = store()
		val ticket = Any()
		val first = Validity(1, ticket)
		outcomes.record(true, "provider", first, listOf("old"))
		assertNull(outcomes.retained(true, "provider", Validity(1, Any())))
		assertNull("Obsolete outcome stays retired", outcomes.retained(true, "provider", first))
		outcomes.record(false, "provider", first, emptyList())
		outcomes.clearInvalid { it.policy != 2L }
		assertFalse(outcomes.hasScope(false))
	}

	@Test fun explicitRetryRetiresOnlySelectedScope() {
		val outcomes = store()
		val validity = Validity(1, Any())
		outcomes.record(false, "m", validity, listOf("manga"))
		outcomes.record(true, "n", validity, emptyList())
		outcomes.clearScope(true)
		assertEquals(listOf("manga"), outcomes.retained(false, "m", validity))
		assertNull(outcomes.retained(true, "n", validity))
	}
}
