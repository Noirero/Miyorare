package org.koitharu.kotatsu.search.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory tickets from an executable source owner, independent of the source's logical equality.
 * Owner mutations retire affected tickets before changing eligibility or executable state. Publication
 * and cache commit run under this short monitor; the block must never acquire a provider mutation lock.
 */
internal class SourceRevisionCatalog<S> {
	data class Candidate<S>(val source: S, val runtimeIdentity: Any)

	class Ticket<S> internal constructor(
		val key: String,
		val source: S,
		val generation: Long,
		internal val runtimeIdentity: Any,
	)

	private val revisionState = MutableStateFlow(0L)
	val revision = revisionState.asStateFlow()
	private val tickets = LinkedHashMap<String, Ticket<S>>()

	@Synchronized
	fun reconcile(candidates: Map<String, Candidate<S>>) {
		val generation = revisionState.value + 1
		val next = candidates.mapValues { (key, candidate) ->
			tickets[key]?.takeIf { it.runtimeIdentity == candidate.runtimeIdentity }
				?: Ticket(key, candidate.source, generation, candidate.runtimeIdentity)
		}
		if (next != tickets) {
			tickets.clear()
			tickets.putAll(next)
			revisionState.value = generation
		}
	}

	@Synchronized
	fun retire(key: String) {
		if (key !in tickets) return
		tickets.remove(key)
		revisionState.value += 1
	}

	/** Lazy tracking does not change the provider epoch when eligibility is unchanged. */
	@Synchronized
	fun track(key: String, candidate: Candidate<S>): Ticket<S> {
		val old = tickets[key]
		if (old != null && old.runtimeIdentity == candidate.runtimeIdentity) return old
		if (old != null) revisionState.value += 1
		return Ticket(key, candidate.source, revisionState.value, candidate.runtimeIdentity).also {
			tickets[key] = it
		}
	}

	@Synchronized
	fun invalidateWhere(affected: (S) -> Boolean) {
		tickets.entries.removeAll { affected(it.value.source) }
		revisionState.value += 1
	}

	@Synchronized
	fun ownerChanged() { revisionState.value += 1 }

	@Synchronized
	fun retireAll() = reconcile(emptyMap())

	@Synchronized
	fun capture(key: String): Ticket<S>? = tickets[key]

	@Synchronized
	fun sources(): List<S> = tickets.values.map { it.source }

	@Synchronized
	fun isCurrent(ticket: Ticket<S>): Boolean = tickets[ticket.key] === ticket

	@Synchronized
	fun publishIfCurrent(ticket: Ticket<S>, block: () -> Unit): Boolean {
		if (!isCurrent(ticket)) return false
		block()
		return true
	}

	@Synchronized
	fun publishIfRevisionCurrent(revision: Long, block: () -> Unit): Boolean {
		if (revisionState.value != revision) return false
		block()
		return true
	}
}
