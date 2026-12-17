package org.koitharu.kotatsu.explore.ui.model

import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.parsers.util.longHashCode

data class MangaSourceItem(
	val source: MangaSourceInfo,
	val mode: ListMode,
	val summary: String? = null,
	val isMiyorareSource: Boolean = false,
) : ListModel {

	val id: Long = source.name.longHashCode()

	override fun areItemsTheSame(other: ListModel): Boolean {
		return other is MangaSourceItem && other.id == id
	}
}
