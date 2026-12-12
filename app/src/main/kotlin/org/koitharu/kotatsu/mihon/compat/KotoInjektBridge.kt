package org.koitharu.kotatsu.mihon.compat

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.kanade.tachiyomi.network.AndroidCookieJar
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import kotlinx.serialization.SerialFormat
import kotlinx.serialization.StringFormat
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import nl.adaptivity.xmlutil.XmlDeclMode
import nl.adaptivity.xmlutil.core.XmlVersion
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.core.network.CacheLimitInterceptor
import org.koitharu.kotatsu.core.network.CloudFlareInterceptor
import org.koitharu.kotatsu.core.network.CommonHeadersInterceptor
import org.koitharu.kotatsu.core.network.GZipInterceptor
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.core.network.RateLimitInterceptor
import org.koitharu.kotatsu.core.network.UserAgentManager
import org.koitharu.kotatsu.core.network.webview.WebViewExecutor
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MihonExtensionNetworkSettings
import org.koitharu.kotatsu.parsers.network.UserAgents
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektModule
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

class KotoNetworkHelper(
	private val context: Context,
	private val baseClient: OkHttpClient,
	private val androidCookieJar: AndroidCookieJar,
	private val userAgentProvider: () -> String = { UserAgents.CHROME_MOBILE },
) : NetworkHelper() {

	/** Expose the cookie jar so extensions can read/write session cookies. */
	override val cookieJar: AndroidCookieJar get() = androidCookieJar

	/**
	 * Never expose Kotatsu's native base here: it contains the app-wide rate limiter. Current Mihon
	 * deprecates the split client because the regular extension client handles Cloudflare safely.
	 */
	override val nonCloudflareClient: OkHttpClient get() = client

	override val client: OkHttpClient = baseClient.newBuilder().apply {
		// Preserve the complete transport configuration (custom TLS trust, certificate pinning,
		// proxy/authenticator, protocols and event listeners), then rebuild only the interceptor
		// chains. A field-by-field Builder reconstruction silently drops those settings.
		interceptors().clear()
		networkInterceptors().clear()
		// Mihon's 30s connect window remains the client-level baseline. The profile interceptor below
		// applies a request-local override (5-60s) without rebuilding this singleton client.
		connectTimeout(MihonExtensionNetworkSettings.STANDARD_CONNECT_TIMEOUT_SECONDS.toLong(), TimeUnit.SECONDS)
		// Mihon caps a complete call at two minutes. Copying only connect/read/write timeouts leaves
		// redirects and retries able to hang indefinitely, which is observably different to extensions.
		callTimeout(2, TimeUnit.MINUTES)
		// Mihon uses one AndroidCookieJar as the extension client's authoritative store. Do the
		// same: merging Kotatsu's separate jar by cookie name can let a stale value override a
		// WebView-issued cookie (mhub_access/cf_clearance), even though the extension just solved
		// the challenge. The single system CookieManager also gives extension-created WebViews and
		// OkHttp the exact shared session semantics extensions are compiled and tested against.
		cookieJar(androidCookieJar)

		// Mirror Mihon's NetworkHelper exactly. UncaughtExceptionInterceptor runs outermost so
		// any non-IOException thrown deeper in the chain (e.g. by an extension interceptor) is
		// wrapped as IOException — extensions' RxJava/retry code expects only IOExceptions.
		addInterceptor(UncaughtExceptionInterceptor())

		// Miyorare-specific user policy sits directly after the outer safety wrapper. It reads the
		// selected global/per-host profile once at request start. Standard adds no host retry/backoff,
		// while Adaptive/Custom only replay idempotent GET/HEAD requests on transient failures.
		addInterceptor(MihonExtensionNetworkPolicyInterceptor(context))

		// Ensure every extension request carries a User-Agent when the source didn't set one,
		// using the same configurable default as Mihon. Added before Cloudflare detection so it
		// runs before the challenge check sees the request.
		addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))

		// Do NOT add IgnoreGzipInterceptor/BrotliInterceptor here: current Mihon removed them,
		// and new keiyoushi extensions (KeiSource core) add their own CompressionInterceptor and
		// hard-fail with "must not be present in default client" if the host still injects them.
		// OkHttp handles gzip transparently on its own. (The app's GZipInterceptor is skipped below.)

		baseClient.interceptors.forEach { interceptor ->
			// Skip GZip (handled by OkHttp) and Kotatsu's CloudFlareInterceptor: the latter throws
			// CloudFlareBlockedException on any 403/503 block page, which aborts extensions (e.g.
			// Kagane) that deliberately request a Cloudflare-fronted page and ignore the result.
			// Cloudflare handling for extensions is done by the dedicated interceptor below instead.
			// Kotatsu throttles its native parsers globally, while Mihon only rate-limits when an
			// extension opts in with OkHttpClient.Builder.rateLimit(). Never leak the app-wide
			// limiter into the shared extension client.
			if (
				interceptor !is GZipInterceptor &&
				interceptor !is CloudFlareInterceptor &&
				interceptor !is RateLimitInterceptor &&
				interceptor !is CommonHeadersInterceptor
			) {
				addInterceptor(interceptor)
			}
		}

		// Use Mihon's own Cloudflare/WebView interceptor. Its response detection, cookie removal,
		// WebView headers, timeout and one-time retry are part of extension-observable behavior.
		addInterceptor(CloudflareInterceptor(context, androidCookieJar, ::defaultUserAgentProvider))

		baseClient.networkInterceptors
			// Kotatsu clamps cache freshness to one hour for native parsers. Mihon preserves the
			// server/extension cache policy, which avoids needless API and cover refetches.
			.filterNot { it is CacheLimitInterceptor }
			.forEach(::addNetworkInterceptor)

		// Some extensions replace the CookieJar on a client derived from NetworkHelper.client.
		// Keep the WebView-authenticated session available even in that case by applying it at the
		// final network-request stage. Network interceptors run again for redirects, so cookies are
		// looked up against the actual destination URL (including image/CDN hosts) instead of the
		// source base URL. Only Cookie is changed; Referer, User-Agent and extension-specific headers
		// remain untouched. A Cookie header the extension set explicitly wins per name (including
		// extensions that use CookieJar.NO_COOKIES and build their own header); WebView cookies only
		// fill in names that are not already present.
		addNetworkInterceptor { chain ->
			val request = chain.request()
			val webViewCookies = androidCookieJar.get(request.url)
			if (webViewCookies.isEmpty()) {
				chain.proceed(request)
			} else {
				val currentCookieHeader = request.header("Cookie")
				val mergedCookieHeader = mergeCookieHeaders(currentCookieHeader, webViewCookies, request.url.host)
				if (mergedCookieHeader == currentCookieHeader) {
					chain.proceed(request)
				} else {
					chain.proceed(
						request.newBuilder()
							.header("Cookie", mergedCookieHeader)
							.build(),
					)
				}
			}
		}
	}.build()

	@Deprecated("The regular client handles Cloudflare by default")
	override val cloudflareClient: OkHttpClient
		get() = client

	override fun defaultUserAgentProvider(): String = userAgentProvider()
}

