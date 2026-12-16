package org.koitharu.kotatsu.details.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.SemanticsNodeInteraction
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette
import org.koitharu.kotatsu.core.ui.miyorareThemeColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import android.content.res.Configuration
import android.graphics.Canvas
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.DetailsUiMode
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.details.data.ChapterPersonalMetadata
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.details.ui.model.HistoryInfo
import org.koitharu.kotatsu.details.ui.pager.filterChapterSearch
import org.koitharu.kotatsu.local.library.LocalBook
import org.koitharu.kotatsu.local.library.LocalChapter
import org.koitharu.kotatsu.local.library.LocalContentType
import org.koitharu.kotatsu.local.library.LocalTreeScanner.Node
import org.koitharu.kotatsu.local.library.PdfKind
import org.koitharu.kotatsu.local.library.PdfMode
import org.koitharu.kotatsu.local.library.PdfReading
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.scrobbling.common.domain.model.*
import java.io.IOException

/** Real Compose semantics with a portrait loader that can never reach the network. */
class TrackerPeopleSectionTest {
	@get:Rule val compose = createComposeRule()
	private val context = InstrumentationRegistry.getInstrumentation().targetContext
	private val loader = ImageLoader.Builder(context).components {
		add(object : Interceptor {
			override suspend fun intercept(chain: Interceptor.Chain): ImageResult = throw IOException("Fixture-only portrait loader")
		})
	}.build()
	private val service = ScrobblerService.ANILIST

	@Test fun livePickerKeepsSelectionLocalUntilApply() {
		val style = org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle.CLASSIC
		val draft = mutableStateOf(style)
		val writes = mutableListOf<String>()
		var closed = false
		compose.setContent {
			LiveDetailsStyleSheet(style, draft.value, false, { draft.value = it }, { closed = true }) {
				writes += it.id
				true
			}
		}
		val target = org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle.BLOOM
		val name = context.getString(target.title).substringBefore(" — ")
		compose.onNode(hasScrollAction()).performScrollToNode(hasText(name))
		compose.onNodeWithText(name).performClick()
		compose.runOnIdle { assertEquals(target, draft.value); assertTrue(writes.isEmpty()) }
		compose.onNodeWithText(context.getString(R.string.apply)).performClick()
		compose.runOnIdle { assertEquals(listOf(target.id), writes); assertTrue(closed) }
	}

	@Test fun livePickerDragSettlesOrCancelsDraftWithoutSaving() {
		val applied = MangaDetailsVisualStyle.CLASSIC
		val visible = mutableStateOf(true)
		var saves = 0
		compose.setContent {
			if (visible.value) {
				val draft = androidx.compose.runtime.remember { mutableStateOf(applied) }
				LiveDetailsStyleSheet(applied, draft.value, false, { draft.value = it },
					{ visible.value = false }, { saves++; true })
			}
		}
		val grid = compose.onNode(hasScrollAction())
		grid.performTouchInput { swipe(center, center + Offset(0f, height / 3f), 400) }
		val target = context.getString(MangaDetailsVisualStyle.BLOOM.title).substringBefore(" — ")
		grid.performScrollToNode(hasText(target))
		compose.onNodeWithText(target).performClick()
		val handle = compose.onNodeWithTag("liveStyleHandle")
		handle.performTouchInput { swipe(center, center + Offset(0f, height / 2f), 400) }
		handle.assertIsDisplayed()
		handle.performTouchInput { swipe(center, center + Offset(0f, height / 2f), 40) }
		handle.assertIsDisplayed()
		val gridHeight = grid.fetchSemanticsNode().size.height
		handle.performTouchInput { swipe(center, center + Offset(0f, gridHeight + height.toFloat()), 350) }
		compose.runOnIdle { assertFalse(visible.value); assertEquals(0, saves) }
	}

	@After fun closeLoader() { loader.shutdown() }

	private fun withIsolatedMaterialPreferences(
		verify: suspend (Context, SharedPreferences) -> Unit,
	) = runBlocking {
		val name = "manga_material_test_${UUID.randomUUID()}"
		val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
		val isolatedContext = object : ContextWrapper(context) {
			override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
		}
		try {
			verify(isolatedContext, prefs)
		} finally {
			context.deleteSharedPreferences(name)
		}
	}

	@Test fun mangaMaterialPersistsSeparatelyFromLayoutModeAndColour() = withIsolatedMaterialPreferences { isolatedContext, _ ->
		val settings = AppSettings(isolatedContext)
		settings.detailsUiMode = DetailsUiMode.EXPRESSIVE
		settings.setTheme(AppCompatDelegate.MODE_NIGHT_YES)
		val colorScheme = settings.colorScheme
		assertEquals(MangaDetailsVisualStyle.CLASSIC, settings.observeMangaDetailsVisualStyle().first())
		assertEquals(MangaDetailsVisualStyle.CLASSIC, settings.currentMangaDetailsVisualStyleOrNull())
		for (style in MangaDetailsVisualStyle.entries) {
			assertTrue(settings.saveMangaDetailsVisualStyle(style))
			assertEquals(style, settings.currentMangaDetailsVisualStyleOrNull())
			val recreated = AppSettings(isolatedContext)
			assertEquals(style, recreated.currentMangaDetailsVisualStyleOrNull())
			assertEquals(style, recreated.observeMangaDetailsVisualStyle().first())
			assertEquals(DetailsUiMode.EXPRESSIVE, recreated.detailsUiMode)
			assertEquals(AppCompatDelegate.MODE_NIGHT_YES, recreated.theme)
			assertEquals(colorScheme, recreated.colorScheme)
		}
		settings.upsertAll(mapOf("manga_details_visual_style" to "future-style"))
		assertEquals(MangaDetailsVisualStyle.CLASSIC, settings.currentMangaDetailsVisualStyleOrNull())
		assertEquals(MangaDetailsVisualStyle.CLASSIC, settings.observeMangaDetailsVisualStyle().first())
		assertEquals("future-style", settings.getAllValues()["manga_details_visual_style"])
		settings.upsertAll(mapOf(AppSettings.KEY_DETAILS_UI to DetailsUiMode.COMPACT.name))
		assertEquals("future-style", settings.getAllValues()["manga_details_visual_style"])
	}

