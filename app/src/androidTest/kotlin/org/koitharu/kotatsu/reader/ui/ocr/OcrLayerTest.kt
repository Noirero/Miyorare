package org.koitharu.kotatsu.reader.ui.ocr

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.MenuInflater
import android.view.View
import android.widget.PopupMenu
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences

class OcrLayerTest {
	@Test fun inactiveMenuDoesNotStartWorkOrReadPrivateSettings() = runBlocking(Dispatchers.Main) {
		val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_Kotatsu)
		val owner = object : LifecycleOwner {
			override val lifecycle = LifecycleRegistry(this)
		}
		val menu = PopupMenu(context, View(context)).menu
		val provider = OcrMenu(context, owner, current = { null }, privateSpace = { error("unexpected read") })
		provider.onCreateMenu(menu, MenuInflater(context))
		provider.onPrepareMenu(menu)
		val action = requireNotNull(menu.findItem(R.id.action_manga_ocr))
		assertEquals(context.getString(R.string.ocr_off), action.title)
		assertEquals(false, action.isVisible)
		provider.onPause(owner)
	}

	@Test fun customRedAndEmeraldUseTheCurrentPalette() = runBlocking(Dispatchers.Main) {
		val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_Kotatsu)
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val keys = listOf(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
			MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareAppearance.KEY_CUSTOM_ACCENT)
		val saved = keys.associateWith { prefs.getString(it, null) }
		val accents = mutableListOf<Int>()
		try {
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				prefs.edit().putString(keys[0], MiyorareDesignStyle.MODERN.name).putString(keys[1], preset.name)
					.putString(keys[2], MiyorareModernPaletteSource.MATCH_THEME.name).putString(keys[3], "#D62232").commit()
				val palette = requireNotNull(context.miyorareViewPaletteFromPreferences())
				val colors = OcrColors(context, false)
				assertEquals(preset, palette.preset)
				assertEquals(palette.primary, colors.accent)
				assertEquals(palette.onPrimary, colors.onAccent)
				assertEquals(palette.surface, colors.surface)
				assertEquals(palette.onSurface, colors.ink)
				accents.add(colors.accent)
			}
			assertNotEquals(accents.first(), accents.last())
		} finally {
			prefs.edit().apply { saved.forEach { (key, value) -> putString(key, value) } }.commit()
		}
	}
}
