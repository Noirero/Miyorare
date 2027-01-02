package org.koitharu.kotatsu.details.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.titleResId
import org.koitharu.kotatsu.core.parser.favicon.faviconUri
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.domain.NextChapterReleasePrediction
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.details.ui.model.HistoryInfo
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag

@Composable
internal fun ModernDetailsHero(
	centered: Boolean,
	manga: Manga,
	details: MangaDetails?,
	displayTitle: String,
	sourceTitle: String?,
	accent: Color,
	imageLoader: ImageLoader,
	coverUrl: String?,
	actions: DetailsExpressiveActions,
	compactExpanded: Boolean = false,
	onTitleOverflowChanged: (Boolean) -> Unit = {},
	onCreatorOverflowChanged: (Boolean) -> Unit = {},
) {
	val palette = LocalMiyorareVisualPalette.current
	val nsfwLabel = when (manga.contentRating) {
		ContentRating.SUGGESTIVE -> "16+"
		ContentRating.ADULT -> "18+"
		else -> null
	}

	if (centered) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.padding(horizontal = SCREEN_PADDING),
			horizontalAlignment = Alignment.CenterHorizontally,
		) {
			CoverCard(
				manga = manga,
				coverUrl = coverUrl,
				imageLoader = imageLoader,
				modifier = Modifier
					.width(158.dp)
					.height(236.dp),
				corner = if (palette.isModern) MiyorareVisualTokens.RADIUS_SURFACE_DP.dp else 24.dp,
				nsfwLabel = nsfwLabel,
				forceRefresh = details?.isLoaded == true,
				actions = actions,
			)
			Spacer(Modifier.height(if (palette.isModern) 16.dp else 20.dp))
			HeroTexts(centered = true, manga = manga, accent = accent, actions = actions, showAuthors = false, displayTitle = displayTitle)
			CreatorMetaText(centered = true, manga = manga, details = details, accent = accent, actions = actions)
			if (!manga.isLocal || manga.state != null) {
				Spacer(Modifier.height(if (palette.isModern) 12.dp else 14.dp))

				HeroSourceStatusRow(
					manga = manga,
					sourceTitle = sourceTitle,
					imageLoader = imageLoader,
					status = manga.state?.let { stringResource(it.titleResId) },
					showActiveRelease = manga.state?.titleResId == R.string.state_ongoing,
					accent = accent,
					centered = true,
					onSourceClick = { actions.onSourceClick(manga) },
				)
			}
		}
	} else {
		BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
			val coverWidth = (maxWidth * 0.29f).coerceIn(116.dp, 132.dp)
			val coverHeight = coverWidth * 1.34f
			val heroGap = (maxWidth * 0.034f).coerceIn(12.dp, 16.dp)
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = SCREEN_PADDING),
				horizontalArrangement = Arrangement.spacedBy(heroGap),
				verticalAlignment = Alignment.Top,
			) {
			CoverCard(
				manga = manga,
				coverUrl = coverUrl,
				imageLoader = imageLoader,
				modifier = Modifier
					.width(coverWidth)
					.height(coverHeight),
				corner = if (palette.isModern) MiyorareVisualTokens.RADIUS_CARD_DP.dp else 20.dp,
				nsfwLabel = nsfwLabel,
				forceRefresh = details?.isLoaded == true,
				actions = actions,
			)
			Column(modifier = Modifier.weight(1f)) {
				HeroTexts(
					centered = false,
					manga = manga,
					accent = accent,
					actions = actions,
					showAuthors = false,
					displayTitle = displayTitle,
					compactExpanded = compactExpanded,
					onTitleLayout = { if (!compactExpanded) onTitleOverflowChanged(it.hasVisualOverflow) },
				)
				CreatorMetaText(
					centered = false,
					manga = manga,
					details = details,
					accent = accent,
					actions = actions,
					compactExpanded = compactExpanded,
					onOverflowChanged = onCreatorOverflowChanged,
				)
				if (!manga.isLocal || manga.state != null) {
					Spacer(Modifier.height(if (compactExpanded) if (palette.isModern) 8.dp else 14.dp else 4.dp))

					HeroSourceStatusRow(
						manga = manga,
						sourceTitle = sourceTitle,
						imageLoader = imageLoader,
						status = manga.state?.let { stringResource(it.titleResId) },
						showActiveRelease = manga.state?.titleResId == R.string.state_ongoing,
						accent = accent,
						centered = false,
						compactExpanded = compactExpanded,
						onSourceClick = { actions.onSourceClick(manga) },
					)
				}
			}
			}
		}
	}
}

/**
 * Owns the transient presentation state for both sibling cards, shared by centered and
 * compact hero paths. No ViewModel state or source routing changes.
 */
@Composable
internal fun HeroSourceStatusRow(
	manga: Manga,
	sourceTitle: String?,
	imageLoader: ImageLoader,
	status: String?,
	showActiveRelease: Boolean,
	accent: Color,
	centered: Boolean,
	compactExpanded: Boolean = false,
	onSourceClick: () -> Unit,
) {
	var sourceVisible by remember(manga.id, manga.source) { mutableStateOf(false) }
	val palette = LocalMiyorareVisualPalette.current
	val hasSource = !manga.isLocal
	val minimumHeight = if (centered) 82.dp else if (compactExpanded) 78.dp else 60.dp
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.heightIn(min = minimumHeight)
			.height(IntrinsicSize.Min),
		horizontalArrangement = Arrangement.spacedBy(if (centered) 10.dp else 8.dp),
	) {
		if (hasSource) {
			HeroSourceCard(
				manga = manga,
				sourceTitle = sourceTitle,
				imageLoader = imageLoader,
				onSourceClick = onSourceClick,
				visible = sourceVisible,
				onToggleVisibility = { sourceVisible = !sourceVisible },
				modifier = Modifier
					.weight(if (status == null || sourceVisible) 1f else 0.38f)
					.fillMaxHeight(),
			)
		}
		if (status != null) {
			val iconOnly = hasSource && sourceVisible
			val statusModifier = if (iconOnly) {
				// Main hero is 40dp; retain the existing horizontal card padding.
				val horizontalPadding = if (palette.isModern) 11.dp else 10.dp
				Modifier.width(40.dp + horizontalPadding + horizontalPadding)
			} else {
				Modifier.weight(if (hasSource) 0.62f else 1f)
			}
			HeroStatusCard(
				status = status,
				showActiveRelease = showActiveRelease,
				accent = accent,
				iconOnly = iconOnly,
				modifier = statusModifier.fillMaxHeight().testTag("hero-status-card"),
			)
		}
	}
}

