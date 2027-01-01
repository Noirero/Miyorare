package org.koitharu.kotatsu.reader.ui.epub.translation

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koitharu.kotatsu.R
import java.net.UnknownServiceException

internal val HttpUrl.allowedForTranslation: Boolean
	get() = isHttps || host == "127.0.0.1" || host == "localhost"

internal class TranslationCleartextDenied : java.io.IOException("Insecure translation endpoint")

// Terminal limits must reach the reader before the generic 429 retry policy. Never surface the body.
internal fun Response.checkTranslationBudget(provider: NovelAiProvider) {
	if (code !in 400..499) return
	val error = runCatching {
		val root = Json.parseToJsonElement(peekBody(16_384L).string()) as? JsonObject
		root?.get("error") as? JsonObject ?: root
	}.getOrNull()
	val details = error?.get("details") as? JsonObject
	val codes = listOfNotNull(error?.get("code"), error?.get("type"), details?.get("error_code"))
		.mapNotNull { (it as? JsonPrimitive)?.content }
	val message = when {
		code == 456 && provider == NovelAiProvider.DEEPL -> R.string.translation_quota_exhausted
		code == 402 || codes.any { it in setOf("insufficient_balance", "balance_not_enough", "credit_balance_too_low") } ||
			(provider == NovelAiProvider.KIMI && "exceeded_current_quota_error" in codes) -> R.string.translation_balance_exhausted
		codes.any { it in setOf("insufficient_quota", "quota_exceeded", "enforced_spend_limit_reached",
			"billing_hard_limit_reached", "AllocationQuota.FreeTierOnly") } -> R.string.translation_quota_exhausted
		else -> return
	}
	close()
	throw NovelTranslationFailure(NovelTranslationFailureCategory.REQUEST_REJECTED, code,
		message = "Translation budget exhausted", cause = InvalidTranslationInput(message))
}

internal fun String.normalizedTranslationBase() = trim().trimEnd('/')

// A base URL is persisted in ordinary preferences. Credentials belong in the key field only.
internal fun String.translationBase(): HttpUrl? = normalizedTranslationBase().toHttpUrlOrNull()?.takeIf {
	it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
}

