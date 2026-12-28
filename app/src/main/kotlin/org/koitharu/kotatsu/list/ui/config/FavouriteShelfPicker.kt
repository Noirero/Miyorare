package org.koitharu.kotatsu.list.ui.config

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.sheet.SheetContentPadding
import org.koitharu.kotatsu.core.ui.sheet.SheetSection
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfFilter

internal fun ColorScheme.shelfFill(selected: Boolean) = if (selected) primary else surfaceContainerHigh
internal fun ColorScheme.shelfInk(selected: Boolean) = if (selected) onPrimary else onSurface

@Composable
internal fun FavouriteShelfPicker(selected: FavouriteShelfFilter, onSelect: (FavouriteShelfFilter) -> Unit) {
	val palette = MaterialTheme.colorScheme
	val colors = FilterChipDefaults.filterChipColors(
		containerColor = palette.shelfFill(false),
		labelColor = palette.shelfInk(false),
		selectedContainerColor = palette.shelfFill(true),
		selectedLabelColor = palette.shelfInk(true),
	)
	SheetSection(title = stringResource(R.string.favourites_shelf_title)) {
		FlowRow(
			modifier = Modifier.padding(horizontal = SheetContentPadding).selectableGroup(),
			horizontalArrangement = Arrangement.spacedBy(8.dp),
		) {
			for (filter in FavouriteShelfFilter.entries) {
				val label = when (filter) {
					FavouriteShelfFilter.BOTH -> R.string.favourites_shelf_both
					FavouriteShelfFilter.MANGA -> R.string.favourites_shelf_manga
					FavouriteShelfFilter.NOVEL -> R.string.favourites_shelf_novel
				}
				FilterChip(
					selected = filter == selected,
					label = { Text(stringResource(label)) },
					onClick = { onSelect(filter) },
					colors = colors,
				)
			}
		}
		Text(
			text = stringResource(R.string.favourites_shelf_summary),
			style = MaterialTheme.typography.bodySmall,
			color = palette.onSurfaceVariant,
			modifier = Modifier.padding(horizontal = SheetContentPadding),
		)
	}
}
