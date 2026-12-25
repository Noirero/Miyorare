package org.koitharu.kotatsu.settings.appearance

import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.*
import org.koitharu.kotatsu.core.ui.*

/** Synthetic labels only. The renderer can sample the Settings wallpaper, never a window or list. */
@Composable
internal fun SurfacePreview(draft: SurfaceStyles, tokens: SurfaceTokens) {
	val host = LocalView.current
	val materials = remember(draft, tokens) {
		SurfacePart.entries.associateWith { part ->
			draft.material(part, tokens, modern = true, privateHost = false,
				supportsBlur = Build.VERSION.SDK_INT >= 31, solid = part == SurfacePart.PANELS)
		}
	}
	val search = materials[SurfacePart.SEARCH]
	val categories = materials[SurfacePart.CATEGORIES]
	val nav = materials[SurfacePart.NAVIGATION]
	val panels = materials[SurfacePart.PANELS]
	val shape = RoundedCornerShape(24.dp)
	val duration = if (draft.reduceMotion) 0 else 150
	@Composable
	fun Capsule(
		finish: SurfaceMaterial?,
		modifier: Modifier = Modifier,
		selected: Boolean = false,
		content: @Composable RowScope.() -> Unit,
	) {
		Crossfade(finish, modifier, tween(duration), label = "preview") { style ->
			val fallback = if (selected) tokens.accent else tokens.surface
			val ink = if (selected) style?.selectedInk ?: tokens.onAccent else style?.ink ?: tokens.content
			CompositionLocalProvider(LocalContentColor provides Color(ink)) {
				Row(
					Modifier.fillMaxWidth().heightIn(min = 36.dp)
						.then(if (style == null) Modifier.background(Color(fallback), shape)
							else Modifier.styledSurface(style, 22.dp, host, selected, preview = true))
						.padding(horizontal = 8.dp, vertical = 4.dp),
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
					content = content,
				)
			}
		}
	}
	@Composable fun Glyph(id: Int) = Icon(painterResource(id), null, Modifier.size(16.dp))
	@Composable fun Caption(id: Int) = Text(stringResource(id), style = MaterialTheme.typography.labelMedium)

	BoxWithConstraints(
		Modifier.fillMaxWidth().testTag("surface-preview").semantics(mergeDescendants = true) {}
			.clip(shape).background(Brush.linearGradient(listOf(
				Color(tokens.highlight).copy(alpha = .20f), Color(tokens.accent).copy(alpha = .18f),
				Color(tokens.surface).copy(alpha = .35f),
			))).border(1.dp, Color(tokens.highlight).copy(alpha = .7f), shape).padding(10.dp),
	) {
		val compact = maxWidth.value / LocalDensity.current.fontScale < 290f
		Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
			Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
				Capsule(search, Modifier.weight(1f)) {
					Glyph(R.drawable.ic_search)
					Box(Modifier.weight(1f)) { Caption(R.string.surface_style_search_hint) }
				}
				Capsule(panels, Modifier.width(42.dp)) { Glyph(R.drawable.ic_tune) }
			}
			Capsule(search) {
				Capsule(search, Modifier.weight(1f), selected = true) { Caption(R.string.content_type_manga) }
				Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Caption(R.string.content_type_novel) }
			}
			if (compact) Capsule(categories) { Glyph(R.drawable.ic_grid); Caption(R.string.categories) }
			Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
				if (!compact) Capsule(categories, Modifier.weight(1f)) {
					Glyph(R.drawable.ic_grid)
					Caption(R.string.categories)
				}
				Capsule(categories, Modifier.weight(1.38f)) {
					Glyph(R.drawable.ic_play)
					Caption(R.string.favorites_continue_reading)
				}
				Capsule(categories, Modifier.weight(.9f)) {
					Glyph(R.drawable.ic_filter_funnel)
					Caption(R.string.favorites_filter)
				}
			}
			Spacer(Modifier.height(22.dp))
			Capsule(nav) {
				Capsule(nav, Modifier.weight(1f), selected = true) {
					Glyph(R.drawable.ic_heart)
					Caption(R.string.favourites)
				}
				for (id in listOf(R.drawable.ic_bookmark, R.drawable.ic_history, R.drawable.ic_explore_normal)) {
					Box(Modifier.width(if (compact) 22.dp else 36.dp), contentAlignment = Alignment.Center) { Glyph(id) }
				}
			}
		}
	}
}

/** Scale-independent style marks, drawn in the same ink as the localized label. */
@Composable
internal fun FinishMark(style: SurfaceStyle) {
	val ink = LocalContentColor.current
	Canvas(Modifier.size(20.dp)) {
		val d = size.minDimension
		val line = Stroke(d * .077f, cap = StrokeCap.Round, join = StrokeJoin.Round)
		fun outline(draw: Path.() -> Unit) = drawPath(Path().apply(draw), ink, style = line)
		when (style) {
			SurfaceStyle.LIQUID -> outline {
				moveTo(.5f*d, .06f*d)
				cubicTo(.3f*d, .35f*d, .15f*d, .5f*d, .15f*d, .61f*d)
				cubicTo(.15f*d, 1.05f*d, .85f*d, 1.05f*d, .85f*d, .61f*d)
				quadraticTo(.85f*d, .47f*d, .5f*d, .06f*d)
				close()
				moveTo(.32f*d, .6f*d)
				quadraticTo(.32f*d, .72f*d, .46f*d, .76f*d)
			}
			SurfaceStyle.CALM -> for (y in listOf(.38f*d, .65f*d)) outline {
				moveTo(.08f*d, y)
				cubicTo(.3f*d, y-.32f*d, .7f*d, y+.32f*d, .92f*d, y)
			}
			SurfaceStyle.LUMINOUS -> repeat(4) { i -> rotate(i*90f) {
				outline { moveTo(.5f*d, .06f*d); quadraticTo(.5f*d, .5f*d, .94f*d, .5f*d) }
			} }
			SurfaceStyle.ACRYLIC -> for (y in listOf(.24f*d, .49f*d, .74f*d)) outline {
				moveTo(.1f*d, y); lineTo(.5f*d, y+.18f*d); lineTo(.9f*d, y)
				if (y < .3f*d) { lineTo(.5f*d, y-.18f*d); close() }
			}
			SurfaceStyle.SOFT -> outline {
				moveTo(.13f*d, .88f*d)
				quadraticTo(.1f*d, .15f*d, .87f*d, .12f*d)
				quadraticTo(.9f*d, .84f*d, .13f*d, .88f*d)
				lineTo(.6f*d, .4f*d)
			}
			SurfaceStyle.RAISED -> outline {
				moveTo(.1f*d, .27f*d); lineTo(.5f*d, .06f*d); lineTo(.9f*d, .27f*d)
				lineTo(.9f*d, .72f*d); lineTo(.5f*d, .94f*d); lineTo(.1f*d, .72f*d); close()
				lineTo(.5f*d, .5f*d); lineTo(.9f*d, .27f*d)
				moveTo(.5f*d, .5f*d); lineTo(.5f*d, .94f*d)
			}
			SurfaceStyle.DEFAULT -> repeat(5) { i -> rotate(i*72f) {
				drawCircle(ink, .14f*d, Offset(.5f*d, .21f*d))
			} }
		}
	}
}
