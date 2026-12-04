package org.koitharu.kotatsu.settings.sources.catalog

import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogSourceSelectionTest {

	private val all = 1843646695111412994L
	private val en = 8524619729907384865L
	private val id = 1707768678643970514L
	private val ja = 5330127039501257395L
	private val variants = listOf(
		target(all, "all"), target(en, "en"), target(id, "id"), target(ja, "ja"),
	)

	@Test
	fun `27 distinct IDs remain individually selectable without precision loss`() {
		// Four observed Akuma IDs plus synthetic siblings: no live APK or index dependency.
		val sources = variants + (1L..23L).map { target(it, "fr") }
		assertEquals(27, sources.map { it.id }.toSet().size)
		assertEquals(CatalogSourceSelection.Picker(sources.map { it.id }, emptyList()), open(sources, null))
		variants.forEach { assertEquals(CatalogSourceSelection.Direct(it.id), open(sources, it.language)) }
		assertEquals(CatalogSourceSelection.Picker((1L..23L).toList(), variants.map { it.id }), open(sources, "fr"))
	}

	@Test
	fun `all and mul do not silently replace a missing locale`() {
		val sources = variants.filterNot { it.id == id } + target(99L, "mul")
		assertEquals(CatalogSourceSelection.Picker(emptyList(), sources.map { it.id }), open(sources, "id"))
		assertEquals(CatalogSourceSelection.Picker(emptyList(), listOf(all)), open(listOf(variants.first()), "id"))
		assertEquals(CatalogSourceSelection.Direct(all), open(listOf(variants.first()), null))
	}

	@Test
	fun `disabled exact source cannot open but can be configured`() {
		val sources = variants.map { if (it.id == id) it.copy(canOpen = false) else it }
		assertEquals(CatalogSourceSelection.Picker(emptyList(), listOf(all, en, ja)), open(sources, "id"))
		assertEquals(CatalogSourceSelection.Direct(id), selectCatalogSource(sources, "id", CatalogSourceAction.SETTINGS))
	}

	@Test
	fun `same language siblings require explicit ID selection`() {
		val sources = variants + target(99L, "id")
		assertEquals(CatalogSourceSelection.Picker(listOf(id, 99L), listOf(all, en, ja)), open(sources, "ID"))
		assertEquals(CatalogSourceSelection.Picker(listOf(id, 99L), listOf(all, en, ja)), selectCatalogSource(sources, "id", CatalogSourceAction.SETTINGS))
	}

	@Test
	fun `empty or ineligible sources do not create destinations`() {
		assertEquals(CatalogSourceSelection.NoEligibleSource, open(emptyList(), null))
		val blocked = variants.map { it.copy(canOpen = false, canConfigure = false) }
		assertEquals(CatalogSourceSelection.NoEligibleSource, open(blocked, null))
		assertEquals(CatalogSourceSelection.NoEligibleSource, selectCatalogSource(blocked, null, CatalogSourceAction.SETTINGS))
	}

	@Test
	fun `duplicate identities fail closed even if one row is disabled`() {
		val sources = variants + target(id, "en").copy(canOpen = false)
		assertEquals(CatalogSourceSelection.AmbiguousIdentity, open(sources, "id"))
		assertEquals(CatalogSourceSelection.AmbiguousIdentity, selectCatalogSource(sources, "id", CatalogSourceAction.SETTINGS))
	}

	private fun target(id: Long, language: String) = CatalogSourceTarget(id, language, canOpen = true, canConfigure = true)

	private fun open(sources: List<CatalogSourceTarget>, locale: String?) =
		selectCatalogSource(sources, locale, CatalogSourceAction.OPEN)
}
