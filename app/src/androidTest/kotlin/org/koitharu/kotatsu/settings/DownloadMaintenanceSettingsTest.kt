package org.koitharu.kotatsu.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.download.domain.maintenance.*
import org.koitharu.kotatsu.favourites.domain.RefreshCounts
import org.koitharu.kotatsu.favourites.ui.container.RefreshStatus
import org.koitharu.kotatsu.favourites.ui.container.progressText
import org.koitharu.kotatsu.settings.compose.MiyorareThemePreview
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import androidx.preference.PreferenceManager

class DownloadMaintenanceSettingsTest {
	@get:Rule val compose = createComposeRule()
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Test fun fastReindexCustomRedLight() = checkReindex(MiyorareThemePreset.CUSTOM, false)
	@Test fun fastReindexEmeraldDark() = checkReindex(MiyorareThemePreset.EMERALD, true)

	private fun checkReindex(preset: MiyorareThemePreset, dark: Boolean) {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val theme = MiyorareAppearance.KEY_THEME_PRESET
		val accent = MiyorareAppearance.KEY_CUSTOM_ACCENT
		val previous = listOf(theme, accent).associateWith { prefs.getString(it, null) }
		val state = MutableStateFlow<RefreshStatus?>(null)
		val counts = RefreshCounts(200, checked = 1)
		try {
			prefs.edit().putString(theme, preset.name).putString(accent, "#FF0000").commit()
			compose.setContent {
				MiyorareThemePreview(dark) {
					ReindexDownloadsItem(state, MaterialTheme.shapes.medium,
						{ state.value = RefreshStatus(counts) },
						{ state.value = RefreshStatus(counts, R.string.category_refresh_cancelled) },
						{ state.value = null })
				}
			}
			val action = compose.onNodeWithText(context.getString(R.string.category_scan_reindex))
			compose.onNodeWithText(context.getString(R.string.category_scan_fast)).assertExists()
			action.assertIsEnabled().performClick()
			action.assertIsNotEnabled()
			compose.onNodeWithText(counts.progressText(context)).assertExists()
			compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
			compose.onNodeWithText(context.getString(android.R.string.ok)).performClick()
			action.assertIsEnabled()
		} finally {
			prefs.edit().putString(theme, previous[theme]).putString(accent, previous[accent]).commit()
		}
	}

	@Test fun runningActionIsDisabledAndProgressIsVisible() {
		val state = MutableStateFlow(DownloadMaintenanceState(running = true, phase = DownloadMaintenancePhase.VERIFYING, scanned = 3, total = 10))
		var starts = 0
		compose.setContent { MaterialTheme { DownloadMaintenanceSettingsItem(state, MaterialTheme.shapes.medium) { starts++ } } }
		val action = compose.onNodeWithText(context.getString(R.string.download_maintenance_title))
		action.assertIsNotEnabled().performTouchInput { click() }
		compose.onNodeWithText(context.getString(R.string.download_maintenance_progress, 3, 10)).assertExists()
		assertEquals(0, starts)
		compose.runOnIdle { state.value = state.value.copy(running = false) }
		action.assertIsEnabled().performClick()
		assertEquals(1, starts)
	}

	@Test fun zeroRepairsStillReportsHealthyAndDetailsProtectPrivatePaths() {
		val items = listOf(
			DownloadMaintenanceItem("healthy", DownloadMaintenanceStatus.HEALTHY, DownloadMaintenanceReason.VERIFIED),
			DownloadMaintenanceItem("secret-private-path", DownloadMaintenanceStatus.AMBIGUOUS, DownloadMaintenanceReason.IDENTITY_UNKNOWN, isPrivate = true),
		)
		val state = MutableStateFlow(DownloadMaintenanceState(result = DownloadMaintenanceResult(items)))
		compose.setContent { MaterialTheme { DownloadMaintenanceSettingsItem(state, MaterialTheme.shapes.medium) {} } }
		compose.onNodeWithText(context.getString(R.string.download_maintenance_summary, 0, 1, 1, 0)).assertExists()
		compose.onNodeWithText(context.getString(R.string.download_maintenance_details)).performClick()
		compose.onNodeWithText(context.getString(R.string.download_maintenance_private_item)).assertExists()
		compose.onNodeWithText("secret-private-path").assertDoesNotExist()
	}
}
