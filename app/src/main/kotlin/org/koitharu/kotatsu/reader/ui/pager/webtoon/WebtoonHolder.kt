package org.koitharu.kotatsu.reader.ui.pager.webtoon

import android.view.View
import org.koitharu.kotatsu.reader.ui.pager.vm.PageCrop
import org.koitharu.kotatsu.reader.ui.PendingWebtoonScroll
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.reader.ui.pager.ReaderPage
import androidx.lifecycle.LifecycleOwner
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.databinding.ItemPageWebtoonBinding
import org.koitharu.kotatsu.reader.domain.PageLoader
import org.koitharu.kotatsu.reader.ui.config.ReaderSettings
import org.koitharu.kotatsu.reader.ui.pager.BasePageHolder

class WebtoonHolder(
	owner: LifecycleOwner,
	binding: ItemPageWebtoonBinding,
	loader: PageLoader,
	readerSettingsProducer: ReaderSettings.Producer,
	networkState: NetworkState,
	exceptionResolver: ExceptionResolver,
) : BasePageHolder<ItemPageWebtoonBinding>(
	binding = binding,
	loader = loader,
	readerSettingsProducer = readerSettingsProducer,
	networkState = networkState,
	exceptionResolver = exceptionResolver,
	lifecycleOwner = owner,
) {

	override val ssiv = binding.ssiv
	override val animatedImageView = binding.animatedImage

	private val pending = PendingWebtoonScroll()

	override fun onBind(data: ReaderPage) {
		super.onBind(data)
		pending.bind(data.id, data.chapterId, data.index)
	}

	override fun onRecycled() {
		pending.clear()
		super.onRecycled()
	}

	init {
		bindingInfo.progressBar.setVisibilityAfterHide(View.GONE)
	}

	override fun captureCropPosition(old: PageCrop, next: PageCrop): () -> Unit {
		val scroll = getScrollY()
		val scale = ssiv.scale
		return { ssiv.scrollTo(old.scrollAfterCrop(scroll, scale, ssiv.minScale, next)) }
	}

	override fun applyShownSettings() {
		org.koitharu.kotatsu.reader.domain.ReaderCustomTint.applyToImage(binding.ssiv, settings.colorFilter) {
			binding.ssiv.colorFilter = it
		}
	}

	// A preview can trigger SSIV readiness while the actual page is still loading.
	private fun hasPageSource() = imagePage != null && imagePage == boundData

	override fun onPageReady() {
		applyShownSettings()
		if (!hasPageSource()) return
		with(binding.ssiv) {
			scrollTo(pending.take() ?: if (itemView.top < 0) getScrollRange() else 0)
		}
	}

	fun readyScroll() = if (binding.ssiv.isReady && hasPageSource()) getScrollY() else null

	fun stateForSave(page: ReaderPage): ReaderState? {
		if (boundData != page) return null
		return pending.snapshot(page.id, page.chapterId, page.index, readyScroll())
	}

	fun getScrollY() = binding.ssiv.getScroll()

	fun restoreScroll(page: ReaderPage, state: ReaderState) {
		if (boundData != page) return
		pending.clear()
		if (binding.ssiv.isReady && hasPageSource()) {
			binding.ssiv.scrollTo(state.scroll)
		} else {
			pending.request(page.id, state)
		}
	}
}
