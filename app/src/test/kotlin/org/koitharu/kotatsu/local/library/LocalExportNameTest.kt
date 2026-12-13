package org.koitharu.kotatsu.local.library

import org.junit.Assert.*
import org.junit.Test
import java.util.zip.ZipEntry

class LocalExportNameTest {
    @Test fun longPagesRemainVisibleToTheArchiveReader() {
        for (length in listOf(99, 100, 101, 104)) {
            val original = "a".repeat(length - 4) + ".jpg"
            val name = localExportName(original)
            assertEquals("a".repeat(minOf(96, length - 4)) + ".jpg", name)
            assertTrue(LocalTreeScanner.isImage(ZipEntry("pages/0-$name").name))
        }
    }

    @Test fun sanitizesBeforePreservingTheLastSuffix() {
        assertEquals("a_b__1.jpg", localExportName("a/b_日1.jpg"))
        assertEquals("file", localExportName("  "))
        assertEquals("x".repeat(100), localExportName("x".repeat(120)))
        val name = localExportName("本".repeat(110) + ".part.WeBp")
        assertEquals("_".repeat(95) + ".WeBp", name)
        assertTrue(LocalTreeScanner.isImage(name))
    }
}
