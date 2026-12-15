package org.koitharu.kotatsu.details.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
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
    private const val TRACE_TAG = "DetailsRenderFixture"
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
        val contrastBackdrop = mutableStateOf(false)
        val summaryOnly = mutableStateOf(false)
        compose.setContent {
            val selected = variant.value
            val colors = theme(selected?.dark ?: galleryDark.value)
            // The outer host deliberately uses the opposite mode. The preview must isolate its foreground.
            val outer = theme(selected?.let { !it.dark } ?: !galleryDark.value)
            MaterialTheme(colorScheme = outer.colorScheme) {
                CompositionLocalProvider(LocalContentColor provides outer.colorScheme.onBackground) {
                    MaterialTheme(colorScheme = colors.colorScheme) {
                        CompositionLocalProvider(LocalMiyorareVisualPalette provides colors.visualPalette) {
                            Box(Modifier.fillMaxSize().background(
                                if (selected == null && contrastBackdrop.value) Color.Magenta else colors.colorScheme.background,
                            ).testTag(SCREEN)) {
                                Box(Modifier.verticalScroll(rememberScrollState())) {
                                    if (selected == null) {
                                        StyleGallery(MangaDetailsVisualStyle.CLASSIC, centered = false) {}
                                    } else {
                                        MangaDetailsMaterialTheme(selected.style) {
                                            MangaDetailsVisualSample(centered = false, summaryOnly = summaryOnly.value)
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
            compose.runOnIdle {
                galleryDark.value = dark
                contrastBackdrop.value = true
            }
            val scheme = theme(dark).colorScheme
            val instruction = context.getString(R.string.manga_details_styles_instruction)
            assertTrue("Gallery instruction contrast must be readable", detailsContrast(scheme.onSurface, scheme.surface) >= 4.5f)
            assertVisibleColor(compose, instruction, scheme.onSurface)
            // A contrasting backdrop must not leak into the instruction's text surface.
            assertVisibleColor(compose, instruction, scheme.surface)
            compose.runOnIdle { contrastBackdrop.value = false }
            capture(compose, context, "gallery-${if (dark) "dark" else "light"}")
        }
        // The Appearance summary uses the same renderer but must remain illustrative.
        compose.runOnIdle {
            variant.value = Variant(MangaDetailsVisualStyle.NEXUS, true)
            summaryOnly.value = true
        }
        compose.onNodeWithText(context.getString(R.string.manga_details_style_sample_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.read)).assertHasNoClickAction()
        compose.onNodeWithText(context.getString(R.string.chapters)).assertDoesNotExist()
        for (frame in variants) {
            compose.runOnIdle {
                summaryOnly.value = false
                variant.value = frame
            }
            val scheme = theme(frame.dark).colorScheme
            val expected = resolveMangaDetailsMaterial(frame.style, frame.dark, scheme.primary, effects)?.ink ?: scheme.onBackground
            assertVisibleColor(compose, context.getString(R.string.manga_details_style_sample_title), expected)
            assertVisibleColor(compose, context.getString(R.string.chapters), expected)
            compose.onNodeWithText(context.getString(R.string.read)).assertHasNoClickAction()
            compose.onNodeWithText(context.getString(R.string.manga_details_style_sample_favourite)).assertHasNoClickAction()
            compose.onNodeWithText(context.getString(R.string.manga_details_style_sample_chapter, 1)).assertHasNoClickAction()
            // Evidence capture only for the dark variant. Rendering and the
            // foreground assertions above still cover all 22 variants.
            if (frame.dark) capture(compose, context, "preview-${frame.name}")
        }
    }

    // One style per test (light + dark) in a bounded 320x568dp viewport.
    // Atelier and Obsidian have also lost the emulator in isolated runs, so
    // trace the actual render and capture phases without changing assertions,
    // viewport, or evidence capture count. The native cause is still unknown.
    fun captureDetails(compose: ComposeContentTestRule, context: Context, style: MangaDetailsVisualStyle) {
        val selectedVariants = variants.filter { it.style == style }
        trace(style.id, "artwork-create-begin")
        val file = createArtwork(context)
        trace(style.id, "artwork-create-end")
        val art = Uri.fromFile(file).toString()
        val decoded = AtomicBoolean(false)
        val loader = ImageLoader.Builder(context).components {
            add(Interceptor { chain ->
                if (chain.request.data.toString() != art) throw IOException("Fixture accepts only local artwork")
                chain.proceed().also {
                    if (it is coil3.request.SuccessResult && decoded.compareAndSet(false, true)) {
                        trace(style.id, "artwork-decoded")
                    }
                }
            })
        }.build()
        val title = "The Paper Observatory"
        val chapters = (1..16).map { number ->
            ChapterListItem(SampleData.chapter.copy(id = number.toLong(), number = number.toFloat(),
                title = "Fixture chapter $number"), ChapterListItem.FLAG_UNREAD)
        }
        val details = MangaDetails(
            SampleData.mangaDetails.copy(title = title, source = MangaSource("MIHON_424242"),
                chapters = chapters.map { it.chapter }),
            null, null, "A mapmaker follows the stars to a forgotten observatory.", true,
        )
        val group = ChapterRange("fixture-group", 1L, chapters.size.toFloat(), chapters, expanded = true)
        val actions = DetailsTrackerForegroundContrastFixture.noopActions()
        val variant = mutableStateOf(selectedVariants.first())
        try {
            trace(variant.value.name, "set-content-begin")
            compose.setContent {
                val selected = variant.value
                val colors = theme(selected.dark)
                val firstCommit = remember(selected) { AtomicBoolean(false) }
                val firstDraw = remember(selected) { AtomicBoolean(false) }
                SideEffect {
                    if (firstCommit.compareAndSet(false, true)) trace(selected.name, "composition-committed")
                }
                MaterialTheme(colorScheme = colors.colorScheme) {
                    CompositionLocalProvider(LocalMiyorareVisualPalette provides colors.visualPalette) {
                        MangaDetailsMaterialTheme(selected.style) {
                            Box(Modifier.size(320.dp, 568.dp).testTag(SCREEN).drawWithContent {
                                val logDraw = firstDraw.compareAndSet(false, true)
                                if (logDraw) trace(selected.name, "draw-record-begin size=${size.width}x${size.height}")
                                drawContent()
                                // Recording draw commands is not proof of GPU completion.
                                if (logDraw) trace(selected.name, "draw-record-end")
                            }) {
                                DetailsExpressiveScreen(
                                    details = details,
                                    note = null, tags = emptyList(),
                                    historyInfo = HistoryInfo(chapters.size, -2, null, false, false, true, null),
                                    chapterPresentation = { ChapterListPresentation(chapters, listOf(group)) }, chapterReleasePrediction = null,
                                    isChapterFilterActive = false, isLoading = false,
                                    favouriteCount = 0, favouriteLabel = null, scrobblings = emptyList(),
                                    trackerPeople = DetailsPeopleUiState(), trackerRecommendations = DetailsPeopleUiState(),
                                    mangaUpdatesProgressFailed = false, genreRecommendations = GenreRecommendationsUiState(),
                                    expandedRelated = DetailsRelatedUiState(), relatedDiscoveryEnabled = false,
                                    localSize = { 0L }, indexedLocalBook = null, sourceTitle = "Fixture source",
                                    imageLoader = loader, coverUrl = art, backdropUrl = art, isBackdropEnabled = true,
                                    backdropBlurAmount = 0, visualEffectLevel = effects, style = DetailsUiMode.COMPACT,
                                    topInset = 0.dp, bottomContentPadding = 0.dp, onScroll = {}, actions = actions,
                                )
                            }
                        }
                    }
                }
            }
            trace(variant.value.name, "set-content-end")
            trace(style.id, "await-artwork-begin")
            compose.waitUntil(10_000) { decoded.get() }
            trace(style.id, "await-artwork-end")
            for (frame in selectedVariants) {
                trace(frame.name, "select-variant-begin")
                compose.runOnIdle { variant.value = frame }
                trace(frame.name, "scroll-hero-begin")
                val list = compose.onAllNodes(hasScrollAction()).onFirst()
                list.performScrollToIndex(0)
                compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
                trace(frame.name, "hero-visible")
                capture(compose, context, "details-${frame.name}")
                trace(frame.name, "scroll-chapters-begin")
                list.performScrollToKey("chapter-range:${group.key}")
                compose.onNodeWithText(title, useUnmergedTree = true).assertIsNotDisplayed()
                compose.onNodeWithText("Fixture chapter 1", useUnmergedTree = true).assertIsDisplayed()
                trace(frame.name, "chapters-visible")
                // No second evidence capture after scrolling: chapter rows are
                // still rendered and asserted for every variant. This halves
                // Details captures from 44 to 22 across the style tests.
            }
        } finally {
            loader.shutdown()
            file.delete()
        }
    }

    private fun assertVisibleColor(compose: ComposeContentTestRule, text: String, expected: Color) {
        val bitmap = compose.onNodeWithText(text, useUnmergedTree = true).captureToImage().toPixelMap()
        val found = (0 until bitmap.height).any { y ->
            (0 until bitmap.width).any { x ->
                val pixel = bitmap[x, y]
                abs(pixel.red - expected.red) < 0.04f && abs(pixel.green - expected.green) < 0.04f &&
                    abs(pixel.blue - expected.blue) < 0.04f
            }
        }
        assertTrue("Expected rendered color for $text", found)
    }

    // The existing runtime collector streams logcat even if the device disappears.
    // Log only synthetic fixture identifiers and phases, never user data.
    private fun trace(name: String, phase: String) {
        Log.i(TRACE_TAG, "$name phase=$phase")
    }

    private fun capture(compose: ComposeContentTestRule, context: Context, name: String) {
        trace(name, "capture-begin")
        val bitmap = compose.onNodeWithTag(SCREEN).captureToImage().asAndroidBitmap()
        try {
            trace(name, "capture-readback size=${bitmap.width}x${bitmap.height}")
            writeEvidence(context, "$name.jpg", "image/jpeg") { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream))
            }
            trace(name, "capture-written")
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
