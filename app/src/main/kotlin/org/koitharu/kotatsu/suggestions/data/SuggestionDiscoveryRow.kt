package org.koitharu.kotatsu.suggestions.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Relation
import org.koitharu.kotatsu.core.db.entity.MangaEntity

/** One candidate and its Normal membership, read in the same Room transaction. */
data class SuggestionDiscoveryRow(
	@Embedded val suggestion: SuggestionEntity,
	@ColumnInfo(name = "in_normal_library") val inNormalLibrary: Boolean,
	@Relation(parentColumn = "manga_id", entityColumn = "manga_id")
	val manga: MangaEntity,
)
