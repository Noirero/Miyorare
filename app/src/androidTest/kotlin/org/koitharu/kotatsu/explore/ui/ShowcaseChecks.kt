package org.koitharu.kotatsu.explore.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.resolveMiyorareThemeColors
import org.koitharu.kotatsu.databinding.FragmentExploreBinding
import org.koitharu.kotatsu.databinding.ItemExploreRailBinding
import org.koitharu.kotatsu.explore.data.ExploreContentFilter
import org.koitharu.kotatsu.explore.data.ExploreContentState
import org.koitharu.kotatsu.explore.domain.ExploreVisibility
import org.koitharu.kotatsu.explore.domain.Showcase
import org.koitharu.kotatsu.explore.domain.ShowcaseGenre
import org.koitharu.kotatsu.explore.domain.ShowcaseOptions
import org.koitharu.kotatsu.explore.domain.GenrePicks
import org.koitharu.kotatsu.explore.domain.PickResult
import java.util.Locale
import org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity

private fun sampleShowcase(): Showcase {
	val manga = SampleData.manga.copy(source = LocalMangaSource, coverUrl = null, largeCoverUrl = null)
	val visibility = ExploreVisibility(0L, ExploreContentState(ExploreContentFilter.SFW, false), emptyMap(), true)
	return Showcase(
		ShowcaseOptions(visibility, true, false, true, emptySet()),
		top = listOf(manga.copy(title = "Banner")),
		taste = listOf(manga.copy(title = "Pick")),
		groups = ShowcaseGenre.entries.associateWith { listOf(manga.copy(title = "Book " + it.name)) },
	)
}

private fun scheme(accent: String, dark: Boolean, amoled: Boolean = false) = resolveMiyorareThemeColors(
	MiyorareModernPaletteSource.MATCH_THEME, MiyorareThemePreset.CUSTOM, accent,
	darkTheme = dark, amoled = amoled, effectLevel = VisualEffectLevel.BALANCED,
).colorScheme

private fun ComposeTestRule.showcaseList() = onNode(
	hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
)

internal fun ComposeTestRule.checkShowcaseHeadings(loader: ImageLoader) {
	val data = sampleShowcase()
	val schemes = listOf(scheme("#00796B", false), scheme("#FFAB40", true), scheme("#AAF122", true, true))
	val selected = mutableStateOf(schemes.first())
	ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
		lateinit var labels: Map<Int, String>
		scenario.onActivity { host ->
			labels = mapOf(
				0 to host.getString(R.string.showcase_top),
				2 to host.getString(R.string.showcase_taste),
				3 to "👻 " + host.getString(R.string.showcase_picks, host.getString(R.string.showcase_horror)),
			)
			val view = ComposeView(host).apply {
				setContent {
					MaterialTheme(colorScheme = selected.value) { ShowcaseScreen(data, loader) {} }
				}
			}
			host.addContentView(view, FrameLayout.LayoutParams(-1, -1))
		}
		for (colors in schemes) {
			runOnIdle { selected.value = colors }
			for ((index, text) in labels) {
				showcaseList().performScrollToIndex(index)
				val layouts = mutableListOf<TextLayoutResult>()
				onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
					.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
				val actual = layouts.single().layoutInput.style.color.toArgb()
				assertEquals(text, colors.onBackground.toArgb(), actual)
				assertTrue(text, ColorUtils.calculateContrast(actual, colors.background.toArgb()) >= 4.5)
			}
		}
	}
}

// Local coordinates avoid injecting input into a different window during emulator transitions.
internal fun ItemExploreRailBinding.dragThumb(shortBy: Int = 0) {
	val start = railThumb.left + railThumb.width / 2f
	root.dragAcross(start, root.width - start - shortBy)
}

internal fun FragmentExploreBinding.dragReturn(shortBy: Int = 0, cancel: Boolean = false) {
	val margin = (showcaseReturn.layoutParams as FrameLayout.LayoutParams).leftMargin
	val start = showcaseReturn.width / 2f
	showcaseReturn.dragAcross(start, start - showcaseReturn.left + margin + shortBy, cancel)
}

