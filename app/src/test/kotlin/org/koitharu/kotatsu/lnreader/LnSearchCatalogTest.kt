package org.koitharu.kotatsu.lnreader

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.lnreader.model.LnMangaSource
import org.koitharu.kotatsu.lnreader.model.LnPlugin

class LnSearchCatalogTest {
	private fun source(id: String, version: String = "1") = LnMangaSource(LnPlugin(
		id = id, name = id, site = "https://example.invalid", lang = "en", version = version,
		iconUrl = "", imageRequestInit = null, filters = null, pluginSettings = null,
		hasParsePage = false, hasResolveUrl = false,
	))

	@Test fun nameEqualReplacementRetiresOnlyTheAffectedTicket() {
		val owner = LnSearchCatalog { emptySet() }
		val a = source("a")
		val b = source("b")
		owner.publish(listOf(a, b))
		val before = requireNotNull(owner.capture("a"))
		val unaffected = requireNotNull(owner.capture("b"))
		val replacement = source("a")
		assertEquals(a, replacement)
		owner.retire("a")
		assertNull(owner.capture("a"))
		assertFalse(owner.publishIfCurrent(before) { error("Obsolete commit") })
		owner.publish(listOf(replacement, source("b")), "a")
		val after = requireNotNull(owner.capture("a"))
		assertNotEquals(before.generation, after.generation)
		assertSame(replacement, after.source)
		assertSame(unaffected, owner.capture("b"))
		assertFalse(owner.isCurrent(before))
		assertTrue(owner.publishIfCurrent(after) {})
	}

	@Test fun failedReplacementStaysBlockedAcrossUnrelatedPublication() {
		val owner = LnSearchCatalog { emptySet() }
		owner.publish(listOf(source("a"), source("b")))
		owner.retire("a")
		owner.retire("b")
		owner.publish(listOf(source("a"), source("b", "2")), "b")
		assertNull(owner.capture("a"))
		assertNotNull(owner.capture("b"))
		owner.publish(listOf(source("a"), source("b", "2")), "a")
		assertNotNull(owner.capture("a"))
	}

	@Test fun observedDisableEnableDoesNotRestoreOldTicket() {
		var hidden = emptySet<String>()
		val owner = LnSearchCatalog { hidden }
		owner.publish(listOf(source("a"), source("b")))
		val old = requireNotNull(owner.capture("a"))
		val other = requireNotNull(owner.capture("b"))
		hidden = setOf("a")
		owner.hiddenChanged()
		assertNull(owner.capture("a"))
		hidden = emptySet()
		owner.hiddenChanged()
		assertFalse(owner.isCurrent(old))
		assertSame(other, owner.capture("b"))
		assertNotNull(owner.capture("a"))
	}
}