	@Test fun aFailedMaterialWriteLeavesThePreviouslyAppliedStyle() = withIsolatedMaterialPreferences { isolatedContext, prefs ->
		val original = AppSettings(isolatedContext)
		assertTrue(original.saveMangaDetailsVisualStyle(MangaDetailsVisualStyle.ROYAL))
		val commitStarted = CountDownLatch(1)
		val finishCommit = CountDownLatch(1)
		val failingPrefs = object : SharedPreferences by prefs {
			override fun edit(): SharedPreferences.Editor {
				val editor = prefs.edit()
				return object : SharedPreferences.Editor by editor {
					override fun putString(key: String?, value: String?): SharedPreferences.Editor {
						editor.putString(key, value)
						return this
					}

					override fun commit(): Boolean {
						// SharedPreferences can publish memory before reporting a disk-write failure.
						editor.apply()
						commitStarted.countDown()
						check(finishCommit.await(10, TimeUnit.SECONDS)) { "Fixture did not release commit" }
						return false
					}
				}
			}
		}
		val failingContext = object : ContextWrapper(isolatedContext) {
			override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = failingPrefs
		}
		val settings = AppSettings(failingContext)
		coroutineScope {
			val save = async(Dispatchers.IO) { settings.saveMangaDetailsVisualStyle(MangaDetailsVisualStyle.ATELIER) }
			try {
				assertTrue("Write did not start", commitStarted.await(5, TimeUnit.SECONDS))
				// The editor has changed memory, but the write is not committed. Entry must not block
				// on disk or publish the unconfirmed material.
				assertNull(settings.currentMangaDetailsVisualStyleOrNull())
			} finally {
				finishCommit.countDown()
			}
			assertFalse(save.await())
		}
		assertEquals(MangaDetailsVisualStyle.ROYAL, settings.currentMangaDetailsVisualStyleOrNull())
		assertEquals(MangaDetailsVisualStyle.ROYAL, settings.observeMangaDetailsVisualStyle().first())
		assertEquals("royal", settings.getAllValues()["manga_details_visual_style"])
	}

    // Selected by the existing Details Android 15 runtime suite; unlike a new standalone test
    // class these checks are guaranteed to execute under the current CI selector.
    @Test fun darkTrackerForegroundIgnoresIncorrectBlackAmbient() =
        DetailsTrackerForegroundContrastFixture.checkForeground(compose, context, loader, dark = true, amoled = false, custom = false)

    @Test fun lightTrackerForegroundIgnoresIncorrectWhiteAmbient() =
        DetailsTrackerForegroundContrastFixture.checkForeground(compose, context, loader, dark = false, amoled = false, custom = false)

    @Test fun amoledTrackerForegroundIgnoresIncorrectBlackAmbient() =
        DetailsTrackerForegroundContrastFixture.checkForeground(compose, context, loader, dark = true, amoled = true, custom = false)

    @Test fun customDarkTrackerForegroundIgnoresIncorrectBlackAmbient() =
        DetailsTrackerForegroundContrastFixture.checkForeground(compose, context, loader, dark = true, amoled = false, custom = true)

    @Test fun onDeviceLightAndDarkPaletteResourcesRenderWithDistinctSurfaces() {
        fun themed(mode: Int) = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
        )
        val light = themed(Configuration.UI_MODE_NIGHT_NO)
        val dark = themed(Configuration.UI_MODE_NIGHT_YES)
        assertEquals(Color.rgb(247, 244, 239), ContextCompat.getColor(light, R.color.smart_local_ink))
        assertEquals(Color.rgb(16, 28, 43), ContextCompat.getColor(dark, R.color.smart_local_ink))
        assertEquals(Color.rgb(32, 50, 71), ContextCompat.getColor(light, R.color.smart_local_cream))
        assertEquals(Color.rgb(245, 233, 217), ContextCompat.getColor(dark, R.color.smart_local_cream))

