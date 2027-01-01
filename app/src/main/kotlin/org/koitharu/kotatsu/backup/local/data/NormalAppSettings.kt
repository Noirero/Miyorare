package org.koitharu.kotatsu.backup.local.data

import org.koitharu.kotatsu.backup.local.data.model.BackupPrimitive
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.isMangaPinOrder
import org.koitharu.kotatsu.core.prefs.portableSettings

/** Pins have Normal slots, but per-book EPUB settings carry no space. */
internal fun Map<String, BackupPrimitive>.normalAppSettings(
	privateOnly: Set<Long>,
	personalBlocked: Set<Long>,
	onSkip: () -> Unit = {},
): Map<String, BackupPrimitive> =
	buildMap {
		for ((key, value) in this@normalAppSettings.portableSettings()) {
			if (key.startsWith("epub_book_settings.")) {
				val id = key.removePrefix("epub_book_settings.").substringBefore('.', "").toLongOrNull()
				if (id == null || id in personalBlocked) {
					onSkip()
					continue
				}
			}
			if (!key.isMangaPinOrder()) {
				put(key, value)
				continue
			}
			val order = (value as? BackupPrimitive.StringValue)?.value ?: continue
			val normal = order.split(',').mapNotNull { it.toLongOrNull() }.filterNot { it in privateOnly }
			// An entirely rejected list is not an instruction to clear existing Normal pins.
			if (normal.isNotEmpty() || order.isEmpty()) put(key, BackupPrimitive.StringValue(normal.joinToString(",")))
		}
	}

/** Replace only the Normal slots. A locally retained pin may be needed by Undo after a transfer. */
internal fun AppSettings.restoreNormalSettings(
	incoming: Map<String, BackupPrimitive>,
	privateOnly: Set<Long>,
	personalBlocked: Set<Long>,
	onSkip: () -> Unit,
): Boolean {
	val safe = incoming.normalAppSettings(privateOnly, personalBlocked, onSkip)
	if (safe.isEmpty()) return false
	val local = getAllValues()
	upsertAll(safe.mapValues { (key, value) ->
		val current = local[key] as? String
		if (!key.isMangaPinOrder() || current == null || privateOnly.isEmpty()) return@mapValues value.rawValue()
		val restored = (value as BackupPrimitive.StringValue).value.split(',').mapNotNull { it.toLongOrNull() }.iterator()
		buildList {
			for (id in current.split(',').mapNotNull { it.toLongOrNull() }) {
				if (id in privateOnly) add(id) else if (restored.hasNext()) add(restored.next())
			}
			for (id in restored) add(id)
		}.joinToString(",")
	})
	return true
}
