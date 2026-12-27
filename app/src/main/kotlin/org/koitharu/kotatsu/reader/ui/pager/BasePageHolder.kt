package org.koitharu.kotatsu.reader.ui.pager

import android.content.ComponentCallbacks2
import android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.Animatable
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.view.View
import android.widget.ImageView
import androidx.annotation.CallSuper
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.viewbinding.ViewBinding
import com.davemorrissey.labs.subscaleview.DefaultOnImageEventListener
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.ui.applyActionColors
import org.koitharu.kotatsu.core.ui.isPrivateFavouritesHost
import org.koitharu.kotatsu.core.ui.list.lifecycle.LifecycleAwareViewHolder
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.isLowRamDevice
import org.koitharu.kotatsu.core.util.ext.isSerializable
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.databinding.LayoutPageInfoBinding
import org.koitharu.kotatsu.parsers.util.ifZero
import org.koitharu.kotatsu.reader.domain.PageLoader
import org.koitharu.kotatsu.reader.domain.UpscaleEffect
import org.koitharu.kotatsu.reader.ui.config.ReaderSettings
import org.koitharu.kotatsu.reader.ui.pager.vm.PageState
import org.koitharu.kotatsu.reader.ui.pager.vm.PageCrop
import org.koitharu.kotatsu.reader.ui.pager.vm.PageViewModel
import org.koitharu.kotatsu.reader.ui.pager.webtoon.WebtoonHolder

