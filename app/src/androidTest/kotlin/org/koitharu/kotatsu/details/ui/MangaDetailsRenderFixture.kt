package org.koitharu.kotatsu.details.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.view.FrameMetrics
import android.view.Window
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.test.platform.app.InstrumentationRegistry
import org.koitharu.kotatsu.core.util.ext.findActivity
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.intercept.Interceptor
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.prefs.DetailsUiMode
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette
import org.koitharu.kotatsu.core.ui.miyorareThemeColors
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.details.ui.model.ChapterRange
import org.koitharu.kotatsu.details.ui.model.HistoryInfo
import org.koitharu.kotatsu.settings.appearance.MangaDetailsVisualSample
import org.koitharu.kotatsu.settings.appearance.StyleGallery

/** Captures only deterministic, non-user fixture content from the Android renderer. */
internal object MangaDetailsRenderFixture {
    private const val OUTPUT_FOLDER = "Download/miyorare-details-visual-fixture/"
    private const val SCREEN = "material-render-fixture"
    private val effects = VisualEffectLevel.BALANCED

    private data class Variant(val style: MangaDetailsVisualStyle, val dark: Boolean) {
        val name get() = "${if (dark) "dark" else "light"}-${style.id}"
    }

    private val variants = listOf(false, true).flatMap { dark ->
        MangaDetailsVisualStyle.entries.map { Variant(it, dark) }
    }

    private fun theme(dark: Boolean) = miyorareThemeColors(
        preset = MiyorareThemePreset.EMERALD,
        customAccent = MiyorareAppearance.DEFAULT_CUSTOM_ACCENT,
        darkTheme = dark, amoled = false, effectLevel = effects,
    )

