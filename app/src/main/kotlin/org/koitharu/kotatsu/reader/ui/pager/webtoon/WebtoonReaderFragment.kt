package org.koitharu.kotatsu.reader.ui.pager.webtoon

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.MarginLayoutParams
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.ui.list.lifecycle.RecyclerViewLifecycleDispatcher
import org.koitharu.kotatsu.core.util.ext.HapticEffect
import org.koitharu.kotatsu.core.util.ext.firstVisibleItemPosition
import org.koitharu.kotatsu.core.util.ext.hapticFeedback
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.removeItemDecoration
import org.koitharu.kotatsu.databinding.FragmentReaderWebtoonBinding
import org.koitharu.kotatsu.reader.domain.PageLoader
import org.koitharu.kotatsu.reader.ui.LibraryGroupReaderNavigationController
import org.koitharu.kotatsu.reader.ui.ReaderActivity
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.reader.ui.WebtoonBookmark
import org.koitharu.kotatsu.reader.ui.pager.BaseReaderAdapter
import org.koitharu.kotatsu.reader.ui.pager.BaseReaderFragment
import org.koitharu.kotatsu.reader.ui.pager.ReaderPage
import javax.inject.Inject

@AndroidEntryPoint
class WebtoonReaderFragment : BaseReaderFragment<FragmentReaderWebtoonBinding>() {

	@Inject
	lateinit var networkState: NetworkState

	@Inject
	lateinit var pageLoader: PageLoader

	private val scrollInterpolator = DecelerateInterpolator()
	private val libraryGroupNavigationController by lazy(LazyThreadSafetyMode.NONE) {
		(activity as? ReaderActivity)?.let { LibraryGroupReaderNavigationController.from(it) }
	}
	private var jumpGeneration = 0L
	private var selectedPage: ReaderPage? = null
	private val pageScrollListener = object : WebtoonRecyclerView.OnWebtoonScrollListener {
		override fun onScrollChanged(
			recyclerView: WebtoonRecyclerView,
			dy: Int,
			firstVisiblePosition: Int,
			lastVisiblePosition: Int,
		) {
			val position = (firstVisiblePosition + lastVisiblePosition) / 2
			updatePosition(recyclerView, position, firstVisiblePosition, lastVisiblePosition)
		}
	}
	private val pullGestureListener = object : WebtoonRecyclerView.OnPullGestureListener {
		override fun onPullProgressTop(progress: Float) = handlePullProgressTop(progress)
		override fun onPullProgressBottom(progress: Float) = handlePullProgressBottom(progress)
		override fun onPullTriggeredTop() = handlePullTriggeredTop()
		override fun onPullTriggeredBottom() = handlePullTriggeredBottom()
		override fun onPullCancelled() = handlePullCancelled()
	}

	private var recyclerLifecycleDispatcher: RecyclerViewLifecycleDispatcher? = null
	private var canGoPrev = true
	private var canGoNext = true

	override fun onCreateViewBinding(
		inflater: LayoutInflater,
		container: ViewGroup?,
	) = FragmentReaderWebtoonBinding.inflate(inflater, container, false)

	override fun onViewBindingCreated(binding: FragmentReaderWebtoonBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		with(binding.recyclerView) {
			setHasFixedSize(true)
			adapter = readerAdapter
			addOnPageScrollListener(pageScrollListener)
			recyclerLifecycleDispatcher = RecyclerViewLifecycleDispatcher().also {
				addOnScrollListener(it)
			}
			setOnPullGestureListener(pullGestureListener)
		}
		binding.frame.isTouchLocked = viewModel.isTouchLocked.value
		viewModel.isTouchLocked.observe(viewLifecycleOwner) {
			binding.frame.isTouchLocked = it
		}
		viewModel.isWebtoonZoomEnabled.observe(viewLifecycleOwner) {
			binding.frame.isZoomEnable = it
		}
		viewModel.defaultWebtoonZoomOut.take(1).observe(viewLifecycleOwner) {
			binding.frame.zoom = 1f - it
		}
		viewModel.isWebtoonGapsEnabled.observe(viewLifecycleOwner) {
			val rv = binding.recyclerView
			rv.removeItemDecoration(WebtoonGapsDecoration::class.java)
			if (it) {
				rv.addItemDecoration(WebtoonGapsDecoration())
			}
		}
		viewModel.readerSettingsProducer.observe(viewLifecycleOwner) {
			it.applyBackground(binding.root)
		}
		viewModel.isWebtoonPullGestureEnabled.observe(viewLifecycleOwner) { enabled ->
			binding.recyclerView.isPullGestureEnabled = enabled
		}
		viewModel.uiState.observe(viewLifecycleOwner) { state ->
			if (state != null) {
				canGoPrev = state.chapterIndex > 0
				canGoNext = state.chapterIndex < state.chaptersTotal - 1
			} else {
				canGoPrev = true
				canGoNext = true
			}
		}
	}

