package org.koitharu.kotatsu.settings.appearance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.*
import org.koitharu.kotatsu.core.ui.SurfaceTokens

class SurfaceEditorTest {
	@get:Rule val compose = createComposeRule()

	@Test fun largeTextAndShortViewportKeepDraftActionsAccessibleUntilApply() {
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
		button(R.string.surface_style_navigation).assertHasClickAction().performClick()
		button(R.string.surface_style_choose).performClick()
		compose.onNode(hasText(context.getString(R.string.surface_style_soft), substring = true) and isSelectable())
			.performScrollTo().assertIsDisplayed().performClick()
		compose.onNodeWithContentDescription(context.getString(R.string.surface_style_effect))
			.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(80f) }
		button(R.string.surface_style_motion).performClick().assertIsOn()
		button(R.string.surface_style_economy).performClick().assertIsOn()
		compose.runOnIdle { assertNull(applied) }
		button(R.string.surface_style_apply).assertIsDisplayed().assertIsEnabled().performClick()
		compose.runOnIdle {
			val result = requireNotNull(applied)
			assertEquals(initial.main, result.main)
			assertEquals(SurfaceChoice(SurfaceStyle.SOFT, 80), result.resolve(SurfacePart.NAVIGATION))
			assertTrue(result.reduceMotion && result.economy)
		}
	}
}