private fun View.dragAcross(start: Float, end: Float, cancel: Boolean = false) {
	val now = SystemClock.uptimeMillis()
	fun send(action: Int, x: Float) {
		val event = MotionEvent.obtain(now, now, action, x, height / 2f, 0)
		try {
			assertTrue(dispatchTouchEvent(event))
		} finally {
			event.recycle()
		}
	}
	send(MotionEvent.ACTION_DOWN, start)
	send(MotionEvent.ACTION_MOVE, end)
	send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, end)
}

internal fun ComposeTestRule.checkShowcaseContinuity(loader: ImageLoader) {
	val data = sampleShowcase()
	val tab = Fragment(R.layout.fragment_explore)
	val dispatcher = OnBackPressedDispatcher()
	val navigation = ShowcaseNavigation()
	var subscriptions = 0
	var clearance = 0
	var opened: String? = null
	val updates = flow<Showcase?> {
		subscriptions++
		emit(null)
		if (subscriptions == 4) awaitCancellation()
		if (subscriptions == 5) error("offline")
		emit(data)
		awaitCancellation()
	}
	fun position(): Float {
		val range = showcaseList().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
		return runOnIdle { range.value() }
	}
	ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
		lateinit var binding: FragmentExploreBinding
		lateinit var entry: ItemExploreRailBinding
		scenario.onActivity { host ->
			host.supportFragmentManager.beginTransaction().add(android.R.id.content, tab).commitNow()
			binding = FragmentExploreBinding.bind(tab.requireView())
			val panel = ShowcasePanel(binding, tab.viewLifecycleOwner, updates, { true }, loader, dispatcher, navigation) {
				opened = it.title
			}
			entry = ItemExploreRailBinding.inflate(host.layoutInflater, binding.pagerContainer, false)
			binding.pagerContainer.addView(entry.root)
			panel.bindEntry(entry)
			clearance = host.resources.getDimensionPixelSize(R.dimen.list_spacing_large) * 3
			panel.applyInsets(Insets.of(0, 0, 0, clearance))
			assertEquals(0, binding.showcasePanel.paddingBottom)
		}
		waitUntil(5_000) { entry.root.isLaidOut }
		scenario.onActivity {
			entry.dragThumb()
			assertTrue(binding.showcaseReturnHint.isShown)
		}
		waitUntil(5_000) { dispatcher.hasEnabledCallbacks() }
		// Picks, chips, taste, horror, psychological and then drama.
		showcaseList().performScrollToIndex(5)
		val before = position()
		assertTrue(before > 0f)
		onNodeWithText("Book DRAMA").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
		assertEquals("Book DRAMA", opened)

		// A full-screen detail Activity stops Explore without destroying its view.
		scenario.moveToState(Lifecycle.State.CREATED)
		scenario.moveToState(Lifecycle.State.RESUMED)
		assertEquals(before, position(), 0f)
		runOnIdle { assertEquals(1, subscriptions) }

		// Match MainNavigationDelegate's hide/show and lifecycle cap for an inactive tab.
		scenario.onActivity { host ->
			host.supportFragmentManager.beginTransaction().hide(tab).setMaxLifecycle(tab, Lifecycle.State.STARTED).commitNow()
			assertFalse(dispatcher.hasEnabledCallbacks())
			host.supportFragmentManager.beginTransaction().show(tab).setMaxLifecycle(tab, Lifecycle.State.RESUMED).commitNow()
			assertTrue(dispatcher.hasEnabledCallbacks())
			assertEquals(View.VISIBLE, binding.showcasePanel.visibility)
		}
		assertEquals(before, position(), 0f)
		onNodeWithText("Book DRAMA").assertIsDisplayed()
		runOnIdle { navigation.expand(ShowcaseGenre.DRAMA.name) }
		onNodeWithText("‹  ", substring = true).assertIsDisplayed()
		scenario.onActivity { dispatcher.onBackPressed() }
		assertEquals(before, position(), 0f)
		runOnIdle {
			assertTrue(navigation.opened)
			navigation.select(ShowcaseGenre.DRAMA)
			navigation.expand(ShowcaseGenre.DRAMA.name)
		}
		onNodeWithText("‹  ", substring = true).performSemanticsAction(SemanticsActions.OnClick)
		runOnIdle {
			assertEquals(null, navigation.expanded)
			assertEquals(ShowcaseGenre.DRAMA, navigation.genre)
			navigation.expand(ShowcaseGenre.DRAMA.name)
		}
		scenario.onActivity {
			dispatcher.onBackPressed()
			assertEquals(null, navigation.expanded)
			assertEquals(ShowcaseGenre.DRAMA, navigation.genre)
			dispatcher.onBackPressed()
			assertEquals(null, navigation.genre)
			assertTrue(navigation.opened)
		}
		assertEquals(before, position(), 0f)
		scenario.onActivity {
			assertEquals(1, subscriptions)
			val button = binding.showcaseReturn
			assertTrue(button.isShown && button.width == button.height && button.width < binding.root.width / 2)
			assertTrue(button.left > binding.root.width / 2 && button.bottom <= binding.root.height - clearance)
			assertEquals(it.getString(R.string.showcase_return), button.contentDescription)
			assertEquals(binding.root.height, binding.showcaseContent.height)
			button.dragAcross(1f, 1f)
			assertTrue(navigation.opened)
			assertEquals(View.INVISIBLE, binding.layoutContent.visibility)
			binding.dragReturn(cancel = true)
		}
		waitUntil(5_000) { binding.layoutContent.visibility == View.INVISIBLE }
		scenario.onActivity { binding.dragReturn(shortBy = 1) }
		waitUntil(5_000) { binding.layoutContent.visibility == View.INVISIBLE }
		assertEquals(before, position(), 0f)
		scenario.onActivity {
			assertTrue(dispatcher.hasEnabledCallbacks())
			binding.dragReturn()
			assertFalse(dispatcher.hasEnabledCallbacks())
			assertEquals(View.VISIBLE, binding.layoutContent.visibility)
			assertFalse(binding.showcaseReturn.isShown)
		}
		waitForIdle()
		scenario.onActivity { entry.dragThumb() }
		waitUntil(5_000) { dispatcher.hasEnabledCallbacks() }
		assertEquals(before, position(), 0f)
		runOnIdle {
			assertFalse(binding.showcaseReturnHint.isShown)
			navigation.select(ShowcaseGenre.DRAMA)
		}
		scenario.onActivity { binding.dragReturn() }
		waitForIdle()
		scenario.onActivity { entry.dragThumb() }
		waitUntil(5_000) { dispatcher.hasEnabledCallbacks() }
		runOnIdle {
			assertEquals(ShowcaseGenre.DRAMA, navigation.genre)
			assertTrue(binding.showcaseReturn.performClick())
		}
		waitUntil(5_000) { !dispatcher.hasEnabledCallbacks() }
		// The return control is independent of the data flow, even when a read stalls or fails.
		for (attempt in 4..5) {
			scenario.onActivity { entry.dragThumb() }
			waitUntil(5_000) { dispatcher.hasEnabledCallbacks() && subscriptions == attempt }
			if (attempt == 5) {
				onNodeWithText(InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.error_occurred))
					.assertIsDisplayed()
			}
			scenario.onActivity {
				assertTrue(binding.showcaseReturn.isShown)
				binding.dragReturn()
				assertFalse(navigation.opened)
			}
			waitForIdle()
		}
	}
}

