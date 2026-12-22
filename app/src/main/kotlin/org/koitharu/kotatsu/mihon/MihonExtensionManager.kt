package org.koitharu.kotatsu.mihon

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.extensions.runtime.ExternalExtensionManagerFacade
import org.koitharu.kotatsu.mihon.model.MihonLoadResult
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.search.domain.SourceRevisionCatalog
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MihonExtensionManager @Inject constructor(
	@ApplicationContext private val context: Context,
	private val loader: MihonExtensionLoader,
	private val settings: AppSettings,
) {

	companion object {
		@Volatile
		private var activeInstance: MihonExtensionManager? = null

		private val novelIdentity = MihonNovelIdentityRegistry()
		internal val novelIdentityState: StateFlow<MihonNovelIdentitySnapshot> = novelIdentity.state
		internal fun publishIfNovelIdentityCurrent(snapshot: MihonNovelIdentitySnapshot, block: () -> Unit): Boolean =
			novelIdentity.publishIfCurrent(snapshot, block)

		internal fun mutateSearchEligibility(block: () -> Unit) {
			val manager = activeInstance
			if (manager == null) block() else manager.searchCatalog.mutateEligibility(block)
		}

		internal fun beginSearchRuntimeMutation(): () -> Unit {
			val manager = activeInstance ?: return {}
			manager.facade.beginExternalMutation()
			return {
				manager.facade.endExternalMutation()
				manager.scope.launch { manager.loadExtensions() }
			}
		}

		internal fun restoreNovelIdentity(prefs: SharedPreferences) {
			novelIdentity.restore(AppSettings.readNovelSourceIds(prefs))
		}

		internal fun installedVersion(pkgName: String): String? =
			activeInstance?.installedExtensions?.value?.firstOrNull { it.pkgName == pkgName }?.versionName

		fun getById(sourceId: Long): MihonMangaSource? = activeInstance?.getMihonMangaSourceById(sourceId)

		fun getByName(name: String): MihonMangaSource? = activeInstance?.getMihonMangaSourceByName(name)

		/**
		 * Whether a source id belongs to a novel extension, answerable before extensions finish
		 * loading. Falls back to the remembered ids from the previous scan.
		 */
		fun isNovelSourceId(sourceId: Long): Boolean {
			activeInstance?.getMihonMangaSourceById(sourceId)?.let { return it.isNovel }
			return novelIdentity.contains(sourceId)
		}
	}

	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val refreshMutex = Mutex()

	private val searchCatalog = MihonSearchCatalog(
		{ settings.mihonHiddenPackages },
		{ settings.mihonDisabledSourceIds },
		{ settings.isPrivateInstallEnabled },
	)
	private var scanPrivateMode = false

	private val facade = createMihonExtensionFacade(
		context = context,
		scope = scope,
		loadResults = { ctx ->
			scanPrivateMode = settings.isPrivateInstallEnabled
			loader.loadExtensions(ctx, scanPrivateMode)
		},
		onSearchInvalidated = searchCatalog::invalidate,
		onSearchPublished = { sources -> searchCatalog.publish(sources, scanPrivateMode) },
		identity = novelIdentity,
		persistNovelIds = { settings.novelSourceIds = it },
	)

	val installedExtensions: StateFlow<List<MihonLoadResult.Success>> = facade.installedExtensions
	val failedExtensions: StateFlow<List<MihonLoadResult.Error>> = facade.failedExtensions
	val isLoading: StateFlow<Boolean> = facade.isLoading
	val isReady: StateFlow<Boolean> = facade.isReady

	internal val searchRevision = searchCatalog.revision
	internal fun captureSearchRevision() = searchCatalog.captureRevision()
	internal fun captureSearchSource(name: String) = searchCatalog.capture(name)
	internal fun getSearchSources() = searchCatalog.sources()
	internal fun isSearchSourceCurrent(ticket: SourceRevisionCatalog.Ticket<MihonMangaSource>) =
		searchCatalog.isCurrent(ticket)
	internal fun publishIfSearchSourceCurrent(ticket: SourceRevisionCatalog.Ticket<MihonMangaSource>, block: () -> Unit) =
		searchCatalog.publishIfCurrent(ticket, block)
	internal fun publishIfSearchRevisionCurrent(revision: Long, block: () -> Unit) =
		searchCatalog.publishIfRevisionCurrent(revision, block)

	private val searchPreferencesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
		if (key == null || key == AppSettings.KEY_MIHON_HIDDEN_PACKAGES || key == AppSettings.KEY_MIHON_DISABLED_SOURCE_IDS) {
			searchCatalog.policyChanged()
		}
		if (key == null || key == AppSettings.KEY_PRIVATE_INSTALLER) {
			facade.invalidateSearchSources()
		}
	}

	init {
		settings.subscribe(searchPreferencesListener)
		novelIdentity.restore(settings.novelSourceIds)
		activeInstance = this
		scope.launch {
			settings.observeAsFlow(AppSettings.KEY_PRIVATE_INSTALLER) { isPrivateInstallEnabled }
				.drop(1)
				.collect {
					loadExtensions()
				}
		}
	}

	fun initialize() {
		facade.initialize()
	}

	suspend fun loadExtensions() {
		refreshMutex.withLock {
			facade.loadExtensions()
		}
	}

	suspend fun ensureReady(forceRefresh: Boolean = false) {
		initialize()
		if (forceRefresh) {
			loadExtensions()
			return
		}
		if (!isReady.value && !isLoading.value) {
			loadExtensions()
		}
		if (isLoading.value) {
			isLoading.filter { !it }.first()
		}
		if (!isReady.value) {
			loadExtensions()
		}
	}

	fun getCatalogueSources(): List<CatalogueSource> = facade.getCatalogueSources()

	fun getMihonMangaSources(): List<MihonMangaSource> = facade.getWrappedSources()

	fun getSourceById(sourceId: Long): Source? = facade.getSourceById(sourceId)

	fun getCatalogueSourceById(sourceId: Long): CatalogueSource? = facade.getCatalogueSourceById(sourceId)

	fun getMihonMangaSourceById(sourceId: Long): MihonMangaSource? = facade.getWrappedSourceById(sourceId)

	fun getMihonMangaSourceByName(name: String): MihonMangaSource? {
		val exact = facade.getWrappedSourceByName(name)
		if (exact != null) return exact
		val sourceId = name.removePrefix("MIHON_").substringBefore(':').toLongOrNull() ?: return null
		return facade.getWrappedSourceById(sourceId)
	}

	fun getSourcesByLanguage(): Map<String, List<CatalogueSource>> = facade.getSourcesByLanguage()

	fun getSourceCount(): Int = facade.getSourceCount()

	fun hasExtensions(): Boolean = facade.hasExtensions()
}

