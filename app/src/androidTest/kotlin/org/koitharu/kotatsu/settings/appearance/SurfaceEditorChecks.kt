package org.koitharu.kotatsu.settings.appearance

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.viewinterop.AndroidView
import org.koitharu.kotatsu.core.ui.NavigationArtwork
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.*
import org.koitharu.kotatsu.core.ui.MiyorareHeaderShapeDrawable
import org.koitharu.kotatsu.core.ui.StyledSurface
import org.koitharu.kotatsu.core.ui.SurfaceTokens
import org.koitharu.kotatsu.core.ui.adaptiveGlass
import org.koitharu.kotatsu.core.ui.matteAcrylic
import org.koitharu.kotatsu.core.ui.material
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.resolveMiyorareThemeColors
import org.koitharu.kotatsu.core.ui.surfaceTokens
import org.koitharu.kotatsu.settings.ThemePanel
import org.koitharu.kotatsu.settings.compose.MiyorareThemePreview

/** Exercise the appearance controls without touching the app's preferences or wallpaper. */
internal class InlineThemePanelChecks(private val compose: ComposeContentTestRule) : AutoCloseable {
	private val app = InstrumentationRegistry.getInstrumentation().targetContext
	private val sandbox = kotlin.io.path.createTempDirectory(app.cacheDir.toPath(), "theme-").toFile()
	private val prefs = app.getSharedPreferences(sandbox.name, Context.MODE_PRIVATE)
	private val dark = mutableStateOf(true)
	private var picked = false
	private var removed = false
	private var reset = false

	override fun close() {
		app.deleteSharedPreferences(sandbox.name)
		sandbox.deleteRecursively()
	}

