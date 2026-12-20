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
import androidx.compose.ui.test.onNodeWithContentDescription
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
	val opacity = MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY
	val design = MiyorareAppearance.KEY_DESIGN_STYLE
	val app = PreferenceManager.getDefaultSharedPreferences(context)
	val oldDesign = app.getString(design, null)
	try {
		assertTrue(app.edit().putString(design, MiyorareDesignStyle.MODERN.name).commit())
		assertTrue(prefs.edit().clear().putString(key, "unknown").commit())
		assertEquals(Border.DEFAULT, settings.miyorareFavouritesCardBorderStyle)
		assertEquals("unknown", prefs.getString(key, null))
		for (retired in listOf("FILIGREE", "KINTSUGI", "KINTSUGI_ATELIER", "LACQUER_TRACE")) {
			assertTrue(prefs.edit().putString(key, retired).putInt(AppSettings.KEY_GRID_SIZE, 125).commit())
			val before = prefs.all.toMutableMap()
			assertEquals(Border.DEFAULT, AppSettings(isolated).miyorareFavouritesCardBorderStyle)
			assertEquals("DEFAULT", prefs.getString(key, null))
			// The first AppSettings initialization above may seed the design and preload defaults.
			for ((name, value) in before) if (name != key) assertEquals(value, prefs.all[name])
		}
		for (regular in Border.regularStyles) {
			assertTrue(prefs.edit().putString(key, regular.name).commit())
			assertEquals(regular, AppSettings(isolated).miyorareFavouritesCardBorderStyle)
			assertEquals(regular.name, prefs.getString(key, null))
		}
		assertTrue(prefs.edit().putString(key, "THIN").commit())
		runComposeUiTest {
			val open = mutableStateOf(true)
			val editOpacity = mutableStateOf(false)
			setContent {
				MaterialTheme {
					if (open.value) FavouritesBorderPicker(prefs) { open.value = false }
					if (editOpacity.value) TitleOpacityPicker(prefs, Border.GRADIENT) { editOpacity.value = false }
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
			fun scrollToStyle(style: Border) {
				val headers = if (style.animated) 2 else 1
				onNode(hasScrollToIndexAction()).performScrollToIndex(style.ordinal + headers)
			}
			onNodeWithText(context.getString(R.string.miyorare_favourites_border_regular)).assertIsDisplayed()
			option(Border.THIN).assertIsSelected()
			onNode(hasScrollToIndexAction()).performScrollToIndex(1 + Border.regularStyles.size)
			onNodeWithText(context.getString(R.string.miyorare_favourites_border_animated)).assertIsDisplayed()
			option(Border.SINGLE_FLOW).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
			onNodeWithContentDescription(context.getString(R.string.miyorare_favourites_border_info))
				.assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
			onNodeWithText(context.getString(R.string.miyorare_favourites_border_power)).assertIsDisplayed()
			tap(android.R.string.ok)
			option(Border.SINGLE_FLOW).assertIsSelected()
			assertEquals("THIN", prefs.getString(key, null))
			for (style in Border.entries) {
				scrollToStyle(style)
				option(style).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
				option(style).assertIsSelected()
				assertEquals("THIN", prefs.getString(key, null))
			}
			tap(android.R.string.cancel)
			assertEquals("THIN", prefs.getString(key, null))
			reopen()
			option(Border.THIN).assertIsSelected()
			scrollToStyle(Border.COMET)
			option(Border.COMET).performSemanticsAction(SemanticsActions.OnClick)
			tap(R.string.apply)
			assertEquals(Border.COMET, AppSettings(isolated).miyorareFavouritesCardBorderStyle)
			assertTrue(prefs.edit().commit())
			val xml = File(context.dataDir, "shared_prefs/$store.xml").readText()
			assertTrue("""<string name="$key">COMET</string>""" in xml)
			reopen()
			option(Border.COMET).assertIsSelected()
			tap(R.string.reset)
			option(Border.DEFAULT).assertIsSelected()
			tap(android.R.string.cancel)
			assertEquals(Border.COMET, settings.miyorareFavouritesCardBorderStyle)
			reopen()
			tap(R.string.reset)
			tap(R.string.apply)
			assertEquals("DEFAULT", prefs.getString(key, null))
			assertFalse(open.value)

			fun slider() = onNodeWithContentDescription(context.getString(R.string.favourites_title_opacity))
			fun setPercent(value: Int) {
				slider().assertIsDisplayed().performSemanticsAction(SemanticsActions.SetProgress) { it(value.toFloat()) }
				onNodeWithText("$value%").assertIsDisplayed()
			}
			runOnIdle { editOpacity.value = true }
			onNodeWithText("50%").assertIsDisplayed()
			setPercent(0)
			tap(android.R.string.cancel)
			assertFalse(prefs.contains(opacity))
			runOnIdle { editOpacity.value = true }
			setPercent(100)
			tap(R.string.apply)
			assertEquals(100, prefs.getInt(opacity, -1))
			runOnIdle { editOpacity.value = true }
			onNodeWithText("100%").assertIsDisplayed()
			tap(R.string.reset)
			onNodeWithText("50%").assertIsDisplayed()
			assertEquals(100, prefs.getInt(opacity, -1))
			tap(R.string.apply)
			assertEquals(50, prefs.getInt(opacity, -1))
			assertEquals("DEFAULT", prefs.getString(key, null))
		}
		assertTrue(prefs.edit().putInt(opacity, 17).putString(key, "COLOR_WAVE").commit())
		assertEquals(Border.COLOR_WAVE, settings.miyorareFavouritesCardBorderStyle)
		settings.resetMiyorareAppearance()
		assertEquals(50, prefs.getInt(opacity, -1))
		assertEquals("DEFAULT", prefs.getString(key, null))
	} finally {
		app.edit().putString(design, oldDesign).commit()
		context.deleteSharedPreferences(store)
	}
}
