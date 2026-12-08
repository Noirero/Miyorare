package org.koitharu.kotatsu.search.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GlobalSearchScopeTest {

	@Test
	fun `global search has neutral input and two full width result segments`() {
		val activity = source("main/ui/MainActivity.kt")
		val ownership = source("main/ui/SharedSearchBarOwnership.kt")
		val layouts = listOf(
			"layout/activity_main.xml",
			"layout-w600dp-land/activity_main.xml",
			"layout-w840dp/activity_main.xml",
		)
		assertTrue(layouts.all { !resource(it).contains("@string/search_manga") && !resource(it).contains("@string/search_hint") })
		assertTrue(activity.contains("searchView.hint=getString(R.string.search)"))
		assertTrue(!activity.contains("toggleSearchScope()"))
		assertTrue(ownership.contains("searchBar.hint=getString(R.string.search)"))
		assertTrue(!resource("menu/opt_search_suggestion.xml").contains("action_search_scope"))

		val result = resource("layout/activity_search.xml")
		assertTrue(result.contains("MaterialButtonToggleGroup"))
		assertTrue(result.contains("""android:id="@+id/search_content_type""""))
		assertTrue(result.contains("""app:singleSelection="true""""))
		assertTrue(result.contains("""app:selectionRequired="true""""))
		assertTrue(result.contains("@string/content_type_manga"))
		assertTrue(result.contains("@string/content_type_novel"))
		assertTrue(Regex("""android:layout_weight="1"""").findAll(result).count() == 2)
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
	fun `scope choice is persisted and refreshes suggestions`() {
		val settings = source("core/prefs/AppSettings.kt")
		val suggestions = source("search/ui/suggestion/SearchSuggestionViewModel.kt")

		assertTrue(settings.contains("varisGlobalSearchNovelScope:Boolean"))
		assertTrue(settings.contains("KEY_GLOBAL_SEARCH_NOVEL_SCOPE"))
		assertTrue(suggestions.contains("observeAsFlow(AppSettings.KEY_GLOBAL_SEARCH_NOVEL_SCOPE)"))
		val activity = source("search/ui/multi/SearchActivity.kt")
		val search = source("search/ui/multi/SearchViewModel.kt")
		assertTrue(activity.contains("viewModel.setNovelScope(novel)"))
		assertTrue(search.contains("settings.isGlobalSearchNovelScope=novel"))
		assertTrue(search.contains("savedStateHandle[AppRouter.KEY_CATALOG_NOVEL_SCOPE]=novel"))
		assertTrue(search.contains("doSearch(reuseRemote=true)"))
		val tabs = activity.substringAfter("privatefunbindContentType()").substringBefore("internalfunreplaceSearch(")
		assertTrue(!tabs.contains("router.openSearch("))
		assertTrue(!tabs.contains("replaceSearch("))
		assertTrue(!tabs.contains("isEnabled=false"))
		assertTrue(!suggestions.contains("funtoggleSearchScope()"))
		assertTrue(suggestions.contains("contextScope?:lastScope"))
	}

	@Test
	fun `contextual entry and search continuation preserve scope without overwriting preference`() {
		val activity = source("search/ui/multi/SearchActivity.kt")
		val search = source("search/ui/multi/SearchViewModel.kt")
		val menu = source("search/ui/multi/SearchMenuProvider.kt")
		val main = source("main/ui/MainActivity.kt")
		val listener = source("search/ui/suggestion/SearchSuggestionListenerImpl.kt")
		val router = source("core/nav/AppRouter.kt")
		val details = source("details/ui/DetailsContextActions.kt")
		val detailsMenu = source("details/ui/DetailsMenuProvider.kt")

		assertTrue(search.contains("savedStateHandle[AppRouter.KEY_CATALOG_NOVEL_SCOPE]=it"))
		assertTrue(activity.contains("replaceSearch(query,viewModel.kind,viewModel.isNovelScope)"))
		assertTrue(menu.contains("replaceSearch(viewModel.query,newKind,viewModel.isNovelScope)"))
		assertTrue(main.contains("(navigationDelegate.primaryFragmentas?ExploreFragment)?.globalSearchNovelScope"))
		assertTrue(listener.contains("router.openSearch(cleanQuery,kind,novelScope=initialNovelScope())"))
		assertTrue(router.contains("novelScope=tag.source.isNovelSource"))
		assertTrue(router.contains("novelScope=source.isNovelSource"))
		assertTrue(details.contains("novelScope=isNovel"))
		assertTrue(detailsMenu.contains("novelScope=manga.isNovelContent"))
		assertTrue(listOf(router, details, detailsMenu).none { it.contains("settings.isGlobalSearchNovelScope=") })
	}

	@Test
	fun `global results use unified Novel classification including Local`() {
		val search = source("search/ui/multi/SearchViewModel.kt")

		assertTrue(search.contains(".filter{it.isNovelContentSource==novelScope}"))
		assertTrue(search.contains(".filter{it.isNovelContent==novelScope}"))
		assertTrue(search.contains("searchLocal(epoch:Long,novelScope:Boolean):SearchResultsListModel?"))
		assertTrue(search.contains("valscoped=result?.manga?.asSequence()?.filter{it.isNovelContent==novelScope}"))
	}

	@Test
	fun `global search has no language filter and starts with a visible result list`() {
		val activity = source("search/ui/multi/SearchActivity.kt")
		val search = source("search/ui/multi/SearchViewModel.kt")
		val layout = resource("layout/activity_search.xml")
		assertTrue(!layout.contains("chip_language"))
		assertTrue(!activity.contains("showLanguageDialog"))
		assertTrue(!search.contains("preferredLanguages"))
		assertTrue(!search.contains("matchesPreferredLanguage"))
		assertTrue(activity.contains("listOf(SearchSourceMode.ALL_SOURCES,SearchSourceMode.PINNED_ONLY)"))
		val recycler = layout.substringAfter("<org.koitharu.kotatsu.core.ui.list.fastscroll.FastScrollRecyclerView").substringBefore("/>")
		assertTrue(recycler.contains("@id/recyclerView"))
		assertTrue(!recycler.contains("android:visibility"))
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
