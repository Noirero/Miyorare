package org.koitharu.kotatsu.settings.about.whatsnew

import org.json.JSONObject

internal data class ReleaseIdentity(val version: String, val code: Long)

internal data class LocalizedReleaseText(val en: String, val id: String) {
    fun forLanguage(language: String): String = if (language == "id" || language == "in") id else en
}

internal enum class ReleaseCategory { NEW, IMPROVED, FIXED }

internal enum class FeatureDestination {
    SCREEN_TRANSITIONS, APPEARANCE, READER_JOURNEY, DISCOVERY_HUB,
    DOWNLOADS, SOURCES_EXTENSIONS, BACKUP_RESTORE, NAVIGATION_CONFIGURATION, WHATS_NEW;

    companion object {
        fun parse(value: String?): FeatureDestination? = entries.firstOrNull { it.name == value }
    }
}

internal data class ReleaseEntry(
    val id: String,
    val category: ReleaseCategory,
    val title: LocalizedReleaseText,
    val description: LocalizedReleaseText,
    val destination: FeatureDestination?,
)

internal data class ReleaseHighlights(
    val version: String,
    val contentId: String,
    val summary: LocalizedReleaseText,
    val entries: List<ReleaseEntry>,
    val fixture: Boolean,
    val popupEntryIds: List<String> = entries.map { it.id },
) {
    val popupEntries: List<ReleaseEntry>
        get() {
            val byId = entries.associateBy { it.id }
            return popupEntryIds.map { byId.getValue(it) }
        }
}

/** Bundled APK asset contract. No network or arbitrary class names are accepted. */
internal object ReleaseCatalogParser {
    const val ASSET = "whats-new.json"

    fun parse(raw: String, installedVersion: String, allowFixture: Boolean): ReleaseHighlights? =
        runCatching {
            require(raw.length <= 65_536)
            val root = JSONObject(raw)
            require(root.get("schemaVersion") == 1)
            val fixture = if (root.has("fixture")) root.get("fixture") as Boolean else false
            require(!fixture || allowFixture)
            val version = root.get("version") as String
            require(version == installedVersion)
            val contentId = root.get("contentId") as String
            require(contentId.isNotBlank() && contentId.length <= 100)
            val entries = root.getJSONArray("entries")
            require(entries.length() in 1..20)
            val items = (0 until entries.length()).map { index ->
                val entry = entries.getJSONObject(index)
                val id = entry.get("id") as String
                require(id.isNotBlank() && id.length <= 100)
                val destination = if (entry.isNull("destination")) null else
                    requireNotNull(FeatureDestination.parse(entry.get("destination") as String)).also {
                        require(it != FeatureDestination.WHATS_NEW)
                    }
                ReleaseEntry(
                    id, ReleaseCategory.valueOf(entry.get("category") as String),
                    entry.getJSONObject("title").localized(),
                    entry.getJSONObject("description").localized(), destination,
                )
            }
            require(items.map { it.id }.distinct().size == items.size)
            val ids = items.map { it.id }
            val selection = if (fixture && !root.has("popupEntryIds")) ids else {
                val array = root.getJSONArray("popupEntryIds")
                require(array.length() in 1..items.size)
                (0 until array.length()).map { index -> array.get(index) as String }
            }
            require(selection.distinct().size == selection.size && selection.all { it in ids })
            ReleaseHighlights(version, contentId, root.getJSONObject("summary").localized(), items, fixture, selection)
        }.getOrNull()

    private fun JSONObject.localized(): LocalizedReleaseText {
        val en = get("en") as String
        val id = get("id") as String
        require(en.isNotBlank() && id.isNotBlank() && en.length <= 2_000 && id.length <= 2_000)
        return LocalizedReleaseText(en, id)
    }
}

/** The legacy fixed content ID intentionally does not suppress a new release. */
internal object WhatsNewEligibility {
    fun shouldShow(current: ReleaseIdentity, acknowledged: ReleaseIdentity?, upgraded: Boolean): Boolean =
        if (acknowledged == null) upgraded else
            current.code > acknowledged.code && current.version != acknowledged.version

    fun shouldRecordBaseline(acknowledged: ReleaseIdentity?, upgraded: Boolean): Boolean =
        acknowledged == null && !upgraded
}
