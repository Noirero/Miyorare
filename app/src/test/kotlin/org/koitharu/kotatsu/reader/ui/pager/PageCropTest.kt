package org.koitharu.kotatsu.reader.ui.pager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.reader.ui.pager.vm.PageCrop

class PageCropTest {
	private val full = PageCrop(false)
	private val trimmed = PageCrop(true, left = 40, top = 100)

	@Test
	fun tintChangesAndAnimatedPagesDoNotRequestCropping() {
		assertFalse(full.needsUpdate(requested = false, animated = false))
		assertFalse(trimmed.needsUpdate(requested = true, animated = false))
		assertFalse(full.needsUpdate(requested = true, animated = true))
		assertTrue(full.needsUpdate(requested = true, animated = false))
		assertTrue(trimmed.needsUpdate(requested = false, animated = false))
	}

	@Test
	fun pageCenterTracksTheOriginalPixelAcrossBothDirections() {
		assertEquals(260f, full.translateX(300f, trimmed), 0f)
		assertEquals(900f, full.translateY(1000f, trimmed), 0f)
		assertEquals(300f, trimmed.translateX(260f, full), 0f)
		assertEquals(1000f, trimmed.translateY(900f, full), 0f)
	}

	@Test
	fun tallWebtoonPreservesContentAcrossScaleChanges() {
		assertEquals(1200, full.scrollAfterCrop(1200, 2f, 2f, full))
		assertEquals(1500, full.scrollAfterCrop(1200, 2f, 3f, trimmed))
		assertEquals(1200, trimmed.scrollAfterCrop(1500, 3f, 2f, full))
		assertEquals(0, full.scrollAfterCrop(30, 2f, 3f, trimmed))
	}
}
