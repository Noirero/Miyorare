package org.koitharu.kotatsu.settings.about.whatsnew

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class ReleaseHistoryTest {
    private val current = "9.0.12"
    private val old = "9.0.9"
    private val currentPath = "whats-new.json"
    private val oldPath = "whats-new-history/9.0.9.json"
    private val indexPath = "whats-new-history/index.json"

    private fun catalog(version: String, id: String): ByteArray =
        JSONObject("""{"schemaVersion":1,"version":"$version","contentId":"$id","summary":{"en":"Example","id":"Contoh"},"entries":[{"id":"fix","category":"FIXED","title":{"en":"Fix","id":"Perbaikan"},"description":{"en":"Example","id":"Contoh"}}],"popupEntryIds":["fix"]}""")
            .toString().toByteArray()

    private fun digest(raw: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(raw)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun record(version: String, id: String, path: String, raw: ByteArray) =
        JSONObject().put("version", version).put("contentId", id).put("asset", path).put("sha256", digest(raw))

    private fun files(): MutableMap<String, ByteArray> {
        val newest = catalog(current, "current")
        val previous = catalog(old, "old")
        return mutableMapOf(
            currentPath to newest,
            oldPath to previous,
            indexPath to JSONObject().put("schemaVersion", 1).put("currentVersion", current)
                .put("releases", JSONArray(listOf(record(current, "current", currentPath, newest),
                    record(old, "old", oldPath, previous)))).toString().toByteArray(),
        )
    }

    private fun reader(files: Map<String, ByteArray>) =
        ReleaseHistoryReader({ path -> files.getValue(path).inputStream() }, false)

    @Test fun historyIsOrderedAndDoesNotRelaxInstalledVersion() {
        val reader = reader(files())
        val entries = reader.index(current)
        assertEquals(listOf(current, old), entries.map { it.version })
        assertEquals(current, reader.current(current)?.version)
        assertNull(reader.current(old))
        assertEquals(old, reader.load(entries.last())?.version)
    }

    @Test fun corruptRecordAndWrongIdentityAreRejected() {
        val files = files()
        val reader = reader(files)
        val previous = reader.index(current).last()
        assertNull(reader.load(previous.copy(contentId = "wrong")))
        files[oldPath] = catalog(old, "tampered")
        assertNull(reader.load(previous))
        assertEquals(current, reader.current(current)?.version)
    }

    @Test fun invalidIndexPathOrderAndOversizeAreRejected() {
        val invalidPathFiles = files()
        val root = JSONObject(invalidPathFiles.getValue(indexPath).decodeToString())
        val records = root.getJSONArray("releases")
        records.getJSONObject(1).put("asset", "../whats-new.json")
        invalidPathFiles[indexPath] = root.toString().toByteArray()
        assertTrue(reader(invalidPathFiles).index(current).isEmpty())
        val reversed = files()
        val r = JSONObject(reversed.getValue(indexPath).decodeToString())
        val array = r.getJSONArray("releases")
        r.put("releases", JSONArray(listOf(array.get(1), array.get(0))))
        reversed[indexPath] = r.toString().toByteArray()
        assertTrue(reader(reversed).index(current).isEmpty())
        invalidPathFiles[currentPath] = ByteArray(262_145) { 32 }
        assertNull(reader(invalidPathFiles).current(current))
    }
}
