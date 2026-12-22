package org.koitharu.kotatsu.core.ui

import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton

/** Primary is suitable for icons. Small text on a sheet can need more contrast. */
internal fun MiyorareViewPalette.actionText(): Int = readableActionText(primary, onSurface, surface)

internal fun readableActionText(primary: Int, onSurface: Int, surface: Int): Int {
	val background = ColorUtils.setAlphaComponent(surface, 255)
	for (step in 0..10) {
		val color = ColorUtils.blendARGB(primary, onSurface, step / 10f)
		if (ColorUtils.calculateContrast(color, background) >= 4.5) return color
	}
	return onSurface
}

internal fun MiyorareViewPalette.controlTint(
	normal: Int,
	checked: Int = normal,
	disabledAlpha: Int = 97,
) = choiceTints(checked, normal, onSurface, disabledAlpha)

internal fun MiyorareViewPalette.controlRipple(color: Int = primary) =
	ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 36))

internal fun ImageView.applyAccentIcon(palette: MiyorareViewPalette) {
	imageTintList = palette.controlTint(palette.primary)
	(background?.mutate() as? RippleDrawable)?.setColor(palette.controlRipple())
}

internal fun MaterialButton.applyActionColors(palette: MiyorareViewPalette, filled: Boolean = false) {
	val foreground = palette.controlTint(if (filled) palette.onPrimary else palette.actionText())
	setTextColor(foreground)
	iconTint = foreground
	rippleColor = palette.controlRipple(if (filled) palette.onPrimary else palette.primary)
	if (filled) backgroundTintList = palette.controlTint(palette.primary, disabledAlpha = 31)
}
