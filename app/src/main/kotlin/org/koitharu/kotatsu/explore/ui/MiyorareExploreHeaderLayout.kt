package org.koitharu.kotatsu.explore.ui

import org.koitharu.kotatsu.core.prefs.SurfacePart
import org.koitharu.kotatsu.core.ui.surfaceMaterial
import org.koitharu.kotatsu.core.ui.StyledSurface
import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.tabs.TabLayout
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.MiyorareNeonGlassColors
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.explicitPrivateViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.neonGlass
import kotlin.math.roundToInt

/**
 * Preset-aware Semi/Clean presentation shell for Explore's compact browsing controls.
 *
 * Classic remains visually untouched. Source view mode is intentionally kept out of this header and
 * lives next to Sources, leaving Manga / Novel / Extensions and content filters as the
 * primary visible controls.
 */
class MiyorareExploreHeaderLayout @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
	defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {


	override fun onFinishInflate() {
		super.onFinishInflate()
		applyModernPresentationIfNeeded()
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		applyModernPresentationIfNeeded()
	}

	override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
		super.onWindowFocusChanged(hasWindowFocus)
		if (hasWindowFocus && isAttachedToWindow && isShown) {
			applyModernPresentationIfNeeded()
		}
	}

	private fun applyModernPresentationIfNeeded() {
		val privatePalette = context.explicitPrivateViewPaletteFromPreferences()
		val palette = privatePalette ?: context.miyorareViewPaletteFromPreferences() ?: return
		val density = resources.displayMetrics.density
		val radius = MiyorareVisualTokens.RADIUS_CONTROL_DP * density
		val strokeWidth = density.roundToInt().coerceAtLeast(1)

		// MainActivity already owns the blurred wallpaper. Explore must not paint a second opaque
		// header canvas over it; only the individual controls carry glass.
		setBackgroundColor(Color.TRANSPARENT)
		elevation = 0f
		val glass = palette.neonGlass()
		val material = surfaceMaterial(SurfacePart.SEARCH, palette)

		styleContentFilter(
			findViewById(R.id.toggle_content_filter),
			glass = glass,
			radius = radius.roundToInt(),
			strokeWidth = strokeWidth,
		)

		val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
		findViewById<LinearLayout>(R.id.kind_rail)?.apply {
			(layoutParams as? LinearLayout.LayoutParams)?.let { params ->
				val topMargin = if (isLandscape) 0 else (4f * density).roundToInt()
				if (params.topMargin != topMargin) {
					params.topMargin = topMargin
					layoutParams = params
				}
			}
		}
		val rail = findViewById<LinearLayout>(R.id.kind_rail)
		rail?.background = if (material != null && rail != null) StyledSurface(rail, material, radius) else GradientDrawable().apply {
			setColor(ColorUtils.blendARGB(glass.railSurface, glass.innerHighlight, 0.10f))
			cornerRadius = radius
			setStroke(strokeWidth, glass.borderStrong)
		}
		findViewById<TabLayout>(R.id.tabs_kind)?.apply {
			// Expand the two reading tabs horizontally in landscape; Extensions remains independently clickable.
			(parent as? FrameLayout)?.let { container ->
				(container.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
					val tabWeight = if (isLandscape) 3f else 2f
					if (params.weight != tabWeight) {
						params.weight = tabWeight
						container.layoutParams = params
					}
				}
			}
			setSelectedTabIndicatorColor(material?.ink ?: glass.selectedBorder)
			setTabTextColors(material?.ink ?: glass.contentMuted, material?.ink ?: glass.content)
			setTabRippleColor(ColorStateList.valueOf(glass.glow))
			background = ColorDrawable(Color.TRANSPARENT)
		}

		findViewById<MaterialButton>(R.id.button_manage)?.apply {
			// Extensions remains the third segment of the shared rail.
			backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
			setTextColor(material?.ink ?: glass.content)
			iconTint = ColorStateList.valueOf(material?.ink ?: glass.content)
			cornerRadius = 0
			this.strokeWidth = 0
		}
	}

	private fun styleContentFilter(
		group: MaterialButtonToggleGroup?,
		glass: MiyorareNeonGlassColors,
		radius: Int,
		strokeWidth: Int,
	) {
		if (group == null) return
		val states = arrayOf(
			intArrayOf(android.R.attr.state_checked, android.R.attr.state_enabled),
			intArrayOf(-android.R.attr.state_enabled),
			intArrayOf(),
		)
		val style = group.surfaceMaterial(SurfacePart.SEARCH)
		val backgrounds = ColorStateList(
			states,
			intArrayOf(
				style?.selection ?: glass.selectedSurface,
				ColorUtils.setAlphaComponent(glass.surfaceStrong, 118),
				style?.fill ?: ColorUtils.blendARGB(glass.surfaceStrong, glass.innerHighlight, 0.08f),
			),
		)
		val textColors = ColorStateList(
			states,
			intArrayOf(
				style?.selectedInk ?: glass.content,
				ColorUtils.setAlphaComponent(glass.contentMuted, 110),
				style?.ink ?: glass.contentMuted,
			),
		)
		val strokeColors = ColorStateList(
			states,
			intArrayOf(
				glass.selectedBorder,
				ColorUtils.setAlphaComponent(glass.borderStrong, 64),
				glass.borderStrong,
			),
		)
		for (index in 0 until group.childCount) {
			(group.getChildAt(index) as? MaterialButton)?.apply {
				backgroundTintList = backgrounds
				setTextColor(textColors)
				strokeColor = style?.let { ColorStateList.valueOf(it.edge) } ?: strokeColors
				this.strokeWidth = strokeWidth
				cornerRadius = radius
				elevation = 0f
			}
		}
	}
}
