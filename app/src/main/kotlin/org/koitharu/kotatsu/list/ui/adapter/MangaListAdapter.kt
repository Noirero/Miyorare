package org.koitharu.kotatsu.list.ui.adapter

import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.model.ModernCoverContext
import org.koitharu.kotatsu.list.ui.model.TipModel
import org.koitharu.kotatsu.list.ui.size.ItemSizeResolver

open class MangaListAdapter(
	listener: MangaListListener,
	sizeResolver: ItemSizeResolver,
	titleTapToRead: Boolean = false,
	/** Required for a tip to show its close button at all — see [tipAD]. */
	onTipClose: ((TipModel) -> Unit)? = null,
	/**
	 * Optional fine-tuning for fixed-column grids. Automatic grids leave this null and preserve
	 * the original width-driven behaviour.
	 */
	gridVisualScaleProvider: (() -> Float)? = null,
	coverContext: ModernCoverContext = ModernCoverContext.LEGACY,
	localCinematic: Boolean = false,
	normalFavouritesCardBorder: Boolean = false,
	headerRowClickable: Boolean = false,
	debugHistoryOverlayBypass: (() -> Boolean)? = null,
	favouritesSpace: FavouriteSpace? = null,
) : BaseListAdapter<ListModel>() {

	init {
		val titleClickListener = if (titleTapToRead) {
			OnListItemClickListener<MangaListModel> { item, view ->
				listener.onReadClick(item.toMangaWithOverride(), view)
			}
		} else {
			null
		}
		addDelegate(ListItemType.MANGA_LIST, if (localCinematic) mangaListItemAD(listener, titleClickListener, coverContext, localCinematic = true)
			else mangaListItemAD(listener, titleClickListener, coverContext))
		addDelegate(ListItemType.MANGA_LIST_DETAILED, if (localCinematic) mangaListDetailedItemAD(listener, titleClickListener, coverContext, localCinematic = true)
			else mangaListDetailedItemAD(listener, titleClickListener, coverContext))
		addDelegate(
			ListItemType.MANGA_GRID,
			mangaGridItemAD(sizeResolver, listener, titleClickListener, gridVisualScaleProvider, coverContext, localCinematic, normalFavouritesCardBorder, debugHistoryOverlayBypass, favouritesSpace),
		)
		addDelegate(ListItemType.FOOTER_LOADING, loadingFooterAD(favouritesSpace))
		addDelegate(ListItemType.STATE_LOADING, loadingStateAD())
		addDelegate(ListItemType.STATE_ERROR, errorStateListAD(listener))
		addDelegate(ListItemType.FOOTER_ERROR, errorFooterAD(listener))
		addDelegate(ListItemType.STATE_EMPTY, emptyStateListAD(listener, localCinematic, favouritesSpace))
		addDelegate(ListItemType.HEADER, listHeaderAD(listener, localCinematic, rowClickable = headerRowClickable))
		addDelegate(ListItemType.SMART_LOCAL_PANEL, smartLocalPanelAD(listener))
		addDelegate(ListItemType.SMART_LOCAL_RESUME, smartLocalResumeAD(listener))
		addDelegate(ListItemType.SMART_LOCAL_COLLECTION_HEADER, smartLocalCollectionHeaderAD(listener))
		addDelegate(ListItemType.SMART_LOCAL_GROUP_ROW, smartLocalGroupRowAD(listener))
		addDelegate(ListItemType.QUICK_FILTER, quickFilterAD(listener))
		addDelegate(ListItemType.TIP, tipAD(listener, onTipClose))
		addDelegate(ListItemType.INFO, infoAD())
		addDelegate(ListItemType.FOOTER_BUTTON, buttonFooterAD(listener, favouritesSpace))
	}
}
