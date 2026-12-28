package org.koitharu.kotatsu.readerjourney.data

import java.security.MessageDigest

// Backups need to recognize a replay without carrying a second readable source/chapter pair.
internal fun journeyKey(mangaId: Long, chapterId: Long): String =
	java.math.BigInteger(1, MessageDigest.getInstance("SHA-256").digest("$mangaId:$chapterId".toByteArray()))
		.toString(16).padStart(64, '0')

internal fun String.priorJourneyKeys(): List<String> = if (isEmpty()) emptyList() else split(',')

internal fun ReaderJourneyChapterEntity.moveTo(manga: Long, chapter: Long): ReaderJourneyChapterEntity {
	val keys = if (space == ReaderJourneyChapterEntity.PRIVATE) "" else
		(priorKeys.priorJourneyKeys() + journeyKey(mangaId, chapterId))
			.filterNot { it == journeyKey(manga, chapter) }.distinct().sorted().joinToString(",")
	return copy(mangaId = manga, chapterId = chapter, priorKeys = keys)
}

/** Resolve chains and divergent transfers before calculating carry. No timestamp-only matching. */
internal fun reconcileAwards(
	rows: List<ReaderJourneyChapterEntity>,
): List<ReaderJourneyChapterEntity> {
	val owner = HashMap<String, String>()
	fun root(key: String): String {
		var current = key
		while (true) current = owner[current] ?: break
		if (key != current) owner[key] = current
		return current
	}
	val keyed = rows.map { row -> journeyKey(row.mangaId, row.chapterId) to row }
	val superseded = HashSet<String>()
	for ((key, row) in keyed) {
		for (old in row.priorKeys.priorJourneyKeys()) {
			superseded += old
			val previous = root(old)
			val target = root(key)
			if (previous != target) owner[previous] = target
		}
	}
	return keyed.groupBy { root(it.first) }.values.map { group ->
		// Prefer the surviving destination. Break ties consistently on two offline devices.
		val (key, target) = group.minWith(compareBy({ it.first in superseded }, { it.first }))
		val keys = sortedSetOf<String>()
		var local = target
		for ((id, remote) in group) {
			keys += id
			keys += remote.priorKeys.priorJourneyKeys()
			local = local.copy(
				space = maxOf(local.space, remote.space),
				isNovel = local.isNovel || remote.isNovel,
				readingUnits = maxOf(local.readingUnits, remote.readingUnits),
				completionCount = maxOf(local.completionCount, remote.completionCount),
				awardedXp = maxOf(local.awardedXp, remote.awardedXp),
				firstCompletedAt = minPositive(local.firstCompletedAt, remote.firstCompletedAt),
				lastCompletedAt = maxOf(local.lastCompletedAt, remote.lastCompletedAt),
			)
		}
		keys.remove(key)
		local.copy(priorKeys = keys.joinToString(","))
	}
}
