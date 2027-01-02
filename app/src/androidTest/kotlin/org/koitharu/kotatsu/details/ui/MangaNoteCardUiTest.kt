package org.koitharu.kotatsu.details.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.miyorareThemeColors

class MangaNoteCardUiTest {
	@get:Rule val compose = createComposeRule()

	@Test fun longNoteDefaultsToPreviewAndTogglesWithoutLosingText() {
		val note = (1..6).joinToString("\n") { "Line $it" }
		showNote(mutableStateOf(note))
		compose.onNodeWithText(label(R.string.details_notes)).assertExists()
		assertTrue(layout(note).isLineEllipsized(3))
		assertEquals(4, layout(note).lineCount)

		compose.onNodeWithText(label(R.string.expand)).performClick()
		assertEquals(6, layout(note).lineCount)
		assertFalse(layout(note).hasVisualOverflow)

		compose.onNodeWithText(label(R.string.collapse)).performClick()
		assertEquals(4, layout(note).lineCount)
		compose.onNodeWithText(label(R.string.expand)).assertExists()
	}

	@Test fun replacingAnExpandedNoteWithShortTextHidesBothControls() {
		val note = mutableStateOf((1..6).joinToString("\n") { "Line $it" })
		showNote(note)
		compose.onNodeWithText(label(R.string.expand)).performClick()

		compose.runOnIdle { note.value = "Short note" }
		assertEquals(1, layout("Short note").lineCount)
		compose.onNodeWithText(label(R.string.expand)).assertDoesNotExist()
		compose.onNodeWithText(label(R.string.collapse)).assertDoesNotExist()
	}

	@Test fun activeNoteRemainsReadableAcrossPalettesAtLargeRtlFontSize() {
		val variant = mutableStateOf(MiyorareThemePreset.CUSTOM to false)
		val note = mutableStateOf("ملاحظة 🌱")
		compose.setContent {
			val (preset, dark) = variant.value
			val colors = miyorareThemeColors(
				preset = preset,
				customAccent = "#D62232",
				darkTheme = dark,
				amoled = false,
				effectLevel = VisualEffectLevel.BALANCED,
			)
			CompositionLocalProvider(
				LocalLayoutDirection provides LayoutDirection.Rtl,
				LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.45f),
			) {
				MaterialTheme(colorScheme = colors.colorScheme) {
					NoteCard(note.value, MaterialTheme.colorScheme.primary)
				}
			}
		}
		for ((index, mode) in listOf(
			MiyorareThemePreset.CUSTOM to false,
			MiyorareThemePreset.EMERALD to false,
			MiyorareThemePreset.EMERALD to true,
		).withIndex()) {
			val previous = note.value
			val next = "ملاحظة $index 🌱"
			compose.runOnIdle {
				variant.value = mode
				note.value = next
			}
			compose.onNodeWithText(label(R.string.details_notes)).assertExists()
			compose.onNodeWithText(previous).assertDoesNotExist()
			assertFalse(layout(next).hasVisualOverflow)
		}
	}

	private fun showNote(note: androidx.compose.runtime.State<String>) {
		compose.setContent {
			MaterialTheme { NoteCard(note.value, MaterialTheme.colorScheme.primary) }
		}
	}

	private fun layout(note: String): TextLayoutResult {
		val results = mutableListOf<TextLayoutResult>()
		compose.onNodeWithText(note, useUnmergedTree = true)
			.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
		return results.single()
	}

	private fun label(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}
