package org.koitharu.kotatsu.reader.ui.ocr

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.os.Build
import android.os.Process
import android.view.ContextThemeWrapper
import android.view.MenuInflater
import android.view.View
import android.widget.PopupMenu
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.local.data.LocalBackupRepository
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSemanticKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal object OcrLayerChecks {
	fun checkBackup(context: Context, backups: LocalBackupRepository) = runBlocking {
		val memory = PrivateOcrCache { true }
		val marker = UUID.randomUUID().toString()
		val key = NovelTranslationSemanticKey(marker)
		val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "ocr-export-").toFile()
		try {
			assertTrue(memory.write(key, marker))
			assertTrue(normalOcrCache(root).write(key, marker))
			val bytes = ByteArrayOutputStream()
			ZipOutputStream(bytes).use { backups.createBackup(it, null) }
			var count = 0
			ZipInputStream(bytes.toByteArray().inputStream()).use { input ->
				while (true) {
					val entry = input.nextEntry ?: break
					count++
					assertFalse(entry.name.contains(marker))
					assertFalse(input.readBytes().decodeToString().contains(marker))
				}
			}
			assertTrue(count > 0)
			assertTrue(memory.read(key) == marker)
		} finally {
			memory.close()
			root.deleteRecursively()
		}
	}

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
			val numbers = OcrLayer(view, listOf(box), colors, false) { true }
			numbers.setBounds(0, 0, 720, 720)
			view.overlay.add(numbers)
			view.draw(canvas)
			val corner = requireNotNull(view.sourceToViewCoord(240f, 240f))
			val x = corner.x.toInt()
			val y = corner.y.toInt()
			// The margin has a marker; the top-left text underneath it stays untouched.
			assertTrue((y until y + 96).any { row ->
				(0 until x - 5).any { col -> frame.getPixel(col, row) != colors.ink }
			})
			assertTrue((y + 5 until y + 96).all { row ->
				(x + 5 until x + 96).all { col -> frame.getPixel(col, row) == colors.ink }
			})
			view.overlay.remove(numbers)
			view.draw(canvas)
			assertTrue(frame.sameAs(original))
		} finally {
			view.recycle()
			frame.recycle()
			original.recycle()
		}
	}

	fun checkArchitecture() {
		val context = ApplicationProvider.getApplicationContext<Context>()
		val abi = Build.SUPPORTED_ABIS.first()
		val expected = abi == "arm64-v8a" && Process.is64Bit()
		assertEquals(expected, PageRecognition.supported)
		ZipFile(context.applicationInfo.sourceDir).use { zip ->
			for (lib in listOf("jpeg", "leptonica", "pngx", "tesseract")) {
				val paths = zip.entries().asSequence().map { it.name }.filter { it.endsWith("/lib$lib.so") }.toList()
				assertEquals(listOf("lib/arm64-v8a/lib$lib.so"), paths)
			}
		}
		if (expected) TessBaseAPI().recycle()
		else assertTrue(context.getString(R.string.ocr_unsupported_abi).contains("ARM"))
	}

	fun lockDiscardsPrivateResults() = runBlocking(Dispatchers.Main) {
		val context = ApplicationProvider.getApplicationContext<Context>()
		val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "ocr-test-").toFile()
		val isolated = object : ContextWrapper(context) {
			override fun getNoBackupFilesDir(): File = root
		}
		val session = PrivateFavouritesSession(PrivateFavouritesSecurityStore(isolated))
		try {
			session.unlock()
			val access = session.Access()
			val memory = PrivateOcrCache(access::isValid)
			val watcher = launch(start = CoroutineStart.UNDISPATCHED) { memory.watch(access) }
			val key = NovelTranslationSemanticKey("fixture")
			assertTrue(memory.write(key, "fixture"))
			assertEquals(1, memory.size)
			assertTrue(root.listFiles().orEmpty().isEmpty())
			session.lock()
			session.unlock()
			withTimeout(3000) { watcher.join() }
			assertEquals(0, memory.size)
			assertNull(memory.read(key))
			assertFalse(memory.write(key, "late"))
			val normal = normalOcrCache(isolated.noBackupFilesDir)
			assertTrue(normal.write(key, "fixture"))
			assertTrue(File(root, "ocr-normal").isDirectory)
			assertFalse(File(root, "ocr-private").exists())
		} finally {
			ProcessLifecycleOwner.get().lifecycle.removeObserver(session)
			root.deleteRecursively()
		}
	}

	fun inactiveMenuDoesNotStartWorkOrReadPrivateSettings() = runBlocking(Dispatchers.Main) {
		val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_Kotatsu)
		val owner = object : LifecycleOwner {
			override val lifecycle = LifecycleRegistry(this)
		}
		val menu = PopupMenu(context, View(context)).menu
		val provider = OcrMenu(context, owner, current = { null }, privateSpace = { error("unexpected read") },
			privateAccess = { error("unexpected access") })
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
