package org.koitharu.kotatsu.favourites.groups.ui

import android.content.Intent
import android.view.View
import androidx.core.view.isVisible
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.RatingRoute
import org.koitharu.kotatsu.core.util.ext.textAndVisible
import org.koitharu.kotatsu.databinding.ItemMangaListBinding
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.list.ui.model.ListModel

internal fun libraryGroupAD(
	onManage: (LibraryGroup, View) -> Unit,
	onLongClick: (LibraryGroup, View) -> Boolean,
	covers: LibraryGroupCoverActions,
) = adapterDelegateViewBinding<LibraryGroupListModel, ListModel, ItemMangaListBinding>(
	{ inflater, parent -> ItemMangaListBinding.inflate(inflater, parent, false) },
) {
	itemView.setOnClickListener { view ->
		view.context.startActivity(
			RatingRoute.attach(Intent(view.context, FavouritesActivity::class.java)
				.putExtra(FavouritesActivity.EXTRA_LIBRARY_GROUP_ID, item.group.id)
				.putExtra(EXTRA_FAVOURITE_SPACE, item.group.space.dbValue), item.group.space),
		)
	}
	itemView.setOnLongClickListener { view -> onLongClick(item.group, view) }
	val preview = LibraryGroupCoverBinding(itemView, binding.imageViewCover, covers)
	onViewRecycled { preview.clear() }
	bind {
		binding.textViewTitle.text = item.title
		binding.textViewSubtitle.textAndVisible = context.resources.getQuantityString(
			R.plurals.library_group_members,
			item.memberCount,
			item.memberCount,
		)
		val paging = preview.bind(item.group)
		if (paging) {
			if (binding.imageViewCover.isVisible) binding.imageViewCover.disposeImage()
			binding.imageViewCover.visibility = View.INVISIBLE
		} else {
			binding.imageViewCover.isVisible = true
			if (item.group.coverUrl != null || item.group.members.isEmpty()) {
				binding.imageViewCover.setImageAsync(item.coverUrl, manga = null)
			} else {
				binding.imageViewCover.setImageAsync(item.coverUrl, item.fallbackCoverSource)
			}
		}
		binding.imageViewPin.isVisible = item.isPinned
		binding.badge.isVisible = false
		binding.imageViewContinue.isVisible = true
		binding.imageViewContinue.setImageResource(R.drawable.ic_more_vert)
		binding.imageViewContinue.contentDescription = context.getString(R.string.library_group_manage)
		binding.imageViewContinue.setOnClickListener { view -> onManage(item.group, view) }
	}
}
