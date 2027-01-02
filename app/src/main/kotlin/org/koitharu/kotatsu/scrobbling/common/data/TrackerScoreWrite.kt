package org.koitharu.kotatsu.scrobbling.common.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** A confirmed Normal link and account, captured for this one score edit. */
internal class TrackerScoreWrite(
	val link: ScrobblingEntity,
	val accountId: Long,
	val startedAt: Long,
	private val currentAccount: () -> Long?,
) : AbstractCoroutineContextElement(Key) {
	companion object Key : CoroutineContext.Key<TrackerScoreWrite>

	fun accountIsCurrent(): Boolean = currentAccount() == accountId
}

internal suspend fun MangaDatabase.requireTrackerScoreWrite(service: Int, mangaId: Long, rateId: Int) {
	val edit = currentCoroutineContext()[TrackerScoreWrite]
	val current = getScrobblingDao().findAll(mangaId).singleOrNull { it.scrobbler == service }
	if (edit == null || current == null || !edit.link.matchesLink(current) || current.id != rateId ||
		current.scoreAccountId != edit.accountId || current.scoreUpdatedAt >= edit.startedAt ||
		getPrivateFavouritesDao().isPrivateOnly(mangaId) || !edit.accountIsCurrent()
	) throw CancellationException("Tracker score authority changed")
}
