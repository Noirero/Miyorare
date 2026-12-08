package org.koitharu.kotatsu.lnreader

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koitharu.kotatsu.lnreader.model.LnMangaSource

/** The LN owner records runtime replacement independently of MangaSource logical equality. */
internal class LnSearchCatalog(private val readHidden: () -> Set<String>) {
	data class Ticket(val source: LnMangaSource, val generation: Long)

	private val revisionState = MutableStateFlow(0L)
	val revision = revisionState.asStateFlow()
	private var installed = emptyList<LnMangaSource>()
	private var eligible = emptyMap<String, Ticket>()
	private var hidden = readHidden().toSet()
	private val blocked = HashSet<String>()

	// All callers hold this monitor. Unaffected tickets survive a catalog update.
	private fun reconcile(force: Set<String> = emptySet()) {
		val generation = revisionState.value + 1
		val next = installed.filterNot { it.pluginId in hidden || it.pluginId in blocked }
			.associate { source ->
				val previous = eligible[source.pluginId]
				source.pluginId to if (previous != null && previous.source === source && source.pluginId !in force) {
					previous
				} else {
					Ticket(source, generation)
				}
			}
		if (next != eligible) {
			eligible = next
			revisionState.value = generation
		}
	}

	private fun syncHidden(): Boolean {
		val current = readHidden().toSet()
		if (current == hidden) return false
		hidden = current
		reconcile()
		return true
	}

	@Synchronized
	fun hiddenChanged() {
		// A delayed notification may observe the same value after ABA. Retire captures
		// conservatively when the affected identity cannot be recovered from the notification.
		if (!syncHidden()) reconcile(eligible.keys)
	}

	@Synchronized
	fun retire(pluginId: String) {
		blocked.add(pluginId)
		syncHidden()
		reconcile()
	}

	@Synchronized
	fun publish(sources: List<LnMangaSource>, completedPlugin: String? = null) {
		val previous = installed.associateBy { it.pluginId }
		installed = sources.map { source ->
			previous[source.pluginId]?.takeIf { it.plugin == source.plugin && source.pluginId != completedPlugin } ?: source
		}
		completedPlugin?.let(blocked::remove)
		hidden = readHidden().toSet()
		reconcile()
	}

	@Synchronized
	fun allSources(): List<LnMangaSource> = installed

	@Synchronized
	fun eligibleSources(): List<LnMangaSource> {
		syncHidden()
		return eligible.values.map { it.source }
	}

	@Synchronized
	fun capture(pluginId: String): Ticket? {
		syncHidden()
		return eligible[pluginId]
	}

	@Synchronized
	fun isCurrent(ticket: Ticket): Boolean = capture(ticket.source.pluginId) === ticket

	@Synchronized
	fun publishIfCurrent(ticket: Ticket, block: () -> Unit): Boolean {
		if (!isCurrent(ticket)) return false
		block()
		return true
	}

	@Synchronized
	fun captureRevision(): Long {
		syncHidden()
		return revisionState.value
	}

	@Synchronized
	fun publishIfRevisionCurrent(revision: Long, block: () -> Unit): Boolean {
		if (captureRevision() != revision) return false
		block()
		return true
	}
}