// The provider appends its own operation. Preserve tenant and version paths verbatim.
internal fun NovelAiTranslationConfiguration.validatedBase(): HttpUrl? {
	val raw = resolvedBaseUrl.trim()
	if (!raw.startsWith("https://", true) && !raw.startsWith("http://", true)) return null
	val address = raw.substringAfter("://")
	if (address.startsWith('/') || "://" in address || raw.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
	val url = raw.translationBase() ?: return null
	val path = url.pathSegments.joinToString("/", prefix = "/").lowercase()
	val isOperation = when (provider.protocol) {
		NovelAiProtocol.OPENAI_COMPATIBLE -> path.endsWith("/models") || path.endsWith("/chat/completions") ||
			(provider == NovelAiProvider.GEMINI && (path.endsWith(":generatecontent") || path.endsWith(":streamgeneratecontent")))
		NovelAiProtocol.ANTHROPIC -> path.endsWith("/messages")
		NovelAiProtocol.DEEPL -> path.endsWith("/translate")
	}
	return url.takeUnless { isOperation }
}

internal fun NovelAiTranslationConfiguration.requireBase(): HttpUrl =
	validatedBase() ?: throw InvalidTranslationInput(R.string.novel_translation_base_url_required)

internal fun NovelAiProvider.normalizedTranslationModel(input: String): String? {
	val raw = input.trim()
	val id = if (this == NovelAiProvider.GEMINI) raw.removePrefix("models/") else raw
	if (id.isEmpty() || id.any { it.isWhitespace() || it.isISOControl() || it in "\\?#" }) return null
	if (id.startsWith("http:", true) || id.startsWith("https:", true)) return null
	if (this == NovelAiProvider.GEMINI && ('/' in id || ':' in id)) return null
	if (id.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
	return id
}

internal fun NovelAiTranslationConfiguration.requireModel(): String =
	provider.normalizedTranslationModel(model) ?: throw InvalidTranslationInput(R.string.novel_translation_invalid_model)

internal class InvalidTranslationInput(val messageId: Int) : java.io.IOException("Invalid translation configuration")

// Avoid rejecting ordinary words when a local server uses a short placeholder key.
internal fun String.containsTranslationKey(key: String): Boolean =
	this == key || this == "Bearer $key" || (key.length >= 8 && contains(key))

internal fun NovelAiTranslationConfiguration.exposesKey(key: String): Boolean =
	resolvedBaseUrl.containsTranslationKey(key) || model.containsTranslationKey(key) ||
		resolvedBaseUrl.translationBase()?.pathSegments?.any { it.containsTranslationKey(key) } == true

internal fun NovelAiTranslationConfiguration.hasRequiredModel(): Boolean =
	provider.protocol == NovelAiProtocol.DEEPL || provider.normalizedTranslationModel(model) != null

internal data class TranslationFeedback(val messageId: Int, val number: Long? = null, val body: ChatBody? = null) {
	fun text(context: Context): String = when {
		body != null -> context.getString(messageId, number, body.name)
		number != null -> context.getString(messageId, number)
		else -> context.getString(messageId)
	}
}

// A successful Load models opens the picker. Test connection leaves the draft untouched.
internal fun Result<List<String>>.catalogFeedback(testOnly: Boolean): TranslationFeedback? {
	exceptionOrNull()?.let { return it.translationFeedback(catalog = true) }
	return when {
		getOrThrow().isEmpty() -> TranslationFeedback(R.string.novel_translation_catalog_empty)
		testOnly -> TranslationFeedback(R.string.novel_translation_catalog_ok)
		else -> null
	}
}

// Only known resource IDs and numeric metadata may reach the UI. Never include a
// provider response, exception text, or an unparsed Retry-After header.
internal fun Throwable.translationFeedback(catalog: Boolean = false): TranslationFeedback {
	val failure = toNovelTranslationFailure()
	val cause = failure.cause
	if (cause is InvalidTranslationInput) return TranslationFeedback(cause.messageId)
	if (cause is ChatReplyFailure) return TranslationFeedback(cause.reason.messageId, cause.status.toLong(), cause.kind)
	if (cause is TranslationCleartextDenied) return TranslationFeedback(R.string.novel_translation_cleartext)
	if (cause is UnknownServiceException && cause.message?.contains("CLEARTEXT", ignoreCase = true) == true) {
		return TranslationFeedback(R.string.novel_translation_cleartext)
	}
	val status = failure.statusCode
	return when (status) {
		401 -> TranslationFeedback(R.string.novel_translation_bad_key)
		403 -> TranslationFeedback(R.string.novel_translation_forbidden)
		404 -> TranslationFeedback(if (catalog) R.string.novel_translation_catalog_not_found else R.string.novel_translation_not_found)
		408 -> TranslationFeedback(R.string.novel_translation_timeout)
		429 -> {
			val millis = parseRetryAfterMillis(failure.retryAfter, System.currentTimeMillis())
			if (millis == null) TranslationFeedback(R.string.novel_translation_limit)
			else TranslationFeedback(R.string.novel_translation_retry_seconds, millis.retrySeconds())
		}
		null -> TranslationFeedback(when (failure.category) {
			NovelTranslationFailureCategory.TIMEOUT -> R.string.novel_translation_timeout
			NovelTranslationFailureCategory.NETWORK -> R.string.novel_translation_network
			NovelTranslationFailureCategory.CONFIGURATION -> R.string.novel_translation_ai_setup_required
			NovelTranslationFailureCategory.INVALID_RESPONSE -> R.string.novel_translation_invalid_reply
			else -> R.string.epub_translate_failed
		})
		else -> TranslationFeedback(R.string.novel_translation_http_error, status.toLong())
	}
}
