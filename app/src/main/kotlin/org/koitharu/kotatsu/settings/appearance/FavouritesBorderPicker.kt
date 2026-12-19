package org.koitharu.kotatsu.settings.appearance

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.ColorUtils
import com.google.android.material.imageview.ShapeableImageView
import kotlin.math.roundToInt
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle as Border
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.core.ui.MiyorareFavouritesVisualSpec
import org.koitharu.kotatsu.core.ui.MiyorareNeonGlassColors
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.neonGlass
import org.koitharu.kotatsu.core.util.ext.getEnumValue
import org.koitharu.kotatsu.list.ui.FavouriteCoverOverlayView
import org.koitharu.kotatsu.list.ui.adapter.BorderColors
import org.koitharu.kotatsu.list.ui.adapter.FavouritesCoverBorder
import org.koitharu.kotatsu.list.ui.adapter.ShadowboxAura
import org.koitharu.kotatsu.list.ui.adapter.configureCoverGlow
import org.koitharu.kotatsu.list.ui.adapter.titleClearanceDp
import org.koitharu.kotatsu.list.ui.model.ModernCoverReadingState
import org.koitharu.kotatsu.list.ui.model.ModernCoverState

@Composable
internal fun FavouritesBorderPicker(preferences: SharedPreferences, onDismiss: () -> Unit) {
	val context = LocalContext.current
	val key = MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE
	val saved = remember(preferences) { preferences.getEnumValue(key, Border.DEFAULT) }
	var draft by rememberSaveable { mutableStateOf(saved) }
	var showInfo by rememberSaveable { mutableStateOf(false) }
	val initialIndex = when {
		saved.animated -> saved.ordinal + 2
		saved == Border.DEFAULT || saved == Border.THIN -> 0
		else -> saved.ordinal + 1
	}
	val opacity = preferences.getInt(MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY,
		MiyorareAppearance.DEFAULT_TITLE_OPACITY)
	val grid = rememberLazyGridState(initialFirstVisibleItemIndex = initialIndex)
	val palette = remember(context) { context.miyorareViewPaletteFromPreferences() } ?: return
	val glass = remember(palette) { palette.neonGlass() }
	val colors = remember(palette) { BorderColors(glass.borderStrong, palette.accent, palette.background) }
	val level = remember(preferences) { preferences.getEnumValue(VisualEffectPreferences.KEY_LEVEL, VisualEffectLevel.BALANCED) }

	Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
		Surface(
			Modifier.padding(12.dp).widthIn(max = 500.dp).fillMaxWidth(),
			shape = MaterialTheme.shapes.extraLarge,
			tonalElevation = 6.dp,
		) {
			Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
				Row(verticalAlignment = Alignment.CenterVertically) {
					Text(stringResource(R.string.miyorare_favourites_border_style), Modifier.weight(1f),
						style = MaterialTheme.typography.titleLarge)
					TextButton(onClick = {
						draft = Border.DEFAULT
						grid.requestScrollToItem(0)
					}) {
						Text(stringResource(R.string.reset))
					}
				}
				BoxWithConstraints(Modifier.weight(1f, fill = false)) {
					val columns = (maxWidth.value / (98f * LocalDensity.current.fontScale)).toInt().coerceIn(1, 3)
					LazyVerticalGrid(
						columns = GridCells.Fixed(columns),
						state = grid,
						modifier = Modifier.selectableGroup(),
						horizontalArrangement = Arrangement.spacedBy(6.dp),
						verticalArrangement = Arrangement.spacedBy(6.dp),
					) {
						item(span = { GridItemSpan(maxLineSpan) }) {
							BorderHeading(R.string.miyorare_favourites_border_regular)
						}
						items(Border.regularStyles, key = { it.name }) { style ->
							BorderOption(style, draft == style, colors, glass, level, opacity) { draft = style }
						}
						item(span = { GridItemSpan(maxLineSpan) }) {
							Row(verticalAlignment = Alignment.CenterVertically) {
								BorderHeading(R.string.miyorare_favourites_border_animated)
								IconButton(onClick = { showInfo = true }) {
									Icon(
										painterResource(R.drawable.ic_info_outline),
										stringResource(R.string.miyorare_favourites_border_info),
										tint = MaterialTheme.colorScheme.primary,
									)
								}
							}
						}
						items(Border.animatedStyles, key = { it.name }) { style ->
							BorderOption(style, draft == style, colors, glass, level, opacity) { draft = style }
						}
					}
				}
				Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
					OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
						Text(stringResource(android.R.string.cancel))
					}
					Button(
						onClick = {
							onDismiss()
							if (saved != draft) preferences.edit().putString(key, draft.name).apply()
						},
						modifier = Modifier.weight(1f),
					) { Text(stringResource(R.string.apply)) }
				}
			}
		}
	}
	if (showInfo) {
		AlertDialog(
			onDismissRequest = { showInfo = false },
			title = { Text(stringResource(R.string.miyorare_favourites_border_info)) },
			text = { Text(stringResource(R.string.miyorare_favourites_border_power)) },
			confirmButton = {
				TextButton(onClick = { showInfo = false }) { Text(stringResource(android.R.string.ok)) }
			},
		)
	}
}

