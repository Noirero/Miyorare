package org.koitharu.kotatsu.search.ui.multi

import org.koitharu.kotatsu.core.prefs.SurfacePart
import org.koitharu.kotatsu.core.ui.surfaceMaterial
import org.koitharu.kotatsu.core.ui.StyledSurface
import android.content.res.ColorStateList
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import com.google.android.material.badge.BadgeDrawable
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import kotlin.math.roundToInt
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

/** Presentation-only chrome; does not own search state or cover geometry. */
internal class GlobalSearchChrome(private val view: View) {

	private val palette = view.context.miyorareViewPaletteFromPreferences()
	private val density = view.resources.displayMetrics.density
	private fun color(attr: Int) = MaterialColors.getColor(view, attr)

	val primary = palette?.primary ?: color(appcompatR.attr.colorPrimary)
	val onSurface = palette?.onSurface ?: color(materialR.attr.colorOnSurface)
	val muted = palette?.onSurfaceVariant ?: color(materialR.attr.colorOnSurfaceVariant)
	private val surface = palette?.surface ?: color(materialR.attr.colorSurface)
	private val card = palette?.surfaceContainer ?: color(materialR.attr.colorSurfaceContainer)
	private val outline = palette?.outlineVariant ?: color(materialR.attr.colorOutlineVariant)
	private val selected = palette?.primaryContainer ?: color(materialR.attr.colorPrimaryContainer)
	private val onSelected = palette?.onPrimaryContainer ?: color(materialR.attr.colorOnPrimaryContainer)
	private val error = color(appcompatR.attr.colorError)
	private val stroke = dp(1f)
	private fun dp(value: Float) = (value * density).roundToInt().coerceAtLeast(1)

	private fun shape(fill: Int, border: Int?, radius: Float): GradientDrawable =
		GradientDrawable().apply {
			setColor(fill)
			cornerRadius = radius * density
			if (border != null) setStroke(stroke, border)
		}

	fun headerBackground() = shape(
		ColorUtils.blendARGB(card, primary, 0.04f), outline, MiyorareVisualTokens.RADIUS_CARD_DP,
	)

	fun iconBackground() = shape(
		ColorUtils.blendARGB(card, primary, 0.12f), null, MiyorareVisualTokens.RADIUS_SMALL_DP,
	)

	fun toolbarBackground() = view.surfaceMaterial(SurfacePart.SEARCH, palette, solid = true)
		?.let { StyledSurface(view, it, 0f) } ?: GradientDrawable(
		GradientDrawable.Orientation.TL_BR,
		intArrayOf(surface, ColorUtils.blendARGB(surface, primary, 0.08f)),
	)

	fun languageBackground() = shape(surface, outline, MiyorareVisualTokens.RADIUS_SMALL_DP)

	fun countBackground(active: Boolean) = shape(
		if (active) ColorUtils.blendARGB(card, primary, 0.09f) else surface,
		if (active) ColorUtils.blendARGB(outline, primary, 0.45f) else outline,
		MiyorareVisualTokens.RADIUS_SMALL_DP,
	)

	fun statusColor(status: SearchSourceStatus) = when (status) {
		SearchSourceStatus.LOADING -> muted
		SearchSourceStatus.ERROR -> error
		SearchSourceStatus.COMPLETE -> onSelected
	}

	fun statusBackground(status: SearchSourceStatus) = shape(
		if (status == SearchSourceStatus.COMPLETE) selected else surface,
		if (status == SearchSourceStatus.ERROR) error else null,
		MiyorareVisualTokens.RADIUS_SMALL_DP,
	)

	fun styleSegments(group: MaterialButtonToggleGroup) {
		if (palette == null) return
		// Keep the XML outline geometry, selection, icons and equal-width layout.
		(group.background.mutate() as? GradientDrawable)?.apply {
			setColor(card)
			setStroke(stroke, outline)
		}
		val states = arrayOf(
			intArrayOf(-android.R.attr.state_enabled),
			intArrayOf(android.R.attr.state_checked),
			intArrayOf(),
		)
		val style = group.surfaceMaterial(SurfacePart.SEARCH, palette, solid = true)
		val fills = ColorStateList(states, intArrayOf(card, style?.selection ?: selected, style?.solid ?: card))
		val content = ColorStateList(states, intArrayOf(ColorUtils.setAlphaComponent(onSurface, 97), style?.selectedInk ?: onSelected, style?.ink ?: muted))
		val ripple = ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 36))
		for (button in group.children.filterIsInstance<MaterialButton>()) {
			button.backgroundTintList = fills
			button.setTextColor(content)
			button.iconTint = content
			button.rippleColor = ripple
		}
	}

	fun styleFilter(icon: Drawable?, badge: BadgeDrawable?, enabled: Boolean) {
		val color = if (badge == null) muted else primary
		if (palette == null) {
			icon?.mutate()?.setTint(color)
			return
		}
		badge?.backgroundColor = primary
		// PopupMenuIconDrawable forwards color filters to its vector, but not setTint.
		val tint = if (enabled) color else ColorUtils.setAlphaComponent(onSurface, 97)
		icon?.mutate()?.apply {
			colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
			invalidateSelf()
		}
	}

	fun styleMore(button: MaterialButton) {
		button.cornerRadius = dp(MiyorareVisualTokens.RADIUS_CONTROL_DP)
		button.strokeWidth = stroke
		button.strokeColor = ColorStateList.valueOf(ColorUtils.blendARGB(outline, primary, 0.55f))
		button.backgroundTintList = ColorStateList.valueOf(ColorUtils.blendARGB(card, primary, 0.08f))
		button.setTextColor(primary)
		button.iconTint = ColorStateList.valueOf(primary)
	}

	fun styleChip(chip: Chip, emphasized: Boolean = false) {
		val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
		chip.chipBackgroundColor = ColorStateList(states, intArrayOf(selected, card))
		chip.chipStrokeWidth = stroke.toFloat()
		chip.chipStrokeColor = ColorStateList(states, intArrayOf(primary, if (emphasized) primary else outline))
		chip.setTextColor(ColorStateList(states, intArrayOf(onSelected, onSurface)))
		chip.chipIconTint = ColorStateList(states, intArrayOf(onSelected, primary))
		chip.shapeAppearanceModel = chip.shapeAppearanceModel.toBuilder()
			.setAllCornerSizes(MiyorareVisualTokens.RADIUS_CONTROL_DP * density)
			.build()
	}
}
