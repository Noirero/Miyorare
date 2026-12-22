package org.koitharu.kotatsu.explore.ui

import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.ListMode

internal val ListMode.usesGrid get() = this == ListMode.GRID || this == ListMode.COVER_ONLY

internal val ListMode.exploreLabel: Int
	get() = when (this) {
		ListMode.LIST -> R.string.compact
		ListMode.DETAILED_LIST -> R.string.details
		ListMode.GRID -> R.string.grid
		ListMode.COVER_ONLY -> R.string.cover_only
	}

internal val ListMode.exploreIcon: Int
	get() = when (this) {
		ListMode.LIST -> R.drawable.ic_list
		ListMode.DETAILED_LIST -> R.drawable.ic_list_detailed
		ListMode.GRID -> R.drawable.ic_grid
		ListMode.COVER_ONLY -> R.drawable.ic_images
	}