/** Both automatic/package and explicit loads use this same publication boundary. */
internal fun createMihonExtensionFacade(
	context: Context,
	scope: CoroutineScope,
	loadResults: suspend (Context) -> List<MihonLoadResult>,
	identity: MihonNovelIdentityRegistry,
	onSearchInvalidated: () -> Unit = {},
	onSearchPublished: (Collection<MihonMangaSource>) -> Unit = {},
	persistNovelIds: (Set<Long>) -> Unit,
) = ExternalExtensionManagerFacade<
	MihonLoadResult,
	MihonLoadResult.Success,
	MihonLoadResult.Error,
	Source,
	CatalogueSource,
	MihonMangaSource,
>(
	context = context,
	scope = scope,
	loadResults = loadResults,
	successOf = { it as? MihonLoadResult.Success },
	errorOf = { it as? MihonLoadResult.Error },
	untrustedPackageNameOf = { (it as? MihonLoadResult.Untrusted)?.pkgName },
	successSources = { it.sources },
	successPackageName = { it.pkgName },
	successIsNsfw = { it.isNsfw },
	successCatalogueSources = { it.catalogueSources },
	sourceId = { it.id },
	asCatalogueSource = { it as? CatalogueSource },
	catalogueSourceName = { it.name },
	catalogueSourceLang = { it.lang },
	buildWrappedSource = { catalogueSource, pkgName, isNsfw, hasLanguageSuffix ->
		MihonMangaSource(catalogueSource, pkgName, isNsfw, hasLanguageSuffix)
	},
	sourceNamePrefix = "MIHON_",
	errorPackageName = { it.pkgName },
	errorMessage = { it.message },
	errorThrowable = { it.exception },
	onSearchInvalidated = onSearchInvalidated,
	onSearchPublished = { processed -> onSearchPublished(processed.wrappedSourceById.values) },
	onBeforePublish = { processed ->
		// Use every successful catalogue observation, including duplicate IDs hidden by the live map.
		val unclassifiedIds = HashSet<Long>()
		val observations = processed.successful.flatMap { extension ->
			extension.catalogueSources.mapNotNull { source ->
				val id = source.id
				// A plugin can fail when exposing its classification. Do not turn that failure into
				// Manga evidence or make the metadata recording step reject the whole scan.
				val isNovel = try {
					MihonMangaSource(source, extension.pkgName).isNovel
				} catch (e: CancellationException) {
					throw e
				} catch (_: Exception) {
					null
				} catch (_: LinkageError) {
					null
				}
				if (isNovel == null) {
					unclassifiedIds += id
					null
				} else id to isNovel
			}
		}
		// Processing uses the same catalogue order and last source per ID as the wrapped source map.
		identity.prepare(observations, observations.toMap(), unclassifiedIds, persistNovelIds)
		if (unclassifiedIds.isNotEmpty()) {
			android.util.Log.w("MihonExtensionManager", "Content classification unavailable for ${unclassifiedIds.size} source IDs")
		}
	},
	onAfterPublish = {
		val conflicts = identity.publish()
		if (conflicts > 0) {
			android.util.Log.w("MihonExtensionManager", "Conflicting content identity observed for $conflicts source IDs; historical identity retained")
		}
	},
)
