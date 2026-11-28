package org.koitharu.kotatsu.settings.about.whatsnew

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal object DossierTabShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val s = with(density) { 9.dp.toPx() }.coerceAtMost(size.width / 5)
        val r = s / 2
        return Outline.Generic(Path().apply {
            moveTo(0f, size.height)
            lineTo(s - r, r)
            quadraticTo(s, 0f, s + r, 0f)
            lineTo(size.width - s - r, 0f)
            quadraticTo(size.width - s, 0f, size.width - s + r, r)
            lineTo(size.width, size.height)
            close()
        })
    }
}

/** Material grain, stitching and silver corners, cached for the measured cover. */
internal fun Modifier.dossierCoverArt(c: DossierColors, intensity: Float): Modifier = drawWithCache {
    val w = size.width
    val h = size.height
    val inset = 5.dp.toPx()
    val corner = 20.dp.toPx().coerceAtMost(w / 6)
    val step = maxOf(5.dp.toPx(), h / 180f, w / 90f)
    val grain = Path().apply {
        var y = step
        while (y < h) {
            var x = step
            while (x < w - step) {
                moveTo(x - step * .4f, y)
                quadraticTo(x, y - step * .45f, x + step * .4f, y)
                moveTo(x, y + step * .15f)
                lineTo(x + step * .25f, y + step * .35f)
                x += step
            }
            y += step
        }
    }
    val metal = Brush.linearGradient(listOf(Color(0xFFF0F4F8), Color(0xFF8493A3), Color(0xFFC3CCD5)),
        start = Offset.Zero, end = Offset(corner, corner))
    val protector = Path().apply {
        moveTo(0f, corner); lineTo(0f, 0f); lineTo(corner * 1.6f, 0f)
        lineTo(corner, corner * .5f); lineTo(corner * .55f, corner * .5f)
        lineTo(corner * .45f, corner); close()
    }
    val fold = Path().apply {
        moveTo(w - corner, h); lineTo(w, h - corner)
        quadraticTo(w - corner * .85f, h - corner * .85f, w - corner, h); close()
    }
    val foldBrush = Brush.linearGradient(listOf(c.metal, Color(0xFFF0F4F8), Color(0xFF687789)),
        start = Offset(w - corner, h - corner), end = Offset(w, h))
    val stitches = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())))
    val grainStroke = Stroke(.55.dp.toPx())
    onDrawWithContent {
        drawPath(grain, c.secondary.copy(alpha = .035f + intensity * .025f), style = grainStroke)
        if (w > inset * 2 && h > inset * 2) {
            drawRoundRect(c.seam, Offset(inset, inset), Size(w - inset * 2, h - inset * 2),
                CornerRadius(10.dp.toPx()), style = stitches)
        }
        drawContent()
        drawPath(protector, metal)
        drawCircle(c.seam, 1.6.dp.toPx(), Offset(corner * .5f, corner * .23f))
        drawPath(fold, foldBrush)
    }
}

/** Static cord and eyelets in their own gutter. */
@Composable
internal fun DossierBinding(c: DossierColors, modifier: Modifier = Modifier) {
    Box(modifier.drawWithCache {
        val x = size.width / 2
        val top = 12.dp.toPx()
        val bottom = size.height - top
        val mid = (top + bottom) / 2
        val cord = Path().apply {
            moveTo(x, top); cubicTo(x * .25f, mid * .72f, x * 1.6f, mid, x, bottom)
            moveTo(x, top); cubicTo(x * 1.7f, mid * .8f, x * .4f, mid, x, bottom)
            moveTo(x * .35f, mid - 4.dp.toPx())
            cubicTo(x * 1.8f, mid - 7.dp.toPx(), x * 1.7f, mid + 5.dp.toPx(), x * .4f, mid + 3.dp.toPx())
            moveTo(x * .75f, mid + 3.dp.toPx()); lineTo(x * .2f, mid + 26.dp.toPx())
            moveTo(x * 1.2f, mid + 3.dp.toPx()); lineTo(x * 1.75f, mid + 22.dp.toPx())
        }
        val base = Stroke(6.dp.toPx(), cap = StrokeCap.Round)
        val highlight = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
        val ring = Stroke(3.dp.toPx())
        val rim = Stroke(1.dp.toPx())
        val eyelets = listOf(Offset(x, top), Offset(x, bottom))
        val radius = 6.dp.toPx()
        onDrawBehind {
            drawPath(cord, Color(0xFF004D60), style = base)
            drawPath(cord, c.cyan, style = highlight)
            eyelets.forEach { center ->
                drawCircle(Color(0xFF17212A), radius, center)
                drawCircle(c.metal, radius, center, style = ring)
                drawCircle(Color(0xFFF0F4F8), radius, center.copy(y = center.y - 1.dp.toPx()), style = rim)
                drawCircle(c.cyan, 2.dp.toPx(), center)
            }
        }
    })
}

