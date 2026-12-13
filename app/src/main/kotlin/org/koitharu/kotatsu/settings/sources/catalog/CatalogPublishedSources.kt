package org.koitharu.kotatsu.settings.sources.catalog

import org.koitharu.kotatsu.extensions.runtime.getExternalExtensionLangCode

internal data class CatalogPublishedSource(val id: Long, val name: String, val language: String)

internal data class CatalogPublishedPreview(
	val title: String,
	val version: String,
	val sources: List<CatalogPublishedSource>,
)

/** An empty result means the published source list is unknown or ambiguous, not a count of zero. */
internal fun ExternalExtensionRepoEntry.catalogPublishedSources(): List<CatalogPublishedSource> {
	if (isLnPlugin) return emptyList()
	val result = LinkedHashMap<Long, CatalogPublishedSource>()
	for (source in sources) {
		val id = source.id.toLongOrNull()?.takeIf { it != 0L } ?: return emptyList()
		val row = CatalogPublishedSource(
			id,
			source.name.trim().ifBlank { extensionDisplayName(name) },
			getExternalExtensionLangCode(source.lang.orEmpty()),
		)
		val previous = result.putIfAbsent(id, row)
		if (previous != null && previous != row) return emptyList()
	}
	return result.values.toList()
}
