package org.koitharu.kotatsu.explore.ui

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import coil3.ImageLoader
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.explore.domain.GenrePicks
import org.koitharu.kotatsu.explore.domain.PickAction
import org.koitharu.kotatsu.explore.domain.PickState
import org.koitharu.kotatsu.explore.domain.ShowcaseGenre
import org.koitharu.kotatsu.parsers.model.Manga

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GenrePicksList(
	genre: ShowcaseGenre,
	local: List<Manga>,
	shelf: GenrePicks?,
	navigation: ShowcaseNavigation,
	loader: ImageLoader,
	actionColor: Color,
	contentBottomPadding: Dp,
	open: (Manga) -> Unit,
) {
	val state = shelf?.state?.collectAsState()?.value ?: PickState(hasMore = false)
	val scope = rememberCoroutineScope()
	LifecycleResumeEffect(shelf) {
		onPauseOrDispose { scope.coroutineContext.cancelChildren() }
	}
	fun request(action: PickAction) {
		if (shelf != null) scope.launch { shelf.load(action) }
	}
	// Keep the menu's first eight fixed while live responses arrive. Only a successful
	// explicit refresh replaces this prefix while the list is open.
	val first = remember(local, shelf, state.refreshVersion) { state.preview(local) }
	val books = remember(first, local, state.books, state.retry, state.finished) { state.items(first, local) }
	val slot = "full:${genre.name}"
	val keys = remember(books) { books.map { it.id.toString() } }
	val grid = remember(slot, local, shelf) {
		val (index, offset) = navigation.position(slot, keys)
		LazyGridState(index, offset)
	}
	navigation.track(slot, keys, grid) { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }
	val bottom = remember(grid, shelf) { PicksBottomScroll(grid) { request(PickAction.NEXT) } }

	Column(Modifier.fillMaxSize()) {
		TextButton(onClick = { navigation.back() }, modifier = Modifier.padding(horizontal = 60.dp)) {
			Text("‹  " + sectionName(genre), color = actionColor)
		}
		SourcesNote(state.asked, actionColor)
		RefreshCountdown(state)
		PullToRefreshBox(
			isRefreshing = state.refreshing,
			onRefresh = { request(PickAction.REFRESH) },
			modifier = Modifier.fillMaxSize(),
		) {
			LazyVerticalGrid(
				columns = GridCells.Adaptive(108.dp),
				modifier = Modifier.fillMaxSize().nestedScroll(bottom).pointerInput(bottom) {
					awaitEachGesture {
						awaitFirstDown(requireUnconsumed = false)
						bottom.newGesture()
					}
				},
				state = grid,
				contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, contentBottomPadding + 16.dp),
				horizontalArrangement = Arrangement.spacedBy(12.dp),
				verticalArrangement = Arrangement.spacedBy(16.dp),
			) {
				items(books, key = { it.id }) { Poster(it, loader, open, Modifier.fillMaxWidth(), showSource = true) }
				item(span = { GridItemSpan(maxLineSpan) }) {
					Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
						when {
							state.loading -> if (!state.refreshing) CircularProgressIndicator()
							state.retry -> Button(onClick = { request(PickAction.RETRY) }) {
								Text(stringResource(R.string.showcase_retry))
							}
							state.finished -> Text(stringResource(R.string.showcase_sources_end))
						}
					}
				}
			}
		}
	}
}

// Loading is driven by an actual upward scroll, never by composition of the final tile.
// This also handles a short list that already fits the viewport, without draining every batch.
internal class PicksBottomScroll(private val grid: LazyGridState, private val more: () -> Unit) : NestedScrollConnection {
	private var requested = false

	fun newGesture() {
		requested = false
	}

	override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
		if (!requested && (consumed.y < 0 || available.y < 0) && !grid.canScrollForward) {
			requested = true
			more()
		}
		return Offset.Zero
	}

	override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
		newGesture()
		return Velocity.Zero
	}
}

@Composable
private fun RefreshCountdown(state: PickState) {
	val success = state.lastSuccess ?: return
	var minutes by remember(success) { mutableIntStateOf(state.minutesLeft(SystemClock.elapsedRealtime())) }
	LaunchedEffect(success) {
		while (minutes > 0) {
			val elapsed = SystemClock.elapsedRealtime() - success
			delay(60_000L - elapsed % 60_000L)
			minutes = state.minutesLeft(SystemClock.elapsedRealtime())
		}
	}
	if (minutes > 0) Text(
		if (minutes == 1) stringResource(R.string.showcase_refresh_minute)
		else stringResource(R.string.showcase_refresh_in, minutes),
		Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
	)
}

@Composable
private fun SourcesNote(asked: Int, actionColor: Color) {
	var help by remember { mutableStateOf(false) }
	val info = stringResource(R.string.showcase_sources_info)
	Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
		Text(
			when (asked) {
				0 -> stringResource(R.string.showcase_sources_start)
				1 -> stringResource(R.string.showcase_source_one)
				else -> stringResource(R.string.showcase_sources, asked)
			},
			Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium,
		)
		IconButton(onClick = { help = true }, modifier = Modifier.semantics { contentDescription = info }) {
			Text("ⓘ", color = actionColor, style = MaterialTheme.typography.titleLarge)
		}
	}
	if (help) AlertDialog(
		onDismissRequest = { help = false },
		title = { Text(info) },
		text = { Text(stringResource(R.string.showcase_sources_explanation)) },
		confirmButton = { TextButton(onClick = { help = false }) { Text(stringResource(R.string.close)) } },
	)
}
