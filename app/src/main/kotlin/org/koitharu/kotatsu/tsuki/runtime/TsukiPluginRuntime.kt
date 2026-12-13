package org.koitharu.kotatsu.tsuki.runtime

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.HttpStatusException
import org.koitharu.kotatsu.core.exceptions.CloudFlareBlockedException
import org.koitharu.kotatsu.core.exceptions.CloudFlareProtectedException
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions
import org.koitharu.kotatsu.tsuki.TsukiPluginClassLoader
import org.koitharu.kotatsu.tsuki.TsukiPluginManager
import org.koitharu.kotatsu.tsuki.TsukiPluginValidator
import org.koitharu.kotatsu.tsuki.model.TsukiCompatibilityStatus
import org.koitharu.kotatsu.tsuki.model.TsukiMangaSource
import org.koitharu.kotatsu.tsuki.model.TsukiPluginDescriptor
import org.koitharu.kotatsu.tsuki.model.TsukiPluginState
import org.koitharu.kotatsu.tsuki.model.TsukiSourceIdentity
import tsuki.MangaParser
import tsuki.model.MangaListFilter
import tsuki.model.MangaSource
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.net.IDN
import java.util.LinkedHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lazy Tsuki 1.0.5 runtime. Installing/scanning metadata never reaches this class loader path.
 *
 * At most four plugin class loaders and eight parser instances are retained. A changed or
 * reinstalled artifact invalidates the old class loader and every parser created from it on the
 * next access, even when the replacement JAR happens to have the same SHA-256.
 */
