package org.koitharu.kotatsu.explore.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.semanticContrastRatio
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.explore.domain.PICKS_PREVIEW
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.core.util.ext.stableMangaCoverKey
import org.koitharu.kotatsu.explore.data.ExploreContentFilter
import org.koitharu.kotatsu.explore.domain.Showcase
import org.koitharu.kotatsu.explore.domain.ShowcaseGenre
import org.koitharu.kotatsu.parsers.model.Manga

@Composable
internal fun ShowcaseScreen(
	data: Showcase?,
	loader: ImageLoader,
	navigation: ShowcaseNavigation = remember { ShowcaseNavigation() },
	contentBottomPadding: Dp = 0.dp,
	failed: Boolean = false,
	open: (Manga) -> Unit,
) {
	val colors = MaterialTheme.colorScheme
	Surface(color = colors.background, contentColor = colors.onBackground) {
		Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
			when {
				failed -> Text(stringResource(R.string.error_occurred), Modifier.padding(24.dp))
				data == null -> CircularProgressIndicator(color = colors.primary)
				data.top.isEmpty() -> {
					val nsfw = data.options.visibility.state.filter == ExploreContentFilter.NSFW
					Text(
						stringResource(if (nsfw) R.string.showcase_empty_nsfw else R.string.showcase_empty),
						Modifier.padding(24.dp),
					)
				}
				else -> ShowcaseRows(data, loader, navigation, contentBottomPadding, open)
			}
		}
	}
}

@Composable
private fun ShowcaseRows(
	data: Showcase,
	loader: ImageLoader,
	navigation: ShowcaseNavigation,
	contentBottomPadding: Dp,
	open: (Manga) -> Unit,
) {
	val colors = MaterialTheme.colorScheme
	val actionColor = if (semanticContrastRatio(colors.primary, colors.background) >= 4.5f) {
		colors.primary
	} else {
		colors.onBackground
	}
	val genres = remember(data) { ShowcaseGenre.entries.filter { !data.groups[it].isNullOrEmpty() } }
	val filter = navigation.genre
	val rows = remember(data, filter) {
		val subset = filter?.let { data.tasteGroups[it]?.mapTo(hashSetOf()) { manga -> manga.id } }
		buildList<Pair<ShowcaseGenre?, List<Manga>>> {
			val taste = if (subset == null) data.taste else data.taste.filter { it.id in subset }
			if (taste.isNotEmpty()) add(null to taste)
			for (genre in genres.sortedByDescending { it.priorityRow }) {
				if (filter == null || filter == genre) add(genre to data.groups.getValue(genre))
			}
		}
	}
	val expanded = navigation.expanded
	val full = rows.firstOrNull { (it.first?.name ?: ShowcaseNavigation.TASTE) == expanded }
	if (full != null && full.first != null) {
		val genre = requireNotNull(full.first)
		GenrePicksList(genre, full.second, data.picks[genre], navigation, loader, actionColor, contentBottomPadding, open)
		return
	}
	if (full != null) {
		val slot = "full:$expanded"
		val keys = remember(full.second) { full.second.map { it.id.toString() } }
		val grid = remember(slot, keys) {
			val (index, offset) = navigation.position(slot, keys)
			LazyGridState(index, offset)
		}
		navigation.track(slot, keys, grid) { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }
		Column(Modifier.fillMaxSize()) {
			TextButton(onClick = { navigation.back() }, modifier = Modifier.padding(horizontal = 60.dp)) {
				Text("‹  " + sectionName(full.first), color = actionColor)
			}
			LazyVerticalGrid(
				columns = GridCells.Adaptive(108.dp),
				state = grid,
				contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, contentBottomPadding + 16.dp),
				horizontalArrangement = Arrangement.spacedBy(12.dp),
				verticalArrangement = Arrangement.spacedBy(16.dp),
			) {
				items(full.second, key = { it.id }) { Poster(it, loader, open, Modifier.fillMaxWidth()) }
			}
		}
		return
	}
	val sections = buildList {
		add("picks")
		if (genres.isNotEmpty()) add("genres")
		rows.forEach { add(it.first?.name ?: ShowcaseNavigation.TASTE) }
	}
	LazyColumn(
		Modifier.fillMaxSize(),
		state = navigation.listState("main:$filter", sections),
		verticalArrangement = Arrangement.spacedBy(12.dp),
		contentPadding = PaddingValues(top = 16.dp, bottom = contentBottomPadding + 12.dp),
	) {
		item("picks") {
			Text(
				stringResource(R.string.showcase_top),
				Modifier.padding(horizontal = 64.dp).semantics { heading() },
				style = MaterialTheme.typography.titleLarge,
			)
			TopPicks(data.top, loader, navigation, open)
		}
		if (genres.isNotEmpty()) item("genres") {
			LazyRow(
				state = navigation.listState("chips", listOf("all") + genres.map { it.name }),
				contentPadding = PaddingValues(horizontal = 16.dp),
				horizontalArrangement = Arrangement.spacedBy(8.dp),
			) {
				item {
					FilterChip(filter == null, { navigation.select(null) }, { Text(stringResource(R.string.explore_content_filter_all)) })
				}
				items(genres) { genre ->
					FilterChip(filter == genre, { navigation.select(genre) }, { Text(stringResource(genre.label)) })
				}
			}
		}
		items(rows, key = { it.first?.name ?: ShowcaseNavigation.TASTE }) { (genre, titles) ->
			val row = genre?.name ?: ShowcaseNavigation.TASTE
			Row(
				Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Text(sectionName(genre), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
				TextButton(onClick = { navigation.expand(row) }) {
					Text(stringResource(R.string.showcase_all), color = actionColor)
				}
			}
			val preview = if (genre == null) titles.take(12) else {
				data.picks[genre]?.state?.value?.preview(titles) ?: titles.take(PICKS_PREVIEW)
			}
			LazyRow(
				state = navigation.listState("row:$row", preview.map { it.id.toString() }),
				contentPadding = PaddingValues(horizontal = 16.dp),
				horizontalArrangement = Arrangement.spacedBy(12.dp),
			) {
				items(preview, key = { it.id }) { Poster(it, loader, open, Modifier.width(112.dp)) }
			}
		}
	}
}

