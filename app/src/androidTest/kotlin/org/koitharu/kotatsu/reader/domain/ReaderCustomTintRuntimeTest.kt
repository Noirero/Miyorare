package org.koitharu.kotatsu.reader.domain

import org.koitharu.kotatsu.favourites.data.FavouriteSpace

import android.content.Context
import android.content.res.Configuration
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.ancestors
import androidx.core.view.descendants
import androidx.core.view.doOnNextLayout
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.MangaPrefsEntity
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.prefs.IsolatedPreferencesContext
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.actionText
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.databinding.ItemPageBinding
import org.koitharu.kotatsu.databinding.LayoutPageInfoBinding
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAiProvider
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAiTranslationConfiguration
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAutoTranslationMode
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationDialogController
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationDisplayMode
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationEngineKind
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSecrets
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSelection
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSettings
import org.koitharu.kotatsu.reader.ui.pager.applyPageErrorPalette
import org.koitharu.kotatsu.core.db.migrations.Migration52To53
import org.koitharu.kotatsu.core.db.migrations.Migration53To54
import org.koitharu.kotatsu.core.db.migrations.Migration54To55
import org.koitharu.kotatsu.core.db.migrations.Migration55To56
import org.koitharu.kotatsu.core.db.migrations.Migration56To57
import org.koitharu.kotatsu.core.db.migrations.Migration57To58
import org.koitharu.kotatsu.core.db.migrations.Migration58To59
import org.koitharu.kotatsu.core.db.migrations.Migration59To60
import kotlinx.coroutines.test.runTest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReaderCustomTintRuntimeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "custom-tint-schema-regression.db"

    @After fun cleanup() {
        context.deleteDatabase(name)
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun translationKeepsInvalidPairOpenInCustomRedAndEmerald() {
        withTranslationSheet { host, settings, preset ->
            settings.sourceLanguage = "EN"
            settings.targetLanguage = "en"
            val sent = mutableListOf<NovelTranslationSelection>()
            val themed = host.requireContext()
            ui {
                NovelTranslationDialogController(
                    host, OkHttpClient(), FavouriteSpace.NORMAL, onRestoreOriginal = {}, onTranslate = { sent.add(it) },
                ).show()
            }
            lateinit var primary: TextView
            lateinit var error: TextView
            ui {
                primary = label(themed, R.string.novel_translation_translate_page)
                error = label(themed, R.string.novel_translation_invalid_pair)
                assertEquals(View.GONE, error.visibility)
                label(themed, R.string.novel_translation_state_bilingual).performClick()
                primary.performClick()
            }
            ui {
                val palette = checkNotNull(themed.miyorareViewPaletteFromPreferences())
                assertEquals(preset, palette.preset)
                assertTrue(error.isShown && primary.isAttachedToWindow)
                val message = if (preset == MiyorareThemePreset.CUSTOM) "Source and target languages must be different"
                    else "Bahasa sumber dan tujuan harus berbeda"
                assertEquals(message, error.text.toString())
                assertEquals(palette.onSurface, error.currentTextColor)
                assertEquals(palette.button, primary.backgroundTintList?.defaultColor)
                assertTrue(sent.isEmpty())
                assertTrue(settings.bilingual)
                assertEquals("EN", settings.sourceLanguage)
                assertEquals("en", settings.targetLanguage)
                val sheet = primary.rootView as ViewGroup
                sheet.descendants.filterIsInstance<TextView>().first { it.text.endsWith("(en)") }.performClick()
            }
            val scrolled = CountDownLatch(1)
            ui {
                val languages = windows().filterIsInstance<RecyclerView>().single()
                languages.doOnNextLayout { scrolled.countDown() }
                languages.scrollToPosition(0)
            }
            assertTrue(scrolled.await(5, TimeUnit.SECONDS))
            ui {
                val languages = windows().filterIsInstance<RecyclerView>().single()
                checkNotNull(languages.findViewHolderForAdapterPosition(0)).itemView.performClick()
            }
            ui {
                assertEquals(View.GONE, error.visibility)
                primary.performClick()
            }
            ui { assertFalse(primary.isAttachedToWindow) }
            val selection = sent.single()
            assertEquals(NovelTranslationSettings.LANGUAGE_AUTO, selection.sourceLanguage)
            assertEquals("en", selection.targetLanguage)
            assertEquals(NovelTranslationDisplayMode.BILINGUAL, selection.displayMode)
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun translationSaveKeepsAutoModeUntilTheCredentialChanges() {
        withTranslationSheet { host, settings, preset ->
            val themed = host.requireContext()
            val mode = if (preset == MiyorareThemePreset.CUSTOM) NovelAutoTranslationMode.PAGE else NovelAutoTranslationMode.CHAPTER
            val privateSettings = NovelTranslationSettings(themed, FavouriteSpace.PRIVATE)
            val prefs = themed.applicationContext.getSharedPreferences("novel_translation", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("auto_translate_42", true).apply()
            assertFalse(settings.isAutoTranslateEnabled(42L))
            assertFalse(privateSettings.isAutoTranslateEnabled(42L))
            settings.setAutoTranslateMode(42L, mode)
            assertEquals(NovelAutoTranslationMode.OFF, privateSettings.autoTranslateMode(42L))
            privateSettings.setAutoTranslateMode(42L, mode)
            assertEquals(mode, privateSettings.autoTranslateMode(42L))
            privateSettings.setAutoTranslateEnabled(42L, false)
            assertEquals(mode, settings.autoTranslateMode(42L))
            privateSettings.setAutoTranslateMode(42L, mode)
            val changes = mutableListOf<Boolean>()
            ui {
                NovelTranslationDialogController(
                    host, OkHttpClient(), FavouriteSpace.NORMAL, mangaId = 42L, pagedReader = true, onRestoreOriginal = {},
                    onAutoTranslateChanged = { changes.add(it) }, onTranslate = {},
                ).show()
            }
            fun save(input: String?) {
                ui {
                    label(themed, R.string.novel_translation_advanced_settings)
                        .ancestors.filterIsInstance<View>().first { it.isClickable }.performClick()
                }
                lateinit var saveButton: TextView
                ui {
                    saveButton = label(themed, R.string.novel_translation_save)
                    val key = (saveButton.rootView as ViewGroup).descendants.filterIsInstance<TextInputEditText>().first()
                    assertFalse(key.isSaveEnabled)
                    if (input != null) key.setText(input)
                    saveButton.performClick()
                }
                ui { assertFalse(saveButton.isAttachedToWindow) }
            }
            for (input in listOf(null, "synthetic-original")) {
                save(input)
                assertEquals(mode, settings.autoTranslateMode(42L))
                assertTrue(changes.isEmpty())
            }
            save("synthetic-replacement")
            assertEquals(NovelAutoTranslationMode.OFF, privateSettings.autoTranslateMode(42L))
            assertEquals(NovelAutoTranslationMode.OFF, settings.autoTranslateMode(42L))
            assertEquals(listOf(false), changes)
            save(null)
            assertEquals(NovelAutoTranslationMode.OFF, settings.autoTranslateMode(42L))
            assertEquals(listOf(false), changes)
            ui { label(themed, R.string.novel_translation_translate_page).performClick() }
        }
    }

    @androidx.annotation.RequiresApi(29)
    private fun windows() = WindowInspector.getGlobalWindowViews().asSequence()
        .filterIsInstance<ViewGroup>().flatMap { it.descendants }

    @androidx.annotation.RequiresApi(29)
    private fun label(context: Context, res: Int) =
        windows().filterIsInstance<TextView>().single { it.text.toString() == context.getString(res) }

    private fun ui(action: () -> Unit) {
        runBlocking(Dispatchers.Main) { action() }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    private fun withTranslationSheet(test: (Fragment, NovelTranslationSettings, MiyorareThemePreset) -> Unit) {
        for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
            IsolatedPreferencesContext(context).use { isolated ->
                isolated.defaultPreferences.edit()
                    .putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
                    .putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
                    .putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
                    .putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#D62232").commit()
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    lateinit var themed: Context
                    scenario.onActivity { activity ->
                        themed = object : ContextThemeWrapper(activity, R.style.Theme_Kotatsu) {
                            override fun getApplicationContext(): Context = isolated
                        }.apply {
                            applyOverrideConfiguration(Configuration().apply {
                                setLocale(if (preset == MiyorareThemePreset.CUSTOM) Locale.ENGLISH else Locale.forLanguageTag("id"))
                            })
                        }
                    }
                    val host = object : Fragment() {
                        override fun getContext(): Context = themed
                    }
                    val settings = NovelTranslationSettings(themed, FavouriteSpace.NORMAL)
                    settings.engine = NovelTranslationEngineKind.AI
                    val config = NovelAiTranslationConfiguration(NovelAiProvider.GEMINI, "models/fixture", "", true, "fixture")
                    NovelTranslationSecrets(themed).put(config, "synthetic-original")
                    settings.saveAiSettings(config, settings.style, true)
                    test(host, settings, preset)
                }
            }
        }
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
            .addMigrations(Migration52To53(), Migration53To54(), Migration54To55(), Migration55To56(), Migration56To57(), Migration57To58(), Migration58To59(), Migration59To60(context)).build()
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
