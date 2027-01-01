package org.koitharu.kotatsu.reader.ui.epub.translation

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.controlRipple
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import com.google.android.material.R as materialR

/** Device-local UI choices only. Reading positions, requests and results never enter this store. */
internal class TranslationButtonPreferences(context: Context, space: FavouriteSpace) {
	private val prefs = context.getSharedPreferences("translation_button_${space.dbValue}", Context.MODE_PRIVATE)

	var direct: Boolean
		get() = prefs.getBoolean("direct", true)
		set(value) = prefs.edit().putBoolean("direct", value).apply()

	val x get() = prefs.getFloat("x", 0f)
	val y get() = prefs.getFloat("y", 1f)

	fun save(x: Float, y: Float) {
		prefs.edit().putFloat("x", x).putFloat("y", y).apply()
	}
}

internal enum class TranslationButtonState(val icon: Int, val label: Int) {
	IDLE(R.drawable.ic_translate_noirero, 0),
	WORKING(R.drawable.ic_sync, R.string.translation_button_working),
	DONE(R.drawable.ic_check, R.string.translation_button_done),
	FAILED(R.drawable.ic_error_small, R.string.translation_button_failed),
}

@SuppressLint("ClickableViewAccessibility")
internal class NovelTranslationButton(
	private val button: MaterialButton,
	space: FavouriteSpace,
	private val topBar: View?,
	private val bottomBar: View?,
	openSettings: () -> Unit,
	translate: () -> Unit,
) : GestureDetector.SimpleOnGestureListener() {
	private val root = button.parent as View
	private val prefs = TranslationButtonPreferences(button.context.applicationContext, space)
	private val bounds = RectF()
	private var grabX = 0f
	private var grabY = 0f
	private var dragging = false
	private var state = TranslationButtonState.IDLE
	private val reset = Runnable { render(TranslationButtonState.IDLE) }
	private val detector = GestureDetector(button.context, this).apply { setOnDoubleTapListener(null) }
	var insets = Insets.NONE
		set(value) {
			field = value
			layout()
		}

	init {
		val context = button.context
		val palette = context.miyorareViewPaletteFromPreferences(space == FavouriteSpace.PRIVATE)
		val fill = palette?.button ?: context.getThemeColor(androidx.appcompat.R.attr.colorPrimary)
		val ink = palette?.onButton ?: context.getThemeColor(materialR.attr.colorOnPrimary)
		button.backgroundTintList = ColorStateList.valueOf(fill)
		button.iconTint = ColorStateList.valueOf(ink)
		button.strokeWidth = 0
		// Keep a dropped button reachable even when the zoom controls appear underneath.
		button.translationZ = 8 * button.resources.displayMetrics.density
		if (palette != null) button.rippleColor = palette.controlRipple(ink)
		button.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
		button.setOnClickListener {
			if (!prefs.direct) openSettings()
			else if (state != TranslationButtonState.WORKING) translate()
		}
		button.setOnLongClickListener { openSettings(); true }
		button.setOnTouchListener { _, event ->
			// Local coordinates change under the finger as the button moves.
			val raw = MotionEvent.obtain(event)
			raw.setLocation(event.rawX, event.rawY)
			detector.onTouchEvent(raw)
			raw.recycle()
			when (event.actionMasked) {
				MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
					button.isPressed = false
					if (dragging && event.actionMasked == MotionEvent.ACTION_UP) {
						prefs.save(
							if (bounds.width() > 0) (button.x - bounds.left) / bounds.width() else prefs.x,
							if (bounds.height() > 0) (button.y - bounds.top) / bounds.height() else prefs.y,
						)
					}
					dragging = false
					layout()
				}
			}
			true
		}
		root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layout() }
		button.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layout() }
		render(TranslationButtonState.IDLE)
	}

	fun layout() {
		if (!button.isVisible || button.width == 0 || root.width == 0) return
		val margin = 8 * button.resources.displayMetrics.density
		val right = (root.width - button.width).coerceAtLeast(0).toFloat()
		val bottom = (root.height - button.height).coerceAtLeast(0).toFloat()
		val topEdge = topBar?.takeIf { it.isVisible }?.bottom ?: 0
		val bottomEdge = bottomBar?.takeIf { it.isVisible && it.height > 0 }?.top ?: root.height
		bounds.left = (insets.left + margin).coerceAtMost(right)
		bounds.top = (maxOf(insets.top, topEdge) + margin).coerceAtMost(bottom)
		bounds.right = (right - insets.right - margin).coerceAtLeast(bounds.left)
		bounds.bottom = (minOf(root.height - insets.bottom, bottomEdge) - button.height - margin).coerceAtLeast(bounds.top)
		button.x = if (dragging) button.x.coerceIn(bounds.left, bounds.right) else bounds.left + prefs.x * bounds.width()
		button.y = if (dragging) button.y.coerceIn(bounds.top, bounds.bottom) else bounds.top + prefs.y * bounds.height()
	}

	override fun onDown(e: MotionEvent): Boolean {
		grabX = e.x - button.x
		grabY = e.y - button.y
		button.isPressed = true
		return true
	}

	override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
		dragging = true
		button.isPressed = false
		button.x = (e2.x - grabX).coerceIn(bounds.left, bounds.right)
		button.y = (e2.y - grabY).coerceIn(bounds.top, bounds.bottom)
		return true
	}

	override fun onSingleTapUp(e: MotionEvent) = button.performClick()

	override fun onLongPress(e: MotionEvent) {
		button.isPressed = false
		if (button.isShown && button.isAttachedToWindow) button.performLongClick()
	}

	fun updateLabel() {
		button.contentDescription = button.context.getString(
			if (prefs.direct) R.string.translation_button_direct_action else R.string.translation_button_panel_action,
		)
	}

	fun render(next: TranslationButtonState) {
		button.removeCallbacks(reset)
		state = next
		updateLabel()
		button.setIconResource(next.icon)
		ViewCompat.setStateDescription(button, next.label.takeIf { it != 0 }?.let { button.context.getString(it) })
		if (next == TranslationButtonState.DONE || next == TranslationButtonState.FAILED) {
			button.postDelayed(reset, 2500L)
		}
	}
}
