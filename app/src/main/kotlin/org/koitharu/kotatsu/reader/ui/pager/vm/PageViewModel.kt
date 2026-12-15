package org.koitharu.kotatsu.reader.ui.pager.vm

import android.content.Context
import android.graphics.Rect
import android.net.Uri
import androidx.annotation.WorkerThread
import com.davemorrissey.labs.subscaleview.DefaultOnImageEventListener
import com.davemorrissey.labs.subscaleview.ImageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import okio.IOException
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.util.ext.copyToClipboard
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.throttle
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.reader.domain.PageLoadFailureEvents
import org.koitharu.kotatsu.reader.domain.PageLoader
import org.koitharu.kotatsu.reader.domain.ReaderDiagnostics
import org.koitharu.kotatsu.reader.ui.config.ReaderSettings

class PageViewModel(
	private val loader: PageLoader,
	val settingsProducer: ReaderSettings.Producer,
	private val networkState: NetworkState,
	private val exceptionResolver: ExceptionResolver,
	private val isWebtoon: Boolean,
) : DefaultOnImageEventListener {

	private val scope = loader.loaderScope + Dispatchers.Main.immediate
	private var job: Job? = null
	private var cropJob: Job? = null

	val state = MutableStateFlow<PageState>(PageState.Empty)

	@Volatile private var diagnosticLoad: ReaderDiagnostics.Operation? = null

	fun isLoading() = job?.isActive == true

	fun onBind(page: MangaPage) {
		cropJob?.cancel()
		val prevJob = job
		job = scope.launch(Dispatchers.Default) {
			prevJob?.cancelAndJoin()
			doLoad(page, force = false)
		}
	}

	fun retry(page: MangaPage, isFromUser: Boolean) {
		cropJob?.cancel()
		val prevJob = job
		job = scope.launch {
			prevJob?.cancelAndJoin()
			val e = (state.value as? PageState.Error)?.error
			if (e != null && ExceptionResolver.canResolve(e)) {
				if (isFromUser) {
					exceptionResolver.resolve(e)
				}
			}
			withContext(Dispatchers.Default) {
				doLoad(page, force = true)
			}
		}
	}

	fun copyErrorToClipboard(context: Context) {
		val e = (state.value as? PageState.Error)?.error ?: return
		context.copyToClipboard(context.getString(R.string.error), e.stackTraceToString())
	}

	fun onRecycle() {
		diagnosticLoad = null
		state.value = PageState.Empty
		cropJob?.cancel()
		job?.cancel()
	}

	override fun onImageLoaded() {
		val diagnostic = diagnosticLoad
		val before = state.getAndUpdate { currentState ->
			if (currentState is PageState.Loaded) {
				PageState.Shown(currentState.source, currentState.isConverted, currentState.isAnimatedImage, currentState.crop)
			} else {
				currentState
			}
		}
		if (before is PageState.Loaded) diagnostic?.pageReady()
	}

	override fun onImageLoadError(e: Throwable) {
		e.printStackTraceDebug()

		state.update { currentState ->
			if (currentState is PageState.Loaded) {
				val uri = (currentState.source as? ImageSource.Uri)?.uri
				if (!currentState.isConverted && uri != null && e is IOException) {
					tryConvert(uri, e)
					PageState.Converting()
				} else {
					PageState.Error(e)
				}
			} else {
				currentState
			}
		}
	}

	private fun tryConvert(uri: Uri, e: Exception) {
		cropJob?.cancel()
		val prevJob = job
		job = scope.launch(Dispatchers.Default) {
			prevJob?.join()
			state.value = PageState.Converting()
			try {
				val newUri = loader.convertBimap(uri)
				state.value = prepare(newUri, converted = true, animated = false)
			} catch (ce: CancellationException) {
				throw ce
			} catch (e2: Throwable) {
				e2.printStackTrace()
				e.addSuppressed(e2)
				state.value = PageState.Error(e)
			}
		}
	}

	@WorkerThread
	private suspend fun doLoad(data: MangaPage, force: Boolean) = coroutineScope {
		diagnosticLoad = loader.diagnostics?.begin()
		state.value = PageState.Loading(null, -1)
		val previewJob = launch {
			val preview = loader.loadPreview(data) ?: return@launch
			state.update {
				if (it is PageState.Loading) it.copy(preview = preview) else it
			}
		}
		try {
			val task = loader.loadPageAsync(data, force)
			val progressObserver = observeProgress(this, task.progressAsFlow())
			val uri = task.await()
			progressObserver.cancelAndJoin()
			previewJob.cancel()
			val isAnimatedImage = loader.isAnimatedImage(uri)
			state.value = prepare(uri, converted = false, animated = isAnimatedImage)
		} catch (e: CancellationException) {
			throw e
		} catch (e: Throwable) {
			e.printStackTraceDebug()
			PageLoadFailureEvents.report(data, e)
			state.value = PageState.Error(e)
			if (e is IOException && !networkState.value) {
				networkState.awaitForConnection()
				retry(data, isFromUser = false)
			}
		}
	}

	private fun observeProgress(scope: CoroutineScope, progress: Flow<Float>) = progress
		.throttle(250)
		.onEach {
			val progressValue = (100 * it).toInt()
			state.update { currentState ->
				if (currentState is PageState.Loading) {
					currentState.copy(progress = progressValue)
				} else {
					currentState
			}
		}
		}.launchIn(scope)

	private suspend fun prepare(uri: Uri, converted: Boolean, animated: Boolean): PageState.Loaded {
		val enabled = !animated && settingsProducer.value.isPagesCropEnabled(isWebtoon)
		val bounds = if (enabled) loader.getTrimmedBounds(uri) else null
		return PageState.Loaded(
			uri.toImageSource(bounds), converted, animated,
			PageCrop(enabled, bounds?.left ?: 0, bounds?.top ?: 0),
		)
	}

	// The shown image stays on screen during detection. Never publish against another binding.
	fun refreshCrop(shown: PageState.Shown): Boolean {
		cropJob?.cancel()
		val enabled = settingsProducer.value.isPagesCropEnabled(isWebtoon)
		if (!shown.crop.needsUpdate(enabled, shown.isAnimatedImage)) return false
		val uri = (shown.source as? ImageSource.Uri)?.uri ?: return false
		cropJob = scope.launch {
			val next = withContext(Dispatchers.Default) { prepare(uri, shown.isConverted, false) }
			if (state.value === shown && next.crop.enabled == settingsProducer.value.isPagesCropEnabled(isWebtoon)) {
				state.compareAndSet(shown, next.copy(previousCrop = shown.crop))
			}
		}
		return true
	}

	private fun Uri.toImageSource(bounds: Rect?): ImageSource {
		val source = ImageSource.uri(this)
		return if (bounds != null) {
			source.region(bounds)
		} else {
			source
		}
	}
}
