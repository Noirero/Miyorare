package org.koitharu.kotatsu.settings.about.whatsnew

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class DossierColorsTest {
    private fun ratio(a: Color, b: Color): Float {
        val x = a.luminance()
        val y = b.luminance()
        return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
    }

    @Test fun localTextAndControlPairsMeetFlatColorContrastTargets() {
        for ((dark, amoled) in listOf(false to false, true to false, true to true)) {
            val c = DossierColors.resolve(dark, amoled)
            for (surface in listOf(c.cover, c.card)) {
                for (foreground in listOf(c.text, c.secondary, c.accent)) {
                    assertTrue("Text contrast: $dark/$amoled", ratio(foreground, surface) >= 4.5f)
                }
                assertTrue(ratio(c.controlOutline, surface) >= 3f)
            }
            assertTrue(ratio(c.inactiveText, c.inactive) >= 4.5f)
            assertTrue(ratio(c.selectedText, c.selected) >= 4.5f)
            assertTrue(ratio(c.ctaText, c.cta) >= 4.5f)
            val ctaBoundary = if (dark) c.cta else c.ctaText
            assertTrue(ratio(ctaBoundary, c.cover) >= 3f)
        }
        assertEquals(Color(0xFF303842), DossierColors.resolve(false, false).inactive)
    }
}