	override fun onDestroyView() {
		recyclerLifecycleDispatcher = null
		requireViewBinding().recyclerView.adapter = null
		super.onDestroyView()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val offsetInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding?.apply {
			feedbackTop.updateLayoutParams<MarginLayoutParams> {
				topMargin = bottomMargin + offsetInsets.top
			}
			feedbackBottom.updateLayoutParams<MarginLayoutParams> {
				bottomMargin = topMargin + offsetInsets.bottom
			}
		}
		return super.onApplyWindowInsets(v, insets)
	}

	override fun onCreateAdapter() = WebtoonAdapter(
		lifecycleOwner = viewLifecycleOwner,
		loader = pageLoader,
		readerSettingsProducer = viewModel.readerSettingsProducer,
		networkState = networkState,
		exceptionResolver = exceptionResolver,
	)

	override suspend fun onPagesChanged(pages: List<ReaderPage>, pendingState: ReaderState?) = coroutineScope {
		val setItems = launch {
			requireAdapter().setItems(pages)
			yield()
			viewBinding?.recyclerView?.let { rv ->
				recyclerLifecycleDispatcher?.invalidate(rv)
			}
		}
		if (pendingState != null) {
			val position = pages.indexOfFirst {
				it.chapterId == pendingState.chapterId && it.index == pendingState.page
			}
			setItems.join()
			if (position != -1) {
				moveTo(position, pages[position], pendingState)
			} else {
				Snackbar.make(requireView(), R.string.not_found_404, Snackbar.LENGTH_SHORT)
					.show()
			}
		} else {
			setItems.join()
		}
	}

	override fun getCurrentState(): ReaderState? = viewBinding?.run {
		val currentItem = recyclerView.findCurrentPagePosition()
		val adapter = recyclerView.adapter as? BaseReaderAdapter<*>
		val page = adapter?.getItemOrNull(currentItem) ?: return@run null
		val holder = recyclerView.findViewHolderForAdapterPosition(currentItem) as? WebtoonHolder
		holder?.stateForSave(page)
	}

	override fun onZoomIn() {
		viewBinding?.frame?.onZoomIn()
	}

	override fun onZoomOut() {
		viewBinding?.frame?.onZoomOut()
	}

	internal fun hasRemainingContent(delta: Int, chapterId: Long, page: Int): Boolean {
		val rv = viewBinding?.recyclerView ?: return true
		for (i in 0 until rv.childCount) {
			val child = rv.getChildAt(i) as? WebtoonFrameLayout ?: continue
			val item = readerAdapter?.getItemOrNull(rv.getChildAdapterPosition(child)) ?: continue
			if (item.chapterId != chapterId || item.index != page) continue
			val image = child.target
			if (image.isShown && !image.isReady) return true
			return hasPageRemainder(delta, child.top, child.bottom, rv.height, image.getScroll(), image.getScrollRange())
		}
		return true
	}

	override fun switchPageBy(delta: Int) {
		with(requireViewBinding().recyclerView) {
			val edge = getChildAt(if (delta > 0) 0 else childCount - 1) as? WebtoonFrameLayout
			val inner = edge?.target
			val hasInnerScroll = inner != null && if (delta > 0) inner.getScroll() < inner.getScrollRange() else inner.getScroll() > 0
			if (!hasInnerScroll && !canScrollVertically(delta)) {
				hapticFeedback(HapticEffect.REJECT)
			}
			if (isAnimationEnabled()) {
				smoothScrollBy(0, (height * 0.9).toInt() * delta, scrollInterpolator)
			} else {
				nestedScrollBy(0, (height * 0.9).toInt() * delta)
			}
		}
	}

	internal fun openLoadedBookmark(target: WebtoonBookmark): Boolean {
		val adapter = readerAdapter ?: return false
		for (position in 0 until adapter.itemCount) {
			val page = adapter.getItem(position)
			if (target.matches(page.id, page.chapterId, page.index)) {
				moveTo(position, page, target.state)
				return true
			}
		}
		return false
	}

	override fun switchPageTo(position: Int, smooth: Boolean) {
		val page = readerAdapter?.getItemOrNull(position) ?: return
		moveTo(position, page, null)
	}

	private fun moveTo(position: Int, page: ReaderPage, restore: ReaderState?) {
		val rv = requireViewBinding().recyclerView
		val generation = ++jumpGeneration
		rv.stopScroll()
		rv.firstVisibleItemPosition = position
		rv.doOnPreDraw {
			if (generation != jumpGeneration || viewBinding?.recyclerView !== rv) return@doOnPreDraw
			if (readerAdapter?.getItemOrNull(position) != page) return@doOnPreDraw
			val holder = rv.findViewHolderForAdapterPosition(position) as? WebtoonHolder ?: return@doOnPreDraw
			if (holder.boundData != page) return@doOnPreDraw
			if (restore != null) holder.restoreScroll(page, restore)
			rv.resetPageRange()
			updatePosition(rv, position, position, position, restore?.scroll)
		}
	}

