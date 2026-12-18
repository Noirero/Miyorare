package org.koitharu.kotatsu.explore.ui

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.animation.doOnEnd
import androidx.core.graphics.Insets
import androidx.core.view.isInvisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import coil3.ImageLoader
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.databinding.FragmentExploreBinding
import org.koitharu.kotatsu.databinding.ItemExploreRailBinding
import org.koitharu.kotatsu.explore.domain.Showcase
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.settings.compose.MiyorareTheme
import kotlin.math.abs
import com.google.android.material.R as materialR

/** Two adjacent pages with one scroll owner each. Only a drag on a rail thumb can page horizontally. */
internal class ShowcasePanel(
	private val binding: FragmentExploreBinding,
	owner: LifecycleOwner,
	private val model: ExploreViewModel,
	loader: ImageLoader,
	dispatcher: OnBackPressedDispatcher,
	open: (Manga) -> Unit,
) : DefaultLifecycleObserver {
	private val root = binding.root
	private val panel = binding.showcasePanel
	private val reverse = binding.showcaseReturn
	private val palette = root.context.miyorareViewPaletteFromPreferences()
	private val active = MutableStateFlow(false)
	private var data by mutableStateOf<Showcase?>(null)
	private var visible by mutableStateOf(false)
	private var fraction = 0f
	private var animator: ValueAnimator? = null
	private var source: ItemExploreRailBinding? = null
	private var overlay: ItemExploreRailBinding? = null
	private val back = object : OnBackPressedCallback(false) {
		override fun handleOnBackPressed() = close()
	}
	private val guard = ViewTreeObserver.OnPreDrawListener {
		if (data?.let(model::isCurrentShowcase) == false) {
			data = null
			binding.showcaseContent.isInvisible = true
		}
		true
	}

	init {
		dispatcher.addCallback(owner, back)
		owner.lifecycle.addObserver(this)
		configure(reverse, returning = true)
		panel.setBackgroundColor(palette?.surface ?: MaterialColors.getColor(root, materialR.attr.colorSurface))
		root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> position(fraction) }
		root.viewTreeObserver.addOnPreDrawListener(guard)
		binding.showcaseContent.apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				if (visible) MiyorareTheme {
					ShowcaseScreen(data, loader) { manga ->
						val current = data
						if (back.isEnabled && current != null && model.isCurrentShowcase(current)) open(manga)
					}
				}
			}
		}
		active.flatMapLatest { if (it) model.showcaseData else flowOf(null) }
			.observe(owner, Lifecycle.State.STARTED) { value ->
				data = value?.takeIf(model::isCurrentShowcase)
				binding.showcaseContent.isInvisible = data == null && !active.value
			}
	}

	fun applyInsets(insets: Insets) {
		val gap = (72 * root.resources.displayMetrics.density).toInt()
		panel.setPadding(insets.left, 0, insets.right, insets.bottom + gap)
	}

	fun bindEntry(rail: ItemExploreRailBinding) = configure(rail, returning = false)

	private fun configure(rail: ItemExploreRailBinding, returning: Boolean) {
		style(rail, returning)
		val view = rail.root
		val slop = ViewConfiguration.get(view.context).scaledTouchSlop
		var startX = 0f
		var startY = 0f
		var drag: ShowcaseDrag? = null
		// Keyboard and accessibility activation is independent of touch release/velocity.
		view.setOnClickListener {
			if (source == null && animator == null && returning == back.isEnabled) settle(!returning)
		}
		view.setOnTouchListener { _, event ->
			val dx = event.rawX - startX
			when (event.actionMasked) {
				MotionEvent.ACTION_DOWN -> {
					val thumb = rail.railThumb
					val travel = view.width - thumb.width - 2 * (thumb.layoutParams as FrameLayout.LayoutParams).leftMargin
					if (animator != null || source != null || travel <= 0 || returning != back.isEnabled ||
						event.x < thumb.left || event.x > thumb.right
					) return@setOnTouchListener true
					view.parent.requestDisallowInterceptTouchEvent(true)
					startX = event.rawX
					startY = event.rawY
					drag = ShowcaseDrag(returning, travel.toFloat())
				}
				MotionEvent.ACTION_MOVE -> {
					val gesture = drag ?: return@setOnTouchListener true
					if (source == null) {
						val dy = abs(event.rawY - startY)
						if (dy > slop && dy > abs(dx)) {
							drag = null
							view.parent.requestDisallowInterceptTouchEvent(false)
							return@setOnTouchListener true
						}
						if (abs(dx) < slop) return@setOnTouchListener true
						begin(rail, returning)
					}
					position(gesture.position(dx))
				}
				MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
					val gesture = drag ?: return@setOnTouchListener true
					drag = null
					view.parent?.requestDisallowInterceptTouchEvent(false)
					val cancelled = event.actionMasked != MotionEvent.ACTION_UP
					if (source === rail || (!cancelled && gesture.destination(dx, false) != returning)) {
						settle(gesture.destination(dx, cancelled))
					}
				}
			}
			true
		}
	}

	private fun style(rail: ItemExploreRailBinding, returning: Boolean) {
		fun pill(color: Int) = GradientDrawable().apply {
			cornerRadius = 1000f
			setColor(ColorStateList.valueOf(color))
		}
		rail.root.background = pill(palette?.surfaceContainerHigh ?: MaterialColors.getColor(root, materialR.attr.colorSurfaceContainerHigh))
		rail.railLabel.setText(if (returning) R.string.showcase_return else R.string.showcase_open)
		rail.railLabel.setTextColor(palette?.onSurface ?: MaterialColors.getColor(root, materialR.attr.colorOnSurface))
		rail.root.contentDescription = rail.railLabel.text
		rail.railThumb.apply {
			(layoutParams as FrameLayout.LayoutParams).gravity = Gravity.CENTER_VERTICAL or
				if (returning) Gravity.RIGHT else Gravity.LEFT
			text = if (returning) "«" else "»"
			background = pill(palette?.primary ?: MaterialColors.getColor(root, androidx.appcompat.R.attr.colorPrimary))
			setTextColor(palette?.onPrimary ?: MaterialColors.getColor(root, materialR.attr.colorOnPrimary))
		}
	}

	private fun begin(rail: ItemExploreRailBinding, returning: Boolean) {
		source = rail
		active.value = true
		visible = true
		panel.isInvisible = false
		binding.layoutContent.isInvisible = false
		// Keep a stationary track under the finger while both page containers translate.
		val view = rail.root
		val origin = IntArray(2).also(root::getLocationInWindow)
		val start = IntArray(2).also(view::getLocationInWindow)
		val x = start[0] - origin[0]
		val y = start[1] - origin[1]
		overlay = ItemExploreRailBinding.inflate(LayoutInflater.from(root.context), root, false).also {
			style(it, returning)
			it.root.measure(
				View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(view.height, View.MeasureSpec.EXACTLY),
			)
			it.root.layout(x, y, x + view.width, y + view.height)
			root.overlay.add(it.root)
		}
		view.alpha = 0f
		reverse.root.alpha = 0f
	}

	private fun position(value: Float) {
		fraction = value
		binding.layoutContent.translationX = -root.width * value
		panel.translationX = root.width * (1f - value)
		overlay?.let { rail ->
			val thumb = rail.railThumb
			val travel = rail.root.width - thumb.width - 2 * (thumb.layoutParams as FrameLayout.LayoutParams).leftMargin
			thumb.translationX = travel * (if (source === reverse) value - 1f else value)
			rail.railLabel.alpha = 1f - (4f * value * (1 - value))
		}
	}

	private fun settle(show: Boolean) {
		stopAnimation()
		val end = if (show) 1f else 0f
		active.value = true
		visible = true
		panel.isInvisible = false
		binding.layoutContent.isInvisible = false
		val motion = ValueAnimator.ofFloat(fraction, end)
		animator = motion
		motion.duration = (240 * abs(end - fraction)).toLong()
		motion.interpolator = DecelerateInterpolator()
		motion.addUpdateListener { position(it.animatedValue as Float) }
		motion.doOnEnd { finish(show) }
		motion.start()
	}

	private fun stopAnimation() {
		animator?.removeAllListeners()
		animator?.cancel()
		animator = null
	}

	private fun finish(show: Boolean) {
		animator = null
		overlay?.let { root.overlay.remove(it.root) }
		overlay = null
		source?.root?.alpha = 1f
		source = null
		reverse.root.alpha = 1f
		position(if (show) 1f else 0f)
		panel.isInvisible = !show
		binding.layoutContent.isInvisible = show
		active.value = show
		visible = show
		back.isEnabled = show
	}

	fun hide() {
		stopAnimation()
		finish(false)
	}

	fun close() {
		if (active.value) settle(false)
	}

	override fun onStop(owner: LifecycleOwner) {
		stopAnimation()
		finish(back.isEnabled)
	}

	override fun onDestroy(owner: LifecycleOwner) {
		stopAnimation()
		if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnPreDrawListener(guard)
	}
}
