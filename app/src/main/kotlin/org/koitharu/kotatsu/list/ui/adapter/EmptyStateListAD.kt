package org.koitharu.kotatsu.list.ui.adapter

import android.content.res.ColorStateList
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import org.koitharu.kotatsu.R
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.core.ui.favouritesControlFill
import org.koitharu.kotatsu.core.ui.favouritesControlForeground
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.setEmptyStateIcon
import org.koitharu.kotatsu.core.util.ext.centerContentOnDisplay
import org.koitharu.kotatsu.core.util.ext.setTextAndVisible
import org.koitharu.kotatsu.databinding.ItemEmptyStateBinding
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListModel

fun emptyStateListAD(
	listener: ListStateHolderListener?,
	localCinematic: Boolean = false,
	favouritesSpace: FavouriteSpace? = null,
) = adapterDelegateViewBinding<EmptyState, ListModel, ItemEmptyStateBinding>(
	{ inflater, parent -> ItemEmptyStateBinding.inflate(inflater, parent, false) },
) {

	if (listener != null) {
		binding.buttonRetry.setOnClickListener { listener.onEmptyActionClick(item) }
	}

	bind {
		if (localCinematic) {
			binding.root.setBackgroundColor(ContextCompat.getColor(context, R.color.smart_local_ink))
			binding.textPrimary.setTextColor(ContextCompat.getColor(context, R.color.smart_local_cream))
			binding.textSecondary.setTextColor(ContextCompat.getColor(context, R.color.smart_local_muted))
		}
		binding.root.centerContentOnDisplay()
		if (item.icon == 0) {
			binding.icon.isVisible = false
			binding.icon.disposeImage()
		} else {
			binding.icon.isVisible = true
			binding.icon.setEmptyStateIcon(item.icon)
		}
		binding.textPrimary.setText(item.textPrimary)
		binding.textSecondary.setTextAndVisible(item.textSecondary)
		if (listener != null) {
			binding.buttonRetry.setTextAndVisible(item.actionStringRes)
			if (favouritesSpace != null && item.actionStringRes != 0) {
				val privateSpace = favouritesSpace == FavouriteSpace.PRIVATE
				context.miyorareViewPaletteFromPreferences(privateSpace)?.let { palette ->
					val fill = palette.favouritesControlFill(privateSpace)
					binding.buttonRetry.backgroundTintList = ColorStateList.valueOf(fill)
					binding.buttonRetry.setTextColor(favouritesControlForeground(fill))
				}
			}
		}
	}
}