	private fun render(preset: MiyorareThemePreset) {
		prefs.edit()
			.putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
			.putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
			.putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#D62232")
			.putBoolean(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC, false)
			.putString(AppSettings.KEY_THEME, "2")
			.apply()
		compose.setContent {
			val host = LocalContext.current
			val context = androidx.compose.runtime.remember(host) {
				object : ContextWrapper(host) {
					override fun getFilesDir() = sandbox
					override fun getSharedPreferences(name: String, mode: Int) = prefs
				}
			}
			CompositionLocalProvider(
				LocalContext provides context,
				LocalLayoutDirection provides LayoutDirection.Rtl,
				LocalDensity provides Density(LocalDensity.current.density, 1.45f),
			) {
				MiyorareThemePreview(dark.value) {
					Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
						ThemeDisclosure(
							"A long theme name · Follow system", MaterialTheme.shapes.large,
							expanded = true, reduceMotion = true, onToggle = {},
						) {
							ThemePanel(0, { picked = true }, { removed = true }, { reset = true })
						}
					}
				}
			}
		}
	}

	private fun row(id: Int) = compose.onNodeWithText(app.getString(id))
	private fun click(id: Int) = row(id).performSemanticsAction(SemanticsActions.OnClick)
	private fun layout(text: String): TextLayoutResult {
		val results = mutableListOf<TextLayoutResult>()
		compose.onNodeWithText(text, useUnmergedTree = true)
			.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
		return results.single().also { layout ->
			val last = layout.lineCount - 1
			val info = "$text (${layout.size}, ${layout.lineCount} lines, ${layout.layoutInput.constraints})"
			assertEquals(info, text.length, layout.getLineEnd(last))
			assertTrue(info, layout.getLineBottom(last) <= layout.size.height + 1f)
			for (line in 0..last) {
				assertFalse(info, layout.isLineEllipsized(line))
				// Both edges include paragraph alignment. Compare the span with the measured text width.
				val width = layout.getLineRight(line) - layout.getLineLeft(line)
				assertTrue("$info line $line: $width", width <= layout.size.width + 1f)
			}
		}
	}

	fun checkPalette(preset: MiyorareThemePreset) {
		render(preset)
		for (night in listOf(true, false)) {
			compose.runOnIdle {
				prefs.edit().putString(AppSettings.KEY_THEME, if (night) "2" else "1").apply()
				dark.value = night
			}
			val colors = resolveMiyorareThemeColors(
				MiyorareModernPaletteSource.MATCH_THEME, preset, "#D62232",
				darkTheme = night, amoled = false, effectLevel = VisualEffectLevel.BALANCED,
			).colorScheme
			val title = layout(app.getString(R.string.appearance_topic_theme))
			assertEquals(LayoutDirection.Rtl, title.layoutInput.layoutDirection)
			assertEquals(colors.onSurface.toArgb(), title.layoutInput.style.color.toArgb())
			layout("A long theme name · Follow system")
			val selected = layout(app.getString(R.string.miyorare_design_modern))
			assertEquals(colors.onPrimary.toArgb(), selected.layoutInput.style.color.toArgb())
			val chip = row(R.string.miyorare_design_modern).performScrollTo().captureToImage()
			val pixels = chip.toPixelMap()
			assertEquals(colors.primary.toArgb(), pixels[chip.width / 10, chip.height / 2].toArgb())
			val conditions = AppearanceConditions(modern = true, custom = preset == MiyorareThemePreset.CUSTOM)
			for (id in AppearanceTopic.THEME.controls) {
				if (conditions.hintFor(id) == null) layout(app.getString(id)) else row(id).assertDoesNotExist()
			}
			row(R.string.miyorare_reset_appearance).performScrollTo().assertIsDisplayed()
		}
	}

	fun existingControlsKeepTheirPreferencesAndCallbacks() {
		val dir = File(sandbox, "miyorare/custom-background").apply { mkdirs() }
		val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
		for (name in listOf("wallpaper.jpg", "wallpaper_blur.jpg", "wallpaper_preview.jpg")) {
			File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
		}
		render(MiyorareThemePreset.CUSTOM)
		click(R.string.miyorare_custom_background_choose)
		assertTrue(picked)
		compose.onNodeWithContentDescription(app.getString(R.string.miyorare_custom_background_preview)).assertExists()
		click(R.string.miyorare_custom_accent)
		compose.onNode(hasSetTextAction()).performTextReplacement("#EE1122")
		click(android.R.string.ok)
		assertEquals("#EE1122", prefs.getString(MiyorareAppearance.KEY_CUSTOM_ACCENT, null))
		click(R.string.miyorare_custom_background_use_colors)
		assertTrue(prefs.getBoolean(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC, false))
		row(R.string.miyorare_custom_accent).assertDoesNotExist()
		click(R.string.miyorare_custom_background_intensity)
		click(R.string.miyorare_custom_background_intensity_vivid)
		assertEquals("VIVID", prefs.getString(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_INTENSITY, null))
		click(R.string.miyorare_custom_background_remove)
		assertTrue(removed)
		click(R.string.miyorare_settings_icon_style)
		click(R.string.miyorare_settings_icon_classic)
		assertEquals("MATERIAL_3", prefs.getString(MiyorareAppearance.KEY_SETTINGS_ICON_STYLE, null))
		click(R.string.miyorare_settings_icon_custom)
		assertEquals("MATERIAL_3", prefs.getString(MiyorareAppearance.KEY_SETTINGS_ICON_STYLE, null))
		click(R.string.black_dark_theme)
		assertTrue(prefs.getBoolean(AppSettings.KEY_THEME_AMOLED, false))
		val originalMode = AppCompatDelegate.getDefaultNightMode()
		try {
			click(R.string.follow_system)
			assertEquals("-1", prefs.getString(AppSettings.KEY_THEME, null))
		} finally {
			compose.runOnIdle { AppCompatDelegate.setDefaultNightMode(originalMode) }
		}
		click(R.string.visual_effects_full)
		assertEquals("FULL", prefs.getString(VisualEffectPreferences.KEY_LEVEL, null))
		compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
			.performSemanticsAction(SemanticsActions.SetProgress) { it(110f) }
		assertEquals(110, prefs.getInt(AppSettings.KEY_UI_SCALE, 0))
		compose.onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(0)
		click(R.string.miyorare_theme_sakura)
		assertEquals("SAKURA", prefs.getString(MiyorareAppearance.KEY_THEME_PRESET, null))
		val source = MiyorareModernPaletteSource.getAvailableList()[1]
		val label = app.getString(R.string.miyorare_palette_classic_format, app.getString(source.classicScheme!!.titleResId))
		compose.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.OnClick)
		assertEquals(source.name, prefs.getString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, null))
		click(R.string.miyorare_design_classic)
		assertEquals("CLASSIC", prefs.getString(MiyorareAppearance.KEY_DESIGN_STYLE, null))
		row(R.string.miyorare_modern_visual_theme).assertDoesNotExist()
		row(R.string.color_theme).assertExists()
		val scheme = ColorScheme.getAvailableList().first { it != ColorScheme.default }
		click(scheme.titleResId)
		assertEquals(scheme.name, prefs.getString(AppSettings.KEY_COLOR_THEME, null))
		click(R.string.miyorare_reset_appearance)
		assertFalse(reset)
		click(R.string.reset)
		assertTrue(reset)
	}
}

