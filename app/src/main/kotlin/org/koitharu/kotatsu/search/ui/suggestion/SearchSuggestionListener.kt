package org.koitharu.kotatsu.search.ui.suggestion

import android.text.TextWatcher
import android.widget.TextView
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.search.ui.suggestion.model.SearchSuggestionItem

interface SearchSuggestionListener : TextWatcher, TextView.OnEditorActionListener {

	fun onMangaClick(manga: Manga)

	fun onQueryClick(item: SearchSuggestionItem, submit: Boolean)

	fun onSourceClick(item: SearchSuggestionItem)

	fun onSourceSettingsClick(item: SearchSuggestionItem.Source)

	fun onTagClick(item: SearchSuggestionItem.Tags, tag: MangaTag)
}
