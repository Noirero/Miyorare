package org.koitharu.kotatsu.main.ui.nav

import androidx.compose.runtime.mutableStateMapOf
import org.koitharu.kotatsu.core.prefs.SurfacePart
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import org.koitharu.kotatsu.core.ui.NavigationArtwork
import org.koitharu.kotatsu.core.util.ext.findActivity
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.core.ui.SurfaceMaterial
import org.koitharu.kotatsu.core.ui.rememberSurface
import org.koitharu.kotatsu.core.ui.styledSurface
import android.content.res.ColorStateList
import android.graphics.PorterDuff
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.ColorUtils
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.ui.MiyorareFavouritesVisualSpec
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.normalFavouritesLuminousAccent
import org.koitharu.kotatsu.core.ui.readableActionText
import org.koitharu.kotatsu.core.util.ext.HapticEffect
import org.koitharu.kotatsu.core.util.ext.getEnumValue
import org.koitharu.kotatsu.core.util.ext.rememberHapticEffect

data class FloatingNavBarItem(
	@IdRes val id: Int,
	val titleRes: Int,
	@DrawableRes val icon: Int,
	val badgeCount: Int = 0,
)

data class FloatingNavBarColors(
	val container: Int,
	val selectedContainer: Int,
	val selectedContent: Int,
	val unselectedContent: Int,
)

private val FloatSpec_Float = spring<Float>(dampingRatio = 0.9f, stiffness = 380f)
private val FloatSpec_Color = spring<Color>(dampingRatio = 0.9f, stiffness = 380f)
private val FloatSpec_Size = spring<IntSize>(dampingRatio = 0.9f, stiffness = 380f)

