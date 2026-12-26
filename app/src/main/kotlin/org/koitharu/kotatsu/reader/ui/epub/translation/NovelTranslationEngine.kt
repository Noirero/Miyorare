package org.koitharu.kotatsu.reader.ui.epub.translation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.koitharu.kotatsu.core.network.CurlLoggingInterceptor
import org.koitharu.kotatsu.core.network.GZipInterceptor
import org.koitharu.kotatsu.core.network.RateLimitInterceptor
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A single text segment requested by the Novel reader. */
data class NovelTranslationRequest(
	val text: String,
	val sourceLanguage: String,
	val targetLanguage: String,
	val style: NovelTranslationStyle = NovelTranslationStyle.NATURAL,
	val contextAware: Boolean = false,
	val beforeContext: String = "",
	val afterContext: String = "",
)

interface NovelTranslationEngine {
	suspend fun translate(request: NovelTranslationRequest): String
	suspend fun listModels(): List<String> = emptyList()
}

/** Optional provider contract for one real provider request containing multiple independent texts. */
interface NovelTranslationBatchEngine {
	suspend fun translateBatch(requests: List<NovelTranslationRequest>): List<String>
}

/** Immutable output-affecting AI configuration used by one translation operation. */
data class NovelAiTranslationConfiguration(
	val provider: NovelAiProvider,
	val model: String,
	val baseUrlOverride: String,
	val deeplFreeApi: Boolean,
) {
	val resolvedBaseUrl: String
		get() = when {
			baseUrlOverride.isNotEmpty() -> baseUrlOverride
			provider == NovelAiProvider.DEEPL && !deeplFreeApi -> DEEPL_PAID_BASE_URL
			else -> provider.defaultBaseUrl.trimEnd('/')
		}

	companion object {
		fun from(settings: NovelTranslationSettings): NovelAiTranslationConfiguration {
			val provider = settings.provider
			val rawModel = settings.model(provider).trim()
			val model = if (provider == NovelAiProvider.GEMINI) rawModel.removePrefix("models/") else rawModel
			return NovelAiTranslationConfiguration(
				provider = provider,
				model = model,
				baseUrlOverride = settings.baseUrlOverride(provider).trim().trimEnd('/'),
				deeplFreeApi = settings.deeplFreeApi,
			)
		}
	}
}

/**
 * Existing Miyorare online translator, generalized so the Reader is no longer limited to a small
 * hard-coded list of language pairs. The endpoint accepts arbitrary supported language codes and
 * `auto` for source-language detection.
 */
class MiyorareOnlineTranslationEngine(
	httpClient: OkHttpClient,
) : NovelTranslationEngine {

	private val client = httpClient.translationClient()

	override suspend fun translate(request: NovelTranslationRequest): String {
		if (request.text.isBlank()) return request.text
		val source = request.sourceLanguage.ifBlank { NovelTranslationSettings.LANGUAGE_AUTO }
		val target = request.targetLanguage.trim()
		if (target.isEmpty()) throw NovelTranslationException.Configuration("Target language is required")
		if (source != NovelTranslationSettings.LANGUAGE_AUTO && source.equals(target, ignoreCase = true)) {
			return request.text
		}
		val url = ONLINE_TRANSLATE_URL.toHttpUrl().newBuilder()
			.addQueryParameter("client", "gtx")
			.addQueryParameter("sl", source)
			.addQueryParameter("tl", target)
			.addQueryParameter("dt", "t")
			.addQueryParameter("q", request.text)
			.build()
		val response = client.newCall(
			Request.Builder()
				.url(url)
				.header("User-Agent", USER_AGENT)
				.get()
				.build(),
		).await()
		response.use {
			it.requireOnlineSuccessful()
			val root = parseJson(it.body.string()).jsonArray
			val segments = root.getOrNull(0)?.jsonArray
				?: throw NovelTranslationException.InvalidResponse("Online translator returned an invalid response")
			val translated = segments.joinToString("") { segment ->
				segment.jsonArray.getOrNull(0)?.jsonPrimitive?.contentOrNull.orEmpty()
			}
			if (translated.isBlank() && request.text.isNotBlank()) {
				throw NovelTranslationException.InvalidResponse("Online translator returned an empty result")
			}
			return translated
		}
	}

	companion object {
		private const val ONLINE_TRANSLATE_URL = "https://translate.googleapis.com/translate_a/single"
	}
}

