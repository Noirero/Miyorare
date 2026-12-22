@file:Suppress("DEPRECATION")

package org.koitharu.kotatsu.details.ui

import org.koitharu.kotatsu.local.library.LocalBook
import org.koitharu.kotatsu.local.library.LocalContentType
import org.koitharu.kotatsu.local.library.PdfMode
import org.koitharu.kotatsu.local.library.PdfKind
import org.koitharu.kotatsu.local.ui.displayBookTitle
import org.koitharu.kotatsu.local.ui.sourceLabel
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.ui.input.pointer.pointerInput
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.local.data.isEpub

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.local.data.canRenameStandaloneChapterFile
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.DetailsUiMode
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette
import org.koitharu.kotatsu.core.ui.util.StatusBarScrim
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.domain.NextChapterReleasePrediction
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.details.ui.model.ChapterRange
import org.koitharu.kotatsu.details.ui.model.HistoryInfo
import org.koitharu.kotatsu.details.ui.pager.ChapterOptionsTab
import org.koitharu.kotatsu.details.ui.pager.EmptyMangaReason
import org.koitharu.kotatsu.details.ui.related.RelatedKeywordCarousel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.settings.compose.rememberBooleanPref
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

private const val KEY_GENRE_RECOMMENDATIONS_VISIBLE = "genre_recommendations_visible"

class DetailsExpressiveActions(
	val onCoverClick: (Manga) -> Unit,
	val onTitleClick: (String) -> Unit,
	val onSourceClick: (Manga) -> Unit,
	val onLocalClick: (Manga) -> Unit,
	val onFavoriteClick: (Manga) -> Unit,
	val onFavoriteLongClick: (Manga) -> Unit,
	val onAuthorClick: (String) -> Unit,
	val onTagClick: (MangaTag) -> Unit,
	val onScrobblingMore: () -> Unit,
	val onScrobblingCardClick: (Int) -> Unit,
	val onRelatedMore: (Manga) -> Unit,
	val onRelatedClick: (MangaListModel) -> Unit,
	val onRelatedMangaClick: (Manga) -> Unit,
	val onRelatedKeywordMore: (Manga, String) -> Unit,
	val onRelatedDiscoveryRequested: () -> Unit,
	val onGenreRecommendationsVisibilityChanged: (Boolean) -> Unit,
	val onReadClick: () -> Unit,
	val onIncognitoClick: () -> Unit,
	val onForgetHistoryClick: () -> Unit,
	val onChaptersClick: () -> Unit,
	val onChapterOptionsClick: (ChapterOptionsTab) -> Unit,
	val onChapterOptionsSetDefaultClick: () -> Unit,
	val onChapterOptionsResetClick: () -> Unit,
	val onChapterClick: (ChapterListItem) -> Unit,
	val onChapterDownloadClick: (ChapterListItem) -> Unit,
	val onTrackerPeopleRequested: () -> Unit,
	val onTrackerPeopleRetry: (ScrobblerService) -> Unit,
	val onTrackerPeopleRefresh: () -> Unit,
	val onTrackerRecommendationsRequested: () -> Unit,
	val onTrackerRecommendationsRetry: (ScrobblerService) -> Unit,
	val onTrackerRecommendationsRefresh: () -> Unit,
	val onTrackerRecommendationClick: (org.koitharu.kotatsu.scrobbling.common.domain.model.TrackerRecommendation) -> Unit,
	val onTrackerRecommendationProvider: (org.koitharu.kotatsu.scrobbling.common.domain.model.TrackerRecommendation) -> Unit,
	val onMangaUpdatesProgressRetry: () -> Unit,
	val onChapterPersonalClick: (ChapterListItem) -> Unit,
	val onChapterRenameClick: (ChapterListItem) -> Unit = {},
	val onChapterNotesSearchClick: () -> Unit = {},
	val onChapterNotesQueryChange: (String) -> Unit = {},
	val onChapterNotesSearchExit: () -> Unit = {},
	val onChapterRangeToggle: (ChapterRange) -> Unit = {},
	val onChapterMarkRead: (ChapterListItem) -> Unit = {},
	val onChapterMarkUnread: (ChapterListItem) -> Unit = {},
	val onChapterBookmarkToggle: (ChapterListItem) -> Unit = {},
	val onChaptersMarkRead: (Set<Long>) -> Unit = {},
	val onChaptersMarkUnread: (Set<Long>) -> Unit = {},
	val onReleasePredictionClick: () -> Unit = {},
	val onGenreRecommendationsRetry: () -> Unit = {},
	val onReadUnavailableClick: (isChapterMissing: Boolean) -> Unit = {},
)

/** Complements the current selection within the same chapter scope as Select All. */
internal fun invertChapterSelection(selectableChapterIds: Set<Long>, selectedChapterIds: Set<Long>): Set<Long> =
	selectableChapterIds - selectedChapterIds

/**
 * The on-device chapter gallery does not own the Details pull-to-refresh gesture.
 * Re-evaluate on tab changes, including restore after returning from Reader.
 */
internal fun detailsPullRefreshAllowed(gallerySelected: Boolean, firstItem: Int, firstOffset: Int): Boolean =
	!gallerySelected && firstItem == 0 && firstOffset == 0

