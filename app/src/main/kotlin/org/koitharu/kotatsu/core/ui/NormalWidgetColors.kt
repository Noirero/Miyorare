package org.koitharu.kotatsu.core.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.loadingindicator.LoadingIndicator
import com.google.android.material.progressindicator.BaseProgressIndicator
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

private const val ANDROID = "http://schemas.android.com/apk/res/android"
private const val APP = "http://schemas.android.com/apk/res-auto"

// A compiled reference to a theme attribute retains its ID, unlike a literal or @color selector.
private fun AttributeSet.isPrimary(namespace: String, name: String) =
	getAttributeValue(namespace, name) == "?${appcompatR.attr.colorPrimary}"

/** AppCompat delegates fully qualified XML tags and platform scroll containers to this hook. */
internal fun Context.inflateNormalWidget(name: String, attrs: AttributeSet): View? {
	val view = when (name) {
		MaterialButton::class.java.name -> MaterialButton(this, attrs)
		ExtendedFloatingActionButton::class.java.name -> ExtendedFloatingActionButton(this, attrs)
		FloatingActionButton::class.java.name -> FloatingActionButton(this, attrs)
		TextInputLayout::class.java.name -> TextInputLayout(this, attrs)
		TextInputEditText::class.java.name -> TextInputEditText(this, attrs)
		LoadingIndicator::class.java.name -> LoadingIndicator(this, attrs)
		LinearProgressIndicator::class.java.name -> LinearProgressIndicator(this, attrs)
		CircularProgressIndicator::class.java.name -> CircularProgressIndicator(this, attrs)
		"ProgressBar" -> ProgressBar(this, attrs)
		"ScrollView" -> ScrollView(this, attrs)
		"HorizontalScrollView" -> HorizontalScrollView(this, attrs)
		NestedScrollView::class.java.name -> NestedScrollView(this, attrs)
		RecyclerView::class.java.name -> RecyclerView(this, attrs)
		"LinearLayout" -> if (attrs.hasRipple()) LinearLayout(this, attrs) else return null
		"FrameLayout" -> if (attrs.hasRipple()) FrameLayout(this, attrs) else return null
		else -> return null
	}
	val palette = normalChoicePalette() ?: return view
	when (view) {
		is ExtendedFloatingActionButton -> view.applyNormalTonalColors(palette)
		is FloatingActionButton -> if (attrs.getAttributeValue(APP, "backgroundTint") == null) {
			view.backgroundTintList = palette.controlTint(palette.primaryContainer, disabledAlpha = 31)
			view.imageTintList = palette.controlTint(palette.onPrimaryContainer)
			view.setRippleColor(palette.controlRipple(palette.onPrimaryContainer))
		}
		is MaterialButton -> view.applyNormalButtonColors(attrs, palette)
		is TextInputLayout -> view.applyNormalFieldColors()
		is EditText -> view.applyNormalInputColors()
		is LoadingIndicator -> if (attrs.useDefaultIndicator()) {
			view.setIndicatorColor(palette.primary)
		}
		is BaseProgressIndicator<*> -> if (attrs.useDefaultIndicator()) {
			view.setIndicatorColor(palette.primary)
			if (attrs.getAttributeValue(APP, "trackColor") == null) view.trackColor = palette.outlineVariant
		}
		is ProgressBar -> if (attrs.getAttributeValue(ANDROID, "indeterminateTint") == null &&
			attrs.getAttributeValue(ANDROID, "progressTint") == null
		) {
			view.applyNormalProgressColors()
		}
		else -> {
			view.applyNormalRipple(palette)
			view.applyNormalScrollbar(palette)
		}
	}
	return view
}

private fun AttributeSet.useDefaultIndicator() =
	getAttributeValue(APP, "indicatorColor") == null || isPrimary(APP, "indicatorColor")

private fun AttributeSet.hasRipple(): Boolean =
	getAttributeValue(ANDROID, "background") == "?${appcompatR.attr.selectableItemBackground}" ||
		getAttributeValue(ANDROID, "foreground") == "?${appcompatR.attr.selectableItemBackground}"

internal fun View.applyNormalRipple(palette: MiyorareViewPalette) {
	fun tint(drawable: Drawable?) {
		if (drawable is RippleDrawable) {
			drawable.mutate()
			drawable.setColor(palette.controlRipple())
		}
	}
	tint(background)
	tint(foreground)
}

internal fun View.applyNormalScrollbar(palette: MiyorareViewPalette) {
	if (Build.VERSION.SDK_INT >= 29) {
		if (isVerticalScrollBarEnabled) verticalScrollbarThumbDrawable?.mutate()?.setTint(palette.primary)
		if (isHorizontalScrollBarEnabled) horizontalScrollbarThumbDrawable?.mutate()?.setTint(palette.primary)
	}
}

