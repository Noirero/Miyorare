package org.koitharu.kotatsu.list.ui.adapter

import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegate
import com.google.android.material.loadingindicator.LoadingIndicator
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingFooter

fun loadingFooterAD(space: FavouriteSpace? = null) = adapterDelegate<LoadingFooter, ListModel>(R.layout.item_loading_footer) {
	bind {
		if (space != null) {
			val color = context.miyorareViewPaletteFromPreferences(space == FavouriteSpace.PRIVATE)?.primary
				?: context.getThemeColor(androidx.appcompat.R.attr.colorPrimary)
			itemView.findViewById<LoadingIndicator>(R.id.progressBar).setIndicatorColor(color)
		}
	}
}
