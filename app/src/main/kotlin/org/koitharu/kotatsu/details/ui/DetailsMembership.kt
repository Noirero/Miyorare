package org.koitharu.kotatsu.details.ui

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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

// A new object for each subject prevents an old A lookup from admitting a later A entry.
private class MembershipSubject(val id: Long?) {
	var result = DetailsMembership(id)
}

/**
 * Overlap the fresh membership lookup with Details initialization. The navigation ID is only a
 * lookup hint, never admission evidence. Keep observing database invalidations for this Activity.
 */
internal fun <T> startDetailsMembershipResolution(
	scope: CoroutineScope,
	navigationId: Long?,
	invalidations: Flow<*>,
	resolvePrivateOnly: suspend (Long) -> Boolean?,
	details: () -> StateFlow<T>,
	detailsId: (T) -> Long?,
	lookupDispatcher: CoroutineDispatcher = Dispatchers.Default,
): StateFlow<DetailsMembership> {
	val subjects = MutableStateFlow(MembershipSubject(navigationId))
	val visible = MutableStateFlow(DetailsMembership(null))
	val lock = Any()
	var bound: MembershipSubject? = null
	var actualState: StateFlow<T>? = null

	// Called under lock. Only the actual Details ID can bind a lookup.
	fun bind(id: Long?) {
		if (id != null || bound != null) {
			val current = subjects.value
			if (bound === current && current.id == id) return
			val next = if (current.id == id) current else MembershipSubject(id)
			bound = next
			visible.value = next.result
			subjects.value = next
		}
	}

	fun publish(subject: MembershipSubject, result: DetailsMembership) = synchronized(lock) {
		actualState?.let { bind(detailsId(it.value)) }
		if (subjects.value === subject) {
			subject.result = result
			if (bound === subject) visible.value = result
		}
	}

	scope.launch(lookupDispatcher) {
		combine(subjects, invalidations) { subject, _ -> subject }.collectLatest { subject ->
			publish(subject, DetailsMembership(subject.id))
			val id = subject.id ?: return@collectLatest
			val state = when (resolvePrivateOnly(id)) {
				true -> PrivateContentState.PRIVATE
				false -> PrivateContentState.NORMAL
				null -> PrivateContentState.UNKNOWN
			}
			currentCoroutineContext().ensureActive()
			publish(subject, DetailsMembership(id, state, pending = false))
		}
	}

	val actual = details()
	synchronized(lock) {
		actualState = actual
		bind(detailsId(actual.value))
	}
	scope.launch {
		actual.map(detailsId).distinctUntilChanged().collect { observed ->
			synchronized(lock) {
				val latest = detailsId(actual.value)
				if (observed != latest) bind(null) // Retire the token even if the ID changed back.
				bind(latest)
			}
		}
	}
	return visible.asStateFlow()
}