internal fun checkShowcaseRailColors() {
	for (colors in listOf(scheme("#00796B", false), scheme("#FFAB40", true, true))) {
		val accent = colors.primary.toArgb()
		val paint = ShowcaseRailColors(accent)
		assertEquals(ColorUtils.blendARGB(accent, Color.WHITE, 0.32f), paint.light)
		assertEquals(ColorUtils.blendARGB(accent, Color.BLACK, 0.24f), paint.dark)
		assertTrue(ColorUtils.calculateContrast(paint.arrow, Color.WHITE) >= 4.5)
		val background = colors.surfaceContainerHigh.toArgb()
		for (returning in listOf(false, true)) {
			val track = ShowcaseTrack(background, paint, returning, 1f)
			val bitmap = Bitmap.createBitmap(240, 56, Bitmap.Config.ARGB_8888)
			track.setBounds(0, 0, bitmap.width, bitmap.height)
			val canvas = Canvas(bitmap)
			fun sample(x: Int) = bitmap.getPixel(if (returning) bitmap.width - 1 - x else x, 28)
			track.progress = 0.5f
			track.draw(canvas)
			val first = sample(34)
			assertEquals(setOf(paint.light, paint.dark), setOf(first, sample(48)))
			assertEquals(background, sample(180))
			track.moveStripes(0.5f)
			track.draw(canvas)
			assertNotEquals(first, sample(34))
			track.progress = 0f
			track.draw(canvas)
			assertEquals(background, sample(34))
		}
	}
}

