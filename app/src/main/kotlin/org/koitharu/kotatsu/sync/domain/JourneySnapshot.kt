package org.koitharu.kotatsu.sync.domain

import org.koitharu.kotatsu.sync.data.model.SyncSnapshot

/** A damaged v6 file can contribute valid sections, but cannot be replaced or deleted. */
internal fun SyncSnapshot.canReplace(): Boolean = schemaVersion in SyncSnapshot.FEED_SCHEMA_VERSION..SyncSnapshot.SCHEMA_VERSION &&
	normalJourneyOnly() === this && normalFeedOnly() === this

internal fun List<SyncSnapshot>.readableSnapshots(): List<SyncSnapshot> =
	filter { it.schemaVersion in SyncSnapshot.FEED_SCHEMA_VERSION..SyncSnapshot.SCHEMA_VERSION }
		.ifEmpty { filter { it.schemaVersion == 6 }.ifEmpty { this } }

/** Strip unknown origins before combining duplicate files, including when Statistics is disabled.
 * Returning the same instance means this file is eligible for replacement, never a legacy archive.
 */
internal fun SyncSnapshot.normalJourneyOnly(
	privateOnly: Set<Long> = emptySet(),
	privateCache: Set<Long> = emptySet(),
): SyncSnapshot {
	if (schemaVersion < 6) return copy(readerJourney = emptyList(), readerAchievements = emptyList(), stats = emptyList())
	val chapters = readerJourney.filter {
		it.verifiedNormal && it.isValid() && it.mangaId !in privateOnly && it.mangaId !in privateCache
	}
	val achievements = readerAchievements.filter { it.canShare() }
	val sessions = stats.filter { it.verifiedNormal && it.mangaId !in privateOnly }
	return if (chapters.size == readerJourney.size && achievements.size == readerAchievements.size &&
		sessions.size == stats.size
	) this else copy(readerJourney = chapters, readerAchievements = achievements, stats = sessions)
}
