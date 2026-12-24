package org.koitharu.kotatsu.core.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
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
import org.koitharu.kotatsu.core.prefs.SurfaceStyle
import org.koitharu.kotatsu.core.prefs.SurfaceStyles
import org.koitharu.kotatsu.core.util.ext.findActivity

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

// Draw below native controls so their icons, ripple, accessibility and hit bounds stay native.
internal class SurfaceRow(
	private val row: ViewGroup,
	items: List<View>,
	style: SurfaceMaterial,
	radius: Float,
) : GradientDrawable() {
	private val area = Rect()
	private val capsules = items.map { it to StyledSurface(it, style, radius) }

	override fun draw(canvas: Canvas) {
		for ((child, surface) in capsules) {
			if (!child.isShown || child.width == 0 || child.height == 0 || child.parent == null) continue
			child.getDrawingRect(area)
			row.offsetDescendantRectToMyCoords(child, area)
			surface.setBounds(0, 0, area.width(), area.height())
			val save = canvas.save()
			canvas.translate(area.left.toFloat(), area.top.toFloat())
			surface.draw(canvas)
			canvas.restoreToCount(save)
		}
	}
}

/** One renderer for Views and Compose. Never blur the host, its children or the window. */
internal class StyledSurface(
	private val host: View,
	private val material: SurfaceMaterial,
	private val radius: Float,
	private val selected: Boolean = false,
	private val origin: IntArray? = null,
	private val preview: Boolean = false,
) : GradientDrawable() {
	private val density = host.resources.displayMetrics.density
	private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
	private val area = RectF()
	private val clip = Path()
	private val relief = Paint(Paint.ANTI_ALIAS_FLAG)
	private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		color = material.shade
	}
	private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
	private val bevel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
	private val depth = material.depth
	private val raised = material.raised
	private val brilliant = material.style == SurfaceStyle.LUMINOUS
	private val liquid = material.style == SurfaceStyle.LIQUID
	private val soft = material.style == SurfaceStyle.SOFT
	private val calm = material.style == SurfaceStyle.CALM
	private val matte = material.style == SurfaceStyle.ACRYLIC
	private var frost: ArtworkBlur? = null
	private var unsupported = false

	init {
		cornerRadius = radius
		setColor(if (selected) material.selection else material.fill)
	}

	override fun onBoundsChange(r: Rect) {
		super.onBoundsChange(r)
		if (r.isEmpty) return
		area.set(r)
		clip.reset()
		clip.addRoundRect(area, radius, radius, Path.Direction.CW)
		area.inset(density / 2, density / 2)
		val clear = opacity(material.edge, 0f)
		val top = r.top.toFloat()
		val bottom = r.bottom.toFloat()
		relief.shader = LinearGradient(
			0f, top, 0f, bottom,
			if (selected) intArrayOf(material.selectedCrest, material.selection, material.selection)
			else intArrayOf(material.crest, material.body, material.recess),
			floatArrayOf(0f, if (raised) .38f else .62f, 1f), Shader.TileMode.CLAMP,
		)
		if (brilliant) {
			// Keep the broad diagonal highlight on selected controls and solid navigation too.
			val base = if (selected) material.selection else material.body
			val peak = if (selected) material.selectedCrest else material.crest
			relief.shader = LinearGradient(
				area.left, top, area.right, bottom,
				intArrayOf(base, base, peak, base, base, peak),
				floatArrayOf(0f, .08f, .28f, .41f, .78f, 1f), Shader.TileMode.CLAMP,
			)
		}
		if (liquid || brilliant) {
			glint.shader = LinearGradient(
				area.left, top, area.right, bottom,
				intArrayOf(clear, material.shine, clear, material.edge, clear, material.shine, clear),
				floatArrayOf(0f, .105f, .33f, .54f, .68f, .91f, 1f), Shader.TileMode.CLAMP,
			)
		}
		rim.shader = LinearGradient(
			r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(),
			intArrayOf(material.shine, material.edge, material.shade, material.edge, material.shine),
			floatArrayOf(0f, .21f, .52f, .82f, 1f), Shader.TileMode.CLAMP,
		)
		bevel.shader = LinearGradient(
			0f, r.top.toFloat(), 0f, r.bottom.toFloat(),
			intArrayOf(material.shine, clear, clear, material.shade, material.edge),
			floatArrayOf(0f, .21f, .66f, .9f, 1f), Shader.TileMode.CLAMP,
		)
	}

	override fun draw(canvas: Canvas) {
		if (bounds.isEmpty) return
		if (depth > 0f && (!selected || raised)) {
			// A feathered exterior shadow without a software layer or a larger hit box.
			val save = canvas.save()
			canvas.clipOutPath(clip)
			canvas.translate(0f, density * depth * if (raised && !selected) 3.5f else 1.4f)
			val spread = density * if (raised && !selected) 13f else if (soft) 12f else 6f
			val alpha = material.shade ushr 24
			shadow.strokeWidth = spread
			shadow.alpha = alpha / 6
			canvas.drawRoundRect(area, radius, radius, shadow)
			shadow.strokeWidth = spread * .52f
			shadow.alpha = alpha / 3
			canvas.drawRoundRect(area, radius, radius, shadow)
			canvas.restoreToCount(save)
		}
		var painted = false
		if (depth > 0f && (selected || material.blurDp == 0f)) {
			canvas.drawPath(clip, relief)
			painted = true
		}
		if (!selected && material.blurDp > 0f) {
			val save = canvas.save()
			try {
				canvas.clipPath(clip)
				if (drawArtwork(canvas)) {
					painted = frost?.adaptive == true
				} else if (!preview || Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated || unsupported) {
					canvas.drawPath(clip, relief)
					painted = true
				}
			} finally {
				canvas.restoreToCount(save)
			}
		}
		if (!painted) super.draw(canvas)
		if (depth == 0f) return
		val save = canvas.save()
		canvas.clipPath(clip)
		if (!matte && !calm && !soft) {
			// Keep reflections within the perimeter, away from labels and icons.
			val width = when {
				raised -> 18f
				brilliant -> 12f
				liquid -> 7f
				else -> 3f
			}
			bevel.strokeWidth = (width * density * depth).coerceAtMost(area.height() * .38f)
			bevel.alpha = if (brilliant || raised) 156 else 68
			canvas.drawRoundRect(area, radius, radius, bevel)
			if (raised || brilliant || liquid) {
				bevel.strokeWidth *= .46f
				bevel.alpha = if (brilliant) 196 else 124
				canvas.drawRoundRect(area, radius, radius, bevel)
			}
		}
		// Soft Glass has no hard outline. Its edge comes from the diffuse wash.
		if (soft) {
			canvas.restoreToCount(save)
			return
		}
		rim.alpha = if (calm) 130 else 255
		rim.strokeWidth = density * when {
			brilliant -> 1.55f
			liquid -> 1.1f
			raised -> .55f
			else -> .9f
		}
		canvas.drawRoundRect(area, radius, radius, rim)
		if (liquid || brilliant) {
			// Short, irregular highlights on the curved ends, outside the text band.
			glint.strokeWidth = density * depth * if (brilliant) 6.5f else 3.4f
			canvas.drawRoundRect(area, radius, radius, glint)
		}
		canvas.restoreToCount(save)
	}

	private fun wallpaperView(): View? {
		if (!preview) return host.rootView.findViewById(R.id.app_background)
		// The Settings wallpaper is on its root layout, not a child of the editor.
		var parent: View? = host
		while (parent != null) {
			if (parent.background is MiyorareHeaderShapeDrawable) return parent
			parent = parent.parent as? View
		}
		return null
	}

	private fun drawArtwork(canvas: Canvas): Boolean {
		if (Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated || unsupported) return false
		val wallpaper = wallpaperView() ?: return false
		if (!wallpaper.isShown) return false
		val art = wallpaper.background as? MiyorareHeaderShapeDrawable ?: return false
		if (!art.canFrost || art.bounds.isEmpty) return false
		return try {
			val renderer = frost?.takeIf { it.fits(bounds) }
				?: ArtworkBlur(material.blurDp * density, material, bounds).also { frost = it }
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
private class ArtworkBlur(radius: Float, material: SurfaceMaterial, bounds: Rect) {
	private val width = bounds.width()
	private val height = bounds.height()
	fun fits(area: Rect) = area.width() == width && area.height() == height
	private val blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
	private val treatment = if (Build.VERSION.SDK_INT >= 33) {
		try { adaptiveGlass(material, blur, width, height) } catch (_: RuntimeException) { null }
	} else null
	val adaptive get() = treatment != null
	private val node = RenderNode("Surface artwork").apply {
		setRenderEffect(treatment ?: blur)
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

// Preserve midtones and chroma. Compress only the luminance range that could wash out
// foreground ink. API 31–32 use the conservative full-backdrop fill over the same blur.
@RequiresApi(33)
internal fun adaptiveGlass(material: SurfaceMaterial, blur: RenderEffect, width: Int = 1, height: Int = 1): RenderEffect {
	val shader = RuntimeShader("""
		uniform shader artwork;
		layout(color) uniform half4 tint;
		uniform float ink;
		uniform float2 size;
		uniform float4 optics;
		uniform float2 gloss;
		layout(color) uniform half4 light;
		half4 main(float2 xy) {
			float2 uv = xy / size;
			float edge = 1.0 - smoothstep(0.0, 0.19, min(uv.y, 1.0 - uv.y));
			// Shift only the blurred wallpaper near a liquid edge. No second sample.
			float2 sampleAt = xy + (0.5 - uv) * size.y * (0.28 * edge * optics.x);
			float3 art = artwork.eval(sampleAt).rgb;
			float gray = dot(art, float3(0.2126, 0.7152, 0.0722));
			art = mix(art, float3(gray), optics.y);
			float3 base = mix(art, tint.rgb, tint.a);
			if (optics.z > 0.0) {
				// Fixed grain and a diffuse light falloff, stable while the list moves.
				float grain = fract(52.982 * fract(dot(floor(xy), float2(0.06711, 0.00584)))) - 0.5;
				base += optics.z * (grain * 0.055 + (0.5 - uv.y) * 0.115);
			}
			if (optics.w > 0.0) {
				float fog = smoothstep(0.0, 0.65, length(uv - float2(0.55, 0.70)));
				base = mix(base, light.rgb, optics.w * (0.05 + 0.17 * fog));
			}
			float glimmer = 0.0;
			if (gloss.y > 0.0) {
				float diagonal = uv.x + uv.y * 0.21;
				float band = 1.0 - smoothstep(0.0, 0.15, abs(diagonal - 0.37));
				float sweep = 1.0 - smoothstep(0.0, 0.26, abs(diagonal - 1.05));
				glimmer = gloss.y * (0.75 * band + 0.42 * sweep + 0.35 * (1.0 - uv.y));
				base = mix(base, tint.rgb, 0.56 * gloss.y);
				base = mix(base, light.rgb, min(glimmer, 0.87));
			}
			base = clamp(base, 0.0, 1.0);
			float3 rgb = toLinearSrgb(base);
			float y = dot(rgb, float3(0.2126, 0.7152, 0.0722));
			if (ink > 0.18) {
				float limit = max(0.001, (ink + 0.05) / 4.6 - 0.05);
				float ceiling = limit * (0.53 + 0.47 * y);
				ceiling *= 1.0 - optics.y * 0.46;
				float target = min(y, ceiling);
				rgb *= target / max(y, 0.00001);
			} else {
				float limit = min(0.999, (ink + 0.05) * 4.6 - 0.05);
				float target = max(y, limit + 0.32 * (1.0 - limit) * y);
				rgb += (1.0 - rgb) * ((target - y) / max(1.0 - y, 0.00001));
			}
			// Clearer glass at the lip. Leave the central text band contrast-limited.
			float3 face = fromLinearSrgb(rgb);
			float lip = min(1.0, gloss.x + glimmer);
			return half4(mix(face, base, edge * lip), 1.0);
		}
	""".trimIndent())
	shader.setColorUniform("tint", material.glass)
	shader.setColorUniform("light", opacity(material.shine, 1f))
	shader.setFloatUniform("size", width.toFloat(), height.toFloat())
	val optics = material.optics
	shader.setFloatUniform("optics", optics.refraction, optics.desaturation, optics.grain, optics.diffusion)
	val lip = if (material.style == SurfaceStyle.LIQUID) material.depth else 0f
	shader.setFloatUniform("gloss", lip, optics.reflection)
	shader.setFloatUniform("ink", luma(material.ink).toFloat())
	return RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(shader, "artwork"), blur)
}