internal fun ComposeTestRule.checkShowcaseAnchors(loader: ImageLoader) {
	val sample = sampleShowcase().copy(taste = emptyList())
	val genre = ShowcaseGenre.DRAMA
	val books = (1L..60L).map { sample.top.single().copy(id = it, title = "Drama $it") }
	val data = mutableStateOf(sample.copy(groups = sample.groups + (genre to books)))
	val nav = mutableStateOf(ShowcaseNavigation().apply {
		commit(true)
		select(genre)
		expand(genre.name)
	})
	val slot = "full:" + genre.name
	ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
		scenario.onActivity { host ->
			host.addContentView(ComposeView(host).apply {
				setContent { key(nav.value) { ShowcaseScreen(data.value, loader, nav.value) {} } }
			}, FrameLayout.LayoutParams(-1, -1))
		}
		showcaseList().performScrollToIndex(24)
		val ids = books.map { it.id.toString() }
		val before = runOnIdle { nav.value.position(slot, ids) }
		assertTrue(before.first > 0)
		runOnIdle {
			nav.value.commit(false)
			nav.value = ShowcaseNavigation(nav.value.save()).apply {
				assertFalse(opened)
				commit(true)
			}
		}
		runOnIdle {
			val restored = nav.value
			assertTrue(restored.opened)
			assertEquals(genre, restored.genre)
			assertEquals(genre.name, restored.expanded)
			assertEquals(before, restored.position(slot, ids))
			val remaining = books.filterIndexed { index, _ -> index != before.first }
			val updated = data.value.copy(groups = sample.groups + (genre to remaining))
			restored.reconcile(updated)
			assertEquals(genre, restored.genre)
			assertEquals(genre.name, restored.expanded)
			val keys = remaining.map { it.id.toString() }
			assertEquals(ids[before.first + 1], keys[restored.position(slot, keys).first])
			data.value = updated
		}
		runOnIdle {
			val state = nav.value
			assertEquals(before, state.position(slot, data.value.groups.getValue(genre).map { it.id.toString() }))
			state.back()
		}
		showcaseList().performScrollToIndex(2)
		onNode(
			hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
				hasAnyDescendant(hasText("Drama 1")),
		).performScrollToIndex(4)
		val preview = data.value.groups.getValue(genre).take(8).map { it.id.toString() }
		val horizontal = runOnIdle { nav.value.position("row:DRAMA", preview) }
		assertTrue(horizontal.first > 0)
		runOnIdle { nav.value.expand(genre.name) }
		runOnIdle {
			val state = nav.value
			assertEquals(before, state.position(slot, data.value.groups.getValue(genre).map { it.id.toString() }))
			state.back()
		}
		runOnIdle {
			val state = nav.value
			assertEquals(horizontal, state.position("row:DRAMA", preview))
			state.reconcile(sample.copy(groups = sample.groups - genre))
			assertEquals(null, state.genre)
			assertEquals(null, state.expanded)
			assertTrue(state.opened)
			state.expand(ShowcaseNavigation.TASTE)
			data.value = sample.copy(groups = emptyMap(), top = emptyList(), taste = emptyList())
			state.reconcile(data.value)
			assertTrue(state.opened)
			assertEquals(null, state.expanded)
		}
		onNodeWithText(InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.showcase_empty))
			.assertIsDisplayed()
		runOnIdle {
			val options = data.value.options
			data.value = data.value.copy(options = options.copy(
				visibility = options.visibility.copy(state = ExploreContentState(ExploreContentFilter.NSFW, true), disableNsfw = false),
				excludeAdult = false,
			))
		}
		onNodeWithText(InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.showcase_empty_nsfw))
			.assertIsDisplayed()
	}
}