/** Cached, normalized local vector art. No bitmap decoding or per-frame path generation. */
@Composable
internal fun DossierFeatureArt(destination: FeatureDestination?, c: DossierColors, modifier: Modifier = Modifier) {
    Box(modifier.drawWithCache {
        val steel = Brush.linearGradient(listOf(Color(0xFFF0F4F8), Color(0xFF738898), Color(0xFF00667B)),
            start = Offset(8f, 8f), end = Offset(55f, 56f))
        val book = Path().apply {
            moveTo(5f, 35f); quadraticTo(19f, 28f, 32f, 40f)
            quadraticTo(45f, 28f, 59f, 35f); lineTo(55f, 55f)
            quadraticTo(43f, 49f, 32f, 58f); quadraticTo(19f, 49f, 9f, 55f); close()
        }
        val flag = Path().apply { moveTo(46f, 7f); lineTo(61f, 11f); lineTo(46f, 17f); close() }
        val points = listOf(Offset(9f, 30f), Offset(19f, 19f), Offset(31f, 24f), Offset(46f, 12f))
        val segments = points.zipWithNext()
        val layers = listOf(35f, 23f, 11f).map { y -> Path().apply {
            moveTo(32f, y); lineTo(58f, y + 12); lineTo(32f, y + 24); lineTo(6f, y + 12); close()
        } }
        val folder = Path().apply {
            moveTo(7f, 18f); lineTo(25f, 18f); lineTo(31f, 25f)
            lineTo(57f, 25f); lineTo(57f, 52f); lineTo(7f, 52f); close()
        }
        val outline = Stroke(1.2f)
        onDrawBehind {
            scale(size.width / 64f, size.height / 64f, pivot = Offset.Zero) {
                when (destination) {
                    FeatureDestination.SCREEN_TRANSITIONS -> for (i in 2 downTo 0) {
                        val x = 7f + i * 10
                        val y = 25f - i * 8
                        drawRoundRect(steel, Offset(x, y), Size(29f, 25f), CornerRadius(3f))
                        drawRoundRect(c.cyan, Offset(x, y), Size(29f, 25f), CornerRadius(3f), style = outline)
                        drawLine(Color.White.copy(alpha = .65f), Offset(x + 4, y + 3), Offset(x + 24, y + 3), 1f)
                    }
                    FeatureDestination.READER_JOURNEY -> {
                        drawPath(book, steel); drawPath(book, c.cyan, style = outline)
                        drawLine(c.cyan, Offset(32f, 40f), Offset(32f, 58f), 1.5f)
                        segments.forEach { (a, b) -> drawLine(c.cyan, a, b, 2f) }
                        points.forEach { drawCircle(Color(0xFFF0F4F8), 2.5f, it) }
                        drawLine(c.cyan, Offset(46f, 7f), Offset(46f, 28f), 2f)
                        drawPath(flag, c.cyan)
                    }
                    FeatureDestination.SOURCES_EXTENSIONS -> layers.forEach {
                        drawPath(it, steel); drawPath(it, c.cyan, style = outline)
                    }
                    else -> {
                        drawPath(folder, steel); drawPath(folder, c.cyan, style = outline)
                        drawLine(Color.White, Offset(15f, 33f), Offset(48f, 33f), 1.4f)
                        drawLine(Color.White, Offset(15f, 40f), Offset(38f, 40f), 1.4f)
                    }
                }
            }
        }
    })
}

@Composable
internal fun DossierSeal(c: DossierColors, modifier: Modifier = Modifier) {
    Box(modifier.size(width = 64.dp, height = 48.dp).drawWithCache {
        val book = Path().apply {
            moveTo(12f, 16f); quadraticTo(19f, 14f, 24f, 20f)
            quadraticTo(29f, 14f, 36f, 16f); lineTo(36f, 32f)
            quadraticTo(29f, 29f, 24f, 34f); quadraticTo(19f, 29f, 12f, 32f); close()
        }
        val stamp = Path().apply {
            for (y in listOf(15f, 24f, 33f)) {
                moveTo(44f, y); cubicTo(51f, y - 6, 55f, y + 5, 64f, y)
            }
        }
        val dashed = Stroke(1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 2f)))
        val thin = Stroke(1f)
        onDrawBehind {
            scale(size.width / 64f, size.height / 48f, pivot = Offset.Zero) {
                drawCircle(c.seam, 21f, Offset(24f, 24f), style = thin)
                drawCircle(c.seam, 17f, Offset(24f, 24f), style = dashed)
                drawPath(book, c.seam)
                drawLine(c.cover, Offset(24f, 20f), Offset(24f, 34f), 1.3f)
                drawPath(stamp, c.seam, style = thin)
            }
        }
    })
}
