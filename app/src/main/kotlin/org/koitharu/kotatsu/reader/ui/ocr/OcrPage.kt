package org.koitharu.kotatsu.reader.ui.ocr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import org.koitharu.kotatsu.reader.ui.epub.translation.DefaultNovelTranslationProviderResolver
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationEngine
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationException
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationRequest
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSelection
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSemanticKey
import org.koitharu.kotatsu.reader.ui.epub.translation.novelTranslationDigest
import org.koitharu.kotatsu.reader.ui.epub.translation.translationFingerprint

internal data class Block(val left: Int, val top: Int, val right: Int, val bottom: Int, val text: String)

internal fun readingOrder(blocks: List<Block>, rtl: Boolean): List<Block> {
	val pending = blocks.sortedBy { it.top }
	return buildList {
		var start = 0
		while (start < pending.size) {
			val first = pending[start]
			val middle = (first.top + first.bottom) / 2
			var end = start + 1
			while (end < pending.size && pending[end].top <= middle) end++
			addAll(pending.subList(start, end).sortedBy { if (rtl) -it.left else it.left })
			start = end
		}
	}
}

internal data class PageConsent(val privateSpace: Boolean, val page: String, val selection: NovelTranslationSelection)

internal class OcrPage(val blocks: List<Block>, val consent: PageConsent) {
	private val selection = consent.selection
	private val input = encode(blocks.map { it.text })
	val fitsRequest = input.length <= DefaultNovelTranslationProviderResolver.AI_SEGMENT_CHARS
	private val config = requireNotNull(selection.aiConfiguration)
	val key = NovelTranslationSemanticKey(
		novelTranslationDigest(
			"ocr-v1", consent.privateSpace.toString(), consent.page, input, config.translationFingerprint(),
			config.credentialVersion, selection.sourceLanguage, selection.targetLanguage, selection.style.id,
		),
	)

	private fun encode(texts: List<String>) = buildJsonArray {
		texts.forEachIndexed { index, text ->
			add(buildJsonArray {
				add(JsonPrimitive("b${index + 1}"))
				add(JsonPrimitive(text))
			})
		}
	}.toString()

	// An array preserves duplicate IDs so malformed responses cannot silently overwrite a block.
	fun decode(reply: String): List<Block> {
		fun invalid(): Nothing = throw NovelTranslationException.InvalidResponse("Invalid page response")
		if (reply.length > 64000) invalid()
		val rows = try {
			Json.parseToJsonElement(reply) as? JsonArray
		} catch (_: IllegalArgumentException) {
			null
		} ?: invalid()
		if (rows.size != blocks.size) invalid()
		val values = mutableMapOf<String, String>()
		for (row in rows) {
			if (row !is JsonArray || row.size != 2) invalid()
			val id = (row[0] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
			val text = (row[1] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: invalid()
			if (text.isEmpty() || text.length > 2000 || values.put(id, text) != null) invalid()
		}
		return blocks.mapIndexed { index, block -> block.copy(text = values["b${index + 1}"] ?: invalid()) }
	}

	suspend fun translate(approved: PageConsent?, engine: NovelTranslationEngine): String {
		require(approved == consent && blocks.isNotEmpty())
		require(fitsRequest)
		val reply = engine.translate(
			NovelTranslationRequest(
				input, selection.sourceLanguage, selection.targetLanguage, selection.style, numberedPage = true,
			),
		)
		return encode(decode(reply).map { it.text })
	}
}
