package org.koitharu.kotatsu.reader.ui.pager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import com.davemorrissey.labs.subscaleview.DefaultOnImageEventListener
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.DecoderFactory
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.reader.ui.pager.vm.PageState
import java.io.IOException
import java.util.concurrent.TimeoutException

// Match the existing 30 s local reader fixture wait. Only count foreground SSIV rendering.
internal const val PAGE_RENDER_TIMEOUT_MS = 30_000L

internal class PageRender(
	private val scope: CoroutineScope,
	private val state: MutableStateFlow<PageState>,
	private val shown: (PageState.Loaded) -> Unit,
	private val convert: (PageState.Converting, Uri, IOException) -> Unit,
) : DefaultOnImageEventListener {

	private var request: PageState.Loaded? = null
	private var timeout: Job? = null
	private var active = false
	private var ready = false
	private var pendingFailure: Throwable? = null

	fun start(page: PageState.Loaded) {
		clear()
		request = page
		setActive(active)
	}

	fun clear() {
		timeout?.cancel()
		timeout = null
		request = null
		ready = false
		pendingFailure = null
	}

	fun setActive(value: Boolean) {
		active = value
		if (!value) {
			timeout?.cancel()
			timeout = null
			return
		}
		val page = current() ?: return
		pendingFailure?.let { return fail(it) }
		if (ready || timeout != null) return
		timeout = scope.launch {
			delay(PAGE_RENDER_TIMEOUT_MS)
			if (current() === page) fail(TimeoutException())
		}
	}

	private fun current() = request?.takeIf { state.value === it }

	override fun onReady() {
		if (current() == null) return
		ready = true
		timeout?.cancel()
	}

	override fun onImageLoaded() {
		val page = current() ?: return
		clear()
		shown(page)
	}

	override fun onTileLoadError(e: Throwable) = onImageLoadError(e)

	override fun onImageLoadError(e: Throwable) {
		if (e is RegionFailure && e.request !== request) return
		fail(if (e is RegionFailure) e.failure else e)
	}

	private fun fail(error: Throwable) {
		val page = current() ?: return
		if (error is CancellationException) return
		if (!active) {
			// A cached holder can return without a bind. Only recover if this request is still current.
			pendingFailure = error
			return
		}
		clear()
		val uri = (page.source as? ImageSource.Uri)?.uri
		if (!page.isConverted && uri != null && error is IOException) {
			val converting = PageState.Converting()
			if (state.compareAndSet(page, converting)) convert(converting, uri, error)
		} else {
			state.compareAndSet(page, PageState.Error(error))
		}
	}
}

// SSIV dispatches exceptions to the view's current listeners, even if the decoder was replaced.
internal class RegionFailure(val request: PageState.Loaded?, val failure: Throwable) : Exception(failure)

internal fun SubsamplingScaleImageView.setPageImage(source: ImageSource, request: PageState.Loaded?) {
	val factory = regionDecoderFactory
	regionDecoderFactory = object : DecoderFactory<ImageRegionDecoder> {
		override val bitmapConfig = factory.bitmapConfig
		override fun make(): ImageRegionDecoder {
			val decoder = factory.make()
			return object : ImageRegionDecoder by decoder {
				override fun init(context: Context, uri: Uri): Point = tagged { decoder.init(context, uri) }
				override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap =
					tagged { decoder.decodeRegion(sRect, sampleSize) }

				private inline fun <T> tagged(decode: () -> T): T = try {
					decode()
				} catch (e: CancellationException) {
					throw e
				} catch (e: Throwable) {
					throw RegionFailure(request, e)
				}
			}
		}
	}
	try {
		// setImage captures the factory synchronously for the region initialization coroutine.
		setImage(source)
	} finally {
		regionDecoderFactory = factory
	}
}
