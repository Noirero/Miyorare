package org.koitharu.kotatsu.explore.ui

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.databinding.LayoutExploreHeaderBinding
import org.koitharu.kotatsu.explore.data.ExploreContentFilter
import org.koitharu.kotatsu.explore.data.ExploreContentState
import org.koitharu.kotatsu.explore.domain.ContinueCard
import org.koitharu.kotatsu.explore.domain.ContinueShelf
import org.koitharu.kotatsu.explore.domain.ExploreVisibility
import org.koitharu.kotatsu.explore.ui.adapter.exploreRecommendationItemAD
import org.koitharu.kotatsu.explore.ui.model.RecommendationsItem
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity

internal fun ComposeTestRule.checkContinueHeader() {
	val context = InstrumentationRegistry.getInstrumentation().targetContext
	val prefs = PreferenceManager.getDefaultSharedPreferences(context)
	val saved = prefs.all
	val keys = listOf("explore_continue_visible", "explore_suggestions_visible", AppSettings.KEY_SUGGESTIONS)
	val book = SampleData.manga.copy(source = LocalMangaSource, coverUrl = null, largeCoverUrl = null)
	val shelf = ContinueShelf(
		ExploreVisibility(0L, ExploreContentState(ExploreContentFilter.ALL, true), emptyMap(), false),
		listOf(ContinueCard(book, 2, "First", null)),
	)
	var subscriptions = 0
	var opened = false
	val shelves = flow {
		subscriptions++
		emit(shelf)
		awaitCancellation()
	}
	try {
		prefs.edit().apply { keys.forEach { putBoolean(it, true) } }.commit()
		ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
			lateinit var header: LayoutExploreHeaderBinding
			fun suggestion() = header.recyclerViewHeader.findViewById<RecyclerView>(R.id.recyclerView)?.getChildAt(0)
			scenario.onActivity { host ->
				header = LayoutExploreHeaderBinding.inflate(host.layoutInflater)
				host.addContentView(header.root, ViewGroup.LayoutParams(-1, -2))
				val settings = AppSettings(context)
				header.recyclerViewHeader.layoutManager = LinearLayoutManager(host)
				val adapter = BaseListAdapter<ListModel>().addDelegate(
					ListItemType.EXPLORE_SUGGESTION, exploreRecommendationItemAD { manga, _ -> opened = manga.id == book.id },
				)
				header.recyclerViewHeader.adapter = adapter
				adapter.items = listOf(RecommendationsItem(
					listOf(MangaCompactListModel(book, null, "", 0)),
					hideLibrary = settings.isSuggestionsHideLibrary, nsfwDisabled = settings.isNsfwContentDisabled,
				))
				header.bindContinue(host, shelves, { true }, settings) { error("Wrong carousel") }
			}
			waitUntil(5_000) {
				var ready = false
				scenario.onActivity { ready = suggestion() != null && header.continueSection.isShown }
				ready
			}
			scenario.onActivity {
				header.continueHeader.buttonVisibility.performClick()
				assertEquals(View.GONE, header.continueCards.visibility)
				assertTrue(header.continueHeader.root.isShown)
				assertEquals(context.getString(R.string.explore_continue_more), header.continueHeader.buttonMore.text.toString())
				requireNotNull(suggestion()).performClick()
				assertTrue(opened)
			}
			// A full-screen Details stop must not clear either row or restart the query.
			scenario.moveToState(Lifecycle.State.CREATED)
			scenario.onActivity { assertEquals(View.VISIBLE, header.continueSection.visibility) }
			scenario.moveToState(Lifecycle.State.RESUMED)
			scenario.onActivity {
				assertEquals(1, subscriptions)
				assertTrue(header.continueHeader.root.isShown)
				assertEquals(View.GONE, header.continueCards.visibility)
				assertTrue(requireNotNull(suggestion()).findViewById<View>(R.id.imageView_cover).isShown)
				header.continueHeader.buttonVisibility.performClick()
				assertEquals(1, header.continueCards.adapter?.itemCount)
			}
		}
	} finally {
		prefs.edit().apply {
			for (key in keys) if (key in saved) putBoolean(key, saved[key] as Boolean) else remove(key)
		}.commit()
	}
}