internal fun mergeCookieHeaders(
	existingHeader: String?,
	webViewCookies: List<Cookie>,
	host: String? = null,
): String {
	val existingCookies = existingHeader
		.orEmpty()
		.split(';')
		.map(String::trim)
		.filter { it.isNotEmpty() }
	val existingCookieNames = existingCookies.asSequence()
		.mapTo(HashSet()) { it.substringBefore('=').trim() }
	val additionalWebViewCookies = webViewCookies
		.filter { cookie -> cookie.name !in existingCookieNames }
		.filterNot { cookie -> isBlockingEhentaiCookie(host, cookie) }
		.map { cookie -> "${cookie.name}=${cookie.value}" }
	return (existingCookies + additionalWebViewCookies).joinToString("; ")
}

/**
 * Opening ExHentai without a valid session makes the site plant blocking cookies
 * (igneous=mystery, the "yay" panda cookie, empty/guest ipb_* values). Those values are
 * persisted in the shared WebView cookie store and were then merged into E-Hentai
 * extension requests, which made e-hentai.org return an empty catalog until app data
 * was cleared. Never forward them: igneous is an exhentai.org-only cookie, yay is never
 * a legitimate session cookie, and empty/guest ipb_* values are not a login. Valid
 * ipb_* values and a real igneous on exhentai.org still pass through unchanged.
 */
