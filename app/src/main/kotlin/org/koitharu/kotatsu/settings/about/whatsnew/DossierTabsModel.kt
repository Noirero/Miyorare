package org.koitharu.kotatsu.settings.about.whatsnew

internal enum class DossierTab { HIGHLIGHTS, DETAILS, MORE }

internal data class DossierTabContent(val tab: DossierTab, val entries: List<ReleaseEntry>)

/** Ordered nonempty views; the first view wins when two have the same ordered entry IDs. */
internal fun dossierTabs(entries: List<ReleaseEntry>): List<DossierTabContent> {
    val ordered = ReleaseCategory.entries.flatMap { category -> entries.filter { it.category == category } }
    return listOf(
        DossierTabContent(DossierTab.HIGHLIGHTS, ordered.filter { it.category != ReleaseCategory.FIXED }),
        DossierTabContent(DossierTab.DETAILS, ordered),
        DossierTabContent(DossierTab.MORE, ordered.filter { it.category == ReleaseCategory.FIXED }),
    ).filter { it.entries.isNotEmpty() }.distinctBy { view -> view.entries.map { it.id } }
}
