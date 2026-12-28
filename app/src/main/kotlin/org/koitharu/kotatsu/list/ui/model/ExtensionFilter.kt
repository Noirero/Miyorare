package org.koitharu.kotatsu.list.ui.model

import org.koitharu.kotatsu.list.domain.ListFilterOption

data class ExtensionFilter(
	val options: List<ListFilterOption.Source>,
	val selectedOptions: Set<ListFilterOption.Source>,
	val readingProgress: ListFilterOption.ReadingProgress? = null,
	val publicationState: ListFilterOption.State? = null,
	val downloadStatus: ListFilterOption? = null,
	val isDownloadStatusAvailable: Boolean = false,
	val isAdvanced: Boolean = false,
	val group: ListFilterOption.Group? = null,
	val privateFavourites: Boolean = false,
) {

	val advancedCount: Int
		get() = (if (selectedOptions.isNotEmpty()) 1 else 0) +
			(if (publicationState != null) 1 else 0) +
			(if (readingProgress != null && readingProgress != ListFilterOption.ReadingProgress.IN_PROGRESS) 1 else 0) +
			(if (downloadStatus != null) 1 else 0) +
			(if (group != null) 1 else 0)

	val isActive: Boolean
		get() = advancedCount > 0 || readingProgress != null
}