    fun capturePreviews(compose: ComposeContentTestRule, context: Context) {
        val variant = mutableStateOf<Variant?>(null)
        val galleryDark = mutableStateOf(false)
        compose.setContent {
            val selected = variant.value
            val colors = theme(selected?.dark ?: galleryDark.value)
            // The outer host deliberately uses the opposite mode. The preview must isolate its foreground.
            val outer = theme(selected?.let { !it.dark } ?: !galleryDark.value)
            MaterialTheme(colorScheme = outer.colorScheme) {
                CompositionLocalProvider(LocalContentColor provides outer.colorScheme.onBackground) {
                    MaterialTheme(colorScheme = colors.colorScheme) {
                        CompositionLocalProvider(LocalMiyorareVisualPalette provides colors.visualPalette) {
                            Box(Modifier.fillMaxSize().background(colors.colorScheme.background).testTag(SCREEN)) {
                                Box(Modifier.verticalScroll(rememberScrollState())) {
                                    if (selected == null) {
                                        StyleGallery(MangaDetailsVisualStyle.CLASSIC, centered = false) {}
                                    } else {
                                        MangaDetailsMaterialTheme(selected.style) {
                                            MangaDetailsVisualSample(centered = false)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        for (dark in listOf(false, true)) {
            compose.runOnIdle { galleryDark.value = dark }
            assertVisibleForeground(compose, context.getString(R.string.manga_details_styles_instruction), theme(dark).colorScheme.onBackground)
            capture(compose, context, "gallery-${if (dark) "dark" else "light"}")
        }
        for (frame in variants) {
            compose.runOnIdle { variant.value = frame }
            val scheme = theme(frame.dark).colorScheme
            val expected = resolveMangaDetailsMaterial(frame.style, frame.dark, scheme.primary, effects)?.ink ?: scheme.onBackground
            assertVisibleForeground(compose, context.getString(R.string.manga_details_style_sample_title), expected)
            assertVisibleForeground(compose, context.getString(R.string.chapters), expected)
            compose.onNodeWithText(context.getString(R.string.read)).assertHasNoClickAction()
            compose.onNodeWithText(context.getString(R.string.manga_details_style_sample_favourite)).assertHasNoClickAction()
            compose.onNodeWithText(context.getString(R.string.manga_details_style_sample_chapter, 1)).assertHasNoClickAction()
            capture(compose, context, "preview-${frame.name}")
        }
    }

    fun captureDetails(compose: ComposeContentTestRule, context: Context) {
        val file = createArtwork(context)
        val art = Uri.fromFile(file).toString()
        val decoded = AtomicBoolean(false)
        val loader = ImageLoader.Builder(context).components {
            add(Interceptor { chain ->
                if (chain.request.data.toString() != art) throw IOException("Fixture accepts only local artwork")
                chain.proceed().also { if (it is coil3.request.SuccessResult) decoded.set(true) }
            })
        }.build()
        val title = "The Paper Observatory"
        val longChapters = (1..160).map { number ->
            ChapterListItem(SampleData.chapter.copy(id = number.toLong(), number = number.toFloat(),
                title = "Fixture chapter $number"), ChapterListItem.FLAG_UNREAD)
        }
        val chapters = longChapters.take(16)
        val details = MangaDetails(
            SampleData.mangaDetails.copy(title = title, source = MangaSource("MIHON_424242"),
                chapters = chapters.map { it.chapter }),
            null, null, "A mapmaker follows the stars to a forgotten observatory.", true,
        )
        val group = ChapterRange("fixture-group", 1L, chapters.size.toFloat(), chapters, expanded = true)
        val actions = DetailsTrackerForegroundContrastFixture.noopActions()
        val variant = mutableStateOf(variants.first())
        val scrolling = mutableStateOf(false)
        val longGroup = group.copy(chapters = longChapters, end = longChapters.size.toFloat())
        lateinit var window: Window
        try {
            compose.setContent {
                val view = LocalView.current
                androidx.compose.runtime.SideEffect { window = checkNotNull(view.context.findActivity()).window }
                val activeGroup = if (scrolling.value) longGroup else group
                val selected = variant.value
                val colors = theme(selected.dark)
                MaterialTheme(colorScheme = colors.colorScheme) {
                    CompositionLocalProvider(LocalMiyorareVisualPalette provides colors.visualPalette) {
                        MangaDetailsMaterialTheme(selected.style) {
                            Box(Modifier.fillMaxSize().testTag(SCREEN)) {
                                DetailsExpressiveScreen(
                                    details = details,
                                    note = null, tags = emptyList(),
                                    historyInfo = HistoryInfo(chapters.size, -2, null, false, false, true, null),
                                    chapters = activeGroup.chapters, chapterReleasePrediction = null, chapterRanges = listOf(activeGroup),
                                    isChapterFilterActive = false, isLoading = false,
                                    favouriteCount = 0, favouriteLabel = null, scrobblings = emptyList(),
                                    trackerPeople = DetailsPeopleUiState(), trackerRecommendations = DetailsPeopleUiState(),
                                    mangaUpdatesProgressFailed = false, genreRecommendations = GenreRecommendationsUiState(),
                                    expandedRelated = DetailsRelatedUiState(), relatedDiscoveryEnabled = false,
                                    localSize = 0L, indexedLocalBook = null, sourceTitle = "Fixture source",
                                    imageLoader = loader, coverUrl = art, backdropUrl = art, isBackdropEnabled = true,
                                    backdropBlurAmount = 0, visualEffectLevel = effects, style = DetailsUiMode.COMPACT,
                                    topInset = 0.dp, bottomContentPadding = 0.dp, onScroll = {}, actions = actions,
                                )
                            }
                        }
                    }
                }
            }
            compose.waitUntil(10_000) { decoded.get() }
            for (frame in variants) {
                compose.runOnIdle { variant.value = frame }
                val list = compose.onAllNodes(hasScrollAction()).onFirst()
                list.performScrollToIndex(0)
                compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
                capture(compose, context, "details-${frame.name}")
                list.performScrollToKey("chapter-range:${group.key}")
                compose.onNodeWithText(title, useUnmergedTree = true).assertIsNotDisplayed()
                compose.onNodeWithText("Fixture chapter 1", useUnmergedTree = true).assertIsDisplayed()
                capture(compose, context, "chapters-${frame.name}")
            }
            if (Build.VERSION.SDK_INT >= 29) {
                compose.runOnIdle { scrolling.value = true }
                val samples = listOf(MangaDetailsVisualStyle.CLASSIC, MangaDetailsVisualStyle.AURORA,
                    MangaDetailsVisualStyle.MANGA_INK, MangaDetailsVisualStyle.ATELIER, MangaDetailsVisualStyle.OBSIDIAN)
                val csv = StringBuilder("style,pass,total_ns,draw_ns,dropped_reports\n")
                for ((pass, order) in listOf(samples, samples.reversed()).withIndex()) for (style in order) {
                    compose.runOnIdle { variant.value = Variant(style, true) }
                    compose.onAllNodes(hasScrollAction()).onFirst().performScrollToKey("chapter-range:${group.key}")
                    compose.waitForIdle()
                    recordScroll(window, compose, style.id, pass, csv)
                }
                writeEvidence(context, "chapter-scroll.csv", "text/csv") { it.write(csv.toString().toByteArray()) }
            }
        } finally {
            loader.shutdown()
            file.delete()
        }
    }

    /** Sample hardware-rendered window frames during identical real input on a warmed, local chapter list. */
    @androidx.annotation.RequiresApi(29)
    private fun recordScroll(window: Window, compose: ComposeContentTestRule, style: String, pass: Int, csv: StringBuilder) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val worker = HandlerThread("details-scroll-frames").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (total > 0) csv.appendLine("$style,$pass,$total,${metrics.getMetric(FrameMetrics.DRAW_DURATION)},$dropped")
        }
        val command = compose.runOnIdle {
            val rect = android.graphics.Rect()
            window.decorView.getWindowVisibleDisplayFrame(rect)
            val x = rect.centerX()
            "input swipe $x ${rect.top + rect.height() * 3 / 4} $x ${rect.top + rect.height() / 3} 480"
        }
        try {
            compose.runOnIdle { window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper)) }
            repeat(2) {
                ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
                compose.waitForIdle()
            }
        } finally {
            instrumentation.runOnMainSync { window.removeOnFrameMetricsAvailableListener(listener) }
            worker.quitSafely()
            worker.join()
        }
    }

    private fun assertVisibleForeground(compose: ComposeContentTestRule, text: String, expected: Color) {
        val bitmap = compose.onNodeWithText(text, useUnmergedTree = true).captureToImage().toPixelMap()
        val found = (0 until bitmap.height).any { y ->
            (0 until bitmap.width).any { x ->
                val pixel = bitmap[x, y]
                abs(pixel.red - expected.red) < 0.04f && abs(pixel.green - expected.green) < 0.04f &&
                    abs(pixel.blue - expected.blue) < 0.04f
            }
        }
        assertTrue("Expected preview foreground for $text", found)
    }

    private fun capture(compose: ComposeContentTestRule, context: Context, name: String) {
        val bitmap = compose.onNodeWithTag(SCREEN).captureToImage().asAndroidBitmap()
        try {
            writeEvidence(context, "$name.jpg", "image/jpeg") { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun writeEvidence(context: Context, filename: String, mime: String, write: (java.io.OutputStream) -> Unit) {
        if (Build.VERSION.SDK_INT >= 29) {
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val resolver = context.contentResolver
            resolver.delete(collection, "relative_path=? AND _display_name=?", arrayOf(OUTPUT_FOLDER, filename))
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, OUTPUT_FOLDER)
            }
            val uri = checkNotNull(resolver.insert(collection, values))
            checkNotNull(resolver.openOutputStream(uri)).use(write)
        } else {
            val dir = File(context.cacheDir, "details-visual-fixture").apply { mkdirs() }
            File(dir, filename).outputStream().use(write)
        }
    }

    private fun createArtwork(context: Context): File {
        val file = File(context.cacheDir, "details-visual-fixture-art.png")
        val bitmap = Bitmap.createBitmap(300, 420, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = LinearGradient(0f, 0f, 280f, 420f, intArrayOf(0xff35466c.toInt(), 0xffdb7292.toInt(),
                0xffefb888.toInt()), null, Shader.TileMode.CLAMP)
            canvas.drawPaint(paint)
            paint.shader = null
            paint.color = 0xffffd9a5.toInt()
            canvas.drawCircle(205f, 125f, 57f, paint)
            paint.color = 0xff313954.toInt()
            canvas.drawOval(-50f, 208f, 375f, 490f, paint)
            file.outputStream().use { stream -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) }
            return file
        } finally {
            bitmap.recycle()
        }
    }
}
