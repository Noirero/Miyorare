package org.koitharu.kotatsu.list.ui.adapter

import android.content.res.ColorStateList
import androidx.core.graphics.ColorUtils
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.core.ui.favouritesControlFill
import org.koitharu.kotatsu.core.ui.favouritesControlForeground
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.databinding.ItemButtonFooterBinding
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.ListModel

fun buttonFooterAD(
	listener: ListStateHolderListener,
	favouritesSpace: FavouriteSpace? = null,
) = adapterDelegateViewBinding<ButtonFooter, ListModel, ItemButtonFooterBinding>(
	{ inflater, parent -> ItemButtonFooterBinding.inflate(inflater, parent, false) },
) {

	binding.button.setOnClickListener {
		listener.onFooterButtonClick(item)
	}

	bind {
		binding.button.setText(item.textResId)
		if (favouritesSpace != null) {
			val privateSpace = favouritesSpace == FavouriteSpace.PRIVATE
			val palette = context.miyorareViewPaletteFromPreferences(privateSpace)
			if (palette == null) {
				val fill = context.getThemeColor(androidx.appcompat.R.attr.colorPrimary)
				binding.button.backgroundTintList = ColorStateList.valueOf(fill)
				binding.button.setTextColor(context.getThemeColor(com.google.android.material.R.attr.colorOnPrimary))
			} else {
				val fill = palette.favouritesControlFill(privateSpace)
				binding.button.backgroundTintList = ColorStateList.valueOf(fill)
				binding.button.setTextColor(favouritesControlForeground(fill))
				binding.button.strokeColor = ColorStateList.valueOf(palette.outlineVariant)
				binding.button.rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(palette.primary, 48))
			}
		}
	}
}
