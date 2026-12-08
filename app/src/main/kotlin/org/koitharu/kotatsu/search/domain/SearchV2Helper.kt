package org.koitharu.kotatsu.search.domain

import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.util.ext.contains
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.kotatsu.model.KotatsuMangaSource
import org.koitharu.kotatsu.kotatsu.runtime.KotatsuRuntimeManager
import org.koitharu.kotatsu.lnreader.LnPluginManager
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.almostEquals
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.tsuki.TsukiPluginManager
import org.koitharu.kotatsu.tsuki.model.TsukiSourceIdentity

private const val MATCH_THRESHOLD_DEFAULT = 0.2f

class SearchV2Helper @AssistedInject constructor(
	@Assisted private val source: MangaSource,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val dataRepository: MangaDataRepository,
	private val cache: SearchResultCache,
	private val localRepository: LocalMangaRepository,
	private val lnPluginManager: LnPluginManager,
	private val kotatsuRuntimeManager: KotatsuRuntimeManager,
	private val tsukiPluginManager: TsukiPluginManager,
	private val mihonExtensionManager: MihonExtensionManager,
) {

	suspend operator fun invoke(query: String, kind: SearchKind): SearchResults? =
		search(query, kind, null, 0)

	internal suspend fun searchForMigration(query: String, kind: SearchKind): SearchResults? =
		search(query, kind, null, 0, allowHiddenOfficial = true)

	internal suspend fun searchOwned(query: String, kind: SearchKind, owner: SearchExecutionOwner, epoch: Long,
		novelScope: Boolean? = null): SearchResults? =
		search(query, kind, owner, epoch, novelScope = novelScope)

	private suspend fun search(query: String, kind: SearchKind, owner: SearchExecutionOwner?, epoch: Long, allowHiddenOfficial: Boolean = false, novelScope: Boolean? = null): SearchResults? {
		val job = currentCoroutineContext()[Job]
		val policy = cache.capturePolicy()
		fun active(): Boolean = job?.isActive != false && (owner == null || owner.isCurrent(epoch))
		if (!active()) return null
		val lnTicket = if (source.name.startsWith("LN_")) {
			lnPluginManager.captureSearchSource(source.name.removePrefix("LN_")) ?: return null
		} else null
		val kotatsuTicket = if (source.name.startsWith(KotatsuMangaSource.PREFIX)) {
			val key = KotatsuMangaSource.sourceKeyOf(source.name) ?: return null
			kotatsuRuntimeManager.captureSearchSource(key) ?: return null
		} else null
		val tsukiTicket = if (source.name.startsWith(TsukiSourceIdentity.PREFIX)) {
			tsukiPluginManager.captureSearchSource(source.name, allowHiddenOfficial) ?: return null
		} else null
		val mihonTicket = if (source.name.startsWith("MIHON_")) {
			mihonExtensionManager.captureSearchSource(source.name) ?: return null
		} else null
		val actualSource = lnTicket?.source ?: kotatsuTicket?.source ?: tsukiTicket?.source ?: mihonTicket?.source ?: source
		val revision = lnTicket?.generation ?: kotatsuTicket?.generation ?: tsukiTicket?.generation ?: mihonTicket?.generation ?: 0L
		fun revisionCurrent() = (lnTicket == null || lnPluginManager.isSearchSourceCurrent(lnTicket)) &&
			(kotatsuTicket == null || kotatsuRuntimeManager.isSearchSourceCurrent(kotatsuTicket)) &&
			(tsukiTicket == null || tsukiPluginManager.isSearchSourceCurrent(tsukiTicket)) &&
			(mihonTicket == null || mihonExtensionManager.isSearchSourceCurrent(mihonTicket))
		fun withCurrentRevision(block: () -> Unit): Boolean = when {
			lnTicket != null -> lnPluginManager.publishIfSearchSourceCurrent(lnTicket, block)
			kotatsuTicket != null -> kotatsuRuntimeManager.publishIfSearchSourceCurrent(kotatsuTicket, block)
			tsukiTicket != null -> tsukiPluginManager.publishIfSearchSourceCurrent(tsukiTicket, block)
			mihonTicket != null -> mihonExtensionManager.publishIfSearchSourceCurrent(mihonTicket, block)
			else -> { block(); true }
		}
		fun valid() = active() && revisionCurrent() && cache.isCurrent(policy)
		if (!valid() || (policy.nsfwDisabled && actualSource.isNsfw())) return null
		val isLocal = actualSource == LocalMangaSource
		if (!isLocal) {
			var cached: SearchResults? = null
			if (!withCurrentRevision { cached = cache.get(actualSource, query, kind, policy, revision) }) return null
			cached?.let { return it.takeIf { valid() } }
		}

		val parsed = parseSearchQuery(query)
		val effectiveKind = if (parsed.author != null) SearchKind.AUTHOR else kind
		val repository = mangaRepositoryFactory.createForSearch(actualSource)
		if (!valid()) return null
		val listFilter = repository.getFilter(parsed.text, effectiveKind)
		val sortOrder = repository.getSortOrder(effectiveKind)
		if (listFilter == null) {
			return if (owner != null && !isLocal && valid()) {
				SearchResults(MangaListFilter(query = parsed.text), sortOrder, emptyList())
			} else null
		}
		val localTargets = when {
			!isLocal -> emptyList()
			novelScope == null -> localRepository.getNormalSearchTargets(0, sortOrder, listFilter)
			else -> localRepository.getNormalSearchPrefix(sortOrder, listFilter, novelScope, 1) { candidates ->
				val matches = candidates.map { it.manga }.toMutableList()
				matches.postFilter(parsed, effectiveKind, policy.nsfwDisabled)
				val ids = matches.mapTo(HashSet()) { it.id }
				candidates.filter { it.manga.id in ids }
			}.first
		}
		if (!valid()) return null
		val list = if (isLocal) localTargets.map { it.manga } else repository.getList(0, sortOrder, listFilter)
		if (list.isEmpty()) {
			// Only the owned session distinguishes a completed empty result from rejection.
			return if (owner != null && !isLocal && valid()) SearchResults(listFilter, sortOrder, emptyList()) else null
		}
		val result = list.toMutableList()
		result.postFilter(parsed, effectiveKind, policy.nsfwDisabled)
		result.sortByRelevance(parsed.text, effectiveKind)
		if (result.isEmpty()) {
			return if (owner != null && !isLocal && valid()) SearchResults(listFilter, sortOrder, emptyList()) else null
		}
		val matchedIds = if (isLocal) result.mapTo(HashSet()) { it.id } else emptySet()
		val value = SearchResults(
			listFilter = listFilter, sortOrder = sortOrder, manga = result,
			localTargets = localTargets.filter { it.manga.id in matchedIds },
		)
		if (!valid()) return null
		if (isLocal) return value

		// Lock ordering is execution owner -> provider revision -> cache. The cache never calls into an owner.
		// Retiring this session and invalidating a policy serialize with the corresponding
		// commit; neither a cancelled child nor an older policy may extend the entry TTL.
		var committed = false
		val commit = {
			withCurrentRevision {
				committed = cache.putIfCurrent(actualSource, query, kind, policy, revision, value) { job?.isActive != false }
			}
			Unit
		}
		if (owner == null) commit() else owner.publish(epoch, commit)
		return value.takeIf { committed && valid() }
	}

	internal suspend fun normalLocalPrefix(query: String, kind: SearchKind, filter: MangaListFilter,
		order: SortOrder?, novelScope: Boolean, pages: Int): Pair<List<LocalManga>, Boolean> {
		check(source == LocalMangaSource)
		val parsed = parseSearchQuery(query)
		val effectiveKind = if (parsed.author != null) SearchKind.AUTHOR else kind
		val policy = cache.capturePolicy()
		return localRepository.getNormalSearchPrefix(order, filter, novelScope, pages) { candidates ->
			val matches = candidates.map { it.manga }.toMutableList()
			matches.postFilter(parsed, effectiveKind, policy.nsfwDisabled)
			val ids = matches.mapTo(HashSet()) { it.id }
			// Preserve the requested owning sort; filter before choosing the page prefix.
			candidates.filter { it.manga.id in ids }
		}
	}

	/** Recheck the same physical targets, not a fresh alias resolution by logical manga ID. */
	internal suspend fun revalidateLocalResultIds(result: SearchResults, candidateIds: Set<Long>): Set<Long> =
		revalidateLocalTargetIds(result.localTargets.filter { it.manga.id in candidateIds })

	internal suspend fun revalidateLocalTargetIds(targets: Collection<LocalManga>): Set<Long> {
		check(source == LocalMangaSource)
		return localRepository.revalidateNormalSearchTargets(targets).mapTo(HashSet()) { it.manga.id }
	}

	private suspend fun MangaRepository.getFilter(query: String, kind: SearchKind): MangaListFilter? = when (kind) {
		SearchKind.SIMPLE,
		SearchKind.TITLE -> if (filterCapabilities.isSearchSupported) {
			MangaListFilter(query = query)
		} else {
			null
		}

		SearchKind.AUTHOR -> if (filterCapabilities.isAuthorSearchSupported) {
			MangaListFilter(author = query)
		} else if (filterCapabilities.isSearchSupported) {
			MangaListFilter(query = query)
		} else {
			null
		}

		SearchKind.TAG -> {
			val tags = this@SearchV2Helper.dataRepository.findTags(this.source) + runCatchingCancellable {
				this@getFilter.getFilterOptions().availableTags
			}.onFailure { e ->
				e.printStackTraceDebug()
			}.getOrDefault(emptySet())
			val tag = tags.find { x -> x.title.equals(query, ignoreCase = true) }
			if (tag != null) MangaListFilter(tags = setOf(tag)) else null
		}
	}

	private fun MutableList<Manga>.postFilter(parsed: ParsedSearchQuery, kind: SearchKind, nsfwDisabled: Boolean) {
		if (nsfwDisabled) {
			removeAll { it.isNsfw() }
		}
		when (kind) {
			SearchKind.TITLE -> retainAll { manga -> manga.matches(parsed.text, MATCH_THRESHOLD_DEFAULT) }
			SearchKind.AUTHOR -> retainAll { manga ->
				manga.authors.isEmpty() || manga.authors.contains(parsed.text, ignoreCase = true)
			}
			SearchKind.SIMPLE,
			SearchKind.TAG -> Unit
		}
		parsed.exactPhrase?.let { phrase ->
			retainAll { manga -> manga.containsSearchText(phrase) }
		}
		if (parsed.excludes.isNotEmpty()) {
			removeAll { manga -> parsed.excludes.any { excluded -> manga.containsSearchText(excluded) } }
		}
	}

	private fun MutableList<Manga>.sortByRelevance(query: String, kind: SearchKind) {
		when (kind) {
			SearchKind.SIMPLE,
			SearchKind.TITLE -> sortBy { manga ->
				sequenceOf(manga.title).plus(manga.altTitles.asSequence())
					.minOfOrNull { it.levenshteinDistance(query) } ?: Int.MAX_VALUE
			}
			SearchKind.AUTHOR -> sortByDescending { manga -> manga.authors.contains(query, ignoreCase = true) }
			SearchKind.TAG -> sortByDescending { manga ->
				manga.tags.any { tag -> tag.title.equals(query, ignoreCase = true) }
			}
		}
	}

	private fun MangaRepository.getSortOrder(kind: SearchKind): SortOrder {
		val preferred = when (kind) {
			SearchKind.SIMPLE,
			SearchKind.TITLE,
			SearchKind.AUTHOR -> SortOrder.RELEVANCE
			SearchKind.TAG -> SortOrder.POPULARITY
		}
		return if (preferred in sortOrders) preferred else defaultSortOrder
	}

	private fun Manga.matches(query: String, threshold: Float): Boolean {
		return sequenceOf(title).plus(altTitles.asSequence()).any { title ->
			matchesTitles(title, query, threshold)
		}
	}

	private fun Manga.containsSearchText(text: String): Boolean {
		if (title.contains(text, ignoreCase = true)) return true
		if (altTitles.any { it.contains(text, ignoreCase = true) }) return true
		if (authors.any { it.contains(text, ignoreCase = true) }) return true
		return false
	}

	private fun matchesTitles(a: String?, b: String?, threshold: Float): Boolean {
		return !a.isNullOrEmpty() && !b.isNullOrEmpty() && a.almostEquals(b, threshold)
	}

	@AssistedFactory
	interface Factory {
		fun create(source: MangaSource): SearchV2Helper
	}
}
