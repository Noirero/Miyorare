package org.koitharu.kotatsu.favourites.ui.list

import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType

/** A cached card projection is reusable only within this exact library presentation scope. */
internal data class CardMetadataContext(
    val space: FavouriteSpace,
    val categoryId: Long,
    val selectedCategoryIds: List<Long>?,
    val contentType: FavouriteContentType,
    val progressMode: ProgressIndicatorMode,
    val includeUnread: Boolean,
    val includeDownloaded: Boolean,
    val similarTitleScan: Boolean,
)

/** Revision is deliberately not a presentation eligibility criterion: old valid metadata can display during refresh. */
internal fun reusableCardMetadataIds(
    cachedContext: CardMetadataContext?,
    requestedContext: CardMetadataContext,
    cachedIds: Collection<Long>,
    requestedIds: Collection<Long>,
    cachedNovelIds: Set<Long>,
    requestedNovelIds: Set<Long>,
): Set<Long> {
    if (cachedContext != requestedContext) return emptySet()
    val available = cachedIds.toHashSet()
    return requestedIds.filterTo(HashSet()) { id ->
        id in available && (id in cachedNovelIds) == (id in requestedNovelIds)
    }
}

/**
 * Distinct instances identify distinct requests even when visible IDs/context return to the
 * same metadata key (A -> B -> A). Do not use data-class equality for async ownership.
 */
internal class CardEnrichmentRequest<K>(val key: K)

internal data class CardRefresh(val queryIds: List<Long>, val replace: Set<Long>)

/** New IDs need data immediately. Retained IDs are rechecked once, when actually visible. */
internal fun cardRefresh(
    cached: List<Long>, requested: List<Long>, cachedNovels: Set<Long>, requestedNovels: Set<Long>,
    visible: List<Long>, deferred: Set<Long>,
): CardRefresh {
    if (cached.isEmpty()) return CardRefresh(requested, emptySet())
    val refresh = visible.filterTo(LinkedHashSet()) { it in deferred }
    if (cachedNovels == requestedNovels && (cached === requested ||
            (requested.size >= cached.size && requested.subList(0, cached.size) == cached))) {
        val deltaIds = requested.drop(cached.size)
        return CardRefresh(if (refresh.isEmpty()) deltaIds else deltaIds + refresh, refresh)
    }
    // Reordering, removals and changes between manga and novel must not revive obsolete values.
    val reusable = cached.filterTo(HashSet()) { (it in cachedNovels) == (it in requestedNovels) && it !in refresh }
    val retained = requested.filterTo(HashSet()) { it in reusable }
    return CardRefresh(requested.filterNot { it in retained }, cached.filterTo(HashSet()) { it !in retained })
}

internal fun updatedDownloads(previous: Set<Long>, current: Set<Long>, replace: Set<Long>): Set<Long> {
    if (replace.all { (it in previous) == (it in current) } && previous.containsAll(current)) return previous
    return previous.toMutableSet().apply { removeAll(replace); addAll(current) }
}

/** A cancelled or superseded asynchronous query cannot publish, even if it returned data. */
internal fun canPublishCardEnrichment(
    requestedRevision: Long,
    currentRevision: Long,
    stillPending: Boolean,
    jobActive: Boolean,
): Boolean = requestedRevision == currentRevision && stillPending && jobActive
