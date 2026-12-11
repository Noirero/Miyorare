package org.koitharu.kotatsu.details.ui

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.forContent

internal enum class PrivateContentState { UNKNOWN, NORMAL, PRIVATE }

/** A completed lookup can still be UNKNOWN. Failure keeps the protected, unstyled renderer usable. */
internal data class DetailsMembership(
	val mangaId: Long?,
	val state: PrivateContentState = PrivateContentState.UNKNOWN,
	val pending: Boolean = true,
) {
	/** Null uses the existing loading presentation until the first eligible content has its material. */
	fun presentationStyle(
		detailsId: Long?,
		inScope: Boolean,
		applied: MangaDetailsVisualStyle?,
		alreadyPresented: Boolean,
	): MangaDetailsVisualStyle? {
		val classic = MangaDetailsVisualStyle.CLASSIC
		if (!inScope || applied == classic || detailsId == null) return classic
		if (mangaId != detailsId || pending) return if (alreadyPresented) classic else null
		if (applied == null && state == PrivateContentState.NORMAL) return null
		return (applied ?: classic).forContent(isNormal = state == PrivateContentState.NORMAL, isManga = inScope)
	}
}

// Identity rather than ID equality prevents a retired request from authorizing a later subject.
private class MembershipSubject(val id: Long?)

/**
 * Overlap the fresh membership lookup with Details initialization. The navigation ID is only a
 * lookup hint, never admission evidence. Keep observing database invalidations for this Activity.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun <T> startDetailsMembershipResolution(
	scope: CoroutineScope,
	navigationId: Long?,
	invalidations: Flow<*>,
	resolvePrivateOnly: suspend (Long) -> Boolean?,
	details: () -> StateFlow<T>,
	detailsId: (T) -> Long?,
	lookupDispatcher: CoroutineDispatcher = Dispatchers.Default,
): StateFlow<DetailsMembership> {
	val initial = MembershipSubject(navigationId)
	val subjects = MutableStateFlow(initial)
	val resolved = combine(subjects, invalidations) { subject, _ -> subject }
		.transformLatest { subject ->
			emit(subject to DetailsMembership(subject.id))
			val id = subject.id ?: return@transformLatest
			val state = when (resolvePrivateOnly(id)) {
				true -> PrivateContentState.PRIVATE
				false -> PrivateContentState.NORMAL
				null -> PrivateContentState.UNKNOWN
			}
			emit(subject to DetailsMembership(id, state, pending = false))
		}
		.distinctUntilChanged()
		.stateIn(scope + lookupDispatcher, SharingStarted.Eagerly, initial to DetailsMembership(navigationId))

	// Only access the ViewModel after scheduling the lookup. Bind publication to its actual ID.
	val actual = details()
	var hasBoundSubject = false
	fun bind(id: Long?): MembershipSubject? {
		if (id == null && !hasBoundSubject) return null
		hasBoundSubject = true
		val current = subjects.value
		return if (current.id == id) current else MembershipSubject(id).also { subjects.value = it }
	}
	fun matched(subject: MembershipSubject?, result: Pair<MembershipSubject, DetailsMembership>): DetailsMembership =
		if (subject != null && subject === result.first) result.second else DetailsMembership(subject?.id)

	val initialSubject = bind(detailsId(actual.value))
	return combine(actual.map(detailsId).distinctUntilChanged().map(::bind), resolved, ::matched)
		.stateIn(scope, SharingStarted.Eagerly, matched(initialSubject, resolved.value))
}