@Singleton
class TsukiPluginRuntime @Inject constructor(
	@ApplicationContext private val context: Context,
	private val pluginManager: TsukiPluginManager,
	@BaseHttpClient private val baseHttpClient: OkHttpClient,
	private val cookieJar: CookieJar,
	private val webViewExecutor: TsukiWebViewExecutor,
) {

	data class ParserHandle internal constructor(
		val source: TsukiMangaSource,
		val rawSource: MangaSource,
		val parser: MangaParser,
		val httpClient: OkHttpClient,
	)

	private data class LoadedPlugin(
		val descriptor: TsukiPluginDescriptor,
		val loader: TsukiPluginClassLoader,
		val factory: Method,
		val rawSources: Map<String, MangaSource>,
		val context: MiyorareTsukiLoaderContext,
		val httpClient: OkHttpClient,
	)

	private data class PreflightResult(
		val httpStatus: Int?,
		val failure: OfficialGlobalDiagnostic? = null,
	)

	private class UntrustedProbeRedirectException(target: String) :
		IOException("Probe redirected to untrusted host: $target")

	private val lock = Any()
	private val loadedPlugins = object : LinkedHashMap<String, LoadedPlugin>(MAX_LOADED_PLUGINS + 1, 0.75f, true) {}
	private val parserCache = object : LinkedHashMap<String, ParserHandle>(MAX_CACHED_PARSERS + 1, 0.75f, true) {}

	fun peekHandle(source: TsukiMangaSource): ParserHandle? {
		val current = pluginManager.findPlugin(source.plugin.provider, source.pluginId) ?: run {
			synchronized(lock) { evictPluginLocked(source.plugin.storageKey) }
			return null
		}
		if (current.state != TsukiPluginState.ENABLED ||
			current.compatibility != TsukiCompatibilityStatus.COMPATIBLE
		) {
			return null
		}
		return synchronized(lock) {
			val cached = parserCache[source.name] ?: return@synchronized null
			if (sameRuntimeArtifact(cached.source.plugin, current)) {
				cached
			} else {
				parserCache.remove(source.name)
				null
			}
		}
	}

	fun getHandle(source: TsukiMangaSource): ParserHandle {
		if (source.diagnosticTest) return createDiagnosticHandle(source)
		val current = requireUsablePlugin(source.plugin)
		val descriptor = current.sources.firstOrNull { it.name == source.descriptor.name && !it.isBroken }
			?: error("Tsuki source ${source.descriptor.name} is no longer provided by ${current.displayName}")
		val freshSource = TsukiMangaSource(current, descriptor)
		val parser = createParser(current, descriptor.name)
		return synchronized(lock) {
			parserCache[freshSource.name] ?: error("Tsuki parser cache lost ${freshSource.name}")
		}.also { check(it.parser === parser) }
	}

	/**
	 * Build a parser for a one-off diagnostic test of a broken source.
	 *
	 * Mirrors the official Global probe path ([createOfficialGlobalProbeParser]): the parser is
	 * created straight from the loaded plugin and is deliberately kept out of [parserCache], so
	 * a diagnostic parser can never leak into normal source resolution. Unlike [createParser],
	 * the broken flag does not reject the source and no failure here marks the source or the
	 * plugin broken — a dead site must fail as an ordinary network/parser error shown to the
	 * user, which is exactly the evidence the test exists to produce.
	 */
	private fun createDiagnosticHandle(source: TsukiMangaSource): ParserHandle {
		val current = requireUsablePlugin(source.plugin)
		val descriptor = current.sources.firstOrNull { it.name == source.descriptor.name }
			?: error("Tsuki source ${source.descriptor.name} is no longer provided by ${current.displayName}")
		val diagnosticSource = TsukiMangaSource(current, descriptor, diagnosticTest = true)
		val loaded = loadPlugin(current)
		val rawSource = loaded.rawSources[descriptor.name]
			?: error("Tsuki plugin ${current.displayName} has no source ${descriptor.name}")
		val parser = try {
			(loaded.factory.invoke(null, rawSource, loaded.context) as? MangaParser)
				?: error("Tsuki factory returned an unexpected parser type")
		} catch (e: InvocationTargetException) {
			throw e.targetException ?: e
		}
		check(parser.source.name == rawSource.name) {
			"Tsuki factory returned parser for ${parser.source.name} instead of ${rawSource.name}"
		}
		return ParserHandle(
			source = diagnosticSource,
			rawSource = rawSource,
			parser = parser,
			httpClient = loaded.httpClient,
		)
	}

	internal fun createParser(plugin: TsukiPluginDescriptor, sourceName: String): MangaParser {
		val current = requireUsablePlugin(plugin)
		val identity = TsukiSourceIdentity(current.provider, current.pluginId, sourceName)
		val key = identity.storedName
		synchronized(lock) {
			parserCache[key]?.let { cached ->
				if (sameRuntimeArtifact(cached.source.plugin, current)) {
					return cached.parser
				}
				parserCache.remove(key)
			}
		}

		val loaded = loadPlugin(current)
		val rawSource = loaded.rawSources[sourceName] ?: run {
			markSourceBrokenSafely(identity, current)
			error("Tsuki plugin ${current.displayName} has no source $sourceName")
		}
		val sourceDescriptor = current.sources.firstOrNull { it.name == sourceName } ?: run {
			markSourceBrokenSafely(identity, current)
			error("Missing metadata for Tsuki source $sourceName")
		}
		val parser = try {
			val result = loaded.factory.invoke(null, rawSource, loaded.context)
			(result as? MangaParser) ?: run {
				markSourceBrokenSafely(identity, current)
				error("Tsuki factory returned an unexpected parser type")
			}
		} catch (e: InvocationTargetException) {
			val cause = e.targetException
			if (cause is LinkageError || cause is ClassCastException) {
				markSourceBrokenSafely(identity, current)
			}
			throw cause
		} catch (e: ReflectiveOperationException) {
			markSourceBrokenSafely(identity, current)
			throw e
		} catch (e: IllegalArgumentException) {
			// Method.invoke argument/signature mismatch is an ABI failure. Plugin-thrown
			// IllegalArgumentException arrives wrapped in InvocationTargetException above.
			markSourceBrokenSafely(identity, current)
			throw e
		} catch (e: LinkageError) {
			markSourceBrokenSafely(identity, current)
			throw e
		}
		if (parser.source.name != rawSource.name) {
			markSourceBrokenSafely(identity, current)
			error("Tsuki factory returned parser for ${parser.source.name} instead of ${rawSource.name}")
		}

		// An uninstall/update may have raced the reflective factory invocation. Never publish a parser
		// produced by an artifact that is no longer the current enabled plugin generation.
		val latest = requireUsablePlugin(current)
		require(sameRuntimeArtifact(latest, current)) {
			"Tsuki plugin ${current.displayName} changed while creating parser $sourceName"
		}
		val latestSource = latest.sources.firstOrNull { it.name == sourceName && !it.isBroken }
			?: error("Tsuki source $sourceName changed while creating its parser")
		val handle = ParserHandle(
			source = TsukiMangaSource(latest, latestSource),
			rawSource = rawSource,
			parser = parser,
			httpClient = loaded.httpClient,
		)
		synchronized(lock) {
			parserCache[key]?.let { cached ->
				if (sameRuntimeArtifact(cached.source.plugin, latest)) {
					return cached.parser
				}
				parserCache.remove(key)
			}
			parserCache[key] = handle
			trimParserCache()
		}
		return parser
	}

	internal fun rawSources(plugin: TsukiPluginDescriptor): List<MangaSource> =
		loadPlugin(plugin).rawSources.values.toList()

	fun getRequestHeaders(source: TsukiMangaSource): Headers = getHandle(source).parser.getRequestHeaders()

	fun getHttpClient(source: TsukiMangaSource): OkHttpClient = getHandle(source).httpClient

	fun createTaggedRequest(source: TsukiMangaSource, url: String): Request {
		val handle = getHandle(source)
		return Request.Builder()
			.url(url)
			// Tsuki's interceptor/factory needs the plugin-native source.
			.tag(MangaSource::class.java, handle.rawSource)
			// Miyorare's Cloudflare/captcha stack needs the stable namespaced source identity.
			.tag(org.koitharu.kotatsu.parsers.model.MangaSource::class.java, handle.source)
			.build()
	}

	fun getOfficialGlobalSettings(source: TsukiMangaSource): OfficialGlobalSourceSettingsSnapshot? {
		if (!OfficialGlobalSourceResilience.supports(source)) return null
		val handle = getHandle(source)
		val config = handle.parser.config as? TsukiSourceConfig ?: return null
		val presets = handle.parser.configKeyDomain.presetValues.toList()
		val active = handle.parser.domain
		return OfficialGlobalSourceSettingsSnapshot(
			sourceTitle = handle.source.displayName,
			packName = handle.source.plugin.displayName,
			packVersion = handle.source.plugin.version.takeIf { it.isNotBlank() && it != "unknown" },
			providerName = handle.source.plugin.provider.wireName,
			packLastModified = handle.source.plugin.lastModified.takeIf { it > 0L },
			activeDomain = active,
			presetDomains = presets,
			domainMode = OfficialGlobalSourceResilience.domainMode(active, presets),
			autoMirrorEnabled = config.autoMirrorEnabled,
			requestProfile = config.requestProfile,
			diagnostic = config.readDiagnostic(),
		)
	}

	fun setOfficialGlobalAutoMirror(source: TsukiMangaSource, enabled: Boolean) {
		val handle = requireOfficialGlobalHandle(source)
		(handle.parser.config as TsukiSourceConfig).autoMirrorEnabled = enabled
	}

	fun setOfficialGlobalRequestProfile(source: TsukiMangaSource, profile: OfficialGlobalRequestProfile) {
		val handle = requireOfficialGlobalHandle(source)
		(handle.parser.config as TsukiSourceConfig).requestProfile = profile
	}

	fun resetOfficialGlobalDomain(source: TsukiMangaSource) {
		val handle = requireOfficialGlobalHandle(source)
		(handle.parser.config as TsukiSourceConfig).resetDomain(handle.parser.configKeyDomain)
	}

	fun clearOfficialGlobalDiagnostic(source: TsukiMangaSource) {
		val handle = requireOfficialGlobalHandle(source)
		(handle.parser.config as TsukiSourceConfig).clearDiagnostic()
	}

	suspend fun testOfficialGlobalAddress(source: TsukiMangaSource): OfficialGlobalDiagnostic {
		val handle = requireOfficialGlobalHandle(source)
		val domain = handle.parser.domain
		val testedAt = System.currentTimeMillis()
		val preflight = preflightOfficialGlobalDomain(handle.source, domain, useCookies = true, testedAt = testedAt)
		preflight.failure?.let { return it }
		val status = if (preflight.httpStatus != null && preflight.httpStatus >= 400) {
			OfficialGlobalDiagnosticStatus.HTTP_ERROR
		} else {
			OfficialGlobalDiagnosticStatus.HEALTHY
		}
		return OfficialGlobalDiagnostic(
			domain = domain,
			status = status,
			stage = OfficialGlobalDiagnosticStage.NONE,
			httpStatus = preflight.httpStatus,
			testedAt = testedAt,
		)
	}

	suspend fun validateAndApplyOfficialGlobalTrustedDomain(
		source: TsukiMangaSource,
		domain: String,
	): OfficialGlobalDiagnostic {
		val handle = requireOfficialGlobalHandle(source)
		val trusted = handle.parser.configKeyDomain.presetValues.firstOrNull {
			it.equals(domain, ignoreCase = true)
		} ?: return OfficialGlobalDiagnostic(
			domain = domain,
			status = OfficialGlobalDiagnosticStatus.SOURCE_UNAVAILABLE,
			message = "Domain is not declared by this source",
		)
		val result = probeOfficialGlobalDomain(handle.source, trusted, useCookies = true)
		if (result.isHealthy) {
			val config = handle.parser.config as TsukiSourceConfig
			config.setDomain(handle.parser.configKeyDomain, trusted)
			config.writeDiagnostic(result)
		}
		return result
	}

	suspend fun validateAndApplyOfficialGlobalCustomDomain(
		source: TsukiMangaSource,
		input: String,
	): OfficialGlobalDiagnostic {
		val normalized = OfficialGlobalSourceResilience.normalizeDomainInput(input)
			?: return OfficialGlobalDiagnostic(
				domain = input.trim(),
				status = OfficialGlobalDiagnosticStatus.INVALID_URL,
				message = "Use a bare host or an https URL without a path, query or credentials",
			)
		val handle = requireOfficialGlobalHandle(source)
		// Candidate domains intentionally receive no existing cookies/session. This prevents an
		// untrusted user-entered host from inheriting source credentials before compatibility is proven.
		val result = probeOfficialGlobalDomain(handle.source, normalized, useCookies = false)
		if (result.isHealthy) {
			val config = handle.parser.config as TsukiSourceConfig
			config.setDomain(handle.parser.configKeyDomain, normalized)
			config.writeDiagnostic(result)
		}
		return result
	}

	suspend fun testOfficialGlobalSource(source: TsukiMangaSource): OfficialGlobalDiagnostic {
		val handle = requireOfficialGlobalHandle(source)
		val config = handle.parser.config as TsukiSourceConfig
		val result = probeOfficialGlobalDomain(handle.source, handle.parser.domain, useCookies = true)
		config.writeDiagnostic(result)
		return result
	}

	private fun requireOfficialGlobalHandle(source: TsukiMangaSource): ParserHandle {
		require(OfficialGlobalSourceResilience.supports(source)) {
			"Source ${source.descriptor.name} does not use Miyorare Global resilience"
		}
		val handle = getHandle(source)
		require(handle.parser.config is TsukiSourceConfig) { "Unexpected Tsuki config implementation" }
		return handle
	}

	private suspend fun probeOfficialGlobalDomain(
		source: TsukiMangaSource,
		domain: String,
		useCookies: Boolean,
	): OfficialGlobalDiagnostic {
		val startedAt = System.currentTimeMillis()
		val preflight = preflightOfficialGlobalDomain(source, domain, useCookies, startedAt)
		preflight.failure?.let { return it }
		val baseHttpStatus = preflight.httpStatus?.takeIf { it in 200..399 }
		var stage = OfficialGlobalDiagnosticStage.CATALOGUE
		return try {
			val parser = createOfficialGlobalProbeParser(source, domain, useCookies)
			val order = parser.availableSortOrders.firstOrNull()
				?: return parserMismatch(domain, stage, baseHttpStatus, startedAt, "No catalogue sort order")
			val list = parser.getList(0, order, MangaListFilter.EMPTY)
			val seed = list.firstOrNull()
				?: return parserMismatch(domain, stage, baseHttpStatus, startedAt, "Catalogue returned no items")

			stage = OfficialGlobalDiagnosticStage.DETAILS
			val details = parser.getDetails(seed)
			val chapter = details.chapters?.firstOrNull()
				?: return parserMismatch(domain, stage, baseHttpStatus, startedAt, "Details returned no chapters")

			stage = OfficialGlobalDiagnosticStage.CHAPTERS
			if (chapter.url.isBlank()) {
				return parserMismatch(domain, stage, baseHttpStatus, startedAt, "Chapter URL is empty")
			}

			stage = OfficialGlobalDiagnosticStage.READER
			val pages = parser.getPages(chapter)
			if (pages.isEmpty()) {
				return parserMismatch(domain, stage, baseHttpStatus, startedAt, "Reader returned no pages")
			}
			OfficialGlobalDiagnostic(
				domain = domain,
				status = OfficialGlobalDiagnosticStatus.HEALTHY,
				stage = OfficialGlobalDiagnosticStage.READER,
				httpStatus = baseHttpStatus,
				testedAt = startedAt,
			)
		} catch (e: InvocationTargetException) {
			classifyProbeFailure(domain, stage, baseHttpStatus, startedAt, e.targetException)
		} catch (e: Throwable) {
			classifyProbeFailure(domain, stage, baseHttpStatus, startedAt, e)
		}
	}

	private fun preflightOfficialGlobalDomain(
		source: TsukiMangaSource,
		domain: String,
		useCookies: Boolean,
		testedAt: Long,
	): PreflightResult {
		val root = runCatching { "https://$domain/".toHttpUrl() }.getOrElse {
			return PreflightResult(
				httpStatus = null,
				failure = OfficialGlobalDiagnostic(
					domain = domain,
					status = OfficialGlobalDiagnosticStatus.INVALID_URL,
					testedAt = testedAt,
				),
			)
		}
		val client = baseHttpClient.newBuilder()
			.cookieJar(if (useCookies) cookieJar else CookieJar.NO_COOKIES)
			.followRedirects(false)
			.followSslRedirects(false)
			.build()
		return try {
			client.newCall(
				Request.Builder()
					.url(root)
					.tag(org.koitharu.kotatsu.parsers.model.MangaSource::class.java, source)
					.get()
					.build(),
			).execute().use { response ->
				if (response.code in 300..399) {
					val target = response.header("Location")?.let(root::resolve)
					if (target != null && (!target.host.equals(root.host, ignoreCase = true) || target.port != root.port)) {
						return PreflightResult(
							httpStatus = response.code,
							failure = OfficialGlobalDiagnostic(
								domain = domain,
								status = OfficialGlobalDiagnosticStatus.REDIRECT,
								httpStatus = response.code,
								testedAt = testedAt,
								message = "Redirects to a different host",
							),
						)
					}
				}
				PreflightResult(httpStatus = response.code)
			}
		} catch (e: Throwable) {
			PreflightResult(
				httpStatus = null,
				failure = classifyProbeFailure(
					domain = domain,
					stage = OfficialGlobalDiagnosticStage.NONE,
					httpStatus = null,
					testedAt = testedAt,
					error = e,
				),
			)
		}
	}

	private fun createOfficialGlobalProbeParser(
		source: TsukiMangaSource,
		domain: String,
		useCookies: Boolean,
	): MangaParser {
		val loaded = loadPlugin(source.plugin)
		val rawSource = loaded.rawSources[source.descriptor.name]
			?: error("Tsuki plugin ${source.plugin.displayName} has no source ${source.descriptor.name}")
		val probeRouting = ProbeRoutingInterceptor(source, domain)
		val probeCookieJar = if (useCookies) cookieJar else CookieJar.NO_COOKIES
		val probeClient = baseHttpClient.newBuilder().apply {
			cookieJar(probeCookieJar)
			interceptors().add(0, probeRouting)
		}.build()
		val probeContext = MiyorareTsukiLoaderContext(
			appContext = context,
			plugin = source.plugin,
			runtime = this,
			httpClient = probeClient,
			cookieJar = probeCookieJar,
			webViewExecutor = webViewExecutor,
			domainOverrides = mapOf(rawSource.name to domain),
		)
		val parser = loaded.factory.invoke(null, rawSource, probeContext) as? MangaParser
			?: error("Tsuki factory returned an unexpected parser type")
		require(parser.source.name == rawSource.name) {
			"Tsuki factory returned parser for ${parser.source.name} instead of ${rawSource.name}"
		}
		probeRouting.bind(parser)
		return parser
	}

	private fun parserMismatch(
		domain: String,
		stage: OfficialGlobalDiagnosticStage,
		httpStatus: Int?,
		testedAt: Long,
		message: String,
	): OfficialGlobalDiagnostic = OfficialGlobalDiagnostic(
		domain = domain,
		status = OfficialGlobalDiagnosticStatus.PARSER_MISMATCH,
		stage = stage,
		httpStatus = httpStatus,
		testedAt = testedAt,
		message = message,
	)

	private fun classifyProbeFailure(
		domain: String,
		stage: OfficialGlobalDiagnosticStage,
		httpStatus: Int?,
		testedAt: Long,
		error: Throwable,
	): OfficialGlobalDiagnostic {
		if (error is java.util.concurrent.CancellationException) throw error
		val status = when (error) {
			is UntrustedProbeRedirectException -> OfficialGlobalDiagnosticStatus.REDIRECT
			is CloudFlareProtectedException,
			is CloudFlareBlockedException -> OfficialGlobalDiagnosticStatus.CLOUDFLARE
			is TooManyRequestExceptions,
			is tsuki.exception.TooManyRequestExceptions -> OfficialGlobalDiagnosticStatus.RATE_LIMITED
			is tsuki.exception.AuthRequiredException -> OfficialGlobalDiagnosticStatus.AUTH_REQUIRED
			is tsuki.exception.ParseException -> OfficialGlobalDiagnosticStatus.PARSER_MISMATCH
			is HttpStatusException -> OfficialGlobalDiagnosticStatus.HTTP_ERROR
			is IOException -> OfficialGlobalDiagnosticStatus.NETWORK_ERROR
			else -> OfficialGlobalDiagnosticStatus.SOURCE_UNAVAILABLE
		}
		val code = when {
			status == OfficialGlobalDiagnosticStatus.RATE_LIMITED -> 429
			error is HttpStatusException -> error.statusCode
			else -> httpStatus
		}
		return OfficialGlobalDiagnostic(
			domain = domain,
			status = status,
			stage = stage,
			httpStatus = code,
			testedAt = testedAt,
			message = error.message?.take(160),
		)
	}

	private fun loadPlugin(requested: TsukiPluginDescriptor): LoadedPlugin {
		val current = requireUsablePlugin(requested)
		val key = current.storageKey
		synchronized(lock) {
			loadedPlugins[key]?.let { loaded ->
				if (sameRuntimeArtifact(loaded.descriptor, current)) return loaded
				evictPluginLocked(key)
			}
		}

		return try {
			val jar = pluginManager.pluginJar(current) ?: error("Tsuki plugin JAR is missing: ${current.displayName}")
			val validated = TsukiPluginValidator.validate(jar).getOrThrow()
			require(validated.sha256.equals(current.sha256, ignoreCase = true)) {
				"Tsuki plugin checksum changed after validation"
			}
			require(validated.fileSize == current.fileSize) { "Tsuki plugin size changed after validation" }

			val loader = TsukiPluginClassLoader(
				dexPath = jar.absolutePath,
				optimizedDirectory = context.codeCacheDir.absolutePath,
				parent = context.classLoader,
			)
			val factoryClass = loader.loadClass(TsukiPluginClassLoader.MODERN_FACTORY)
			val sourceEnum = loader.loadClass(TsukiPluginClassLoader.MODERN_SOURCE_ENUM)
			val loaderContextClass = loader.loadClass(TsukiPluginClassLoader.MODERN_CONTEXT)
			val factory = factoryClass.getMethod("newParser", sourceEnum, loaderContextClass)
			val compiledRawSources = sourceEnum.enumConstants.orEmpty()
				.mapNotNull { it as? MangaSource }
				.associateBy { it.name }
			require(compiledRawSources.isNotEmpty()) { "Tsuki plugin exposes no modern sources" }

			// Ordinary UMA/Gekkoushi plugins expose every enum constant, so expectedNames equals the
			// compiled set as before. Official combined Miyorare packs may additionally retain hidden
			// Gekkoushi constants solely for compile-time dependency compatibility. Their installed
			// descriptor was already filtered from META-INF/miyorare-pack.json by TsukiPluginProbe.
			val expectedNames = current.sources.asSequence().map { it.name }.toSet()
			val missingNames = expectedNames - compiledRawSources.keys
			require(missingNames.isEmpty()) {
				"Tsuki plugin source metadata changed after installation; missing ${missingNames.sorted().joinToString()}"
			}
			val rawSources = compiledRawSources.filterKeys { it in expectedNames }
			require(rawSources.keys == expectedNames) {
				"Tsuki plugin source metadata changed after installation; reinstall the plugin"
			}

			val routingInterceptor = RoutingInterceptor(this, current)
			val resilienceInterceptor = OfficialGlobalSourceNetworkPolicyInterceptor(this, current)
			val client = baseHttpClient.newBuilder().apply {
				// Routing supplies parser headers first. Resilience may replay only the four explicitly
				// supported Global sources; Cloudflare/rate-limit/base interceptors stay downstream.
				interceptors().add(0, resilienceInterceptor)
				interceptors().add(0, routingInterceptor)
			}.build()
			val loaderContext = MiyorareTsukiLoaderContext(
				appContext = context,
				plugin = current,
				runtime = this,
				httpClient = client,
				cookieJar = cookieJar,
				webViewExecutor = webViewExecutor,
			)
			val loaded = LoadedPlugin(current, loader, factory, rawSources, loaderContext, client)

			// Do not put a completed class loader into cache if its plugin was removed, disabled or
			// replaced while dex/reflection work was in progress.
			val latest = requireUsablePlugin(current)
			require(sameRuntimeArtifact(latest, current)) {
				"Tsuki plugin ${current.displayName} changed while loading"
			}
			synchronized(lock) {
				loadedPlugins[key]?.let { existing ->
					if (sameRuntimeArtifact(existing.descriptor, latest)) return existing
					evictPluginLocked(key)
				}
				loadedPlugins[key] = loaded
				trimPluginCache()
			}
			loaded
		} catch (e: Exception) {
			markPluginBrokenSafely(current, e)
			throw e
		} catch (e: LinkageError) {
			markPluginBrokenSafely(current, e)
			throw e
		}
	}

	private fun requireUsablePlugin(requested: TsukiPluginDescriptor): TsukiPluginDescriptor {
		val current = pluginManager.findPlugin(requested.provider, requested.pluginId) ?: run {
			synchronized(lock) { evictPluginLocked(requested.storageKey) }
			error("Tsuki plugin ${requested.displayName} is not installed")
		}
		require(current.state == TsukiPluginState.ENABLED) { "Tsuki plugin ${current.displayName} is disabled" }
		require(current.compatibility == TsukiCompatibilityStatus.COMPATIBLE) {
			current.failureReason ?: "Tsuki plugin ${current.displayName} is incompatible"
		}
		return current
	}

	private fun sameRuntimeArtifact(
		left: TsukiPluginDescriptor,
		right: TsukiPluginDescriptor,
	): Boolean = left.sha256.equals(right.sha256, ignoreCase = true) &&
		left.fileSize == right.fileSize &&
		left.lastModified == right.lastModified &&
		left.version == right.version &&
		left.runtimeGeneration == right.runtimeGeneration

	private fun markPluginBrokenSafely(plugin: TsukiPluginDescriptor, error: Throwable) {
		synchronized(lock) { evictPluginLocked(plugin.storageKey) }
		val current = pluginManager.findPlugin(plugin.provider, plugin.pluginId) ?: return
		if (current.state != TsukiPluginState.ENABLED ||
			current.compatibility != TsukiCompatibilityStatus.COMPATIBLE ||
			!sameRuntimeArtifact(current, plugin)
		) {
			return
		}
		runCatching {
			pluginManager.markPluginBroken(
				provider = plugin.provider,
				pluginId = plugin.pluginId,
				reason = "${error.javaClass.simpleName}: ${error.message.orEmpty()}",
			)
		}
	}

	private fun markSourceBrokenSafely(identity: TsukiSourceIdentity, generation: TsukiPluginDescriptor) {
		synchronized(lock) { parserCache.remove(identity.storedName) }
		val current = pluginManager.findPlugin(identity.provider, identity.pluginId) ?: return
		if (current.state != TsukiPluginState.ENABLED ||
			current.compatibility != TsukiCompatibilityStatus.COMPATIBLE ||
			!sameRuntimeArtifact(current, generation)
		) {
			return
		}
		runCatching { pluginManager.markSourceBroken(identity) }
	}

	internal fun findCachedParserForPolicy(plugin: TsukiPluginDescriptor, rawSource: MangaSource): MangaParser? = synchronized(lock) {
		val key = TsukiSourceIdentity(plugin.provider, plugin.pluginId, rawSource.name).storedName
		parserCache[key]
			?.takeIf { sameRuntimeArtifact(it.source.plugin, plugin) }
			?.parser
	}

	private fun trimPluginCache() {
		while (loadedPlugins.size > MAX_LOADED_PLUGINS) {
			val eldest = loadedPlugins.entries.iterator().next().key
			evictPluginLocked(eldest)
		}
	}

	private fun trimParserCache() {
		while (parserCache.size > MAX_CACHED_PARSERS) {
			parserCache.entries.iterator().apply {
				next()
				remove()
			}
		}
	}

	private fun evictPluginLocked(pluginKey: String) {
		val removed = loadedPlugins.remove(pluginKey) ?: return
		val provider = removed.descriptor.provider
		val pluginId = removed.descriptor.pluginId
		parserCache.entries.removeAll { (_, handle) ->
			handle.source.plugin.provider == provider && handle.source.pluginId == pluginId
		}
	}

	private class RoutingInterceptor(
		private val runtime: TsukiPluginRuntime,
		private val plugin: TsukiPluginDescriptor,
	) : Interceptor {

		override fun intercept(chain: Interceptor.Chain): Response {
			val request = chain.request()
			val rawSource = request.tag(MangaSource::class.java)
			val parser = rawSource?.let { runtime.findCachedParserForPolicy(plugin, it) }
			val builder = request.newBuilder()
			if (parser != null) {
				parser.getRequestHeaders().forEach { (name, value) ->
					if (request.header(name) == null) builder.header(name, value)
				}
				// Usagi supplies the parser domain as Referer for every source request. A number of
				// Tsuki/Gekkoushi sites and image CDNs require it even when the parser declares only UA.
				if (builder.build().header("Referer") == null) {
					builder.header("Referer", "https://${IDN.toASCII(parser.domain)}/")
				}
			}
			if (builder.build().header("User-Agent") == null) {
				builder.header("User-Agent", runtime.webViewExecutor.defaultUserAgent ?: tsuki.network.UserAgents.FIREFOX_MOBILE)
			}
			val routed = builder.build()
			return if (parser != null) {
				parser.intercept(ProxyChain(chain, routed))
			} else {
				chain.proceed(routed)
			}
		}
	}

	private inner class ProbeRoutingInterceptor(
		private val source: TsukiMangaSource,
		private val expectedDomain: String,
	) : Interceptor {

		private val expectedBase = "https://$expectedDomain/".toHttpUrl()

		@Volatile
		private var boundParser: MangaParser? = null

		fun bind(parser: MangaParser) {
			boundParser = parser
		}

		override fun intercept(chain: Interceptor.Chain): Response {
			val parser = boundParser
			val request = chain.request()
			val builder = request.newBuilder()
				.tag(org.koitharu.kotatsu.parsers.model.MangaSource::class.java, source)
			if (parser != null) {
				parser.getRequestHeaders().forEach { (name, value) ->
					if (request.header(name) == null) builder.header(name, value)
				}
				if (request.header("Referer") == null) {
					builder.header("Referer", "https://${IDN.toASCII(parser.domain)}/")
				}
			}
			if (request.header("User-Agent") == null) {
				builder.header("User-Agent", webViewExecutor.defaultUserAgent ?: tsuki.network.UserAgents.FIREFOX_MOBILE)
			}
			val routed = builder.build()
			val response = if (parser != null) {
				parser.intercept(ProxyChain(chain, routed))
			} else {
				chain.proceed(routed)
			}
			if (targetsExpectedDomain(routed) && !targetsExpectedDomain(response.request)) {
				val target = response.request.url.toString()
				response.close()
				throw UntrustedProbeRedirectException(target)
			}
			return response
		}

		private fun targetsExpectedDomain(request: Request): Boolean =
			request.url.host.equals(expectedBase.host, ignoreCase = true) && request.url.port == expectedBase.port
	}

	private class ProxyChain(
		private val delegate: Interceptor.Chain,
		private val routedRequest: Request,
	) : Interceptor.Chain by delegate {
		override fun request(): Request = routedRequest
	}

	private companion object {
		const val MAX_LOADED_PLUGINS = 4
		const val MAX_CACHED_PARSERS = 8
	}
}