private fun MaterialButton.applyNormalTonalColors(palette: MiyorareViewPalette) {
	backgroundTintList = palette.controlTint(palette.primaryContainer, disabledAlpha = 31)
	val content = palette.controlTint(palette.onPrimaryContainer)
	setTextColor(content)
	iconTint = content
	rippleColor = palette.controlRipple(palette.onPrimaryContainer)
}

internal fun MaterialButton.applyNormalButtonColors(attrs: AttributeSet, palette: MiyorareViewPalette) {
	if (id == materialR.id.snackbar_action) {
		// The standard snackbar action lives on an inverse surface, unlike dialog actions.
		val inverse = readableActionText(
			context.getThemeColor(materialR.attr.colorPrimaryInverse),
			MaterialColors.getColor(this, materialR.attr.colorOnSurfaceInverse),
			MaterialColors.getColor(this, materialR.attr.colorSurfaceInverse),
		)
		setTextColor(palette.controlTint(inverse))
		rippleColor = palette.controlRipple(inverse)
		return
	}
	// The source order opener swaps its label and icon after inflation. Tint both once.
	if (attrs.styleAttribute == R.style.Widget_Kotatsu_Button_More ||
		attrs.styleAttribute == R.style.Widget_Kotatsu_Button_More_Small
	) {
		applyActionColors(palette)
		return
	}
	// Keep explicit selectors (including segment controls), branded icons and custom fills.
	if (attrs.getAttributeValue(APP, "backgroundTint") != null && !attrs.isPrimary(APP, "backgroundTint")) return
	if (attrs.getAttributeValue(APP, "iconTint") != null && !attrs.isPrimary(APP, "iconTint") &&
		!attrs.isPrimary(APP, "backgroundTint")
	) return
	when (attrs.styleAttribute) {
		materialR.attr.materialButtonTonalStyle, materialR.attr.materialIconButtonFilledTonalStyle,
		materialR.style.Widget_Material3Expressive_Button_IconButton_Tonal -> applyNormalTonalColors(palette)
		materialR.attr.materialButtonOutlinedStyle, materialR.attr.materialIconButtonOutlinedStyle,
		materialR.style.Widget_Material3_Button_OutlinedButton -> {
			// A toggle group makes its children checkable only after inflation.
			backgroundTintList = palette.controlTint(Color.TRANSPARENT, palette.primaryContainer, disabledAlpha = 0)
			val content = palette.controlTint(palette.actionText(), palette.onPrimaryContainer)
			setTextColor(content)
			iconTint = content
			strokeColor = palette.controlTint(palette.outline, palette.primary, disabledAlpha = 31)
			rippleColor = palette.controlRipple()
		}
		materialR.attr.materialIconButtonStyle, appcompatR.attr.borderlessButtonStyle,
		appcompatR.attr.buttonBarButtonStyle, appcompatR.attr.buttonBarPositiveButtonStyle,
		appcompatR.attr.buttonBarNegativeButtonStyle, appcompatR.attr.buttonBarNeutralButtonStyle ->
			applyActionColors(palette)
		0, materialR.attr.materialButtonStyle, materialR.style.Widget_Material3Expressive_Button,
		materialR.style.Widget_Material3Expressive_Button_IconButton_Filled ->
			applyActionColors(palette, filled = Color.alpha(backgroundTintList?.defaultColor ?: 0) != 0)
	}
}

internal fun TextView.applyNormalTextColors(attrs: AttributeSet) {
	val palette = context.normalChoicePalette() ?: return
	val action = palette.actionText()
	if (attrs.isPrimary(ANDROID, "textColor")) setTextColor(palette.controlTint(action))
	if (attrs.getAttributeValue(ANDROID, "textColorLink") == null) setLinkTextColor(action)
	highlightColor = ColorUtils.setAlphaComponent(palette.primary, 56)
	applyNormalRipple(palette)
}

internal fun TextInputLayout.applyNormalFieldColors() {
	val palette = context.normalChoicePalette() ?: return
	boxStrokeColor = palette.primary
	hintTextColor = ColorStateList.valueOf(palette.actionText())
	if (Build.VERSION.SDK_INT >= 28) cursorColor = ColorStateList.valueOf(palette.primary)
}

internal fun EditText.applyNormalInputColors() {
	val palette = context.normalChoicePalette() ?: return
	highlightColor = ColorUtils.setAlphaComponent(palette.primary, 56)
	if (background != null) {
		backgroundTintList = ColorStateList(
			arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_focused), intArrayOf()),
			intArrayOf(ColorUtils.setAlphaComponent(palette.onSurface, 97), palette.primary, palette.outline),
		)
	}
	if (Build.VERSION.SDK_INT >= 29) {
		textCursorDrawable = textCursorDrawable?.mutate()?.apply { setTint(palette.primary) }
	}
}

internal fun ProgressBar.applyNormalProgressColors() {
	val palette = context.normalChoicePalette() ?: return
	indeterminateTintList = palette.controlTint(palette.primary)
	progressTintList = indeterminateTintList
	progressBackgroundTintList = palette.controlTint(palette.outlineVariant, disabledAlpha = 31)
}
