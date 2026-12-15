package org.koitharu.kotatsu.settings.appearance

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class StyleGridColumnsTest {
	@Test fun narrowWidthOrLargeFontUsesOneColumn() {
		assertEquals(1, styleGridColumns(329.dp, 1f))
		assertEquals(2, styleGridColumns(330.dp, 1f))
		assertEquals(1, styleGridColumns(400.dp, 1.25f))
	}
}
