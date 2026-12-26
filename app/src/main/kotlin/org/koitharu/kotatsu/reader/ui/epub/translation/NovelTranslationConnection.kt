package org.koitharu.kotatsu.reader.ui.epub.translation

import android.content.Context
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koitharu.kotatsu.R
import java.net.UnknownServiceException

internal val HttpUrl.allowedForTranslation: Boolean
	get() = isHttps || host == "127.0.0.1" || host == "localhost"

internal class TranslationCleartextDenied : java.io.IOException("Insecure translation endpoint")

internal fun String.normalizedTranslationBase() = trim().trimEnd('/')

// A base URL is persisted in ordinary preferences. Credentials belong in the key field only.
internal fun String.translationBase(): HttpUrl? = normalizedTranslationBase().toHttpUrlOrNull()?.takeIf {
	it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
}

// Avoid rejecting ordinary words when a local server uses a short placeholder key.
internal fun String.containsTranslationKey(key: String): Boolean =
	this == key || this == "Bearer $key" || (key.length >= 8 && contains(key))

internal fun NovelAiTranslationConfiguration.exposesKey(key: String): Boolean =
	resolvedBaseUrl.containsTranslationKey(key) || model.containsTranslationKey(key) ||
		resolvedBaseUrl.translationBase()?.pathSegments?.any { it.containsTranslationKey(key) } == true

internal fun NovelAiTranslationConfiguration.hasRequiredModel(): Boolean =
	provider.protocol == NovelAiProtocol.DEEPL ||
		(if (provider == NovelAiProvider.GEMINI) model.removePrefix("models/") else model).isNotBlank()

internal data class TranslationFeedback(val messageId: Int, val number: Long? = null, val body: ChatBody? = null) {
	fun text(context: Context): String = when {
		body != null -> context.getString(messageId, number, body.name)
		number != null -> context.getString(messageId, number)
		else -> context.getString(messageId)
	}
}

// A successful Load models opens the picker. Test connection leaves the draft untouched.
internal fun Result<List<String>>.catalogFeedback(testOnly: Boolean): TranslationFeedback? {
	exceptionOrNull()?.let { return it.translationFeedback() }
	return when {
		getOrThrow().isEmpty() -> TranslationFeedback(R.string.novel_translation_catalog_empty)
		testOnly -> TranslationFeedback(R.string.novel_translation_catalog_ok)
		else -> null
	}
}

// Only known resource IDs and numeric metadata may reach the UI. Never include a
// provider response, exception text, or an unparsed Retry-After header.
internal fun Throwable.translationFeedback(): TranslationFeedback {
	val failure = toNovelTranslationFailure()
	val cause = failure.cause
	if (cause is ChatReplyFailure) return TranslationFeedback(cause.reason.messageId, cause.status.toLong(), cause.kind)
	if (cause is TranslationCleartextDenied) return TranslationFeedback(R.string.novel_translation_cleartext)
	if (cause is UnknownServiceException && cause.message?.contains("CLEARTEXT", ignoreCase = true) == true) {
		return TranslationFeedback(R.string.novel_translation_cleartext)
	}
	val status = failure.statusCode
	return when (status) {
		401 -> TranslationFeedback(R.string.novel_translation_bad_key)
		403 -> TranslationFeedback(R.string.novel_translation_forbidden)
		404 -> TranslationFeedback(R.string.novel_translation_not_found)
		408 -> TranslationFeedback(R.string.novel_translation_timeout)
		429 -> {
			val millis = parseRetryAfterMillis(failure.retryAfter, System.currentTimeMillis())
			if (millis == null) TranslationFeedback(R.string.novel_translation_limit)
			else TranslationFeedback(R.string.novel_translation_retry_seconds, millis / 1000)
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