@Composable
private fun HeroSourceCard(
	manga: Manga,
	sourceTitle: String?,
	imageLoader: ImageLoader,
	onSourceClick: () -> Unit,
	visible: Boolean,
	onToggleVisibility: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val context = LocalContext.current
	val palette = LocalMiyorareVisualPalette.current
	val srcText = sourceTitle?.takeUnless { it.isBlank() } ?: manga.source.getTitle(context)
	val faviconRequest = remember(manga.source) {
		ImageRequest.Builder(context)
			.data(manga.source.faviconUri())
			.mangaSourceExtra(manga.source)
			.crossfade(true)
			.build()
	}
	val shape = RoundedCornerShape(if (palette.isModern) MiyorareVisualTokens.RADIUS_CONTROL_DP.dp else 18.dp)
	val cardContent: @Composable () -> Unit = {
		Box(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
			Column(
				modifier = Modifier
					.fillMaxWidth()
					.fillMaxHeight()
					.testTag("hero-source-content")
					.clickable(onClick = onSourceClick)
					.padding(
						horizontal = if (palette.isModern) 11.dp else 9.dp,
						vertical = if (palette.isModern) 10.dp else 9.dp,
					),
				verticalArrangement = Arrangement.Center,
			) {
				Text(
					text = stringResource(R.string.details_source),
					style = MaterialTheme.typography.labelSmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (palette.isModern) 0.90f else 1f),
				)
				Spacer(Modifier.height(if (palette.isModern) 6.dp else 5.dp))
				Row(
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(if (palette.isModern) 6.dp else 5.dp),
				) {
					if (visible) AsyncImage(
						model = faviconRequest,
						imageLoader = imageLoader,
						contentDescription = null,
						error = painterResource(R.drawable.ic_manga_source),
						fallback = painterResource(R.drawable.ic_manga_source),
						modifier = Modifier.size(if (palette.isModern) 18.dp else 17.dp).testTag("hero-source-favicon"),
					)
					Text(
						text = if (visible) srcText else "...",
						style = MaterialTheme.typography.labelMedium,
						fontWeight = FontWeight.SemiBold,
						color = MaterialTheme.colorScheme.onSurface,
						maxLines = if (visible) Int.MAX_VALUE else 1,
						overflow = if (visible) TextOverflow.Clip else TextOverflow.Ellipsis,
						modifier = Modifier
							.weight(1f)
							.padding(end = 24.dp)
							.testTag("hero-source-title"),
					)
				}
			}
			IconButton(
				onClick = onToggleVisibility,
				modifier = Modifier
					.align(Alignment.CenterEnd)
					.size(32.dp)
					.testTag("hero-source-toggle"),
			) {
				Icon(
					painter = painterResource(if (visible) R.drawable.ic_visibility else R.drawable.ic_visibility_off),
					contentDescription = stringResource(if (visible) R.string.details_hide_source else R.string.details_show_source),
					tint = LocalMangaDetailsMaterial.current?.accent
						?: if (palette.isModern) palette.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
					modifier = Modifier.size(if (palette.isModern) 18.dp else 17.dp)
						.testTag(if (visible) "hero-source-eye-open" else "hero-source-eye-off"),
				)
			}
		}
	}

	if (!palette.isModern || LocalMangaDetailsMaterial.current != null) {
		DetailsMaterialSurface(
			role = DetailsMaterialRole.METADATA,
			shape = shape,
			color = MaterialTheme.colorScheme.surfaceContainerHigh,
			border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
			tonalElevation = 0.dp,
			shadowElevation = 0.dp,
			modifier = modifier,
		) {
			cardContent()
		}
		return
	}

	val neutralTarget = if (MaterialTheme.colorScheme.background.luminanceIsLight()) Color.White else Color.Black
	val neutralBase = lerp(MaterialTheme.colorScheme.surfaceContainerHigh, neutralTarget, 0.18f)
	val edgeAccent = lerp(palette.primary, palette.secondary, 0.54f)
	val glowElevation = when (palette.effectLevel) {
		VisualEffectLevel.LIGHT -> 0.dp
		VisualEffectLevel.BALANCED -> 3.dp
		VisualEffectLevel.FULL -> 7.dp
	}
	val baseBrush = Brush.horizontalGradient(
		0f to lerp(neutralBase, palette.primary, 0.012f).copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.78f
				VisualEffectLevel.BALANCED -> 0.84f
				VisualEffectLevel.FULL -> 0.90f
			},
		),
		0.62f to neutralBase.copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.76f
				VisualEffectLevel.BALANCED -> 0.82f
				VisualEffectLevel.FULL -> 0.88f
			},
		),
		1f to lerp(neutralBase, palette.secondary, if (palette.effectLevel == VisualEffectLevel.FULL) 0.070f else 0.035f).copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.78f
				VisualEffectLevel.BALANCED -> 0.85f
				VisualEffectLevel.FULL -> 0.91f
			},
		),
	)
	val innerSheen = Brush.verticalGradient(
		0f to Color.White.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.045f else 0.025f),
		0.38f to Color.Transparent,
		1f to edgeAccent.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.030f else 0.012f),
	)
	val edgeBrush = Brush.horizontalGradient(
		0f to edgeAccent.copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.24f
				VisualEffectLevel.BALANCED -> 0.40f
				VisualEffectLevel.FULL -> 0.64f
			},
		),
		0.40f to palette.borderHighlight.copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.18f
				VisualEffectLevel.BALANCED -> 0.26f
				VisualEffectLevel.FULL -> 0.34f
			},
		),
		1f to palette.secondary.copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.16f
				VisualEffectLevel.BALANCED -> 0.25f
				VisualEffectLevel.FULL -> 0.42f
			},
		),
	)

	Box(
		modifier = modifier
			.shadow(
				elevation = glowElevation,
				shape = shape,
				clip = false,
				ambientColor = edgeAccent.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.26f else 0.12f),
				spotColor = palette.secondary.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.42f else 0.18f),
			)
			.clip(shape)
			.background(baseBrush)
			.background(innerSheen)
			.border(
				BorderStroke(if (palette.effectLevel == VisualEffectLevel.FULL) 1.dp else 0.75.dp, edgeBrush),
				shape,
			),
	) {
		cardContent()
	}
}

