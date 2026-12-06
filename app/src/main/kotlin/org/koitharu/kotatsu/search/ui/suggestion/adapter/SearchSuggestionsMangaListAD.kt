package org.koitharu.kotatsu.search.ui.suggestion.adapter

import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView
import com.hannesdorfmann.adapterdelegates4.ListDelegationAdapter
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegate
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.ui.list.decor.SpacingItemDecoration
import org.koitharu.kotatsu.core.util.RecyclerViewScrollCallback
import org.koitharu.kotatsu.core.util.ext.setTooltipCompat
import org.koitharu.kotatsu.databinding.ItemSearchSuggestionMangaGridBinding
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionListener
import org.koitharu.kotatsu.search.ui.suggestion.model.SearchSuggestionItem

fun searchSuggestionMangaListAD(
	listener: SearchSuggestionListener,
) = adapterDelegate<SearchSuggestionItem.MangaList, SearchSuggestionItem>(R.layout.item_search_suggestion_manga_list) {
	val adapter = ListDelegationAdapter(searchSuggestionMangaGridAD(listener))
	val recyclerView = itemView as RecyclerView
	recyclerView.adapter = adapter
	recyclerView.itemAnimator = null
	val spacing = context.resources.getDimensionPixelOffset(R.dimen.search_suggestions_manga_spacing)
	recyclerView.updatePadding(
		left = recyclerView.paddingLeft - spacing,
		right = recyclerView.paddingRight - spacing,
	)
	recyclerView.addItemDecoration(SpacingItemDecoration(spacing, withBottomPadding = true))
	val scrollResetCallback = RecyclerViewScrollCallback(recyclerView, 0, 0)

	bind {
		adapter.items = item.items.map { SuggestionMangaRow(it, item.showContentType) }
		@Suppress("NotifyDataSetChanged")
		adapter.notifyDataSetChanged()
		scrollResetCallback.run()
	}
}

private data class SuggestionMangaRow(val manga: Manga, val showContentType: Boolean)

private fun searchSuggestionMangaGridAD(
	listener: SearchSuggestionListener,
) = adapterDelegateViewBinding<SuggestionMangaRow, SuggestionMangaRow, ItemSearchSuggestionMangaGridBinding>(
	{ layoutInflater, parent -> ItemSearchSuggestionMangaGridBinding.inflate(layoutInflater, parent, false) },
) {
	itemView.setOnClickListener {
		listener.onMangaClick(item.manga)
	}

	bind {
		val manga = item.manga
		val label = context.getString(if (manga.isNovelContent) R.string.content_type_novel else R.string.content_type_manga)
		val title = if (item.showContentType) "$label · ${manga.title}" else manga.title
		itemView.setTooltipCompat(title)
		binding.imageViewCover.disposeImage()
		binding.imageViewCover.setImageAsync(manga.coverUrl, manga.source)
		binding.textViewTitle.text = title
	}
}
