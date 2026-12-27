package org.koitharu.kotatsu.reader.domain

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.preference.PreferenceManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.decoder.DecoderFactory
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.MangaPrefsEntity
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.actionText
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.databinding.ItemPageBinding
import org.koitharu.kotatsu.databinding.LayoutPageInfoBinding
import org.koitharu.kotatsu.reader.ui.pager.PageRender
import org.koitharu.kotatsu.reader.ui.pager.applyPageErrorPalette
import org.koitharu.kotatsu.reader.ui.pager.setPageImage
import org.koitharu.kotatsu.reader.ui.pager.vm.PageState
import java.io.IOException
import org.koitharu.kotatsu.core.db.migrations.Migration52To53
import org.koitharu.kotatsu.core.db.migrations.Migration53To54
import org.koitharu.kotatsu.core.db.migrations.Migration54To55
import org.koitharu.kotatsu.core.db.migrations.Migration55To56
import kotlinx.coroutines.test.runTest

@RunWith(AndroidJUnit4::class)
class ReaderCustomTintRuntimeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "custom-tint-schema-regression.db"

    @After fun cleanup() {
        context.deleteDatabase(name)
    }

    @Test fun pageErrorUsesCustomRedAndEmerald() = runBlocking(Dispatchers.Main) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val keys = listOf(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
            MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareAppearance.KEY_CUSTOM_ACCENT)
        val saved = keys.associateWith { prefs.getString(it, null) }
        val themed = ContextThemeWrapper(context, R.style.Theme_Kotatsu)
        val info = LayoutPageInfoBinding.bind(ItemPageBinding.inflate(LayoutInflater.from(themed)).root)
        try {
            for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
                prefs.edit()
                    .putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
                    .putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
                    .putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
                    .putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#D62232").commit()
                val palette = requireNotNull(themed.miyorareViewPaletteFromPreferences())
                info.applyPageErrorPalette()
                assertEquals(preset, palette.preset)
                assertEquals(palette.surface, info.layoutError.backgroundTintList?.defaultColor)
                assertEquals(palette.onSurface, info.textViewError.currentTextColor)
                assertEquals(palette.primary, info.buttonRetry.backgroundTintList?.defaultColor)
                assertEquals(palette.onPrimary, info.buttonRetry.currentTextColor)
                assertEquals(palette.actionText(), info.buttonCopy.currentTextColor)
                assertEquals(palette.actionText(), info.buttonHelp.currentTextColor)
            }
        } finally {
            prefs.edit().apply { saved.forEach { (key, value) -> putString(key, value) } }.commit()
        }
    }

    @Test fun ssivBaseTileFailureConvertsOnceThenOffersRetry() = runBlocking(Dispatchers.Main) {
        val themed = ContextThemeWrapper(context, R.style.Theme_Kotatsu)
        val image = ItemPageBinding.inflate(LayoutInflater.from(themed)).ssiv
        val uri = Uri.parse("android.resource://${context.packageName}/${R.drawable.ic_error_large}")
        val source = ImageSource.uri(uri).region(Rect(0, 0, 64, 64))
        val failure = IOException("fixture")
        val state = MutableStateFlow<PageState>(PageState.Empty)
        var conversions = 0
        val render = PageRender(this, state, { error("Unexpected success") }) { request, input, error ->
            assertSame(request, state.value)
            assertEquals(uri, input)
            assertSame(failure, error)
            conversions++
        }
        image.regionDecoderFactory = object : DecoderFactory<ImageRegionDecoder> {
            override val bitmapConfig = Bitmap.Config.ARGB_8888
            override fun make() = object : ImageRegionDecoder {
                override fun init(context: Context, uri: Uri) = Point(64, 64)
                override fun init(context: Context, source: ImageSource) = Point(64, 64)
                override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap = throw failure
                override val isReady = true
                override fun recycle() = Unit
            }
        }
        val canvas = Canvas(Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        image.layout(0, 0, 64, 64)
        image.addOnImageEventListener(render)
        render.setActive(true)
        try {
            for (converted in listOf(false, true)) {
                val page = PageState.Loaded(source, converted)
                state.value = page
                render.start(page)
                image.setPageImage(source, page)
                withTimeout(10_000) {
                    while (state.value === page) {
                        image.draw(canvas)
                        delay(16)
                    }
                }
                assertEquals(1, conversions)
                if (converted) assertSame(failure, (state.value as PageState.Error).error)
                else assertTrue(state.value is PageState.Converting)
            }
        } finally {
            render.clear()
            image.recycle()
        }
    }

    @Test fun pixelTintUsesRealBlendFilterAndDoesNotChangeUnderlyingBitmap() {
        val tint = ReaderCustomTint(enabled = true, red = 70, green = 0, blue = 171, alpha = 115)
        val original = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888)
        original.setPixel(0, 0, Color.BLACK)
        original.setPixel(1, 0, Color.GRAY)
        val filtered = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { colorFilter = tint.toPlatformColorFilter() }
        Canvas(filtered).drawBitmap(original, 0f, 0f, paint)
        assertEquals(Color.BLACK, original.getPixel(0, 0))
        assertEquals(Color.GRAY, original.getPixel(1, 0))
        assertNotEquals(original.getPixel(1, 0), filtered.getPixel(1, 0))
        val image = ImageView(context)
        ReaderCustomTint.applyToImage(image, ReaderColorFilter.EMPTY.copy(custom = tint)) {
            image.colorFilter = it
        }
        assertNotNull(image.colorFilter)
        // Tint alone is applied only to bitmap pixels, with no extra full-view layer.
        // Android View has setRenderEffect(), but no public getter.
        // Retain pre-31 layer assertions and verify render-filter pixel output above.
        if (Build.VERSION.SDK_INT < 31) assertEquals(View.LAYER_TYPE_NONE, image.layerType)
        ReaderCustomTint.applyToImage(image, ReaderColorFilter.EMPTY.copy(brightness = 0.2f, custom = tint)) {
            image.colorFilter = it
        }
        assertNotNull(image.colorFilter)
        if (Build.VERSION.SDK_INT < 31) assertEquals(View.LAYER_TYPE_HARDWARE, image.layerType)
        ReaderCustomTint.applyToImage(image, null) { image.colorFilter = it }
        assertNull(image.colorFilter)
        if (Build.VERSION.SDK_INT < 31) assertEquals(View.LAYER_TYPE_NONE, image.layerType)
        filtered.recycle()
        original.recycle()
    }

    @Test fun migration52To53PreservesExistingReaderSettingsAndSetsTintOff() = runTest {
        context.deleteDatabase(name)
        val initial = Room.databaseBuilder(context, MangaDatabase::class.java, name).build()
        val manga = SampleData.manga.copy(id = 918822L)
        try {
            initial.getMangaDao().upsert(manga.toEntity())
            initial.getPreferencesDao().upsert(
                MangaPrefsEntity(
                    mangaId = manga.id, mode = 0,
                    cfBrightness = 0.2f, cfContrast = 0.1f,
                    cfInvert = true, cfGrayscale = false, cfBookEffect = true,
                    titleOverride = null, coverUrlOverride = null, contentRatingOverride = null,
                ),
            )
        } finally {
            initial.close()
        }
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).absolutePath, null, SQLiteDatabase.OPEN_READWRITE,
        ).use { sql ->
            for (column in listOf("mode", "alpha", "blue", "green", "red", "enabled")) {
                sql.execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_$column")
            }
            sql.execSQL("DROP TABLE chapter_progress")
            // v52 predates the new v55 bookmark ownership column.
            sql.execSQL("ALTER TABLE bookmarks DROP COLUMN origin")
            sql.execSQL("DROP TABLE room_master_table")
            sql.version = 52
        }
        val migrated = Room.databaseBuilder(context, MangaDatabase::class.java, name)
            .addMigrations(Migration52To53(), Migration53To54(), Migration54To55(), Migration55To56()).build()
        try {
            val pref = checkNotNull(migrated.getPreferencesDao().find(manga.id))
            assertEquals(0.2f, pref.cfBrightness, 0f)
            assertTrue(pref.cfInvert)
            assertTrue(pref.cfBookEffect)
            assertFalse(pref.cfCustomEnabled)
            assertEquals(70, pref.cfCustomRed)
            assertEquals(171, pref.cfCustomBlue)
            assertEquals(115, pref.cfCustomAlpha)
            assertEquals("OVERLAY", pref.cfCustomMode)
            migrated.getPreferencesDao().upsert(
                pref.copy(cfCustomEnabled = true, cfCustomRed = 210, cfCustomAlpha = 88,
                    cfCustomMode = ReaderTintBlendMode.SCREEN.name),
            )
        } finally {
            migrated.close()
        }
        val reopened = Room.databaseBuilder(context, MangaDatabase::class.java, name).build()
        try {
            val persisted = checkNotNull(reopened.getPreferencesDao().find(manga.id))
            assertTrue(persisted.cfCustomEnabled)
            assertEquals(210, persisted.cfCustomRed)
            assertEquals(88, persisted.cfCustomAlpha)
            assertEquals("SCREEN", persisted.cfCustomMode)
        } finally {
            reopened.close()
        }
    }
}