@Composable
private fun HeroStatusCard(
	status: String,
	showActiveRelease: Boolean,
	accent: Color,
	iconOnly: Boolean = false,
	modifier: Modifier = Modifier,
) {
	val palette = LocalMiyorareVisualPalette.current
	val statusColor = LocalMangaDetailsMaterial.current?.accent ?: if (palette.isModern) {
		if (palette.effectLevel == VisualEffectLevel.LIGHT) palette.primary else accent
	} else {
		accent
	}
	val statusLabel = stringResource(R.string.status)
	val releaseLabel = if (showActiveRelease) stringResource(R.string.details_release_active) else null
	val accessibleSummary = "$statusLabel: $status" + (releaseLabel?.let { ", $it" } ?: "")
	val cardModifier = if (iconOnly) modifier.semantics(mergeDescendants = true) {
		contentDescription = accessibleSummary
	} else modifier
	val shape = RoundedCornerShape(if (palette.isModern) MiyorareVisualTokens.RADIUS_CONTROL_DP.dp else 18.dp)
	val statusContent: @Composable () -> Unit = {
		Row(
			modifier = Modifier.padding(
				horizontal = if (palette.isModern) 11.dp else 10.dp,
				vertical = if (palette.isModern) 9.dp else 8.dp,
			),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(if (palette.isModern) 9.dp else 8.dp),
		) {
			val iconShape = RoundedCornerShape(50)
			if (palette.isModern) {
				val iconBorder = Brush.horizontalGradient(
					0f to statusColor.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.98f else 0.72f),
					1f to palette.secondary.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.58f else 0.34f),
				)
				Box(
					modifier = Modifier
						.size(40.dp)
						.testTag("hero-status-icon")
						.shadow(
							elevation = if (palette.effectLevel == VisualEffectLevel.FULL) 5.dp else 2.dp,
							shape = iconShape,
							clip = false,
							ambientColor = statusColor.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.34f else 0.16f),
							spotColor = palette.secondary.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.52f else 0.20f),
						)
						.clip(iconShape)
						.background(
							Brush.radialGradient(
								0f to statusColor.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.24f else 0.14f),
								1f to lerp(MaterialTheme.colorScheme.surfaceContainerHigh, statusColor, 0.08f).copy(alpha = 0.78f),
							),
						)
						.border(BorderStroke(1.dp, iconBorder), iconShape),
					contentAlignment = Alignment.Center,
				) {
					Icon(
						painter = painterResource(if (showActiveRelease) R.drawable.ic_infinity else R.drawable.ic_timelapse),
						contentDescription = null,
						tint = statusColor,
						modifier = Modifier.size(22.dp),
					)
				}
			} else {
				Surface(
					shape = iconShape,
					color = statusColor.copy(alpha = 0.11f),
					border = BorderStroke(1.dp, statusColor.copy(alpha = 0.66f)),
					modifier = Modifier.size(40.dp).testTag("hero-status-icon"),
				) {
					Box(contentAlignment = Alignment.Center) {
						Icon(
							painter = painterResource(if (showActiveRelease) R.drawable.ic_infinity else R.drawable.ic_timelapse),
							contentDescription = null,
							tint = statusColor,
							modifier = Modifier.size(22.dp),
						)
					}
				}
			}
			if (!iconOnly) Column(modifier = Modifier.weight(1f)) {
				Text(
					text = stringResource(R.string.status),
					style = MaterialTheme.typography.labelSmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (palette.isModern) 0.90f else 1f),
				)
				Text(
					text = status,
					style = MaterialTheme.typography.titleSmall,
					fontWeight = FontWeight.SemiBold,
					color = MaterialTheme.colorScheme.onSurface,
					modifier = Modifier.fillMaxWidth(),
				)
				if (showActiveRelease) {
					Spacer(Modifier.height(2.dp))
					Text(
						text = stringResource(R.string.details_release_active),
						style = MaterialTheme.typography.labelSmall,
						color = statusColor,
						modifier = Modifier.fillMaxWidth(),
					)
				}
			}
		}
	}

	if (!palette.isModern || LocalMangaDetailsMaterial.current != null) {
		DetailsMaterialSurface(
			role = DetailsMaterialRole.METADATA,
			shape = shape,
			color = MaterialTheme.colorScheme.surfaceContainerHigh,
			border = BorderStroke(0.9.dp, accent.copy(alpha = 0.34f)),
			tonalElevation = 0.dp,
			shadowElevation = 0.dp,
			modifier = cardModifier,
		) {
			statusContent()
		}
		return
	}

	val neutralTarget = if (MaterialTheme.colorScheme.background.luminanceIsLight()) Color.White else Color.Black
	val neutralBase = lerp(MaterialTheme.colorScheme.surfaceContainerHigh, neutralTarget, 0.12f)
	val activeBase = lerp(
		neutralBase,
		statusColor,
		when (palette.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.035f
			VisualEffectLevel.BALANCED -> 0.090f
			VisualEffectLevel.FULL -> 0.165f
		},
	)
	val glowElevation = when (palette.effectLevel) {
		VisualEffectLevel.LIGHT -> 0.dp
		VisualEffectLevel.BALANCED -> 5.dp
		VisualEffectLevel.FULL -> 11.dp
	}
	val baseBrush = Brush.horizontalGradient(
		0f to lerp(activeBase, statusColor, if (palette.effectLevel == VisualEffectLevel.FULL) 0.075f else 0.035f).copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.78f
				VisualEffectLevel.BALANCED -> 0.86f
				VisualEffectLevel.FULL -> 0.93f
			},
		),
		0.55f to activeBase.copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.76f
				VisualEffectLevel.BALANCED -> 0.84f
				VisualEffectLevel.FULL -> 0.91f
			},
		),
		1f to lerp(activeBase, palette.secondary, if (palette.effectLevel == VisualEffectLevel.FULL) 0.12f else 0.055f).copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.78f
				VisualEffectLevel.BALANCED -> 0.86f
				VisualEffectLevel.FULL -> 0.93f
			},
		),
	)
	val innerSheen = Brush.verticalGradient(
		0f to Color.White.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.060f else 0.030f),
		0.36f to Color.Transparent,
		1f to statusColor.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.060f else 0.025f),
	)
	val edgeBrush = Brush.horizontalGradient(
		0f to statusColor.copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.32f
				VisualEffectLevel.BALANCED -> 0.58f
				VisualEffectLevel.FULL -> 0.88f
			},
		),
		0.42f to palette.borderHighlight.copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.20f
				VisualEffectLevel.BALANCED -> 0.32f
				VisualEffectLevel.FULL -> 0.44f
			},
		),
		1f to palette.secondary.copy(
			alpha = when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 0.24f
				VisualEffectLevel.BALANCED -> 0.46f
				VisualEffectLevel.FULL -> 0.72f
			},
		),
	)

	Box(
		modifier = cardModifier
			.shadow(
				elevation = glowElevation,
				shape = shape,
				clip = false,
				ambientColor = statusColor.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.46f else 0.20f),
				spotColor = palette.secondary.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.76f else 0.31f),
			)
			.clip(shape)
			.background(baseBrush)
			.background(innerSheen)
			.border(
				BorderStroke(if (palette.effectLevel == VisualEffectLevel.FULL) 1.1.dp else 0.8.dp, edgeBrush),
				shape,
			),
	) {
		statusContent()
	}
}

