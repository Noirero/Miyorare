package org.koitharu.kotatsu.search.ui.suggestion.adapter

import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.core.model.getSummary
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isNovelContentSource
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.databinding.ItemSearchSuggestionSourceBinding
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionListener
import org.koitharu.kotatsu.search.ui.suggestion.model.SearchSuggestionItem

fun searchSuggestionSourceAD(
	listener: SearchSuggestionListener,
) = adapterDelegateViewBinding<SearchSuggestionItem.Source, SearchSuggestionItem, ItemSearchSuggestionSourceBinding>(
	{ inflater, parent -> ItemSearchSuggestionSourceBinding.inflate(inflater, parent, false) },
) {

	binding.imageViewSettings.setOnClickListener {
		listener.onSourceSettingsClick(item)
	}
	binding.root.setOnClickListener {
		listener.onSourceClick(item)
	}

	bind {
		val label = context.getString(if (item.source.isNovelContentSource) R.string.content_type_novel else R.string.content_type_manga)
		binding.textViewTitle.text = "$label · ${item.source.getTitle(context)}"
		binding.textViewSubtitle.text = item.source.getSummary(context)
		binding.imageViewCover.disposeImage()
		binding.imageViewCover.setImageAsync(item.source)
	}
}
