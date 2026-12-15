package org.koitharu.kotatsu.settings.appearance

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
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
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.settings.SettingsActivity
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidTest
class MangaDetailsPreviewNavigationTest {
	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	@Inject @BaseHttpClient lateinit var client: Provider<OkHttpClient>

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