@Composable
internal fun sectionName(genre: ShowcaseGenre?): String {
	if (genre == null) return stringResource(R.string.showcase_taste)
	val label = stringResource(genre.label)
	return genre.symbol + " " + stringResource(R.string.showcase_picks, label)
}

@Composable
private fun TopPicks(
	titles: List<Manga>,
	loader: ImageLoader,
	navigation: ShowcaseNavigation,
	open: (Manga) -> Unit,
) {
	val keys = titles.map { it.id.toString() }
	val pager = remember(keys) {
		PagerState(currentPage = navigation.position("banner", keys).first, pageCount = { keys.size })
	}
	navigation.track("banner", keys, pager) { pager.currentPage to 0 }
	HorizontalPager(
		state = pager,
		contentPadding = PaddingValues(horizontal = 16.dp),
		pageSpacing = 12.dp,
		modifier = Modifier.padding(vertical = 10.dp),
	) { page ->
		val manga = titles[page]
		Box(
			Modifier.fillMaxWidth().height(212.dp).clip(RoundedCornerShape(22.dp))
				.background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable { open(manga) },
		) {
			ShowcaseImage(manga, loader, Modifier.matchParentSize(), large = true)
			Box(Modifier.matchParentSize().background(Brush.verticalGradient(
				0f to Color.Transparent, 0.55f to Color.Black.copy(alpha = 0.62f), 1f to Color.Black.copy(alpha = 0.9f),
			)))
			Text(
				manga.title, Modifier.align(Alignment.BottomStart).padding(18.dp),
				style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
			)
		}
	}
	if (titles.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
		repeat(titles.size) { index ->
			val color = if (pager.currentPage == index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
			Box(Modifier.padding(horizontal = 3.dp).size(7.dp).background(color, CircleShape))
		}
	}
}

@Composable
internal fun Poster(
	manga: Manga, loader: ImageLoader, open: (Manga) -> Unit, modifier: Modifier, showSource: Boolean = false,
) {
	Column(modifier.clip(RoundedCornerShape(12.dp)).clickable { open(manga) }) {
		ShowcaseImage(
			manga, loader,
			Modifier.fillMaxWidth().aspectRatio(112f / 150f).clip(RoundedCornerShape(14.dp))
				.background(MaterialTheme.colorScheme.surfaceContainerHigh),
		)
		Text(
			manga.title, Modifier.padding(top = 6.dp, start = 3.dp), style = MaterialTheme.typography.labelMedium,
			maxLines = 2, overflow = TextOverflow.Ellipsis,
		)
		if (showSource) Text(
			manga.source.getTitle(LocalContext.current), Modifier.padding(start = 3.dp, top = 2.dp),
			style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
		)
	}
}

@Composable
private fun ShowcaseImage(manga: Manga, loader: ImageLoader, modifier: Modifier, large: Boolean = false) {
	val context = LocalContext.current
	val url = if (large) manga.largeCoverUrl ?: manga.coverUrl else manga.coverUrl
	AsyncImage(
		model = remember(manga, url) {
			ImageRequest.Builder(context).data(url).mangaSourceExtra(manga.source).stableMangaCoverKey(manga, url).build()
		},
		imageLoader = loader,
		contentDescription = null,
		contentScale = ContentScale.Crop,
		modifier = modifier,
	)
}
