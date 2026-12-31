package org.koitharu.kotatsu.reader.ui.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.view.ContextThemeWrapper
import android.view.MenuInflater
import android.view.View
import android.widget.PopupMenu
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences

internal object OcrLayerChecks {
	fun drawAndRemove() = runBlocking(Dispatchers.Main) {
		val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_Kotatsu)
		val colors = OcrColors(context, false)
		val original = Bitmap.createBitmap(720, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(colors.ink) }
		val view = SubsamplingScaleImageView(context)
		val frame = Bitmap.createBitmap(720, 720, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(frame)
		try {
			view.layout(0, 0, 720, 720)
			view.setImage(ImageSource.cachedBitmap(original))
			view.draw(canvas)
			assertTrue(view.isReady)
			val box = Block(240, 240, 480, 480, "OK")
			val layer = OcrLayer(view, listOf(box), colors, true) { true }
			layer.setBounds(0, 0, 720, 720)
			view.overlay.add(layer)
			for (scale in listOf(1f, 1.5f)) {
				view.setScaleAndCenter(scale, PointF(380f, 360f))
				view.draw(canvas)
				val corner = requireNotNull(view.sourceToViewCoord(240f, 240f))
				assertEquals(colors.surface, frame.getPixel(corner.x.toInt() + 12, corner.y.toInt() + 12))
				assertEquals(colors.ink, frame.getPixel(corner.x.toInt() - 12, corner.y.toInt() - 12))
			}
			view.overlay.remove(layer)
			view.draw(canvas)
			assertTrue(frame.sameAs(original))
		} finally {
			view.recycle()
			frame.recycle()
			original.recycle()
		}
	}

	fun loadNativeReader() {
		TessBaseAPI().recycle()
	}

	fun inactiveMenuDoesNotStartWorkOrReadPrivateSettings() = runBlocking(Dispatchers.Main) {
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

	fun customRedAndEmeraldUseTheCurrentPalette() = runBlocking(Dispatchers.Main) {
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
