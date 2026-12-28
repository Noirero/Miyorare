package org.koitharu.kotatsu.settings.discord

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.core.content.ContextCompat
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
import org.koitharu.kotatsu.scrobbling.discord.DiscordActivity
import org.koitharu.kotatsu.scrobbling.discord.DiscordApps
import org.koitharu.kotatsu.scrobbling.discord.DiscordContentKind
import org.koitharu.kotatsu.scrobbling.discord.DiscordFailureCode
import org.koitharu.kotatsu.scrobbling.discord.DiscordFailureEntry
import org.koitharu.kotatsu.scrobbling.discord.DiscordMemberDisplay
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceOptions
import org.koitharu.kotatsu.scrobbling.discord.DiscordProvider
import org.koitharu.kotatsu.scrobbling.discord.DiscordTransportStatus
import org.koitharu.kotatsu.scrobbling.discord.discordPresenceLabels
import org.koitharu.kotatsu.settings.compose.SettingsGroup

class DiscordConnectionColorsTest {
	@get:Rule val compose = createComposeRule()
	private lateinit var apps: DiscordApps

	@Before
	fun setUp() {
		apps = DiscordApps(listOf(
			DiscordProvider("com.discord", "Service", 1, "Discord"),
			DiscordProvider("org.example.chat", "Service", 2, "II-Discord"),
		), "com.discord")
	}

	@Test
	fun customRedRecoveryKeepsSharingOff() = checkRecovery(MiyorareThemePreset.CUSTOM)

	@Test
	fun emeraldRecoveryKeepsSharingOff() = checkRecovery(MiyorareThemePreset.EMERALD)

	private fun checkRecovery(preset: MiyorareThemePreset) {
		val colors = colorsFor(preset)
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val pending = mutableStateOf(true)
		val stored = mutableStateOf(true)
		var changes = 0
		compose.setContent {
			MaterialTheme(colorScheme = colors) {
				DiscordRpcSwitch(stored.value, pending.value) {
					changes++
					stored.value = it
				}
			}
		}
		val toggle = compose.onNode(isToggleable(), useUnmergedTree = true)
		toggle.assertIsNotEnabled().assertIsOff()
		val message = context.getString(R.string.discord_restore_pending)
		compose.onNodeWithText(message).assertIsDisplayed()
		assertEquals(colors.onSurfaceVariant.copy(alpha = 0.48f).toArgb(), textColor(message))
		compose.runOnIdle {
			stored.value = false
			pending.value = false
		}
		compose.onNodeWithText(message).assertDoesNotExist()
		toggle.assertIsEnabled().assertIsOff()
		compose.runOnIdle { assertEquals(0, changes) }
		toggle.performClick().assertIsOn()
		compose.runOnIdle { assertEquals(1, changes) }
	}

	@Test
	fun customRedConnectionRows() = checkRows(MiyorareThemePreset.CUSTOM)

	@Test
	fun emeraldConnectionRows() = checkRows(MiyorareThemePreset.EMERALD)

	private fun colorsFor(preset: MiyorareThemePreset) = resolveMiyorareThemeColors(
		MiyorareModernPaletteSource.MATCH_THEME, preset, "#D62232",
		darkTheme = false, amoled = false, effectLevel = VisualEffectLevel.BALANCED,
	).colorScheme

	private fun textColor(text: String): Int {
		val layouts = mutableListOf<TextLayoutResult>()
		compose.onNodeWithText(text, useUnmergedTree = true)
			.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
		return layouts.single().layoutInput.style.color.toArgb()
	}

	private fun checkRows(preset: MiyorareThemePreset) {
		val colors = colorsFor(preset)
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		var tests = 0
		val selected = mutableStateOf(apps.selected)
		val status = mutableStateOf(DiscordTransportStatus.NOT_TRIED)
		compose.setContent {
			MaterialTheme(colorScheme = colors) {
				SettingsGroup {
					discordConnectionRows(status.value, apps.copy(selected = selected.value), { selected.value = it }) { tests++ }
				}
			}
		}
		fun color(id: Int): Int = textColor(context.getString(id))
		assertEquals(colors.onSurface.toArgb(), color(R.string.discord_provider))
		val testSubtitle = colors.primary.copy(alpha = 0.8f).toArgb()
		assertEquals(testSubtitle, color(R.string.discord_test_summary))
		assertEquals(colors.primary.toArgb(), color(R.string.discord_test))
		compose.onNodeWithText("Discord (com.discord)").performClick()
		compose.onNodeWithText("II-Discord (org.example.chat)").performClick()
		compose.runOnIdle {
			assertEquals("org.example.chat", selected.value)
			status.value = DiscordTransportStatus.READY
		}
		assertEquals(testSubtitle, color(R.string.discord_status_ready))
		compose.runOnIdle { status.value = DiscordTransportStatus.UPDATE_TIMEOUT }
		assertEquals(testSubtitle, color(R.string.discord_update_timeout))
		compose.onNodeWithText(context.getString(R.string.discord_test)).performClick()
		compose.runOnIdle { assertEquals(1, tests) }
	}

