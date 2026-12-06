package org.koitharu.kotatsu.search.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GlobalSearchScopeTest {

	@Test
	fun `global input is neutral and content selection belongs to the results tabs`() {
		val menu = resource("menu/opt_search_suggestion.xml")
		val activity = source("main/ui/MainActivity.kt")
		val results = source("search/ui/multi/SearchActivity.kt")
		assertTrue(!menu.contains("""android:id="@+id/action_search_scope""""))
		assertTrue(activity.contains("searchView.hint=getString(R.string.search)"))
		assertTrue(!activity.contains("toggleSearchScope()"))
		assertTrue(!activity.contains("ClickableSpan"))
		assertTrue(activity.contains("globalSearchInitialNovelScope"))
		assertTrue(results.contains("addTab(newTab().setText(R.string.content_type_manga))"))
		assertTrue(results.contains("addTab(newTab().setText(R.string.content_type_novel))"))
		assertTrue(results.contains("viewModel.selectScope(novel)"))
	}

	@Test
	fun `global search uses a transparent selection handle window`() {
		val layouts = listOf(
			"layout/activity_main.xml",
			"layout-w600dp-land/activity_main.xml",
			"layout-w840dp/activity_main.xml",
		)

		assertTrue(layouts.all { resource(it).contains("@style/ThemeOverlay.Kotatsu.SearchText") })
		assertTrue(resource("values/styles.xml").contains("""android:popupBackground">@android:color/transparent"""))
		assertTrue(resource("values/styles.xml").contains("""android:popupElevation">0dp"""))
	}

	@Test
	fun `manual result choice is persisted independently of scoped favourites`() {
		val settings = source("core/prefs/AppSettings.kt")
		val suggestions = source("search/ui/suggestion/SearchSuggestionViewModel.kt")
		val results = source("search/ui/multi/SearchViewModel.kt")
		assertTrue(settings.contains("varisGlobalSearchNovelScope:Boolean"))
		assertTrue(settings.contains("KEY_GLOBAL_SEARCH_NOVEL_SCOPE"))
		assertTrue(results.contains("settings.isGlobalSearchNovelScope=novel"))
		assertTrue(results.contains("savedStateHandle[ACTIVE_SCOPE_KEY]=novel"))
		assertTrue(suggestions.contains("contentTypeStore.selectedType(FavouriteSpace.NORMAL)"))
		assertTrue(suggestions.contains("if(request.favouritesOnly)"))
		assertTrue(suggestions.contains(".filter{it.isNovelContent==request.isNovelScope}"))
		assertTrue(suggestions.contains("showContentType=false"))
		assertTrue(suggestions.contains("repository.getGlobalMangaSuggestion(query,"))
		assertTrue(!suggestions.contains("settings.isGlobalSearchNovelScope"))
		assertTrue(!suggestions.contains("filter{it.isNovelContentSource==request.isNovelScope}"))
		assertTrue(!suggestions.contains("settings.isGlobalSearchNovelScope="))
	}

	@Test
	fun `global results use unified Novel classification including Local`() {
		val search = source("search/ui/multi/SearchViewModel.kt")

		assertTrue(search.contains(".filter{it.isNovelContentSource==isNovelScope}"))
		assertTrue(search.contains(".filter{it.isNovelContent==isNovelScope}"))
		// Check the Local function itself rather than its declaration style or formatting.
		val local = search.substringAfter("privatesuspendfunsearchLocal(", "")
			.substringBefore("privatefunsourceRank(")
		assertTrue(local.isNotEmpty())
		assertTrue(local.contains("searchHelperFactory.create(LocalMangaSource)"))
		assertTrue(local.contains("runCatchingCancellable"))
		assertTrue(local.contains("valscoped=result?.manga?.asSequence()?.filter{it.isNovelContent==isNovelScope}"))
	}

	@Test
	fun `has results only defaults on and persists later user changes`() {
		val preferences = source("search/domain/SearchSourcePreferences.kt")
		val search = source("search/ui/multi/SearchViewModel.kt")

		assertTrue(preferences.contains("varglobalHasResultsOnly:Boolean"))
		assertTrue(preferences.contains("preferences.getBoolean(KEY_GLOBAL_HAS_RESULTS,true)"))
		assertTrue(preferences.contains("putBoolean(KEY_GLOBAL_HAS_RESULTS,value)"))
		assertTrue(search.contains("MutableStateFlow(searchPreferences.globalHasResultsOnly)"))
		assertTrue(search.contains("searchPreferences.globalHasResultsOnly=value"))
		assertTrue(search.contains("!hasResultsOnly||group.list.isNotEmpty()||group.isLoading||group.error!=null"))
	}

	private fun resource(relativePath: String): String {
		return sequenceOf(
			File("src/main/res", relativePath),
			File("app/src/main/res", relativePath),
		).firstOrNull(File::isFile)?.readText()
			?: error("Cannot find production resource: $relativePath")
	}

	private fun source(relativePath: String): String {
		return sequenceOf(
			File("src/main/kotlin/org/koitharu/kotatsu", relativePath),
			File("app/src/main/kotlin/org/koitharu/kotatsu", relativePath),
		).firstOrNull(File::isFile)?.readText()
			?.replace(Regex("""//[^\r\n]*"""), "")
			?.replace(Regex("""\s+"""), "")
			?: error("Cannot find production source: $relativePath")
	}
}
