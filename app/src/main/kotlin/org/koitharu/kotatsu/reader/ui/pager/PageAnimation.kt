package org.koitharu.kotatsu.reader.ui.pager

import android.graphics.drawable.Animatable

internal class PageAnimation {
	private var pending: Animatable? = null

	fun attach(image: Animatable, active: Boolean) {
		pending = image
		if (active) resume(image)
	}

	fun pause(image: Animatable?) {
		if (image?.isRunning == true) {
			pending = image
			image.stop()
		}
	}

	fun resume(image: Animatable?) {
		val next = pending
		pending = null
		if (next != null && next === image && !next.isRunning) next.start()
	}

	fun clear(image: Animatable?) {
		pending = null
		image?.stop()
	}
}
