package org.koitharu.kotatsu.favourites.groups.ui

import android.content.Intent
import android.view.View
import androidx.core.view.isVisible
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.RatingRoute
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.databinding.ItemLibraryGroupGridBinding
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.image.ui.CoverImageView
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.size.ItemSizeResolver

internal fun libraryGroupGridAD(
	sizeResolver: ItemSizeResolver,
	onManage: (LibraryGroup, View) -> Unit,
	onLongClick: (LibraryGroup, View) -> Boolean,
	covers: LibraryGroupCoverActions,
) = adapterDelegateViewBinding<LibraryGroupGridModel, ListModel, ItemLibraryGroupGridBinding>(
	{ inflater, parent -> ItemLibraryGroupGridBinding.inflate(inflater, parent, false) },
) {
	if (covers.normalModern) {
		binding.root.useCoverLabels(binding)
	} else {
		sizeResolver.attachToView(itemView, binding.textViewTitle, null)
	}
	itemView.setOnClickListener { view ->
		view.context.startActivity(
			RatingRoute.attach(Intent(view.context, FavouritesActivity::class.java)
				.putExtra(FavouritesActivity.EXTRA_LIBRARY_GROUP_ID, item.group.id)
				.putExtra(EXTRA_FAVOURITE_SPACE, item.group.space.dbValue), item.group.space),
		)
	}
	itemView.setOnLongClickListener { view -> onLongClick(item.group, view) }
	binding.imageViewMore.setOnClickListener { view -> onManage(item.group, view) }

	val collageViews: List<CoverImageView> = listOf(
		binding.imageViewCover1,
		binding.imageViewCover2,
		binding.imageViewCover3,
		binding.imageViewCover4,
	)

	val preview = LibraryGroupCoverBinding(itemView, binding.imageViewCustom, covers)
	onViewRecycled { preview.clear() }
	bind {
		val count = context.resources.getQuantityString(
			R.plurals.library_group_members,
			item.memberCount,
			item.memberCount,
		)
		if (covers.normalModern) {
			binding.root.bindCover(item, count)
		} else {
			binding.textViewTitle.text = item.title
			binding.textViewSubtitle.text = count
		}
		binding.imageViewPin.isVisible = item.isPinned

		val paging = preview.bind(item.group)
		val customCover = item.group.coverUrl
		if (customCover == null && binding.imageViewCustom.isVisible) binding.imageViewCustom.disposeImage()
		binding.imageViewCustom.isVisible = customCover != null
		binding.layoutCollage.isVisible = !paging && customCover == null
		if (paging) return@bind
		if (customCover != null) {
			binding.imageViewCustom.setImageAsync(customCover, manga = null)
		} else {
			val slots = collageCoverSlots(item.group.members, collageViews.size)
			collageViews.forEachIndexed { index, imageView ->
				val member = slots.getOrNull(index)
				imageView.isVisible = member != null
				if (member != null) imageView.setImageAsync(member.displayCoverUrl, MangaSource(member.source))
			}
		}
	}
}
