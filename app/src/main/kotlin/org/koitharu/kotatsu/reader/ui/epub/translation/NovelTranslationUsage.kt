package org.koitharu.kotatsu.reader.ui.epub.translation

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId

@Serializable
internal data class TranslationTotals(
	val day: Long,
	val limit: Long = 0,
	val requests: Long = 0,
	val input: Long = 0,
	val output: Long = 0,
	val characters: Long = 0,
	val reports: Long = 0,
) {
	val remaining get() = (limit - requests).coerceAtLeast(0)
	val low get() = limit > 0 && remaining <= limit / 10
}

internal data class ProviderQuota(
	val expires: Long,
	val requests: Long? = null,
	val tokens: Long? = null,
	val input: Long? = null,
	val output: Long? = null,
	val characters: Long? = null,
	val balance: Double? = null,
	val low: Boolean = false,
)

internal fun NovelAiProvider.usageZone(): ZoneId =
	if (this == NovelAiProvider.GEMINI) ZoneId.of("America/Los_Angeles") else ZoneId.systemDefault()

// Only numeric aggregates live on disk. Account-wide snapshots are short-lived and reader-local.
class NovelTranslationUsage(
	private val directory: File,
	internal val space: FavouriteSpace,
	private val accountVisible: () -> Boolean,
) {
	private val snapshots = mutableMapOf<String, ProviderQuota>()
	private fun key(config: NovelAiTranslationConfiguration) = novelTranslationDigest(
		space.name, config.translationFingerprint(), config.credentialVersion,
	)

	internal fun read(config: NovelAiTranslationConfiguration, now: Instant = Instant.now()) =
		update(config, now, null)

	internal fun update(
		config: NovelAiTranslationConfiguration,
		now: Instant = Instant.now(),
		change: ((TranslationTotals) -> TranslationTotals)?,
	): TranslationTotals? = synchronized(lock) {
		runCatching {
			val file = File(directory, "translation-${key(config)}.json")
			val day = now.atZone(config.provider.usageZone()).toLocalDate().toEpochDay()
			val saved = if (file.exists()) Json.decodeFromString<TranslationTotals>(file.readText()) else null
			val current = saved?.takeIf { it.day == day } ?: TranslationTotals(day, saved?.limit ?: 0)
			if (change == null || (saved != null && day < saved.day)) return@runCatching current
			val next = change(current)
			val temp = File(directory, "${file.name}.tmp")
			temp.writeText(Json.encodeToString(next))
			Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
			next
		}.getOrNull()
	}

	internal fun canShowAccount() = space == FavouriteSpace.PRIVATE || accountVisible()

	internal fun quota(config: NovelAiTranslationConfiguration): ProviderQuota? = synchronized(snapshots) {
		snapshots[key(config)]?.takeIf { canShowAccount() && it.expires > System.currentTimeMillis() }
	}

	internal fun remember(config: NovelAiTranslationConfiguration, value: ProviderQuota?) = synchronized(snapshots) {
		val key = key(config)
		if (value == null || !canShowAccount()) snapshots.remove(key) else snapshots[key] = value
		Unit
	}

	companion object {
		private val lock = Any()
	}
}

private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.longOrNull
	?.takeIf { it in 0..1_000_000_000_000L }

internal fun accountQuota(provider: NovelAiProvider, root: JsonObject, now: Long): ProviderQuota? {
	val expires = now + 300_000
	if (provider == NovelAiProvider.KIMI) {
		val data = root["data"] as? JsonObject ?: return null
		val amount = (data["available_balance"] as? JsonPrimitive)?.content?.toDoubleOrNull()
			?.takeIf { it.isFinite() } ?: return null
		return ProviderQuota(expires, balance = amount, low = amount <= 0)
	}
	if (provider != NovelAiProvider.DEEPL) return null
	val quotas = listOf("", "api_key_").mapNotNull { prefix ->
		val limit = root.number("${prefix}character_limit") ?: return@mapNotNull null
		if (limit == 1_000_000_000_000L) return@mapNotNull null // No configured cap.
		val used = root.number("${prefix}character_count") ?: return@mapNotNull null
		(limit - used).coerceAtLeast(0) to limit
	}
	return ProviderQuota(expires, characters = quotas.minOfOrNull { it.first } ?: return null,
		low = quotas.any { (left, limit) -> left <= limit / 10 })
}

