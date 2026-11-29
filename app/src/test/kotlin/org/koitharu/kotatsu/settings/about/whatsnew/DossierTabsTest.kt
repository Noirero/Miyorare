package org.koitharu.kotatsu.settings.about.whatsnew

import org.junit.Assert.*
import org.junit.Test

class DossierTabsTest {
    private fun entry(category: ReleaseCategory, index: Int): ReleaseEntry {
        val text = LocalizedReleaseText("Entry $index", "Entri $index")
        return ReleaseEntry("entry-$index", category, text, text, null)
    }

    @Test fun allCategoryCombinationsHaveDeterministicNonduplicateViews() {
        val categories = ReleaseCategory.entries
        for (mask in 0 until (1 shl categories.size)) {
            val entries = categories.filterIndexed { i, _ -> (mask and (1 shl i)) != 0 }
                .reversed().mapIndexed { index, category -> entry(category, index) }
            val views = dossierTabs(entries)
            val expected = when {
                mask == 0 -> emptyList()
                mask == 4 -> listOf(DossierTab.DETAILS)
                (mask and 4) == 0 -> listOf(DossierTab.HIGHLIGHTS)
                else -> listOf(DossierTab.HIGHLIGHTS, DossierTab.DETAILS, DossierTab.MORE)
            }
            assertEquals(expected, views.map { it.tab })
            assertEquals(entries.map { it.id }.toSet(), views.flatMap { it.entries }.map { it.id }.toSet())
            assertTrue(views.all { it.entries.isNotEmpty() })
            assertEquals(views.size, views.map { it.entries.map { e -> e.id } }.distinct().size)
        }
    }

    @Test fun fullCatalogPreservesCategoryAndEntryOrderWithoutTruncation() {
        val entries = List(20) { entry(ReleaseCategory.entries[it % 3], it) }
        val details = dossierTabs(entries).single { it.tab == DossierTab.DETAILS }
        assertEquals(ReleaseCategory.entries.flatMap { category -> entries.filter { it.category == category } }, details.entries)
        assertEquals(20, details.entries.size)
    }
}