internal fun checkSurfaceEditor(compose: ComposeContentTestRule) {
	val initial = SurfaceStyles(SurfaceChoice(SurfaceStyle.LIQUID))
	var applied: SurfaceStyles? = null
	val context = InstrumentationRegistry.getInstrumentation().targetContext
	compose.setContent {
		CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
			MaterialTheme {
				val colors = MaterialTheme.colorScheme
				val tokens = SurfaceTokens(colors.surface.toArgb(), colors.onSurface.toArgb(),
					colors.primary.toArgb(), colors.onPrimary.toArgb(), colors.outline.toArgb())
				// Constrain the available height as in landscape with the keyboard visible.
				Box(Modifier.size(640.dp, 240.dp)) {
					SurfaceEditor(initial.encode(), tokens) { applied = it; true }
				}
			}
		}
	}
	fun button(id: Int) = compose.onNodeWithText(context.getString(id)).performScrollTo()
	button(R.string.surface_style_apply).assertIsNotEnabled()
	fun control(tag: String) = compose.onNodeWithTag(tag).performScrollTo()
	control("preset-FULL").performClick()
	control("preset-LIGHT").performClick()
	control("preset-NAVIGATION").performClick()
	control("preset-DEFAULT").performClick()
	button(R.string.surface_style_reset).performClick()
	control("style-LIQUID").performClick().assertIsSelected()
	control("section-NAVIGATION").assertHasClickAction().performClick()
	button(R.string.surface_style_choose).assertIsDisplayed()
	compose.onNode(hasText(context.getString(R.string.surface_style_soft), substring = true) and isSelectable())
		.performScrollTo().assertIsDisplayed().performClick()
	compose.onNodeWithContentDescription(context.getString(R.string.surface_style_effect))
		.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(80f) }
	control("lock-NAVIGATION").performClick().assertIsOn()
	control("style-SOFT").assertIsNotEnabled()
	control("copy-NAVIGATION").performClick()
	control("to-SEARCH").assertIsDisplayed().performClick()
	control("section-SEARCH").performClick()
	control("style-SOFT").assertIsSelected()
	control("reset-SEARCH").performClick()
	control("style-LIQUID").assertIsSelected()
	control("lock-NAVIGATION").performClick().assertIsOff()
	button(R.string.surface_style_motion).performClick().assertIsOn()
	button(R.string.surface_style_economy).performClick().assertIsOn()
	compose.runOnIdle { assertNull(applied) }
	button(R.string.surface_style_apply).assertIsDisplayed().assertIsEnabled().performClick()
	compose.runOnIdle {
		val result = requireNotNull(applied)
		assertEquals(initial.main, result.main)
		assertEquals(SurfaceChoice(SurfaceStyle.SOFT, 80), result.resolve(SurfacePart.NAVIGATION))
		assertTrue(result.reduceMotion && result.economy)
		assertEquals(setOf(SurfacePart.NAVIGATION), result.overrides.keys)
		assertTrue(result.locked.isEmpty())
	}
}

