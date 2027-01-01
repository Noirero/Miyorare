package org.koitharu.kotatsu.local.files

/** A chapter's location within the verified tree, independent of the book's name. */
internal data class MoveChapter(val id: Long, val url: String, val key: String)

internal fun matchChapters(old: List<MoveChapter>, next: List<MoveChapter>): Map<Long, MoveChapter>? {
	if (old.isEmpty() || old.size != next.size) return null
	for (rows in listOf(old, next)) {
		if (rows.distinctBy { it.id }.size != rows.size || rows.distinctBy { it.url }.size != rows.size ||
			rows.distinctBy { it.key }.size != rows.size) return null
	}
	val targets = next.associateBy { it.key }
	return old.associate { it.id to (targets[it.key] ?: return null) }
}
