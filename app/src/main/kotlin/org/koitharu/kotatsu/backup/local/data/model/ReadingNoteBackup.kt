package org.koitharu.kotatsu.backup.local.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.koitharu.kotatsu.details.data.ChapterPersonalMetadata
import org.koitharu.kotatsu.details.data.ReadingNoteEntity

@Serializable
data class ReadingNoteBackup(
	@SerialName("manga_id") val mangaId: Long,
	val source: String,
	val url: String,
	val space: Int,
	val text: String?,
	@SerialName("created_at") val createdAt: Long,
	@SerialName("updated_at") val updatedAt: Long,
) {
	constructor(row: ReadingNoteEntity) : this(
		row.mangaId, row.source, row.url, row.space, row.text, row.createdAt, row.updatedAt,
	)

	fun toEntity(expectedSpace: Int): ReadingNoteEntity {
		require(space == expectedSpace)
		require((source.isEmpty() && url.isEmpty()) || (source.isNotBlank() && url.isNotBlank()))
		require(text == null || (text.isNotBlank() && text == text.trim() &&
			(source.isEmpty() || text.length <= ChapterPersonalMetadata.MAX_NOTE_LENGTH)))
		require(updatedAt in 0 until Long.MAX_VALUE && createdAt in 0..updatedAt)
		return ReadingNoteEntity(mangaId, source, url, space, text, createdAt, updatedAt)
	}

	override fun toString() = "ReadingNoteBackup(space=$space)"
}

internal fun ReadingNoteBackup.validNormalNote() = runCatching { toEntity(0) }.isSuccess

internal fun mergeNormalNotes(rows: Iterable<ReadingNoteBackup>): List<ReadingNoteBackup> = rows.asSequence()
	.filter { it.validNormalNote() }
	.groupingBy { Triple(it.mangaId, it.source, it.url) }
	.reduce { _, current, candidate ->
		if (candidate.updatedAt > current.updatedAt ||
			(candidate.updatedAt == current.updatedAt && current.text != null &&
				(candidate.text == null || candidate.text > current.text))
		) candidate else current
	}
	.values.sortedWith(compareBy({ it.mangaId }, { it.source }, { it.url }))
