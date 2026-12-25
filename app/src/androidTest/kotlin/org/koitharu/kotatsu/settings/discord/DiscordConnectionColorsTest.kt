package org.koitharu.kotatsu.settings.discord

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.resolveMiyorareThemeColors
import org.koitharu.kotatsu.scrobbling.discord.DiscordApps
import org.koitharu.kotatsu.scrobbling.discord.DiscordTransportStatus
import org.koitharu.kotatsu.settings.compose.SettingsGroup

class DiscordConnectionColorsTest {
	@get:Rule val compose = createComposeRule()
	private lateinit var apps: DiscordApps

	@Before
	fun setUp() {
		apps = DiscordApps(listOf("com.discord", "org.example.chat"), "com.discord")
	}

	@Test
	fun customRedConnectionRows() = checkRows(MiyorareThemePreset.CUSTOM)

	@Test
	fun emeraldConnectionRows() = checkRows(MiyorareThemePreset.EMERALD)

	private fun checkRows(preset: MiyorareThemePreset) {
		val colors = resolveMiyorareThemeColors(
			MiyorareModernPaletteSource.MATCH_THEME, preset, "#D62232",
			darkTheme = false, amoled = false, effectLevel = VisualEffectLevel.BALANCED,
		).colorScheme
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		var tests = 0
		compose.setContent {
			MaterialTheme(colorScheme = colors) {
				SettingsGroup {
					discordConnectionRows(DiscordTransportStatus.NOT_TRIED, apps, {}) { tests++ }
				}
			}
		}
		fun color(id: Int): Int {
			val layouts = mutableListOf<TextLayoutResult>()
			compose.onNodeWithText(context.getString(id), useUnmergedTree = true)
				.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
			return layouts.single().layoutInput.style.color.toArgb()
		}
		assertEquals(colors.onSurface.toArgb(), color(R.string.discord_provider))
		assertEquals(colors.onSurfaceVariant.toArgb(), color(R.string.discord_status_not_tried))
		assertEquals(colors.primary.toArgb(), color(R.string.discord_test))
		compose.onNodeWithText(context.getString(R.string.discord_test)).performClick()
		compose.runOnIdle { assertEquals(1, tests) }
	}
}
