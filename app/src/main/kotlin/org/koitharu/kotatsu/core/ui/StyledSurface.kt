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
	return context.surfaceMaterial(part, palette, solid)
}

internal fun Context.surfaceMaterial(
	part: SurfacePart,
	palette: MiyorareViewPalette? = null,
	solid: Boolean = false,
): SurfaceMaterial? {
	val activity = findActivity() as? BaseActivity<*> ?: return null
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
	artwork: NavigationArtwork? = null,
	selection: ((Rect) -> Unit)? = null,
): Modifier {
	if (material == null) return this
	val origin = IntArray(2)
	return onGloballyPositioned {
		val position = it.positionInWindow()
		origin[0] = position.x.toInt()
		origin[1] = position.y.toInt()
	}.drawWithCache {
		val drawable = StyledSurface(view, material, radius.toPx(), selected,
			origin = origin, preview = preview, artwork = artwork, selection = selection,
		)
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
	private val artwork: NavigationArtwork? = null,
	private val selection: ((Rect) -> Unit)? = null,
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
	private val segment = Rect()
	private val band = RectF()
	private val window = IntArray(2)
	private val accent = Paint().apply { color = material.selectedFace }
	private val depth = material.depth
	private val raised = material.raised
	private val brilliant = material.style == SurfaceStyle.LUMINOUS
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
		rim.strokeWidth = material.rimDp * density
		area.inset(rim.strokeWidth / 2, rim.strokeWidth / 2)
		val top = r.top.toFloat()
		val bottom = r.bottom.toFloat()
		relief.shader = LinearGradient(
			0f, top, 0f, bottom,
			if (selected) intArrayOf(material.selectedCrest, material.selectedFace, material.selectedFace)
			else intArrayOf(material.crest, material.body, material.recess),
			floatArrayOf(0f, if (raised) .38f else .62f, 1f), Shader.TileMode.CLAMP,
		)
		if (raised && !selected) {
			// A single bevel with a narrow lit shoulder and a deep lower edge.
			relief.shader = LinearGradient(
				0f, top, 0f, bottom,
				intArrayOf(material.crest, material.crest, material.body, material.body, material.recess),
				floatArrayOf(0f, .055f, .24f, .70f, 1f), Shader.TileMode.CLAMP,
			)
		}
		if (matte && !selected) {
			// Opaque even on the low-cost path. Never read wallpaper or covers.
			val gradient = LinearGradient(
				area.left, bottom, area.right, top,
				intArrayOf(material.recess, material.body, material.crest), null, Shader.TileMode.CLAMP,
			)
			relief.shader = if (Build.VERSION.SDK_INT >= 33 && material.optics.grain > 0f) {
				try { matteAcrylic(material, area.width(), area.height()) } catch (_: RuntimeException) { gradient }
			} else gradient
		}
		if (brilliant) {
			// Keep the broad diagonal highlight on selected controls and solid navigation too.
			val base = if (selected) material.selectedFace else material.body
			val peak = if (selected) material.selectedCrest else material.crest
			relief.shader = LinearGradient(
				area.left, top, area.right, bottom,
				intArrayOf(base, base, peak, base, base, peak),
				floatArrayOf(0f, .08f, .28f, .41f, .78f, 1f), Shader.TileMode.CLAMP,
			)
			// A continuous top light follows the whole checked region. A fixed
			// horizontal hot spot would land on the first label in every rail.
			accent.shader = LinearGradient(
				0f, top, 0f, bottom,
				material.selectedCrest, material.selectedFace, Shader.TileMode.CLAMP,
			)
		}
		val edge = material.edge
		rim.shader = LinearGradient(
			area.left, top, area.right, bottom,
			if (raised) intArrayOf(material.shine, edge, material.shade)
			else intArrayOf(material.shine, edge, material.shine, edge, material.shine),
			null, Shader.TileMode.CLAMP,
		)
	}

	override fun draw(canvas: Canvas) {
		if (bounds.isEmpty) return
		if (selected) {
			// Synthetic preview state only. Real controls share their parent rail.
			canvas.drawPath(clip, relief)
			return
		}
		if (depth > 0f) {
			val save = canvas.save()
			canvas.clipOutPath(clip)
			canvas.translate(0f, density * depth * if (raised) .45f else .8f)
			shadow.strokeWidth = density * depth * if (soft) 8f else if (raised) 1.3f else 2f
			shadow.alpha = (material.shade ushr 24) / if (raised) 4 else if (soft) 7 else 5
			canvas.drawRoundRect(area, radius, radius, shadow)
			canvas.restoreToCount(save)
		}
		var painted = false
		if (depth > 0f && material.blurDp == 0f) {
			canvas.drawPath(clip, relief)
			painted = true
		}
		if (material.blurDp > 0f) {
			val save = canvas.save()
			try {
				canvas.clipPath(clip)
				if (drawArtwork(canvas)) {
					painted = frost?.adaptive == true
				} else if (artwork == null && (!preview || Build.VERSION.SDK_INT < 31 ||
					!canvas.isHardwareAccelerated || unsupported)) {
					canvas.drawPath(clip, relief)
					painted = true
				}
			} finally {
				canvas.restoreToCount(save)
			}
		}
		// Navigation can be attached before the wallpaper. Use its contrast-checked
		// translucent fill over the live list until the artwork becomes available.
		if (!painted) super.draw(canvas)
		selection?.let { locate ->
			segment.setEmpty()
			locate(segment)
			if (!segment.isEmpty) {
				if (origin == null) host.getLocationInWindow(window) else origin.copyInto(window)
				segment.offset(-window[0], -window[1])
				val save = canvas.save()
				canvas.clipRect(bounds)
				canvas.clipPath(clip)
				if (material.navigation) {
					// The checked tab is a pill inside the rail, with the row's
					// own padding showing above and below it. Painting it to
					// the rail edges made it protrude past the silhouette.
					band.set(segment)
					val pill = band.height() / 2f
					canvas.drawRoundRect(band, pill, pill, accent)
				} else {
					// Round only the join. The outer end runs past the clip so
					// the rail owns the silhouette, with no nested perimeter.
					val snap = bounds.height() / 3
					val bend = minOf(area.height() * .42f, segment.width() * .33f)
					band.set(segment.left.toFloat(), bounds.top.toFloat(), segment.right.toFloat(), bounds.bottom.toFloat())
					if (segment.left - bounds.left < snap) band.left = bounds.left - bend
					if (bounds.right - segment.right < snap) band.right = bounds.right + bend
					canvas.drawRoundRect(band, bend, bend, accent)
				}
				canvas.restoreToCount(save)
			}
		}
		if (rim.strokeWidth > 0f) {
			rim.alpha = when {
				brilliant || raised -> 255
				calm || matte -> 65
				else -> 204
			}
			canvas.drawRoundRect(area, radius, radius, rim)
		}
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
		val frame = artwork?.frame ?: 0L
		val wallpaper = wallpaperView() ?: return false
		if (!wallpaper.isShown) return false
		val art = wallpaper.background as? MiyorareHeaderShapeDrawable ?: return false
		if (!art.canFrost || art.bounds.isEmpty) return false
		return try {
			val renderer = frost?.takeIf { it.fits(bounds) }
				?: ArtworkBlur(material.blurDp * density, material, bounds).also { frost = it }
			renderer.draw(canvas, host, origin, wallpaper, art, bounds, artwork, frame)
			true
		} catch (_: RuntimeException) {
			unsupported = true
			frost = null
			false
		}
	}
}

