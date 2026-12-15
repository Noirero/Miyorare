package org.koitharu.kotatsu.reader.ui.pager

import android.graphics.drawable.Animatable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PageAnimationTest {
	private val playback = PageAnimation()
	private val image = FakeAnimation()

	@Test
	fun resumesOnlyPlaybackInterruptedByPause() {
		playback.attach(image, active = true)
		playback.pause(image)
		assertFalse(image.isRunning)
		playback.resume(image)
		assertEquals(2, image.starts)
		image.stop() // A finite animation finished before the next pause.
		playback.pause(image)
		playback.resume(image)
		assertEquals(2, image.starts)
	}

	@Test
	fun backgroundDecodeWaitsForTheSameImage() {
		playback.attach(image, active = false)
		assertEquals(0, image.starts)
		playback.resume(image)
		assertEquals(1, image.starts)
		playback.pause(image)
		val replacement = FakeAnimation()
		playback.resume(replacement)
		assertEquals(0, replacement.starts)
		playback.clear(image)
		playback.resume(image)
		assertEquals(1, image.starts)
	}

	private class FakeAnimation : Animatable {
		var starts = 0
		private var playing = false
		override fun start() {
			starts++
			playing = true
		}

		override fun stop() {
			playing = false
		}

		override fun isRunning() = playing
	}
}
