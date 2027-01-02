package org.koitharu.kotatsu.scrobbling.common.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import okhttp3.Interceptor
import okhttp3.Request
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.core.db.MangaDatabase
import java.io.IOException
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

internal class TrackerAccountRequest(val accountId: Long) : AbstractCoroutineContextElement(Key) {
	companion object Key : CoroutineContext.Key<TrackerAccountRequest>
}

internal suspend fun Request.Builder.bindTrackerAccount(): Request.Builder {
	val context = currentCoroutineContext()
	val account = context[TrackerAccountRequest] ?: context[TrackerScoreWrite]?.let { TrackerAccountRequest(it.accountId) }
	if (account == null) return this
	return cacheControl(CommonHeaders.CACHE_CONTROL_NO_STORE).tag(TrackerAccountRequest::class.java, account)
}

/** Validate the actual header on every network attempt, including authentication retries. */
internal fun trackerAccountInterceptor(storage: ScrobblerStorage) = Interceptor { chain ->
	val request = chain.request()
	val binding = request.tag(TrackerAccountRequest::class.java)
	if (binding != null && !storage.matchesAuthorization(binding.accountId, request.header(CommonHeaders.AUTHORIZATION))) {
		throw IOException("Tracker account changed")
	}
	chain.proceed(request)
}

internal suspend fun MangaDatabase.requireTrackerScoreWrite(service: Int, mangaId: Long, rateId: Int) {
	val edit = currentCoroutineContext()[TrackerScoreWrite]
	val current = getScrobblingDao().findAll(mangaId).singleOrNull { it.scrobbler == service }
	if (edit == null || current == null || !edit.link.matchesLink(current) || current.id != rateId ||
		current.scoreAccountId != edit.accountId || current.scoreUpdatedAt >= edit.startedAt ||
		getPrivateFavouritesDao().isPrivateOnly(mangaId) || !edit.accountIsCurrent()
	) throw CancellationException("Tracker score authority changed")
}
