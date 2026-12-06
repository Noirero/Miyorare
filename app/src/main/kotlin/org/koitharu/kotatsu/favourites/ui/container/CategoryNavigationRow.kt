package org.koitharu.kotatsu.favourites.ui.container

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.preference.PreferenceManager
import com.google.android.material.tabs.TabLayout
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import kotlin.math.roundToInt

/** Sizing and presentation only: the header remains the single visual owner of the navigation rail. */
class CategoryNavigationRow @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

	private lateinit var chip: TextView
	private lateinit var toggle: ImageButton
	private lateinit var tabs: TabLayout
	private lateinit var stackIcon: Drawable
	private lateinit var dropdownIcon: Drawable
	private var compactModernSet = false
	private var compactNormalSet = false
	private var title = ""
	private var collapsed = false
	private var expandedPaddingStart = 0
	private var expandedPaddingEnd = 0
	private var animator: ValueAnimator? = null
	private var animatedWidth: Int? = null
	private var visibleSelection: Pair<Int, Int>? = null

	override fun onFinishInflate() {
		super.onFinishInflate()
		chip = findViewById(R.id.button_category_set)
		toggle = findViewById(R.id.button_category_set_collapse)
		tabs = findViewById(R.id.tabs)
		compactModernSet = PreferenceManager.getDefaultSharedPreferences(context)
			.getString(MiyorareAppearance.KEY_DESIGN_STYLE, null) == MiyorareDesignStyle.MODERN.name
		if (compactModernSet) {
			val padding = (4 * resources.displayMetrics.density).roundToInt()
			chip.setPaddingRelative(padding, chip.paddingTop, padding, chip.paddingBottom)
		}
		expandedPaddingStart = chip.paddingStart
		expandedPaddingEnd = chip.paddingEnd
		val size = (18 * resources.displayMetrics.density).toInt()
		fun icon(id: Int) = requireNotNull(context.getDrawable(id)).mutate().apply { setBounds(0, 0, size, size) }
		stackIcon = icon(R.drawable.ic_stacks)
		dropdownIcon = icon(R.drawable.ic_expand_more)
		chip.setCompoundDrawablesRelative(stackIcon, null, dropdownIcon, null)
		ViewCompat.setAccessibilityDelegate(chip, object : AccessibilityDelegateCompat() {
			override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
				super.onInitializeAccessibilityNodeInfo(host, info)
				info.className = android.widget.Button::class.java.name
			}
		})
		toggle.rotation = 90f
	}

	/** Compact Normal controls keep distinct click targets and the existing 48dp row height. */
	fun applyCompactNormalSetGeometry() {
		if (!compactModernSet || compactNormalSet) return
		compactNormalSet = true
		fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
		chip.minWidth = dp(40)
		chip.minimumWidth = dp(40)
		chip.compoundDrawablePadding = dp(3)
		chip.textSize = 14f
		dropdownIcon.setBounds(0, 0, dp(14), dp(14))
		chip.setCompoundDrawablesRelative(stackIcon, null, if (collapsed) null else dropdownIcon, null)
		toggle.layoutParams = toggle.layoutParams.apply { width = dp(36) }
		toggle.setPaddingRelative(dp(8), toggle.paddingTop, dp(8), toggle.paddingBottom)
		requestLayout()
	}

	fun setActiveSetTitle(value: String) {
		title = value
		chip.text = if (collapsed) "" else value
		chip.contentDescription = context.getString(R.string.category_set_accessibility, value)
	}

	fun setMenuSetCollapsed(value: Boolean, animate: Boolean = false) {
		if (toggle.visibility != View.VISIBLE || collapsed == value) return
		val start = chip.width
		stopAnimation()
		visibleSelection = if (animate && tabs.isShown) {
			val selected = tabs.selectedTabPosition
			tabs.getTabAt(selected)?.view?.takeIf { it.getLocalVisibleRect(Rect()) }?.let { selected to tabs.scrollX }
		} else null
		collapsed = value
		chip.text = if (value) "" else title
		chip.setCompoundDrawablesRelative(stackIcon, null, if (value) null else dropdownIcon, null)
		val iconPadding = ((chip.minWidth - stackIcon.bounds.width()) / 2).coerceAtLeast(0)
		chip.setPaddingRelative(
			if (value) iconPadding else expandedPaddingStart, chip.paddingTop,
			if (value) iconPadding else expandedPaddingEnd, chip.paddingBottom,
		)
		toggle.rotation = if (value) -90f else 90f
		toggle.contentDescription = context.getString(if (value) R.string.menu_set_expand else R.string.menu_set_collapse)
		if (!animate || start <= 0 || !isShown || width <= 0) {
			requestLayout()
			return
		}
		val limit = expandedLimit(width - paddingLeft - paddingRight)
		chip.maxWidth = limit
		val target = if (value) chip.minWidth else {
			chip.measure(MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
			chip.measuredWidth
		}
		if (start == target) {
			requestLayout()
			return
		}
		animatedWidth = start
		animator = ValueAnimator.ofInt(start, target).apply {
			duration = 160L
			addUpdateListener {
				animatedWidth = it.animatedValue as Int
				requestLayout()
			}
			addListener(object : AnimatorListenerAdapter() {
				override fun onAnimationEnd(animation: Animator) {
					if (animator !== animation) return
					animator = null
					animatedWidth = null
					requestLayout()
				}
			})
		}
		animator?.start()
	}

	private fun stopAnimation() {
		animator?.removeAllListeners()
		animator?.removeAllUpdateListeners()
		animator?.cancel()
		animator = null
		animatedWidth = null
		visibleSelection = null
	}

	private fun expandedLimit(available: Int): Int {
		val fraction = when {
			compactNormalSet -> 0.27f
			compactModernSet -> 0.29f
			else -> 0.38f
		}
		val oldLimit = (available * fraction).toInt()
		if (toggle.visibility != View.VISIBLE) return oldLimit
		// Bound the combined controls so long Set names cannot consume the category viewport.
		return minOf(oldLimit, (available * (if (compactNormalSet) 0.40f else 0.55f)).roundToInt() - toggle.layoutParams.width)
			.coerceAtLeast(chip.minWidth)
	}

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
		val limit = expandedLimit(available)
		if (chip.maxWidth != limit) chip.maxWidth = limit
		if (toggle.visibility == View.VISIBLE) {
			if (toggle.imageTintList != chip.textColors) toggle.imageTintList = chip.textColors
			chip.layoutParams.width = animatedWidth?.coerceIn(chip.minWidth, limit)
				?: if (collapsed) chip.minWidth else LayoutParams.WRAP_CONTENT
		}
		super.onMeasure(widthMeasureSpec, heightMeasureSpec)
	}

	override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
		super.onLayout(changed, l, t, r, b)
		if (animator != null) return
		val (position, previousScroll) = visibleSelection ?: return
		visibleSelection = null
		// Do not jump to the selected tab if the user had scrolled elsewhere or moved during the animation.
		if (!tabs.isShown || tabs.selectedTabPosition != position || tabs.scrollX != previousScroll) return
		val tab = tabs.getTabAt(position)?.view ?: return
		val left = tab.left + ((tab.parent as? View)?.left ?: 0)
		val right = left + tab.width
		val viewportLeft = tabs.scrollX + tabs.paddingLeft
		val viewportRight = tabs.scrollX + tabs.width - tabs.paddingRight
		if (viewportRight <= viewportLeft) return
		val shift = when {
			left < viewportLeft -> left - viewportLeft
			right > viewportRight && tab.width <= viewportRight - viewportLeft -> right - viewportRight
			left >= viewportRight -> left - viewportLeft
			else -> 0
		}
		if (shift != 0) tabs.scrollTo(tabs.scrollX + shift, tabs.scrollY)
	}

	override fun onDetachedFromWindow() {
		val hadAnimation = animator != null
		stopAnimation()
		if (hadAnimation) requestLayout()
		super.onDetachedFromWindow()
	}
}
