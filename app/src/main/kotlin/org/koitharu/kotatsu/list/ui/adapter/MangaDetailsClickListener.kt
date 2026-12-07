package org.koitharu.kotatsu.list.ui.adapter

import android.view.View
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag

interface MangaDetailsClickListener : OnListItemClickListener<MangaListModel> {

	fun onReadClick(manga: Manga, view: View)

	// Preserve the bound representation for consumers that must authorize its origin.
	fun onReadModelClick(item: MangaListModel, view: View) = onReadClick(item.toMangaWithOverride(), view)

	fun onTagClick(manga: Manga, tag: MangaTag, view: View)
}
