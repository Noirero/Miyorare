package org.koitharu.kotatsu.sync.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.koitharu.kotatsu.backup.local.data.model.ReaderAchievementBackup
import org.koitharu.kotatsu.backup.local.data.model.ReaderJourneyBackup
import org.koitharu.kotatsu.backup.local.data.model.StatsBackup
import org.koitharu.kotatsu.sync.data.model.SyncSnapshot

/** Fallback for structurally readable v6 JSON with an undecodable row. The source stays read-only. */
internal fun Json.recoverJourneyRows(text: String): SyncSnapshot? = runCatching {
	val fields = parseToJsonElement(text).jsonObject.toMutableMap()
	for ((name, serializer) in listOf(
		"reader_journey" to ReaderJourneyBackup.serializer(),
		"reader_achievements" to ReaderAchievementBackup.serializer(),
		"stats" to StatsBackup.serializer(),
	)) {
		val rows = fields[name] ?: continue
		fields[name] = JsonArray((rows as? JsonArray).orEmpty().filter {
			runCatching { decodeFromJsonElement(serializer, it) }.isSuccess
		})
	}
	decodeFromJsonElement(SyncSnapshot.serializer(), JsonObject(fields)).normalJourneyOnly()
}.getOrNull()