@Composable
internal fun DetailsExpressiveScreen(
	details: MangaDetails?,
	downloadDetails: () -> MangaDetails? = { details },
	isExhentaiDownloaded: () -> Boolean = { false },
	exhentaiPresentChapterId: () -> Long? = { null },
	note: String?,
	tags: List<ChipsView.ChipModel>,
	historyInfo: HistoryInfo,
	chapterPresentation: () -> ChapterListPresentation,
	chapterReleasePrediction: NextChapterReleasePrediction?,
	chapterNotesQuery: String? = null,
	isChapterFilterActive: Boolean,
	isLoading: Boolean,
	favouriteCount: Int,
	favouriteLabel: String?,
	scrobblings: List<ScrobblingInfo>,
	trackerPeople: DetailsPeopleUiState,
	trackerRecommendations: DetailsPeopleUiState,
	mangaUpdatesProgressFailed: Boolean,
	genreRecommendations: GenreRecommendationsUiState,
	expandedRelated: DetailsRelatedUiState,
	relatedDiscoveryEnabled: Boolean,
	localSize: () -> Long,
	indexedLocalBook: LocalBook?,
    onPdfOptions: (Long, LocalContentType?, PdfMode) -> Unit = { _, _, _ -> },
	sourceTitle: String?,
	imageLoader: ImageLoader,
	coverUrl: String?,
	backdropUrl: String?,
	isBackdropEnabled: Boolean,
	backdropBlurAmount: Int,
	visualEffectLevel: VisualEffectLevel,
	style: DetailsUiMode,
	topInset: Dp,
	bottomContentPadding: Dp,
	chaptersEmptyReason: EmptyMangaReason? = null,
	onScroll: (Int) -> Unit,
	coverForChapter: suspend (MangaChapter) -> ByteArray? = { null },
	galleryMemoryKey: suspend (MangaChapter) -> String? = { null },
	actions: DetailsExpressiveActions,
) {
	val manga = details?.toManga()
	var fullExhentaiTitle by rememberBooleanPref(AppSettings.KEY_EXHENTAI_FULL_TITLE, false)
	val bookTitle = details?.displayTitle(fullExhentaiTitle).orEmpty()
	val visibleTitle = indexedLocalBook?.displayBookTitle(bookTitle) ?: bookTitle
	val swipeBookmarkEnabled = manga?.let { !it.isNovelContent && !it.isEpub } == true
	val managed = manga?.url?.let { org.koitharu.kotatsu.local.library.isSmartLocalUri(it) } == true
	val galleryAvailable = managed && indexedLocalBook?.contentType == org.koitharu.kotatsu.local.library.LocalContentType.MANGA
	var gallerySelected by rememberSaveable(manga?.id) { mutableStateOf(false) }
	var chaptersExpanded by rememberSaveable(manga?.id) { mutableStateOf(true) }
	var heroExpanded by rememberSaveable(manga?.id) { mutableStateOf(false) }
	var titleOverflow by remember(manga?.id) { mutableStateOf(false) }
	var creatorOverflow by remember(manga?.id) { mutableStateOf(false) }
	var noteChapter by remember(manga?.id) { mutableStateOf<ChapterListItem?>(null) }
	var selectedChapterIds by remember(manga?.id) { mutableStateOf(emptySet<Long>()) }
	BackHandler(enabled = chapterNotesQuery != null && selectedChapterIds.isEmpty(), onBack = actions.onChapterNotesSearchExit)
	BackHandler(enabled = selectedChapterIds.isNotEmpty()) { selectedChapterIds = emptySet() }
	val onChapterTap: (ChapterListItem) -> Unit = { chapter ->
		val id = chapter.chapter.id
		if (selectedChapterIds.isEmpty()) actions.onChapterClick(chapter)
		else selectedChapterIds = if (id in selectedChapterIds) selectedChapterIds - id else selectedChapterIds + id
	}
	var showRelatedSuggestions by rememberBooleanPref(
		AppSettings.KEY_RELATED_MANGA,
		relatedDiscoveryEnabled,
	)
	var showGenreRecommendations by rememberBooleanPref(
		KEY_GENRE_RECOMMENDATIONS_VISIBLE,
		true,
	)
	val visibleExpandedRelated = expandedRelated.groups

	LaunchedEffect(showGenreRecommendations) {
		actions.onGenreRecommendationsVisibilityChanged(showGenreRecommendations && !managed)
	}

	val baseScheme = MaterialTheme.colorScheme
	val typography = MaterialTheme.typography

	MaterialTheme(colorScheme = baseScheme, typography = typography) {
		val scheme = MaterialTheme.colorScheme
		// Bare Details containers do not set a semantic foreground; do not inherit the host color.
		CompositionLocalProvider(LocalContentColor provides scheme.onSurface) {
		val palette = LocalMiyorareVisualPalette.current
		val lightMode = scheme.background.luminance() >= 0.5f
		val material = LocalMangaDetailsMaterial.current
		val accentColor = material?.accent ?: if (palette.isModern && palette.adaptiveCustomBackground) {
			// Custom wallpaper colors should be unmistakable on Details without sacrificing contrast.
			if (lightMode) {
				when (palette.effectLevel) {
					VisualEffectLevel.LIGHT -> palette.primary
					VisualEffectLevel.BALANCED -> lerp(palette.primary, palette.accent, 0.24f)
					VisualEffectLevel.FULL -> lerp(palette.primary, palette.accent, 0.40f)
				}
			} else {
				when (palette.effectLevel) {
					VisualEffectLevel.LIGHT -> palette.primary
					VisualEffectLevel.BALANCED -> lerp(palette.primary, palette.secondary, 0.34f)
					VisualEffectLevel.FULL -> lerp(palette.secondary, palette.accent, 0.24f)
				}
			}
		} else if (palette.isModern) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> scheme.primary
				VisualEffectLevel.BALANCED -> lerp(scheme.primary, palette.secondary, 0.28f)
				VisualEffectLevel.FULL -> palette.secondary
			}
		} else {
			scheme.primary
		}
		val screenSurface = if (palette.isModern) scheme.background else scheme.surface
		val listState = rememberLazyListState()
		val centered = style != DetailsUiMode.COMPACT
		val showHeroExpansion = !centered && (heroExpanded || titleOverflow || creatorOverflow)
		val topContentSpacing = if (palette.isModern) {
			if (centered) 66.dp else 58.dp
		} else {
			if (centered) 84.dp else 72.dp
		}
		val statusBarBrush = remember(screenSurface, palette.isModern) {
			if (palette.isModern) {
				Brush.verticalGradient(
					0f to screenSurface.copy(alpha = 0.68f),
					0.72f to screenSurface.copy(alpha = 0.28f),
					1f to Color.Transparent,
				)
			} else {
				val stops = StatusBarScrim.alphas
				Brush.verticalGradient(
					*stops.mapIndexed { i, a ->
						i / stops.lastIndex.toFloat() to screenSurface.copy(alpha = a / 255f)
					}.toTypedArray(),
				)
			}
		}

		// Only the Details list owns pull-to-refresh. The on-device chapter grid has its
		// own scroll state and deliberately does not support pull-to-refresh.
		LaunchedEffect(listState, gallerySelected) {
			snapshotFlow {
				if (detailsPullRefreshAllowed(gallerySelected, listState.firstVisibleItemIndex,
						listState.firstVisibleItemScrollOffset)) 0 else 1
			}.collect(onScroll)
		}

		var dragDistance by remember { mutableStateOf(0f) }
		val gallerySwipe = if (galleryAvailable) Modifier.pointerInput(gallerySelected) {
			detectHorizontalDragGestures(
				onDragStart = { dragDistance = 0f },
				onHorizontalDrag = { change, amount ->
					dragDistance += amount
					change.consume()
				},
				onDragEnd = {
					if (dragDistance > 60f) gallerySelected = true
					if (dragDistance < -60f) gallerySelected = false
					dragDistance = 0f
				},
			)
		} else Modifier
		val screenBackground = if (material == null) {
			Modifier.background(if (palette.isModern) Color.Transparent else screenSurface)
		} else {
			Modifier.background(material.background.copy(alpha = if (palette.adaptiveCustomBackground) 0.82f else 1f))
		}
		Box(
			modifier = Modifier
				.fillMaxSize()
				.then(gallerySwipe)
				.then(screenBackground),
		) {
			if (isBackdropEnabled && backdropUrl != null) {
				ExpressiveBackdrop(
					url = backdropUrl,
					manga = manga,
					imageLoader = imageLoader,
					surface = screenSurface,
					blurAmount = backdropBlurAmount,
					material = material,
				)
			}

			if (material != null) {
				Box(Modifier.matchParentSize().detailsMaterialDecoration(material, hero = true))
			}

			if (galleryAvailable && gallerySelected) {
				LocalChapterGallery(
					chapters = chapterPresentation().chapters,
					mangaTitle = visibleTitle,
					topPadding = topInset,
					bottomPadding = bottomContentPadding,
					coverForChapter = coverForChapter,
					imageLoader = imageLoader,
					thumbnailMemoryKey = galleryMemoryKey,
					galleryRevision = indexedLocalBook?.scannedAt,
					onChapterClick = actions.onChapterClick,
				)
			} else LazyColumn(
				state = listState,
				modifier = Modifier.fillMaxSize(),
				horizontalAlignment = Alignment.CenterHorizontally,
			) {
				// Read download state in the lazy content, outside the Activity and screen composition.
				val (chapters, chapterRanges) = chapterPresentation()
				val exhentaiPresentChapterId = exhentaiPresentChapterId()
				item(contentType = "top-spacer") {
					Spacer(Modifier.height(topInset + topContentSpacing))
				}

				if (manga == null) {
					item(contentType = "loading-hero") { LoadingHero() }
				} else {
					val favLabel = favouriteLabel ?: ""
					val isFavourite = favouriteCount > 0

					item(contentType = "hero") {
						ModernDetailsHero(
							centered = centered,
							manga = manga,
							details = details,
							displayTitle = visibleTitle,
							sourceTitle = sourceTitle,
							accent = accentColor,
							imageLoader = imageLoader,
							coverUrl = coverUrl,
							actions = actions,
							compactExpanded = heroExpanded,
							onTitleOverflowChanged = { if (!heroExpanded) titleOverflow = it },
							onCreatorOverflowChanged = { if (!heroExpanded) creatorOverflow = it },
						)
					}

					// Keep a manga-level fallback when no visible chapter can represent presence safely.
					if (isExhentaiDownloaded() && (!chaptersExpanded || chapters.none {
						it.isDownloaded || it.chapter.id == exhentaiPresentChapterId
					})) item(contentType = "exhentai-presence") {
						Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
							contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart) {
							Icon(painterResource(R.drawable.ic_eye_check), stringResource(R.string.downloaded),
								tint = accentColor, modifier = Modifier.size(24.dp))
						}
					}

					if (managed) item(contentType = "on-device-capability") {
						if (indexedLocalBook?.hasPdf == true) {
							PdfOptions(indexedLocalBook, accentColor, centered, onPdfOptions) { actions.onLocalClick(manga) }
						} else {
							Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
								indexedLocalBook?.let { book ->
									Text(stringResource(book.sourceLabel()), style = MaterialTheme.typography.labelLarge)
								}
								TextButton(onClick = { actions.onLocalClick(manga) }) {
									Text(stringResource(R.string.smart_local_file_info))
								}
							}
						}
					}
					item(contentType = "primary-actions") {
						Spacer(Modifier.height(if (palette.isModern) 10.dp else 20.dp))
						PrimaryDetailsActions(
							favouriteLabel = favLabel.ifBlank { stringResource(R.string.add_to_favourites) },
							isFavourite = isFavourite,
							historyInfo = historyInfo,
							isLoading = isLoading,
							accent = accentColor,
							onFavouriteClick = { actions.onFavoriteClick(manga) },
							onFavouriteLongClick = { actions.onFavoriteLongClick(manga) },
							onReadClick = actions.onReadClick,
						)
					}


					item(contentType = "progress") {
						Spacer(Modifier.height(if (palette.isModern) 4.dp else 8.dp))
						ProgressCard(
							historyInfo = historyInfo,
							isLoading = isLoading,
							accent = accentColor,
							onClick = actions.onChaptersClick,
							showHeaderExpansion = showHeroExpansion,
							headerExpanded = heroExpanded,
							onHeaderExpansionClick = { heroExpanded = !heroExpanded },
						)
					}

					note?.trim()?.takeIf { it.isNotEmpty() }?.let { noteText ->
						item(key = "manga-note:${manga.id}", contentType = "note") {
							NoteCard(noteText, accentColor) {
								val index = listState.firstVisibleItemIndex
								if (listState.firstVisibleItemScrollOffset > 0 &&
									listState.layoutInfo.visibleItemsInfo.any { it.index == index && it.key == "manga-note:${manga.id}" }
								) {
									// Keep the preview in view when collapsing from the bottom of a long note.
									listState.requestScrollToItem(index)
								}
							}
						}
					}

					item(contentType = "description") {
						DescriptionCard(
							description = details.displayDescription,
							manga = manga,
							details = details,
							accent = accentColor,
							fullExhentaiTitle = fullExhentaiTitle,
							onToggleExhentaiTitle = { fullExhentaiTitle = !fullExhentaiTitle },
						)
					}

					if (tags.isNotEmpty()) {
						item(contentType = "genres") {
							TagsSection(
								tags = tags,
								accent = accentColor,
								onTagClick = actions.onTagClick,
							)
						}
					}

					if (details.isSourceLoadFailed) {
						item(contentType = "source-load-failed") {
							Text(
								stringResource(R.string.details_showing_downloaded_copy),
								style = MaterialTheme.typography.bodySmall,
								color = scheme.onSurfaceVariant,
								modifier = Modifier.padding(horizontal = SCREEN_PADDING, vertical = 4.dp),
							)
						}
					}

					if (details.snapshotUpdatedAt > 0L && !details.isLocal) {
						item(contentType = "details-last-updated") {
							Text(
								stringResource(
									R.string.details_last_updated,
									java.text.DateFormat.getDateTimeInstance().format(java.util.Date(details.snapshotUpdatedAt)),
								),
								style = MaterialTheme.typography.bodySmall,
								color = scheme.onSurfaceVariant,
								modifier = Modifier.padding(horizontal = SCREEN_PADDING, vertical = 4.dp),
							)
						}
					}

					if (details.isLoaded || historyInfo.totalChapters > 0 || chapters.isNotEmpty()) {
						item(contentType = "chapters-header") {
							InlineChapterHeader(
								visibleCount = chapters.size,
								totalCount = historyInfo.totalChapters.coerceAtLeast(chapters.size),
								isFilterActive = isChapterFilterActive || !chapterNotesQuery.isNullOrBlank(),
								accent = accentColor,
								onFilter = { actions.onChapterOptionsClick(ChapterOptionsTab.FILTER) },
								onSort = { actions.onChapterOptionsClick(ChapterOptionsTab.SORT) },
								onDisplay = { actions.onChapterOptionsClick(ChapterOptionsTab.DISPLAY) },
								onManage = actions.onChaptersClick,
								onSetDefault = actions.onChapterOptionsSetDefaultClick,
								onReset = actions.onChapterOptionsResetClick,
								expanded = chaptersExpanded,
								onToggleExpanded = { chaptersExpanded = !chaptersExpanded },
								prediction = chapterReleasePrediction,
								onPredictionClick = actions.onReleasePredictionClick,
								onSearchNotes = actions.onChapterNotesSearchClick,
							)
							if (chaptersExpanded && chapterNotesQuery != null) {
								ChapterNoteSearch(chapterNotesQuery, actions.onChapterNotesQueryChange, actions.onChapterNotesSearchExit)
							}
						}
						if (chaptersExpanded && chapterRanges.isNotEmpty()) {
					for (range in chapterRanges) {
						item(key = "chapter-range:${range.key}", contentType = "chapter-range") {
							InlineChapterRangeHeader(range, accentColor) { actions.onChapterRangeToggle(range) }
						}
						if (range.expanded) items(
							items = range.chapters,
							key = { it.detailsLazyListKey() },
							contentType = { "chapter" },
						) { chapter ->
							val chapterKey = chapter.detailsLazyListKey()
							ChapterReadSwipeCard(
								item = chapter,
								onMarkRead = { actions.onChapterMarkRead(chapter) },
								onMarkUnread = { actions.onChapterMarkUnread(chapter) },
                                onBookmarkToggle = { actions.onChapterBookmarkToggle(chapter) },
                                bookmarkEnabled = swipeBookmarkEnabled,
								selectionActive = selectedChapterIds.isNotEmpty(),
							) {
								InlineChapterCard(
									item = chapter,
									hasExhentaiPresence = chapter.chapter.id == exhentaiPresentChapterId,
									visualEffectLevel = visualEffectLevel,
									accent = accentColor,
									onClick = { onChapterTap(chapter) },
									onLongClick = { selectedChapterIds = selectedChapterIds + chapter.chapter.id },
									isSelectionMode = selectedChapterIds.isNotEmpty(),
									isSelected = chapter.chapter.id in selectedChapterIds,
									onDownloadClick = { actions.onChapterDownloadClick(chapter) },
									onManageClick = actions.onChaptersClick,
									onPersonalClick = { actions.onChapterPersonalClick(chapter) },
									onNoteClick = { noteChapter = chapter },
									canAnimateTitle = {
										!listState.isScrollInProgress && listState.layoutInfo.visibleItemsInfo.any { it.key == chapterKey }
									},
								)
							}
						}
					}
				} else if (chaptersExpanded) items(
					items = chapters,
					key = { it.detailsLazyListKey() },
					contentType = { "chapter" },
				) { chapter ->
					val chapterKey = chapter.detailsLazyListKey()
					ChapterReadSwipeCard(
						item = chapter,
						onMarkRead = { actions.onChapterMarkRead(chapter) },
						onMarkUnread = { actions.onChapterMarkUnread(chapter) },
                                onBookmarkToggle = { actions.onChapterBookmarkToggle(chapter) },
                                bookmarkEnabled = swipeBookmarkEnabled,
						selectionActive = selectedChapterIds.isNotEmpty(),
					) {
						InlineChapterCard(
							item = chapter,
							hasExhentaiPresence = chapter.chapter.id == exhentaiPresentChapterId,
							visualEffectLevel = visualEffectLevel,
							accent = accentColor,
							onClick = { onChapterTap(chapter) },
							onLongClick = { selectedChapterIds = selectedChapterIds + chapter.chapter.id },
							isSelectionMode = selectedChapterIds.isNotEmpty(),
							isSelected = chapter.chapter.id in selectedChapterIds,
							onDownloadClick = { actions.onChapterDownloadClick(chapter) },
							onManageClick = actions.onChaptersClick,
							onPersonalClick = { actions.onChapterPersonalClick(chapter) },
							onNoteClick = { noteChapter = chapter },
							canAnimateTitle = {
								!listState.isScrollInProgress && listState.layoutInfo.visibleItemsInfo.any { it.key == chapterKey }
							},
						)
					}
				}
						if (chaptersExpanded && !chapterNotesQuery.isNullOrBlank() && chapters.isEmpty()) {
							item(contentType = "chapter-notes-empty") {
								Text(
									stringResource(R.string.chapter_search_notes_empty),
									style = MaterialTheme.typography.bodyMedium,
									color = scheme.onSurfaceVariant,
									modifier = Modifier.padding(horizontal = SCREEN_PADDING, vertical = 8.dp),
								)
							}
						}
						if (chaptersExpanded && chapters.isEmpty() && chapterNotesQuery.isNullOrBlank() && details.isLoaded) {
							item(contentType = "chapters-empty") {
								when {
									isChapterFilterActive -> Column(
										modifier = Modifier.padding(horizontal = SCREEN_PADDING, vertical = 8.dp),
									) {
										Text(
											stringResource(R.string.chapters_empty_filtered),
											style = MaterialTheme.typography.bodyMedium,
											color = scheme.onSurfaceVariant,
										)
										TextButton(onClick = actions.onChapterOptionsResetClick) {
											Text(stringResource(R.string.reset_filter))
										}
									}
									chaptersEmptyReason != null -> Text(
										stringResource(chaptersEmptyReason.msgResId),
										style = MaterialTheme.typography.bodyMedium,
										color = scheme.onSurfaceVariant,
										modifier = Modifier.padding(horizontal = SCREEN_PADDING, vertical = 8.dp),
									)
									else -> Text(
										stringResource(R.string.no_chapters_in_manga),
										style = MaterialTheme.typography.bodyMedium,
										color = scheme.onSurfaceVariant,
										modifier = Modifier.padding(horizontal = SCREEN_PADDING, vertical = 8.dp),
									)
								}
							}
						}
					}

					if (!managed) item(key = "tracker-people", contentType = "tracker-people") {
						// Lazy composition requests metadata only when the post-chapter section is reached.
						LaunchedEffect(manga.id, manga.source, manga.url) { actions.onTrackerPeopleRequested() }
						TrackerPeopleSection(
							state = trackerPeople, imageLoader = imageLoader,
							onRetry = actions.onTrackerPeopleRetry, onRefresh = actions.onTrackerPeopleRefresh,
						)
					}

					if (scrobblings.isNotEmpty()) {
						item(contentType = "scrobbling") {
							ScrobblingSection(
								items = scrobblings,
								imageLoader = imageLoader,
								accent = accentColor,
								onMore = actions.onScrobblingMore,
								onCardClick = actions.onScrobblingCardClick,
							)
						}
					}

					if (!managed) item(key = "tracker-recommendations", contentType = "tracker-recommendations") {
						if (mangaUpdatesProgressFailed) Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
							Text(stringResource(R.string.mangaupdates_progress_failed), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
							TextButton(onClick = actions.onMangaUpdatesProgressRetry) { Text(stringResource(R.string.tracker_people_retry)) }
						}
						LaunchedEffect(manga.id, manga.source, manga.url) { actions.onTrackerRecommendationsRequested() }
						TrackerRecommendationSection(trackerRecommendations, imageLoader,
							actions.onTrackerRecommendationClick, actions.onTrackerRecommendationProvider,
							actions.onTrackerRecommendationsRetry, actions.onTrackerRecommendationsRefresh)
					}

					if (!managed) item(key = "discovery-controls", contentType = "discovery-controls") {
						DiscoveryControlsCard(
							relatedVisible = showRelatedSuggestions,
							genreVisible = showGenreRecommendations,
							accent = accentColor,
							onRelatedToggle = { showRelatedSuggestions = !showRelatedSuggestions },
							onGenreToggle = { showGenreRecommendations = !showGenreRecommendations },
						)
					}

					if (showRelatedSuggestions && !managed) {
						item(key = "related-discovery-anchor", contentType = "related") {
							LaunchedEffect(manga.id, details.isLoaded) {
								if (details.isLoaded) {
									actions.onRelatedDiscoveryRequested()
								}
							}
							when {
								expandedRelated.isLoading && visibleExpandedRelated.isEmpty() -> RelatedDiscoveryLoading()
								expandedRelated.error != null && visibleExpandedRelated.isEmpty() ->
									RelatedDiscoveryRetry(actions.onRelatedDiscoveryRequested)
								else -> Spacer(Modifier.height(1.dp))
							}
						}
						items(
							items = visibleExpandedRelated,
							key = { "related-keyword:${it.keyword}" },
							contentType = { "related-keyword" },
						) { group ->
							RelatedKeywordCarousel(
								group = group,
								imageLoader = imageLoader,
								onMangaClick = actions.onRelatedMangaClick,
								onShowAll = { keyword -> actions.onRelatedKeywordMore(manga, keyword) },
							)
						}
						when {
							expandedRelated.isLoading && visibleExpandedRelated.isNotEmpty() -> {
								item(key = "related-discovery-loading", contentType = "related-loading") {
									RelatedDiscoveryLoading()
								}
							}
							expandedRelated.error != null && visibleExpandedRelated.isNotEmpty() -> {
								item(key = "related-discovery-retry", contentType = "related-retry") {
									RelatedDiscoveryRetry(actions.onRelatedDiscoveryRequested)
								}
							}
						}
					}

					if (!managed && showGenreRecommendations) {
						when {
							genreRecommendations.items.isNotEmpty() -> {
								item(key = "genre-recommendations", contentType = "genre-recommendations") {
									GenreRecommendationSection(
										items = genreRecommendations.items,
										imageLoader = imageLoader,
										onItemClick = actions.onRelatedClick,
									)
								}
							}
							genreRecommendations.isLoading -> {
								item(key = "genre-recommendations-loading", contentType = "genre-recommendations-loading") {
									RelatedDiscoveryLoading()
								}
							}
							genreRecommendations.hasFailed -> {
								item(key = "genre-recommendations-failed", contentType = "genre-recommendations-failed") {
									Column(
										modifier = Modifier.fillMaxWidth().padding(horizontal = SCREEN_PADDING, vertical = 8.dp),
										horizontalAlignment = Alignment.CenterHorizontally,
									) {
										Text(
											stringResource(R.string.details_recommendations_failed),
											style = MaterialTheme.typography.bodyMedium,
											color = scheme.onSurfaceVariant,
										)
										RelatedDiscoveryRetry(actions.onGenreRecommendationsRetry)
									}
								}
							}
						}
					}

					val localSize = localSize()
					if (localSize > 0L) {
						item(contentType = "local-size") {
							LocalSizeRow(size = localSize, manga = manga, onClick = actions.onLocalClick)
						}
					}
				}

				item(contentType = "bottom-spacer") {
					Spacer(Modifier.height(bottomContentPadding + if (selectedChapterIds.isNotEmpty()) 128.dp else 28.dp))
				}
			}

			if (selectedChapterIds.isNotEmpty() && !gallerySelected) {
				val chapters = chapterPresentation().chapters
				val selectableChapterIds = remember(chapters) { chapters.mapTo(LinkedHashSet<Long>()) { it.chapter.id } }
				LaunchedEffect(selectableChapterIds) {
					selectedChapterIds = selectedChapterIds.intersect(selectableChapterIds)
				}
				val selectedChapter = selectedChapterIds.singleOrNull()?.let { id ->
					chapters.singleOrNull { it.chapter.id == id }
				}
				val live = downloadDetails()
				val renameFile = selectedChapter?.let { live?.renameableChapterFile(it) }
				val renameRoot = live?.local?.file
				val canRename = key(renameRoot, renameFile) {
					produceState(false, renameRoot, renameFile) {
						if (renameRoot != null && renameFile != null) {
							value = withContext(Dispatchers.IO) {
								canRenameStandaloneChapterFile(renameRoot, renameFile)
							}
						}
					}.value
				}
				val renameChapter = selectedChapter.takeIf { canRename }
				val canMarkRead = chapters.any { it.chapter.id in selectedChapterIds && it.isUnread }
				val canMarkUnread = chapters.any { it.chapter.id in selectedChapterIds && !it.isUnread }
				Surface(
					modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
						.padding(horizontal = 12.dp, vertical = 8.dp)
						.padding(bottom = bottomContentPadding),
					shape = RoundedCornerShape(20.dp),
					color = scheme.surfaceContainerHigh,
					shadowElevation = 8.dp,
				) {
					Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
						Row(verticalAlignment = Alignment.CenterVertically) {
							androidx.compose.material3.IconButton(onClick = { selectedChapterIds = emptySet() }) {
								androidx.compose.material3.Icon(
									painter = androidx.compose.ui.res.painterResource(R.drawable.ic_close),
									contentDescription = stringResource(android.R.string.cancel),
								)
							}
							Text(selectedChapterIds.size.toString(), style = MaterialTheme.typography.titleMedium)
							Spacer(Modifier.weight(1f))
							TextButton(onClick = { selectedChapterIds = invertChapterSelection(selectableChapterIds, selectedChapterIds) }) {
								Text(stringResource(R.string.invert_chapter_selection), maxLines = 1)
							}
							TextButton(onClick = { selectedChapterIds = selectableChapterIds }) {
								Text(stringResource(android.R.string.selectAll))
							}
						}
						Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
							TextButton(
								onClick = { actions.onChaptersMarkRead(selectedChapterIds); selectedChapterIds = emptySet() },
								enabled = canMarkRead,
								modifier = Modifier.weight(1f),
							) { Text(stringResource(R.string.mark_as_read), maxLines = 2) }
							TextButton(
								onClick = { actions.onChaptersMarkUnread(selectedChapterIds); selectedChapterIds = emptySet() },
								enabled = canMarkUnread,
								modifier = Modifier.weight(1f),
							) { Text(stringResource(R.string.mark_as_unread), maxLines = 2) }
							renameChapter?.let { chapter ->
								TextButton(onClick = {
									selectedChapterIds = emptySet()
									actions.onChapterRenameClick(chapter)
								}) { Text(stringResource(R.string.rename_chapter_download), maxLines = 2) }
							}
						}
					}
				}
			}

			if (galleryAvailable && selectedChapterIds.isEmpty()) {
				Surface(
					modifier = Modifier
						.align(Alignment.BottomCenter)
						.padding(bottom = bottomContentPadding + 12.dp),
					shape = RoundedCornerShape(24.dp),
					color = scheme.surfaceContainerHigh,
					shadowElevation = 6.dp,
				) {
					Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(4.dp)) {
						listOf(false to R.string.local_gallery_details, true to R.string.local_gallery_title).forEach { (selected, label) ->
							Surface(
								shape = RoundedCornerShape(20.dp),
								color = if (gallerySelected == selected) scheme.primaryContainer else Color.Transparent,
								modifier = Modifier.clickable { gallerySelected = selected },
							) {
								Text(stringResource(label), modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
									color = if (gallerySelected == selected) scheme.onPrimaryContainer else scheme.onSurface)
							}
						}
					}
				}
			}

			if (topInset > 0.dp) {
				Box(
					modifier = Modifier
						.align(Alignment.TopCenter)
						.fillMaxWidth()
						.height(topInset * StatusBarScrim.HEIGHT_FACTOR)
						.background(statusBarBrush),
				)
			}
		}
		noteChapter?.let { chapter ->
			key(chapter.personalKey) {
				ChapterPersonalNoteViewer(item = chapter, onDismiss = { noteChapter = null })
			}
		}
		}
	}
}