	@Test
	fun customRedFailureHistory() = checkHistory(MiyorareThemePreset.CUSTOM)

	@Test
	fun emeraldFailureHistory() = checkHistory(MiyorareThemePreset.EMERALD)

	private fun checkHistory(preset: MiyorareThemePreset) {
		val colors = colorsFor(preset)
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val entries = List(20) { index ->
			DiscordFailureEntry(index * 60_000L, when (index) {
				0 -> DiscordFailureCode.CLEAR_FAILED
				19 -> DiscordFailureCode.UPDATE_TIMEOUT
				else -> DiscordFailureCode.DISCONNECTED
			})
		}
		var cleared = false
		var dismissed = false
		compose.setContent {
			MaterialTheme(colorScheme = colors) {
				CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
					FailureHistoryDialog(entries, { cleared = true }, { dismissed = true })
				}
			}
		}
		fun entry(id: Int) = compose.onNodeWithText(context.getString(id), substring = true)
		entry(R.string.discord_update_timeout).assertIsDisplayed()
		entry(R.string.discord_failure_clear).performScrollTo().assertIsDisplayed()
		val clear = context.getString(R.string.discord_failure_history_clear)
		assertEquals(colors.onSurface.toArgb(), textColor(context.getString(R.string.discord_failure_history)))
		assertEquals(colors.primary.toArgb(), textColor(clear))
		compose.onNodeWithText(context.getString(android.R.string.ok)).assertIsDisplayed()
		compose.onNodeWithText(clear).assertIsDisplayed().performClick()
		compose.runOnIdle {
			assertEquals(true, cleared)
			assertEquals(true, dismissed)
		}
	}

	@Test
	fun customRedOverviewAndTabs() = checkOverview(MiyorareThemePreset.CUSTOM)

	@Test
	fun emeraldOverviewAndTabs() = checkOverview(MiyorareThemePreset.EMERALD)

	private fun checkOverview(preset: MiyorareThemePreset) {
		val colors = resolveMiyorareThemeColors(
			MiyorareModernPaletteSource.MATCH_THEME, preset, "#D62232",
			darkTheme = true, amoled = false, effectLevel = VisualEffectLevel.BALANCED,
		).colorScheme
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val tab = mutableStateOf(DiscordTab.APPEARANCE)
		val status = mutableStateOf(DiscordTransportStatus.CONNECTED)
		val paused = mutableStateOf(false)
		val enabled = mutableStateOf(true)
		var tested = false
		compose.setContent {
			MaterialTheme(colorScheme = colors) {
				Column(Modifier.verticalScroll(rememberScrollState())) {
					DiscordOverview(status.value, enabled.value, paused.value, DiscordPresenceOptions(),
						{ paused.value = !paused.value }, { tested = true })
					DiscordTabs(tab.value) { tab.value = it }
				}
			}
		}
		fun color(id: Int) = textColor(context.getString(id))
		fun click(id: Int) = compose.onNodeWithText(context.getString(id)).performScrollTo().performClick()
		assertEquals(ContextCompat.getColor(context, R.color.common_green), color(R.string.discord_connected))
		assertEquals(colors.onSurfaceVariant.toArgb(), color(R.string.discord_status_connected))
		assertEquals(colors.onPrimary.toArgb(), color(R.string.discord_quick_pause))
		assertEquals(colors.onSurfaceVariant.toArgb(), color(R.string.discord_online_tip_body))
		assertEquals(colors.onPrimaryContainer.toArgb(), color(R.string.discord_appearance))
		for (option in listOf(DiscordTab.PRIVACY, DiscordTab.ADVANCED)) {
			click(option.label)
			compose.runOnIdle { assertEquals(option, tab.value) }
			assertEquals(colors.onPrimaryContainer.toArgb(), color(option.label))
			assertEquals(colors.onSurfaceVariant.toArgb(), color(R.string.discord_appearance))
			assertEquals(colors.primary.toArgb(), color(R.string.discord_preview))
		}
		click(R.string.discord_quick_pause)
		assertEquals(colors.primary.toArgb(), color(R.string.discord_paused))
		compose.runOnIdle { status.value = DiscordTransportStatus.CLEAR_FAILED }
		assertEquals(colors.onSurfaceVariant.toArgb(), color(R.string.discord_failure_clear))
		assertEquals(colors.onPrimary.toArgb(), color(R.string.discord_resume))
		click(R.string.discord_resume)
		compose.runOnIdle {
			assertEquals(false, paused.value)
			status.value = DiscordTransportStatus.NOT_TRIED
		}
		assertEquals(colors.onSurfaceVariant.toArgb(), color(R.string.discord_status_not_tried))
		compose.runOnIdle { status.value = DiscordTransportStatus.READY }
		assertEquals(colors.onSurfaceVariant.toArgb(), color(R.string.discord_status_ready))
		compose.runOnIdle { status.value = DiscordTransportStatus.UPDATE_TIMEOUT }
		assertEquals(colors.onSurfaceVariant.toArgb(), color(R.string.discord_update_timeout))
		for ((reason, sensitive) in listOf(
			DiscordTransportStatus.SOURCE to R.string.discord_hidden_source,
			DiscordTransportStatus.PRIVATE to R.string.discord_hidden_private,
			DiscordTransportStatus.INCOGNITO to R.string.discord_hidden_incognito,
			DiscordTransportStatus.PEEK to R.string.discord_hidden_peek,
			DiscordTransportStatus.CATEGORY to R.string.discord_hidden_category,
			DiscordTransportStatus.NSFW to R.string.discord_hidden_nsfw,
		)) {
			compose.runOnIdle { status.value = reason }
			assertEquals(colors.onSurfaceVariant.toArgb(), color(R.string.discord_status_hidden))
			compose.onNodeWithText(context.getString(sensitive)).assertDoesNotExist()
		}
		click(R.string.discord_test)
		compose.runOnIdle {
			assertEquals(true, tested)
			enabled.value = false
		}
		assertEquals(ContextCompat.getColor(context, R.color.common_red), color(R.string.discord_off))
		compose.onNodeWithText(context.getString(R.string.discord_online_tip)).assertDoesNotExist()
		compose.onNodeWithText(context.getString(R.string.discord_preview_disabled)).assertExists()
		click(R.string.discord_appearance)
		compose.runOnIdle { assertEquals(DiscordTab.APPEARANCE, tab.value) }
	}

	@Test
	fun customRedAppearanceAndLivePreview() = checkAppearance(MiyorareThemePreset.CUSTOM)

	@Test
	fun emeraldAppearanceAndLivePreview() = checkAppearance(MiyorareThemePreset.EMERALD)

	private fun checkAppearance(preset: MiyorareThemePreset) {
		val colors = colorsFor(preset)
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val labels = context.discordPresenceLabels()
		val options = mutableStateOf(DiscordPresenceOptions(showButton = true))
		compose.setContent {
			MaterialTheme(colorScheme = colors) {
				Column(Modifier.verticalScroll(rememberScrollState())) {
					DiscordOverview(DiscordTransportStatus.NOT_TRIED, true, false, options.value, {}, {})
					DiscordAppearance(options.value, {}, {})
				}
			}
		}
		val title = context.getString(R.string.discord_preview_title)
		val source = context.getString(R.string.discord_preview_source)
		val watching = context.getString(R.string.discord_watching)
		val playing = context.getString(R.string.discord_playing)
		compose.onNodeWithText(context.getString(R.string.discord_activity_name)).assertDoesNotExist()
		assertEquals(colors.onSurface.toArgb(),
			textColor(context.getString(R.string.discord_activity_preview, watching, "🌸 Miyorare 🌸")))
		assertEquals(colors.onSurface.toArgb(), textColor(context.getString(R.string.discord_activity)))
		assertEquals(colors.primary.toArgb(), textColor(context.getString(R.string.discord_preview)))
		assertEquals(colors.onPrimaryContainer.toArgb(), textColor(source))
		assertEquals(colors.onPrimaryContainer.toArgb(), textColor(labels.button))
		assertEquals(colors.onSurfaceVariant.toArgb(), textColor(context.getString(R.string.discord_member_preview, watching, title)))
		compose.runOnIdle {
			options.value = options.value.copy(
				activity = DiscordActivity.PLAYING,
				memberDisplay = DiscordMemberDisplay.CHAPTER,
			)
		}
		val state = "📖 ${labels.kind(DiscordContentKind.MANGA)} · ${labels.chapterOnly(12)} · ${labels.pageOf(7, 20)}"
		assertEquals(colors.onSurface.toArgb(),
			textColor(context.getString(R.string.discord_activity_preview, playing, "🌸 Miyorare 🌸")))
		assertEquals(colors.onSurfaceVariant.toArgb(), textColor(context.getString(R.string.discord_member_preview, playing, state)))
		assertEquals("PDF", labels.kind(DiscordContentKind.PDF_TEXT))
		assertEquals("PDF", labels.kind(DiscordContentKind.PDF_IMAGE))
	}
}