@Composable
private fun CreatorMetaText(
	centered: Boolean,
	manga: Manga,
	details: MangaDetails?,
	accent: Color,
	actions: DetailsExpressiveActions,
	compactExpanded: Boolean = false,
	onOverflowChanged: (Boolean) -> Unit = {},
) {
	val authors = manga.authors
		.map { it.trim() }
		.filter { it.isNotEmpty() }
		.distinct()
	val artist = details?.artist?.trim()?.takeIf { it.isNotEmpty() }
	val artistMatchesAuthor = artist != null && authors.any { it.equals(artist, ignoreCase = true) }
	val creatorText = when {
		authors.isNotEmpty() && artistMatchesAuthor ->
			stringResource(R.string.details_creator_story_art, authors.joinToString(", "))
		authors.isNotEmpty() && artist != null ->
			stringResource(R.string.details_creator_split, authors.joinToString(", "), artist)
		authors.isNotEmpty() -> authors.joinToString(", ")
		artist != null -> stringResource(R.string.details_creator_art, artist)
		else -> null
	}
	val clickTarget = authors.firstOrNull() ?: artist
	if (creatorText == null || clickTarget == null) {
		if (!centered && !compactExpanded) {
			val creatorLineHeight = with(LocalDensity.current) { MaterialTheme.typography.labelLarge.lineHeight.toDp() }
			Spacer(Modifier.height(5.dp + creatorLineHeight))
		}
		return
	}

	Spacer(Modifier.height(5.dp))
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.clickable { actions.onAuthorClick(clickTarget) },
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = if (centered) Arrangement.Center else Arrangement.Start,
	) {
		if (centered) {
			Text(
				text = creatorText,
				style = MaterialTheme.typography.labelLarge,
				fontWeight = FontWeight.Medium,
				color = accent,
				textAlign = androidx.compose.ui.text.style.TextAlign.Center,
				maxLines = 2,
				overflow = TextOverflow.Ellipsis,
			)
		} else {
			Text(
				text = creatorText,
				style = MaterialTheme.typography.labelLarge,
				fontWeight = FontWeight.Medium,
				color = accent,
				maxLines = if (compactExpanded) Int.MAX_VALUE else 1,
				overflow = TextOverflow.Ellipsis,
				onTextLayout = { if (!compactExpanded) onOverflowChanged(it.hasVisualOverflow) },
				modifier = Modifier.weight(1f),
			)
		}
		Spacer(Modifier.width(6.dp))
		Icon(
			painter = painterResource(R.drawable.ic_chevron_right),
			contentDescription = null,
			tint = accent,
			modifier = Modifier.size(16.dp),
		)
	}
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PrimaryDetailsActions(
	favouriteLabel: String,
	isFavourite: Boolean,
	historyInfo: HistoryInfo,
	isLoading: Boolean,
	accent: Color,
	onFavouriteClick: () -> Unit,
	onFavouriteLongClick: () -> Unit,
	onReadClick: () -> Unit,
) {
	val palette = LocalMiyorareVisualPalette.current
	val material = LocalMangaDetailsMaterial.current
	val isChaptersLoading = isLoading && (historyInfo.totalChapters <= 0 || historyInfo.isChapterMissing)
	val readEnabled = !isChaptersLoading && historyInfo.isValid
	val readLabel = when {
		isChaptersLoading -> stringResource(R.string.loading_)
		historyInfo.canContinue -> stringResource(R.string._continue)
		else -> stringResource(R.string.read)
	}
	val readContainer = if (readEnabled) accent else accent.copy(alpha = 0.38f)
	val readContent = material?.onAccent ?: if (palette.isModern) {
		palette.onButton
	} else if (accent.luminanceIsLight()) {
		Color.Black
	} else {
		Color.White
	}
	val defaultShape = RoundedCornerShape(MiyorareVisualTokens.RADIUS_CONTROL_DP.dp)
	val controlShape = material?.shape(defaultShape) ?: defaultShape
	val readGradientAlpha = if (!readEnabled) {
		0.52f
	} else {
		when (palette.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.88f
			VisualEffectLevel.BALANCED -> 0.97f
			VisualEffectLevel.FULL -> 1f
		}
	}

	Row(
		modifier = Modifier
			.fillMaxWidth()
			.padding(horizontal = SCREEN_PADDING),
		horizontalArrangement = Arrangement.spacedBy(10.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		DetailsMaterialSurface(
			role = DetailsMaterialRole.CONTROL,
			highlighted = isFavourite,
			shape = controlShape,
			color = if (palette.isModern) {
				if (isFavourite) {
					palette.selectedSurface.copy(
						alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.76f else 0.64f,
					)
				} else {
					lerp(MaterialTheme.colorScheme.surfaceContainer, Color.Black, 0.16f).copy(
						alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.72f else 0.68f,
					)
				}
			} else if (isFavourite) {
				accent.copy(alpha = 0.20f)
			} else {
				MaterialTheme.colorScheme.surfaceContainerHigh
			},
			border = if (palette.isModern) {
				BorderStroke(
					1.dp,
					accent.copy(
						alpha = if (palette.effectLevel == VisualEffectLevel.FULL) {
							if (isFavourite) 0.72f else 0.52f
						} else {
							if (isFavourite) 0.60f else 0.42f
						},
					),
				)
			} else {
				null
			},
			tonalElevation = 0.dp,
			shadowElevation = if (palette.isModern && palette.effectLevel == VisualEffectLevel.FULL && isFavourite) 1.dp else 0.dp,
			modifier = Modifier
				.weight(0.5f)
				.height(52.dp)
				.combinedClickable(
					onClick = onFavouriteClick,
					onLongClick = onFavouriteLongClick,
				),
		) {
			Row(
				modifier = Modifier.padding(horizontal = 14.dp),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.Center,
			) {
				Icon(
					painter = painterResource(if (isFavourite) R.drawable.ic_heart else R.drawable.ic_heart_outline),
					contentDescription = null,
					tint = accent,
					modifier = Modifier.size(20.dp),
				)
				Spacer(Modifier.width(8.dp))
				Text(
					text = favouriteLabel,
					style = MaterialTheme.typography.labelLarge,
					fontWeight = FontWeight.SemiBold,
					color = MaterialTheme.colorScheme.onSurface,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
			}
		}

		val readShadow = if (material == null && palette.isModern && readEnabled) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> 2.dp
				VisualEffectLevel.BALANCED -> 7.dp
				VisualEffectLevel.FULL -> 18.dp
			}
		} else {
			0.dp
		}
		val readBrush = if (material != null) {
			Brush.horizontalGradient(listOf(readContainer, readContainer))
		} else if (palette.isModern) {
			when (palette.effectLevel) {
				VisualEffectLevel.LIGHT -> Brush.horizontalGradient(
					0f to palette.primary.copy(alpha = readGradientAlpha),
					1f to lerp(palette.primary, palette.secondary, 0.18f).copy(alpha = readGradientAlpha),
				)
				VisualEffectLevel.BALANCED -> Brush.horizontalGradient(
					0f to palette.primary.copy(alpha = readGradientAlpha),
					0.62f to lerp(palette.primary, palette.secondary, 0.28f).copy(alpha = readGradientAlpha),
					1f to lerp(palette.primary, palette.secondary, 0.48f).copy(alpha = readGradientAlpha),
				)
				VisualEffectLevel.FULL -> Brush.horizontalGradient(
					0f to lerp(palette.primary, accent, 0.72f),
					0.48f to lerp(accent, Color.White, 0.08f),
					1f to lerp(palette.secondary, Color.White, 0.10f),
				)
			}
		} else {
			Brush.linearGradient(listOf(readContainer, readContainer))
		}
		Box(
			modifier = Modifier
				.weight(0.5f)
				.height(52.dp)
				.shadow(
					elevation = readShadow,
					shape = controlShape,
					clip = false,
					ambientColor = if (palette.isModern) {
						accent.copy(alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.66f else 0.36f)
					} else {
						Color.Transparent
					},
					spotColor = if (palette.isModern) {
						lerp(accent, palette.secondary, 0.35f).copy(
							alpha = if (palette.effectLevel == VisualEffectLevel.FULL) 0.92f else 0.58f,
						)
					} else {
						Color.Transparent
					},
				)
				.clip(controlShape)
				.background(readBrush)
				.detailsMaterialDecoration(material, role = DetailsMaterialRole.CONTROL)
				.border(
					if (palette.isModern) 1.dp else 0.dp,
					if (palette.isModern) {
						lerp(palette.primary, palette.secondary, 0.18f).copy(
							alpha = when (palette.effectLevel) {
								VisualEffectLevel.LIGHT -> 0.50f
								VisualEffectLevel.BALANCED -> 0.72f
								VisualEffectLevel.FULL -> 0.88f
							},
						)
					} else {
						Color.Transparent
					},
					controlShape,
				)
				.clickable(enabled = readEnabled, onClick = onReadClick),
			contentAlignment = Alignment.Center,
		) {
			Row(
				modifier = Modifier.padding(horizontal = 16.dp),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.Center,
			) {
				Icon(
					painter = painterResource(R.drawable.ic_play),
					contentDescription = null,
					tint = readContent.copy(alpha = if (readEnabled) 1f else 0.72f),
					modifier = Modifier.size(22.dp),
				)
				Spacer(Modifier.width(8.dp))
				Text(
					text = readLabel,
					style = MaterialTheme.typography.titleSmall,
					fontWeight = FontWeight.Bold,
					color = readContent.copy(alpha = if (readEnabled) 1f else 0.72f),
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
			}
		}
	}
}

@Composable
internal fun ChapterHeaderTitle(
	title: String,
	prediction: NextChapterReleasePrediction?,
	modifier: Modifier = Modifier,
	onPredictionClick: () -> Unit = {},
) {
	val titleStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
	val secondaryStyle = MaterialTheme.typography.bodySmall
	val measurer = rememberTextMeasurer()
	val density = LocalDensity.current
	val days = prediction?.daysUntilNext ?: 0L
	val label = when (prediction?.state) {
		null -> stringResource(R.string.unknown)
		org.koitharu.kotatsu.details.domain.NextChapterReleaseState.OVERDUE_GRACE -> stringResource(R.string.chapter_release_expected_overdue)
		org.koitharu.kotatsu.details.domain.NextChapterReleaseState.EXPECTED_TODAY -> stringResource(R.string.chapter_release_expected_today)
		org.koitharu.kotatsu.details.domain.NextChapterReleaseState.UPCOMING -> when {
			days >= 14L -> stringResource(R.string.chapter_release_expected_weeks, (days + 3L) / 7L)
			else -> stringResource(R.string.chapter_release_expected_days, days)
		}
	}
	val description = when (prediction?.state) {
		null -> stringResource(R.string.unknown)
		org.koitharu.kotatsu.details.domain.NextChapterReleaseState.OVERDUE_GRACE -> stringResource(R.string.chapter_release_accessibility_overdue)
		org.koitharu.kotatsu.details.domain.NextChapterReleaseState.EXPECTED_TODAY -> stringResource(R.string.chapter_release_accessibility_today)
		org.koitharu.kotatsu.details.domain.NextChapterReleaseState.UPCOMING -> pluralStringResource(R.plurals.chapter_release_accessibility_days, days.toInt(), days)
	}
	BoxWithConstraints(modifier) {
		val titleWidth = measurer.measure(title, titleStyle, maxLines = 1).size.width
		val calendarWidth = measurer.measure(label, secondaryStyle, maxLines = 1).size.width +
			measurer.measure(" · ", secondaryStyle, maxLines = 1).size.width +
			with(density) { 20.dp.roundToPx() }
		val inline = titleWidth + calendarWidth <= constraints.maxWidth
		val count: @Composable () -> Unit = {
			Text(
				text = title,
				style = titleStyle,
				color = MaterialTheme.colorScheme.onSurface,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
			)
		}
		if (inline) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				count()
				ChapterReleaseCalendarAction(label, description, inline = true, onOpenCalendar = onPredictionClick)
			}
		} else {
			Column {
				count()
				ChapterReleaseCalendarAction(label, description, inline = false, onOpenCalendar = onPredictionClick)
			}
		}
	}
}