@Composable
private fun BorderHeading(title: Int) {
	Text(
		stringResource(title),
		modifier = Modifier.semantics { heading() }.padding(horizontal = 4.dp, vertical = 8.dp),
		style = MaterialTheme.typography.titleMedium,
	)
}

@Composable
private fun BorderOption(
	style: Border,
	selected: Boolean,
	colors: BorderColors,
	glass: MiyorareNeonGlassColors,
	level: VisualEffectLevel,
	opacity: Int,
	onSelect: () -> Unit,
) {
	val scheme = MaterialTheme.colorScheme
	Column(
		Modifier.clip(MaterialTheme.shapes.medium)
			.background(if (selected) scheme.secondaryContainer else scheme.surfaceContainer)
			.selectable(selected, role = Role.RadioButton, onClick = onSelect)
			.padding(horizontal = 6.dp, vertical = 10.dp),
		horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.spacedBy(5.dp),
	) {
		CoverPreview(style, colors, glass, level, opacity, Modifier.widthIn(max = 104.dp))
		Text(
			stringResource(style.titleResId), textAlign = TextAlign.Center,
			color = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
			style = MaterialTheme.typography.labelLarge,
		)
		RadioButton(selected, onClick = null)
	}
}

private fun Modifier.previewHalo(style: Border, glass: MiyorareNeonGlassColors, level: VisualEffectLevel): Modifier {
	if (!style.hasGlow) return this
	return drawWithCache {
		val outer = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE }
		val inner = Paint(outer)
		configureCoverGlow(outer, inner, glass, level, density)
		val r = MiyorareVisualTokens.RADIUS_COVER_DP * density
		val d = 0.35f * density
		onDrawBehind {
			val canvas = drawContext.canvas.nativeCanvas
			canvas.drawRoundRect(d, d, size.width - d, size.height - d, r, r, outer)
			canvas.drawRoundRect(d, d, size.width - d, size.height - d, r, r, inner)
		}
	}
}

@Composable
internal fun TitleOpacityPicker(preferences: SharedPreferences, style: Border, onDismiss: () -> Unit) {
	val key = MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY
	val saved = remember(preferences) { preferences.getInt(key, MiyorareAppearance.DEFAULT_TITLE_OPACITY) }
	val context = LocalContext.current
	val label = stringResource(R.string.favourites_title_opacity)
	val palette = remember(context) { context.miyorareViewPaletteFromPreferences() } ?: return
	val glass = remember(palette) { palette.neonGlass() }
	val colors = remember(palette) { BorderColors(glass.borderStrong, palette.accent, palette.background) }
	val level = remember(preferences) { preferences.getEnumValue(VisualEffectPreferences.KEY_LEVEL, VisualEffectLevel.BALANCED) }
	var draft by rememberSaveable { mutableStateOf(MiyorareAppearance.titleOpacity(saved)) }
	Dialog(onDismissRequest = onDismiss) {
		Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
			Column(
				Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
				horizontalAlignment = Alignment.CenterHorizontally,
				verticalArrangement = Arrangement.spacedBy(8.dp),
			) {
				Text(label, style = MaterialTheme.typography.titleLarge)
				Text(stringResource(R.string.favourites_title_opacity_hint), style = MaterialTheme.typography.bodyMedium)
				CoverPreview(style, colors, glass, level, draft, Modifier.widthIn(max = 164.dp))
				Text("$draft%", style = MaterialTheme.typography.titleMedium)
				Slider(
					value = draft.toFloat(), valueRange = 0f..100f, steps = 99,
					onValueChange = { draft = MiyorareAppearance.titleOpacity(it.roundToInt()) },
					modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
						contentDescription = label
						stateDescription = "$draft%"
					},
				)
				TextButton(onClick = { draft = MiyorareAppearance.DEFAULT_TITLE_OPACITY }) {
					Text(stringResource(R.string.reset))
				}
				Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
					OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
						Text(stringResource(android.R.string.cancel))
					}
					Button(onClick = {
						onDismiss()
						if (saved != draft) preferences.edit().putInt(key, draft).apply()
					}, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.apply)) }
				}
			}
		}
	}
}

