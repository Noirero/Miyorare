package org.koitharu.kotatsu.core.ui.list

import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.RecyclerView

class PaginationScrollListener(offset: Int, private val callback: Callback) :
	BoundsScrollListener(0, offset) {

	private var awaitingLayout = false

	override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
		if (callback.recheckPendingPage && recyclerView.hasPendingAdapterUpdates()) {
			// The last scroll and the posted commit check can both precede the same layout.
			if (!awaitingLayout) {
				awaitingLayout = true
				recyclerView.doOnPreDraw {
					awaitingLayout = false
					super.onScrolled(recyclerView, 0, 0)
				}
			}
			return
		}
		super.onScrolled(recyclerView, dx, dy)
	}

	override fun onScrolledToStart(recyclerView: RecyclerView) = Unit

	override fun onScrolledToEnd(recyclerView: RecyclerView) {
		callback.onScrolledToEnd()
	}

	interface Callback {

		val recheckPendingPage: Boolean get() = false

		fun onScrolledToEnd()
	}
}