abstract class BasePageHolder<B : ViewBinding>(
	protected val binding: B,
	protected val loader: PageLoader,
	readerSettingsProducer: ReaderSettings.Producer,
	networkState: NetworkState,
	exceptionResolver: ExceptionResolver,
	lifecycleOwner: LifecycleOwner,
) : LifecycleAwareViewHolder(binding.root, lifecycleOwner), DefaultOnImageEventListener, ComponentCallbacks2 {

	protected val viewModel = PageViewModel(
		loader = loader,
		settingsProducer = readerSettingsProducer,
		networkState = networkState,
		exceptionResolver = exceptionResolver,
		isWebtoon = this is WebtoonHolder,
	)
	protected val bindingInfo = LayoutPageInfoBinding.bind(binding.root)
	protected abstract val ssiv: SubsamplingScaleImageView
	protected abstract val animatedImageView: ImageView

	protected val settings: ReaderSettings
		get() = viewModel.settingsProducer.value

	val context: Context
		get() = itemView.context

	// Track what is attached to SSIV, even when a newer load state is waiting for the UI thread.
	protected var imagePage: ReaderPage? = null
		private set

	var boundData: ReaderPage? = null
		private set

	private var afterCrop: (() -> Unit)? = null

	protected open fun captureCropPosition(old: PageCrop, next: PageCrop): (() -> Unit)? {
		val center = ssiv.getCenter() ?: return null
		val scale = ssiv.scale
		val x = old.translateX(center.x, next)
		val y = old.translateY(center.y, next)
		return {
			ssiv.setScaleAndCenter(scale, android.graphics.PointF(
				x.coerceIn(0f, ssiv.sWidth.toFloat()), y.coerceIn(0f, ssiv.sHeight.toFloat()),
			))
		}
	}

	final override fun onReady() {
		onPageReady()
		afterCrop?.invoke()
		afterCrop = null
	}

	protected abstract fun onPageReady()

	protected open fun applyShownSettings() = onPageReady()

	private var isProgressPending = false
	private val render = PageRender(lifecycleScope, viewModel.state, viewModel::onImageLoaded, viewModel::tryConvert)
	private var attached = false
	private val animation = PageAnimation()
	private var animatedLoadJob: Job? = null

	init {
		val clickListener = View.OnClickListener { v ->
			when (v.id) {
				R.id.button_retry -> viewModel.retry(
					page = boundData?.toMangaPage() ?: return@OnClickListener,
					isFromUser = true,
				)

				R.id.button_copy -> viewModel.copyErrorToClipboard(v.context)
				R.id.button_help -> showErrorHelp()
			}
		}
		bindingInfo.buttonRetry.setOnClickListener(clickListener)
		bindingInfo.buttonCopy.setOnClickListener(clickListener)
		bindingInfo.buttonHelp.setOnClickListener(clickListener)
	}

	@CallSuper
	protected open fun onConfigChanged(settings: ReaderSettings) {
		settings.applyBackground(itemView)
		val state = viewModel.state.value
		if (state is PageState.Shown && state.isAnimatedImage) {
			// Animated pages are rendered by Coil, not SSIV. Do not run the static bitmap path too.
			clearUpscale()
		} else {
			val recropping = state is PageState.Shown && viewModel.refreshCrop(state)
			if (settings.applyBitmapConfig(ssiv)) {
				if (!recropping) reloadImage()
			} else if (state is PageState.Shown && !recropping) {
				applyShownSettings()
			}
			ssiv.applyDownSampling(isResumed())
			applyUpscale()
		}
	}

	fun reloadImage() {
		val state = viewModel.state.value as? PageState.Shown ?: return
		if (state.isAnimatedImage) {
			return
		}
		settings.applyBitmapConfig(ssiv)
		imagePage = boundData
		ssiv.setPageImage(state.source, null)
	}

	fun bind(data: ReaderPage) {
		render.clear()
		afterCrop = null
		if (boundData?.id != data.id) {
			clearAnimation()
			clearUpscale()
		}
		boundData = data
		viewModel.onBind(data.toMangaPage())
		onBind(data)
	}

	@CallSuper
	protected open fun onBind(data: ReaderPage) = Unit

	override fun onCreate() {
		super.onCreate()
		ssiv.bindToLifecycle(this)
		ssiv.isEagerLoadingEnabled = !context.isLowRamDevice()
		ssiv.addOnImageEventListener(render)
		ssiv.addOnImageEventListener(this)
		context.registerComponentCallbacks(this)
		viewModel.state.observe(this, ::onStateChanged)
		viewModel.settingsProducer.observe(this, ::onConfigChanged)
	}

	override fun onResume() {
		super.onResume()
		animation.resume(animatedImageView.drawable as? Animatable)
		ssiv.applyDownSampling(isForeground = true)
		if (viewModel.state.value is PageState.Error && !viewModel.isLoading()) {
			boundData?.let { viewModel.retry(it.toMangaPage(), isFromUser = false) }
		}
		render.setActive(attached)
	}

	override fun onPause() {
		render.setActive(false)
		animation.pause(animatedImageView.drawable as? Animatable)
		super.onPause()
		ssiv.applyDownSampling(isForeground = false)
	}

	override fun onDestroy() {
		render.clear()
		context.unregisterComponentCallbacks(this)
		super.onDestroy()
	}

	open fun onTouchLockChanged(locked: Boolean) = Unit

	open fun onAttachedToWindow() {
		attached = true
		render.setActive(isResumed())
	}

	open fun onDetachedFromWindow() {
		attached = false
		render.setActive(false)
	}

	@CallSuper
	open fun onRecycled() {
		render.clear()
		hideProgress()
		clearUpscale()
		afterCrop = null
		viewModel.onRecycle()
		clearAnimation()
		imagePage = null
		ssiv.recycle()
	}

	override fun onTrimMemory(level: Int) {
		// TODO
	}

	override fun onConfigurationChanged(newConfig: Configuration) = Unit

	@Deprecated("Deprecated in Java")
	@Suppress("DEPRECATION")
	final override fun onLowMemory() = onTrimMemory(TRIM_MEMORY_COMPLETE)

	/**
	 * Decides the progress indicator's mode once per page, a moment after loading starts: real
	 * download progress when the server reported a content length by then, indeterminate otherwise.
	 * The mode is never changed while the indicator is on screen - Material forbids it, and the
	 * hide/re-show it forces looks like the progress rewinding and starting over.
	 */
	private val showProgressRunnable = Runnable {
		isProgressPending = false
		val bar = bindingInfo.progressBar
		val progress = (viewModel.state.value as? PageState.Loading)?.progress ?: -1
		if (bar.visibility != View.VISIBLE) {
			bar.isIndeterminate = progress !in 0..100
		}
		if (!bar.isIndeterminate && progress in 0..100) {
			bar.progress = progress
		}
		bar.show()
	}

	private fun showProgress(progress: Int) {
		val bar = bindingInfo.progressBar
		when {
			isProgressPending -> Unit // mode not decided yet, the runnable picks up the latest value
			bar.visibility != View.VISIBLE -> {
				isProgressPending = true
				bar.postDelayed(showProgressRunnable, PROGRESS_MODE_DELAY)
			}

			!bar.isIndeterminate && progress in 0..100 -> bar.setProgressCompat(progress, true)
		}
	}

	private fun hideProgress() {
		bindingInfo.progressBar.removeCallbacks(showProgressRunnable)
		isProgressPending = false
		bindingInfo.progressBar.hide()
	}

	protected open fun onStateChanged(state: PageState) {
		if (viewModel.state.value !== state) return
		render.clear()
		bindingInfo.layoutError.isVisible = state is PageState.Error
		bindingInfo.layoutProgress.isGone = state.isFinalState()
		when (state) {
			is PageState.Converting -> {
				bindingInfo.textViewStatus.setText(R.string.processing_)
				bindingInfo.textViewStatus.isVisible = true
			}

			is PageState.Empty -> {
				bindingInfo.textViewStatus.isVisible = false
			}

			is PageState.Error -> {
				bindingInfo.applyPageErrorPalette()
				val e = state.error
				val guidance = buildReaderErrorGuidance(context, e, boundData?.source)
				bindingInfo.textViewError.text = buildString {
					append(e.getDisplayMessage(context.resources))
					append("\n\n")
					append(guidance.shortHint)
				}
				bindingInfo.buttonRetry.setText(
					ExceptionResolver.getResolveStringId(e).ifZero { R.string.try_again },
				)
				bindingInfo.buttonCopy.isVisible = e.isSerializable()
				bindingInfo.buttonHelp.isVisible = true
				bindingInfo.layoutError.isVisible = true
				hideProgress()
			}

			is PageState.Loaded -> {
				bindingInfo.textViewStatus.setText(R.string.preparing_)
				bindingInfo.textViewStatus.isVisible = true
				if (state.isAnimatedImage) {
					showAnimatedImage(state)
				} else {
					clearAnimation()
					settings.applyBitmapConfig(ssiv)
					afterCrop = state.previousCrop?.takeIf { ssiv.isReady }?.let { captureCropPosition(it, state.crop) }
					imagePage = boundData
					render.start(state)
					ssiv.setPageImage(state.source, state)
				}
			}

			is PageState.Loading -> {
				bindingInfo.textViewStatus.isVisible = false
				showProgress(state.progress)
				if (state.preview != null && ssiv.getState() == null) {
					settings.applyBitmapConfig(ssiv)
					imagePage = null
					ssiv.setImage(state.preview)
				}
			}

			is PageState.Shown -> {
				if (viewModel.state.value === state) viewModel.refreshCrop(state)
				ssiv.post { applyUpscale() }
			}
		}
	}

	private fun clearAnimation() {
		animatedLoadJob?.cancel()
		animatedLoadJob = null
		animation.clear(animatedImageView.drawable as? Animatable)
		animatedImageView.setImageDrawable(null)
		animatedImageView.isGone = true
		ssiv.isVisible = true
	}

	private fun showAnimatedImage(state: PageState.Loaded) {
		val uri = (state.source as? ImageSource.Uri)?.uri ?: return
		clearAnimation()
		imagePage = null
		ssiv.recycle()
		ssiv.isGone = true
		animatedImageView.isVisible = true
		animatedLoadJob = lifecycleScope.launch(Dispatchers.Main) {
			val drawable = try {
				loader.loadAnimatedDrawable(uri)
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				null
			}
			if (!isActive || viewModel.state.value !== state) return@launch
			if (drawable !is Animatable) {
				// Let the static Loaded branch install the source. Only SSIV can confirm success.
				viewModel.state.compareAndSet(state, state.copy(isAnimatedImage = false))
				return@launch
			}
			animatedImageView.setImageDrawable(drawable)
			animation.attach(drawable, isResumed())
			bindingInfo.textViewStatus.isVisible = false
			viewModel.onImageLoaded(state)
		}
	}

	private fun showErrorHelp() {
		val error = (viewModel.state.value as? PageState.Error)?.error ?: return
		val guidance = buildReaderErrorGuidance(context, error, boundData?.source)
		MaterialAlertDialogBuilder(context)
			.setTitle(guidance.title)
			.setMessage(guidance.message)
			.setPositiveButton(android.R.string.ok, null)
			.apply {
				val actionUrl = guidance.actionUrl
				val actionLabel = guidance.actionLabel
				if (actionUrl != null && actionLabel != null) {
					setNeutralButton(actionLabel) { _, _ ->
						runCatching {
							context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(actionUrl)))
						}
					}
				}
			}
			.show()
	}

	private fun applyUpscale() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
			return
		}
		// gate on the page's native resolution vs screen, not the current zoom level,
		// so high-res pages never get processed no matter how far the user zooms in
		val fitScale = if (ssiv.isReady && ssiv.sWidth > 0) {
			ssiv.width / ssiv.sWidth.toFloat()
		} else {
			0f
		}
		val isPowerSaveMode = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
		val effect = if (settings.isUpscaleEnabled && !isPowerSaveMode && fitScale > UpscaleEffect.MIN_SCALE) {
			UpscaleEffect.create(fitScale)
		} else {
			null
		}
		boundData?.let { UpscaleEffect.registerView(it.id, ssiv) }
		ssiv.setRenderEffect(effect)
		boundData?.let { UpscaleEffect.setActive(it.id, effect != null) }
	}

	private fun clearUpscale() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
			return
		}
		ssiv.setRenderEffect(null)
		boundData?.let { UpscaleEffect.setActive(it.id, false) }
	}

	private companion object {

		const val PROGRESS_MODE_DELAY = 500L
	}

	protected fun SubsamplingScaleImageView.applyDownSampling(isForeground: Boolean) {
		downSampling = when {
			isForeground || !settings.isReaderOptimizationEnabled -> 1
			BuildConfig.DEBUG -> 32
			context.isLowRamDevice() -> 8
			else -> 4
		}
	}
}

internal fun LayoutPageInfoBinding.applyPageErrorPalette() {
	val context = layoutError.context
	val palette = context.miyorareViewPaletteFromPreferences(context.isPrivateFavouritesHost()) ?: return
	layoutError.backgroundTintList = ColorStateList.valueOf(palette.surface)
	textViewError.setTextColor(palette.onSurface)
	textViewError.compoundDrawablesRelative.forEach { it?.mutate()?.setTint(palette.primary) }
	buttonRetry.applyActionColors(palette, filled = true)
	buttonCopy.applyActionColors(palette)
	buttonHelp.applyActionColors(palette)
}
