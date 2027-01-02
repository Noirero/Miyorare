package org.koitharu.kotatsu.settings.sources.migration

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.alternatives.domain.*
import org.koitharu.kotatsu.alternatives.work.MigrationBatchScheduler
import org.koitharu.kotatsu.alternatives.work.MigrationBatchWork
import org.koitharu.kotatsu.alternatives.work.reconcileInterruptedSimpleMigration
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.core.db.entity.toMangaList
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

@HiltViewModel
class SourceMangaListViewModel @Inject constructor(
	private val savedStateHandle: SavedStateHandle,
	private val database: MangaDatabase,
	private val batchScheduler: MigrationBatchScheduler,
	private val yokaiSearch: YokaiStyleMigrationSearchUseCase,
	private val migrationPreferences: MigrationSessionPreferences,
	private val sourcesRepository: MangaSourcesRepository,
) : ViewModel() {

	// This screen lists the Normal migration library, including when a review opens with selected IDs.
	internal val migrationOrigin = org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess.normal

	val sourceTitle: String = savedStateHandle[SourceMangaListFragment.ARG_SOURCE_TITLE] ?: "Manga migration"
	private val sourceKeys: List<String> = savedStateHandle.get<Array<String>>(SourceMangaListFragment.ARG_SOURCE_KEYS)
		?.toList().orEmpty()
	private val preferredAction: MigrationBatchAction? = savedStateHandle.get<String>(SourceMangaListFragment.ARG_PREFERRED_ACTION)
		?.let { name -> MigrationBatchAction.entries.firstOrNull { it.name == name } }
	private val explicitMangaIds: List<Long> = savedStateHandle.get<LongArray>(SourceMangaListFragment.ARG_MANGA_IDS)
		?.toList().orEmpty()

	private val _state = MutableStateFlow(SourceMangaListState(
		preferredAction = preferredAction,
		filter = savedStateHandle.get<String>(FILTER)?.let { raw -> MigrationBatchStatus.entries.find { it.name == raw } },
		selectedSourceNames = migrationPreferences.selectedSourceNames,
		sourceStrategy = migrationPreferences.sourceStrategy,
		extraSearchParams = migrationPreferences.extraSearchParams.orEmpty(),
		skipSetup = migrationPreferences.skipSetup,
	))
	val state: StateFlow<SourceMangaListState> = _state.asStateFlow()

	private var loadJob: Job? = null
	private var sourceLoadJob: Job? = null
	private var autoStartConsumed = false

	fun toggleSelection(mangaId: Long) {
		_state.update { current ->
			current.copy(selectedIds = current.selectedIds.toMutableSet().apply { if (!add(mangaId)) remove(mangaId) })
		}
	}

	fun clearSelection() { _state.update { it.copy(selectedIds = emptySet()) } }

	fun selectAll() { _state.update { current -> current.copy(selectedIds = current.visibleManga.mapTo(linkedSetOf()) { it.id }) } }

	fun selectRange() {
		_state.update { current ->
			val visible = current.visibleManga
			val selectedIndices = visible.mapIndexedNotNull { index, manga -> index.takeIf { manga.id in current.selectedIds } }
			if (selectedIndices.size < 2) return@update current
			val range = selectedIndices.first()..selectedIndices.last()
			current.copy(selectedIds = current.selectedIds + range.map { visible[it].id })
		}
	}

	fun removeSelected() {
		val ids = state.value.selectedIds
		if (ids.isEmpty()) return
		viewModelScope.launch {
			withContext(Dispatchers.IO) {
				database.withTransaction {
					ids.forEach { mangaId ->
						database.getFavouritesDao().delete(mangaId)
						database.getHistoryDao().delete(mangaId, FavouriteSpace.NORMAL.dbValue)
					}
				}
			}
			clearSelection()
		}
	}

	fun setFilter(filter: MigrationBatchStatus?) {
		savedStateHandle[FILTER] = filter?.name
		_state.update { it.copy(filter = filter) }
	}

	fun toggleSource(sourceName: String) {
		val current = state.value
		if (current.batchBusy || current.scheduling || current.sourceSelectionLoading) return
		if (current.availableSources.none { it.name == sourceName }) return
		val next = current.selectedSourceNames.toMutableList()
		if (!next.remove(sourceName)) next += sourceName
		_state.update { it.copy(selectedSourceNames = next, failed = false) }
	}

	fun selectAllSources() {
		val current = state.value
		if (current.batchBusy || current.scheduling || current.sourceSelectionLoading) return
		_state.update { it.copy(selectedSourceNames = current.availableSources.map(MangaSource::name), failed = false) }
	}

	fun clearSources() {
		val current = state.value
		if (current.batchBusy || current.scheduling) return
		_state.update { it.copy(selectedSourceNames = emptyList(), failed = false) }
	}

	fun moveSource(sourceName: String, delta: Int) {
		val current = state.value
		if (current.batchBusy || current.scheduling || delta == 0) return
		val next = current.selectedSourceNames.toMutableList()
		val from = next.indexOf(sourceName)
		if (from < 0) return
		val to = (from + delta).coerceIn(0, next.lastIndex)
		if (from == to) return
		val value = next.removeAt(from)
		next.add(to, value)
		_state.update { it.copy(selectedSourceNames = next, failed = false) }
	}

	fun setSourceStrategy(strategy: MigrationSourceStrategy) {
		if (state.value.batchBusy || state.value.scheduling) return
		_state.update { it.copy(sourceStrategy = strategy, failed = false) }
	}

	fun setExtraSearchParams(value: String) {
		if (state.value.batchBusy || state.value.scheduling) return
		_state.update { it.copy(extraSearchParams = value, failed = false) }
	}

	fun setSkipSetup(value: Boolean) {
		if (state.value.batchBusy || state.value.scheduling) return
		_state.update { it.copy(skipSetup = value) }
	}

	fun searchAll() {
		val current = state.value
		if (current.scheduling || current.batchBusy || current.selectedSourceNames.isEmpty()) return
		val targetIds = current.selectedIds.takeIf { it.isNotEmpty() }
		val targets = current.manga.filter { targetIds == null || it.id in targetIds }
		if (targets.isEmpty()) return
		migrationPreferences.save(
			sources = current.selectedSourceNames,
			strategy = current.sourceStrategy,
			extraSearchParams = current.extraSearchParams,
			skipSetup = current.skipSetup,
		)
		val configKey = current.configKey
		enqueue(targets.map { manga ->
			MigrationBatchRequest(
				mangaId = manga.id,
				source = manga.source.name,
				action = MigrationBatchAction.CHECK,
				discoveryMode = MigrationBatchDiscoveryMode.YOKAI,
				selectedSourceNames = current.selectedSourceNames,
				sourceStrategy = current.sourceStrategy,
				extraSearchParams = current.extraSearchParams.trim().takeIf(String::isNotEmpty),
				configKey = configKey,
			)
		})
	}

	fun migrateReady() = executeReady(MigrationBatchAction.MIGRATE)

	fun copyReady() = executeReady(MigrationBatchAction.COPY)

	fun migrateOne(mangaId: Long) = executeReady(MigrationBatchAction.MIGRATE, mangaId)

	fun copyOne(mangaId: Long) = executeReady(MigrationBatchAction.COPY, mangaId)

	private fun executeReady(action: MigrationBatchAction, mangaId: Long? = null) {
		val current = state.value
		enqueue(MigrationBatchPolicy.readyRequests(
			manga = current.manga.filter { mangaId == null || it.id == mangaId },
			snapshots = current.batchItems,
			discoveryMode = MigrationBatchDiscoveryMode.YOKAI,
			configKey = current.configKey,
			action = action,
		))
	}

	fun skipOne(mangaId: Long) {
		val current = state.value
		if (current.batchBusy || current.scheduling) return
		val manga = current.manga.firstOrNull { it.id == mangaId } ?: return
		viewModelScope.launch {
			runCatchingCancellable {
				batchScheduler.markSkipped(mangaId = manga.id, source = manga.source.name, configKey = current.configKey)
			}.onSuccess { marked ->
				if (!marked) _state.update { it.copy(failed = true) }
			}.onFailure { _state.update { it.copy(failed = true) } }
		}
	}

	private fun enqueue(requests: List<MigrationBatchRequest>) {
		if (state.value.scheduling || state.value.batchBusy || requests.isEmpty()) return
		_state.update { it.copy(scheduling = true, failed = false) }
		viewModelScope.launch {
			runCatchingCancellable { batchScheduler.enqueue(requests, migrationOrigin) }
				.onSuccess { accepted -> _state.update { it.copy(scheduling = false, failed = !accepted, selectedIds = emptySet()) } }
				.onFailure { _state.update { it.copy(scheduling = false, failed = true) } }
		}
	}

	fun cancelBatch(confirmedBatch: String) {
		// Reject a stale UI confirmation instead of cancelling a replacement session.
		if (state.value.activeBatchName != confirmedBatch) return
		viewModelScope.launch {
			runCatchingCancellable { batchScheduler.cancel(confirmedBatch) }
				.onFailure { _state.update { it.copy(failed = true) } }
		}
	}

	fun retry() {
		when {
			state.value.sourceSelectionFailed -> reloadSearchSources()
			else -> refresh()
		}
	}

	fun reloadSearchSources() {
		val manga = state.value.manga
		if (manga.isEmpty()) return
		loadSearchSources(manga, force = true)
	}

	fun refresh() {
		if (loadJob?.isActive == true) {
			// Source-backed sessions already observe Room continuously. Explicit manga-id sessions use
			// a one-shot snapshot so they must be rebuilt on resume after a manual migration moved
			// library ownership away from the original id.
			if (explicitMangaIds.isEmpty()) return
			loadJob?.cancel()
		}
		loadJob = viewModelScope.launch {
			runCatchingCancellable {
				combine(
					mangaFlow(),
					batchScheduler.observe(),
					database.getPrivateFavouritesDao().observePrivateOnlyIds(),
				) { entities, works, privateIds ->
					val manga = entities.toMangaList()
					val visible = manga.mapTo(hashSetOf()) { it.id }
					val privateOnly = privateIds.toHashSet()
					val relevantIds = manga.mapTo(hashSetOf()) { it.id }
					val snapshots = works.mapNotNull(MigrationBatchWork::snapshot)
						.filter { item ->
							if (item.mangaId in relevantIds) return@filter true
							// Replacing a manga removes its old id from the source list. Preserve its durable
							// outcome for review only when the destination is still in the public library.
							// Failures after Room commit can remove the old entry; preserve their uncertain
							// status too, never interpreting them as completed. Do not expose Private-only data.
							val committedOwnership = item.outcome.status in setOf(
                                MigrationBatchStatus.ERROR, MigrationBatchStatus.INTERRUPTED,
                            ) && item.outcome.destinationId?.let { targetId ->
                                database.getMangaDao().preservedDestination(item.mangaId) == targetId
                            } == true
                            val isReported = MigrationBatchPolicy.shouldShowInactiveResult(
                                item.outcome.status, committedOwnership,
                            )
							val belongsToSession = if (explicitMangaIds.isNotEmpty()) {
								item.mangaId in explicitMangaIds
							} else {
								item.source in sourceKeys
							}
							if (!isReported || !belongsToSession) return@filter false
							val destinationId = item.outcome.destinationId ?: return@filter false
							destinationId !in privateOnly &&
                                database.getMangaDao().isNormalMigrationFavourite(destinationId)
						}
						.filterNot { it.mangaId in privateOnly }
						.mapNotNull { item ->
							if (item.outcome.destinationId !in privateOnly) item
							else if (item.mangaId in visible) item.copy(outcome = MigrationBatchOutcome(MigrationBatchStatus.NEEDS_REVIEW))
							else null
						}
                    val explicitUnavailable = explicitMangaIds.isNotEmpty() && manga.isEmpty()
                    val explicitNotFavourite = explicitUnavailable && explicitMangaIds
                        .chunked(500).flatMap { database.getMangaDao().findByIds(it) }
                        .any { row ->
                            database.getFavouritesDao().findAllRaw(row.manga.id).isEmpty() &&
                                database.getPrivateFavouritesDao().findAllRaw(row.manga.id).isEmpty()
                        }
					val latest = MigrationBatchPolicy.latest(snapshots).mapValues { (_, snapshot) ->
                        reconcileInterruptedSimpleMigration(database, snapshot)
                    }
					// Resolve READY candidates and completed destinations from Room, never from
					// WorkManager display hints. Preserve the Normal/Private and source-ID boundaries.
					val destinationIds = latest.values.mapNotNull { snapshot ->
						val outcome = snapshot.outcome
						val id = when (outcome.status) {
							MigrationBatchStatus.READY -> outcome.selection?.id?.takeIf {
								snapshot.discoveryMode == MigrationBatchDiscoveryMode.YOKAI
							}
							MigrationBatchStatus.MIGRATED, MigrationBatchStatus.MIGRATED_PRESERVED, MigrationBatchStatus.COPIED -> outcome.destinationId
							else -> null
						}
						id?.takeUnless { it in privateOnly }
					}.distinct()
					val candidates = destinationIds.chunked(500)
						.flatMap { database.getMangaDao().findByIds(it) }
						.toMangaList().associateBy(Manga::id)
                    // The marker survives WorkManager result expiry. Never expose Private-only data.
                    val preservedRows = database.getMangaDao().findAllPreservedSources()
                    val publicPreserved = preservedRows.filter { row ->
                        val destinationId = row.manga.preservedToMangaId
                        destinationId != null && destinationId !in privateOnly &&
                            database.getMangaDao().isNormalMigrationFavourite(destinationId)
                    }
                    val preservedSources = publicPreserved.toMangaList().associateBy(Manga::id)
					val targetManga = latest.mapNotNull { (sourceId, snapshot) ->
						val outcome = snapshot.outcome
						val completed = outcome.status == MigrationBatchStatus.MIGRATED || outcome.status == MigrationBatchStatus.MIGRATED_PRESERVED ||
							outcome.status == MigrationBatchStatus.COPIED
						if (!completed && outcome.status != MigrationBatchStatus.READY) return@mapNotNull null
						val id = if (completed) outcome.destinationId else outcome.selection?.id
						val source = if (completed) outcome.destinationSource else outcome.selection?.source
						if (id == null || source == null || id in privateOnly) return@mapNotNull null
						val candidate = candidates[id] ?: return@mapNotNull null
						if (candidate.source.name != source) return@mapNotNull null
						if (completed && !database.getMangaDao().isNormalMigrationFavourite(id)) return@mapNotNull null
						sourceId to candidate
					}.toMap()
					val owned = snapshots.firstOrNull { it.running }?.batchName
                    val active = works.firstOrNull {
                        !it.state.isFinished && !MigrationBatchWork.isTerminal(it)
                    }?.let(MigrationBatchWork::snapshot)?.batchName
					val batch = snapshots.filter { it.batchName == owned }
					SourceMangaListState(
						isLoading = false,
						manga = manga,
						targetManga = targetManga,
                        preservedSourceManga = preservedSources,
                        batchItems = latest,
                        explicitUnavailable = explicitUnavailable,
                        explicitNotFavourite = explicitNotFavourite,
						batchBusy = works.any { !it.state.isFinished && !MigrationBatchWork.isTerminal(it) },
						ownedBatchName = owned,
                        activeBatchName = active,
						batchCompleted = batch.count { !it.running },
						batchTotal = batch.size,
						migratedCount = latest.values.count {
							it.outcome.status == MigrationBatchStatus.MIGRATED || it.outcome.status == MigrationBatchStatus.MIGRATED_PRESERVED || it.outcome.status == MigrationBatchStatus.COPIED
						},
						unconfirmedCount = latest.values.count {
							it.mangaId !in visible && (it.outcome.status == MigrationBatchStatus.INTERRUPTED ||
								it.outcome.status == MigrationBatchStatus.ERROR)
						},
					)
				}.flowOn(Dispatchers.IO).collect { projection ->
					_state.update { current ->
						projection.copy(
							filter = current.filter,
							scheduling = current.scheduling,
							selectedIds = current.selectedIds.intersect(projection.manga.mapTo(hashSetOf()) { it.id }),
							preferredAction = current.preferredAction,
							installedSources = current.installedSources,
							availableSources = current.availableSources,
							selectedSourceNames = current.selectedSourceNames,
							sourceStrategy = current.sourceStrategy,
							extraSearchParams = current.extraSearchParams,
							skipSetup = current.skipSetup,
							sourceSelectionLoading = current.sourceSelectionLoading,
							sourceSelectionFailed = current.sourceSelectionFailed,
							sourcePoolFailureCount = current.sourcePoolFailureCount,
							failed = current.failed,
						)
					}
					if (projection.manga.isNotEmpty()) loadSearchSources(projection.manga)
				}
			}.onFailure { _state.update { it.copy(isLoading = false, failed = true) } }
		}
	}

	private fun mangaFlow(): Flow<List<MangaWithTags>> = if (explicitMangaIds.isNotEmpty()) {
		flow {
			val dao = database.getMangaDao()
			// Explicit multi-selection can exceed SQLite's per-statement bind-variable limit.
			val visible = explicitMangaIds.chunked(500).flatMap { dao.findByIds(it) }
				.filter { dao.isNormalMigrationFavourite(it.manga.id) }
			emit(visible)
		}
	} else {
		database.getMangaDao().observeNormalMigrationFavouritesBySources(sourceKeys)
	}

	private fun loadSearchSources(manga: List<Manga>, force: Boolean = false) {
		if (!force && (state.value.availableSources.isNotEmpty() || sourceLoadJob?.isActive == true)) return
		sourceLoadJob?.cancel()
		_state.update { it.copy(sourceSelectionLoading = true, sourceSelectionFailed = false) }
		sourceLoadJob = viewModelScope.launch {
			runCatchingCancellable {
				withContext(Dispatchers.IO) {
					// Yokai is manga-only; Miyorare can place comics and novels in one migration session.
					// Load one pool per content domain and expose their union. Each worker later intersects
					// the chosen source order with that manga's own compatible pool.
					val pools = manga.distinctBy { it.isNovelContent }.map { yokaiSearch.sourcePool(it.id) }
					MigrationSourcePool(
						allSources = pools.flatMap(MigrationSourcePool::allSources)
							.distinctBy(MangaSource::name)
							.sortedBy(MangaSource::name),
						providerFailureCount = pools.sumOf(MigrationSourcePool::providerFailureCount),
					) to sourcesRepository.getInstalledMigrationSources()
				}
			}.onSuccess { (pool, installed) ->
				// Inventory is sourced only from installed extension/plugin managers. The
				// separate pool is the sole authority for migration execution eligibility.
				val installedSources = installed
				val availableNames = pool.allSources.mapTo(hashSetOf(), MangaSource::name)
				val rememberedConfigured = migrationPreferences.selectedSourceNames
				val currentConfigured = state.value.selectedSourceNames
				val remembered = rememberedConfigured.filter { it in availableNames }
				val currentSelection = currentConfigured.filter { it in availableNames }
				val selected = when {
					currentConfigured.isNotEmpty() -> currentSelection
					rememberedConfigured.isNotEmpty() -> remembered
					else -> pool.allSources.map(MangaSource::name)
				}
				_state.update { current -> current.copy(
					availableSources = pool.allSources,
					installedSources = installedSources,
					selectedSourceNames = selected,
					sourceSelectionLoading = false,
					sourceSelectionFailed = false,
					sourcePoolFailureCount = pool.providerFailureCount,
				) }
				if (!autoStartConsumed && migrationPreferences.skipSetup && selected.isNotEmpty()) {
					autoStartConsumed = true
					searchAll()
				}
			}
				.onFailure {
					_state.update { current -> current.copy(
						sourceSelectionLoading = false,
						sourceSelectionFailed = true,
					) }
				}
		}
	}

	private companion object {
		const val FILTER = "migration_batch_filter"
	}
}