@Composable
private fun ChapterReleaseCalendarAction(label: String, description: String, inline: Boolean, onOpenCalendar: () -> Unit) {
	val secondaryStyle = MaterialTheme.typography.bodySmall
	val openCalendarLabel = stringResource(R.string.release_calendar_title)
	val lightSurface = MaterialTheme.colorScheme.surface.luminance() >= 0.5f
	val predictionBrush = remember(lightSurface) {
		Brush.horizontalGradient(
			if (lightSurface) listOf(
				Color(0xFFB71C47), Color(0xFFA34800), Color(0xFF806000),
				Color(0xFF237A3B), Color(0xFF006DA8), Color(0xFF7541B8),
			) else listOf(
				Color(0xFFFF6B85), Color(0xFFFFB454), Color(0xFFFFE66D),
				Color(0xFF7DE089), Color(0xFF6AD6F4), Color(0xFFC4A1FF),
			),
		)
	}
	Row(
		verticalAlignment = Alignment.CenterVertically,
		modifier = Modifier.clickable(onClick = onOpenCalendar).clearAndSetSemantics {
			contentDescription = description
			role = Role.Button
			onClick(label = openCalendarLabel) { onOpenCalendar(); true }
		},
	) {
		if (inline) Text(" · ", style = secondaryStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
		Icon(
			painter = painterResource(R.drawable.ic_timer),
			contentDescription = null,
			tint = MaterialTheme.colorScheme.onSurfaceVariant,
			modifier = Modifier.size(16.dp),
		)
		Spacer(Modifier.width(4.dp))
		Text(label, style = secondaryStyle.copy(brush = predictionBrush))
	}
}

@Composable
internal fun InlineChapterHeader(
	visibleCount: Int,
	totalCount: Int,
	isFilterActive: Boolean,
	accent: Color,
	onFilter: () -> Unit,
	onSort: () -> Unit,
	onDisplay: () -> Unit,
	onManage: () -> Unit,
	onSetDefault: () -> Unit,
	onReset: () -> Unit,
	expanded: Boolean,
	onToggleExpanded: () -> Unit,
	prediction: NextChapterReleasePrediction? = null,
	onPredictionClick: () -> Unit = {},
	onSearchNotes: () -> Unit = {},
) {
	val palette = LocalMiyorareVisualPalette.current
	var moreExpanded by remember { mutableStateOf(false) }
	val safeTotal = totalCount.coerceAtLeast(visibleCount)
	val title = if (isFilterActive && safeTotal > 0 && visibleCount != safeTotal) {
		stringResource(R.string.chapter_options_visible_count, visibleCount, safeTotal)
	} else {
		pluralStringResource(R.plurals.chapters, safeTotal, safeTotal)
	}
	val toolbarAccent = accent
	val manageSurface = LocalMangaDetailsMaterial.current?.takeIf {
		when (it.style) {
			MangaDetailsVisualStyle.AURORA, MangaDetailsVisualStyle.BLOOM,
			MangaDetailsVisualStyle.CINEMATIC, MangaDetailsVisualStyle.NEXUS -> true
			else -> false
		}
	}
	val manageBackground = if (manageSurface == null) Modifier else
		Modifier.background(manageSurface.surface, RoundedCornerShape(8.dp))
	Spacer(Modifier.height(if (palette.isModern) 6.dp else 8.dp))
	Column(
		modifier = Modifier
			.fillMaxWidth()
			.padding(horizontal = SCREEN_PADDING),
	) {
		Row(
			modifier = Modifier.fillMaxWidth(),
			verticalAlignment = Alignment.CenterVertically,
		) {
			IconButton(onClick = onToggleExpanded) {
				Icon(
					painter = painterResource(R.drawable.ic_chevron_right),
					contentDescription = stringResource(if (expanded) R.string.collapse else R.string.expand),
					tint = MaterialTheme.colorScheme.onSurface,
					modifier = Modifier.rotate(if (expanded) 90f else 0f),
				)
			}
			ChapterHeaderTitle(title, prediction, Modifier.weight(1f), onPredictionClick)
			Text(
				text = stringResource(R.string.manage),
				color = toolbarAccent,
				fontWeight = FontWeight.SemiBold,
				maxLines = 1,
				modifier = manageBackground
					.clickable(onClick = onManage)
					.padding(horizontal = 4.dp, vertical = 6.dp),
			)
		}
		if (!expanded) return@Column
		if (palette.isModern) {
			Spacer(Modifier.height(2.dp))
			DetailsMaterialSurface(
				role = DetailsMaterialRole.CONTROL,
				shape = RoundedCornerShape(MiyorareVisualTokens.RADIUS_CONTROL_DP.dp),
				color = when (palette.effectLevel) {
					VisualEffectLevel.LIGHT -> MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.64f)
					VisualEffectLevel.BALANCED -> lerp(MaterialTheme.colorScheme.surfaceContainer, palette.primary, 0.025f).copy(alpha = 0.74f)
					VisualEffectLevel.FULL -> lerp(MaterialTheme.colorScheme.surfaceContainerHigh, palette.secondary, 0.030f).copy(alpha = 0.82f)
				},
				border = BorderStroke(
					if (palette.effectLevel == VisualEffectLevel.FULL) 1.dp else 0.75.dp,
					palette.borderHighlight.copy(
						alpha = when (palette.effectLevel) {
							VisualEffectLevel.LIGHT -> 0.14f
							VisualEffectLevel.BALANCED -> 0.28f
							VisualEffectLevel.FULL -> 0.36f
						},
					),
				),
				tonalElevation = 0.dp,
				shadowElevation = 0.dp,
				modifier = Modifier.fillMaxWidth(),
			) {
				Row(
					modifier = Modifier
						.fillMaxWidth()
						.height(48.dp),
					verticalAlignment = Alignment.CenterVertically,
				) {
					ChapterToolbarItem(
						iconRes = R.drawable.ic_filter_funnel,
						label = stringResource(R.string.chapter_options_filter),
						active = isFilterActive,
						color = toolbarAccent,
						onClick = onFilter,
						modifier = Modifier.weight(1f),
					)
					ChapterToolbarDivider()
					ChapterToolbarItem(
						iconRes = R.drawable.ic_sort,
						label = stringResource(R.string.chapter_options_sort),
						active = false,
						color = toolbarAccent,
						onClick = onSort,
						modifier = Modifier.weight(1f),
					)
					ChapterToolbarDivider()
					ChapterToolbarItem(
						iconRes = R.drawable.ic_grid,
						label = stringResource(R.string.chapter_options_display),
						active = false,
						color = toolbarAccent,
						onClick = onDisplay,
						modifier = Modifier.weight(1f),
					)
					ChapterToolbarDivider()
					Box(
						modifier = Modifier
							.fillMaxHeight()
							.width(48.dp),
						contentAlignment = Alignment.Center,
					) {
						IconButton(onClick = { moreExpanded = true }) {
							Icon(
								painter = painterResource(R.drawable.ic_more_vert),
								contentDescription = stringResource(R.string.more),
								tint = MaterialTheme.colorScheme.onSurfaceVariant,
							)
						}
						DropdownMenu(
							expanded = moreExpanded,
							onDismissRequest = { moreExpanded = false },
						) {
							DropdownMenuItem(
								text = { Text(stringResource(R.string.chapter_search_notes)) },
								leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
								onClick = {
									moreExpanded = false
									onSearchNotes()
								},
							)
							DropdownMenuItem(
								text = { Text(stringResource(R.string.manage)) },
								onClick = {
									moreExpanded = false
									onManage()
								},
							)
							DropdownMenuItem(
								text = { Text(stringResource(R.string.chapter_options_set_default)) },
								onClick = {
									moreExpanded = false
									onSetDefault()
								},
							)
							DropdownMenuItem(
								text = { Text(stringResource(R.string.reset)) },
								onClick = {
									moreExpanded = false
									onReset()
								},
							)
						}
					}
				}
			}
		} else {
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.End,
			) {
				TextButton(onClick = onFilter) {
					Icon(
						painter = painterResource(R.drawable.ic_filter_funnel),
						contentDescription = null,
						tint = if (isFilterActive) accent else MaterialTheme.colorScheme.onSurfaceVariant,
						modifier = Modifier.size(18.dp),
					)
					Spacer(Modifier.width(6.dp))
					Text(
						text = stringResource(R.string.chapter_options_filter_sort_display),
						color = if (isFilterActive) accent else MaterialTheme.colorScheme.onSurfaceVariant,
						fontWeight = FontWeight.SemiBold,
					)
				}
			}
		}
	}
}

