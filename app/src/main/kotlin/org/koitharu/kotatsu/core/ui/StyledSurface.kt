package org.koitharu.kotatsu.core.ui

import org.koitharu.kotatsu.core.prefs.SurfaceStyle
import org.koitharu.kotatsu.core.util.ext.findActivity
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.SurfacePart
import org.koitharu.kotatsu.core.prefs.SurfaceStyles

internal fun Context.readSurfaceStyles(): SurfaceStyles {
	val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
	val raw = try {
		prefs.getString(SurfaceStyles.KEY, null)
	} catch (_: ClassCastException) {
		null
	}
	return SurfaceStyles.parse(raw) ?: SurfaceStyles()
}

internal fun MiyorareViewPalette.surfaceTokens() =
	SurfaceTokens(surface, onSurface, primary, onPrimary, borderHighlight)

internal fun View.surfaceMaterial(
	part: SurfacePart,
	palette: MiyorareViewPalette? = null,
	solid: Boolean = false,
): SurfaceMaterial? {
	val activity = context.findActivity() as? BaseActivity<*> ?: return null
	if (!activity.supportsSurfaceStyles()) return null
	val styles = activity.surfaceStyles
	if (styles.resolve(part).style == SurfaceStyle.DEFAULT) return null
	val colors = activity.normalChoicePalette() ?: return null
	return styles.material(part, (palette ?: colors).surfaceTokens(), modern = true, privateHost = false,
		supportsBlur = Build.VERSION.SDK_INT >= 31, solid = solid)
}

@Composable
internal fun rememberSurface(part: SurfacePart, solid: Boolean = false): SurfaceMaterial? {
	val view = LocalView.current
	// Private content can resolve after the first composition.
	if ((view.context.findActivity() as? BaseActivity<*>)?.supportsSurfaceStyles() != true) return null
	return remember(view, LocalConfiguration.current, part, solid) { view.surfaceMaterial(part, solid = solid) }
}

internal fun Modifier.styledSurface(
	material: SurfaceMaterial?,
	radius: Dp,
	view: View,
	selected: Boolean = false,
	preview: Boolean = false,
): Modifier {
	if (material == null) return this
	val origin = IntArray(2)
	return onGloballyPositioned {
		val position = it.positionInWindow()
		origin[0] = position.x.toInt()
		origin[1] = position.y.toInt()
	}.drawWithCache {
		val drawable = StyledSurface(view, material, radius.toPx(), selected, origin = origin, preview = preview)
		drawable.setBounds(0, 0, size.width.toInt(), size.height.toInt())
		onDrawBehind { drawIntoCanvas { drawable.draw(it.nativeCanvas) } }
	}
}

/** One renderer for Views and Compose. Never blur the host, its children or the window. */
internal class StyledSurface(
	private val host: View,
	private val material: SurfaceMaterial,
	private val radius: Float,
	private val selected: Boolean = false,
	private val outlineOnly: Boolean = false,
	private val origin: IntArray? = null,
	private val preview: Boolean = false,
) : GradientDrawable() {
	private val density = host.resources.displayMetrics.density
	private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
	private val area = RectF()
	private val clip = Path()
	private var frost: ArtworkBlur? = null
	private var unsupported = false

	init {
		cornerRadius = radius
		setColor(when {
			outlineOnly -> opacity(material.fill, 0f)
			selected -> material.selection
			else -> material.fill
		})
	}

	override fun onBoundsChange(r: Rect) {
		super.onBoundsChange(r)
		if (r.isEmpty) return
		area.set(r)
		clip.reset()
		clip.addRoundRect(area, radius, radius, Path.Direction.CW)
		area.inset(density / 2, density / 2)
		val raised = material.raised
		rim.shader = LinearGradient(
			r.left.toFloat(), r.top.toFloat(), if (raised) r.right.toFloat() else r.left.toFloat(),
			r.bottom.toFloat(), intArrayOf(material.shine, material.edge, material.shade, material.edge),
			floatArrayOf(0f, .24f, .82f, 1f), Shader.TileMode.CLAMP,
		)
	}

	override fun draw(canvas: Canvas) {
		if (bounds.isEmpty) return
		if (!preview && !outlineOnly && !selected && material.blurDp > 0f) {
			val save = canvas.save()
			try {
				canvas.clipPath(clip)
				if (!drawArtwork(canvas)) canvas.drawColor(material.solid)
			} finally {
				canvas.restoreToCount(save)
			}
		}
		super.draw(canvas)
		if (material.raised) {
			rim.strokeWidth = density * 5f
			rim.alpha = 105
			val save = canvas.save()
			canvas.clipPath(clip)
			canvas.drawRoundRect(area, radius, radius, rim)
			canvas.restoreToCount(save)
		}
		rim.alpha = 255
		rim.strokeWidth = density
		canvas.drawRoundRect(area, radius, radius, rim)
	}

	private fun drawArtwork(canvas: Canvas): Boolean {
		if (Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated || unsupported) return false
		val wallpaper = host.rootView.findViewById<View>(R.id.app_background) ?: return false
		if (!wallpaper.isShown) return false
		val art = wallpaper.background as? MiyorareHeaderShapeDrawable ?: return false
		if (!art.canFrost || art.bounds.isEmpty) return false
		return try {
			val renderer = frost ?: ArtworkBlur(material.blurDp * density).also { frost = it }
			renderer.draw(canvas, host, origin, wallpaper, art, bounds)
			true
		} catch (_: RuntimeException) {
			unsupported = true
			frost = null
			false
		}
	}
}

/** Retain only a clipped display list of the authored wallpaper, never a bitmap of UI content. */
@RequiresApi(31)
private class ArtworkBlur(radius: Float) {
	private val node = RenderNode("Surface artwork").apply {
		setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
	}
	private val from = IntArray(2)
	private val to = IntArray(2)
	private var previous: MiyorareHeaderShapeDrawable? = null
	private var left = 0
	private var top = 0
	private val source = Rect()

	fun draw(canvas: Canvas, host: View, origin: IntArray?, wallpaper: View, art: MiyorareHeaderShapeDrawable, bounds: Rect) {
		wallpaper.getLocationInWindow(from)
		if (origin == null) host.getLocationInWindow(to) else origin.copyInto(to)
		val x = from[0] - to[0] - bounds.left
		val y = from[1] - to[1] - bounds.top
		if (!node.hasDisplayList() || previous !== art || x != left || y != top ||
			source != art.bounds || node.width != bounds.width() || node.height != bounds.height()) {
			node.setPosition(0, 0, bounds.width(), bounds.height())
			val recording = node.beginRecording()
			try {
				recording.translate(x.toFloat(), y.toFloat())
				art.draw(recording)
			} finally {
				node.endRecording()
			}
			previous = art
			source.set(art.bounds)
			left = x
			top = y
		}
		canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
		canvas.drawRenderNode(node)
	}
}