/** Optional remote AI/BYOK engine used by the shared translation runtime. */
class NovelAiTranslationEngine(
	httpClient: OkHttpClient,
	private val settings: NovelTranslationSettings,
	private val secrets: NovelTranslationSecrets,
	private val configuration: NovelAiTranslationConfiguration? = null,
) : NovelTranslationEngine, NovelTranslationBatchEngine {

	private val client = httpClient.aiTranslationClient()

	override suspend fun translate(request: NovelTranslationRequest): String {
		if (request.text.isBlank()) return request.text
		val config = currentConfiguration()
		val provider = config.provider
		return when (provider.protocol) {
			NovelAiProtocol.OPENAI_COMPATIBLE -> {
				val apiKey = secrets.get(provider)
					?: throw NovelTranslationException.Configuration("API key is not configured for ${provider.displayName}")
				translateOpenAiCompatible(config, apiKey, request)
			}
			NovelAiProtocol.ANTHROPIC -> {
				val apiKey = secrets.get(provider)
					?: throw NovelTranslationException.Configuration("API key is not configured for ${provider.displayName}")
				translateAnthropic(config, apiKey, request)
			}
			NovelAiProtocol.DEEPL -> {
				val apiKey = secrets.get(provider)
					?: throw NovelTranslationException.Configuration("API key is not configured for ${provider.displayName}")
				translateDeepLBatch(config, apiKey, listOf(request)).single()
			}
		}
	}

	override suspend fun translateBatch(requests: List<NovelTranslationRequest>): List<String> {
		if (requests.isEmpty()) return emptyList()
		val config = currentConfiguration()
		val provider = config.provider
		if (provider.protocol != NovelAiProtocol.DEEPL) {
			// Capability metadata prevents this path for non-batch providers. Keep a safe semantic
			// fallback so a future custom resolver cannot accidentally drop work.
			return requests.map { translate(it) }
		}
		val apiKey = secrets.get(provider)
			?: throw NovelTranslationException.Configuration("API key is not configured for ${provider.displayName}")
		return translateDeepLBatch(config, apiKey, requests)
	}

	override suspend fun listModels(): List<String> {
		val config = currentConfiguration()
		return listModels(config, secrets.get(config.provider) ?: return emptyList())
	}

	internal suspend fun listModels(config: NovelAiTranslationConfiguration, apiKey: String): List<String> {
		val provider = config.provider
		if (!provider.supportsModelDiscovery || provider.protocol != NovelAiProtocol.OPENAI_COMPATIBLE) return emptyList()
		val baseUrl = config.resolvedBaseUrl
		if (baseUrl.isBlank()) return emptyList()
		return client.fetchTranslationModels(config.modelsUrl(), apiKey)
			.map { normalizeModelId(provider, it) }
			.filter { it.isNotBlank() }
			.filter { provider != NovelAiProvider.GEMINI || isGeminiTextModelCandidate(it) }
			.distinct()
			.sorted()
	}

	private suspend fun translateOpenAiCompatible(
		config: NovelAiTranslationConfiguration,
		apiKey: String,
		request: NovelTranslationRequest,
	): String {
		val provider = config.provider
		val baseUrl = config.resolvedBaseUrl
		if (baseUrl.isBlank()) throw NovelTranslationException.Configuration("Base URL is required")
		val model = normalizeModelId(provider, config.model)
		if (model.isEmpty()) throw NovelTranslationException.Configuration("Select or enter a model")
		return client.requestChatTranslation(baseUrl, apiKey, model, systemPrompt(request), userPrompt(request))
	}

	private suspend fun translateAnthropic(
		config: NovelAiTranslationConfiguration,
		apiKey: String,
		request: NovelTranslationRequest,
	): String {
		val provider = config.provider
		val model = config.model.trim()
		if (model.isEmpty()) throw NovelTranslationException.Configuration("Select or enter a Claude model")
		val baseUrl = config.resolvedBaseUrl
		val body = buildJsonObject {
			put("model", model)
			put("max_tokens", 4096)
			put("system", systemPrompt(request))
			put("messages", buildJsonArray {
				add(buildJsonObject {
					put("role", "user")
					put("content", userPrompt(request))
				})
			})
		}
		val response = client.newCall(
			Request.Builder()
				.url(baseUrl.toHttpUrl().newBuilder().addPathSegment("messages").build())
				.header("x-api-key", apiKey)
				.header("anthropic-version", ANTHROPIC_VERSION)
				.header("User-Agent", USER_AGENT)
				.post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
				.build(),
		).await()
		response.use {
			it.requireSuccessful()
			val root = parseJson(it.body.string()).jsonObject
			val content = root["content"]?.jsonArray.orEmpty()
				.mapNotNull { part -> part.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
				.joinToString("")
			if (content.isBlank()) throw NovelTranslationException.InvalidResponse("Claude returned an empty result")
			return content.trim()
		}
	}

	/** DeepL's documented text[] contract returns translations in the same request order. */
	private suspend fun translateDeepLBatch(
		config: NovelAiTranslationConfiguration,
		apiKey: String,
		requests: List<NovelTranslationRequest>,
	): List<String> {
		if (requests.isEmpty()) return emptyList()
		val first = requests.first()
		val target = first.targetLanguage.trim()
		if (target.isEmpty()) throw NovelTranslationException.Configuration("Target language is required")
		if (requests.any { !it.targetLanguage.equals(first.targetLanguage, ignoreCase = true) }) {
			throw NovelTranslationException.Configuration("Batch translation requires one target language")
		}
		val normalizedSource = first.sourceLanguage.takeUnless {
			it.isBlank() || it == NovelTranslationSettings.LANGUAGE_AUTO
		}?.uppercase()
		if (requests.any { request ->
			val source = request.sourceLanguage.takeUnless {
				it.isBlank() || it == NovelTranslationSettings.LANGUAGE_AUTO
			}?.uppercase()
			source != normalizedSource
		}) {
			throw NovelTranslationException.Configuration("Batch translation requires one source language policy")
		}
		val body = buildJsonObject {
			put("text", buildJsonArray { requests.forEach { add(JsonPrimitive(it.text)) } })
			put("target_lang", target.uppercase())
			normalizedSource?.let { put("source_lang", it) }
		}
		val response = client.newCall(
			Request.Builder()
				.url(config.resolvedBaseUrl.toHttpUrl().newBuilder().addPathSegment("translate").build())
				.header("Authorization", "DeepL-Auth-Key $apiKey")
				.header("User-Agent", USER_AGENT)
				.post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
				.build(),
		).await()
		response.use {
			it.requireSuccessful()
			val root = parseJson(it.body.string()).jsonObject
			val translated = root["translations"]?.jsonArray.orEmpty().map { item ->
				item.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
			}
			if (translated.size != requests.size || translated.any { it.isBlank() }) {
				throw NovelTranslationException.InvalidResponse("DeepL returned an incomplete batch result")
			}
			return translated
		}
	}

	private fun currentConfiguration(): NovelAiTranslationConfiguration =
		configuration ?: NovelAiTranslationConfiguration.from(settings)

	private fun normalizeModelId(provider: NovelAiProvider, rawModel: String): String {
		val value = rawModel.trim()
		return if (provider == NovelAiProvider.GEMINI) value.removePrefix("models/") else value
	}

	private fun isGeminiTextModelCandidate(model: String): Boolean {
		if (!model.startsWith("gemini-", ignoreCase = true)) return false
		val value = model.lowercase()
		return GEMINI_NON_TEXT_MODEL_MARKERS.none(value::contains)
	}

	private fun systemPrompt(request: NovelTranslationRequest): String {
		val style = when (request.style) {
			NovelTranslationStyle.NATURAL -> "natural and fluent while preserving meaning, names, tone, and formatting"
			NovelTranslationStyle.LITERAL -> "literal and close to the source wording while remaining understandable"
			NovelTranslationStyle.NOVEL -> "polished for novel prose and dialogue while preserving meaning, characterization, names, honorifics, and paragraph breaks"
		}
		val source = request.sourceLanguage.takeUnless { it.isBlank() || it == NovelTranslationSettings.LANGUAGE_AUTO }
			?: "automatically detected source language"
		return "You are Miyorare's translation engine. Translate from $source to ${request.targetLanguage}. " +
			"Use a $style translation. Return only the translated text for <translate>, with no notes, headings, quotes, explanations, or markdown. " +
			"Do not translate text inside <context_before> or <context_after>; those blocks exist only to resolve references and tone."
	}

	private fun userPrompt(request: NovelTranslationRequest): String = buildString {
		if (request.contextAware && request.beforeContext.isNotBlank()) {
			append("<context_before>\n")
			append(request.beforeContext.take(MAX_CONTEXT_CHARS))
			append("\n</context_before>\n")
		}
		append("<translate>\n")
		append(request.text)
		append("\n</translate>")
		if (request.contextAware && request.afterContext.isNotBlank()) {
			append("\n<context_after>\n")
			append(request.afterContext.take(MAX_CONTEXT_CHARS))
			append("\n</context_after>")
		}
	}

	companion object {
		private const val ANTHROPIC_VERSION = "2023-06-01"
		private const val MAX_CONTEXT_CHARS = 4000
		private val GEMINI_NON_TEXT_MODEL_MARKERS = listOf(
			"image",
			"audio",
			"tts",
			"computer-use",
			"deep-research",
			"embedding",
			"live",
		)
	}
}

internal suspend fun OkHttpClient.requestChatTranslation(
	baseUrl: String,
	apiKey: String,
	model: String,
	system: String,
	user: String,
): String {
	val body = buildJsonObject {
		put("model", model)
		put("stream", false)
		put("messages", buildJsonArray {
			add(buildJsonObject {
				put("role", "system")
				put("content", system)
			})
			add(buildJsonObject {
				put("role", "user")
				put("content", user)
			})
		})
	}
	val request = Request.Builder()
		.url(baseUrl.toHttpUrl().newBuilder().addPathSegments("chat/completions").build())
		.header("Authorization", "Bearer $apiKey")
		.header("Accept", "application/json")
		.header("User-Agent", USER_AGENT)
		.post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
		.build()
	// Keep cancellation attached until the last event, including while waiting for body bytes.
	return suspendCancellableCoroutine { continuation ->
		val call = newCall(request)
		continuation.invokeOnCancellation { call.cancel() }
		call.enqueue(object : Callback {
			override fun onFailure(call: Call, e: IOException) {
				continuation.resumeWithException(e)
			}

			override fun onResponse(call: Call, response: Response) {
				continuation.resumeWith(runCatching {
					response.use {
						it.requireSuccessful()
						it.readChatTranslation()
					}
				})
			}
		})
	}
}

internal fun NovelAiTranslationConfiguration.modelsUrl() =
	resolvedBaseUrl.normalizedTranslationBase().toHttpUrl().newBuilder().addPathSegment("models").build()

// Both dialog actions start on Main. OkHttp resumes await() as soon as the
// headers arrive, so reading the remaining bytes and parsing must stay on IO.
internal suspend fun OkHttpClient.fetchTranslationModels(url: HttpUrl, apiKey: String): List<String> =
	withContext(Dispatchers.IO) {
		val request = Request.Builder()
			.url(url)
			.header("Authorization", "Bearer $apiKey")
			.header("User-Agent", USER_AGENT)
			.build()
		newCall(request).await().use { response ->
			response.requireSuccessful()
			parseTranslationModels(response.body.string(), apiKey)
		}
	}

private fun parseTranslationModels(body: String, apiKey: String): List<String> {
	// Only id is required. Ignore nested metadata, including created and owned_by.
	val root = parseJson(body.removePrefix("\uFEFF"))
	val data = (root as? JsonObject)?.get("data") as? JsonArray ?: root as? JsonArray
		?: throw NovelTranslationException.InvalidResponse("Missing model list")
	val ids = data.mapNotNull { item ->
		val id = (item as? JsonObject)?.get("id") as? JsonPrimitive
		id?.takeIf { it.isString }?.content?.trim()?.takeIf {
			it.isNotEmpty() && !it.any(Char::isISOControl) && !it.containsTranslationKey(apiKey)
		}
	}
	if (data.isNotEmpty() && ids.isEmpty()) throw NovelTranslationException.InvalidResponse("Invalid model list")
	return ids
}

sealed class NovelTranslationException(message: String) : IOException(message) {
	class Configuration(message: String) : NovelTranslationException(message)
	class Authentication(val statusCode: Int = 401) : NovelTranslationException("The translation API key was rejected")
	class RateLimited(val retryAfterSeconds: Long?) : NovelTranslationException(
		retryAfterSeconds?.let { "Translation provider rate limit reached. Retry after ${it}s" }
			?: "Translation provider rate limit reached",
	)
	class ProviderUnavailable(val statusCode: Int) : NovelTranslationException("Translation provider is unavailable (HTTP $statusCode)")
	class RequestRejected(val statusCode: Int) : NovelTranslationException("Translation request was rejected (HTTP $statusCode)")
	class InvalidResponse(message: String) : NovelTranslationException(message)
}

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private const val USER_AGENT = "Mozilla/5.0 (Android) Miyorare"
private const val DEEPL_PAID_BASE_URL = "https://api.deepl.com/v2"
private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

private fun parseJson(body: String) = try {
	JSON.parseToJsonElement(body)
} catch (error: Exception) {
	throw NovelTranslationException.InvalidResponse("Translation provider returned invalid JSON")
}

private fun OkHttpClient.translationClient(): OkHttpClient = newBuilder().apply {
	// The debug base client has a cURL interceptor that logs headers and request bodies. Translation
	// requests can contain BYOK credentials and private reading text, so never inherit that logger.
	interceptors().removeAll { it is CurlLoggingInterceptor }
	connectTimeout(20, TimeUnit.SECONDS)
	readTimeout(60, TimeUnit.SECONDS)
	writeTimeout(30, TimeUnit.SECONDS)
	callTimeout(75, TimeUnit.SECONDS)
}.build()

internal fun OkHttpClient.aiTranslationClient(): OkHttpClient = translationClient().newBuilder().apply {
	// Source interceptors label uncompressed requests as gzip and consume HTTP 429.
	// Keep the AI request and its response intact, including Retry-After.
	interceptors().removeAll { it is GZipInterceptor || it is RateLimitInterceptor }
	followRedirects(false)
	addInterceptor { chain ->
		val request = chain.request()
		if (!request.url.allowedForTranslation) throw TranslationCleartextDenied()
		chain.proceed(request)
	}
	// Check the actual route before sending credentials, even with custom DNS or a proxy.
	addNetworkInterceptor { chain ->
		val request = chain.request()
		if (!request.url.isHttps) {
			val route = chain.connection()?.route()
			if (!request.url.allowedForTranslation || route?.proxy?.type() != Proxy.Type.DIRECT ||
				route.socketAddress.address?.isLoopbackAddress != true
			) throw TranslationCleartextDenied()
		}
		chain.proceed(request)
	}
}.build()

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
	continuation.invokeOnCancellation { cancel() }
	enqueue(object : Callback {
		override fun onFailure(call: Call, e: IOException) {
			if (continuation.isActive) continuation.resumeWithException(e)
		}

		override fun onResponse(call: Call, response: Response) {
			if (continuation.isActive) continuation.resume(response) else response.close()
		}
	})
}

internal fun onlineTranslationFailure(statusCode: Int, retryAfter: String?): NovelTranslationException = when (statusCode) {
	403 -> NovelTranslationException.ProviderUnavailable(statusCode)
	408 -> NovelTranslationException.RequestRejected(statusCode)
	429 -> NovelTranslationException.RateLimited(retryAfter?.toLongOrNull())
	in 500..599 -> NovelTranslationException.ProviderUnavailable(statusCode)
	else -> NovelTranslationException.RequestRejected(statusCode)
}

private fun Response.requireOnlineSuccessful() {
	if (isSuccessful) return
	throw onlineTranslationFailure(code, headers["Retry-After"])
}

private fun Response.requireSuccessful() {
	if (isSuccessful) return
	when (code) {
		401, 403 -> throw NovelTranslationException.Authentication(code)
		429 -> throw NovelTranslationException.RateLimited(
			parseRetryAfterMillis(headers["Retry-After"], System.currentTimeMillis())?.let { it / 1000 },
		)
		in 500..599 -> throw NovelTranslationException.ProviderUnavailable(code)
		else -> throw NovelTranslationException.RequestRejected(code)
	}
}