// Pixel evidence uses only the bundled Sakura wallpaper and synthetic preview controls.
internal fun checkSurfacePixels(compose: ComposeContentTestRule) {
	val context = InstrumentationRegistry.getInstrumentation().targetContext
	val palettes = listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES).map { mode ->
		val config = Configuration(context.resources.configuration).apply {
			uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
		}
		requireNotNull(context.createConfigurationContext(config).miyorareViewPaletteFromPreferences())
	}
	val active = mutableStateOf(palettes.first())
	// A shader compilation error must fail this check even though the app can fall back.
	if (android.os.Build.VERSION.SDK_INT >= 33) {
		val glass = requireNotNull(SurfaceStyles(SurfaceChoice(SurfaceStyle.LIQUID, 100))
			.material(SurfacePart.NAVIGATION, active.value.surfaceTokens(), true, false, true))
		val blur = android.graphics.RenderEffect.createBlurEffect(
			glass.blurDp, glass.blurDp, android.graphics.Shader.TileMode.CLAMP,
		)
		assertNotNull(adaptiveGlass(glass, blur))
		val acrylic = requireNotNull(SurfaceStyles(SurfaceChoice(SurfaceStyle.ACRYLIC, 100))
			.material(SurfacePart.NAVIGATION, active.value.surfaceTokens(), true, false, true))
		assertNotNull(matteAcrylic(acrylic, 240f, 36f))
	}
	val choice = mutableStateOf(SurfaceStyle.LIQUID)
	val testStrip = mutableStateOf(false)
	val testGlass = mutableStateOf(false)
	val finishes = listOf(SurfaceStyle.LIQUID, SurfaceStyle.CALM, SurfaceStyle.LUMINOUS, SurfaceStyle.SOFT)
	lateinit var strip: FrameLayout
	compose.setContent {
		if (testGlass.value && android.os.Build.VERSION.SDK_INT >= 33) {
			// Constrain the tagged grid to the actual swatches, independent of the
			// Activity's root size and insets. Use the same RenderNode path as the app.
			Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
				Column(Modifier.testTag("glass-transmission")) {
					for (style in finishes) {
						val glass = requireNotNull(SurfaceStyles(SurfaceChoice(style, 100))
							.material(SurfacePart.SEARCH, active.value.surfaceTokens(), true, false, true))
						Box(Modifier.size(240.dp, 36.dp).drawWithCache {
							val w = size.width.toInt()
							val h = size.height.toInt()
							val radius = glass.blurDp * density
							val blur = android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP)
							val node = android.graphics.RenderNode("Neutral glass swatches")
							node.setPosition(0, 0, w, h)
							node.setRenderEffect(adaptiveGlass(glass, blur, w, h))
							val recording = node.beginRecording()
							try {
								recording.drawColor(android.graphics.Color.rgb(133, 133, 133))
								recording.clipRect(w / 2, 0, w, h)
								recording.drawColor(android.graphics.Color.rgb(245, 245, 245))
							} finally {
								node.endRecording()
							}
							onDrawBehind { drawIntoCanvas { it.nativeCanvas.drawRenderNode(node) } }
						})
					}
				}
			}
			return@setContent
		}
		if (testStrip.value) {
			AndroidView(modifier = Modifier.size(100.dp, 40.dp), factory = { ctx ->
				FrameLayout(ctx).also { parent ->
					strip = parent
					parent.addView(ImageView(ctx).apply {
						id = R.id.imageView_cover
						scaleType = ImageView.ScaleType.FIT_XY
						setImageBitmap(Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888).apply {
							setPixel(0, 0, palettes.first().surface)
							setPixel(1, 0, palettes.first().onSurface)
						})
					}, FrameLayout.LayoutParams(80, 24))
				}
			})
			return@setContent
		}
		val view = LocalView.current
		val palette = active.value
		DisposableEffect(view, palette) {
			val previous = view.background
			view.background = MiyorareHeaderShapeDrawable(
				palette, MiyorareHeaderShapeDrawable.Variant.FAVOURITES_TOP, view.resources.displayMetrics.density,
			)
			onDispose { view.background = previous }
		}
		Box(Modifier.size(340.dp, 370.dp)) {
			SurfacePreview(SurfaceStyles(SurfaceChoice(choice.value, 100), reduceMotion = true), palette.surfaceTokens())
		}
	}
	for (palette in palettes) {
		compose.runOnIdle { active.value = palette }
		val samples = mutableMapOf<SurfaceStyle, IntArray>()
		for (style in SurfaceStyle.entries) {
			compose.runOnIdle { choice.value = style }
			compose.waitForIdle()
			val bitmap = compose.onNodeWithTag("surface-preview").assertIsDisplayed().captureToImage().asAndroidBitmap()
			val pixels = IntArray(64 * 40) { i ->
				bitmap.getPixel((i % 64) * bitmap.width / 64, (i / 64) * bitmap.height / 40)
			}
			for ((other, baseline) in samples) {
				// Ignore tiny rounding changes. At least one channel must move by twelve levels.
				val changed = pixels.indices.count { i ->
					(0..16 step 8).any { shift ->
						kotlin.math.abs((pixels[i] shr shift and 255) - (baseline[i] shr shift and 255)) >= 12
					}
				}
				assertTrue("$style and $other should visibly differ ($changed samples)", changed > pixels.size / 20)
			}
			samples[style] = pixels
		}
		assertEquals(7, samples.size)
	}
	// Sample only our synthetic image, with separate window origins for rail and book.
	compose.runOnIdle { testStrip.value = true }
	compose.runOnIdle {
		var visible = true
		val artwork = NavigationArtwork(strip) { if (visible) strip else null }
		fun sample(x: Int): Int {
			val origin = IntArray(2)
			strip.getLocationInWindow(origin)
			origin[0] += x
			val tile = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
			artwork.draw(Canvas(tile), origin, Rect(0, 0, 8, 8))
			return tile.getPixel(4, 4)
		}
		artwork.onPreDraw()
		val first = artwork.frame
		assertEquals(palettes.first().surface, sample(4))
		assertEquals(palettes.first().onSurface, sample(68))
		artwork.onPreDraw()
		assertEquals(first, artwork.frame)
		strip.getChildAt(0).translationY = 16f
		artwork.onPreDraw()
		assertNotEquals(first, artwork.frame)
		assertEquals(0, sample(4))
		strip.getChildAt(0).translationY = 0f
		visible = false
		artwork.onPreDraw()
		assertEquals(0L, artwork.frame)
		assertEquals(0, sample(68))

		// A checked navigation tab is a pill inside the rail: the padded
		// child bounds show rail above and below it. The search rail keeps
		// its checked region reaching both edges. Interior pixels of the
		// checked region must have no inset border or shadow.
		val origin = IntArray(2).also(strip::getLocationInWindow)
		for (part in listOf(SurfacePart.NAVIGATION, SurfacePart.SEARCH)) {
			val finish = requireNotNull(SurfaceStyles(SurfaceChoice(SurfaceStyle.RAISED, 100))
				.material(part, palettes.first().surfaceTokens(), true, false, true))
			val image = Bitmap.createBitmap(240, 80, Bitmap.Config.ARGB_8888)
			val rail = StyledSurface(strip, finish, 32f, selection = { rect ->
				rect.set(14, 12, 96, 68)
				rect.offset(origin[0], origin[1])
			})
			rail.setBounds(0, 0, 240, 80)
			rail.draw(Canvas(image))
			if (part == SurfacePart.NAVIGATION) {
				for (y in 16..63) assertEquals(finish.selectedFace, image.getPixel(48, y))
				assertNotEquals(finish.selectedFace, image.getPixel(48, 7))
				assertNotEquals(finish.selectedFace, image.getPixel(48, 72))
				assertNotEquals(finish.selectedFace, image.getPixel(7, 40))
			} else {
				for (y in 7..72) assertEquals(finish.selectedFace, image.getPixel(48, y))
				assertEquals(finish.selectedFace, image.getPixel(7, 40))
				// The active and inactive spans must end on the same scanlines.
				for (y in 0 until image.height) {
					assertEquals(image.getPixel(170, y) ushr 24, image.getPixel(48, y) ushr 24)
				}
			}
			assertEquals(finish.selectedFace, image.getPixel(94, 40))
			assertNotEquals(finish.selectedFace, image.getPixel(94, 7))
			assertNotEquals(finish.selectedFace, image.getPixel(170, 40))
		}
	}
	if (android.os.Build.VERSION.SDK_INT >= 33) {
		compose.runOnIdle { testGlass.value = true }
		compose.waitForIdle()
		val grid = compose.onNodeWithTag("glass-transmission").assertIsDisplayed().assertWidthIsEqualTo(240.dp)
		val pixels = grid.captureToImage().asAndroidBitmap()
		assertEquals(with(compose.density) { 36.dp.roundToPx() } * finishes.size, pixels.height)
		for ((row, style) in finishes.withIndex()) {
			val y = pixels.height * (2 * row + 1) / (2 * finishes.size)
			// Keep the two transmission probes outside both diagonal reflections.
			val a = pixels.getPixel(pixels.width / 16, y)
			val b = pixels.getPixel(pixels.width * 2 / 3, y)
			val spread = (0..16 step 8).maxOf { shift -> (b shr shift and 255) - (a shr shift and 255) }
			assertTrue("$style lost the backdrop ($spread, $a to $b at y=$y, ${pixels.width}x${pixels.height})", spread >= 8)
			if (style == SurfaceStyle.LUMINOUS) {
				val peak = pixels.getPixel(pixels.width * 22 / 100, y)
				val shine = (0..16 step 8).maxOf { shift -> (peak shr shift and 255) - (a shr shift and 255) }
				assertTrue("Missing diagonal reflection ($shine)", shine >= 18)
			}
			if (style == SurfaceStyle.SOFT) {
				val calm = pixels.getPixel(pixels.width / 16, pixels.height * 3 / 8)
				val light = (0..16 step 8).maxOf { shift -> (a shr shift and 255) - (calm shr shift and 255) }
				assertTrue("Soft and calm glass need different tones ($light)", light >= 12)
			}
		}
	}
}
