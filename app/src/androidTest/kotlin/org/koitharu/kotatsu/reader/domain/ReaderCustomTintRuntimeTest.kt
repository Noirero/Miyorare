package org.koitharu.kotatsu.reader.domain

import org.koitharu.kotatsu.core.db.migrations.Migration60To61
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

import android.content.Context
import android.content.res.Configuration
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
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
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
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
import org.koitharu.kotatsu.core.ui.readableActionText
import org.koitharu.kotatsu.databinding.ItemPageBinding
import org.koitharu.kotatsu.databinding.LayoutPageInfoBinding
import org.koitharu.kotatsu.reader.ui.epub.styleBilingualPairs
import org.koitharu.kotatsu.reader.ui.epub.NovelPageScrollView
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAiProvider
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAiTranslationConfiguration
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAutoTranslationMode
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationDialogController
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationButton
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationScope
import org.koitharu.kotatsu.reader.ui.epub.translation.TranslationButtonState
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationDisplayMode
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationDisplaySegment
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationEngineKind
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationProjection
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSecrets
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSelection
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSettings
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationUsage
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

    @Test fun translationButtonGesturesAndRotationFollowDayAndNightPalettes() {
        for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            withTranslationSheet(night) { host, settings, preset ->
                val themed = host.requireContext()
                var requests = 0
                var panels = 0
                lateinit var control: NovelTranslationButton
                lateinit var button: MaterialButton
                val longPress = CountDownLatch(1)
                var down = 0L
                fun touch(action: Int, x: Float = 24f, y: Float = 24f) {
                    val now = SystemClock.uptimeMillis()
                    if (action == MotionEvent.ACTION_DOWN) down = now
                    val event = MotionEvent.obtain(down, now, action, x, y, 0)
                    assertTrue(button.dispatchTouchEvent(event))
                    event.recycle()
                }
                fun tap() {
                    touch(MotionEvent.ACTION_DOWN)
                    touch(MotionEvent.ACTION_UP)
                }
                fun mount(width: Int, height: Int) {
                    val activity = (themed as ContextThemeWrapper).baseContext as ComponentActivity
                    val frame = FrameLayout(themed)
                    activity.setContentView(frame, ViewGroup.LayoutParams(width, height))
                    button = MaterialButton(themed)
                    frame.addView(button, 96, 96)
                    control = NovelTranslationButton(button, FavouriteSpace.NORMAL, null, null,
                        openSettings = { panels++; longPress.countDown() },
                        translate = { requests++; control.render(TranslationButtonState.WORKING) },
                    )
                    control.insets = Insets.of(12, 30, 16, 40)
                    frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    frame.layout(0, 0, width, height)
                }
                ui {
                    mount(480, 800)
                    val palette = checkNotNull(themed.miyorareViewPaletteFromPreferences())
                    assertEquals(preset, palette.preset)
                    assertEquals(night, themed.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
                    assertEquals(themed.getString(R.string.translation_button_direct_action), button.contentDescription)
                    val startX = button.x
                    val startY = button.y
                    touch(MotionEvent.ACTION_DOWN)
                    touch(MotionEvent.ACTION_MOVE, 177f, -201f)
                    touch(MotionEvent.ACTION_UP)
                    assertEquals(startX + 153f, button.x, 1f)
                    assertEquals(startY - 225f, button.y, 1f)
                    assertEquals(0, requests + panels)
                    val saved = settings.buttonPreferences
                    assertTrue(saved.x in 0.1f..0.9f && saved.y in 0.1f..0.9f)
                    mount(800, 480)
                    val margin = 8 * themed.resources.displayMetrics.density
                    assertEquals(12 + margin + saved.x * (800 - 96 - 28 - 2 * margin), button.x, 1f)
                    assertEquals(30 + margin + saved.y * (480 - 96 - 70 - 2 * margin), button.y, 1f)
                    touch(MotionEvent.ACTION_DOWN)
                    touch(MotionEvent.ACTION_MOVE, -2000f, 2000f)
                    assertTrue(button.x >= 12 && button.y + button.height <= 440)
                    touch(MotionEvent.ACTION_CANCEL)
                    assertTrue(button.x > 12 + margin)
                    tap()
                    tap()
                    assertEquals(1, requests)
                    assertEquals(0, panels)
                    for (state in listOf(TranslationButtonState.WORKING, TranslationButtonState.DONE, TranslationButtonState.FAILED)) {
                        control.render(state)
                        assertEquals(themed.getString(state.label), ViewCompat.getStateDescription(button))
                        assertEquals(palette.button, button.backgroundTintList?.defaultColor)
                        assertEquals(palette.onButton, button.iconTint?.defaultColor)
                    }
                    touch(MotionEvent.ACTION_DOWN)
                }
                assertTrue(longPress.await(ViewConfiguration.getLongPressTimeout() + 2000L, TimeUnit.MILLISECONDS))
                ui {
                    touch(MotionEvent.ACTION_UP)
                    assertEquals(1, requests)
                    assertEquals(1, panels)
                    settings.buttonPreferences.direct = false
                    mount(340, 420)
                    assertEquals(themed.getString(R.string.translation_button_panel_action), button.contentDescription)
                    assertTrue(button.x >= 12 && button.x + button.width <= 324)
                    assertTrue(button.y >= 30 && button.y + button.height <= 380)
                    tap()
                    assertEquals(2, panels)
                    assertEquals(1, requests)
                    val privatePrefs = NovelTranslationSettings(themed, FavouriteSpace.PRIVATE).buttonPreferences
                    assertTrue(privatePrefs.direct)
                    assertEquals(0f, privatePrefs.x, 0f)
                    privatePrefs.save(1f, 0f)
                    assertTrue(settings.buttonPreferences.x < 1f)
                }
            }
        }
    }

    @Test fun translatedPageOverflowFollowsCustomRedAndEmeraldAtLargeFont() {
        withTranslationSheet { host, _, preset ->
            ui {
                val themed = host.requireContext()
                val palette = checkNotNull(themed.miyorareViewPaletteFromPreferences())
                assertEquals(preset, palette.preset)
                val accent = readableActionText(palette.primary, Color.BLACK, Color.WHITE)
                val density = themed.resources.displayMetrics.density
                val width = (260 * density).toInt()
                val height = (180 * density).toInt()
                val exact = View.MeasureSpec.EXACTLY
                for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                    val page = NovelPageScrollView(themed)
                    page.layoutDirection = direction
                    page.applyColors(Color.BLACK, Color.WHITE)
                    val text = TextView(themed).apply {
                        textSize = 36f
                        setTextColor(Color.BLACK)
                        setPadding((24 * density).toInt(), 0, (24 * density).toInt(), 0)
                    }
                    val size = text.textSize
                    page.addView(text, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    fun bind(value: String) {
                        text.text = value
                        page.measure(View.MeasureSpec.makeMeasureSpec(width, exact), View.MeasureSpec.makeMeasureSpec(height, exact))
                        page.layout(0, 0, width, height)
                    }
                    fun hasHint(): Boolean {
                        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        page.draw(Canvas(image))
                        val pixels = IntArray(width * height)
                        image.getPixels(pixels, 0, width, 0, 0, width, height)
                        image.recycle()
                        return accent in pixels
                    }
                    bind("Ya")
                    assertFalse(page.canScrollVertically(1))
                    assertFalse(hasHint())
                    bind("Dialog panjang ".repeat(40))
                    assertTrue(page.canScrollVertically(1))
                    assertTrue(hasHint())
                    page.scrollTo(0, text.height)
                    assertTrue(page.scrollY > 0)
                    assertFalse(page.canScrollVertically(1))
                    assertFalse(hasHint())
                    assertEquals(size, text.textSize, 0f)
                }
            }
        }
    }

    @Test fun bilingualMarkersFollowCustomRedAndEmeraldInBothDirections() {
        withTranslationSheet { host, _, preset ->
            val themed = host.requireContext()
            val palette = checkNotNull(themed.miyorareViewPaletteFromPreferences())
            assertEquals(preset, palette.preset)
            val density = themed.resources.displayMetrics.density
            val source = "First\nSecond"
            val segments = listOf(
                NovelTranslationDisplaySegment(0, 5, "Teks terjemahan panjang ".repeat(4)),
                NovelTranslationDisplaySegment(6, source.length, "هذا نص مترجم طويل ".repeat(4)),
            )
            val pairs = NovelTranslationProjection.bilingualPairRanges(source.length, segments)
            val display = NovelTranslationProjection.displayText(source, segments, NovelTranslationDisplayMode.BILINGUAL)
            for (background in listOf(Color.WHITE, Color.BLACK)) {
                val foreground = if (background == Color.WHITE) Color.BLACK else Color.WHITE
                val accent = readableActionText(palette.primary, foreground, background)
                assertTrue(ColorUtils.calculateContrast(accent, background) >= 4.5)
                val text = SpannableString(display)
                text.styleBilingualPairs(themed, pairs, 0, foreground, background)
                assertEquals(display, text.toString())
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 32f * density }
                val width = (240 * density).toInt()
                fun layoutOf(value: SpannableString) =
                    StaticLayout.Builder.obtain(value, 0, value.length, paint, width).build()
                val layout = layoutOf(text)
                val image = Bitmap.createBitmap(width, layout.height, Bitmap.Config.ARGB_8888)
                image.eraseColor(background)
                layout.draw(Canvas(image))
                for ((index, pair) in pairs.withIndex()) {
                    val start = pair.translationStart
                    val end = pair.translationEnd
                    val line = layout.getLineForOffset(start)
                    val rtl = index == 1
                    assertEquals(if (rtl) Layout.DIR_RIGHT_TO_LEFT else Layout.DIR_LEFT_TO_RIGHT,
                        layout.getParagraphDirection(line))
                    val margins = LeadingMarginSpan::class.java
                    val colors = ForegroundColorSpan::class.java
                    assertTrue(text.getSpans(pair.originalStart, pair.originalEnd, margins).isEmpty())
                    assertEquals(ColorUtils.blendARGB(foreground, background, 0.22f),
                        text.getSpans(pair.originalStart, pair.originalEnd, colors).single().foregroundColor)
                    assertEquals(foreground, text.getSpans(start, end, colors).single().foregroundColor)
                    val marker = text.getSpans(start, end, margins).single()
                    assertEquals(start, text.getSpanStart(marker))
                    assertEquals(end, text.getSpanEnd(marker))
                    val last = layout.getLineForOffset(end - 1)
                    assertTrue(last > line)
                    for (row in line..last) {
                        val gutter = if (rtl) width - layout.getParagraphRight(row) else layout.getParagraphLeft(row)
                        assertTrue(gutter > 2 * density)
                        val x = if (rtl) width - 1 - density.toInt() else density.toInt()
                        val y = layout.getLineBaseline(row) - (paint.textSize * 0.4f).toInt()
                        assertEquals("marker at $preset row $row", if (row == line) accent else background, image.getPixel(x, y))
                    }
                    val offset = layout.getLineStart(line + 1)
                    val page = SpannableString(display.substring(offset, end))
                    page.styleBilingualPairs(themed, pairs, offset, foreground, background)
                    assertEquals(0, page.getSpanStart(page.getSpans(0, page.length, margins).single()))
                    assertEquals(display.substring(offset, end), page.toString())
                }
                image.recycle()
                // Compare with identical wrapping but no extra spacing after the first pair.
                val first = pairs.first()
                val span = text.getSpans(first.translationStart, first.translationEnd, LeadingMarginSpan::class.java).single()
                text.removeSpan(span)
                text.setSpan(LeadingMarginSpan.Standard(span.getLeadingMargin(true)), first.translationStart,
                    first.translationEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val reference = layoutOf(text)
                val next = layout.getLineForOffset(pairs.last().originalStart)
                assertEquals((4 * density + 0.5f).toInt(), layout.getLineTop(next) - reference.getLineTop(next))
            }
        }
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
                    host, OkHttpClient(), normalUsage(themed), onRestoreOriginal = {}, onTranslate = { sent.add(it) },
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
                val toggle = windows().filterIsInstance<MaterialSwitch>().single {
                    it.contentDescription == themed.getString(R.string.translation_button_direct)
                }
                assertTrue(toggle.isChecked)
                toggle.performClick()
                assertFalse(NovelTranslationSettings(themed, FavouriteSpace.NORMAL).buttonPreferences.direct)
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
            assertEquals(NovelTranslationScope.PAGE, selection.scope)
            assertEquals(selection, settings.manualSelection())
            settings.manualScope = NovelTranslationScope.CHAPTER
            assertEquals(selection.copy(scope = NovelTranslationScope.CHAPTER), settings.manualSelection())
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
                    host, OkHttpClient(), normalUsage(themed), mangaId = 42L, pagedReader = true, onRestoreOriginal = {},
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

    private fun normalUsage(context: Context) =
        NovelTranslationUsage(context.applicationContext.noBackupFilesDir, FavouriteSpace.NORMAL) { false }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun translationUsageAndStylesFollowCustomRedAndEmerald() {
        withTranslationSheet { host, settings, preset ->
            val themed = host.requireContext()
            val store = normalUsage(themed)
            val config = NovelAiTranslationConfiguration.from(settings)
            checkNotNull(store.update(config) { it.copy(requests = 9, limit = 10) })
            ui {
                NovelTranslationDialogController(
                    host, OkHttpClient(), store, onRestoreOriginal = {}, onTranslate = {},
                ).show()
            }
            ui {
                label(themed, R.string.novel_translation_advanced_settings)
                    .ancestors.filterIsInstance<View>().first { it.isClickable }.performClick()
            }
            lateinit var field: TextInputEditText
            lateinit var style: android.widget.Spinner
            lateinit var provider: android.widget.Spinner
            ui {
                val palette = checkNotNull(themed.miyorareViewPaletteFromPreferences())
                assertEquals(preset, palette.preset)
                val title = label(themed, R.string.translation_usage_title)
                assertEquals(palette.onSurface, title.currentTextColor)
                val panel = title.parent as ViewGroup
                field = panel.descendants.filterIsInstance<TextInputEditText>().single()
                assertEquals(palette.primary, field.backgroundTintList?.defaultColor)
                val spinners = (title.rootView as ViewGroup).descendants.filterIsInstance<android.widget.Spinner>().toList()
                provider = spinners.first()
                style = spinners.last()
                assertEquals(palette.onSurfaceVariant, label(themed, R.string.translation_natural_hint).currentTextColor)
                style.setSelection(1)
            }
            ui {
                label(themed, R.string.translation_literal_hint)
                style.setSelection(2)
            }
            ui {
                label(themed, R.string.translation_novel_hint)
                assertEquals("10", field.text.toString())
                val estimate = themed.getString(R.string.translation_estimate, 1L, 10L)
                assertTrue(windows().filterIsInstance<TextView>().any { it.text.contains(estimate) })
                provider.setSelection(NovelAiProvider.DEEPL.ordinal)
            }
            ui {
                assertEquals(View.GONE, style.visibility)
                assertEquals(View.GONE, label(themed, R.string.translation_novel_hint).visibility)
                style.rootView.findViewById<View>(android.R.id.button2).performClick()
            }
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

    private fun withTranslationSheet(night: Int = 0, test: (Fragment, NovelTranslationSettings, MiyorareThemePreset) -> Unit) {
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
                                if (night != 0) {
                                    uiMode = night
                                    fontScale = 1.8f
                                }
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
            .addMigrations(Migration52To53(), Migration53To54(), Migration54To55(), Migration55To56(), Migration56To57(), Migration57To58(), Migration58To59(), Migration59To60(context), Migration60To61(context), org.koitharu.kotatsu.core.db.migrations.Migration61To62(context), org.koitharu.kotatsu.core.db.migrations.Migration62To63(context)).build()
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
