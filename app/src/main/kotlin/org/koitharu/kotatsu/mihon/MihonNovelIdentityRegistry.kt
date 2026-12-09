package org.koitharu.kotatsu.mihon

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Identity metadata only; never an authorization or source availability decision. */
internal data class MihonNovelIdentitySnapshot(
	val knownNovelIds: Set<Long> = emptySet(),
	val conflictingIds: Set<Long> = emptySet(),
	val liveConflictTypes: Map<Long, Boolean> = emptyMap(),
	val unclassifiedIds: Set<Long> = emptySet(),
)

internal class MihonNovelIdentityRegistry(initialIds: Set<Long> = emptySet()) {
	@Volatile
	private var prepared = MihonNovelIdentitySnapshot(knownNovelIds = initialIds.toSet())
	private val _state = MutableStateFlow(prepared)
	val state: StateFlow<MihonNovelIdentitySnapshot> = _state.asStateFlow()
	private val observedMangaIds = mutableSetOf<Long>()

	fun contains(sourceId: Long): Boolean = sourceId in prepared.knownNovelIds

	// Search consumes the existing published identity, without changing classification authority.
	@Synchronized
	fun publishIfCurrent(snapshot: MihonNovelIdentitySnapshot, block: () -> Unit): Boolean {
		if (_state.value !== snapshot || prepared != snapshot) return false
		block()
		return true
	}

	/** Seed before source resolution starts, without loading extensions. */
	@Synchronized
	fun restore(ids: Set<Long>) {
		prepared = prepared.copy(knownNovelIds = prepared.knownNovelIds + ids)
		_state.value = prepared
	}

	/** Called inside the runtime scan lock, before the new source maps are published. */
	@Synchronized
	fun prepare(
		observations: List<Pair<Long, Boolean>>,
		liveTypes: Map<Long, Boolean>,
		unclassifiedIds: Set<Long> = emptySet(),
		persist: (Set<Long>) -> Unit,
	) {
		val novelIds = observations.filter { it.second }.mapTo(HashSet()) { it.first }
		val mangaIds = observations.filterNot { it.second }.mapTo(HashSet()) { it.first }
		val conflicts = prepared.conflictingIds +
			(mangaIds intersect prepared.knownNovelIds) +
			(novelIds intersect mangaIds) +
			(novelIds intersect observedMangaIds)
		// Do not invent historical identity for an ambiguous ID. Existing live precedence is
		// unchanged; the conflict remains visible for an explicit disposition.
		val known = prepared.knownNovelIds + (novelIds - conflicts - unclassifiedIds)
		if (known != prepared.knownNovelIds) persist(known)
		observedMangaIds += mangaIds
		prepared = MihonNovelIdentitySnapshot(
			known, conflicts, liveTypes.filterKeys { it in conflicts && it !in unclassifiedIds }, unclassifiedIds.toSet(),
		)
	}

	/** Emit the identity change only after the runtime has installed the matching source maps. */
	@Synchronized
	fun publish(): Int {
		val newConflicts = (prepared.conflictingIds - _state.value.conflictingIds).size
		_state.value = prepared
		return newConflicts
	}
}
