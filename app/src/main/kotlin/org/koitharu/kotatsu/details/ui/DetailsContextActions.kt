package org.koitharu.kotatsu.details.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.dialog.DialogAction
import org.koitharu.kotatsu.core.ui.dialog.showActionChoiceDialog
import org.koitharu.kotatsu.core.util.ext.copyToClipboard
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteContextSearch
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.search.domain.SearchKind

internal enum class DetailsTextActionKind {
	TITLE,
	AUTHOR,
}

internal fun showDetailsTextActions(
	context: ComponentActivity,
	space: () -> FavouriteSpace?,
	router: AppRouter,
	manga: Manga,
	text: String,
	kind: DetailsTextActionKind,
) {
	val query = text.trim()
	if (query.isEmpty()) return

	val source = manga.source
	val isNovel = manga.isNovelContent
	val origin = space() ?: return
	val libraryName = if (origin == FavouriteSpace.PRIVATE) R.string.private_favourites else R.string.all_favourites
	val actions = buildList {
		add(
			DialogAction(
				context.getString(R.string.search_on_s, context.getString(libraryName)),
			) {
				if (space() != origin) return@DialogAction
				val handle = FavouriteContextSearch.requests.offer(origin, query)
				context.lifecycle.addObserver(object : DefaultLifecycleObserver {
					override fun onDestroy(owner: LifecycleOwner) {
						FavouriteContextSearch.requests.take(origin, handle)
					}
				})
				context.startActivity(
					Intent(context, FavouritesActivity::class.java)
						.putExtra(EXTRA_FAVOURITE_SPACE, origin.dbValue)
						.putExtra(FavouriteContextSearch.EXTRA, handle)
						.putExtra(FavouritesActivity.EXTRA_CONTEXT_SEARCH_NOVEL, isNovel),
				)
			},
		)

		// Local entries do not have a meaningful remote source search. Keep the other actions available.
		if (origin == FavouriteSpace.NORMAL && !source.isLocal) {
			add(
				DialogAction(context.getString(R.string.search_on_s, source.getTitle(context))) {
					if (space() != origin) return@DialogAction
					when (kind) {
						DetailsTextActionKind.TITLE -> router.openSearch(source, query)
						DetailsTextActionKind.AUTHOR -> router.openList(
							source,
							MangaListFilter(author = query),
							null,
						)
					}
				},
			)
		}

		if (origin == FavouriteSpace.NORMAL) add(
			DialogAction(context.getString(R.string.search_everywhere)) {
				if (space() != origin) return@DialogAction
				router.openSearch(
					query,
					if (kind == DetailsTextActionKind.AUTHOR) SearchKind.AUTHOR else SearchKind.SIMPLE,
					novelScope = isNovel,
				)
			},
		)
		add(
			DialogAction(context.getString(androidx.preference.R.string.copy)) {
				context.copyToClipboard(
					context.getString(if (isNovel) R.string.content_type_novel else R.string.content_type_manga),
					query,
				)
			},
		)
	}

	showActionChoiceDialog(
		context = context,
		icon = if (kind == DetailsTextActionKind.AUTHOR) R.drawable.ic_user else R.drawable.ic_search,
		title = query,
		actions = actions,
		dismissLabel = context.getString(R.string.close),
	)
}
