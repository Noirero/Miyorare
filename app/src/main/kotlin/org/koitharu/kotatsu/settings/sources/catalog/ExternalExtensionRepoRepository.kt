package org.koitharu.kotatsu.settings.sources.catalog

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.mihon.model.ExternalRepoInfo
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ExternalExtensionRepoRepository @Inject constructor(
	@BaseHttpClient private val okHttpClient: OkHttpClient,
) {

	private val json = Json {
		ignoreUnknownKeys = true
	}
	private val protoBuf = ProtoBuf { }

	/**
	 * Loads a repo's extension list, transparently supporting both the legacy `index.min.json` array
	 * and the newer "extension store" index (a JSON or protobuf `index.pb`, optionally gzip-compressed,
	 * optionally with its list in a separate `extensionListUrl`). Everything is mapped back onto
	 * [ExternalExtensionRepoEntry] so callers don't care which format the repo uses.
	 */
	suspend fun getExtensions(repoUrl: String, forceRefresh: Boolean = false): List<ExternalExtensionRepoEntry> =
		withContext(Dispatchers.IO) {
			loadEntries(buildIndexUrl(repoUrl), forceRefresh, cacheOnly = false, depth = 0)
		}

	suspend fun getCachedExtensions(repoUrl: String): List<ExternalExtensionRepoEntry> =
		withContext(Dispatchers.IO) {
			loadEntries(buildIndexUrl(repoUrl), forceRefresh = false, cacheOnly = true, depth = 0)
		}

	suspend fun validateStore(repoUrl: String, forceRefresh: Boolean = true): ValidatedExtensionStore =
		withContext(Dispatchers.IO) {
			val normalizedUrl = normalizeExtensionStoreUrl(repoUrl)
			require(normalizedUrl.startsWith("https://")) { "Store index URL must use HTTPS" }
			val indexUrl = buildIndexUrl(normalizedUrl)
			val indexBytes = fetchBytes(indexUrl, forceRefresh, cacheOnly = false)
			val catalog = indexBytes?.let { bytes ->
				parseEntries(indexUrl, bytes, forceRefresh, cacheOnly = false, depth = 0)
			}.orEmpty()
			val info = runCatching {
				indexBytes?.let { parseIndexRepoInfo(normalizedUrl, it) }
			}.getOrNull() ?: fetchRepoInfo(normalizedUrl, forceRefresh)
			ValidatedExtensionStore(
				store = ExtensionStoreRecord(
					id = stableExtensionStoreId(normalizedUrl),
					indexUrl = normalizedUrl,
					name = info?.name ?: extensionStoreUrlLabel(normalizedUrl),
					shortName = info?.shortName,
					fingerprint = info?.fingerprint,
					website = info?.website,
					discord = info?.discord,
				),
				catalog = catalog,
			)
		}

	private fun loadEntries(
		url: String,
		forceRefresh: Boolean,
		cacheOnly: Boolean,
		depth: Int,
	): List<ExternalExtensionRepoEntry> {
		if (depth > MAX_INDEX_HOPS) return emptyList() // guard against index_v2 / list-url cycles
		val bytes = fetchBytes(url, forceRefresh, cacheOnly) ?: return emptyList()
		return parseEntries(url, bytes, forceRefresh, cacheOnly, depth)
	}

	// Protobuf field 1 starts with LF (0x0a). Its length can even equal '[' or '{'.
	// Confirm a whitespace-prefixed JSON document without stripping bytes from binary input.
	private fun indexMarker(bytes: ByteArray): Byte? {
		val first = bytes.firstOrNull() ?: return null
		val start = bytes.indexOfFirst { it.toInt() !in 9..10 && it.toInt() != 13 && it.toInt() != 32 }
		if (start <= 0) return first
		val marker = bytes[start]
		if (marker != OPEN_BRACKET && marker != OPEN_BRACE) return first
		return try {
			json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true))
			marker
		} catch (error: Exception) {
			if (error !is IllegalArgumentException && error !is java.nio.charset.CharacterCodingException) throw error
			// Reject malformed padded JSON unless the complete input is a binary index.
			if (runCatching { protoBuf.decodeFromByteArray<NetworkExtensionStore>(bytes) }.isFailure &&
				runCatching { protoBuf.decodeFromByteArray<NetworkExtensionStore.ExtensionList>(bytes) }.isFailure
			) throw error
			first
		}
	}

	private fun parseEntries(
		url: String,
		bytes: ByteArray,
		forceRefresh: Boolean,
		cacheOnly: Boolean,
		depth: Int,
	): List<ExternalExtensionRepoEntry> = when (indexMarker(bytes)) {
			OPEN_BRACKET -> {
				val text = bytes.decodeToString()
				// A '[' body is either a legacy Mihon index or an LNReader plugin index. The shapes are
				// disjoint (no pkg/apk/code in the latter), so a failed decode IS the discriminator.
				val asMihon = runCatching { json.decodeFromString<List<ExternalExtensionRepoEntry>>(text) }
				asMihon.getOrNull() ?: runCatching {
					val entries = json.decodeFromString<List<LnStoreEntry>>(text).map(LnStoreEntry::toRepoEntry)
					applyLnPluginCompatibilityOverrides(url, entries)
				}.getOrElse { lnError ->
					// Neither shape fits, so the index is simply malformed. Surface the Mihon error: it
					// names the missing apk/pkg field, which is the actionable one for the common case.
					throw asMihon.exceptionOrNull() ?: lnError
				}
			}
			OPEN_BRACE -> {
				val text = bytes.decodeToString()
				val repoJson = runCatching { json.decodeFromString<ExternalRepoJson>(text) }.getOrNull()
				// A '{' body is either a repo.json (meta / index_v2 pointer) or a store object.
				if (repoJson != null && (repoJson.indexV2 != null || repoJson.meta.signingKeyFingerprint.isNotBlank())) {
					loadEntries(
						repoJson.indexV2 ?: "${getBaseUrl(url)}/index.min.json",
						forceRefresh,
						cacheOnly,
						depth + 1,
					)
				} else {
					storeEntries(json.decodeFromString<NetworkExtensionStore>(text), forceRefresh, cacheOnly, depth)
				}
			}
			null -> emptyList()
			else -> {
				val store = runCatching { protoBuf.decodeFromByteArray<NetworkExtensionStore>(bytes) }.getOrNull()
				if (store != null && (store.extensionList != null || store.extensionListUrl != null)) {
					storeEntries(store, forceRefresh, cacheOnly, depth)
				} else {
					val list = runCatching { protoBuf.decodeFromByteArray<NetworkExtensionStore.ExtensionList>(bytes) }.getOrNull()
					list?.extensions?.map(NetworkExtensionStore.Extension::toRepoEntry)
						?: storeEntries(store ?: NetworkExtensionStore(), forceRefresh, cacheOnly, depth)
				}
			}
		}

	/**
	 * Keeps source-specific workarounds remote and version-scoped instead of bundling plugin code in
	 * the APK. The Chikari 1.0.1 upstream plugin blocks Details until every chapter batch is fetched;
	 * our compatible copy implements parsePage(), letting LnMangaRepository stream long chapter lists.
	 *
	 * The compatibility copy advertises 1.0.1.1 so users who already installed upstream 1.0.1 receive
	 * the optimization exactly once. The override itself is still pinned to upstream 1.0.1 only: as
	 * soon as LNReader publishes 1.0.2+, its own URL and version win automatically.
	 */
	private fun applyLnPluginCompatibilityOverrides(
		indexUrl: String,
		entries: List<ExternalExtensionRepoEntry>,
	): List<ExternalExtensionRepoEntry> {
		if (!indexUrl.contains(LNREADER_REPO_MARKER, ignoreCase = true)) return entries
		return entries.map { entry ->
			if (
				entry.isLnPlugin &&
				entry.packageName == CHIKARI_PLUGIN_ID &&
				entry.versionName == CHIKARI_UPSTREAM_VERSION
			) {
				entry.copy(
					apkName = CHIKARI_OVERRIDE_URL,
					versionName = CHIKARI_OVERRIDE_VERSION,
				)
			} else {
				entry
			}
		}
	}

	private fun storeEntries(
		store: NetworkExtensionStore,
		forceRefresh: Boolean,
		cacheOnly: Boolean,
		depth: Int,
	): List<ExternalExtensionRepoEntry> {
		store.extensionList?.let { return it.extensions.map(NetworkExtensionStore.Extension::toRepoEntry) }
		val listUrl = store.extensionListUrl?.takeIf { it.isNotBlank() } ?: return emptyList()
		if (depth > MAX_INDEX_HOPS) return emptyList()
		val bytes = fetchBytes(listUrl, forceRefresh, cacheOnly) ?: return emptyList()
		val list = when (indexMarker(bytes)) {
			OPEN_BRACE -> json.decodeFromString<NetworkExtensionStore.ExtensionList>(bytes.decodeToString())
			null -> null
			else -> protoBuf.decodeFromByteArray<NetworkExtensionStore.ExtensionList>(bytes)
		}
		return list?.extensions?.map(NetworkExtensionStore.Extension::toRepoEntry).orEmpty()
	}

	/** Fetches [url], throwing on HTTP error; returns decompressed bytes, or null if the body is empty. */
	private fun fetchBytes(url: String, forceRefresh: Boolean, cacheOnly: Boolean = false): ByteArray? {
		val builder = Request.Builder().url(url).get()
		if (cacheOnly) builder.cacheControl(okhttp3.CacheControl.FORCE_CACHE)
		else if (forceRefresh) builder.cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
		okHttpClient.newCall(builder.build()).execute().use { response ->
			if (!response.isSuccessful) {
				throw IllegalStateException("Unable to load repo: HTTP ${response.code}")
			}
			return response.body.bytes().gunzipIfNeeded().takeIf { it.isNotEmpty() }
		}
	}

	private fun ByteArray.gunzipIfNeeded(): ByteArray =
		if (size >= 2 && this[0] == 0x1f.toByte() && this[1] == 0x8b.toByte()) {
			GZIPInputStream(inputStream()).use { it.readBytes() }
		} else {
			this
		}

	/**
	 * Fetches the repo's `repo.json` for its authoritative name + signing fingerprint. Returns null
	 * if the repo doesn't publish one (or it's unreachable) — callers then fall back to URL-derived
	 * naming and install-time provenance.
	 */
	suspend fun fetchRepoInfo(
		repoUrl: String,
		forceRefresh: Boolean = false,
	): ExternalRepoInfo? = withContext(Dispatchers.IO) {
		runCatching {
			val bytes = fetchBytes("${getBaseUrl(repoUrl)}/repo.json", forceRefresh) ?: return@runCatching null
			parseRepoInfo(repoUrl, bytes.decodeToString())
		}.getOrNull()
	}

	private fun parseIndexRepoInfo(repoUrl: String, bytes: ByteArray): ExternalRepoInfo? {
		val store = when (indexMarker(bytes)) {
			OPEN_BRACE -> {
				val text = bytes.decodeToString()
				parseRepoInfo(repoUrl, text)?.let { return it }
				json.decodeFromString<NetworkExtensionStore>(text)
			}
			OPEN_BRACKET, null -> return null
			else -> protoBuf.decodeFromByteArray<NetworkExtensionStore>(bytes)
		}
		return store.takeIf { it.name.isNotBlank() && it.signingKey.isNotBlank() }?.let {
			ExternalRepoInfo(
				url = repoUrl,
				name = it.name,
				shortName = it.badgeLabel.ifBlank { null },
				fingerprint = it.signingKey,
				website = it.contact?.website?.takeIf(String::isNotBlank),
				discord = it.contact?.discord?.takeIf(String::isNotBlank),
			)
		}
	}

	/**
	 * Resolves the APK download URL for an extension.
	 * Follows the Mihon convention: APKs are stored at `${baseRepoUrl}/apk/${apkName}`.
	 * If [apkName] is already an absolute URL it is returned unchanged.
	 */
	fun resolveApkUrl(repoUrl: String, apkName: String): String {
		if (apkName.startsWith("http://") || apkName.startsWith("https://")) {
			return apkName
		}
		val base = getBaseUrl(repoUrl)
		return "$base/apk/$apkName"
	}

	/**
	 * Resolves the icon URL for an extension package.
	 * Icons are stored at `${baseRepoUrl}/icon/${packageName}.png`.
	 */
	fun resolveIconUrl(repoUrl: String, packageName: String): String {
		val base = getBaseUrl(repoUrl)
		return "$base/icon/$packageName.png"
	}

	/**
	 * Ensures the repo URL points to an index file (index.min.json or index.pb).
	 * Accepts both the base URL and the full index URL.
	 */
	private fun buildIndexUrl(repoUrl: String): String {
		val base = repoUrl.trimEnd('/')
		return when {
			base.endsWith(".json") || base.endsWith(".pb") -> base
			else -> "$base/index.min.json"
		}
	}

	/**
	 * Returns the base repo URL (without the trailing /index.min.json, /index.pb or other filename).
	 */
	private fun getBaseUrl(repoUrl: String): String {
		val trimmed = repoUrl.trimEnd('/')
		return when {
			trimmed.endsWith(".json") || trimmed.endsWith(".pb") -> trimmed.substringBeforeLast('/')
			else -> trimmed
		}
	}

	private companion object {
		const val OPEN_BRACKET: Byte = 91 // '[' — legacy JSON array index
		const val OPEN_BRACE: Byte = 123 // '{' — JSON object (repo.json or store); else protobuf
		const val MAX_INDEX_HOPS = 3
		const val LNREADER_REPO_MARKER = "lnreader/lnreader-plugins"
		const val CHIKARI_PLUGIN_ID = "chikari"
		const val CHIKARI_UPSTREAM_VERSION = "1.0.1"
		const val CHIKARI_OVERRIDE_VERSION = "1.0.1.1"
		const val CHIKARI_OVERRIDE_URL =
			"https://raw.githubusercontent.com/Noirero/Miyorare/c0ff2b87e3b334f368735a0bd92730388eda1bd3/extensions/lnreader/chikari.js"
	}
}

data class ValidatedExtensionStore(
	val store: ExtensionStoreRecord,
	val catalog: List<ExternalExtensionRepoEntry>,
)
