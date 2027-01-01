package org.koitharu.kotatsu.reader.ui.epub.translation

import java.io.BufferedReader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.Response
import org.koitharu.kotatsu.R

internal enum class ChatBody { JSON, SSE, HTML, TEXT, EMPTY }

internal enum class ChatProblem(val messageId: Int) {
	MALFORMED(R.string.novel_chat_malformed),
	MISSING_CHOICE(R.string.novel_chat_missing_choice),
	NO_TEXT(R.string.novel_chat_no_text),
	INCOMPLETE(R.string.novel_chat_incomplete),
	PROVIDER_ERROR(R.string.novel_chat_provider_error),
}

// A decoding exception may include the response itself. Keep only these safe fields.
internal class ChatReplyFailure(val status: Int, val kind: ChatBody, val reason: ChatProblem) :
	NovelTranslationException("HTTP $status $kind $reason")

internal fun Response.readClaudeTranslation(): String {
	fun fail(reason: ChatProblem): Nothing = throw ChatReplyFailure(code, ChatBody.JSON, reason)
	val root = try {
		Json.parseToJsonElement(body.string()) as? JsonObject
	} catch (_: IllegalArgumentException) {
		fail(ChatProblem.MALFORMED)
	} ?: fail(ChatProblem.MALFORMED)
	translationMeter?.report(root)
	if ("error" in root && root["error"] != JsonNull) fail(ChatProblem.PROVIDER_ERROR)
	// This Messages request specifies neither stop sequences nor tools.
	if ((root["stop_reason"] as? JsonPrimitive)?.content != "end_turn") fail(ChatProblem.INCOMPLETE)
	val blocks = root["content"] as? JsonArray ?: fail(ChatProblem.NO_TEXT)
	return blocks.joinToString("") { block ->
		val part = block as? JsonObject ?: fail(ChatProblem.MALFORMED)
		if ((part["type"] as? JsonPrimitive)?.content != "text") return@joinToString ""
		val text = part["text"] as? JsonPrimitive
		if (text == null || !text.isString) fail(ChatProblem.MALFORMED)
		text.content
	}.trim().ifEmpty { fail(ChatProblem.NO_TEXT) }
}

internal fun Response.readChatTranslation(): String {
	val reader = body.charStream().buffered()
	val first = generateSequence { reader.readLine() }
		.map { it.removePrefix("\uFEFF").trimStart() }
		.firstOrNull { it.isNotEmpty() }
		?: throw ChatReplyFailure(code, ChatBody.EMPTY, ChatProblem.NO_TEXT)
	val kind = when {
		first.startsWith('{') || first.startsWith('[') -> ChatBody.JSON
		first.startsWith('<') -> ChatBody.HTML
		first.startsWith(':') || first.substringBefore(':') in setOf("event", "data", "id", "retry") ||
			body.contentType()?.subtype == "event-stream" -> ChatBody.SSE
		body.contentType()?.subtype?.endsWith("json") == true -> ChatBody.JSON
		else -> ChatBody.TEXT
	}
	val reply = ChatReply(code, kind, translationMeter)
	val text = when (kind) {
		ChatBody.JSON -> reply.message(first + "\n" + reader.readText())
		ChatBody.SSE -> reply.stream(first, reader)
		else -> throw ChatReplyFailure(code, kind, ChatProblem.MALFORMED)
	}
	return text.trim().ifEmpty { throw ChatReplyFailure(code, kind, ChatProblem.NO_TEXT) }
}

private class ChatReply(val status: Int, val kind: ChatBody, val meter: TranslationMeter?) {
	private fun fail(problem: ChatProblem): Nothing = throw ChatReplyFailure(status, kind, problem)

	private fun choice(payload: String): JsonObject? {
		val root = try {
			Json.parseToJsonElement(payload) as? JsonObject
		} catch (_: IllegalArgumentException) {
			fail(ChatProblem.MALFORMED)
		} ?: fail(ChatProblem.MISSING_CHOICE)
		meter?.report(root)
		if ("error" in root && root["error"] != JsonNull) fail(ChatProblem.PROVIDER_ERROR)
		val choices = root["choices"] as? JsonArray ?: return null
		val choice = choices.filterIsInstance<JsonObject>().firstOrNull {
			it["index"] == null || (it["index"] as? JsonPrimitive)?.intOrNull == 0
		}
		when (choice?.get("finish_reason").stringValue()) {
			"length", "content_filter" -> fail(ChatProblem.INCOMPLETE)
			"error" -> fail(ChatProblem.PROVIDER_ERROR)
		}
		return choice
	}

	fun message(payload: String): String {
		val choice = choice(payload) ?: fail(ChatProblem.MISSING_CHOICE)
		return (choice["message"] as? JsonObject)?.get("content").textParts()
	}

	fun stream(first: String, reader: BufferedReader): String {
		val result = StringBuilder()
		val data = mutableListOf<String>()
		var finished = false
		var errorEvent = false
		// SSE joins data fields with newlines and dispatches once per blank line.
		// Keep whitespace inside each delta until the complete translation is assembled.
		var line: String? = first
		while (true) {
			if (line.isNullOrEmpty()) {
				if (errorEvent) fail(ChatProblem.PROVIDER_ERROR)
				if (data.isNotEmpty()) {
					val payload = data.joinToString("\n")
					data.clear()
					if (payload.trim() == "[DONE]") break
					if (payload.isNotBlank()) {
						val choice = choice(payload)
						val delta = choice?.get("delta") as? JsonObject
						result.append(delta?.get("content").textParts())
						if (choice?.get("finish_reason").stringValue() != null) finished = true
					}
				}
				if (line == null) {
					if (!finished && result.isNotBlank()) fail(ChatProblem.INCOMPLETE)
					break
				}
			} else {
				val value = line.substringAfter(':', "").removePrefix(" ")
				when (line.substringBefore(':')) {
					"data" -> data.add(value)
					"event" -> errorEvent = value == "error"
				}
			}
			line = reader.readLine()
		}
		return result.toString()
	}
}

private fun JsonElement?.stringValue(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonElement?.textParts(): String = when (this) {
	is JsonArray -> joinToString("") { part ->
		when {
			part !is JsonObject -> part.stringValue().orEmpty()
			"type" !in part || part["type"].stringValue() in setOf("text", "output_text") ->
				part["text"].stringValue().orEmpty()
			else -> ""
		}
	}
	else -> stringValue().orEmpty()
}
