package org.koitharu.kotatsu.sync.domain

import org.koitharu.kotatsu.sync.data.model.SyncSnapshot

/** Strip unknown origins before combining duplicate files, including when Statistics is disabled.
 * Returning the same instance means this file is eligible for replacement, never a legacy archive.
 */
internal fun SyncSnapshot.normalJourneyOnly(privateOnly: Set<Long> = emptySet()): SyncSnapshot {
	if (schemaVersion < 6) return copy(readerJourney = emptyList(), readerAchievements = emptyList(), stats = emptyList())
	val chapters = readerJourney.filter { it.verifiedNormal && it.isValid() && it.mangaId !in privateOnly }
	val achievements = readerAchievements.filter { it.canShare() }
	val sessions = stats.filter { it.verifiedNormal && it.mangaId !in privateOnly }
	return if (chapters.size == readerJourney.size && achievements.size == readerAchievements.size &&
		sessions.size == stats.size
	) this else copy(readerJourney = chapters, readerAchievements = achievements, stats = sessions)
}