@Composable
private fun CoverPreview(
	style: Border,
	colors: BorderColors,
	glass: MiyorareNeonGlassColors,
	level: VisualEffectLevel,
	opacity: Int,
	modifier: Modifier,
) {
	AndroidView(
		modifier = modifier.fillMaxWidth()
			.aspectRatio(MiyorareFavouritesVisualSpec.MANGA_CARD_ASPECT_RATIO)
			.previewHalo(style, glass, level),
		factory = { previewCover(it, colors, style) },
		update = { frame ->
			frame.findViewById<FavouriteCoverOverlayView>(R.id.favourite_cover_overlays)
				.configureTitlePanel(opacity, style.titleClearanceDp, hasProgress = false)
		},
	)
}

private fun previewCover(context: Context, colors: BorderColors, style: Border): FrameLayout {
	// Use the sample sky itself for Shadowbox, including on neutral / black themes.
	val artwork = if (style == Border.SHADOWBOX) BorderColors(0xff6499ff.toInt(), 0xff698dfa.toInt(), Color.BLACK) else colors
	val cover = ShapeableImageView(ContextThemeWrapper(context, R.style.Theme_Kotatsu)).apply {
		importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
		val radius = MiyorareVisualTokens.RADIUS_COVER_DP * resources.displayMetrics.density
		shapeAppearanceModel = shapeAppearanceModel.withCornerSize(radius)
		setImageDrawable(PreviewLandscape(artwork))
	}
	val overlay = FavouriteCoverOverlayView(cover.context).apply {
		id = R.id.favourite_cover_overlays
		importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
		bind(ModernCoverState(
			title = context.getString(R.string.manga_details_style_sample_title),
			isTitleOverCover = true, isTitleHidden = false, isFavorite = false, isSaved = false,
			isPinned = false, isLocalSource = false, languageLabel = context.resources.configuration.locales[0].language.uppercase(),
			unreadCount = null, readingState = ModernCoverReadingState.NONE, showContinueReading = false, legacyCounter = 0,
		)) {}
	}
	return FrameLayout(context).apply {
		addView(cover)
		addView(overlay)
		FavouritesCoverBorder(cover, colors).apply {
			show(style, ready = true)
			if (style == Border.SHADOWBOX) setAura(ShadowboxAura.soften(artwork.tint))
		}
	}
}

/** Identical artwork behind every sample, independent of the library and network. */
private class PreviewLandscape(private val colors: BorderColors) : ColorDrawable() {
	private val sky = Paint()
	private val moon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
	private val hills = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.ceramic }
	private val ridge = Path()

	override fun onBoundsChange(bounds: Rect) {
		super.onBoundsChange(bounds)
		if (bounds.isEmpty) return
		val w = bounds.width().toFloat()
		val h = bounds.height().toFloat()
		sky.shader = LinearGradient(0f, 0f, w * 0.2f, h, colors.ceramic,
			ColorUtils.blendARGB(colors.tint, Color.WHITE, 0.4f), Shader.TileMode.CLAMP)
		ridge.rewind()
		ridge.moveTo(0f, h * 0.68f)
		ridge.lineTo(w * 0.3f, h * 0.44f)
		ridge.lineTo(w * 0.6f, h * 0.75f)
		ridge.lineTo(w * 0.84f, h * 0.56f)
		ridge.lineTo(w, h * 0.7f)
		ridge.lineTo(w, h)
		ridge.lineTo(0f, h)
		ridge.close()
	}

	override fun draw(canvas: Canvas) {
		canvas.drawRect(bounds, sky)
		canvas.drawCircle(bounds.width() * 0.68f, bounds.height() * 0.32f, bounds.width() * 0.13f, moon)
		canvas.drawPath(ridge, hills)
	}
}
