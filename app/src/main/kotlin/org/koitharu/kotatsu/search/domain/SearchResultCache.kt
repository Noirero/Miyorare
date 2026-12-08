package org.koitharu.kotatsu.search.domain

import android.content.SharedPreferences
import android.os.SystemClock
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.util.WeakHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SearchResultCache @Inject constructor(settings: AppSettings) {

	private val store = SearchCacheStore<String, SearchResults>(SystemClock::elapsedRealtime) {
		settings.isNsfwContentDisabled
	}
	// SharedPreferences holds weak listener references. Keep this for the singleton lifetime.
	private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
		if (key == null || key == AppSettings.KEY_DISABLE_NSFW) store.policyChanged()
	}

	init {
		settings.subscribe(listener)
		synchronized(mutationLock) {
			stores[this] = Unit
			repeat(mutations) { store.beginPolicyMutation() }
		}
	}

	internal val policies = store.policies
	internal fun capturePolicy(): SearchCachePolicy = store.capture()
	internal fun isCurrent(policy: SearchCachePolicy): Boolean = store.isCurrent(policy)
	internal fun publishIfCurrent(policy: SearchCachePolicy, block: () -> Unit): Boolean = store.publishIfCurrent(policy, block)

	internal fun get(source: MangaSource, query: String, kind: SearchKind, policy: SearchCachePolicy, revision: Long): SearchResults? =
		store.get(key(source, query, kind, revision), policy)

	internal fun putIfCurrent(
		source: MangaSource,
		query: String,
		kind: SearchKind,
		policy: SearchCachePolicy,
		revision: Long,
		result: SearchResults,
		active: () -> Boolean,
	): Boolean {
		if (result.manga.isEmpty() || result.localTargets.isNotEmpty()) return false
		return store.putIfCurrent(key(source, query, kind, revision), policy, result, active)
	}

	companion object {
		private val mutationLock = Any()
		private val stores = WeakHashMap<SearchResultCache, Unit>()
		private var mutations = 0

		/** Bracket the real preference write without holding the cache monitor during callbacks. */
		internal fun mutatePolicy(block: () -> Unit) {
			synchronized(mutationLock) {
				mutations += 1
				stores.keys.toList().forEach { it.store.beginPolicyMutation() }
			}
			try {
				block()
			} finally {
				synchronized(mutationLock) {
					mutations -= 1
					stores.keys.toList().forEach { it.store.endPolicyMutation() }
				}
			}
		}
	}

	private fun key(source: MangaSource, query: String, kind: SearchKind, revision: Long): String =
		"${source.name}\n$revision\n${kind.name}\n${query.trim().lowercase()}"
}
