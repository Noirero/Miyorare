package org.koitharu.kotatsu.mihon

import org.koitharu.kotatsu.extensions.runtime.getExternalExtensionLangCode
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.search.domain.SourceRevisionCatalog
import java.util.Locale

/** Search eligibility is separate from the persisted identity registry and installed metadata. */
internal class MihonSearchCatalog(
	private val readHidden: () -> Set<String>,
	private val readDisabled: () -> Set<String>,
	private val readPrivateMode: () -> Boolean,
) {
	private val catalog = SourceRevisionCatalog<MihonMangaSource>()
	val revision = catalog.revision
	private var installed = emptyMap<String, SourceRevisionCatalog.Candidate<MihonMangaSource>>()
	private var loadedPrivateMode: Boolean? = null
	private var lastHidden: Set<String>? = null
	private var lastDisabled: Set<String>? = null

	@Synchronized
	fun invalidate() {
		installed = emptyMap()
		loadedPrivateMode = null
		lastHidden = null
		lastDisabled = null
		catalog.invalidateWhere { true }
	}

	@Synchronized
	fun publish(sources: Collection<MihonMangaSource>, privateMode: Boolean) {
		loadedPrivateMode = privateMode
		lastHidden = null
		lastDisabled = null
		installed = sources.associate { it.name to SourceRevisionCatalog.Candidate(it, Any()) }
		reconcile()
	}

	private fun normalized(language: String) =
		getExternalExtensionLangCode(language).ifBlank { "other" }.lowercase(Locale.ROOT)

	private fun reconcile() {
		if (loadedPrivateMode != readPrivateMode()) {
			invalidateIfLoaded()
			return
		}
		val hidden = readHidden()
		val disabled = readDisabled()
		if (hidden == lastHidden && disabled == lastDisabled) return
		lastHidden = hidden.toSet()
		lastDisabled = disabled.toSet()
		val languages = disabled.filter { it.startsWith("lang:") }
			.mapTo(HashSet()) { normalized(it.removePrefix("lang:")) }
		catalog.reconcile(installed.filterValues {
			val source = it.source
			source.pkgName !in hidden && source.sourceId.toString() !in disabled &&
				normalized(source.language) !in languages
		})
	}

	private fun invalidateIfLoaded() {
		if (loadedPrivateMode != null) invalidate()
	}

	@Synchronized
	fun policyChanged() = reconcile()

	@Synchronized
	fun mutateEligibility(block: () -> Unit) {
		reconcile()
		try { block() } finally { reconcile() }
	}

	@Synchronized
	fun capture(name: String): SourceRevisionCatalog.Ticket<MihonMangaSource>? {
		reconcile()
		val id = name.removePrefix("MIHON_").substringBefore(':').toLongOrNull() ?: return null
		return catalog.capture("MIHON_$id")
	}

	@Synchronized
	fun sources(): List<MihonMangaSource> {
		reconcile()
		return catalog.sources()
	}

	@Synchronized
	fun captureRevision(): Long {
		reconcile()
		return revision.value
	}

	@Synchronized
	fun isCurrent(ticket: SourceRevisionCatalog.Ticket<MihonMangaSource>): Boolean {
		reconcile()
		return catalog.isCurrent(ticket)
	}

	@Synchronized
	fun publishIfCurrent(ticket: SourceRevisionCatalog.Ticket<MihonMangaSource>, block: () -> Unit): Boolean {
		reconcile()
		return catalog.publishIfCurrent(ticket, block)
	}

	@Synchronized
	fun publishIfRevisionCurrent(revision: Long, block: () -> Unit): Boolean {
		reconcile()
		return catalog.publishIfRevisionCurrent(revision, block)
	}
}
