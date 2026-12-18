package org.koitharu.kotatsu.explore.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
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
				3 to "👻 " + host.getString(R.string.showcase_trending, host.getString(R.string.showcase_horror)),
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
private fun ItemExploreRailBinding.dragThumb(returning: Boolean, shortBy: Int = 0) {
	val start = railThumb.left + railThumb.width / 2f
	val end = root.width - start + if (returning) shortBy else -shortBy
	val now = SystemClock.uptimeMillis()
	fun send(action: Int, x: Float) {
		val event = MotionEvent.obtain(now, now, action, x, root.height / 2f, 0)
		try {
			assertTrue(root.dispatchTouchEvent(event))
		} finally {
			event.recycle()
		}
	}
	send(MotionEvent.ACTION_DOWN, start)
	send(MotionEvent.ACTION_MOVE, end)
	send(MotionEvent.ACTION_UP, end)
}

internal fun ComposeTestRule.checkShowcaseContinuity(loader: ImageLoader) {
	val data = sampleShowcase()
	val tab = Fragment(R.layout.fragment_explore)
	val dispatcher = OnBackPressedDispatcher()
	var subscriptions = 0
	var opened: String? = null
	val updates = flow<Showcase?> {
		subscriptions++
		emit(null)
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
			val panel = ShowcasePanel(binding, tab.viewLifecycleOwner, updates, { true }, loader, dispatcher) {
				opened = it.title
			}
			entry = ItemExploreRailBinding.inflate(host.layoutInflater, binding.pagerContainer, false)
			binding.pagerContainer.addView(entry.root)
			panel.bindEntry(entry)
		}
		waitUntil(5_000) { entry.root.isLaidOut }
		scenario.onActivity { entry.dragThumb(returning = false) }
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
		scenario.onActivity {
			assertEquals(1, subscriptions)
			binding.showcaseReturn.dragThumb(returning = true, shortBy = 1)
		}
		waitUntil(5_000) { binding.layoutContent.visibility == View.INVISIBLE }
		assertEquals(before, position(), 0f)
		scenario.onActivity {
			assertTrue(dispatcher.hasEnabledCallbacks())
			binding.showcaseReturn.dragThumb(returning = true)
			assertFalse(dispatcher.hasEnabledCallbacks())
			assertEquals(View.VISIBLE, binding.layoutContent.visibility)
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
