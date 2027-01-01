package org.koitharu.kotatsu.reader.ui.pager

import com.davemorrissey.labs.subscaleview.ImageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.reader.ui.pager.vm.PageState
import java.io.IOException
import java.util.concurrent.TimeoutException

@OptIn(ExperimentalCoroutinesApi::class)
class PageRenderTest {
	private val page = PageState.Loaded(ImageSource.resource(1), isConverted = true)
	private val state = MutableStateFlow<PageState>(page)

	private fun CoroutineScope.render() = PageRender(
		this, state,
		shown = { state.value = PageState.Shown(it.source, it.isConverted) },
		convert = { _, _, _ -> error("Already converted") },
	).apply {
		setActive(true)
		start(page)
	}

	@Test
	fun failedBaseTileLeavesPreparingAndLateCompletionCannotHideRetry() = runTest {
		val render = render()
		val error = IOException()
		render.onTileLoadError(RegionFailure(page, error))
		render.onImageLoaded()
		advanceUntilIdle()
		assertSame(error, (state.value as PageState.Error).error)
	}

	@Test
	fun cancellationRecycleAndOldDecoderCannotFailTheSamePageOnRebind() = runTest {
		val render = render()
		render.onTileLoadError(CancellationException())
		assertSame(page, state.value)
		render.clear()
		state.value = PageState.Empty
		render.onTileLoadError(IOException())
		advanceUntilIdle()
		assertSame(PageState.Empty, state.value)
		val next = page.copy()
		state.value = next
		render.start(next)
		render.onTileLoadError(RegionFailure(page, IOException()))
		assertSame(next, state.value)
		render.onImageLoaded()
		assertTrue(state.value is PageState.Shown)
	}

	@Test
	fun failedZoomTileKeepsTheShownImage() = runTest {
		val render = render()
		render.onReady()
		render.onImageLoaded()
		val shown = state.value as PageState.Shown
		render.onTileLoadError(IOException())
		advanceUntilIdle()
		assertSame(shown, state.value)
	}

	@Test
	fun onlySilentForegroundPreparingTimesOut() = runTest {
		val render = render()
		advanceTimeBy(PAGE_RENDER_TIMEOUT_MS - 1)
		assertSame(page, state.value)
		render.setActive(false)
		advanceTimeBy(PAGE_RENDER_TIMEOUT_MS)
		assertSame(page, state.value)
		render.setActive(true)
		advanceTimeBy(PAGE_RENDER_TIMEOUT_MS - 1)
		assertSame(page, state.value)
		advanceUntilIdle()
		assertTrue((state.value as PageState.Error).error is TimeoutException)
		render.onImageLoaded()
		assertTrue(state.value is PageState.Error)
	}

	@Test
	fun readyDisarmsTimeoutAndRetryDoesNotInheritIt() = runTest {
		val render = render()
		render.onReady()
		render.setActive(false)
		render.setActive(true)
		advanceTimeBy(PAGE_RENDER_TIMEOUT_MS * 2)
		assertSame(page, state.value)
		render.onImageLoaded()
		state.value = page
		render.start(page)
		val loading = PageState.Loading(null, -1)
		state.value = loading
		advanceUntilIdle()
		assertSame(loading, state.value)
	}

	@Test
	fun cachedHolderRecoversOnlyWhenItsRequestBecomesVisibleAgain() = runTest {
		val render = render()
		val error = IOException()
		render.setActive(false)
		render.onTileLoadError(RegionFailure(page, error))
		advanceTimeBy(PAGE_RENDER_TIMEOUT_MS * 2)
		assertSame(page, state.value)
		render.setActive(true)
		assertSame(error, (state.value as PageState.Error).error)
	}

	@Test
	fun leavingAndRebindingDropsOffscreenFailure() = runTest {
		val render = render()
		render.setActive(false)
		render.onTileLoadError(IOException())
		assertSame(page, state.value)
		val other = page.copy(source = ImageSource.resource(2))
		state.value = other
		render.start(other)
		render.setActive(true)
		assertSame(other, state.value)
		render.onImageLoaded()
		advanceUntilIdle()
		assertSame(other.source, (state.value as PageState.Shown).source)
	}
}