internal fun isBlockingEhentaiCookie(host: String?, cookie: Cookie): Boolean {
	val normalizedHost = host?.lowercase() ?: return false
	if (normalizedHost != "e-hentai.org" && normalizedHost != "exhentai.org") return false
	val value = cookie.value.trim()
	return when (cookie.name.lowercase()) {
		"yay" -> true
		"igneous" -> normalizedHost == "e-hentai.org" || value.isEmpty() || value == "mystery"
		"ipb_member_id", "ipb_pass_hash" -> value.isEmpty() || value == "0"
		else -> false
	}
}

@Singleton
class KotoInjektBridge @Inject constructor(
	@ApplicationContext private val context: Context,
	@MangaHttpClient private val httpClient: OkHttpClient,
	private val webViewExecutor: WebViewExecutor,
	private val userAgentManager: UserAgentManager,
) {
	@Volatile
	private var initialized = false

	// Single AndroidCookieJar instance shared across Injekt and KotoNetworkHelper.
	// It wraps Android's system CookieManager so extensions and WebViews share one cookie store.
	private val androidCookieJar = AndroidCookieJar()

	@Synchronized
	fun initialize() {
		if (initialized) return
		val application = context.applicationContext as Application
		val networkHelper = KotoNetworkHelper(
			context = context,
			baseClient = httpClient,
			androidCookieJar = androidCookieJar,
			// Cloudflare binds cf_clearance to the UA that earned it. Keep OkHttp and Mihon's
			// challenge WebView on the same live UA; Random stays fixed for the app session.
			userAgentProvider = {
				val base = userAgentManager.effectiveOverride
					?: webViewExecutor.defaultUserAgent
					?: AppSettings.DEFAULT_MIHON_USER_AGENT
				base
					.replace(Regex("; Android .*?\\)"), "; Android 10; K)")
					.replace(Regex("Version/.* Chrome/"), "Chrome/")
			},
		)
		val json = Json {
			ignoreUnknownKeys = true
			explicitNulls = false
		}
		val xml = XML {
			defaultPolicy {
				ignoreUnknownChildren()
			}
			autoPolymorphic = true
			xmlDeclMode = XmlDeclMode.Charset
			indent = 2
			xmlVersion = XmlVersion.XML10
		}
		val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
		val preferenceStore = AndroidPreferenceStore(context, sharedPreferences)
		Injekt.importModule(object : InjektModule {
			override fun InjektRegistrar.registerInjectables() {
				addSingleton(application)
				addSingletonFactory<Context> { context.applicationContext }
				addSingletonFactory<NetworkHelper> { networkHelper }
				// Direct injections must resolve to the same unthrottled base and cookie jar used by
				// HttpSource.client; returning Kotatsu's native client reintroduces the global limiter.
				addSingletonFactory<OkHttpClient> { networkHelper.client }
				addSingletonFactory<CookieJar> { networkHelper.client.cookieJar }
				// AndroidCookieJar wraps Android's system CookieManager. Extensions that do
				// `val cookieManager: AndroidCookieJar by injectLazy()` (e.g. for custom CF
				// interceptors) need this registration or they crash with a missing-binding error.
				addSingletonFactory<AndroidCookieJar> { androidCookieJar }
				// Extensions compile PreferenceStore as a host-provided service. Register both the
				// typed Mihon facade and its backing default SharedPreferences instance.
				addSingletonFactory<SharedPreferences> { sharedPreferences }
				addSingletonFactory<PreferenceStore> { preferenceStore }
				addSingletonFactory<Json> { json }
				addSingletonFactory<StringFormat> { json }
				addSingletonFactory<SerialFormat> { json }
				// XML serialization (used by extensions that parse XML manga sites)
				addSingletonFactory<XML> { xml }
				// ProtoBuf serialization (used by extensions that use protobuf APIs)
				addSingletonFactory<ProtoBuf> { ProtoBuf }
				// JavaScript engine — uses QuickJS for synchronous, thread-safe JS evaluation.
				// Context and executor params are kept for Injekt/API compat but QuickJS ignores them.
				addSingletonFactory<JavaScriptEngine> { JavaScriptEngine(context) }
			}
		})
		initialized = true
	}
}
