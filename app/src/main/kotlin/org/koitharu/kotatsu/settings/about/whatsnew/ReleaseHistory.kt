package org.koitharu.kotatsu.settings.about.whatsnew

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

internal data class ReleaseHistoryEntry(
    val version: String,
    val contentId: String,
    val asset: String,
    val sha256: String,
)

/** The archive is bounded, local and independent of popup eligibility. */
internal class ReleaseHistoryReader(
    private val openAsset: (String) -> InputStream,
    private val allowFixture: Boolean,
) {
    fun current(installedVersion: String): ReleaseHighlights? = runCatching {
        ReleaseCatalogParser.parse(decode(read(ReleaseCatalogParser.ASSET)), installedVersion, allowFixture)
    }.getOrNull()

    fun index(installedVersion: String): List<ReleaseHistoryEntry> = runCatching {
        val root = JSONObject(decode(read(INDEX)))
        require(root.getInt("schemaVersion") == 1)
        require(root.getString("currentVersion") == installedVersion)
        val records = root.getJSONArray("releases")
        require(records.length() in 1..10)
        val entries = (0 until records.length()).map { position ->
            val record = records.getJSONObject(position)
            val version = record.getString("version")
            versionParts(version)
            val asset = record.getString("asset")
            require(asset == if (position == 0) ReleaseCatalogParser.ASSET else "whats-new-history/" + version + ".json")
            val id = record.getString("contentId")
            require(id.isNotBlank() && id.length <= 100)
            val digest = record.getString("sha256")
            require(DIGEST.matches(digest))
            ReleaseHistoryEntry(version, id, asset, digest)
        }
        require(entries.first().version == installedVersion)
        require(entries.zipWithNext().all { (newer, older) -> compareVersions(newer.version, older.version) > 0 })
        entries
    }.getOrDefault(emptyList())

    fun load(entry: ReleaseHistoryEntry): ReleaseHighlights? = runCatching {
        require(entry.asset == ReleaseCatalogParser.ASSET || entry.asset == "whats-new-history/" + entry.version + ".json")
        versionParts(entry.version)
        val raw = read(entry.asset)
        val digest = MessageDigest.getInstance("SHA-256").digest(raw)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        require(digest == entry.sha256)
        ReleaseCatalogParser.parse(decode(raw), entry.version, allowFixture)
            ?.takeIf { it.contentId == entry.contentId }
    }.getOrNull()

    private fun read(path: String): ByteArray = openAsset(path).use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(count > 0 && output.size() + count <= MAX_BYTES)
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }

    private fun decode(raw: ByteArray): String =
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString().also { require(it.length <= 65_536) }

    private fun versionParts(version: String): List<Int> {
        require(VERSION.matches(version))
        return version.split('.').map { it.toInt() }
    }

    private fun compareVersions(left: String, right: String): Int {
        val a = versionParts(left)
        val b = versionParts(right)
        for (i in a.indices) if (a[i] != b[i]) return a[i].compareTo(b[i])
        return 0
    }

    companion object {
        private const val INDEX = "whats-new-history/index.json"
        private const val MAX_BYTES = 65_536 * 4
        private val VERSION = Regex("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)")
        private val DIGEST = Regex("[0-9a-f]{64}")
    }
}