@Composable
internal fun ChapterNoteSearch(query: String, onQueryChange: (String) -> Unit, onExit: () -> Unit) {
	OutlinedTextField(
		value = query,
		onValueChange = onQueryChange,
		label = { Text(stringResource(R.string.chapter_search_notes)) },
		leadingIcon = {
			IconButton(onClick = onExit) {
				Icon(
					painter = painterResource(R.drawable.ic_arrow_back),
					contentDescription = stringResource(R.string.chapter_search_notes_exit),
				)
			}
		},
		trailingIcon = {
			IconButton(onClick = { onQueryChange("") }) {
				Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.clear))
			}
		},
		singleLine = true,
		modifier = Modifier.fillMaxWidth().padding(horizontal = SCREEN_PADDING, vertical = 4.dp),
	)
}

@Composable
private fun ChapterToolbarItem(
	@androidx.annotation.DrawableRes iconRes: Int,
	label: String,
	active: Boolean,
	color: Color,
	onClick: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val contentColor = if (active) color else MaterialTheme.colorScheme.onSurfaceVariant
	Row(
		modifier = modifier
			.fillMaxHeight()
			.clickable(onClick = onClick)
			.padding(horizontal = 4.dp),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.Center,
	) {
		Icon(
			painter = painterResource(iconRes),
			contentDescription = null,
			tint = contentColor,
			modifier = Modifier.size(18.dp),
		)
		Spacer(Modifier.width(6.dp))
		Text(
			text = label,
			style = MaterialTheme.typography.labelMedium,
			fontWeight = FontWeight.Medium,
			color = contentColor,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
	}
}

@Composable
private fun ChapterToolbarDivider() {
	Box(
		modifier = Modifier
			.width(1.dp)
			.height(26.dp)
			.background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.48f)),
	)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun InlineChapterCard(
	item: ChapterListItem,
	visualEffectLevel: VisualEffectLevel,
	accent: Color,
	onClick: () -> Unit,
	onLongClick: () -> Unit = {},
	isSelectionMode: Boolean = false,
	isSelected: Boolean = false,
	onDownloadClick: () -> Unit,
	onManageClick: () -> Unit,
	onPersonalClick: () -> Unit,
	onNoteClick: () -> Unit,
	canAnimateTitle: () -> Boolean = { false },
	hasExhentaiPresence: Boolean = false,
) {
	val context = LocalContext.current
	val palette = LocalMiyorareVisualPalette.current
	var showDownloadMenu by remember(item.chapter.id, item.chapter.url) { mutableStateOf(false) }
	val container = if (palette.isModern) {
		when (visualEffectLevel) {
			VisualEffectLevel.LIGHT -> MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.64f)
			VisualEffectLevel.BALANCED -> MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.74f)
			VisualEffectLevel.FULL -> lerp(MaterialTheme.colorScheme.surfaceContainerHigh, palette.secondary, 0.020f).copy(alpha = 0.80f)
		}
	} else {
		when (visualEffectLevel) {
			VisualEffectLevel.LIGHT -> MaterialTheme.colorScheme.surfaceContainerLow
			VisualEffectLevel.BALANCED -> MaterialTheme.colorScheme.surfaceContainer
			VisualEffectLevel.FULL -> MaterialTheme.colorScheme.surfaceContainerHigh
		}
	}
	val rowColor = if (isSelected) {
		accent.copy(alpha = 0.20f)
	} else if (item.isCurrent) {
		if (palette.isModern) {
			palette.selectedSurface.copy(
				alpha = when (visualEffectLevel) {
					VisualEffectLevel.LIGHT -> 0.54f
					VisualEffectLevel.BALANCED -> 0.64f
					VisualEffectLevel.FULL -> 0.80f
				},
			)
		} else {
			accent.copy(alpha = if (visualEffectLevel == VisualEffectLevel.LIGHT) 0.10f else 0.16f)
		}
	} else {
		container
	}
	val mainColor = if (item.isUnread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
	val secondaryColor = if (item.isUnread) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline
	val border = if (isSelected) {
		BorderStroke(2.dp, accent)
	} else if (palette.isModern) {
		BorderStroke(
			if (item.isCurrent) 1.dp else if (visualEffectLevel == VisualEffectLevel.FULL) 0.75.dp else 0.5.dp,
			palette.borderHighlight.copy(
				alpha = if (item.isCurrent) {
					when (visualEffectLevel) {
						VisualEffectLevel.LIGHT -> 0.40f
						VisualEffectLevel.BALANCED -> 0.58f
						VisualEffectLevel.FULL -> 0.88f
					}
				} else {
					when (visualEffectLevel) {
						VisualEffectLevel.LIGHT -> 0.14f
						VisualEffectLevel.BALANCED -> 0.24f
						VisualEffectLevel.FULL -> 0.32f
					}
				},
			),
		)
	} else if (visualEffectLevel == VisualEffectLevel.FULL) {
		BorderStroke(1.dp, accent.copy(alpha = 0.14f))
	} else {
		null
	}

	DetailsMaterialSurface(
		role = DetailsMaterialRole.CHAPTER,
		highlighted = isSelected || item.isCurrent,
		shape = RoundedCornerShape(MiyorareVisualTokens.RADIUS_CARD_DP.dp),
		color = rowColor,
		border = border,
		tonalElevation = if (palette.isModern) {
			0.dp
		} else {
			when (visualEffectLevel) {
				VisualEffectLevel.LIGHT -> 0.dp
				VisualEffectLevel.BALANCED -> 1.dp
				VisualEffectLevel.FULL -> 2.dp
			}
		},
		shadowElevation = if (palette.isModern) 0.dp else if (visualEffectLevel == VisualEffectLevel.FULL) 1.dp else 0.dp,
		modifier = Modifier
			.fillMaxWidth()
			.padding(horizontal = SCREEN_PADDING, vertical = if (palette.isModern) 2.dp else 4.dp)
			.then(if (isSelectionMode) Modifier.semantics { selected = isSelected } else Modifier)
			.combinedClickable(onClick = onClick, onLongClick = onLongClick),
	) {
		Row(
			modifier = Modifier.padding(
				start = if (palette.isModern) 12.dp else 14.dp,
				end = if (palette.isModern) 4.dp else 6.dp,
				top = if (palette.isModern) 8.dp else 11.dp,
				bottom = if (palette.isModern) 8.dp else 11.dp,
			),
			verticalAlignment = Alignment.CenterVertically,
		) {
			if (item.isCurrent) {
				Box(
					modifier = Modifier
						.width(if (palette.isModern) 3.dp else 4.dp)
						.height(if (palette.isModern) 32.dp else 36.dp)
						.background(
							if (palette.isModern && visualEffectLevel == VisualEffectLevel.FULL) {
								lerp(palette.primary, palette.secondary, 0.22f)
							} else if (palette.isModern) {
								palette.primary
							} else {
								accent
							},
							RoundedCornerShape(50),
						),
				)
				Spacer(Modifier.width(if (palette.isModern) 8.dp else 10.dp))
			}

			Icon(
				painter = painterResource(if (item.isUnread) R.drawable.ic_eye_off else R.drawable.ic_eye_check),
				contentDescription = stringResource(if (item.isUnread) R.string.unread else R.string.read),
				tint = if (item.isUnread) accent else secondaryColor,
				modifier = Modifier.size(if (palette.isModern) 16.dp else 18.dp),
			)
			Spacer(Modifier.width(8.dp))

			Column(modifier = Modifier.weight(1f)) {
				Row(verticalAlignment = Alignment.CenterVertically) {
					PanningChapterTitle(
						text = item.getTitle(context.resources),
						style = MaterialTheme.typography.bodyMedium,
						fontWeight = when {
							item.isCurrent -> FontWeight.Bold
							palette.isModern && item.isUnread -> FontWeight.SemiBold
							else -> FontWeight.Medium
						},
						color = mainColor,
						canAnimate = canAnimateTitle,
						modifier = Modifier.weight(1f, fill = false),
					)
					if (item.isNew && item.isUnread) {
						Spacer(Modifier.width(6.dp))
						Icon(
							painter = painterResource(R.drawable.ic_new),
							contentDescription = null,
							tint = if (palette.isModern) palette.primary else accent,
							modifier = Modifier.size(if (palette.isModern) 15.dp else 16.dp),
						)
					}
				}
				item.getDescription(context.resources).takeIf { it.isNotBlank() }?.let { description ->
					Spacer(Modifier.height(if (palette.isModern) 2.dp else 3.dp))
					Text(
						text = description,
						style = MaterialTheme.typography.bodySmall,
						color = secondaryColor,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
				}
			}

			if (isSelectionMode) {
				Icon(
					painter = painterResource(if (isSelected) R.drawable.ic_check else R.drawable.ic_select_group),
					contentDescription = null,
					tint = if (isSelected) accent else secondaryColor,
					modifier = Modifier.padding(horizontal = 12.dp).size(22.dp),
				)
			} else {
				val personal = item.personalMetadata.presentation(context.resources.configuration.locales[0])
				if (personal.hasNote) {
					IconButton(onClick = onNoteClick) {
						Icon(
							painter = painterResource(R.drawable.ic_export_notes),
							contentDescription = stringResource(R.string.chapter_personal_view_note),
							tint = accent,
							modifier = Modifier.size(16.dp),
						)
					}
				}
				val ratingDescription = item.personalMetadata.rating?.let {
					stringResource(R.string.chapter_personal_rating_value, it)
				} ?: stringResource(R.string.chapter_personal_unrated)
				if (item.ratingsAllowed) IconButton(
					onClick = onPersonalClick,
					modifier = Modifier.semantics {
						selected = personal.isRated
						stateDescription = ratingDescription
					},
				) {
					Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
						personal.ratingText?.let { rating ->
							Text(rating, style = MaterialTheme.typography.bodySmall, color = accent, maxLines = 1)
						}
						Icon(
							painter = painterResource(R.drawable.ic_star_rate),
							contentDescription = stringResource(R.string.chapter_personal_edit),
							tint = if (personal.isRated) accent else secondaryColor,
							modifier = Modifier.size(20.dp),
						)
					}
				}
				else if (item.notesAllowed) IconButton(onClick = onPersonalClick) {
					Icon(
						painter = painterResource(R.drawable.ic_export_notes),
						contentDescription = stringResource(R.string.chapter_personal_note),
						tint = secondaryColor,
						modifier = Modifier.size(20.dp),
					)
				}
				if (item.isBookmarked) {
					Icon(
						painter = painterResource(R.drawable.ic_bookmark),
						contentDescription = null,
						tint = if (palette.isModern) palette.primary else accent,
						modifier = Modifier
							.padding(horizontal = 4.dp)
							.size(if (palette.isModern) 18.dp else 19.dp),
					)
				}

				when {
					item.isDownloaded -> IconButton(onClick = onManageClick) {
						Icon(
							painter = painterResource(R.drawable.ic_eye_check),
							contentDescription = null,
							tint = if (palette.isModern) palette.primary else accent,
							modifier = Modifier.size(if (palette.isModern) 22.dp else 24.dp),
						)
					}
					hasExhentaiPresence -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
						Icon(
							painter = painterResource(R.drawable.ic_eye_check),
							contentDescription = stringResource(R.string.downloaded),
							tint = if (palette.isModern) palette.primary else accent,
							modifier = Modifier.size(if (palette.isModern) 22.dp else 24.dp),
						)
					}
					!item.canDownload -> Unit
					item.isDownloading -> Box {
						Box(
							modifier = Modifier
								.size(48.dp)
								.clickable { showDownloadMenu = true },
							contentAlignment = Alignment.Center,
						) {
							CircularProgressIndicator(
								modifier = Modifier.size(if (palette.isModern) 18.dp else 20.dp),
								strokeWidth = 2.dp,
								color = if (palette.isModern) palette.primary else accent,
							)
						}
						DropdownMenu(
							expanded = showDownloadMenu,
							onDismissRequest = { showDownloadMenu = false },
						) {
							DropdownMenuItem(
								text = { Text(stringResource(R.string.chapter_download_start_now)) },
								onClick = {
									showDownloadMenu = false
									onDownloadClick()
								},
							)
							DropdownMenuItem(
								text = { Text(stringResource(android.R.string.cancel)) },
								onClick = { showDownloadMenu = false },
							)
						}
					}
					else -> IconButton(onClick = onDownloadClick) {
						Icon(
							painter = painterResource(R.drawable.ic_save),
							contentDescription = stringResource(R.string.download),
							tint = if (palette.isModern) {
								MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.86f)
							} else {
								MaterialTheme.colorScheme.onSurfaceVariant
							},
							modifier = Modifier.size(if (palette.isModern) 22.dp else 24.dp),
						)
					}
				}
			}
		}
	}
}