/** The display list is panel-sized and contains only wallpaper and optional cover art. */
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
	private var lastFrame = 0L

	fun draw(
		canvas: Canvas, host: View, origin: IntArray?, wallpaper: View,
		art: MiyorareHeaderShapeDrawable, bounds: Rect, artwork: NavigationArtwork?, frame: Long,
	) {
		wallpaper.getLocationInWindow(from)
		if (origin == null) host.getLocationInWindow(to) else origin.copyInto(to)
		val x = from[0] - to[0] - bounds.left
		val y = from[1] - to[1] - bounds.top
		if (!node.hasDisplayList() || lastFrame != frame || previous !== art || x != left || y != top ||
			source != art.bounds || node.width != bounds.width() || node.height != bounds.height()) {
			node.setPosition(0, 0, bounds.width(), bounds.height())
			val recording = node.beginRecording()
			try {
				val save = recording.save()
				recording.translate(x.toFloat(), y.toFloat())
				art.draw(recording)
				recording.restoreToCount(save)
				artwork?.draw(recording, to, bounds)
			} finally {
				node.endRecording()
			}
			lastFrame = frame
			previous = art
			source.set(art.bounds)
			left = x
			top = y
		}
		canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
		canvas.drawRenderNode(node)
	}
}

// Matte depth comes from the palette gradient and fine grain in one opaque fill.
@RequiresApi(33)
internal fun matteAcrylic(material: SurfaceMaterial, width: Float, height: Float): RuntimeShader {
	val shader = RuntimeShader("""
		layout(color) uniform half4 bright;
		layout(color) uniform half4 base;
		layout(color) uniform half4 deep;
		uniform float2 size;
		uniform float textureAmount;
		half4 main(float2 xy) {
			float2 uv = xy / size;
			float grain = fract(52.982 * fract(dot(floor(xy), float2(0.06711, 0.00584)))) - 0.5;
			float t = 0.66 * uv.x + 0.34 * (1.0 - uv.y) + grain * 0.11 * textureAmount;
			float3 pigment = mix(deep.rgb, base.rgb, smoothstep(0.0, 0.54, t));
			return half4(mix(pigment, bright.rgb, smoothstep(0.54, 1.0, t)), 1.0);
		}
	""".trimIndent())
	shader.setColorUniform("bright", material.crest)
	shader.setColorUniform("base", material.body)
	shader.setColorUniform("deep", material.recess)
	shader.setFloatUniform("size", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
	shader.setFloatUniform("textureAmount", material.optics.grain)
	return shader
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
		uniform float3 optics;
		uniform float gloss;
		layout(color) uniform half4 light;
		layout(color) uniform half4 accent;
		half4 main(float2 xy) {
			float2 uv = xy / size;
			// Follow the curved ends too, including the round search actions.
			float2 p = (xy - 0.5 * size) / size.y;
			float2 delta = float2(max(0.0, abs(p.x) - max(0.0, 0.5 * size.x / size.y - 0.5)), p.y);
			float edge = smoothstep(0.36, 0.50, length(delta));
			float2 shift = float2(sign(p.x) * delta.x, delta.y) * (edge * optics.x);
			float3 art = artwork.eval(xy - size.y * 0.17 * shift).rgb;
			float gray = dot(art, float3(0.2126, 0.7152, 0.0722));
			// Preserve local variation before tinting. In particular, a mostly
			// bright illustration must not collapse to one contrast-limited grey.
			float source = smoothstep(0.24, 0.98, gray);
			float clarity = 1.0 - tint.a;
			float chroma = 1.0 + 0.78 * clarity - 1.54 * optics.y - 0.80 * optics.z;
			art = clamp(float3(gray) + (art - gray) * chroma, 0.0, 1.0);
			float3 base = mix(art, tint.rgb, tint.a);
			// Frost scatters colour evenly. Soft glass diffuses more of the
			// palette light while retaining the source brightness variation.
			base = mix(base, light.rgb, 0.045 * optics.y + 0.39 * optics.z);
			base = mix(base, accent.rgb, 0.07 * optics.z);
			float glimmer = 0.0;
			if (gloss > 0.0) {
				// A narrow diagonal reflection changes the same fill, never its outline.
				float diagonal = uv.x + uv.y * 0.24;
				float band = 1.0 - smoothstep(0.012, 0.17, abs(diagonal - 0.34));
				float sweep = 1.0 - smoothstep(0.014, 0.135, abs(diagonal - 0.99));
				glimmer = gloss * (0.95 * band + 0.86 * sweep + 0.05 * (1.0 - uv.y));
				base = mix(base, accent.rgb, gloss * 0.24);
				base = mix(base, light.rgb, 0.84 * glimmer);
			}
			base = clamp(base, 0.0, 1.0);
			float3 rgb = toLinearSrgb(base);
			float y = dot(rgb, float3(0.2126, 0.7152, 0.0722));
			// Use the same contrast curve all the way to the boundary. A radial
			// blend back to uncorrected art would draw a pale ring around dark ink.
			if (ink > 0.18) {
				float limit = max(0.001, (ink + 0.05) / 4.6 - 0.05);
				// Scale the transmitted artwork into the readable range using
				// its original brightness, independent of the frosting and tint.
				float transmission = mix(0.28 + 0.72 * source, 0.09 + 0.40 * source, optics.y);
				transmission = mix(transmission, 0.58 + 0.42 * source, optics.z);
				float tone = mix(1.0, transmission, min(1.0, clarity * 1.8));
				tone = mix(tone, 0.10 + 0.39 * source, gloss);
				tone = mix(tone, 1.0, glimmer);
				float target = min(y, limit * tone);
				rgb *= target / max(y, 0.00001);
			} else {
				float limit = min(0.999, (ink + 0.05) * 4.6 - 0.05);
				float lift = mix(0.14 * y, 0.60 * source, clarity);
				lift = mix(lift, 0.12 + 0.34 * source, optics.y);
				lift = mix(lift, 0.57 + 0.43 * source, optics.z);
				lift = mix(lift, 1.0, glimmer);
				float target = max(y, limit + (1.0 - limit) * lift);
				rgb += (1.0 - rgb) * ((target - y) / max(1.0 - y, 0.00001));
			}
			return half4(fromLinearSrgb(rgb), 1.0);
		}
	""".trimIndent())
	shader.setColorUniform("tint", material.glass)
	shader.setColorUniform("accent", opacity(material.accent, 1f))
	shader.setColorUniform("light", opacity(material.shine, 1f))
	shader.setFloatUniform("size", width.toFloat(), height.toFloat())
	val optics = material.optics
	shader.setFloatUniform("optics", optics.refraction, optics.desaturation, optics.diffusion)
	shader.setFloatUniform("gloss", optics.reflection)
	shader.setFloatUniform("ink", luma(material.ink).toFloat())
	return RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(shader, "artwork"), blur)
}
