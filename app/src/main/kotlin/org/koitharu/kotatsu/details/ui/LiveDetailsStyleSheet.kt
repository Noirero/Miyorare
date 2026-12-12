package org.koitharu.kotatsu.details.ui

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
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
	LiveStyleDialog(saving, onClose) { dismissSheet ->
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
				TextButton(onClick = dismissSheet, enabled = !saving) { Text(stringResource(android.R.string.cancel)) }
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

// Reuse the chapter handle’s midpoint and 200 ms settle. Its lower stop becomes
// dismissal here, so even a fast short pull must cross the midpoint.
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun LiveStyleDialog(saving: Boolean, onClose: () -> Unit, content: @Composable (dismissSheet: () -> Unit) -> Unit) {
	val latestClose by rememberUpdatedState(onClose)
	val motion = remember {
		AnchoredDraggableState(
			initialValue = false,
			positionalThreshold = { distance -> distance / 2f },
			velocityThreshold = { Float.POSITIVE_INFINITY },
			snapAnimationSpec = tween<Float>(200, easing = LinearOutSlowInEasing),
			decayAnimationSpec = exponentialDecay<Float>(),
		)
	}
	var measured by remember { mutableStateOf(false) }
	var opened by remember { mutableStateOf(false) }
	LaunchedEffect(measured) {
		if (measured) {
			motion.animateTo(true)
			opened = true
		}
	}
	LaunchedEffect(opened, motion.settledValue) {
		if (opened && !motion.settledValue) latestClose()
	}
	val scope = rememberCoroutineScope()
	val dismissSheet: () -> Unit = {
		if (!saving) {
			if (opened) scope.launch { motion.animateTo(false) } else latestClose()
		}
	}
	val title = stringResource(R.string.manga_details_styles)
	val closeLabel = stringResource(R.string.close)
	Dialog(onDismissRequest = dismissSheet,
		properties = DialogProperties(usePlatformDefaultWidth = false)) {
		Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
			Spacer(Modifier.matchParentSize().semantics { contentDescription = closeLabel }.clickable(
				interactionSource = remember { MutableInteractionSource() }, indication = null,
				enabled = !saving, onClick = dismissSheet,
			))
			Surface(
				modifier = Modifier.widthIn(max = BottomSheetDefaults.SheetMaxWidth).fillMaxWidth()
					.alpha(if (measured) 1f else 0f)
					.semantics { paneTitle = title }
					.onSizeChanged { size ->
						if (size.height > 0) {
							motion.updateAnchors(DraggableAnchors {
								true at 0f
								false at size.height.toFloat()
							}, if (measured) motion.targetValue else false)
							measured = true
						}
					}
					.offset { IntOffset(0, motion.offset.takeUnless { it.isNaN() }?.roundToInt() ?: 0) },
				shape = BottomSheetDefaults.ExpandedShape,
				color = BottomSheetDefaults.ContainerColor,
			) {
				Column(horizontalAlignment = Alignment.CenterHorizontally) {
					Box(Modifier.fillMaxWidth().testTag("liveStyleHandle")
						.semantics { if (!saving) dismiss { dismissSheet(); true } }
						.anchoredDraggable(motion, Orientation.Vertical, enabled = opened && !saving),
						contentAlignment = Alignment.Center) { BottomSheetDefaults.DragHandle() }
					content(dismissSheet)
				}
			}
		}
	}
}