@Composable
private fun RelatedDiscoveryLoading() {
	Box(
		modifier = Modifier
			.fillMaxWidth()
			.padding(vertical = 20.dp),
		contentAlignment = Alignment.Center,
	) {
		CircularProgressIndicator()
	}
}

@Composable
private fun RelatedDiscoveryRetry(onRetry: () -> Unit) {
	Box(
		modifier = Modifier
			.fillMaxWidth()
			.padding(vertical = 8.dp),
		contentAlignment = Alignment.Center,
	) {
		TextButton(onClick = onRetry) {
			Text(stringResource(R.string.retry))
		}
	}
}

private fun ChapterListItem.detailsLazyListKey(): String = with(chapter) {
	// A chapter ID is normally stable, but third-party sources can occasionally reuse one.
	// Include the rest of the chapter identity so distinct chapters survive an ID collision.
	val chapterTitle = title.orEmpty()
	val chapterScanlator = scanlator.orEmpty()
	val chapterBranch = branch.orEmpty()
	buildString {
		append(id)
		append(':').append(url.length).append(':').append(url)
		append(':').append(chapterTitle.length).append(':').append(chapterTitle)
		append(':').append(number)
		append(':').append(volume)
		append(':').append(chapterScanlator.length).append(':').append(chapterScanlator)
		append(':').append(uploadDate)
		append(':').append(chapterBranch.length).append(':').append(chapterBranch)
	}
}

