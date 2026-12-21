package org.koitharu.kotatsu.core.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.widget.CompoundButton
import androidx.annotation.Keep
import androidx.appcompat.widget.AppCompatCheckBox
import androidx.appcompat.widget.AppCompatCheckedTextView
import androidx.appcompat.widget.AppCompatRadioButton
import androidx.core.graphics.ColorUtils
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.theme.MaterialComponentsViewInflater
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.findActivity

/**
 * AppCompat inflates the indicators lazily, including when a menu row is recycled.
 * Keep Material's widget factory and limit tinting to the two menu layouts and
 * the checked rows used by Material alert dialogs.
 */
@Keep
internal class NormalChoiceViewInflater : MaterialComponentsViewInflater() {

	override fun createRadioButton(context: Context, attrs: AttributeSet): AppCompatRadioButton =
		super.createRadioButton(context, attrs).apply {
			if (id == R.id.radio) applyNormalChoiceColors()
		}

	override fun createCheckBox(context: Context, attrs: AttributeSet): AppCompatCheckBox =
		super.createCheckBox(context, attrs).apply {
			if (id == R.id.checkbox) applyNormalChoiceColors()
		}

	override fun createCheckedTextView(context: Context, attrs: AttributeSet): AppCompatCheckedTextView =
		super.createCheckedTextView(context, attrs).apply {
			if (id != android.R.id.text1) return@apply
			val palette = context.normalChoicePalette() ?: return@apply
			// Material uses drawableStartCompat, AppCompat's fallback uses a check mark.
			if (checkMarkDrawable != null) {
				checkMarkTintList = palette.choiceIndicator()
			} else if (compoundDrawablesRelative[0] != null) {
				compoundDrawableTintList = palette.choiceIndicator()
			}
		}
}

internal fun Context.normalChoicePalette(): MiyorareViewPalette? =
	(findActivity() as? BaseActivity<*>)?.normalChoicePalette()

internal fun CompoundButton.applyNormalChoiceColors() {
	val palette = context.normalChoicePalette() ?: return
	if (this is MaterialSwitch) {
		trackTintList = choiceTints(palette.primary, palette.surfaceContainerHigh, palette.onSurface, 31)
		thumbTintList = choiceTints(palette.onPrimary, palette.onSurfaceVariant, palette.onSurface)
	} else {
		buttonTintList = palette.choiceIndicator()
		if (this is MaterialCheckBox) {
			buttonIconTintList = choiceTints(palette.onPrimary, palette.onPrimary, palette.surface)
		}
	}
	(background?.mutate() as? RippleDrawable)?.setColor(
		ColorStateList.valueOf(ColorUtils.setAlphaComponent(palette.primary, 36)),
	)
}

private fun MiyorareViewPalette.choiceIndicator() = choiceTints(primary, onSurfaceVariant, onSurface)

internal fun choiceTints(checked: Int, unchecked: Int, disabled: Int, disabledAlpha: Int = 97) =
	ColorStateList(
		arrayOf(
			intArrayOf(-android.R.attr.state_enabled),
			intArrayOf(android.R.attr.state_checked),
			intArrayOf(),
		),
		intArrayOf(ColorUtils.setAlphaComponent(disabled, disabledAlpha), checked, unchecked),
	)
