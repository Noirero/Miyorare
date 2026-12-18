package org.koitharu.kotatsu.explore.ui

import android.content.Context
import androidx.collection.LongSet
import androidx.lifecycle.viewModelScope
import org.koitharu.kotatsu.explore.domain.ContinueShelf
import org.koitharu.kotatsu.explore.domain.ExploreContinue
import org.koitharu.kotatsu.explore.domain.MangaShowcase
import org.koitharu.kotatsu.explore.domain.PicksInput
import org.koitharu.kotatsu.explore.domain.Showcase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.core.model.getSummary
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.os.AppShortcutManager
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.prefs.observeAsStateFlow
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.ui.util.ReversibleHandle
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.explore.data.ExploreContentClass
import org.koitharu.kotatsu.explore.data.ExploreContentFilter
import org.koitharu.kotatsu.explore.data.ExploreContentPreferences
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.explore.data.MihonSourceFilterEntry
import org.koitharu.kotatsu.explore.domain.ExploreRepository
import org.koitharu.kotatsu.explore.ui.model.ExploreButtons
import org.koitharu.kotatsu.explore.ui.model.ExploreSources
import org.koitharu.kotatsu.explore.ui.model.MangaSourceItem
import org.koitharu.kotatsu.explore.ui.model.RecommendationsItem
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.mihon.MihonExtensionLoader
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.settings.sources.catalog.ExtensionInstallMode
import org.koitharu.kotatsu.settings.sources.catalog.ExtensionStoreManager
import org.koitharu.kotatsu.settings.sources.catalog.StoreHealth
import org.koitharu.kotatsu.settings.sources.catalog.isNewerThan
import org.koitharu.kotatsu.suggestions.domain.SuggestionRepository
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.tsuki.TsukiPluginManager
import org.koitharu.kotatsu.tsuki.model.TsukiMangaSource
import org.koitharu.kotatsu.tsuki.model.TsukiSourceIdentity
import javax.inject.Inject

