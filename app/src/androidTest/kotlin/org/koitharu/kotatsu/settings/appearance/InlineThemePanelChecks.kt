package org.koitharu.kotatsu.settings.appearance

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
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
import org.koitharu.kotatsu.core.ui.resolveMiyorareThemeColors
import org.koitharu.kotatsu.settings.ThemePanel
import org.koitharu.kotatsu.settings.compose.MiyorareThemePreview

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
				val left = layout.getLineLeft(line)
				val right = layout.getLineRight(line)
				assertTrue("$info line $line: $left..$right", left >= -1f && right <= layout.size.width + 1f)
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
			for (id in AppearanceTopic.THEME.controls) {
				if (AppearanceConditions(modern = true, custom = preset == MiyorareThemePreset.CUSTOM).hintFor(id) == null) {
					layout(app.getString(id))
				} else row(id).assertDoesNotExist()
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