private const val LIGHT_NAV_BASE_ACCENT_MIX = 0.055f
private const val LIGHT_NAV_GLASS_ACCENT_MIX = 0.08f
private const val LIGHT_NAV_SELECTED_ACCENT_MIX = 0.16f
private const val LIGHT_NAV_INACTIVE_CONTENT_ALPHA = 0.82f
private const val LIGHT_NAV_BORDER_ALPHA = 0.56f
private const val LIGHT_NAV_OUTER_GLOW_ALPHA = 0.07f
private const val LIGHT_NAV_MID_GLOW_ALPHA = 0.11f
private const val LIGHT_NAV_NEAR_GLOW_ALPHA = 0.18f

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FloatingNavBar(
	items: List<FloatingNavBarItem>,
	selectedId: Int,
	showLabels: Boolean,
	colors: FloatingNavBarColors,
	onItemSelected: (Int) -> Unit,
	onItemReselected: (Int) -> Unit,
	modifier: Modifier = Modifier,
	onItemLongClick: (Int) -> Unit = {},
	showContinue: Boolean = false,
	continueOnLeft: Boolean = false,
	emphasizeFavourites: Boolean = false,
	onContinueClick: () -> Unit = {},
	onContinueLongClick: () -> Unit = {},
	previewId: Int? = null,
	indicatorMoving: Boolean = false,
	onTabBounds: (Int, Rect) -> Unit = { _, _ -> },
	motionDecoration: Modifier = Modifier,
	solidBackground: Boolean = false,
	normalModern: Boolean = false,
	labelsBelow: Boolean = false,
	reduceMotion: Boolean = false,
) {
	if (items.isEmpty()) return
	val context = LocalContext.current
	val cs = MaterialTheme.colorScheme
	val lightMode = cs.background.luminance() >= 0.5f
	val isMiyorareModern = remember(context) {
		PreferenceManager.getDefaultSharedPreferences(context).getEnumValue(
			MiyorareAppearance.KEY_DESIGN_STYLE,
			MiyorareDesignStyle.CLASSIC,
		) == MiyorareDesignStyle.MODERN
	}
	val blackCustomIdentity = remember(context, colors.container) {
		context.miyorareViewPaletteFromPreferences()?.customAccentIdentity?.takeIf { identity ->
			identity == Color.Black.toArgb()
		}
	}
	val tabAreas = remember { mutableStateMapOf<Int, Rect>() }
	val material = if (emphasizeFavourites) rememberSurface(SurfacePart.NAVIGATION) else null
	// The legacy solid switch belongs to the default bar. An explicit finish
	// owns its own opacity, including Raised, zero effect and economy mode.
	val artwork = rememberNavigationArtwork(material)
	val effectiveColors = if (material != null) {
		FloatingNavBarColors(material.fill, material.selection, material.selectedInk, material.ink)
	} else if (labelsBelow && blackCustomIdentity == null) {
		FloatingNavBarColors(
			cs.surface.toArgb(), cs.primaryContainer.toArgb(),
			cs.onPrimaryContainer.toArgb(), cs.onSurface.toArgb(),
		)
	} else if (isMiyorareModern) {
		val primary = cs.primary.toArgb()
		if (emphasizeFavourites && blackCustomIdentity != null) {
			FloatingNavBarColors(
				container = blackCustomIdentity,
				selectedContainer = blackCustomIdentity,
				selectedContent = Color.White.toArgb(),
				unselectedContent = ColorUtils.setAlphaComponent(
					Color.White.toArgb(),
					(MiyorareFavouritesVisualSpec.BOTTOM_NAV_INACTIVE_CONTENT_ALPHA * 255f).toInt(),
				),
			)
		} else if (emphasizeFavourites) {
			val luminousAccent = normalFavouritesLuminousAccent(primary, cs.secondary.toArgb())
			val darkNavyBase = if (lightMode) {
				ColorUtils.blendARGB(Color.White.toArgb(), luminousAccent, LIGHT_NAV_BASE_ACCENT_MIX)
			} else {
				ColorUtils.blendARGB(
					Color.Black.toArgb(),
					luminousAccent,
					0.30f,
				)
			}
			val glassBase = ColorUtils.blendARGB(
				darkNavyBase,
				luminousAccent,
				if (lightMode) LIGHT_NAV_GLASS_ACCENT_MIX else MiyorareFavouritesVisualSpec.BOTTOM_NAV_BASE_ACCENT_MIX,
			)
			val selectedBase = ColorUtils.blendARGB(
				darkNavyBase,
				luminousAccent,
				if (lightMode) LIGHT_NAV_SELECTED_ACCENT_MIX else MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_ACCENT_MIX,
			)
			FloatingNavBarColors(
				container = ColorUtils.setAlphaComponent(glassBase, MiyorareFavouritesVisualSpec.BOTTOM_NAV_CONTAINER_ALPHA),
				selectedContainer = ColorUtils.setAlphaComponent(selectedBase, MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_ALPHA),
				selectedContent = if (lightMode) luminousAccent else Color.White.toArgb(),
				unselectedContent = if (lightMode) {
					ColorUtils.setAlphaComponent(
						cs.onSurfaceVariant.toArgb(),
						(LIGHT_NAV_INACTIVE_CONTENT_ALPHA * 255f).toInt(),
					)
				} else {
					ColorUtils.setAlphaComponent(
						Color.White.toArgb(),
						(MiyorareFavouritesVisualSpec.BOTTOM_NAV_INACTIVE_CONTENT_ALPHA * 255f).toInt(),
					)
				},
			)
		} else {
			FloatingNavBarColors(
				container = ColorUtils.blendARGB(colors.container, primary, MiyorareVisualTokens.GLOW_ALPHA_LIGHT),
				selectedContainer = ColorUtils.blendARGB(
					colors.container,
					primary,
					MiyorareVisualTokens.ACTIVE_GRADIENT_MIX * 0.55f,
				),
				selectedContent = primary,
				unselectedContent = ColorUtils.blendARGB(colors.unselectedContent, cs.onSurface.toArgb(), 0.08f),
			)
		}
	} else {
		colors
	}
	// Only the stacked tabs use accent ink. Keep the separate book's original color pair.
	val accentTabs = labelsBelow && blackCustomIdentity == null
	val tabColors = if (accentTabs) remember(effectiveColors, cs) {
		effectiveColors.copy(
			selectedContainer = cs.primaryContainer.toArgb(),
			selectedContent = readableActionText(cs.primary.toArgb(), cs.onPrimaryContainer.toArgb(), cs.primaryContainer.toArgb()),
		)
	} else effectiveColors
	// Keep the whole selected gradient on the readable side of the checked container,
	// even when a bright wallpaper shows through the rest of the bar.
	val highlight = if (accentTabs) ColorUtils.blendARGB(
		cs.surface.toArgb(), tabColors.selectedContainer, MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_CENTER_ILLUMINATION_ALPHA,
	) else null
	val tabMaterial = if (highlight != null && material != null) remember(material, tabColors, highlight) {
		material.copy(selectedFace = tabColors.selectedContainer, selectedCrest = highlight, selectedInk = tabColors.selectedContent)
	} else material
	val barShape = if (isMiyorareModern) {
		RoundedCornerShape(
			if (emphasizeFavourites) MiyorareFavouritesVisualSpec.BOTTOM_NAV_RADIUS_DP.dp
			else MiyorareVisualTokens.RADIUS_SURFACE_DP.dp,
		)
	} else {
		RoundedCornerShape(50)
	}
	val barOutline = if (isMiyorareModern) {
		val borderBase = when {
			emphasizeFavourites && blackCustomIdentity != null -> blackCustomIdentity
			emphasizeFavourites -> ColorUtils.blendARGB(
				normalFavouritesLuminousAccent(cs.primary.toArgb(), cs.secondary.toArgb()),
				Color.White.toArgb(),
				0.28f,
			)
			else -> cs.primary.toArgb()
		}
		BorderStroke(
			1.dp,
			Color(
				ColorUtils.setAlphaComponent(
					borderBase,
					(
						when {
							emphasizeFavourites && lightMode -> LIGHT_NAV_BORDER_ALPHA
							emphasizeFavourites -> MiyorareFavouritesVisualSpec.BOTTOM_NAV_BORDER_ALPHA
							else -> MiyorareVisualTokens.BORDER_ALPHA_LIGHT
						}
					).times(255f).toInt().coerceIn(0, 255),
				),
			),
		)
	} else null
	val normalFavouritesGlassBrush = if (isMiyorareModern && emphasizeFavourites) {
		if (blackCustomIdentity != null) {
			Brush.linearGradient(
				listOf(
					Color(blackCustomIdentity),
					Color(blackCustomIdentity),
					Color(blackCustomIdentity),
				),
			)
		} else {
			val primary = normalFavouritesLuminousAccent(cs.primary.toArgb(), cs.secondary.toArgb())
			val darkNavyBase = if (lightMode) {
				ColorUtils.blendARGB(Color.White.toArgb(), primary, LIGHT_NAV_BASE_ACCENT_MIX)
			} else {
				ColorUtils.blendARGB(
					Color.Black.toArgb(),
					primary,
					0.30f,
				)
			}
			Brush.linearGradient(
				listOf(
					Color(
						ColorUtils.setAlphaComponent(
							ColorUtils.blendARGB(
								darkNavyBase,
								primary,
								MiyorareFavouritesVisualSpec.BOTTOM_NAV_GRADIENT_START_ACCENT_MIX,
							),
							MiyorareFavouritesVisualSpec.BOTTOM_NAV_GRADIENT_START_ALPHA,
						),
					),
					Color(
						ColorUtils.setAlphaComponent(
							ColorUtils.blendARGB(
								darkNavyBase,
								primary,
								MiyorareFavouritesVisualSpec.BOTTOM_NAV_GRADIENT_CENTER_ACCENT_MIX,
							),
							MiyorareFavouritesVisualSpec.BOTTOM_NAV_GRADIENT_CENTER_ALPHA,
						),
					),
					Color(
						ColorUtils.setAlphaComponent(
							ColorUtils.blendARGB(
								darkNavyBase,
								primary,
								MiyorareFavouritesVisualSpec.BOTTOM_NAV_GRADIENT_END_ACCENT_MIX,
							),
							MiyorareFavouritesVisualSpec.BOTTOM_NAV_GRADIENT_END_ALPHA,
						),
					),
				),
			)
		}
	} else {
		null
	}
	val haptic = rememberHapticEffect()
	val continueAction: @Composable () -> Unit = {
		AnimatedVisibility(
			visible = showContinue,
			enter = if (reduceMotion) EnterTransition.None else fadeIn(animationSpec = FloatSpec_Float) +
				expandHorizontally(animationSpec = FloatSpec_Size, expandFrom = Alignment.Start),
			exit = if (reduceMotion) ExitTransition.None else fadeOut(animationSpec = FloatSpec_Float) +
				shrinkHorizontally(animationSpec = FloatSpec_Size, shrinkTowards = Alignment.Start),
		) {
			FloatingContinueButton(
				artwork = artwork,
				material = material,
				colors = effectiveColors,
				isMiyorareModern = isMiyorareModern,
				onClick = {
					haptic(HapticEffect.CONFIRM)
					onContinueClick()
				},
				onLongClick = {
					haptic(HapticEffect.LONG_PRESS)
					onContinueLongClick()
				},
			)
		}
	}

	NavigationRow(modifier, normalModern, isMiyorareModern, items.size, showContinue, labelsBelow) { sideWeight ->
		if (continueOnLeft) continueAction()
		val normalFavouritesGlow = if (isMiyorareModern && emphasizeFavourites) {
			// Two low-alpha static halos create bloom without making the perimeter a thick solid line.
			val glowAccent = Color(
				blackCustomIdentity
					?: normalFavouritesLuminousAccent(cs.primary.toArgb(), cs.secondary.toArgb()),
			)
			Modifier.drawBehind {
				val radius = MiyorareFavouritesVisualSpec.BOTTOM_NAV_RADIUS_DP.dp.toPx()
				// One soft bloom complements the Surface border without drawing nested neon rails.
				drawRoundRect(
					color = glowAccent.copy(alpha = if (lightMode) LIGHT_NAV_OUTER_GLOW_ALPHA else MiyorareFavouritesVisualSpec.BOTTOM_NAV_OUTER_GLOW_ALPHA),
					cornerRadius = CornerRadius(radius, radius),
					style = Stroke(width = 6.dp.toPx()),
				)
			}
		} else {
			Modifier
		}
		NavigationMotionSurface(
			selection = { if (indicatorMoving) null else tabAreas[previewId ?: selectedId] },
			modifier = Modifier
				.then(if (material == null) normalFavouritesGlow else Modifier)
				.shadow(if (isMiyorareModern) if (emphasizeFavourites) 0.dp else 4.dp else 8.dp, barShape, clip = false)
				.then(if (normalModern) Modifier.weight(1f) else Modifier.wrapContentWidth()),
			shape = barShape,
			color = if (labelsBelow && !solidBackground) Color(effectiveColors.container).copy(alpha = .82f)
				else Color(navigationBackgroundColor(effectiveColors.container, normalFavouritesGlassBrush != null, solidBackground)),
			contentColor = cs.onSurface,
			border = barOutline,
			artwork = artwork,
			glass = if (labelsBelow) null else normalFavouritesGlassBrush,
			material = tabMaterial,
		) {
			Row(
				modifier = Modifier
					.heightIn(
						min = if (isMiyorareModern && emphasizeFavourites) {
							MiyorareFavouritesVisualSpec.BOTTOM_NAV_HEIGHT_DP.dp
						} else if (isMiyorareModern) {
							60.dp
						} else {
							64.dp
						},
					)
					.then(motionDecoration)
					.clip(barShape)
					.padding(
						horizontal = if (isMiyorareModern) 6.dp else 8.dp,
						vertical = if (isMiyorareModern) 6.dp else 8.dp,
					)
					.then(if (normalModern) Modifier else Modifier.animateContentSize(animationSpec = FloatSpec_Size)),
				horizontalArrangement = Arrangement.spacedBy(if (isMiyorareModern) 2.dp else 4.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				items.forEach { item ->
					// Reserve every destination before measuring text, even during a selection change.
					val slot = if (normalModern) {
						val weight by animateFloatAsState(
							if (!labelsBelow && showLabels && item.id == selectedId) sideWeight else 1f,
							if (reduceMotion) snap() else FloatSpec_Float, label = "navSlot",
						)
						Modifier.weight(weight)
					} else Modifier
					FloatingNavItem(
						material = tabMaterial,
						highlight = highlight,
						item = item,
						selected = item.id == (previewId ?: selectedId),
						showSelectionChrome = !indicatorMoving,
						layoutSelected = item.id == selectedId,
						hideLabel = previewId != null && previewId != selectedId,
						modifier = slot.onGloballyPositioned {
							val area = it.boundsInWindow()
							if (material != null) tabAreas[item.id] = area
							onTabBounds(item.id, area)
						},
						showLabel = showLabels,
						labelsBelow = labelsBelow,
						normalModern = normalModern,
						reduceMotion = reduceMotion,
						colors = tabColors,
						isMiyorareModern = isMiyorareModern,
						emphasizeFavourites = emphasizeFavourites,
						onClick = {
							if (item.id == selectedId) onItemReselected(item.id) else onItemSelected(item.id)
						},
						onLongClick = {
							haptic(HapticEffect.LONG_PRESS)
							onItemLongClick(item.id)
						},
					)
				}
			}
		}
		if (!continueOnLeft) continueAction()
	}
}

@Composable
private fun NavigationRow(
	modifier: Modifier,
	normalModern: Boolean,
	modern: Boolean,
	count: Int,
	book: Boolean,
	below: Boolean,
	content: @Composable RowScope.(Float) -> Unit,
) {
	if (!normalModern) {
		Row(modifier.wrapContentWidth(), Arrangement.spacedBy(if (modern) 6.dp else 8.dp), Alignment.CenterVertically) {
			content(1f)
		}
		return
	}
	BoxWithConstraints(modifier) {
		// Match the strip padding, gaps and separate 54dp book with its 6dp gap.
		val available = maxWidth - (12 + 2 * (count - 1) + if (book) 60 else 0).dp
		val margin = ((available - (48 * count + if (below) 0 else 48).dp) / 2)
			.coerceIn(0.dp, MiyorareFavouritesVisualSpec.BOTTOM_NAV_HORIZONTAL_MARGIN_DP.dp)
		val sideWeight = ((available - margin * 2) / 48.dp - (count - 1)).coerceIn(1.7f, 2.6f)
		Row(Modifier.padding(horizontal = margin), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
			content(sideWeight)
		}
	}
}

@Composable
internal fun rememberNavigationArtwork(material: SurfaceMaterial?): NavigationArtwork? {
	if (material == null || material.blurDp <= 0f) return null
	val host = LocalView.current
	val activity = host.context.findActivity() as? MainActivity ?: return null
	val artwork = remember(host, activity) { NavigationArtwork(host, activity::navigationCovers) }
	DisposableEffect(host, artwork) {
		val observer = host.viewTreeObserver
		observer.addOnPreDrawListener(artwork)
		onDispose {
			if (observer.isAlive) observer.removeOnPreDrawListener(artwork)
		}
	}
	return artwork
}

/** Keep the static shaped Surface separate from the motion/content layer.
 * The latter draws a single continuous material before the clipped icon content.
 * A match-parent background does not participate in sizing or move tab hit targets.
 */
@Composable
internal fun NavigationMotionSurface(
	selection: () -> Rect?,
	modifier: Modifier,
	shape: Shape,
	color: Color,
	contentColor: Color,
	border: BorderStroke?,
	glass: Brush?,
	artwork: NavigationArtwork?,
	material: SurfaceMaterial?,
	content: @Composable () -> Unit,
) {
	Box(modifier = modifier, propagateMinConstraints = true) {
		Surface(
			modifier = Modifier.matchParentSize().styledSurface(
				material, MiyorareFavouritesVisualSpec.BOTTOM_NAV_RADIUS_DP.dp, LocalView.current, artwork = artwork,
				selection = { target ->
					selection()?.let { tab ->
						target.set(tab.left.toInt(), tab.top.toInt(), tab.right.toInt(), tab.bottom.toInt())
					}
				},
			),
			shape = shape,
			color = if (material == null) color else Color.Transparent,
			contentColor = contentColor,
			border = if (material == null) border else null,
		) {
			if (material == null && glass != null) Box(Modifier.fillMaxSize().background(glass, shape))
		}
		CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
	}
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun FloatingContinueButton(
	artwork: NavigationArtwork?,
	material: SurfaceMaterial?,
	colors: FloatingNavBarColors,
	isMiyorareModern: Boolean,
	onClick: () -> Unit,
	onLongClick: () -> Unit,
) {
	val container by animateColorAsState(Color(colors.selectedContainer), FloatSpec_Color, label = "continueContainer")
	val content by animateColorAsState(Color(material?.ink ?: colors.selectedContent), FloatSpec_Color, label = "continueContent")
	val label = stringResource(R.string.continue_reading)
	val tooltipState = rememberTooltipState()
	TooltipBox(
		positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
		tooltip = { PlainTooltip { Text(label) } },
		state = tooltipState,
	) {
		Surface(
			shape = RoundedCornerShape(if (isMiyorareModern) MiyorareVisualTokens.RADIUS_CONTROL_DP.dp else 16.dp),
			color = if (material != null) Color.Transparent else container,
			contentColor = content,
			shadowElevation = if (material != null) 0.dp else if (isMiyorareModern) 4.dp else 8.dp,
			modifier = Modifier
				.size(if (isMiyorareModern) 54.dp else 56.dp)
				.styledSurface(material, MiyorareVisualTokens.RADIUS_CONTROL_DP.dp, LocalView.current, artwork = artwork)
				.semantics { contentDescription = label },
		) {
			Box(
				contentAlignment = Alignment.Center,
				modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
			) {
				Icon(
					painter = painterResource(R.drawable.ic_read),
					contentDescription = null,
					tint = content,
					modifier = Modifier.size(24.dp),
				)
			}
		}
	}
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FloatingNavItem(
	material: SurfaceMaterial?,
	highlight: Int?,
	item: FloatingNavBarItem,
	selected: Boolean,
	showSelectionChrome: Boolean,
	layoutSelected: Boolean,
	hideLabel: Boolean,
	showLabel: Boolean,
	labelsBelow: Boolean,
	normalModern: Boolean,
	reduceMotion: Boolean,
	colors: FloatingNavBarColors,
	isMiyorareModern: Boolean,
	emphasizeFavourites: Boolean,
	onClick: () -> Unit,
	onLongClick: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val container by animateColorAsState(
		targetValue = if (selected && showSelectionChrome) Color(colors.selectedContainer) else Color.Transparent,
		animationSpec = if (reduceMotion) snap() else FloatSpec_Color,
		label = "navItemContainer",
	)
	val content by animateColorAsState(
		targetValue = if (selected) Color(colors.selectedContent) else Color(colors.unselectedContent),
		animationSpec = if (reduceMotion) snap() else FloatSpec_Color,
		label = "navItemContent",
	)
	val title = stringResource(item.titleRes)
	val itemShape = if (isMiyorareModern) {
		RoundedCornerShape(
			if (emphasizeFavourites) MiyorareFavouritesVisualSpec.BOTTOM_NAV_ITEM_RADIUS_DP.dp
			else MiyorareVisualTokens.RADIUS_CONTROL_DP.dp,
		)
	} else {
		CircleShape
	}

	val preservesBlackIdentity = isMiyorareModern && emphasizeFavourites &&
		colors.container == Color.Black.toArgb() &&
		colors.selectedContainer == Color.Black.toArgb() &&
		colors.selectedContent == Color.White.toArgb()
	val selectedAccent = if (preservesBlackIdentity) {
		Color(colors.selectedContainer)
	} else {
		Color(
			normalFavouritesLuminousAccent(
				MaterialTheme.colorScheme.primary.toArgb(),
				MaterialTheme.colorScheme.secondary.toArgb(),
			),
		)
	}
	val selectedCore = if (preservesBlackIdentity) {
		selectedAccent
	} else {
		Color(
			ColorUtils.blendARGB(selectedAccent.toArgb(), Color.White.toArgb(), 0.42f),
		)
	}
	val selectedChrome = if (material == null && isMiyorareModern && emphasizeFavourites && selected && showSelectionChrome) {
		Modifier.drawBehind {
			val radius = MiyorareFavouritesVisualSpec.BOTTOM_NAV_ITEM_RADIUS_DP.dp.toPx()
			// Limit the bloom to 2dp outside the item, leaving space to the navbar outline.
			drawRoundRect(
				color = selectedAccent.copy(alpha = MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_HALO_ALPHA),
				cornerRadius = CornerRadius(radius, radius),
				style = Stroke(width = 4.dp.toPx()),
			)
			drawRoundRect(
				color = selectedCore.copy(alpha = MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_BORDER_ALPHA),
				cornerRadius = CornerRadius(radius, radius),
				style = Stroke(width = 1.dp.toPx()),
			)
		}
	} else {
		Modifier
	}
	val selectedBrush = if (isMiyorareModern && emphasizeFavourites && selected && showSelectionChrome) {
		Brush.horizontalGradient(
			listOf(
				container,
				if (highlight != null) Color(highlight) else
					selectedCore.copy(alpha = MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_CENTER_ILLUMINATION_ALPHA),
				container,
			),
		)
	} else {
		null
	}

	Box(
		modifier = modifier
			.then(selectedChrome)
			.height(
				if (isMiyorareModern && emphasizeFavourites) {
					MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_HEIGHT_DP.dp
				} else if (isMiyorareModern) {
					44.dp
				} else {
					48.dp
				},
			)
			.then(
				if (material != null) Modifier
				else if (selectedBrush != null) Modifier.background(selectedBrush, itemShape)
				else Modifier.background(if (showSelectionChrome) container else Color.Transparent, itemShape),
			)
			.combinedClickable(onClick = onClick, onLongClick = onLongClick)
			.semantics {
				this.selected = selected
				role = Role.Tab
				contentDescription = title
			},
		contentAlignment = Alignment.Center,
	) {
		val icon: @Composable () -> Unit = {
			BadgedBox(
				badge = {
					if (item.badgeCount > 0) Badge { Text(if (item.badgeCount > 99) "99+" else item.badgeCount.toString()) }
					else if (item.badgeCount < 0) NavigationDot(normalModern)
				},
			) {
				NavIcon(
					resId = item.icon,
					selected = selected,
					tint = content,
					modifier = Modifier.size(
						when {
							labelsBelow -> MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_ICON_DP.dp
							isMiyorareModern && emphasizeFavourites && layoutSelected ->
								MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_ICON_DP.dp
							isMiyorareModern && emphasizeFavourites ->
								MiyorareFavouritesVisualSpec.BOTTOM_NAV_ICON_DP.dp
							isMiyorareModern -> 22.dp
							else -> 24.dp
						},
					),
					reduceMotion = reduceMotion,
				)
			}
		}
		if (labelsBelow) {
			Column(
				modifier = Modifier.fillMaxSize().padding(top = 6.dp),
				horizontalAlignment = Alignment.CenterHorizontally,
				verticalArrangement = Arrangement.spacedBy(2.dp),
			) {
				icon()
				Text(
					text = title,
					color = content,
					style = MaterialTheme.typography.labelMedium,
					fontSize = 11.sp,
					lineHeight = 14.sp,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
			}
			return@Box
		}
		Row(
			modifier = Modifier.padding(horizontal = if (normalModern) 2.dp else if (isMiyorareModern) 12.dp else 14.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.Center,
		) {
			icon()
			AnimatedVisibility(
				// Keep the committed label's space until UP so the hit regions and
				// the icons agree throughout the gesture.
				visible = layoutSelected && showLabel,
				enter = if (reduceMotion) EnterTransition.None else expandHorizontally(animationSpec = FloatSpec_Size, expandFrom = Alignment.Start) +
					fadeIn(animationSpec = FloatSpec_Float),
				exit = if (reduceMotion) ExitTransition.None else shrinkHorizontally(animationSpec = FloatSpec_Size, shrinkTowards = Alignment.Start) +
					fadeOut(animationSpec = FloatSpec_Float),
			) {
				Text(
					text = title,
					color = content,
					fontSize = when {
						isMiyorareModern && emphasizeFavourites ->
							MiyorareFavouritesVisualSpec.BOTTOM_NAV_LABEL_TEXT_SP.sp
						isMiyorareModern -> 13.sp
						else -> 14.sp
					},
					lineHeight = when {
						isMiyorareModern && emphasizeFavourites ->
							MiyorareFavouritesVisualSpec.BOTTOM_NAV_LABEL_LINE_HEIGHT_SP.sp
						isMiyorareModern -> 18.sp
						else -> 20.sp
					},
					maxLines = 1,
					overflow = if (normalModern) TextOverflow.Ellipsis else TextOverflow.Clip,
					modifier = Modifier
						.alpha(if (hideLabel) 0f else 1f)
						.padding(start = if (isMiyorareModern) 6.dp else 8.dp),
				)
			}
		}
	}
}

@Composable
internal fun NavigationDot(normalModern: Boolean) {
	if (!normalModern) {
		Badge()
		return
	}
	val scheme = MaterialTheme.colorScheme
	Badge(
		// Keep the small badge size: BadgedBox positions wider badges over the icon.
		modifier = Modifier.testTag("navigation-dot").border(.65.dp, scheme.surface, CircleShape),
		containerColor = scheme.primary,
	)
}

private val SELECTOR_STATE_CHECKED = intArrayOf(android.R.attr.state_checked)
private val SELECTOR_STATE_UNCHECKED = intArrayOf(-android.R.attr.state_checked)

@Composable
private fun NavIcon(
	@DrawableRes resId: Int,
	selected: Boolean,
	tint: Color,
	modifier: Modifier = Modifier,
	reduceMotion: Boolean = false,
) {
	AndroidView(
		modifier = modifier,
		factory = { ctx ->
			ImageView(ctx).apply {
				scaleType = ImageView.ScaleType.FIT_CENTER
				setImageResource(resId)
				setImageState(IntArray(0), false)
				jumpDrawablesToCurrentState()
			}
		},
		update = { iv ->
			val targetResId = when {
				resId == R.drawable.ic_explore_selector && selected -> R.drawable.ic_explore_checked
				resId == R.drawable.ic_explore_selector -> R.drawable.ic_explore_normal
				else -> resId
			}
			val resourceChanged = iv.tag != targetResId
			if (resourceChanged) {
				iv.setImageResource(targetResId)
				iv.tag = targetResId
			}
			val targetState = if (selected) SELECTOR_STATE_CHECKED else SELECTOR_STATE_UNCHECKED
			if (resourceChanged || iv.isSelected != selected) {
				iv.isSelected = selected
				iv.isActivated = selected
				iv.setImageState(targetState, false)
				if (reduceMotion) iv.jumpDrawablesToCurrentState()
			}
			val tintColor = tint.toArgb()
			iv.imageTintList = ColorStateList.valueOf(tintColor)
			iv.drawable?.mutate()?.setTint(tintColor)
			iv.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
		},
	)
}
