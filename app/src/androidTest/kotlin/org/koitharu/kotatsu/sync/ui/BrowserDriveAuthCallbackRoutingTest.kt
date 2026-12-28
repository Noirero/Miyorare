package org.koitharu.kotatsu.sync.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.resolveMiyorareThemeColors
import org.koitharu.kotatsu.sync.domain.DriveDeletion
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class BrowserDriveAuthCallbackRoutingTest {
	@get:Rule val compose = createComposeRule()

	@Test
	fun deletionMessagesReportOnlyTheOutcomeInEnglishAndIndonesian() {
		val base = ApplicationProvider.getApplicationContext<Context>()
		fun localized(language: String) = base.createConfigurationContext(
			Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) },
		)
		val en = localized("en")
		val id = localized("id")
		assertEquals("1 sync file remains on Google Drive. Try again.", DriveDeletion.Remaining(1).message(en))
		assertEquals("2 sync files remain on Google Drive. Try again.", DriveDeletion.Remaining(2).message(en))
		assertEquals("Masih ada 2 file sinkronisasi di Google Drive. Coba lagi.", DriveDeletion.Remaining(2).message(id))
		assertEquals("Could not verify that all sync files were deleted from Google Drive. Try again.",
			DriveDeletion.Unverified.message(en))
		assertEquals("Belum dapat dipastikan apakah semua file sinkronisasi di Google Drive sudah dihapus. Coba lagi.",
			DriveDeletion.Unverified.message(id))
		assertEquals("Sync data deleted from Google Drive", DriveDeletion.Deleted.message(en))
		assertEquals("Data sinkronisasi telah dihapus dari Google Drive.", DriveDeletion.Deleted.message(id))
	}

	@Test
	fun partialDeletionUsesCustomRed() = checkDialog(MiyorareThemePreset.CUSTOM, DriveDeletion.Remaining(1))

	@Test
	fun unverifiedDeletionUsesEmerald() = checkDialog(MiyorareThemePreset.EMERALD, DriveDeletion.Unverified)

	private fun checkDialog(preset: MiyorareThemePreset, result: DriveDeletion) {
		val colors = resolveMiyorareThemeColors(
			MiyorareModernPaletteSource.MATCH_THEME, preset, "#FC0000",
			darkTheme = false, amoled = false, effectLevel = VisualEffectLevel.BALANCED,
		).colorScheme
		var dismissed = false
		compose.setContent {
			MaterialTheme(colorScheme = colors) { DriveDeletionDialog(result) { dismissed = true } }
		}
		val context = ApplicationProvider.getApplicationContext<Context>()
		compose.onNodeWithText(result.message(context)).assertIsDisplayed()
		val button = context.getString(android.R.string.ok)
		val layouts = mutableListOf<TextLayoutResult>()
		compose.onNodeWithText(button, useUnmergedTree = true)
			.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
		assertEquals(colors.primary, layouts.single().layoutInput.style.color)
		compose.onNodeWithText(button).performClick()
		compose.runOnIdle { assertTrue(dismissed) }
	}

	@Test
	fun retiredDriveCallbackHasNoHandlerInThisApp() {
		val context = ApplicationProvider.getApplicationContext<Context>()
		val intent = Intent(Intent.ACTION_VIEW, Uri.parse("miyorare://google-drive-auth")).apply {
			setPackage(context.packageName)
			addCategory(Intent.CATEGORY_DEFAULT)
			addCategory(Intent.CATEGORY_BROWSABLE)
		}
		assertTrue(context.packageManager.queryIntentActivities(intent, 0).isEmpty())
	}
}
