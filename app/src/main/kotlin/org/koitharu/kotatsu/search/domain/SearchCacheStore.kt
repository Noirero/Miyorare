package org.koitharu.kotatsu.search.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class SearchCachePolicy(val nsfwDisabled: Boolean, val generation: Long, val mutations: Int = 0)

/**
 * The same monitor protects observed policy invalidation, lookup and commit.
 * A policy value alone is not sufficient: A -> B -> A retires old work.
 */
internal class SearchCacheStore<K, V>(
	private val clock: () -> Long,
	private val readPolicy: () -> Boolean,
) {
	private data class Entry<V>(val createdAt: Long, val value: V)

	private val entries = LinkedHashMap<K, Entry<V>>(96, 0.75f, true)
	private val policyState = MutableStateFlow(SearchCachePolicy(readPolicy(), 0))
	val policies: StateFlow<SearchCachePolicy> = policyState.asStateFlow()

	private fun synchronizePolicy(): SearchCachePolicy {
		val disabled = readPolicy()
		if (disabled != policyState.value.nsfwDisabled) advancePolicy(disabled)
		return policyState.value
	}

	private fun advancePolicy(disabled: Boolean, mutations: Int = policyState.value.mutations) {
		entries.clear()
		policyState.value = SearchCachePolicy(disabled, policyState.value.generation + 1, mutations)
	}

	@Synchronized
	fun policyChanged() {
		// Each owning preference notification retires earlier captures, even if the latest
		// read already equals the stored value (for example a queued ABA notification).
		advancePolicy(readPolicy())
	}

	@Synchronized
	fun beginPolicyMutation() {
		advancePolicy(readPolicy(), policyState.value.mutations + 1)
	}

	@Synchronized
	fun endPolicyMutation() {
		check(policyState.value.mutations > 0)
		advancePolicy(readPolicy(), policyState.value.mutations - 1)
	}

	@Synchronized
	fun capture(): SearchCachePolicy = synchronizePolicy()

	@Synchronized
	fun isCurrent(policy: SearchCachePolicy): Boolean = policy.mutations == 0 && synchronizePolicy() == policy

	@Synchronized
	fun publishIfCurrent(policy: SearchCachePolicy, block: () -> Unit): Boolean {
		if (!isCurrent(policy)) return false
		block()
		return true
	}

	@Synchronized
	fun get(key: K, policy: SearchCachePolicy): V? {
		if (!isCurrent(policy)) return null
		val entry = entries[key] ?: return null
		if (clock() - entry.createdAt > 90_000L) {
			entries.remove(key)
			return null
		}
		return entry.value
	}

	@Synchronized
	fun putIfCurrent(key: K, policy: SearchCachePolicy, value: V, active: () -> Boolean): Boolean {
		if (!isCurrent(policy) || !active()) return false
		entries[key] = Entry(clock(), value)
		while (entries.size > 96) entries.remove(entries.entries.first().key)
		return true
	}
}