        fun drawableLuminance(ctx: android.content.Context, id: Int): Double {
            val image = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            try {
                val d = ContextCompat.getDrawable(ctx, id) ?: error("Missing local background: $id")
                d.setBounds(0, 0, image.width, image.height)
                d.draw(Canvas(image))
                return ColorUtils.calculateLuminance(image.getPixel(128, 128))
            } finally {
                image.recycle()
            }
        }
        for (id in listOf(R.drawable.bg_smart_local_archive_hero,
                R.drawable.bg_smart_local_archive_stat, R.drawable.bg_smart_local_archive_resume)) {
            assertTrue("Local day background must be bright", drawableLuminance(light, id) >= 0.55)
            assertTrue("Local night background must stay cinematic", drawableLuminance(dark, id) < 0.25)
        }
    }

    @Test fun onDeviceGalleryRevisitReusesDecodedThumbnailAndInvalidatesOnRevision() {
        val chapterItems = (0 until 48).map { index ->
            ChapterListItem(SampleData.chapter.copy(
                id = 70_000L + index, url = "local://gallery-probe/$index",
                title = "Decode probe $index", number = index.toFloat(), uploadDate = 0L,
            ), ChapterListItem.FLAG_UNREAD)
        }
        val firstId = chapterItems.first().chapter.id
        val encoded = ByteArrayOutputStream().also { stream ->
            Bitmap.createBitmap(48, 72, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.BLUE)
                compress(Bitmap.CompressFormat.PNG, 100, stream)
                recycle()
            }
        }.toByteArray()
        val revision = androidx.compose.runtime.mutableLongStateOf(1L)
        val decodes = ConcurrentHashMap<Long, AtomicInteger>()
        val fetches = ConcurrentHashMap<Long, AtomicInteger>()
        val memoryHits = ConcurrentHashMap<Long, AtomicInteger>()
        compose.setContent {
            MaterialTheme {
                LocalChapterGallery(
                    chapters = chapterItems, mangaTitle = "Decode probe",
                    bottomPadding = 0.dp, topPadding = 0.dp,
                    imageLoader = loader,
                    galleryRevision = revision.longValue,
                    thumbnailMemoryKey = { chapter -> "fixture-gallery:${chapter.id}:revision-${revision.longValue}" },
                    coverForChapter = { chapter ->
                        fetches.computeIfAbsent(chapter.id) { AtomicInteger() }.incrementAndGet()
                        encoded
                    },
                    onChapterClick = {},
                    onThumbnailDecoded = { chapter ->
                        decodes.computeIfAbsent(chapter.id) { AtomicInteger() }.incrementAndGet()
                    },
                    onThumbnailMemoryHit = { chapter ->
                        memoryHits.computeIfAbsent(chapter.id) { AtomicInteger() }.incrementAndGet()
                    },
                )
            }
        }
        compose.waitUntil(15_000) { (decodes[firstId]?.get() ?: 0) == 1 }
        val initialDecodes = decodes[firstId]!!.get()
        val initialFetches = fetches[firstId]!!.get()
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Decode probe 40"))
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Decode probe 0"))
        compose.waitUntil(15_000) { (memoryHits[firstId]?.get() ?: 0) > 0 }
        val afterDecodes = decodes[firstId]!!.get()
        val afterFetches = fetches[firstId]!!.get()
        assertEquals("Revisit must skip decode while bounded Coil memory retains thumbnail", initialDecodes, afterDecodes)
        assertEquals("Revisit must skip derived disk fetch on memory hit", initialFetches, afterFetches)
        assertTrue("Bounded Coil memory should serve a revisit", (loader.memoryCache?.size ?: 0L) > 0L)
        android.util.Log.i("LocalGalleryDecodeProbe",
            "SYNTHETIC firstChapter initialDecodes=$initialDecodes afterDecodes=$afterDecodes " +
                "initialFetches=$initialFetches afterFetches=$afterFetches " +
                "memoryHits=${memoryHits[firstId]?.get()}")

        compose.runOnIdle { revision.longValue = 2L }
        compose.waitUntil(15_000) { (decodes[firstId]?.get() ?: 0) == 2 }
        assertEquals("New thumbnail identity must fetch fresh bytes", 2, fetches[firstId]!!.get())
    }


    @Test fun allMaterialsRenderTheIllustrativePreviewInLightAndDarkWithoutActions() =
        MangaDetailsRenderFixture.capturePreviews(compose, context)

    // Keep each style in its own test to attribute failures independently.
    // Both modes and the existing render assertions remain covered; isolated
    // emulator failures are not evidence of cumulative suite load alone.
    @Test fun classicMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.CLASSIC)

    @Test fun signatureMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.SIGNATURE)

    @Test fun auroraMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.AURORA)

    @Test fun titaniumMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.TITANIUM)

    @Test fun obsidianMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.OBSIDIAN)

    @Test fun cinematicMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.CINEMATIC)

    @Test fun mangaInkMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.MANGA_INK)

    @Test fun nexusMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.NEXUS)

    @Test fun royalMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.ROYAL)

    @Test fun atelierMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.ATELIER)

    @Test fun bloomMaterialRendersThroughTheSharedDetailsScreen() =
        MangaDetailsRenderFixture.captureDetails(compose, context, MangaDetailsVisualStyle.BLOOM)

    @Test fun compactHeroEyeShowsSourceAndCompressesStatus() =
        verifySourceStatusInteraction(centered = false, compactExpanded = false, width = 220)

    @Test fun centeredHeroEyeShowsSourceAndCompressesStatus() =
        verifySourceStatusInteraction(centered = true, compactExpanded = false, width = 320)

    @Test fun expandedCompactHeroEyeShowsSourceAndCompressesStatus() =
        verifySourceStatusInteraction(centered = false, compactExpanded = true, width = 220)

    @Test fun darkMaterialsPreserveHeroSourceMaskingAndReveal() =
        verifySourceStatusInteraction(
            centered = false, compactExpanded = false, width = 220,
            initialMaterial = MangaDetailsVisualStyle.MANGA_INK,
            nextMaterial = MangaDetailsVisualStyle.ATELIER,
        )

    private fun verifySourceStatusInteraction(
        centered: Boolean,
        compactExpanded: Boolean,
        width: Int,
        initialMaterial: MangaDetailsVisualStyle = MangaDetailsVisualStyle.CLASSIC,
        nextMaterial: MangaDetailsVisualStyle? = null,
    ) {
        val sourceName = "Komik manga indonesia"
        val renderedStatus = "Masih lanjut"
        val manga = SampleData.mangaDetails.copy(
            source = MangaSource("MIHON_424242"),
            url = "https://example.invalid/manga/hero-source-status",
            publicUrl = "https://example.invalid/manga/hero-source-status",
        )
        val colors = miyorareThemeColors(
            preset = MiyorareThemePreset.MIYORARE,
            customAccent = MiyorareAppearance.DEFAULT_CUSTOM_ACCENT,
            darkTheme = true,
            amoled = false,
            effectLevel = VisualEffectLevel.LIGHT,
        )
        val mangaState = mutableStateOf(manga)
        val material = mutableStateOf(initialMaterial)
        var sourceNavigations = 0
        compose.setContent {
            MaterialTheme(colorScheme = colors.colorScheme) {
                CompositionLocalProvider(LocalMiyorareVisualPalette provides colors.visualPalette) {
                    MangaDetailsMaterialTheme(material.value) {
                        Box(androidx.compose.ui.Modifier.width(width.dp)) {
                            HeroSourceStatusRow(
                                manga = mangaState.value,
                                sourceTitle = sourceName,
                                imageLoader = loader,
                                status = renderedStatus,
                                showActiveRelease = true,
                                accent = colors.colorScheme.primary,
                                centered = centered,
                                compactExpanded = compactExpanded,
                                onSourceClick = { sourceNavigations++ },
                            )
                        }
                    }
                }
            }
        }

        val sourceText = compose.onNodeWithTag("hero-source-title", useUnmergedTree = true)
        val sourceContent = compose.onNodeWithTag("hero-source-content")
        val statusCard = compose.onNodeWithTag("hero-status-card")
        val toggle = compose.onNodeWithTag("hero-source-toggle")
        val showLabel = context.getString(R.string.details_show_source)
        val hideLabel = context.getString(R.string.details_hide_source)
        val releaseText = context.getString(R.string.details_release_active)

        fun assertHiddenWithNormalStatus() {
            compose.onNodeWithContentDescription(showLabel).assertIsDisplayed()
            compose.onNodeWithTag("hero-source-eye-off", useUnmergedTree = true).assertExists()
            compose.onNodeWithTag("hero-source-eye-open", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.details_source), useUnmergedTree = true).assertIsDisplayed()
            sourceText.assertTextEquals("...")
            compose.onNodeWithTag("hero-source-favicon", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText(sourceName, useUnmergedTree = true).assertDoesNotExist()
            statusCard.assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.status), useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(renderedStatus, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(releaseText, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("hero-status-icon", useUnmergedTree = true).assertIsDisplayed()
        }

        assertHiddenWithNormalStatus()
        if (nextMaterial != null) {
            compose.runOnIdle { material.value = nextMaterial }
            assertHiddenWithNormalStatus()
        }
        val normalSourceWidth = sourceContent.fetchSemanticsNode().boundsInRoot.width
        val normalStatusWidth = statusCard.fetchSemanticsNode().boundsInRoot.width

        toggle.performClick()
        compose.onNodeWithContentDescription(hideLabel).assertIsDisplayed()
        compose.onNodeWithTag("hero-source-eye-open", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("hero-source-eye-off", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("hero-source-favicon", useUnmergedTree = true).assertIsDisplayed()
        sourceText.assertTextEquals(sourceName)
        assertTextOverflow(sourceText, expected = false)
        statusCard.assertIsDisplayed()
        compose.onNodeWithTag("hero-status-icon", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.status), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(renderedStatus, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(releaseText, useUnmergedTree = true).assertDoesNotExist()
        assertTrue("Opened Source must get more width",
            sourceContent.fetchSemanticsNode().boundsInRoot.width > normalSourceWidth)
        assertTrue("Status must be narrower, not removed",
            statusCard.fetchSemanticsNode().boundsInRoot.width < normalStatusWidth)
        val statusAccessibility = statusCard.fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue("Icon-only Status must announce its value", statusAccessibility.contains(renderedStatus))
        compose.runOnIdle { assertEquals("Eye click must not navigate", 0, sourceNavigations) }

        sourceContent.performClick()
        compose.runOnIdle { assertEquals("Source content navigates once", 1, sourceNavigations) }

        toggle.performClick()
        assertHiddenWithNormalStatus()
        assertEquals("Closing eye restores main Source sizing", normalSourceWidth,
            sourceContent.fetchSemanticsNode().boundsInRoot.width, 1f)
        assertEquals("Closing eye restores full Status sizing", normalStatusWidth,
            statusCard.fetchSemanticsNode().boundsInRoot.width, 1f)
        compose.runOnIdle { assertEquals(1, sourceNavigations) }

        toggle.performClick()
        compose.runOnIdle { mangaState.value = manga.copy(source = MangaSource("MIHON_424243")) }
        assertHiddenWithNormalStatus()
        toggle.performClick()
        compose.runOnIdle { mangaState.value = mangaState.value.copy(id = manga.id + 1) }
        assertHiddenWithNormalStatus()
    }

	private val previewGenres = listOf("Drama", "Adult", "Seinen", "Harem", "Mature", "Smut")

	private fun genreTags(titles: List<String>): List<ChipsView.ChipModel> {
		val source = MangaSource("MIHON_424242")
		return titles.map { title ->
			ChipsView.ChipModel(
				title = title,
				tint = if (title == "Adult" || title == "Ecchi") R.color.warning else 0,
				data = MangaTag(title = title, key = title.lowercase(), source = source),
			)
		}
	}

	private fun showGenres(titles: List<String>, onClick: (MangaTag) -> Unit = {}) {
		val tags = genreTags(titles)
		compose.setContent {
			MaterialTheme {
				Box(androidx.compose.ui.Modifier.width(300.dp)) {
					TagsSection(tags, MaterialTheme.colorScheme.primary, onClick)
				}
			}
		}
	}

	private fun assertNoGenreControls() {
		compose.onNodeWithText(context.getString(R.string.expand)).assertDoesNotExist()
		compose.onNodeWithText(context.getString(R.string.details_show_all)).assertDoesNotExist()
		compose.onAllNodesWithText(context.getString(R.string.collapse)).assertCountEquals(0)
	}

	private fun assertGenreControls() {
		compose.onNodeWithText(context.getString(R.string.expand)).assertIsDisplayed().assertHasClickAction()
		compose.onNodeWithText(context.getString(R.string.details_show_all)).assertIsDisplayed().assertHasClickAction()
	}

	private fun genreLabelLayout(title: String): TextLayoutResult {
		val results = mutableListOf<TextLayoutResult>()
		compose.onNodeWithText(title, useUnmergedTree = true)
			.assertIsDisplayed()
			.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
		return results.single()
	}

	private fun assertFullGenreLabel(title: String) {
		val layout = genreLabelLayout(title)
		assertEquals(1, layout.lineCount)
		assertFalse(layout.isLineEllipsized(0))
		assertEquals(title.length, layout.getLineEnd(0, visibleEnd = true))
		assertFalse(layout.didOverflowHeight)
		// Semantics can rebuild the paragraph at the parent's max width. Check the actual line instead.
		assertTrue(layout.getLineLeft(0) >= 0f)
		assertTrue(layout.getLineRight(0) <= layout.size.width)
	}

	@Test fun singleGenreIsClickableWithoutExpansionControls() {
		var clicked: MangaTag? = null
		showGenres(listOf("Ai generated")) { clicked = it }
		assertFullGenreLabel("Ai generated")
		assertNoGenreControls()
		compose.onNodeWithText("Ai generated").assertIsDisplayed().assertHasClickAction().performClick()
		compose.runOnIdle { assertEquals("ai generated", clicked?.key) }
	}

	@Test fun fourVisibleGenresCanExpandToRevealTruncatedLabels() {
		val titles = listOf("Bald", "Ai generated", "Sole female", "Mosaic censorship")
		showGenres(titles)
		titles.forEach { compose.onNodeWithText(it).assertIsDisplayed().assertHasClickAction() }
		titles.drop(1).forEach { assertTrue(genreLabelLayout(it).isLineEllipsized(0)) }
		assertGenreControls()

		compose.onNodeWithText(context.getString(R.string.expand)).performClick()
		titles.forEach(::assertFullGenreLabel)
		compose.onAllNodesWithText(context.getString(R.string.collapse)).assertCountEquals(2)
		compose.onAllNodesWithText(context.getString(R.string.collapse))[0].performClick()
		titles.drop(1).forEach { assertTrue(genreLabelLayout(it).isLineEllipsized(0)) }
		assertGenreControls()
	}

	@Test fun sixVisibleGenresOnlyNeedControlsWhileLabelsAreTruncated() {
		var clicked: MangaTag? = null
		val tags = genreTags(previewGenres)
		val width = mutableStateOf(300.dp)
		val fontScale = mutableStateOf(1f)
		compose.setContent {
			val density = Density(LocalDensity.current.density, fontScale.value)
			CompositionLocalProvider(LocalDensity provides density) {
				MaterialTheme {
					Box(androidx.compose.ui.Modifier.requiredWidth(width.value)) {
						TagsSection(tags, MaterialTheme.colorScheme.primary) { clicked = it }
					}
				}
			}
		}
		previewGenres.forEach { compose.onNodeWithText(it).assertIsDisplayed().assertHasClickAction() }
		assertTrue(genreLabelLayout("Seinen").isLineEllipsized(0))
		assertGenreControls()
		compose.onNodeWithText("Adult").performClick()
		compose.runOnIdle {
			assertEquals("adult", clicked?.key)
			clicked = null
			width.value = 420.dp
		}

		previewGenres.forEach { compose.onNodeWithText(it).assertIsDisplayed().assertHasClickAction() }
		previewGenres.forEach(::assertFullGenreLabel)
		assertNoGenreControls()
		compose.onNodeWithText("Adult").performClick()
		compose.runOnIdle { assertEquals("adult", clicked?.key) }

		compose.runOnIdle { fontScale.value = 1.8f }
		assertTrue(genreLabelLayout("Seinen").isLineEllipsized(0))
		assertGenreControls()
		compose.onNodeWithText(context.getString(R.string.details_show_all)).performClick()
		assertFullGenreLabel("Seinen")
		compose.runOnIdle { fontScale.value = 1f }
		previewGenres.forEach(::assertFullGenreLabel)
		assertNoGenreControls()
	}

	@Test fun hiddenGenreNeedsControlsEvenWhenAllVisibleLabelsFit() {
		val titles = listOf("A", "B", "C", "D", "E", "F", "G")
		showGenres(titles)
		titles.take(6).forEach(::assertFullGenreLabel)
		compose.onNodeWithText("G").assertDoesNotExist()
		assertGenreControls()
		compose.onNodeWithText(context.getString(R.string.expand)).performClick()
		assertFullGenreLabel("G")
		compose.onAllNodesWithText(context.getString(R.string.collapse)).assertCountEquals(2)
	}

	@Test fun bothGenreControlsRestoreTheFourChipFirstRowAfterWrapping() {
		val extra = listOf("Action", "Comedy")
		showGenres(previewGenres + extra)
		val expand = context.getString(R.string.expand)
		val showAll = context.getString(R.string.details_show_all)
		val collapse = context.getString(R.string.collapse)
		fun bounds(label: String) = compose.onNodeWithText(label)
			.assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot

		val initial = previewGenres.map(::bounds)
		assertTrue(initial.take(4).all { it.top == initial.first().top })
		assertTrue(initial.drop(4).all { it.top > initial.first().top })
		val toggle = bounds(expand)
		compose.onNodeWithText(showAll).assertIsDisplayed().assertHasClickAction()
		extra.forEach { compose.onNodeWithText(it).assertDoesNotExist() }

		compose.onNodeWithText(expand).performClick()
		extra.forEach { compose.onNodeWithText(it).assertIsDisplayed().assertHasClickAction() }
		val expanded = previewGenres.map(::bounds)
		assertTrue(expanded[3].top > expanded.first().top)
		compose.onAllNodesWithText(collapse).assertCountEquals(2)
		compose.onAllNodesWithText(collapse)[1].performClick()
		assertEquals(initial, previewGenres.map(::bounds))
		assertEquals(toggle, bounds(expand))
		extra.forEach { compose.onNodeWithText(it).assertDoesNotExist() }

		compose.onNodeWithText(showAll).performClick()
		assertEquals(expanded, previewGenres.map(::bounds))
		extra.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
		compose.onAllNodesWithText(collapse)[0].performClick()
		assertEquals(initial, previewGenres.map(::bounds))
		assertEquals(toggle, bounds(expand))
		extra.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
	}

	@Test fun longGenreLabelIsEllipsizedUntilExpandedAndAgainAfterCollapse() {
		val title = "Psychological"
		var clicked: MangaTag? = null
		showGenres(listOf("Drama", "Ecchi", title, "Romance", "Action", "Adult", "Comedy")) { clicked = it }

		assertTrue(genreLabelLayout(title).isLineEllipsized(0))
		compose.onNodeWithText(title).performClick()
		compose.runOnIdle { assertEquals("psychological", clicked?.key) }

		compose.onNodeWithText(context.getString(R.string.expand)).performClick()
		assertFullGenreLabel(title)

		compose.onAllNodesWithText(context.getString(R.string.collapse))[0].performClick()
		assertTrue(genreLabelLayout(title).isLineEllipsized(0))
	}

	@Test fun warningAndRegularGenreChipsAlignInCollapsedAndExpandedRows() {
		val titles = listOf("Drama", "Ecchi", "Psychological", "Romance", "Action", "Adult")
		val tags = genreTags(titles + "Comedy")
		val colors = miyorareThemeColors(
			preset = MiyorareThemePreset.MIYORARE,
			customAccent = MiyorareAppearance.DEFAULT_CUSTOM_ACCENT,
			darkTheme = true,
			amoled = false,
			effectLevel = VisualEffectLevel.FULL,
		)
		var clicked: MangaTag? = null
		compose.setContent {
			MaterialTheme(colorScheme = colors.colorScheme) {
				CompositionLocalProvider(LocalMiyorareVisualPalette provides colors.visualPalette) {
					MangaDetailsMaterialTheme(MangaDetailsVisualStyle.NEXUS) {
						TagsSection(tags, MaterialTheme.colorScheme.primary) { clicked = it }
					}
				}
			}
		}
		fun assertAligned(row: List<String>) {
			val bounds = row.map {
				compose.onNodeWithText(it).assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
			}
			bounds.zipWithNext().forEach { (left, right) ->
				assertTrue(left.right <= right.left)
				assertEquals(left.top, right.top, 0f)
				assertEquals(left.height, right.height, 0f)
			}
		}
		assertAligned(titles.take(4))
		assertAligned(titles.drop(4))
		compose.onNodeWithText(context.getString(R.string.expand)).performClick()
		assertAligned(titles.take(2))
		compose.onNodeWithText("Ecchi").performClick()
		compose.runOnIdle { assertTrue(clicked === tags[1].data) }
	}

	@Test fun pdfDetailsWrapInOrderAndUpdateAutomaticAndManualLabels() {
		val config = Configuration(context.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag("id")) }
		val localized = android.view.ContextThemeWrapper(context.createConfigurationContext(config), R.style.Theme_Kotatsu)
		val text = pdfBook(PdfKind.TEXT)
		val book = mutableStateOf(text)
		var infoClicks = 0
		compose.setContent {
			CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides config) {
				MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme()) {
					Box(androidx.compose.ui.Modifier.width(280.dp)) {
						PdfOptions(book.value, MaterialTheme.colorScheme.primary, centered = true,
							save = { _, _, _ -> error("Displaying options must not save them") },
							onFileInfo = { infoClicks++ })
					}
				}
			}
		}
		val source = "PDF · Teks • Di perangkat"
		compose.onNodeWithText(source).assertIsDisplayed().assertHasNoClickAction()
		compose.onNodeWithText("PDF • Di perangkat").assertDoesNotExist()
		val labels = listOf("Rak: Otomatis (Novel)", "Cara baca: Otomatis (Teks mengalir)", "Informasi berkas")
		val rows = labels.map { label ->
			assertTextOverflow(compose.onNodeWithText(label, useUnmergedTree = true), false)
			compose.onNodeWithText(label).assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
		}
		assertTrue(rows.zipWithNext().all { (first, second) -> first.bottom <= second.top })
		compose.onNodeWithText("Informasi berkas").performClick()
		compose.runOnIdle {
			assertEquals(1, infoClicks)
			book.value = text.copy(pdfReading = PdfReading(manualShelf = LocalContentType.MANGA, mode = PdfMode.ORIGINAL))
		}
		compose.onNodeWithText("Rak: Manga").assertIsDisplayed()
		compose.onNodeWithText("Cara baca: Halaman asli").assertIsDisplayed()
		compose.onNodeWithText(source).assertIsDisplayed()
	}

	@Test fun pdfDetailsShowOneReaderPredictionOnlyWhenAllChaptersAgree() {
		val config = Configuration(context.resources.configuration).apply { setLocale(java.util.Locale.US) }
		val localized = android.view.ContextThemeWrapper(context.createConfigurationContext(config), R.style.Theme_Kotatsu)
		val book = mutableStateOf(pdfBook(PdfKind.HYBRID))
		compose.setContent {
			CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides config) {
				MaterialTheme {
					PdfOptions(book.value, MaterialTheme.colorScheme.primary, centered = false,
						save = { _, _, _ -> error("Unexpected write") }, onFileInfo = {})
				}
			}
		}
		compose.onNodeWithText("PDF · Mixed • On-device").assertHasNoClickAction()
		compose.onNodeWithText("Shelf: Automatic (Manga)").assertHasClickAction()
		compose.onNodeWithText("Reading mode: Automatic (Original pages)").assertHasClickAction()
		compose.onNodeWithText("File information").assertHasClickAction()
		compose.runOnIdle { book.value = pdfBook(PdfKind.IMAGE) }
		compose.onNodeWithText("PDF · Image • On-device").assertIsDisplayed()
		compose.runOnIdle { book.value = pdfBook(PdfKind.TEXT, PdfKind.IMAGE) }
		compose.onNodeWithText("PDF · Mixed • On-device").assertIsDisplayed()
		compose.onNodeWithText("Shelf: Automatic (Novel)").assertIsDisplayed()
		compose.onNodeWithText("Reading mode: Automatic").assertIsDisplayed()
		compose.runOnIdle { book.value = pdfBook(PdfKind.TEXT, null) }
		compose.onNodeWithText("Reading mode: Automatic").assertIsDisplayed()
		compose.runOnIdle { book.value = pdfBook(PdfKind.TEXT) }
		compose.onNodeWithText("Reading mode: Automatic (Flowing text)").assertIsDisplayed()
		compose.runOnIdle {
			book.value = book.value.copy(pdfReading = PdfReading(manualShelf = LocalContentType.NOVEL, mode = PdfMode.REFLOW))
		}
		compose.onNodeWithText("Shelf: Novel").assertIsDisplayed()
		compose.onNodeWithText("Reading mode: Flowing text").assertIsDisplayed()
		compose.runOnIdle { book.value = pdfBook(PdfKind.UNKNOWN) }
		compose.onNodeWithText("PDF · Undetermined • On-device").assertIsDisplayed()
		compose.onNodeWithText("Reading mode: Automatic").assertIsDisplayed()
	}

	private fun pdfBook(vararg kinds: PdfKind?): LocalBook {
		val chapters = kinds.mapIndexed { index, kind ->
			val node = Node("$index", "file:///books/$index.pdf", "$index.pdf", false, 10L, 1L)
			LocalChapter(node, emptyList(), pdfKind = kind)
		}
		val bookNode = chapters.singleOrNull()?.node ?: Node("books", "file:///books", "books", true, 0L, 1L)
		return LocalBook(
			rootUri = "file:///", node = bookNode, chapters = chapters, sidecars = emptyList(),
			title = null, authors = emptySet(), description = null, cover = null,
			ignored = 0, addedAt = 1L, scannedAt = 1L, newChapters = 0,
			pdfReading = PdfReading().observe(kinds.first() ?: PdfKind.UNKNOWN),
		)
	}

    private fun assertTextOverflow(node: SemanticsNodeInteraction, expected: Boolean) {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals("Unexpected hero text clipping/overflow", expected, results.single().hasVisualOverflow)
    }

	@Test fun characterPortraitNameAndRoleAndStaffAreRenderedWithProviderAttribution() {
		setContent(DetailsPeopleUiState(providers = listOf(provider(
			TrackerResult.Success(listOf(TrackerPerson("1", "Character One", "https://portrait.invalid/1.png", listOf("MAIN")))),
			TrackerResult.Success(listOf(TrackerPerson("2", "Staff One", null, listOf("Story")))),
		))))
		compose.onNodeWithTag("tracker-people:ANILIST:characters").assertExists()
		compose.onNodeWithTag("tracker-people:ANILIST:staff").assertExists()
		compose.onNodeWithText("Character One").assertExists()
		compose.onNodeWithText("MAIN").assertExists()
		compose.onNodeWithText("Staff One").assertExists()
		compose.onNodeWithText("Story").assertExists()
		compose.onNodeWithTag("tracker-person-image").assertExists()
		compose.onNodeWithTag("tracker-person-no-image").assertExists()
	}

	@Test fun missingImagesAndRolesDoNotInventProviderData() {
		setContent(DetailsPeopleUiState(providers = listOf(provider(
			TrackerResult.Unsupported,
			TrackerResult.Success(listOf(TrackerPerson("2", "Author Without Image", null, emptyList()))),
		))))
		compose.onNodeWithTag("tracker-people:ANILIST:characters").assertDoesNotExist()
		compose.onNodeWithText("Author Without Image").assertExists()
		compose.onNodeWithTag("tracker-person-no-image").assertExists()
		compose.onNodeWithTag("tracker-person-image").assertDoesNotExist()
	}

	@Test fun emptyUnsupportedAndUnmappedStatesHaveNoMisleadingSections() {
		setContent(DetailsPeopleUiState(providers = listOf(
			provider(TrackerResult.Empty(), TrackerResult.Unsupported),
			AssociatedTrackerDetails(ScrobblerService.KITSU, null, TrackerDetailsReadState.NO_MAPPING),
		)))
		compose.onNodeWithTag("tracker-people:ANILIST:characters").assertDoesNotExist()
		compose.onNodeWithTag("tracker-people:ANILIST:staff").assertDoesNotExist()
		compose.onNodeWithTag("tracker-people:KITSU:characters").assertDoesNotExist()
		compose.onNodeWithTag("tracker-people-loading").assertDoesNotExist()
	}

	@Test fun partialContentSurvivesIndependentFailureAndRetryNamesOnlyFailedProvider() {
		var retried: ScrobblerService? = null
		compose.setContent {
			MaterialTheme {
				TrackerPeopleSection(
					DetailsPeopleUiState(providers = listOf(provider(
						TrackerResult.Partial(listOf(TrackerPerson("1", "Available Character", null, listOf("MAIN"))), setOf(TrackerPartialReason.PROVIDER_ERROR)),
						TrackerResult.Error(IOException("raw internal secret-shaped error must not be visible")),
					))), loader, { retried = it }, {},
				)
			}
		}
		compose.onNodeWithText("Available Character").assertExists()
		compose.onNodeWithText(context.getString(R.string.tracker_people_partial)).assertExists()
		compose.onNodeWithText("raw internal secret-shaped error must not be visible").assertDoesNotExist()
		compose.onNodeWithText(context.getString(R.string.tracker_people_retry)).performClick()
		assertEquals(service, retried)
	}

	@Test fun loadingAndFailureNeverReplaceCoreSiblingContentAndPrivacyRemovalClearsPeople() {
		val state = mutableStateOf(DetailsPeopleUiState(isLoading = true))
		compose.setContent {
			MaterialTheme {
				Column {
					Text("Core chapters remain usable")
					TrackerPeopleSection(state.value, loader, {}, {})
				}
			}
		}
		compose.onNodeWithText("Core chapters remain usable").assertExists()
		compose.onNodeWithTag("tracker-people-loading").assertExists()
		compose.runOnIdle { state.value = DetailsPeopleUiState(providers = listOf(provider(
			TrackerResult.Success(listOf(TrackerPerson("1", "Visible Person", null, emptyList()))), TrackerResult.Empty(),
		))) }
		compose.onNodeWithText("Visible Person").assertExists()
		compose.runOnIdle { state.value = DetailsPeopleUiState() }
		compose.onNodeWithText("Visible Person").assertDoesNotExist()
		compose.onNodeWithText("Core chapters remain usable").assertExists()
	}

	@Test fun equalNamesAcrossProvidersRemainSeparateLanes() {
		val people = TrackerResult.Success(listOf(TrackerPerson("1", "Same Name", null, emptyList())))
		setContent(DetailsPeopleUiState(providers = listOf(
			provider(people, TrackerResult.Empty()),
			provider(people, TrackerResult.Empty()).copy(service = ScrobblerService.KITSU, target = TrackerTarget(ScrobblerService.KITSU, "42")),
		)))
		compose.onNodeWithTag("tracker-people:ANILIST:characters").assertExists()
		compose.onNodeWithTag("tracker-people:KITSU:characters").assertExists()
		compose.onAllNodesWithTag("tracker-person-no-image").assertCountEquals(2)
	}

	@Test fun fullDetailsCollapseAndNoteSearchPreserveChaptersPeopleAndRecommendationNavigation() {
		val remoteSource = org.koitharu.kotatsu.core.model.MangaSource("MIHON_424242")
		val chapter = SampleData.chapter.copy(id = 531L, title = "Ported chapter", number = 1f, uploadDate = 0L, source = remoteSource)
		val row = ChapterListItem(chapter, ChapterListItem.FLAG_UNREAD, personalMetadata = ChapterPersonalMetadata(5, "Peak encounter"))
		val rows = listOf(row)
		val query = mutableStateOf<String?>(null)
		var opened: TrackerRecommendation? = null
		var personal: ChapterListItem? = null
		val recommendation = TrackerRecommendation(TrackerTarget(service, "531"), "Preserved recommendation", null, TrackerRecommendationKind.RECOMMENDATION)
		val actions = DetailsExpressiveActions(
			onTagClick = {}, onCoverClick = {}, onScrobblingMore = {}, onScrobblingCardClick = {},
			onFavoriteClick = {}, onFavoriteLongClick = {}, onTitleClick = {}, onAuthorClick = {},
			onRelatedMore = {}, onRelatedClick = {}, onRelatedMangaClick = {}, onRelatedKeywordMore = { _, _ -> },
			onRelatedDiscoveryRequested = {}, onSourceClick = {}, onLocalClick = {},
			onGenreRecommendationsVisibilityChanged = {}, onReadClick = {}, onIncognitoClick = {}, onForgetHistoryClick = {},
			onChaptersClick = {}, onChapterOptionsClick = {}, onChapterOptionsSetDefaultClick = {}, onChapterOptionsResetClick = {},
			onChapterClick = {}, onChapterDownloadClick = {}, onChapterPersonalClick = { personal = it },
			onChapterNotesSearchClick = { query.value = "" }, onChapterNotesQueryChange = { query.value = it },
			onChapterNotesSearchExit = { query.value = null },
			onTrackerPeopleRequested = {}, onTrackerPeopleRetry = {}, onTrackerPeopleRefresh = {},
			onTrackerRecommendationsRequested = {}, onTrackerRecommendationsRetry = {}, onTrackerRecommendationsRefresh = {},
			onTrackerRecommendationClick = { opened = it }, onTrackerRecommendationProvider = {}, onMangaUpdatesProgressRetry = {},
		)
		compose.setContent {
			MaterialTheme {
				DetailsExpressiveScreen(
					details = MangaDetails(SampleData.mangaDetails.copy(source = remoteSource, chapters = listOf(chapter)), null, null, "Fixture description", true),
					note = null, tags = emptyList(), historyInfo = HistoryInfo(1, -2, null, false, false, true, null),
					chapterPresentation = { ChapterListPresentation(rows.filterChapterSearch("", query.value)) },
					chapterReleasePrediction = null, chapterNotesQuery = query.value,
					isChapterFilterActive = false, isLoading = false, favouriteCount = 0, favouriteLabel = null, scrobblings = emptyList(),
					trackerPeople = DetailsPeopleUiState(providers = listOf(provider(
						TrackerResult.Success(listOf(TrackerPerson("531", "Preserved character", null, listOf("MAIN")))),
						TrackerResult.Success(listOf(TrackerPerson("532", "Preserved staff", null, listOf("Story")))),
					))),
					trackerRecommendations = DetailsPeopleUiState(providers = listOf(provider(TrackerResult.Empty(), TrackerResult.Empty()).copy(
						recommendations = TrackerResult.Success(listOf(recommendation)),
					))),
					mangaUpdatesProgressFailed = false, genreRecommendations = GenreRecommendationsUiState(), expandedRelated = DetailsRelatedUiState(),
					relatedDiscoveryEnabled = false, localSize = { 0L }, indexedLocalBook = null, sourceTitle = "Fixture source", imageLoader = loader,
					coverUrl = null, backdropUrl = null, isBackdropEnabled = false, backdropBlurAmount = 0,
					visualEffectLevel = VisualEffectLevel.LIGHT, style = DetailsUiMode.COMPACT, topInset = 0.dp, bottomContentPadding = 0.dp,
					onScroll = {}, actions = actions,
				)
			}
		}
		fun scrollTo(matcher: androidx.compose.ui.test.SemanticsMatcher) {
			compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(matcher)
		}
		val collapse = context.getString(R.string.collapse)
		val expand = context.getString(R.string.expand)
		scrollTo(hasContentDescription(collapse))
		compose.onNodeWithContentDescription(collapse).performClick()
		compose.onNodeWithText("Ported chapter").assertDoesNotExist()
		scrollTo(hasTestTag("tracker-people:ANILIST:characters"))
		compose.onNodeWithText("Preserved character").assertExists()
		scrollTo(hasTestTag("tracker-people:ANILIST:staff"))
		compose.onNodeWithText("Preserved staff").assertExists()
		scrollTo(hasTestTag("tracker-recommendation:ANILIST:531"))
		compose.onNodeWithTag("tracker-recommendation:ANILIST:531").performClick()
		assertEquals(recommendation, opened)
		scrollTo(hasContentDescription(expand))
		compose.onNodeWithContentDescription(expand).performClick()
		compose.onNodeWithText("Ported chapter").assertExists()
		compose.onNodeWithContentDescription(context.getString(R.string.chapter_personal_edit)).performClick()
		assertEquals(row, personal)
		compose.runOnIdle { query.value = "" }
		compose.onNodeWithText(context.getString(R.string.chapter_search_notes)).performTextInput("missing note")
		compose.onNodeWithText(context.getString(R.string.chapter_search_notes_empty)).assertExists()
		compose.onNodeWithText("Ported chapter").assertDoesNotExist()
		compose.onNodeWithText(context.getString(R.string.chapter_search_notes)).performTextClearance()
		compose.onNodeWithText("Ported chapter").assertExists()
		compose.onNodeWithContentDescription(collapse).performClick()
		assertEquals("", query.value)
		compose.onNodeWithContentDescription(expand).performClick()
		compose.onNodeWithContentDescription(context.getString(R.string.chapter_search_notes_exit)).performClick()
		assertEquals(null, query.value)
		compose.onNodeWithText("Ported chapter").assertExists()
		assertEquals(ChapterPersonalMetadata(5, "Peak encounter"), row.personalMetadata)
	}

	private fun setContent(state: DetailsPeopleUiState) {
		compose.setContent { MaterialTheme { TrackerPeopleSection(state, loader, {}, {}) } }
	}
	private fun provider(characters: TrackerResult<TrackerPerson>, staff: TrackerResult<TrackerPerson>) = AssociatedTrackerDetails(
		service, TrackerTarget(service, "42"), TrackerDetailsReadState.LOADED, characters, staff,
	)
}
