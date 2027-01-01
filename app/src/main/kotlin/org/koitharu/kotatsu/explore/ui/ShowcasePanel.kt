package org.koitharu.kotatsu.explore.ui

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.core.animation.doOnEnd
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import coil3.ImageLoader
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.databinding.FragmentExploreBinding
import org.koitharu.kotatsu.databinding.ItemExploreRailBinding
import org.koitharu.kotatsu.explore.domain.Showcase
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.settings.compose.MiyorareTheme
import kotlin.math.abs
import com.google.android.material.R as materialR

/** Only the entry thumb and the floating return button can page horizontally. */
internal class ShowcasePanel(
	private val binding: FragmentExploreBinding,
	owner: LifecycleOwner,
	updates: Flow<Showcase?>,
	private val isCurrent: (Showcase) -> Boolean,
	loader: ImageLoader,
	dispatcher: OnBackPressedDispatcher,
	private val navigation: ShowcaseNavigation = ShowcaseNavigation(),
	private val onEntered: () -> Unit = {},
	private val onActiveChanged: (Boolean) -> Unit = {},
	private val onSettings: () -> Unit = {},
	private val onOverflow: (View) -> Unit = {},
	open: (Manga) -> Unit,
) : DefaultLifecycleObserver {
	private val root = binding.root
	private val panel = binding.showcasePanel
	private val returnButton = binding.showcaseReturn
	private val returnMargin = (returnButton.layoutParams as FrameLayout.LayoutParams).bottomMargin
	private val returnHint = binding.showcaseReturnHint
	private val palette = root.context.miyorareViewPaletteFromPreferences()
	private val railColors = ShowcaseRailColors(
		palette?.primary ?: MaterialColors.getColor(root, androidx.appcompat.R.attr.colorPrimary),
	)
	private val motionEnabled get() = root.context.isAnimationsEnabled && ValueAnimator.areAnimatorsEnabled()
	private val active = MutableStateFlow(false)
	private val showing get() = navigation.opened
	private var resumed = false
	private var stripes: ValueAnimator? = null
	private var data by mutableStateOf<Showcase?>(null)
	private var failed by mutableStateOf(false)
	private var visible by mutableStateOf(false)
	private var fraction = 0f
	private var animator: ValueAnimator? = null
	private var source: ItemExploreRailBinding? = null
	private var returnDrag = false
	private var returnTravel = 0f
	private var contentBottomPadding by mutableStateOf(72.dp)
	private var overlay: ItemExploreRailBinding? = null
	private val back = object : OnBackPressedCallback(false) {
		override fun handleOnBackPressed() {
			if (!returnDrag && animator == null && !navigation.back()) settle(false)
		}
	}
	private val guard = ViewTreeObserver.OnPreDrawListener {
		if (data?.let(isCurrent) == false) {
			data = null
			binding.showcaseContent.isInvisible = true
		}
		true
	}

	init {
		dispatcher.addCallback(owner, back)
		owner.lifecycle.addObserver(this)
		panel.setBackgroundColor(Color.TRANSPARENT)
		binding.styleShowcaseControls()
		binding.showcaseSettings.setOnClickListener { if (back.isEnabled) onSettings() }
		binding.showcaseOverflow.setOnClickListener { if (back.isEnabled) onOverflow(it) }
		configureDrag(returnButton, returnButton, null)
		root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> position(fraction) }
		root.viewTreeObserver.addOnPreDrawListener(guard)
		binding.showcaseContent.apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				if (visible) MiyorareTheme {
					ShowcaseScreen(data, loader, navigation, contentBottomPadding, failed) { manga ->
						val current = data
						if (back.isEnabled && current != null && isCurrent(current)) open(manga)
					}
				}
			}
		}
		// Keep the same subscription and lazy lists across a detail Activity or a hidden tab.
		// A fresh subscription emits a privacy reset before the first query. Real resets must
		// still clear the screen, and closing the panel or destroying the view cancels the read.
		active.flatMapLatest { enabled ->
			failed = false
			if (enabled) updates.catch {
				if (it !is Exception) throw it
				failed = true
				emit(null)
			} else flowOf(null)
		}
			.observe(owner) { value ->
				data = value?.takeIf(isCurrent)?.also(navigation::reconcile)
				binding.showcaseContent.isInvisible = data == null && !active.value
			}
		if (navigation.opened) finish(true)
	}

	fun applyInsets(insets: Insets) {
		// The host includes the floating navbar in bottom. Only controls and list ends need clearance.
		panel.setPadding(insets.left, 0, insets.right, 0)
		val params = returnButton.layoutParams as FrameLayout.LayoutParams
		params.leftMargin = returnMargin + insets.left
		params.rightMargin = returnMargin + insets.right
		params.bottomMargin = returnMargin + insets.bottom
		returnButton.layoutParams = params
		returnHint.translationY = -insets.bottom.toFloat()
		contentBottomPadding = 72.dp + (insets.bottom / root.resources.displayMetrics.density).dp
		position(fraction)
	}

	fun bindEntry(rail: ItemExploreRailBinding) {
		styleEntry(rail)
		configureDrag(rail.root, rail.railThumb, rail)
	}

	private fun configureDrag(view: View, thumb: View, rail: ItemExploreRailBinding?) {
		val returning = rail == null
		val slop = ViewConfiguration.get(view.context).scaledTouchSlop
		var startX = 0f
		var startY = 0f
		var drag: ShowcaseDrag? = null
		// Keyboard and accessibility activation is independent of touch release/velocity.
		view.setOnClickListener {
			if (resumed && source == null && !returnDrag && animator == null && showing == returning) {
				settle(!returning)
			}
		}
		view.setOnTouchListener { _, event ->
			val dx = event.rawX - startX
			when (event.actionMasked) {
				MotionEvent.ACTION_DOWN -> {
					drag = null
					val margin = (thumb.layoutParams as FrameLayout.LayoutParams).leftMargin
					val travel = if (returning) thumb.left - margin else view.width - thumb.width - 2 * margin
					if (!resumed || animator != null || source != null || returnDrag || travel <= 0 || showing != returning ||
						(!returning && (event.x < thumb.left || event.x > thumb.right))
					) return@setOnTouchListener true
					if (returning) returnTravel = travel.toFloat()
					view.parent.requestDisallowInterceptTouchEvent(true)
					thumb.setPressedScale(true)
					startX = event.rawX
					startY = event.rawY
					drag = ShowcaseDrag(returning, travel.toFloat())
				}
				MotionEvent.ACTION_MOVE -> {
					val gesture = drag ?: return@setOnTouchListener true
					if (!resumed || showing != returning || animator != null) return@setOnTouchListener true
					if (source == null && !returnDrag) {
						val dy = abs(event.rawY - startY)
						if (dy > slop && dy > abs(dx)) {
							thumb.setPressedScale(false)
							drag = null
							view.parent.requestDisallowInterceptTouchEvent(false)
							return@setOnTouchListener true
						}
						if (abs(dx) < slop) return@setOnTouchListener true
						if (rail != null) {
							begin(rail)
						} else {
							returnDrag = true
							returnHint.isVisible = false
							binding.layoutContent.isVisible = true
						}
					}
					position(gesture.position(dx))
				}
				MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
					val gesture = drag ?: return@setOnTouchListener true
					drag = null
					thumb.setPressedScale(false)
					view.parent?.requestDisallowInterceptTouchEvent(false)
					val cancelled = event.actionMasked != MotionEvent.ACTION_UP
					if (resumed && showing == returning && animator == null &&
						(returnDrag || source != null || gesture.destination(dx, cancelled) != showing)
					) {
						settle(gesture.destination(dx, cancelled))
					}
				}
			}
			true
		}
	}

	private fun styleEntry(rail: ItemExploreRailBinding) {
		rail.root.background = ShowcaseTrack(
			palette?.surfaceContainerHigh ?: MaterialColors.getColor(root, materialR.attr.colorSurfaceContainerHigh),
			railColors, false, root.resources.displayMetrics.density,
		)
		rail.railLabel.setText(R.string.showcase_open)
		rail.railLabel.setTextColor(palette?.onSurface ?: MaterialColors.getColor(root, materialR.attr.colorOnSurface))
		rail.root.contentDescription = rail.railLabel.text
		rail.railThumb.apply {
			(layoutParams as FrameLayout.LayoutParams).gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
			text = "»"
			background = GradientDrawable().apply {
				shape = GradientDrawable.OVAL
				setColor(Color.WHITE)
			}
			setTextColor(railColors.arrow)
		}
	}

	private fun View.setPressedScale(pressed: Boolean) {
		val target = if (pressed) 1.08f else 1f
		animate().cancel()
		if (motionEnabled) {
			animate().scaleX(target).scaleY(target).setDuration(100L).start()
		} else {
			scaleX = target
			scaleY = target
		}
	}

	private fun begin(rail: ItemExploreRailBinding) {
		source = rail
		returnDrag = false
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
			styleEntry(it)
			it.root.measure(
				View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(view.height, View.MeasureSpec.EXACTLY),
			)
			it.root.layout(x, y, x + view.width, y + view.height)
			root.overlay.add(it.root)
			it.railThumb.scaleX = rail.railThumb.scaleX
			it.railThumb.scaleY = rail.railThumb.scaleY
			it.railThumb.setPressedScale(true)
			if (motionEnabled) {
				val track = it.root.background as ShowcaseTrack
				stripes = ValueAnimator.ofFloat(0f, 1f).apply {
					duration = 620L
					interpolator = LinearInterpolator()
					repeatCount = ValueAnimator.INFINITE
					addUpdateListener { frame -> track.moveStripes(frame.animatedFraction) }
					start()
				}
			}
		}
		view.alpha = 0f
	}

	private fun position(value: Float) {
		fraction = value
		binding.layoutContent.translationX = -root.width * value
		panel.translationX = root.width * (1f - value)
		if (returnDrag) {
			returnButton.translationX = -returnTravel * (1f - value)
			return
		}
		overlay?.let { rail ->
			val thumb = rail.railThumb
			val travel = rail.root.width - thumb.width - 2 * (thumb.layoutParams as FrameLayout.LayoutParams).leftMargin
			thumb.translationX = travel * value
			(rail.root.background as ShowcaseTrack).progress = value
			rail.railLabel.alpha = (1f - value * 2f).coerceAtLeast(0f)
		}
	}

	private fun settle(show: Boolean) {
		stopAnimation()
		val end = if (show) 1f else 0f
		active.value = true
		visible = true
		panel.isInvisible = false
		binding.layoutContent.isInvisible = false
		if (!motionEnabled || fraction == end) {
			finish(show)
			return
		}
		overlay?.railThumb?.setPressedScale(false)
		val motion = ValueAnimator.ofFloat(fraction, end)
		animator = motion
		if ((source != null || returnDrag) && show == showing) {
			// Critical damping keeps the returning pages inside the viewport.
			val spring = FloatSpringSpec(dampingRatio = 1f, stiffness = 360f, visibilityThreshold = 0.001f)
			val nanos = spring.getDurationNanos(0f, 1f, 0f)
			motion.duration = nanos / 1_000_000L
			motion.setInterpolator { time ->
				spring.getValueFromNanos((nanos * time).toLong(), 0f, 1f, 0f).coerceIn(0f, 1f)
			}
		} else {
			motion.duration = (240 * abs(end - fraction)).toLong()
			motion.interpolator = DecelerateInterpolator()
		}
		motion.addUpdateListener { position(it.animatedValue as Float) }
		motion.doOnEnd { finish(show) }
		motion.start()
	}

	private fun stopAnimation() {
		stripes?.cancel()
		stripes = null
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
		returnDrag = false
		returnButton.translationX = 0f
		returnButton.isInvisible = !show
		if (!show) returnHint.isVisible = false
		position(if (show) 1f else 0f)
		panel.isInvisible = !show
		binding.layoutContent.isInvisible = show
		active.value = show
		visible = show
		val entering = show && !navigation.opened
		navigation.commit(show)
		back.isEnabled = resumed && show
		if (entering) {
			onEntered()
			if (!navigation.returnHintShown) showReturnHint()
		}
		if (resumed) onActiveChanged(showing)
	}

	private fun showReturnHint() {
		navigation.returnHintShown = true
		returnHint.setBackground(GradientDrawable().apply {
			shape = GradientDrawable.RECTANGLE
			cornerRadius = 24f * root.resources.displayMetrics.density
			setColor(palette?.surfaceContainerHigh ?: MaterialColors.getColor(root, materialR.attr.colorSurfaceContainerHigh))
		})
		returnHint.setTextColor(palette?.onSurface ?: MaterialColors.getColor(root, materialR.attr.colorOnSurface))
		returnHint.isVisible = true
		returnHint.removeCallbacks(hideReturnHint)
		returnHint.postDelayed(hideReturnHint, RETURN_HINT_DURATION_MS)
	}

	private val hideReturnHint = Runnable { returnHint.isVisible = false }

	// MainNavigationDelegate caps a hidden tab at STARTED. It must not own another tab's Back.
	override fun onPause(owner: LifecycleOwner) {
		resumed = false
		back.isEnabled = false
		if (showing) onActiveChanged(false)
		if (source != null || returnDrag || animator != null) {
			stopAnimation()
			finish(showing)
		}
	}

	override fun onResume(owner: LifecycleOwner) {
		resumed = true
		back.isEnabled = showing
		onActiveChanged(showing)
	}

	override fun onDestroy(owner: LifecycleOwner) {
		stopAnimation()
		returnHint.removeCallbacks(hideReturnHint)
		if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnPreDrawListener(guard)
	}

	private companion object {
		const val RETURN_HINT_DURATION_MS = 2_500L
	}
}

internal fun FragmentExploreBinding.styleShowcaseControls() {
	val palette = root.context.miyorareViewPaletteFromPreferences()
	val fill = palette?.primaryContainer ?: MaterialColors.getColor(root, materialR.attr.colorPrimaryContainer)
	val ink = palette?.onPrimaryContainer ?: MaterialColors.getColor(root, materialR.attr.colorOnPrimaryContainer)
	for (button in listOf(showcaseSettings, showcaseOverflow, showcaseReturn)) {
		button.setInsetTop(0)
		button.setInsetBottom(0)
		button.cornerRadius = button.layoutParams.height / 2
		button.backgroundTintList = ColorStateList.valueOf(fill)
		button.iconTint = ColorStateList.valueOf(ink)
		button.setTextColor(ink)
		button.rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 40))
	}
}