@HiltViewModel
class ExploreViewModel @Inject constructor(
	@ApplicationContext private val appContext: Context,
	private val settings: AppSettings,
	private val suggestionRepository: SuggestionRepository,
	private val exploreRepository: ExploreRepository,
	continueReading: ExploreContinue,
	private val showcase: MangaShowcase,
	pickRepositories: javax.inject.Provider<MangaRepository.Factory>,
	private val sourcesRepository: MangaSourcesRepository,
	private val shortcutManager: AppShortcutManager,
	private val mihonExtensionLoader: MihonExtensionLoader,
	private val extensionStoreManager: ExtensionStoreManager,
	private val contentPreferences: ExploreContentPreferences,
	private val tsukiPluginManager: TsukiPluginManager,
) : BaseViewModel() {

	internal val preferredPicksLanguage = MutableStateFlow<String?>(null)
	internal fun isCurrentShowcase(data: Showcase) = showcase.current(data)

	internal val continueShelf = continueReading.observe().withErrorHandling()

	internal fun isCurrentContinue(shelf: ContinueShelf) =
		settings.isExploreContinueEnabled && shelf.visibility.current(settings, contentPreferences)

	val sourceMode = settings.observeAsStateFlow(
		key = AppSettings.KEY_EXPLORE_SOURCE_MODE,
		scope = viewModelScope + Dispatchers.IO,
		valueProducer = { exploreSourceMode },
	)

	val contentFilter: StateFlow<ExploreContentFilter> = contentPreferences.filter
	val isNsfwVisible: StateFlow<Boolean> = contentPreferences.isNsfwVisible
	val contentState = contentPreferences.contentState

	private val isSuggestionsEnabled = settings.observeAsFlow(
		key = AppSettings.KEY_SUGGESTIONS,
		valueProducer = { isSuggestionsEnabled },
	)

	val onOpenManga = MutableEventFlow<Manga>()
	val onActionDone = MutableEventFlow<ReversibleAction>()
	val onShowSuggestionsTip = MutableEventFlow<Unit>()
	private val mutableRandomLoading = MutableStateFlow(false)
	val isRandomLoading = mutableRandomLoading.asStateFlow()
	private val sourcePresentationCache = HashMap<SourcePresentationKey, SourcePresentation>()

	val hasExtensionUpdates: StateFlow<Boolean> = combine(
		extensionStoreManager.states,
		settings.observeAsFlow(AppSettings.KEY_PRIVATE_INSTALLER) { isPrivateInstallEnabled },
	) { stores, privateMode ->
		val mode = if (privateMode) ExtensionInstallMode.SANDBOX else ExtensionInstallMode.SYSTEM
		mihonExtensionLoader.getInstalledExtensions(appContext, privateMode).any { local ->
			val owner = extensionStoreManager.owner(mode, local) ?: return@any false
			val state = stores.firstOrNull { it.store.id == owner.id } ?: return@any false
			owner.enabled &&
				state.health == StoreHealth.AVAILABLE &&
				state.catalog.any { it.packageName == local.pkgName && it.isNewerThan(local) }
		}
	}.stateIn(viewModelScope + Dispatchers.IO, SharingStarted.Eagerly, false)

	/** Everything above the extension list: quick buttons and the suggestions carousel. */
	val headerContent: StateFlow<List<ListModel>> = getSuggestionFlow().map { recommendation ->
		buildList(3) {
			add(ExploreButtons)
			if (recommendation != null && isCurrentRecommendation(recommendation) &&
				(recommendation.manga.isNotEmpty() || recommendation.hiddenCount > 0)
			) {
				add(ListHeader(R.string.suggestions, R.string.more, R.id.nav_suggestions))
				add(recommendation)
			}
		}
	}.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(ExploreButtons))

	val sources: StateFlow<ExploreSources> = createSourcesFlow()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, loadingSources)

	internal val showcaseData = showcase.observe(
		combine(sources, preferredPicksLanguage) { pages, language ->
			PicksInput(pages.manga.mapNotNull { (it as? MangaSourceItem)?.source }, language)
		}.distinctUntilChanged(),
		pickRepositories,
	).withErrorHandling()

	val sourceFilters: StateFlow<List<MihonSourceFilterEntry>> = sourcesRepository.observeMihonSourceFilters()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptyList())

	val isSourceFilterLoading: StateFlow<Boolean> = sourcesRepository.observeMihonLoadingState()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, true)

	init {
		launchJob(Dispatchers.IO) {
			extensionStoreManager.initialize()
		}
		launchJob(Dispatchers.Default) {
			if (!settings.isSuggestionsEnabled && settings.isTipEnabled(TIP_SUGGESTIONS)) {
				onShowSuggestionsTip.call(Unit)
			}
		}
	}

	fun openRandom() {
		if (mutableRandomLoading.value) {
			return
		}
		launchJob(Dispatchers.Default) {
			mutableRandomLoading.value = true
			try {
				val manga = exploreRepository.findRandomManga(tagsLimit = 8)
				onOpenManga.call(manga)
			} finally {
				mutableRandomLoading.value = false
			}
		}
	}

	fun requestPinShortcut(source: MangaSource) {
		launchLoadingJob(Dispatchers.Default) {
			shortcutManager.requestPinShortcut(source)
		}
	}

	fun setSourcesPinned(sources: Collection<MangaSource>, isPinned: Boolean) {
		launchJob(Dispatchers.Default) {
			sourcesRepository.setIsPinned(sources, isPinned)
			val message = if (sources.size == 1) {
				if (isPinned) R.string.source_pinned else R.string.source_unpinned
			} else {
				if (isPinned) R.string.sources_pinned else R.string.sources_unpinned
			}
			onActionDone.call(ReversibleAction(message, null))
		}
	}

	fun setContentFilter(filter: ExploreContentFilter) {
		contentPreferences.setFilter(filter)
	}

	fun setNsfwVisible(isVisible: Boolean) {
		contentPreferences.setNsfwVisible(isVisible)
	}

	fun setMihonSourceEnabled(sourceId: Long, enabled: Boolean) {
		sourcesRepository.setMihonSourcesEnabled(listOf(sourceId), enabled)
	}

	fun setMihonLanguageEnabled(language: String, enabled: Boolean) {
		sourcesRepository.setMihonLanguageEnabled(language, enabled)
	}

	fun applyMihonSourceFilter(
		sourceStates: Map<Long, Boolean>,
		languageStates: Map<String, Boolean>,
	) {
		if (sourceStates.isEmpty() && languageStates.isEmpty()) return
		launchJob(Dispatchers.Default) {
			sourcesRepository.setMihonFilterStates(sourceStates, languageStates)
		}
	}

	fun setContentClassification(sources: Collection<MangaSource>, classification: ExploreContentClass?) {
		contentPreferences.setOverride(sources, classification)
	}

	fun hasManualContentClassification(sources: Collection<MangaSource>): Boolean {
		return sources.any(contentPreferences::hasOverride)
	}

	fun resetContentClassifications() {
		val before = contentPreferences.resetAll()
		if (before.isEmpty()) return
		launchJob(Dispatchers.Default) {
			onActionDone.call(
				ReversibleAction(
					R.string.explore_content_classifications_reset,
					ReversibleHandle { contentPreferences.restore(before) },
				),
			)
		}
	}

	fun hideSources(sources: Collection<MangaSource>) {
		launchJob(Dispatchers.IO) {
			val tsukiSources = sources.mapNotNull { it.unwrapTsuki() }.distinctBy { it.name }
			val regularSources = sources.filter { it.unwrapTsuki() == null }
			val regularHandle = regularSources.takeIf { it.isNotEmpty() }
				?.let { sourcesRepository.setSourcesHidden(it, hidden = true) }
			val beforeTsuki = tsukiSources.associate { source ->
				TsukiSourceIdentity(source.plugin.provider, source.pluginId, source.descriptor.name) to source.isEnabled
			}
			try {
				if (beforeTsuki.isNotEmpty()) {
					tsukiPluginManager.setSourceStates(beforeTsuki.keys.associateWith { false })
				}
			} catch (error: Throwable) {
				regularHandle?.reverse()
				throw error
			}
			val handle = ReversibleHandle {
				regularHandle?.reverse()
				if (beforeTsuki.isNotEmpty()) tsukiPluginManager.setSourceStates(beforeTsuki)
			}
			val message = if (sources.size == 1) R.string.extension_hidden else R.string.extensions_hidden
			onActionDone.call(ReversibleAction(message, handle))
		}
	}

	fun respondSuggestionTip(isAccepted: Boolean) {
		settings.isSuggestionsEnabled = isAccepted
		settings.closeTip(TIP_SUGGESTIONS)
	}

	/** Permanently dismisses the multi-language note at the bottom of Explore. */
	fun dismissLanguageTip() {
		settings.closeTip(TIP_LANGUAGES)
	}

	fun sourcesSnapshot(ids: LongSet): List<MangaSourceInfo> {
		val content = sources.value
		return (content.manga + content.novel).mapNotNull {
			(it as? MangaSourceItem)?.takeIf { x -> x.id in ids }?.source
		}
	}

	private fun createSourcesFlow() = combine(
		sourcesRepository.observeEnabledSources(),
		sourcesRepository.observeMihonLoadingState(),
		sourceMode,
		contentState,
		contentPreferences.overrides,
	) { allSources, isExtensionsLoading, sourceMode, contentState, contentOverrides ->
		val (contentFilter, isNsfwVisible) = contentState
		ExploreSources(
			manga = buildSourcesPage(
				allSources,
				isExtensionsLoading,
				sourceMode,
				contentFilter,
				isNsfwVisible,
				contentOverrides,
				false,
			),
			novel = buildSourcesPage(
				allSources,
				isExtensionsLoading,
				sourceMode,
				contentFilter,
				isNsfwVisible,
				contentOverrides,
				true,
			),
		)
	}.withErrorHandling()

	private fun buildSourcesPage(
		sources: List<MangaSourceInfo>,
		isExtensionsLoading: Boolean,
		sourceMode: ListMode,
		contentFilter: ExploreContentFilter,
		isNsfwVisible: Boolean,
		contentOverrides: Map<String, ExploreContentClass>,
		isNovelShown: Boolean,
	): List<ListModel> {
		val result = ArrayList<ListModel>(sources.size + 4)
		val shown = sources.filter { it.isNovelSource == isNovelShown }
		val sfw = shown.filter {
			contentPreferences.classify(it, contentOverrides) == ExploreContentClass.SFW
		}
		val filteredShown = when (contentFilter) {
			ExploreContentFilter.ALL -> if (isNsfwVisible) shown else sfw
			ExploreContentFilter.SFW -> sfw
			ExploreContentFilter.NSFW -> if (isNsfwVisible) {
				shown.filter { contentPreferences.classify(it, contentOverrides) == ExploreContentClass.NSFW }
			} else {
				emptyList()
			}
		}

		when {
			filteredShown.isNotEmpty() -> {
				// Keep this layer flat. ExploreAdapter owns the visual hierarchy:
				// language filter -> pinned -> Miyorare -> third-party -> language groups.
				// A pinned source therefore has a single rendered position.
				filteredShown.mapTo(result) { toSourceItem(it, sourceMode) }
			}

			isExtensionsLoading -> result += LoadingState

			shown.isNotEmpty() -> result += EmptyState(
				icon = R.drawable.ic_empty_common,
				textPrimary = R.string.explore_content_filter_empty,
				textSecondary = R.string.explore_content_filter_empty_hint,
				actionStringRes = NO_ACTION_STRING_RES,
			)

			else -> result += EmptyState(
				icon = R.drawable.ic_empty_common,
				textPrimary = if (isNovelShown) {
					R.string.no_novel_extension_installed
				} else {
					R.string.no_external_source_installed
				},
				textSecondary = R.string.manage_manga_extensions_from_settings_icon,
				actionStringRes = NO_ACTION_STRING_RES,
			)
		}
		return result
	}

	private fun toSourceItem(source: MangaSourceInfo, sourceMode: ListMode): MangaSourceItem {
		val key = SourcePresentationKey(source.name, System.identityHashCode(source.mangaSource))
		val presentation = synchronized(sourcePresentationCache) {
			sourcePresentationCache[key] ?: run {
				if (sourcePresentationCache.size >= SOURCE_PRESENTATION_CACHE_LIMIT) {
					sourcePresentationCache.clear()
				}
				val summary = source.getSummary(appContext)
				SourcePresentation(
					summary = summary,
					isMiyorareSource = summary?.contains(MIYORARE_MARKER, ignoreCase = true) == true,
				).also { sourcePresentationCache[key] = it }
			}
		}
		return MangaSourceItem(
			source = source,
			mode = sourceMode,
			summary = presentation.summary,
			isMiyorareSource = presentation.isMiyorareSource,
		)
	}

	private fun MangaSource.unwrapTsuki(): TsukiMangaSource? = when (this) {
		is TsukiMangaSource -> this
		is MangaSourceInfo -> mangaSource as? TsukiMangaSource
		else -> null
	}

	private fun getSuggestionFlow() = isSuggestionsEnabled.flatMapLatest { isEnabled ->
		if (!isEnabled) return@flatMapLatest flowOf(null)
		val candidates = settings.observeAsFlow(AppSettings.KEY_DISABLE_NSFW) { isNsfwContentDisabled }
			.flatMapLatest { disabled ->
				suggestionRepository.observeDiscovery(if (disabled) setOf(ListFilterOption.SFW) else emptySet())
					.map { disabled to it }
			}
		val sampler = ExploreSuggestionSampler()
		combine(
			candidates,
			settings.observeAsFlow(AppSettings.KEY_SUGGESTIONS_HIDE_LIBRARY) { isSuggestionsHideLibrary },
		) { (disabled, snapshot), hideLibrary ->
			if (snapshot == null || !snapshot.isCurrent) return@combine null
			val eligible = snapshot.rows
			val visible = if (hideLibrary) eligible.filterNot { it.inNormalLibrary } else eligible
			RecommendationsItem(
				sampler.select(visible).toRecommendationList(),
				eligible.size - visible.size,
				snapshot.revision.generation,
				hideLibrary,
				disabled,
			).takeIf(::isCurrentRecommendation)
		}.catch { emit(null) }
	}

	internal fun isCurrentRecommendation(item: RecommendationsItem): Boolean =
		item.isCurrent && settings.isSuggestionsEnabled &&
			item.hideLibrary == settings.isSuggestionsHideLibrary &&
			item.nsfwDisabled == settings.isNsfwContentDisabled

	internal fun resolveSuggestion(manga: Manga): Manga? = headerContent.value
		.filterIsInstance<RecommendationsItem>()
		.filter(::isCurrentRecommendation)
		.flatMap { it.manga }
		.map { it.manga }
		.singleOrNull { it.id == manga.id && it.source.name == manga.source.name && it.url == manga.url }

	private fun List<Manga>.toRecommendationList() = map { manga ->
		MangaCompactListModel(
			manga = manga,
			override = null,
			subtitle = manga.tags.joinToString { it.title },
			counter = 0,
		)
	}

	private data class SourcePresentationKey(
		val sourceName: String,
		val instanceIdentity: Int,
	)

	private data class SourcePresentation(
		val summary: String?,
		val isMiyorareSource: Boolean,
	)

	companion object {

		const val HEADER_CONTENT_CLASSIFICATION = "explore_content_classification"
		const val HEADER_LANGUAGE_GROUP = "explore_language_group"

		private const val TIP_SUGGESTIONS = "suggestions"
		private const val MIYORARE_MARKER = "miyorare"
		private const val SOURCE_PRESENTATION_CACHE_LIMIT = 512
		private const val TIP_LANGUAGES = "languages_note"
		private const val NO_ACTION_STRING_RES = 0

		private val loadingSources = ExploreSources(listOf(LoadingState), listOf(LoadingState))
	}
}
