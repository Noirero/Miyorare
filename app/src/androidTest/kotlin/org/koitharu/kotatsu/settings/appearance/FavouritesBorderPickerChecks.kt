package org.koitharu.kotatsu.settings.appearance

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runComposeUiTest
import androidx.preference.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import java.io.File
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle as Border

@OptIn(ExperimentalTestApi::class)
internal fun checkFavouritesBorderPicker(context: Context) {
	val store = "test-favourites-border-picker"
	val isolated = object : ContextWrapper(context) {
		override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
			super.getSharedPreferences(store, mode)
	}
	val settings = AppSettings(isolated)
	val prefs = PreferenceManager.getDefaultSharedPreferences(isolated)
	val key = MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE
	val design = MiyorareAppearance.KEY_DESIGN_STYLE
	val app = PreferenceManager.getDefaultSharedPreferences(context)
	val oldDesign = app.getString(design, null)
	try {
		assertTrue(app.edit().putString(design, MiyorareDesignStyle.MODERN.name).commit())
		assertTrue(prefs.edit().clear().putString(key, "unknown").commit())
		assertEquals(Border.DEFAULT, settings.miyorareFavouritesCardBorderStyle)
		assertTrue(prefs.edit().putString(key, "THIN").commit())
		runComposeUiTest {
			val open = mutableStateOf(true)
			setContent {
				MaterialTheme {
					if (open.value) FavouritesBorderPicker(prefs) { open.value = false }
				}
			}
			fun option(style: Border) = onNode(hasText(context.getString(style.titleResId)) and isSelectable())
			fun tap(id: Int) {
				onNodeWithText(context.getString(id)).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
				waitForIdle()
			}
			fun reopen() = runOnIdle {
				assertFalse(open.value)
				open.value = true
			}
			option(Border.THIN).assertIsSelected()
			for (style in Border.entries) {
				onNode(hasScrollToIndexAction()).performScrollToIndex(style.ordinal)
				option(style).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
				option(style).assertIsSelected()
				assertEquals("THIN", prefs.getString(key, null))
			}
			tap(android.R.string.cancel)
			assertEquals("THIN", prefs.getString(key, null))
			reopen()
			option(Border.THIN).assertIsSelected()
			onNode(hasScrollToIndexAction()).performScrollToIndex(Border.KINTSUGI_ATELIER.ordinal)
			option(Border.KINTSUGI_ATELIER).performSemanticsAction(SemanticsActions.OnClick)
			tap(R.string.apply)
			assertEquals(Border.KINTSUGI_ATELIER, AppSettings(isolated).miyorareFavouritesCardBorderStyle)
			assertTrue(prefs.edit().commit())
			val xml = File(context.dataDir, "shared_prefs/$store.xml").readText()
			assertTrue("""<string name="$key">KINTSUGI_ATELIER</string>""" in xml)
			reopen()
			option(Border.KINTSUGI_ATELIER).assertIsSelected()
			tap(R.string.reset)
			option(Border.DEFAULT).assertIsSelected()
			tap(android.R.string.cancel)
			assertEquals(Border.KINTSUGI_ATELIER, settings.miyorareFavouritesCardBorderStyle)
			reopen()
			tap(R.string.reset)
			tap(R.string.apply)
			assertEquals("DEFAULT", prefs.getString(key, null))
			assertFalse(open.value)
		}
		assertTrue(prefs.edit().putString(key, "LACQUER_TRACE").commit())
		assertEquals(Border.LACQUER_TRACE, settings.miyorareFavouritesCardBorderStyle)
		settings.resetMiyorareAppearance()
		assertEquals("DEFAULT", prefs.getString(key, null))
	} finally {
		app.edit().putString(design, oldDesign).commit()
		context.deleteSharedPreferences(store)
	}
}