@Composable
internal fun NoteCard(note: String, accent: Color, onCollapse: () -> Unit = {}) {
	var expanded by rememberSaveable(note) { mutableStateOf(false) }
	var canExpand by remember(note) { mutableStateOf(false) }

	SectionCard {
		Text(
			text = stringResource(R.string.details_notes),
			style = MaterialTheme.typography.titleMedium,
			fontWeight = FontWeight.Bold,
			color = MaterialTheme.colorScheme.onSurface,
		)
		Spacer(Modifier.height(10.dp))
		ReadOnlyNoteText(
			note = note,
			maxLines = if (expanded) Int.MAX_VALUE else 4,
			onTextLayout = { if (!expanded) canExpand = it.hasVisualOverflow },
		)
		if (canExpand || expanded) {
			Spacer(Modifier.height(6.dp))
			TagToggleChip(
				text = stringResource(if (expanded) R.string.collapse else R.string.expand),
				accent = accent,
				expanded = expanded,
			) {
				if (expanded) onCollapse()
				expanded = !expanded
			}
		}
	}
}

@Composable
private fun ExpressiveBackdrop(
	url: String,
	manga: Manga?,
	imageLoader: ImageLoader,
	surface: Color,
	blurAmount: Int,
	material: MangaDetailsMaterial?,
) {
	val context = LocalContext.current
	val palette = LocalMiyorareVisualPalette.current
	val request = remember(url, manga?.source) {
		ImageRequest.Builder(context)
			.data(url)
			.crossfade(true)
			.apply { if (manga != null) mangaSourceExtra(manga.source) }
			.build()
	}
	val adaptiveCustom = palette.isModern && palette.adaptiveCustomBackground
	val lightSurface = surface.luminance() >= 0.5f
	val topAlpha = if (adaptiveCustom) {
		if (lightSurface) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.48f
				VisualEffectLevel.BALANCED -> 0.51f
				VisualEffectLevel.FULL -> 0.54f
			}
		} else {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.58f
				VisualEffectLevel.BALANCED -> 0.60f
				VisualEffectLevel.FULL -> 0.62f
			}
		}
	} else if (palette.isModern) {
		when (palette.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.64f
			VisualEffectLevel.BALANCED -> 0.60f
			VisualEffectLevel.FULL -> 0.60f
		}
	} else {
		0.50f
	}
	val middleAlpha = if (adaptiveCustom) {
		if (lightSurface) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.68f
				VisualEffectLevel.BALANCED -> 0.71f
				VisualEffectLevel.FULL -> 0.74f
			}
		} else {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.76f
				VisualEffectLevel.BALANCED -> 0.78f
				VisualEffectLevel.FULL -> 0.80f
			}
		}
	} else if (palette.isModern) {
		when (palette.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.82f
			VisualEffectLevel.BALANCED -> 0.76f
			VisualEffectLevel.FULL -> 0.78f
		}
	} else {
		0.78f
	}
	val lowerAlpha = if (adaptiveCustom) {
		if (lightSurface) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.88f
				VisualEffectLevel.BALANCED -> 0.90f
				VisualEffectLevel.FULL -> 0.92f
			}
		} else {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.92f
				VisualEffectLevel.BALANCED -> 0.93f
				VisualEffectLevel.FULL -> 0.94f
			}
		}
	} else if (palette.isModern) {
		when (palette.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.95f
			VisualEffectLevel.BALANCED -> 0.93f
			VisualEffectLevel.FULL -> 0.92f
		}
	} else {
		0.94f
	}
	val neutralSurface = if (adaptiveCustom) {
		if (lightSurface) {
			lerp(surface, Color.White, 0.10f)
		} else {
			lerp(
				surface,
				Color.Black,
				when (palette.effectLevel) {
					VisualEffectLevel.LIGHT -> 0.20f
					VisualEffectLevel.BALANCED -> 0.25f
					VisualEffectLevel.FULL -> 0.32f
				},
			)
		}
	} else if (palette.isModern) {
		lerp(
			surface,
			Color.Black,
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.20f
				VisualEffectLevel.BALANCED -> 0.25f
				VisualEffectLevel.FULL -> 0.38f
			},
		)
	} else {
		surface
	}
	val upperTintMix = if (adaptiveCustom) {
		if (lightSurface) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.10f
				VisualEffectLevel.BALANCED -> 0.14f
				VisualEffectLevel.FULL -> 0.18f
			}
		} else {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.07f
				VisualEffectLevel.BALANCED -> 0.10f
				VisualEffectLevel.FULL -> 0.14f
			}
		}
	} else if (palette.isModern) {
		when (palette.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.006f
			VisualEffectLevel.BALANCED -> 0.010f
			VisualEffectLevel.FULL -> 0.012f
		}
	} else {
		0f
	}
	val middleTintMix = if (adaptiveCustom) {
		if (lightSurface) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.08f
				VisualEffectLevel.BALANCED -> 0.12f
				VisualEffectLevel.FULL -> 0.16f
			}
		} else {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.05f
				VisualEffectLevel.BALANCED -> 0.08f
				VisualEffectLevel.FULL -> 0.12f
			}
		}
	} else if (palette.isModern) {
		when (palette.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.004f
			VisualEffectLevel.BALANCED -> 0.007f
			VisualEffectLevel.FULL -> 0.009f
		}
	} else {
		0f
	}
	val lowerTintMix = if (adaptiveCustom) {
		if (lightSurface) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.04f
				VisualEffectLevel.BALANCED -> 0.06f
				VisualEffectLevel.FULL -> 0.08f
			}
		} else {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.03f
				VisualEffectLevel.BALANCED -> 0.05f
				VisualEffectLevel.FULL -> 0.07f
			}
		}
	} else {
		0f
	}
	val upperTint = if (palette.isModern) {
		lerp(neutralSurface, palette.primary, upperTintMix)
	} else {
		surface
	}
	val middleTint = if (palette.isModern) {
		lerp(neutralSurface, palette.secondary, middleTintMix)
	} else {
		surface
	}
	val lowerTint = if (adaptiveCustom) lerp(surface, palette.accent, lowerTintMix) else surface
	val bottomTint = if (adaptiveCustom) {
		lerp(neutralSurface, palette.primary, if (lightSurface) 0.025f else 0.035f)
	} else {
		neutralSurface
	}
	val bottomAlpha = if (adaptiveCustom) {
		if (lightSurface) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.94f
				VisualEffectLevel.BALANCED -> 0.95f
				VisualEffectLevel.FULL -> 0.96f
			}
		} else {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.97f
				VisualEffectLevel.BALANCED -> 0.975f
				VisualEffectLevel.FULL -> 0.98f
			}
		}
	} else if (palette.isModern) {
		when (palette.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.95f
			VisualEffectLevel.BALANCED -> 0.955f
			VisualEffectLevel.FULL -> 0.965f
		}
	} else {
		1f
	}
	val chroma = material?.artworkSaturation ?: 1f
	val artworkTint = remember(chroma) {
		if (chroma == 1f) null else ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(chroma) })
	}
	val overlayBrush = remember(
		material,
		upperTint,
		middleTint,
		lowerTint,
		bottomTint,
		topAlpha,
		middleAlpha,
		lowerAlpha,
		bottomAlpha,
	) {
		material?.artworkScrim() ?: Brush.verticalGradient(
			0f to upperTint.copy(alpha = topAlpha),
			0.34f to middleTint.copy(alpha = middleAlpha),
			0.70f to lowerTint.copy(alpha = lowerAlpha),
			1f to bottomTint.copy(alpha = bottomAlpha),
		)
	}
	Box(modifier = Modifier.fillMaxSize()) {
		AsyncImage(
			model = request,
			imageLoader = imageLoader,
			contentDescription = null,
			alignment = if (material?.style == MangaDetailsVisualStyle.CINEMATIC) Alignment.TopCenter else Alignment.Center,
			contentScale = ContentScale.Crop,
			colorFilter = artworkTint,
			modifier = Modifier
				.fillMaxSize()
				.graphicsLayer {
					scaleX = 1.07f
					scaleY = 1.07f
				}
				.then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurAmount > 0) Modifier.blur(blurAmount.dp) else Modifier),
		)
		Box(
			modifier = Modifier
				.fillMaxSize()
				.background(overlayBrush),
		)
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PdfOptions(
	book: LocalBook,
	accent: Color,
	centered: Boolean,
	save: (Long, LocalContentType?, PdfMode) -> Unit,
	onFileInfo: () -> Unit,
) {
	val context = LocalContext.current
	val options = book.pdfReading
	val kinds = book.chapters.mapNotNull { it.pdfKind }.distinct()
	val kindLabel = when {
		kinds.size > 1 -> R.string.pdf_mixed
		kinds.singleOrNull() == PdfKind.TEXT -> R.string.pdf_text
		kinds.singleOrNull() == PdfKind.IMAGE -> R.string.pdf_image
		kinds.singleOrNull() == PdfKind.HYBRID -> R.string.pdf_mixed
		else -> R.string.pdf_unknown
	}
	val shelves = stringArrayResource(R.array.pdf_shelves)
	val modes = stringArrayResource(R.array.pdf_modes)
	val selected = (options.manualShelf?.ordinal ?: -1) + 1
	val shelfValue = if (options.manualShelf == null) {
		stringResource(R.string.pdf_automatic_value, shelves[0], shelves[options.shelf.ordinal + 1])
	} else shelves[selected]

	// The shelf is book-wide. Only describe an automatic reader shared by all known PDF chapters.
	val automaticMode = when {
		options.mode != PdfMode.AUTO || kinds.isEmpty() || PdfKind.UNKNOWN in kinds -> null
		book.chapters.any { it.pdfKind == null && it.isPdf } -> null
		kinds.all(options::useText) -> PdfMode.REFLOW
		kinds.none(options::useText) -> PdfMode.ORIGINAL
		else -> null
	}
	val modeValue = if (automaticMode != null) {
		stringResource(R.string.pdf_automatic_value, modes[PdfMode.AUTO.ordinal], modes[automaticMode.ordinal])
	} else modes[options.mode.ordinal]

	val alignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
	Column(
		modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
		horizontalAlignment = alignment,
		verticalArrangement = Arrangement.spacedBy(8.dp),
	) {
		Text(
			text = stringResource(R.string.pdf_kind_on_device, stringResource(kindLabel)),
			style = MaterialTheme.typography.labelLarge,
			color = MaterialTheme.colorScheme.onSurface,
			textAlign = if (centered) TextAlign.Center else TextAlign.Start,
		)
		FlowRow(
			modifier = Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.spacedBy(8.dp, alignment),
			verticalArrangement = Arrangement.spacedBy(4.dp),
		) {
			PdfCapsule(R.drawable.ic_stacks, stringResource(R.string.pdf_shelf_selected, shelfValue), accent, shelfValue) {
				MaterialAlertDialogBuilder(context)
					.setTitle(R.string.pdf_shelf)
					.setSingleChoiceItems(shelves, selected) { dialog, index ->
						save(book.id, LocalContentType.entries.getOrNull(index - 1), options.mode)
						dialog.dismiss()
					}.show()
			}
			PdfCapsule(R.drawable.ic_read, stringResource(R.string.pdf_reader_selected, modeValue), accent, modeValue) {
				MaterialAlertDialogBuilder(context)
					.setTitle(R.string.pdf_reader)
					.setSingleChoiceItems(modes, options.mode.ordinal) { dialog, index ->
						save(book.id, options.manualShelf, PdfMode.entries[index])
						dialog.dismiss()
					}.show()
			}
			PdfCapsule(R.drawable.ic_info_outline, stringResource(R.string.pdf_file_info), accent, onClick = onFileInfo)
		}
	}
}

@Composable
private fun PdfCapsule(
	@DrawableRes icon: Int,
	label: String,
	accent: Color,
	value: String? = null,
	onClick: () -> Unit,
) {
	val scheme = MaterialTheme.colorScheme
	val background = lerp(scheme.surface, accent, 0.10f)
	val emphasis = if (detailsContrast(accent, background) >= 4.5f) accent else scheme.onSurface
	Button(
		onClick = onClick,
		shape = CircleShape,
		colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = scheme.onSurface),
		border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
		contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
	) {
		Icon(painterResource(icon), contentDescription = null, tint = emphasis, modifier = Modifier.size(18.dp))
		Text(
			text = buildAnnotatedString {
				append(label)
				if (value != null) {
					val start = label.lastIndexOf(value)
					if (start >= 0) addStyle(SpanStyle(color = emphasis, fontWeight = FontWeight.Bold), start, start + value.length)
				}
			},
			modifier = Modifier.weight(1f, fill = false).padding(horizontal = 6.dp),
			style = MaterialTheme.typography.labelLarge,
			textAlign = TextAlign.Center,
		)
		Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = emphasis, modifier = Modifier.size(18.dp))
	}
}
