package org.koitharu.kotatsu.search.ui.suggestion

import android.content.Context
import android.text.Editable
import android.view.inputmethod.InputMethodManager
import android.view.KeyEvent
import android.widget.TextView
import androidx.core.net.toUri
import com.google.android.material.search.SearchView
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.parser.MangaLinkResolver
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.sanitizeSearchQuery
import org.koitharu.kotatsu.search.ui.suggestion.model.SearchSuggestionItem

class SearchSuggestionListenerImpl(
	private val router: AppRouter,
	private val searchView: SearchView,
	private val viewModel: SearchSuggestionViewModel,
	private val initialNovelScope: () -> Boolean?,
	private val dispatchSuggestion: (SearchSuggestionItem, () -> Unit) -> Unit,
	private val dispatchManga: (Manga, () -> Unit) -> Unit,
) : SearchSuggestionListener {

	override fun onMangaClick(manga: Manga) {
		dispatchManga(manga) { router.openDetails(manga) }
	}

	override fun onQueryClick(item: SearchSuggestionItem, submit: Boolean) {
		dispatchSuggestion(item) {
			when (item) {
				is SearchSuggestionItem.RecentQuery -> submitQuery(item.query, SearchKind.SIMPLE, submit, remember = true)
				is SearchSuggestionItem.Hint -> submitQuery(item.query, SearchKind.SIMPLE, submit, remember = false)
				is SearchSuggestionItem.Author -> submitQuery(item.name, SearchKind.AUTHOR, submit, remember = false)
				else -> Unit
			}
		}
	}

	// Explicit typed/recent queries retain their existing history behavior. Derived
	// suggestions have no durable visibility provenance, so do not persist them.
	private fun submitQuery(query: String, kind: SearchKind, submit: Boolean, remember: Boolean) {
		val cleanQuery = sanitizeSearchQuery(query)
		if (submit && cleanQuery.isNotEmpty()) {
			if (viewModel.isFavouritesSearchScope) {
				// In Favourites the live result list is the search result. Never leave the library and
				// fan the same query out to every installed extension.
				searchView.setText(cleanQuery)
				viewModel.onQueryChanged(cleanQuery)
				return
			}
			hideKeyboard()
			if (kind == SearchKind.SIMPLE && MangaLinkResolver.isValidLink(cleanQuery)) {
				router.openDetails(cleanQuery.toUri())
			} else {
				router.openSearch(cleanQuery, kind, novelScope = initialNovelScope())
				if (remember && kind != SearchKind.TAG) {
					viewModel.saveQuery(cleanQuery)
				}
			}
			// Keep the search input available on return, without leaving the IME open.
		} else {
			searchView.setText(cleanQuery)
		}
	}

	override fun onTagClick(item: SearchSuggestionItem.Tags, tag: MangaTag) {
		if (item.tags.none { it.data === tag }) return
		dispatchSuggestion(item) {
			hideKeyboard()
			router.openSearch(tag.title, SearchKind.TAG, novelScope = initialNovelScope())
		}
	}

	private fun hideKeyboard() {
		val input = searchView.editText
		(input.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
			?.hideSoftInputFromWindow(input.windowToken, 0)
		input.clearFocus()
	}

	override fun onSourceClick(item: SearchSuggestionItem) {
		dispatchSuggestion(item) {
			when (item) {
				is SearchSuggestionItem.Source -> router.openList(item.source, null, null)
				is SearchSuggestionItem.SourceTip -> router.openList(item.source, null, null)
				else -> Unit
			}
		}
	}

	override fun onSourceSettingsClick(item: SearchSuggestionItem.Source) {
		dispatchSuggestion(item) { router.openSourceSettings(item.source) }
	}

	override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

	override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

	override fun afterTextChanged(s: Editable?) {
		viewModel.onQueryChanged(s?.toString().orEmpty())
	}

	override fun onEditorAction(
		v: TextView?,
		actionId: Int,
		event: KeyEvent?
	): Boolean {
		val query = sanitizeSearchQuery(v?.text?.toString().orEmpty())
		if (query.isEmpty()) {
			return false
		}
		submitQuery(query, SearchKind.SIMPLE, true, remember = true)
		return true
	}
}
