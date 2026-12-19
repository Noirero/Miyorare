package org.koitharu.kotatsu.settings.appearance

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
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
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.settings.AppearanceSettingsFragment
import org.koitharu.kotatsu.settings.SettingsActivity
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidTest
class MangaDetailsPreviewNavigationTest {
	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	@Inject @BaseHttpClient lateinit var client: Provider<OkHttpClient>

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