	private fun updatePosition(rv: RecyclerView, position: Int, first: Int, last: Int, restored: Int? = null) {
		val page = readerAdapter?.getItemOrNull(position) ?: return
		selectedPage = page
		val holder = rv.findViewHolderForAdapterPosition(position) as? WebtoonHolder
		val offset = restored ?: holder?.takeIf { it.boundData == page }?.readyScroll()
		viewModel.onCurrentPageChanged(first, last, page, offset)
	}

	internal fun bookmarkState(): ReaderState? {
		val rv = viewBinding?.recyclerView ?: return null
		val target = selectedPage ?: return getCurrentState()
		for (i in 0 until rv.childCount) {
			val holder = rv.getChildViewHolder(rv.getChildAt(i)) as? WebtoonHolder ?: continue
			if (holder.boundData == target && holder.bindingAdapterPosition != RecyclerView.NO_POSITION) {
				return ReaderState(target.chapterId, target.index, holder.getScrollY())
			}
		}
		return getCurrentState()
	}

	override fun scrollBy(delta: Int, smooth: Boolean): Boolean {
		if (smooth && isAnimationEnabled()) {
			requireViewBinding().recyclerView.smoothScrollBy(0, delta, scrollInterpolator)
		} else {
			requireViewBinding().recyclerView.nestedScrollBy(0, delta)
		}
		return true
	}

	private fun handlePullProgressTop(progress: Float) {
		val binding = viewBinding ?: return
		if (canNavigateChapter(-1)) {
			binding.feedbackTop.setFeedbackText(getString(R.string.pull_to_prev_chapter))
		} else {
			binding.feedbackTop.setFeedbackText(getString(R.string.pull_top_no_prev))
		}
		binding.feedbackTop.updateFeedback(progress)
	}

	private fun handlePullProgressBottom(progress: Float) {
		val binding = viewBinding ?: return
		if (canNavigateChapter(1)) {
			binding.feedbackBottom.setFeedbackText(getString(R.string.pull_to_next_chapter))
		} else {
			binding.feedbackBottom.setFeedbackText(getString(R.string.pull_bottom_no_next))
		}
		binding.feedbackBottom.updateFeedback(progress)
	}

	private fun handlePullTriggeredTop() {
		val binding = viewBinding ?: return
		binding.feedbackTop.fadeOut()
		if (canNavigateChapter(-1)) {
			binding.recyclerView.hapticFeedback(HapticEffect.CONFIRM)
			switchChapterBy(-1)
		} else {
			binding.recyclerView.hapticFeedback(HapticEffect.REJECT)
		}
	}

	private fun handlePullTriggeredBottom() {
		val binding = viewBinding ?: return
		binding.feedbackBottom.fadeOut()
		if (canNavigateChapter(1)) {
			binding.recyclerView.hapticFeedback(HapticEffect.CONFIRM)
			switchChapterBy(1)
		} else {
			binding.recyclerView.hapticFeedback(HapticEffect.REJECT)
		}
	}

	private fun handlePullCancelled() {
		viewBinding?.apply {
			feedbackTop.fadeOut()
			feedbackBottom.fadeOut()
		}
	}

	private fun canNavigateChapter(delta: Int): Boolean {
		val controller = libraryGroupNavigationController
		if (controller?.isGroupReader == true) {
			return controller.canSwitchChapterBy(delta)
		}
		return if (delta > 0) canGoNext else canGoPrev
	}

	private fun switchChapterBy(delta: Int) {
		if (libraryGroupNavigationController?.switchChapterBy(delta) != true) {
			viewModel.switchChapterBy(delta)
		}
	}

	private fun RecyclerView.findCurrentPagePosition(): Int {
		val centerX = width / 2f
		val centerY = height - resources.getDimension(R.dimen.webtoon_pages_gap)
		if (centerY <= 0) {
			return RecyclerView.NO_POSITION
		}
		val view = findChildViewUnder(centerX, centerY) ?: return RecyclerView.NO_POSITION
		return getChildAdapterPosition(view)
	}

	private fun TextView.updateFeedback(progress: Float) {
		val clamped = progress.coerceIn(0f, 1.2f)
		this.alpha = clamped.coerceAtMost(1f)
		this.scaleX = 0.9f + 0.1f * clamped.coerceAtMost(1f)
		this.scaleY = this.scaleX
	}

	private fun TextView.fadeOut() {
		animate().alpha(0f).setDuration(150L).start()
	}

	private fun TextView.setFeedbackText(text: CharSequence) {
		if (this.alpha <= 0f && text.isNotEmpty()) {
			this.alpha = 0f
			this.text = text
			animate().alpha(1f).setDuration(120L).start()
		} else {
			this.text = text
		}
	}
}

internal fun hasPageRemainder(delta: Int, top: Int, bottom: Int, height: Int, offset: Int, range: Int): Boolean =
	if (delta > 0) bottom > height || offset < range else top < 0 || offset > 0