private val resetPart = Regex("""(\d+(?:\.\d+)?)(ms|s|m|h|d)""")

internal fun headerQuota(headers: Headers, now: Long): ProviderQuota? {
	val claude = headers["anthropic-ratelimit-requests-remaining"] != null ||
		headers["anthropic-ratelimit-tokens-remaining"] != null
	val prefix = if (claude) "anthropic-ratelimit-" else "x-ratelimit-"
	var expires = now + 60_000
	var low = false
	fun remaining(unit: String): Long? {
		fun get(field: String) = headers[prefix + if (claude) "$unit-$field" else "$field-$unit"]
		val left = get("remaining")?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
		val limit = get("limit")?.toLongOrNull()
		if (left == 0L || (limit != null && left <= limit / 10)) low = true
		get("reset")?.let { raw ->
			val reset = if (claude) runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull() else {
				val parts = resetPart.findAll(raw).toList()
				if (parts.joinToString("") { it.value } != raw) null else now + parts.sumOf {
					val factor = when (it.groupValues[2]) {
						"ms" -> 1
						"s" -> 1000
						"m" -> 60_000
						"h" -> 3_600_000
						else -> 86_400_000
					}
					(it.groupValues[1].toDouble() * factor).toLong()
				}
			}
			if (reset != null) expires = minOf(expires, reset)
		}
		return left
	}
	val requests = remaining("requests")
	val tokens = remaining("tokens")
	val input = remaining("input-tokens")
	val output = remaining("output-tokens")
	if (requests == null && tokens == null && input == null && output == null) return null
	return ProviderQuota(expires, requests, tokens, input, output, low = low)
}

// One per HTTP call. A network retry writes the body again; a local cooldown or cache hit never does.
internal class TranslationMeter(
	private val store: NovelTranslationUsage,
	private val config: NovelAiTranslationConfiguration,
) {
	private var sent: Instant? = null
	private var reported = false

	fun sent(now: Instant = Instant.now()) {
		sent = now
		store.update(config, now) { it.copy(requests = it.requests + 1) }
	}

	fun response(headers: Headers) {
		if (sent == null || config.canQueryQuota()) return
		store.remember(config, headerQuota(headers, System.currentTimeMillis()))
	}

	fun report(root: JsonObject) {
		val time = sent ?: return
		if (reported) return
		val usage = root["usage"] as? JsonObject
		val chars = if (config.provider == NovelAiProvider.DEEPL) {
			val entries = root["translations"] as? JsonArray ?: return
			if (entries.isEmpty()) return
			entries.sumOf { (it as? JsonObject)?.number("billed_characters") ?: return }
		} else 0L
		val (input, output) = when (config.provider) {
			NovelAiProvider.DEEPL -> 0L to 0L
			NovelAiProvider.CLAUDE -> {
				val base = usage?.number("input_tokens") ?: return
				(base + (usage.number("cache_creation_input_tokens") ?: 0) + (usage.number("cache_read_input_tokens") ?: 0)) to
					(usage.number("output_tokens") ?: return)
			}
			else -> (usage?.number("prompt_tokens") ?: return) to (usage.number("completion_tokens") ?: return)
		}
		reported = true
		store.update(config, time) {
			it.copy(input = it.input + input, output = it.output + output, characters = it.characters + chars,
				reports = it.reports + 1)
		}
	}
}

internal val Response.translationMeter get() = request.tag(TranslationMeter::class.java)

internal object CountTranslationRequests : Interceptor {
	override fun intercept(chain: Interceptor.Chain): Response {
		val request = chain.request()
		val meter = request.tag(TranslationMeter::class.java)
		val body = request.body
		if (meter == null || body == null) return chain.proceed(request)
		val counted = object : RequestBody() {
			override fun contentType() = body.contentType()
			override fun contentLength() = body.contentLength()
			override fun writeTo(sink: BufferedSink) {
				body.writeTo(sink)
				meter.sent()
			}
		}
		return chain.proceed(request.newBuilder().method(request.method, counted).build())
	}
}
