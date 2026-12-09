package org.koitharu.kotatsu.settings.sources.catalog

/**
 * A source from a separately validated installed-package snapshot. Language keys and the catalog
 * locale must use the existing extension-language normalization. Eligibility is action-specific.
 */
internal data class CatalogSourceTarget(
	val id: Long,
	val language: String,
	val canOpen: Boolean,
	val canConfigure: Boolean,
)

internal enum class CatalogSourceAction {
	OPEN,
	SETTINGS,
}

internal sealed interface CatalogSourceSelection {
	data class Direct(val id: Long) : CatalogSourceSelection
	data class Picker(val preferredIds: List<Long>, val alternativeIds: List<Long>) : CatalogSourceSelection
	data object NoEligibleSource : CatalogSourceSelection
	data object AmbiguousIdentity : CatalogSourceSelection
}

/** Selection only; callers must revalidate the installed package and exact ID before navigation. */
internal fun selectCatalogSource(
	sources: List<CatalogSourceTarget>,
	locale: String?,
	action: CatalogSourceAction,
): CatalogSourceSelection {
	if (sources.map { it.id }.toSet().size != sources.size) {
		return CatalogSourceSelection.AmbiguousIdentity
	}
	val eligible = sources.filter {
		when (action) {
			CatalogSourceAction.OPEN -> it.canOpen
			CatalogSourceAction.SETTINGS -> it.canConfigure
		}
	}
	if (eligible.isEmpty()) return CatalogSourceSelection.NoEligibleSource
	val (preferred, alternatives) = eligible.partition {
		locale == null || it.language.equals(locale, ignoreCase = true)
	}
	if (preferred.size == 1) return CatalogSourceSelection.Direct(preferred.single().id)
	// Even one alternate-language source needs an explicit choice. All/mul are real languages,
	// not wildcards here (unlike catalog visibility).
	return CatalogSourceSelection.Picker(preferred.map { it.id }, alternatives.map { it.id })
}
