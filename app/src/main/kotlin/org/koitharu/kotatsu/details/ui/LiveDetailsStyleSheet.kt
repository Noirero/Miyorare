package org.koitharu.kotatsu.details.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import org.koitharu.kotatsu.settings.appearance.styleGridColumns
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.settings.appearance.StyleThumbnail
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveDetailsStyleSheet(
	applied: MangaDetailsVisualStyle,
	draft: MangaDetailsVisualStyle,
	centered: Boolean,
	onSelect: (MangaDetailsVisualStyle) -> Unit,
	onClose: () -> Unit,
	save: suspend (MangaDetailsVisualStyle) -> Boolean,
) {
	var saving by remember { mutableStateOf(false) }
	var failed by remember { mutableStateOf(false) }
	val scope = rememberCoroutineScope()
	ModalBottomSheet(onDismissRequest = { if (!saving) onClose() }) {
		Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
			Text(stringResource(R.string.manga_details_styles), style = MaterialTheme.typography.titleLarge)
			BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 280.dp).weight(1f, fill = false)) {
				val columns = styleGridColumns(maxWidth, LocalDensity.current.fontScale)
				LazyVerticalGrid(columns = GridCells.Fixed(columns), modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
					items(MangaDetailsVisualStyle.entries, key = { it.id }) { style ->
						FilterChip(selected = style == draft, enabled = !saving,
							onClick = { onSelect(style); failed = false },
							leadingIcon = { StyleThumbnail(style, Modifier.width(44.dp), centered) }, label = {
								Column {
									Text(stringResource(style.title).substringBefore(" — "))
									if (style == applied) Text(stringResource(R.string.manga_details_style_applied))
									else if (style == draft) Text(stringResource(R.string.preview))
								}
							})
					}
				}
			}
			if (failed) Text(stringResource(R.string.manga_details_style_save_error))
			Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
				TextButton(onClick = onClose, enabled = !saving) { Text(stringResource(android.R.string.cancel)) }
				Button(enabled = !saving && draft != applied, onClick = {
					if (!saving) {
						saving = true
						scope.launch {
							try { if (save(draft)) onClose() else failed = true } finally { saving = false }
						}
					}
				}) { Text(stringResource(R.string.apply)) }
			}
		}
	}
}
