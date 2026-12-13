package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ReaderTouchLockLayoutTest {
    @Test
    fun `all reader layouts provide a hidden accessible unlock target`() {
        val root = listOf(File("src/main/res"), File("app/src/main/res")).first(File::isDirectory)
        val android = "http://schemas.android.com/apk/res/android"
        val variants = root.listFiles().orEmpty().filter {
            it.isDirectory && it.name.startsWith("layout") && File(it, "activity_reader.xml").isFile
        }
        assertEquals(setOf("layout", "layout-w600dp-land", "layout-w840dp"), variants.map { it.name }.toSet())
        for (variant in variants) {
            val document = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }.newDocumentBuilder().parse(File(variant, "activity_reader.xml"))
            val controls = document.getElementsByTagName("androidx.appcompat.widget.AppCompatImageButton")
            val unlock = (0 until controls.length).map { controls.item(it) as org.w3c.dom.Element }
                .singleOrNull { it.getAttributeNS(android, "id") == "@+id/button_touch_unlock" }
            assertNotNull("Missing unlock button in ${variant.name}", unlock)
            requireNotNull(unlock)
            assertEquals("gone", unlock.getAttributeNS(android, "visibility"))
            assertEquals("48dp", unlock.getAttributeNS(android, "layout_width"))
            assertEquals("48dp", unlock.getAttributeNS(android, "layout_height"))
            assertEquals("@string/reader_touch_unlock", unlock.getAttributeNS(android, "contentDescription"))
        }
    }
}
