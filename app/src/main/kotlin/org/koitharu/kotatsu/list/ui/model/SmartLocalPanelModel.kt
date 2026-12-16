package org.koitharu.kotatsu.list.ui.model

import org.koitharu.kotatsu.local.library.LocalContentType
import org.koitharu.kotatsu.local.library.LocalLibrarySort
import org.koitharu.kotatsu.local.library.LocalReadingFilter

data class SmartLocalSummaryModel(
	val folderCount: Int,
	val titleCount: Int,
	val chapterCount: Int,
) : ListModel {
	override fun areItemsTheSame(other: ListModel): Boolean = other is SmartLocalSummaryModel
}

data class SmartLocalPanelModel(
	val query: String,
	val contentType: LocalContentType?,
	val sort: LocalLibrarySort,
	val readingFilter: LocalReadingFilter,
) : ListModel {
	override fun areItemsTheSame(other: ListModel): Boolean = other is SmartLocalPanelModel
}
