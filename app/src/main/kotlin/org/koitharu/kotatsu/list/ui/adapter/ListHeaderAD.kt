package org.koitharu.kotatsu.list.ui.adapter

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.google.android.material.color.MaterialColors
import com.google.android.material.badge.BadgeDrawable
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.applyActionColors
import org.koitharu.kotatsu.core.ui.controlTint
import org.koitharu.kotatsu.core.ui.normalChoicePalette
import org.koitharu.kotatsu.databinding.ItemHeaderBinding
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import androidx.appcompat.R as appcompatR

fun listHeaderAD(
	listener: ListHeaderClickListener?,
	localCinematic: Boolean = false,
	rowClickable: Boolean = false,
) = adapterDelegateViewBinding<ListHeader, ListModel, ItemHeaderBinding>(
	{ inflater, parent -> ItemHeaderBinding.inflate(inflater, parent, false) },
) {
	var badge: BadgeDrawable? = null
	val normalPalette = if (localCinematic) null else context.normalChoicePalette()
	val defaultIconTint = binding.buttonMore.iconTint
	val defaultRipple = binding.buttonMore.rippleColor
	val defaultButtonMinHeight = binding.buttonMore.minHeight
	val defaultHeaderBackground = itemView.background
	val defaultTitleColors = binding.textViewTitle.textColors
	val defaultHeaderEllipsize = binding.textViewTitle.ellipsize
	val defaultButtonMinimumHeight = binding.buttonMore.minimumHeight
	val defaultRootPaddingBottom = binding.root.paddingBottom
	val defaultButtonMarginEnd = (binding.buttonMore.layoutParams as? ViewGroup.MarginLayoutParams)?.marginEnd ?: 0

	if (listener != null) {
		binding.buttonMore.setOnClickListener { listener.onListHeaderClick(item, it) }
		if (rowClickable) binding.root.setOnClickListener {
			if (item.payload != null) listener.onListHeaderClick(item, it)
		}
	}

	bind {
		val currentItem = item
		binding.root.isClickable = rowClickable && currentItem.payload != null
		binding.root.isFocusable = binding.root.isClickable
		val notice = currentItem.buttonStyle == ListHeader.ButtonStyle.NOTICE
		itemView.background = if (notice) androidx.core.content.ContextCompat.getDrawable(context, R.drawable.bg_smart_local_notice) else defaultHeaderBackground
		binding.textViewTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(if (notice) R.drawable.ic_sparkles else 0, 0, 0, 0)
		binding.textViewTitle.compoundDrawablePadding = context.resources.getDimensionPixelSize(R.dimen.margin_small)
		val isChapterToggle = currentItem.buttonTextRes == R.string.smart_local_expand_chapter ||
			currentItem.buttonTextRes == R.string.smart_local_collapse_chapter
		binding.textViewTitle.setSingleLine(!isChapterToggle && !notice)
		binding.textViewTitle.maxLines = if (isChapterToggle || notice) 2 else 1
		binding.textViewTitle.ellipsize = if (isChapterToggle || notice) android.text.TextUtils.TruncateAt.END else defaultHeaderEllipsize
		androidx.core.view.ViewCompat.setAccessibilityHeading(binding.textViewTitle, rowClickable || isChapterToggle)
		itemView.isSelected = isChapterToggle && currentItem.badge != null
		binding.textViewTitle.text = currentItem.getText(context)
		val noticeForeground = if (notice) MaterialColors.getColor(
			binding.textViewTitle, com.google.android.material.R.attr.colorOnSecondaryContainer,
		) else 0
		binding.textViewTitle.setTextColor(when {
			notice -> ColorStateList.valueOf(noticeForeground)
			localCinematic -> ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(context, R.color.smart_local_cream))
			else -> defaultTitleColors
		})
		binding.textViewTitle.compoundDrawableTintList =
			if (notice) ColorStateList.valueOf(noticeForeground) else null
		if (localCinematic) {
			androidx.core.view.ViewCompat.setAccessibilityHeading(binding.textViewTitle, true)
		}
		if (currentItem.buttonTextRes == 0) {
			binding.root.updatePadding(bottom = defaultRootPaddingBottom)
			binding.buttonMore.updateLayoutParams<ViewGroup.MarginLayoutParams> {
				marginEnd = defaultButtonMarginEnd
			}
			binding.buttonMore.isGone = true
			binding.buttonMore.text = null
			binding.buttonMore.clearBadge(badge)
		} else {
			val isUpdateAll = currentItem.buttonTextRes == R.string.update_all
			binding.root.updatePadding(
				bottom = if (isUpdateAll) {
					context.resources.getDimensionPixelSize(R.dimen.margin_small)
				} else {
					defaultRootPaddingBottom
				},
			)
			binding.buttonMore.icon = null
			if (rowClickable && currentItem.payload != null && (currentItem.buttonTextRes == R.string.expand || currentItem.buttonTextRes == R.string.collapse)) {
				binding.buttonMore.setIconResource(if (currentItem.buttonTextRes == R.string.collapse) R.drawable.ic_expand_more else R.drawable.ic_chevron_right)
			}
			if (isChapterToggle) binding.buttonMore.setIconResource(
				if (currentItem.buttonTextRes == R.string.smart_local_collapse_chapter) R.drawable.ic_expand_more else R.drawable.ic_chevron_right,
			)
			binding.buttonMore.setText(currentItem.buttonTextRes)
			binding.buttonMore.contentDescription = context.getString(currentItem.buttonTextRes)
			binding.buttonMore.isGone = false
			if (isUpdateAll) {
				val height = context.resources.getDimensionPixelSize(R.dimen.extension_update_all_button_height)
				binding.buttonMore.minHeight = height
				binding.buttonMore.minimumHeight = height
				binding.buttonMore.updateLayoutParams<ViewGroup.LayoutParams> {
					this.width = context.resources.getDimensionPixelSize(R.dimen.extension_action_button_group_width)
					this.height = ViewGroup.LayoutParams.WRAP_CONTENT
				}
				binding.buttonMore.updateLayoutParams<ViewGroup.MarginLayoutParams> {
					marginEnd = context.resources.getDimensionPixelSize(R.dimen.margin_normal)
				}
			} else {
				val localControl = isChapterToggle || currentItem.buttonTextRes in setOf(
					R.string.smart_local_see_all, R.string.smart_local_show_less, R.string.smart_local_mark_seen,
				)
				val minTouchHeight = if (localControl) (48 * context.resources.displayMetrics.density).toInt() else 0
				binding.buttonMore.minHeight = maxOf(defaultButtonMinHeight, minTouchHeight)
				binding.buttonMore.minimumHeight = maxOf(defaultButtonMinimumHeight, minTouchHeight)
				binding.buttonMore.updateLayoutParams<ViewGroup.LayoutParams> {
					width = ViewGroup.LayoutParams.WRAP_CONTENT
					height = ViewGroup.LayoutParams.WRAP_CONTENT
				}
				binding.buttonMore.updateLayoutParams<ViewGroup.MarginLayoutParams> {
					marginEnd = defaultButtonMarginEnd
				}
			}
			val palette = normalPalette.takeUnless { notice }
			val primaryColor = palette?.primary ?: MaterialColors.getColor(binding.buttonMore, appcompatR.attr.colorPrimary)
			when {
				currentItem.buttonTextRes == R.string.update_all -> {
					binding.buttonMore.strokeWidth = 0
					binding.buttonMore.strokeColor = null
					if (palette == null) {
						binding.buttonMore.backgroundTintList = ColorStateList.valueOf(primaryColor)
						binding.buttonMore.setTextColor(
							MaterialColors.getColor(binding.buttonMore, com.google.android.material.R.attr.colorOnPrimary),
						)
					}
				}

				currentItem.buttonStyle == ListHeader.ButtonStyle.OUTLINED -> {
					binding.buttonMore.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
					binding.buttonMore.strokeWidth =
						context.resources.displayMetrics.density.toInt().coerceAtLeast(1)
					binding.buttonMore.strokeColor = palette?.controlTint(primaryColor, disabledAlpha = 31)
						?: ColorStateList.valueOf(primaryColor)
				}

				else -> {
					binding.buttonMore.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
					binding.buttonMore.strokeWidth = 0
					binding.buttonMore.strokeColor = null
				}
			}
			if (palette != null) {
				binding.buttonMore.applyActionColors(palette, filled = isUpdateAll)
			} else {
				if (!isUpdateAll) binding.buttonMore.setTextColor(primaryColor)
				if (normalPalette != null) {
					// A recycled notice must retain its own foreground and interaction colors.
					binding.buttonMore.iconTint = defaultIconTint
					binding.buttonMore.rippleColor = defaultRipple
				}
			}
			if (isChapterToggle) binding.buttonMore.contentDescription = context.getString(
				R.string.smart_local_chapter_toggle_description, context.getString(currentItem.buttonTextRes),
				currentItem.getText(context), currentItem.badge.orEmpty(),
			).trim()
			if (notice) {
				// The notice container follows Material light/dark theme; so must its foreground.
				binding.buttonMore.setTextColor(noticeForeground)
			} else if (localCinematic) {
				binding.buttonMore.setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.smart_local_accent_text))
			}
			badge = itemView.bindBadge(badge, currentItem.badge)
		}
	}
}
