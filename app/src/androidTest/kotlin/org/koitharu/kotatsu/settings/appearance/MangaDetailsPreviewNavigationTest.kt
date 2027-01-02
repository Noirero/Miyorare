package org.koitharu.kotatsu.settings.appearance

import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.preference.PreferenceManager
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.settings.AppearanceSettingsFragment
import org.koitharu.kotatsu.settings.SettingsActivity
import org.koitharu.kotatsu.settings.search.SettingsSearchHelper
import org.koitharu.kotatsu.settings.search.SettingsSearchViewModel
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidTest
class MangaDetailsPreviewNavigationTest {
	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	@Inject @BaseHttpClient lateinit var client: Provider<OkHttpClient>

	@Test fun surfaceOpensItsEditorAndThemeExpandsInTheDirectoryAcrossRecreationAndSearch() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val context = instrumentation.targetContext
		if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
		instrumentation.runOnMainSync { hilt.inject() }
		runBlocking { withContext(Dispatchers.IO) { client.get() } }
		val search = SettingsSearchHelper(context)
		val index = search.inflatePreferences(normalModern = true)
		val theme = index.single { it.titleRes == R.string.appearance_topic_theme }
		assertTrue(theme.fragmentClass == AppearanceSettingsFragment::class.java)
		assertTrue(index.single { it.titleRes == R.string.surface_style_title }.fragmentClass == SurfaceStylesFragment::class.java)
		assertTrue(search.inflatePreferences(privateHost = true).none { it.titleRes == R.string.surface_style_title })
		ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
			fun row(id: Int) = compose.onNodeWithText(context.getString(id))
			fun awaitDirectory() = compose.waitUntil(10_000) {
				compose.onAllNodesWithTag("appearance-search").fetchSemanticsNodes().size == 1
			}
			fun checkPanel(open: Boolean) {
				awaitDirectory()
				val state = if (open) R.string.explore_expanded else R.string.explore_collapsed
				val header = row(theme.titleRes).assertHeightIsAtLeast(48.dp)
				assertEquals(context.getString(state), header.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
				if (open) row(R.string.miyorare_design_style).assertExists()
				else row(R.string.miyorare_design_style).assertDoesNotExist()
				row(R.string.manga_list).assertExists()
			}
			scenario.onActivity { it.openFragment(AppearanceSettingsFragment::class.java, null, false) }
			checkPanel(false)
			val surface = row(R.string.surface_style_title).assertHeightIsAtLeast(48.dp)
			assertTrue(surface.fetchSemanticsNode().boundsInRoot.bottom <= row(theme.titleRes).fetchSemanticsNode().boundsInRoot.top)
			surface.performSemanticsAction(SemanticsActions.OnClick)
			compose.waitUntil(10_000) {
				compose.onAllNodesWithTag("appearance-search").fetchSemanticsNodes().isEmpty()
			}
			scenario.onActivity {
				assertTrue(it.supportFragmentManager.findFragmentById(R.id.container) is SurfaceStylesFragment)
				it.onBackPressedDispatcher.onBackPressed()
			}
			awaitDirectory()
			row(theme.titleRes).performSemanticsAction(SemanticsActions.OnClick)
			checkPanel(true)
			scenario.recreate()
			checkPanel(true)
			row(theme.titleRes).performSemanticsAction(SemanticsActions.OnClick)
			checkPanel(false)
			compose.onNodeWithTag("appearance-search").performTextReplacement("gaya permukaan")
			row(R.string.surface_style_title).assertIsDisplayed()
			row(R.string.appearance_topic_empty).assertDoesNotExist()
			compose.onNodeWithTag("appearance-search").performTextReplacement("display mode")
			row(R.string.miyorare_display_mode).performSemanticsAction(SemanticsActions.OnClick)
			checkPanel(true)
			row(R.string.miyorare_display_mode).assertExists()
			row(theme.titleRes).performSemanticsAction(SemanticsActions.OnClick)
			checkPanel(false)
			scenario.onActivity {
				val args = Bundle().apply { putString("appearance_topic", "THEME") }
				it.openFragment(theme.fragmentClass, args, true)
				it.supportFragmentManager.executePendingTransactions()
			}
			checkPanel(true)
			row(theme.titleRes).performSemanticsAction(SemanticsActions.OnClick)
			checkPanel(false)
			lateinit var model: SettingsSearchViewModel
			scenario.onActivity {
				model = ViewModelProvider(it)[SettingsSearchViewModel::class.java]
				model.startSearch()
				model.onQueryChanged(theme.title.toString())
			}
			compose.waitUntil(10_000) { model.content.value.firstOrNull() == theme }
			scenario.onActivity { model.navigateToPreference(theme) }
			compose.waitUntil(10_000) {
				compose.onAllNodesWithText(context.getString(R.string.miyorare_design_style)).fetchSemanticsNodes().size == 1
			}
			checkPanel(true)
		}
	}

	@Test fun appearanceDirectoryShowsLiveSummariesAndOpensBilingualResults() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val context = instrumentation.targetContext
		if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
		instrumentation.runOnMainSync { hilt.inject() }
		runBlocking { withContext(Dispatchers.IO) { client.get() } }
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val original = prefs.all
		val mode = AppSettings.KEY_LIST_MODE
		val grid = AppSettings.KEY_GRID_SIZE
		val labels = AppSettings.KEY_NAV_LABELS
		try {
			assertTrue(prefs.edit().putString(mode, ListMode.GRID.name).putInt(grid, 125).putBoolean(labels, true).commit())
			ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
				scenario.onActivity { it.openFragment(AppearanceSettingsFragment::class.java, null, false) }
				fun awaitDirectory() = compose.waitUntil(10_000) {
					compose.onAllNodesWithTag("appearance-search").fetchSemanticsNodes().size == 1
				}
				fun query(text: String) = compose.onNodeWithTag("appearance-search").performTextReplacement(text)
				fun row(id: Int) = compose.onNodeWithText(context.getString(id))
				awaitDirectory()
				for (topic in AppearanceTopic.entries) row(topic.title).assertExists()
				compose.onNodeWithText(context.getString(R.string.grid) + " 125%").assertExists()
				row(R.string.appearance_topic_labels_on).assertExists()
				assertTrue(prefs.edit().putInt(grid, 95).putBoolean(labels, false).commit())
				compose.waitUntil(5_000) {
					compose.onAllNodesWithText(context.getString(R.string.grid) + " 95%").fetchSemanticsNodes().size == 1
				}
				row(R.string.appearance_topic_labels_off).assertExists()
				query("zz-unmatched-zz")
				row(R.string.appearance_topic_empty).assertIsDisplayed()
				query("gaya detail manga")
				row(R.string.manga_details_styles).assertIsDisplayed()
				compose.onNode(
					hasText(context.getString(R.string.manga_details_styles)) and
						hasText(context.getString(R.string.appearance_topic_details)),
				).assertExists()
				query("")
				for (topic in AppearanceTopic.entries) row(topic.title).assertExists()
				query("check for duplicates")
				row(R.string.manga_list).assertExists()
				row(R.string.duplicates_check).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
				compose.waitUntil(10_000) {
					compose.onAllNodesWithTag("appearance-search").fetchSemanticsNodes().isEmpty() &&
						row(R.string.duplicates_check).isDisplayed()
				}
				row(R.string.list_mode).assertExists()
				row(R.string.favourites_title_animation).assertExists()
				row(R.string.navigation_bar_background).assertDoesNotExist()
				scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
				awaitDirectory()
				row(R.string.duplicates_check).assertIsDisplayed()
			}
		} finally {
			val restore = prefs.edit().putString(mode, original[mode] as? String)
			if (grid in original) restore.putInt(grid, original[grid] as Int) else restore.remove(grid)
			if (labels in original) restore.putBoolean(labels, original[labels] as Boolean) else restore.remove(labels)
			assertTrue(restore.commit())
		}
	}

	@Test fun toolbarUpReturnsFromPreviewToGallery() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val context = instrumentation.targetContext
		if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
		instrumentation.runOnMainSync { hilt.inject() }
		runBlocking { withContext(Dispatchers.IO) { client.get() } }
		val gallery = context.getString(R.string.manga_details_styles_instruction)
		val preview = context.getString(R.string.manga_details_style_dark)
		val classic = context.getString(MangaDetailsVisualStyle.CLASSIC.title).substringBefore(" — ")
		ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
			scenario.onActivity { it.openFragment(MangaDetailsStylesFragment::class.java, null, false) }
			compose.waitUntil(10_000) { compose.onAllNodesWithText(gallery).fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithText(classic).performClick()
			compose.waitUntil(10_000) { compose.onAllNodesWithText(preview).fetchSemanticsNodes().isNotEmpty() }
			scenario.onActivity { assertTrue(it.onSupportNavigateUp()) }
			compose.waitUntil(10_000) { compose.onAllNodesWithText(gallery).fetchSemanticsNodes().isNotEmpty() }
		}
	}
}
