package org.koitharu.kotatsu.tsuki

import android.content.Context
import android.util.Log
import androidx.annotation.WorkerThread
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.search.domain.SourceRevisionCatalog
import org.koitharu.kotatsu.tsuki.model.TsukiCompatibilityStatus
import org.koitharu.kotatsu.tsuki.model.TsukiMangaSource
import org.koitharu.kotatsu.tsuki.model.TsukiPluginDescriptor
import org.koitharu.kotatsu.tsuki.model.TsukiPluginProvider
import org.koitharu.kotatsu.tsuki.model.TsukiPluginState
import org.koitharu.kotatsu.tsuki.model.TsukiSourceDescriptor
import org.koitharu.kotatsu.tsuki.model.TsukiSourceIdentity
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Optional Tsuki/Usagi plugin registry. Construction is inert: no directory scan, class loader or
 * network work happens until a Tsuki-facing call explicitly reaches this manager.
 */
@Singleton
class TsukiPluginManager @Inject constructor(
	@ApplicationContext private val context: Context,
) {

	data class InstallRequest(
		val pluginId: String,
		val displayName: String,
		val provider: TsukiPluginProvider,
		/** Human-auditable origin, e.g. https://github.com/InvalidDavid/UMA or local://import. */
		val origin: String,
		val version: String? = null,
		val compatibilitySnapshotId: String? = null,
		val compatibilityFarmCommit: String? = null,
	)

	private data class SourceIndex(
		val sha256: String,
		val sources: Map<String, TsukiSourceDescriptor>,
	)

	private data class DescriptorUpdate(
		val directory: File,
		val previous: TsukiPluginDescriptor,
		val updated: TsukiPluginDescriptor,
	)

	private val state = MutableStateFlow<List<TsukiPluginDescriptor>>(emptyList())
	val plugins: StateFlow<List<TsukiPluginDescriptor>> = state
	private val searchCatalog = SourceRevisionCatalog<TsukiMangaSource>()
	internal val searchRevision = searchCatalog.revision
	private var runtimeGeneration = 0L
	private val blockedSearchPlugins = ConcurrentHashMap.newKeySet<String>()

	private data class SearchIdentity(val runtimeGeneration: Long, val sha256: String, val descriptor: TsukiSourceDescriptor, val enabled: Boolean)

	internal fun captureSearchSource(name: String, allowHiddenOfficial: Boolean): SourceRevisionCatalog.Ticket<TsukiMangaSource>? = synchronized(this) {
		val source = resolveSource(name) ?: return@synchronized null
		if (source.plugin.storageKey in blockedSearchPlugins) return@synchronized null
		if (pluginJar(source.plugin) == null) {
			blockSearch(source.plugin.storageKey)
			return@synchronized null
		}
		val official = source.plugin.provider == TsukiPluginProvider.MIYORARE &&
			MiyorareOfficialSourcePacks.findByInstalledPluginId(source.pluginId) != null
		if (!source.isEnabled && !(allowHiddenOfficial && official)) return@synchronized null
		searchCatalog.track(source.name, SourceRevisionCatalog.Candidate(source, SearchIdentity(
			source.plugin.runtimeGeneration, source.plugin.sha256, source.descriptor, source.isEnabled,
		)))
	}

	internal fun isSearchSourceCurrent(ticket: SourceRevisionCatalog.Ticket<TsukiMangaSource>): Boolean = searchCatalog.isCurrent(ticket)
	internal fun publishIfSearchSourceCurrent(ticket: SourceRevisionCatalog.Ticket<TsukiMangaSource>, block: () -> Unit): Boolean =
		searchCatalog.publishIfCurrent(ticket, block)
	internal fun publishIfSearchRevisionCurrent(revision: Long, block: () -> Unit): Boolean =
		searchCatalog.publishIfRevisionCurrent(revision, block)

	// The mutation lock serializes ticket capture with file/manifest changes.
	private fun retirePluginSearch(key: String) {
		searchCatalog.invalidateWhere { it.plugin.storageKey == key }
	}

	private fun retireDescriptorSearch(previous: TsukiPluginDescriptor, updated: TsukiPluginDescriptor) {
		if (previous.state != updated.state || previous.compatibility != updated.compatibility) {
			retirePluginSearch(previous.storageKey)
			return
		}
		val changed = (previous.enabledSourceNames - updated.enabledSourceNames) + (updated.enabledSourceNames - previous.enabledSourceNames)
		val oldSources = previous.sources.associateBy { it.name }
		val newSources = updated.sources.associateBy { it.name }
		searchCatalog.invalidateWhere {
			it.plugin.storageKey == previous.storageKey &&
				(it.descriptor.name in changed || oldSources[it.descriptor.name] != newSources[it.descriptor.name])
		}
	}

	private fun blockSearch(key: String) {
		blockedSearchPlugins.add(key)
		retirePluginSearch(key)
	}

	/** Built only for plugins whose persisted source identities are actually resolved. */
	private val sourceIndexes = ConcurrentHashMap<String, SourceIndex>()

	@Volatile
	private var initialized = false

	private val root: File
		get() = File(context.filesDir, DIR_PLUGINS)

	init {
		activeInstance = this
	}

	/**
	 * Metadata-only initialization. On a fresh install the plugin root does not exist, so this exits
	 * after one cheap filesystem existence check without listing directories or opening manifests.
	 * A plugin installed later in the same process still publishes directly into [state].
	 */
	fun initialize() {
		if (initialized) return
		synchronized(this) {
			if (initialized) return
			initialized = true
			if (!root.isDirectory) {
				state.value = emptyList()
				return
			}
			refreshMetadata()
		}
	}

	fun getPlugins(): List<TsukiPluginDescriptor> {
		initialize()
		return state.value
	}

	/** All usable sources from enabled plugins, including sources hidden from Explore/global search. */
	fun getAvailableSources(): List<TsukiMangaSource> = getPlugins()
		.asSequence()
		.filter(::isUsablePlugin)
		.flatMap { plugin ->
			plugin.sources.asSequence().filterNot { it.isBroken }.map { TsukiMangaSource(plugin, it) }
		}
		.toList()

	/**
	 * Only explicitly enabled sources participate in source catalogs and global search. Avoid
	 * constructing lightweight source wrappers for every source in a 1k+ plugin just to discard
	 * almost all of them afterward.
	 */
	fun getEnabledSources(): List<TsukiMangaSource> = getPlugins()
		.asSequence()
		.filter { isUsablePlugin(it) && it.storageKey !in blockedSearchPlugins }
		.flatMap { plugin ->
			val enabled = plugin.enabledSourceNames
			plugin.sources.asSequence()
				.filter { source -> !source.isBroken && source.name in enabled }
				.map { source -> TsukiMangaSource(plugin, source) }
		}
		.toList()

	/**
	 * Resolve persisted content independently from catalog participation. Disabling a source hides it
	 * from Explore/global search but must not orphan Favourites, History, Details or Downloads.
	 */
	fun resolveSource(storedName: String): TsukiMangaSource? {
		val identity = TsukiSourceIdentity.parse(storedName) ?: return null
		val plugin = findPlugin(identity.provider, identity.pluginId)?.takeIf(::isUsablePlugin) ?: return null
		val source = sourceIndexFor(plugin)[identity.sourceName]?.takeUnless { it.isBroken } ?: return null
		return TsukiMangaSource(plugin, source)
	}

	/**
	 * Resolve a source for a one-off diagnostic test, including a source marked broken.
	 *
	 * Unlike [resolveSource], the broken flag does not reject the source here: the whole point
	 * of the test is to let the user open a broken source once and see whether its site is
	 * really gone or still works. The returned source carries
	 * [TsukiMangaSource.diagnosticTest]; it is never added to enabled sets, catalogs or
	 * persisted state, and the normal resolution paths keep rejecting the broken source.
	 */
	fun resolveDiagnosticSource(storedName: String): TsukiMangaSource? {
		val identity = TsukiSourceIdentity.parse(storedName) ?: return null
		val plugin = findPlugin(identity.provider, identity.pluginId)?.takeIf(::isUsablePlugin) ?: return null
		val source = sourceIndexFor(plugin)[identity.sourceName] ?: return null
		return TsukiMangaSource(plugin, source, diagnosticTest = true)
	}

	fun findPlugin(provider: TsukiPluginProvider, pluginId: String): TsukiPluginDescriptor? =
		getPlugins().firstOrNull { it.provider == provider && it.pluginId == pluginId }

	/**
	 * Validates and probes a local dexed JAR before replacing an installed plugin. The previous
	 * working directory is retained until the new directory is fully staged, providing rollback on
	 * interrupted/failed updates.
	 */
	@WorkerThread
	fun installLocalJar(sourceFile: File, request: InstallRequest): TsukiPluginDescriptor {
		initialize()
		val pluginId = validatePluginId(request.pluginId)
		val compatibilitySnapshotId = request.compatibilitySnapshotId?.trim()?.lowercase()
		val compatibilityFarmCommit = request.compatibilityFarmCommit?.trim()?.lowercase()
		require((compatibilitySnapshotId == null) == (compatibilityFarmCommit == null)) {
			"Compatibility snapshot provenance must be complete"
		}
		if (compatibilitySnapshotId != null) {
			require(request.provider == TsukiPluginProvider.MIYORARE) {
				"Compatibility snapshot provenance is reserved for official Miyorare Source Packs"
			}
			require(HEX64.matches(compatibilitySnapshotId)) { "Invalid compatibility snapshot ID" }
			require(HEX40.matches(requireNotNull(compatibilityFarmCommit))) {
				"Invalid Compatibility Farm commit"
			}
		}
		val validated = TsukiPluginValidator.validate(sourceFile).getOrThrow()
		val declaredCompatibility = validated.declaredApi?.let {
			TsukiPluginValidator.compatibility(it, probeSucceeded = true)
		}
		if (declaredCompatibility?.status == TsukiCompatibilityStatus.INCOMPATIBLE) {
			error(declaredCompatibility.reason ?: "Unsupported Tsuki API")
		}

		root.mkdirs()
		val target = pluginDirectory(request.provider, pluginId)
		migrateFoundationDirectoryIfNeeded(request.provider, pluginId, target)
		val previous = state.value.firstOrNull { it.provider == request.provider && it.pluginId == pluginId }
			?: readPlugin(target)
		val staging = File(root, ".staging-${target.name}-${System.nanoTime()}")
		require(staging.mkdirs()) { "Could not create plugin staging directory" }
		try {
			val jar = File(staging, FILE_PLUGIN)
			sourceFile.copyTo(jar, overwrite = false)
			require(jar.setReadOnly()) { "Could not make staged plugin read-only" }

			val probe = runCatching {
				TsukiPluginProbe.probe(
					file = jar,
					optimizedDirectory = context.codeCacheDir,
					parent = context.classLoader,
					allowMiyorareMetadata = request.provider == TsukiPluginProvider.MIYORARE,
				)
			}
			val compatibility = TsukiPluginValidator.compatibility(
				requiredApi = validated.declaredApi,
				probeSucceeded = probe.isSuccess,
				probeError = probe.exceptionOrNull()?.message,
			)
			require(compatibility.isCompatible) { compatibility.reason ?: "Plugin is not compatible" }
			val probed = probe.getOrThrow()
			require(probed.abi == TsukiPluginProbe.Abi.TSUKI_1) {
				"Legacy Kotatsu plugin ABI is not supported by the Miyorare runtime; use a Tsuki 1.x plugin"
			}
			val sourceNames = probed.sources.asSequence().map { it.name }.toSet()
			val descriptor = TsukiPluginDescriptor(
				pluginId = pluginId,
				displayName = request.displayName.ifBlank { pluginId },
				provider = request.provider,
				version = request.version ?: validated.declaredVersion ?: "unknown",
				origin = request.origin,
				sha256 = validated.sha256,
				fileSize = validated.fileSize,
				lastModified = validated.lastModified,
				requiredApi = validated.declaredApi,
				compatibility = compatibility.status,
				state = previous?.state?.takeUnless { it == TsukiPluginState.BROKEN } ?: TsukiPluginState.ENABLED,
				sources = probed.sources,
				// Preserve explicit user choices across updates. New sources remain disabled.
				enabledSourceNames = previous?.enabledSourceNames.orEmpty().intersect(sourceNames),
				compatibilitySnapshotId = compatibilitySnapshotId,
				compatibilityFarmCommit = compatibilityFarmCommit,
			)
			return synchronized(this) {
				val current = state.value.firstOrNull { it.storageKey == descriptor.storageKey }
				val installed = descriptor.copy(
					state = current?.state?.takeUnless { it == TsukiPluginState.BROKEN } ?: TsukiPluginState.ENABLED,
					enabledSourceNames = current?.enabledSourceNames.orEmpty().intersect(sourceNames),
					runtimeGeneration = ++runtimeGeneration,
				)
				File(staging, FILE_MANIFEST).writeText(installed.toJson().toString())
				retirePluginSearch(installed.storageKey)
				val wasBlocked = !blockedSearchPlugins.add(installed.storageKey)
				val backup = File(root, ".backup-${target.name}")
				backup.deleteRecursively()
				if (target.exists() && !target.renameTo(backup)) {
					if (!wasBlocked) blockedSearchPlugins.remove(installed.storageKey)
					error("Could not stage previous plugin for rollback")
				}
				if (!staging.renameTo(target)) {
					if (backup.exists() && backup.renameTo(target) && !wasBlocked) blockedSearchPlugins.remove(installed.storageKey)
					error("Could not install plugin")
				}
				backup.deleteRecursively()
				sourceIndexes.remove(installed.storageKey)
				blockedSearchPlugins.remove(installed.storageKey)
				publishState(state.value.filterNot { it.storageKey == installed.storageKey } + installed)
				installed
			}
		} finally {
			staging.deleteRecursively()
		}
	}

	fun setEnabled(provider: TsukiPluginProvider, pluginId: String, enabled: Boolean) {
		setEnabledStates(mapOf((provider to pluginId) to enabled))
	}

	/** Applies multiple plugin lifecycle switches as one logical operation with manifest rollback. */
	fun setEnabledStates(states: Map<Pair<TsukiPluginProvider, String>, Boolean>) {
		if (states.isEmpty()) return
		initialize()
		synchronized(this) {
			val plugins = state.value
			val updates = ArrayList<DescriptorUpdate>(states.size)
			for ((key, enabled) in states) {
				val provider = key.first
				val pluginId = validatePluginId(key.second)
				val dir = pluginDirectory(provider, pluginId)
				migrateFoundationDirectoryIfNeeded(provider, pluginId, dir)
				val current = plugins.firstOrNull { it.provider == provider && it.pluginId == pluginId }
					?: readPlugin(dir)
					?: continue
				val targetState = if (enabled) TsukiPluginState.ENABLED else TsukiPluginState.DISABLED
				if (current.state == targetState) continue
				updates += DescriptorUpdate(
					directory = dir,
					previous = current,
					updated = current.copy(
						state = targetState,
						failureReason = if (enabled) null else current.failureReason,
					),
				)
			}
			commitDescriptorUpdates(plugins, updates)
		}
	}

	fun setSourceEnabled(identity: TsukiSourceIdentity, enabled: Boolean) {
		setSourceStates(mapOf(identity to enabled))
	}

	/** Applies many source visibility changes with transactional manifest writes across plugins. */
	fun setSourceStates(states: Map<TsukiSourceIdentity, Boolean>) {
		if (states.isEmpty()) return
		initialize()
		val grouped = states.entries.groupBy { entry ->
			entry.key.provider to validatePluginId(entry.key.pluginId)
		}
		synchronized(this) {
			val plugins = state.value
			val updates = ArrayList<DescriptorUpdate>(grouped.size)
			for ((pluginKey, entries) in grouped) {
				val (provider, pluginId) = pluginKey
				val dir = pluginDirectory(provider, pluginId)
				migrateFoundationDirectoryIfNeeded(provider, pluginId, dir)
				val current = plugins.firstOrNull { it.provider == provider && it.pluginId == pluginId }
					?: readPlugin(dir)
					?: continue
				val sourceIndex = sourceIndexFor(current)
				val names = current.enabledSourceNames.toMutableSet()
				var changed = false
				for ((identity, enabled) in entries) {
					val source = sourceIndex[identity.sourceName] ?: continue
					if (source.isBroken) continue
					changed = if (enabled) names.add(identity.sourceName) || changed else names.remove(identity.sourceName) || changed
				}
				if (!changed) continue
				updates += DescriptorUpdate(
					directory = dir,
					previous = current,
					updated = current.copy(enabledSourceNames = names),
				)
			}
			commitDescriptorUpdates(plugins, updates)
		}
	}

	/** Persist a structural runtime failure so the plugin is excluded from all source resolution. */
	fun markPluginBroken(provider: TsukiPluginProvider, pluginId: String, reason: String?) {
		initialize()
		synchronized(this) {
			val validatedId = validatePluginId(pluginId)
			val dir = pluginDirectory(provider, validatedId)
			migrateFoundationDirectoryIfNeeded(provider, pluginId, dir)
			val current = state.value.firstOrNull { it.provider == provider && it.pluginId == validatedId }
				?: readPlugin(dir)
				?: return
			val updated = current.copy(
				state = TsukiPluginState.BROKEN,
				failureReason = reason?.trim()?.take(MAX_FAILURE_REASON_CHARS)?.takeIf { it.isNotEmpty() },
			)
			retireDescriptorSearch(current, updated)
			try { writeManifest(dir, updated) } catch (error: Throwable) {
				blockSearch(updated.storageKey)
				throw error
			}
			sourceIndexes.remove(updated.storageKey)
			publishState(
				state.value.filterNot { it.provider == provider && it.pluginId == validatedId } + updated,
			)
		}
	}

	/** Mark only one parser source as broken; sibling sources and the plugin remain usable. */
	fun markSourceBroken(identity: TsukiSourceIdentity) {
		initialize()
		synchronized(this) {
			val pluginId = validatePluginId(identity.pluginId)
			val dir = pluginDirectory(identity.provider, pluginId)
			migrateFoundationDirectoryIfNeeded(identity.provider, pluginId, dir)
			val current = state.value.firstOrNull {
				it.provider == identity.provider && it.pluginId == pluginId
			} ?: readPlugin(dir) ?: return
			var found = false
			val updatedSources = current.sources.map { source ->
				if (source.name == identity.sourceName && !source.isBroken) {
					found = true
					source.copy(isBroken = true)
				} else {
					source
				}
			}
			if (!found) return
			val updated = current.copy(
				sources = updatedSources,
				enabledSourceNames = current.enabledSourceNames - identity.sourceName,
			)
			retireDescriptorSearch(current, updated)
			try { writeManifest(dir, updated) } catch (error: Throwable) {
				blockSearch(updated.storageKey)
				throw error
			}
			sourceIndexes.remove(updated.storageKey)
			publishState(
				state.value.filterNot { it.provider == identity.provider && it.pluginId == pluginId } + updated,
			)
		}
	}

	fun remove(provider: TsukiPluginProvider, pluginId: String) {
		removeAll(provider, listOf(pluginId))
	}

	/**
	 * Removes several plugins from one provider as one logical operation. Directories are first
	 * renamed to hidden tombstones; if any rename fails, every already-staged directory is restored.
	 * Once state is published the tombstones can be deleted best-effort without exposing a half-pack.
	 */
	fun removeAll(provider: TsukiPluginProvider, pluginIds: Collection<String>) {
		if (pluginIds.isEmpty()) return
		initialize()
		val validatedIds = pluginIds.map(::validatePluginId).distinct()
		synchronized(this) {
			validatedIds.forEach { retirePluginSearch("${provider.wireName.lowercase()}__$it") }
			val staged = ArrayList<Pair<File, File>>(validatedIds.size)
			try {
				for (pluginId in validatedIds) {
					val dir = pluginDirectory(provider, pluginId)
					migrateFoundationDirectoryIfNeeded(provider, pluginId, dir)
					if (!dir.exists()) continue
					val tombstone = File(root, ".remove-${dir.name}-${System.nanoTime()}")
					require(dir.renameTo(tombstone)) { "Could not stage plugin removal: $pluginId" }
					staged += dir to tombstone
				}
			} catch (error: Throwable) {
				staged.asReversed().forEach { (original, tombstone) ->
					if (tombstone.exists() && !original.exists() && !tombstone.renameTo(original)) {
						blockSearch(original.name)
						Log.e(TAG, "Could not roll back plugin removal for ${original.name}")
					}
				}
				throw error
			}

			val idSet = validatedIds.toSet()
			validatedIds.forEach { pluginId ->
				sourceIndexes.remove("${provider.wireName.lowercase()}__$pluginId")
				blockedSearchPlugins.remove("${provider.wireName.lowercase()}__$pluginId")
			}
			publishState(state.value.filterNot { it.provider == provider && it.pluginId in idSet })

			staged.forEach { (_, tombstone) ->
				if (tombstone.exists() && !tombstone.deleteRecursively()) {
					Log.w(TAG, "Could not delete staged plugin tombstone ${tombstone.name}")
				}
			}
		}
	}

	internal fun pluginJar(plugin: TsukiPluginDescriptor): File? {
		initialize()
		val canonical = File(pluginDirectory(plugin.provider, plugin.pluginId), FILE_PLUGIN)
		if (canonical.isFile) return canonical
		// Compatibility with the first foundation commit, before provider-scoped directories existed.
		return File(File(root, plugin.pluginId), FILE_PLUGIN).takeIf { it.isFile }
	}

	private fun refreshMetadata() {
		publishState(
			root.listFiles { file -> file.isDirectory && !file.name.startsWith('.') }
				?.mapNotNull(::readPlugin)
				?.distinctBy { Pair(it.provider, it.pluginId) }
				.orEmpty(),
		)
	}

	private fun publishState(plugins: List<TsukiPluginDescriptor>) {
		val sorted = plugins.sortedBy { it.displayName.lowercase() }
		state.value = sorted
		searchCatalog.ownerChanged()
		val activeKeys = sorted.asSequence().map { it.storageKey }.toSet()
		sourceIndexes.keys.filterNot { it in activeKeys }.forEach { key -> sourceIndexes.remove(key) }
	}

	private fun sourceIndexFor(plugin: TsukiPluginDescriptor): Map<String, TsukiSourceDescriptor> {
		val key = plugin.storageKey
		sourceIndexes[key]?.takeIf { it.sha256.equals(plugin.sha256, ignoreCase = true) }?.let {
			return it.sources
		}
		val index = plugin.sources.associateBy { it.name }
		sourceIndexes[key] = SourceIndex(plugin.sha256, index)
		return index
	}

	private fun commitDescriptorUpdates(
		basePlugins: List<TsukiPluginDescriptor>,
		updates: List<DescriptorUpdate>,
	) {
		if (updates.isEmpty()) return
		updates.forEach { retireDescriptorSearch(it.previous, it.updated) }
		val committed = ArrayList<DescriptorUpdate>(updates.size)
		try {
			for (update in updates) {
				writeManifest(update.directory, update.updated)
				committed += update
			}
		} catch (error: Throwable) {
			committed.asReversed().forEach { update ->
				runCatching { writeManifest(update.directory, update.previous) }
					.onFailure { rollbackError ->
						blockSearch(update.previous.storageKey)
						Log.e(TAG, "Could not roll back plugin metadata for ${update.previous.pluginId}", rollbackError)
					}
			}
			// The failing write itself may have been only partially rolled back.
			updates.filterNot { it in committed }.forEach { blockSearch(it.previous.storageKey) }
			throw error
		}

		var plugins = basePlugins
		for (update in updates) {
			plugins = plugins.filterNot {
				it.provider == update.updated.provider && it.pluginId == update.updated.pluginId
			} + update.updated
		}
		publishState(plugins)
	}

	private fun readPlugin(dir: File): TsukiPluginDescriptor? {
		val jar = File(dir, FILE_PLUGIN)
		val manifest = File(dir, FILE_MANIFEST)
		if (!jar.isFile || !manifest.isFile) return null
		return runCatching { descriptorFromJson(JSONObject(manifest.readText())) }
			.onFailure { Log.w(TAG, "Invalid Tsuki plugin metadata in ${dir.name}", it) }
			.getOrNull()
	}

	private fun writeManifest(dir: File, descriptor: TsukiPluginDescriptor) {
		require(dir.isDirectory) { "Plugin directory does not exist: ${dir.name}" }
		val token = System.nanoTime()
		val staged = File(dir, "$FILE_MANIFEST.new-$token")
		val backup = File(dir, "$FILE_MANIFEST.backup-$token")
		val target = File(dir, FILE_MANIFEST)
		staged.writeText(descriptor.toJson().toString())
		var backedUp = false
		try {
			if (target.exists()) {
				require(target.renameTo(backup)) { "Could not stage existing plugin metadata" }
				backedUp = true
			}
			if (!staged.renameTo(target)) {
				if (backedUp) {
					require(backup.renameTo(target)) { "Could not restore previous plugin metadata" }
				}
				error("Could not commit plugin metadata")
			}
			if (backup.exists() && !backup.delete()) {
				Log.w(TAG, "Could not delete plugin metadata backup ${backup.name}")
			}
		} finally {
			staged.delete()
			if (!target.exists() && backedUp && backup.exists() && !backup.renameTo(target)) {
				Log.e(TAG, "Could not recover previous plugin metadata ${backup.name}")
			} else if (target.exists() && backup.exists()) {
				backup.delete()
			}
		}
	}

	private fun pluginDirectory(provider: TsukiPluginProvider, pluginId: String) =
		File(root, "${provider.wireName.lowercase()}__$pluginId")

	private fun migrateFoundationDirectoryIfNeeded(
		provider: TsukiPluginProvider,
		pluginId: String,
		target: File,
	) {
		if (target.exists()) return
		val legacy = File(root, pluginId)
		if (!legacy.isDirectory) return
		val descriptor = readPlugin(legacy) ?: return
		if (descriptor.provider == provider && descriptor.pluginId == pluginId) {
			require(legacy.renameTo(target)) { "Could not migrate legacy Tsuki plugin directory" }
		}
	}

	private fun validatePluginId(value: String): String {
		require(value.matches(Regex("[A-Za-z0-9._-]{1,80}"))) { "Invalid plugin id" }
		return value
	}

	private fun isUsablePlugin(plugin: TsukiPluginDescriptor): Boolean =
		plugin.state == TsukiPluginState.ENABLED && plugin.compatibility == TsukiCompatibilityStatus.COMPATIBLE

	private fun TsukiPluginDescriptor.toJson() = JSONObject()
		.put("pluginId", pluginId)
		.put("displayName", displayName)
		.put("provider", provider.wireName)
		.put("version", version)
		.put("origin", origin)
		.put("sha256", sha256)
		.put("fileSize", fileSize)
		.put("lastModified", lastModified)
		.put("requiredApi", requiredApi ?: JSONObject.NULL)
		.put("compatibility", compatibility.name)
		.put("state", state.name)
		.put("failureReason", failureReason ?: JSONObject.NULL)
		.put("compatibilitySnapshotId", compatibilitySnapshotId ?: JSONObject.NULL)
		.put("compatibilityFarmCommit", compatibilityFarmCommit ?: JSONObject.NULL)
		.put("enabledSources", JSONArray().also { array -> enabledSourceNames.sorted().forEach(array::put) })
		.put("sources", JSONArray().also { array ->
			sources.forEach { source ->
				array.put(JSONObject()
					.put("name", source.name)
					.put("title", source.title)
					.put("locale", source.locale)
					.put("contentType", source.contentType)
					.put("isBroken", source.isBroken)
					.put("iconUrl", source.iconUrl ?: JSONObject.NULL))
			}
		})

	private fun descriptorFromJson(json: JSONObject): TsukiPluginDescriptor {
		val sourcesJson = json.optJSONArray("sources") ?: JSONArray()
		val sources = ArrayList<TsukiSourceDescriptor>(sourcesJson.length())
		for (i in 0 until sourcesJson.length()) {
			val item = sourcesJson.getJSONObject(i)
			val iconUrl = if (item.isNull("iconUrl")) {
				null
			} else {
				item.optString("iconUrl").trim().takeIf { value ->
					value.length <= MAX_ICON_URL_CHARS &&
						(value.startsWith("https://") || value.startsWith("http://"))
				}
			}
			sources += TsukiSourceDescriptor(
				name = item.getString("name"),
				title = item.optString("title").ifBlank { item.getString("name") },
				locale = item.optString("locale"),
				contentType = item.optString("contentType", "OTHER"),
				isBroken = item.optBoolean("isBroken"),
				iconUrl = iconUrl,
			)
		}
		val enabledJson = json.optJSONArray("enabledSources")
		val enabledSources = buildSet {
			if (enabledJson != null) {
				for (i in 0 until enabledJson.length()) enabledJson.optString(i).takeIf { it.isNotBlank() }?.let(::add)
			}
		}
		val snapshotId = json.optString("compatibilitySnapshotId")
			.trim()
			.lowercase()
			.takeIf(HEX64::matches)
		val farmCommit = json.optString("compatibilityFarmCommit")
			.trim()
			.lowercase()
			.takeIf(HEX40::matches)
		val hasCompleteSnapshot = snapshotId != null && farmCommit != null
		return TsukiPluginDescriptor(
			pluginId = json.getString("pluginId"),
			displayName = json.optString("displayName").ifBlank { json.getString("pluginId") },
			provider = TsukiPluginProvider.fromWireName(json.optString("provider")),
			version = json.optString("version", "unknown"),
			origin = json.optString("origin"),
			sha256 = json.getString("sha256"),
			fileSize = json.optLong("fileSize"),
			lastModified = json.optLong("lastModified"),
			requiredApi = json.optString("requiredApi").takeIf { it.isNotBlank() },
			compatibility = runCatching { TsukiCompatibilityStatus.valueOf(json.getString("compatibility")) }
				.getOrDefault(TsukiCompatibilityStatus.INVALID),
			state = runCatching { TsukiPluginState.valueOf(json.getString("state")) }
				.getOrDefault(TsukiPluginState.BROKEN),
			sources = sources,
			enabledSourceNames = enabledSources.intersect(sources.asSequence().map { it.name }.toSet()),
			compatibilitySnapshotId = snapshotId.takeIf { hasCompleteSnapshot },
			compatibilityFarmCommit = farmCommit.takeIf { hasCompleteSnapshot },
			failureReason = json.optString("failureReason").takeIf { it.isNotBlank() },
		)
	}

	companion object {
		private const val TAG = "TsukiPluginManager"
		private const val DIR_PLUGINS = "tsuki_plugins"
		private const val FILE_PLUGIN = "plugin.jar"
		private const val FILE_MANIFEST = "plugin.json"
		private const val MAX_FAILURE_REASON_CHARS = 1_000
		private const val MAX_ICON_URL_CHARS = 2_048
		private val HEX40 = Regex("^[0-9a-f]{40}$")
		private val HEX64 = Regex("^[0-9a-f]{64}$")

		@Volatile
		private var activeInstance: TsukiPluginManager? = null

		fun hasInstalledPlugins(context: Context): Boolean {
			val root = File(context.filesDir, DIR_PLUGINS)
			if (!root.isDirectory) return false
			return root.listFiles { file -> file.isDirectory && !file.name.startsWith('.') }
				?.any { File(it, FILE_PLUGIN).isFile && File(it, FILE_MANIFEST).isFile } == true
		}

		/** Synchronous resolver used by DB mapping before a DI-aware repository exists. */
		fun getByName(name: String): TsukiMangaSource? = activeInstance?.resolveSource(name)

		/** Diagnostic counterpart of [getByName]; see [resolveDiagnosticSource]. */
		fun getDiagnosticByName(name: String): TsukiMangaSource? =
			activeInstance?.resolveDiagnosticSource(name)
	}
}