internal fun ComposeTestRule.checkGenrePicks(loader: ImageLoader) {
	val sample = sampleShowcase()
	val genre = ShowcaseGenre.DRAMA
	val local = sample.groups.getValue(genre).single()
	val remote = local.copy(id = local.id + 1, title = "Remote drama")
	val nav = ShowcaseNavigation().apply { commit(true); expand(genre.name) }
	var calls = 0
	var elapsed = SystemClock.elapsedRealtime()
	val shelf = GenrePicks(listOf(LocalMangaSource), { elapsed }) { _, offset ->
		calls++
		when {
			calls == 1 -> error("offline")
			offset == 0 -> PickResult(listOf(remote))
			else -> PickResult(emptyList())
		}
	}
	val data = sample.copy(picks = mapOf(genre to shelf))
	ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
		lateinit var host: MangaUpdatesAuthActivity
		scenario.onActivity {
			host = it
			for (lang in listOf("id", "en")) {
				val config = Configuration(it.resources.configuration).apply { setLocale(Locale.forLanguageTag(lang)) }
				val localized = it.createConfigurationContext(config)
				for (row in ShowcaseGenre.entries) {
					val name = localized.getString(row.label)
					assertEquals(
						if (lang == "id") "Pilihan $name" else "$name Picks",
						localized.getString(R.string.showcase_picks, name),
					)
				}
			}
			host.addContentView(ComposeView(host).apply {
				setContent { ShowcaseScreen(data, loader, nav) {} }
			}, FrameLayout.LayoutParams(-1, -1))
		}
		val info = host.getString(R.string.showcase_sources_explanation)
		val end = host.getString(R.string.showcase_sources_end)
		val retry = host.getString(R.string.showcase_retry)
		onNodeWithText(local.title).assertIsDisplayed()
		onNodeWithText(host.getString(R.string.local_storage), useUnmergedTree = true).assertIsDisplayed()
		onNodeWithText(info).assertDoesNotExist()
		onNodeWithContentDescription(host.getString(R.string.showcase_sources_info))
			.performSemanticsAction(SemanticsActions.OnClick)
		onNodeWithText(info).assertIsDisplayed()
		onNodeWithText(host.getString(R.string.close)).performSemanticsAction(SemanticsActions.OnClick)
		onNodeWithText(info).assertDoesNotExist()
		runOnIdle { assertEquals(0, calls) }
		showcaseList().performTouchInput { swipeUp() }
		onNodeWithText(host.getString(R.string.showcase_source_one)).assertIsDisplayed()
		onNodeWithText(end).assertDoesNotExist()
		onNodeWithText(local.title).assertIsDisplayed()
		onNodeWithText(retry).performSemanticsAction(SemanticsActions.OnClick)
		onNodeWithText(remote.title).assertIsDisplayed()
		onNodeWithText(host.getString(R.string.showcase_refresh_in, 30)).assertIsDisplayed()
		onNodeWithText(retry).assertDoesNotExist()
		showcaseList().performTouchInput { swipeDown() }
		runOnIdle { assertEquals(2, calls) }
		showcaseList().performTouchInput { swipeUp() }
		onNodeWithText(end).assertIsDisplayed()
		runOnIdle {
			assertEquals(3, calls)
			elapsed += 30 * 60_000L
		}
		showcaseList().performTouchInput { swipeDown() }
		runOnIdle { assertEquals(4, calls) }
		onNodeWithText(end).assertDoesNotExist()
		onNodeWithText(remote.title).assertIsDisplayed()
	}
}