data class SourceMangaListState(
	val isLoading: Boolean = true,
	val failed: Boolean = false,
	val manga: List<Manga> = emptyList(),
    val selectedIds: Set<Long> = emptySet(),
    val explicitUnavailable: Boolean = false,
    val explicitNotFavourite: Boolean = false,
	val preferredAction: MigrationBatchAction? = null,
	val targetManga: Map<Long, Manga> = emptyMap(),
	val filter: MigrationBatchStatus? = null,
	val availableSources: List<MangaSource> = emptyList(),
	val installedSources: List<MangaSource> = emptyList(),
	/** Ordered destination source identities; FIRST_MATCH uses this exact order. */
	val selectedSourceNames: List<String> = emptyList(),
	val sourceStrategy: MigrationSourceStrategy = MigrationSourceStrategy.FIRST_MATCH,
	val extraSearchParams: String = "",
	val skipSetup: Boolean = false,
	val sourceSelectionLoading: Boolean = false,
	val sourceSelectionFailed: Boolean = false,
	val sourcePoolFailureCount: Int = 0,
	val batchItems: Map<Long, MigrationBatchSnapshot> = emptyMap(),
	val batchBusy: Boolean = false,
	val ownedBatchName: String? = null,
    val activeBatchName: String? = null,
	val scheduling: Boolean = false,
	val batchCompleted: Int = 0,
	val batchTotal: Int = 0,
	val migratedCount: Int = 0,
	val unconfirmedCount: Int = 0,
    val preservedSourceManga: Map<Long, Manga> = emptyMap(),
) {
	val configKey: String
		get() = migrationConfigKey(selectedSourceNames, sourceStrategy, extraSearchParams.trim().takeIf(String::isNotEmpty))

	fun status(mangaId: Long): MigrationBatchStatus {
		val snapshot = batchItems[mangaId] ?: return MigrationBatchStatus.UNCHECKED
		val status = snapshot.outcome.status
		return when {
			status == MigrationBatchStatus.MIGRATED || status == MigrationBatchStatus.MIGRATED_PRESERVED || status == MigrationBatchStatus.COPIED -> status
			snapshot.discoveryMode == MigrationBatchDiscoveryMode.YOKAI && snapshot.configKey == configKey -> status
			else -> MigrationBatchStatus.UNCHECKED
		}
	}

	/** Never display a persisted cover/details candidate for a stale or different search config. */
	fun readyTarget(mangaId: Long): Manga? {
		val snapshot = batchItems[mangaId] ?: return null
		val candidate = targetManga[mangaId] ?: return null
		val selected = snapshot.outcome.selection ?: return null
		return candidate.takeIf {
			status(mangaId) == MigrationBatchStatus.READY &&
				!snapshot.running &&
				selected.id == it.id && selected.source == it.source.name
		}
	}

	/** Completed results use only the exact Room-backed destination identity. */
	fun completedTarget(mangaId: Long): Manga? {
		val snapshot = batchItems[mangaId] ?: return null
		val target = targetManga[mangaId] ?: return null
		return target.takeIf {
			!snapshot.running &&
				status(mangaId) in setOf(MigrationBatchStatus.MIGRATED, MigrationBatchStatus.MIGRATED_PRESERVED, MigrationBatchStatus.COPIED) &&
				snapshot.outcome.destinationId == it.id &&
				snapshot.outcome.destinationSource == it.source.name
		}
	}

	val visibleManga: List<Manga> get() = manga.filter { filter == null || status(it.id) == filter }
	val completedResults: List<MigrationBatchSnapshot> get() {
		val visibleIds = manga.mapTo(hashSetOf(), Manga::id)
		return batchItems.values.filter {
			it.mangaId !in visibleIds && (it.outcome.status == MigrationBatchStatus.MIGRATED || it.outcome.status == MigrationBatchStatus.MIGRATED_PRESERVED ||
				it.outcome.status == MigrationBatchStatus.COPIED)
		}.sortedByDescending(MigrationBatchSnapshot::generation)
	}
	/** Source may disappear after commit while cleanup reports an error/interruption. */
	val unconfirmedResults: List<MigrationBatchSnapshot> get() {
		val visibleIds = manga.mapTo(hashSetOf(), Manga::id)
		return batchItems.values.filter {
			it.mangaId !in visibleIds && (it.outcome.status == MigrationBatchStatus.ERROR ||
				it.outcome.status == MigrationBatchStatus.INTERRUPTED)
		}.sortedByDescending(MigrationBatchSnapshot::generation)
	}
	val readyCount: Int get() = MigrationBatchPolicy.readyRequests(
		manga = manga,
		snapshots = batchItems,
		discoveryMode = MigrationBatchDiscoveryMode.YOKAI,
		configKey = configKey,
	).size
}
