package org.koitharu.kotatsu.details.ui.adapter

import android.content.res.ColorStateList
import android.graphics.Typeface
import androidx.core.view.isVisible
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.core.fonts.AppFontHolder
import org.koitharu.kotatsu.core.ui.list.AdapterDelegateClickListenerAdapter
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.getThemeColorStateList
import org.koitharu.kotatsu.core.util.ext.setTooltipCompat
import org.koitharu.kotatsu.databinding.ItemChapterGridBinding
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.list.ui.model.ListModel
import com.google.android.material.R as materialR

fun chapterGridItemAD(
	clickListener: OnListItemClickListener<ChapterListItem>,
	onPersonalClick: (ChapterListItem) -> Unit,
	onNoteClick: (ChapterListItem) -> Unit,
	accentColorProvider: () -> Int? = { null },
) = adapterDelegateViewBinding<ChapterListItem, ListModel, ItemChapterGridBinding>(
	viewBinding = { inflater, parent -> ItemChapterGridBinding.inflate(inflater, parent, false) },
	on = { item, _, _ -> item is ChapterListItem && item.isGrid },
) {

	AdapterDelegateClickListenerAdapter(this, clickListener).attach(itemView)
	binding.imageViewPersonal.setOnClickListener { onPersonalClick(item) }
	binding.imageViewPersonal.setOnNoteClickListener { onNoteClick(item) }

	bind { payloads ->
		if (payloads.isEmpty()) {
			binding.textViewTitle.text = item.getGridTitle(context.resources)
			itemView.setTooltipCompat(item.chapter.title)
		}
		binding.imageViewNew.isVisible = item.isNew
		binding.imageViewBookmarked.isVisible = item.isBookmarked
		binding.imageViewPersonal.bind(
			item.personalMetadata,
			accentColorProvider() ?: context.getThemeColor(androidx.appcompat.R.attr.colorPrimary),
			context.getThemeColor(materialR.attr.colorOnSurfaceVariant),
			item.ratingsAllowed,
			item.notesAllowed,
		)
		binding.imageViewBookmarked.imageTintList = accentColorProvider()?.let { ColorStateList.valueOf(it) }
			?: context.getThemeColorStateList(androidx.appcompat.R.attr.colorPrimary)
		binding.imageViewDownloaded.isVisible = item.isDownloaded

		when {
			item.isCurrent -> {
				binding.root.setCardBackgroundColor(context.getThemeColor(android.R.attr.textColorPrimary))
				binding.textViewTitle.setTextColor(context.getThemeColor(materialR.attr.colorSurfaceContainerHigh))
				binding.textViewTitle.typeface = Typeface.DEFAULT_BOLD
			}

			item.isUnread -> {
				binding.root.setCardBackgroundColor(context.getThemeColor(materialR.attr.colorSurfaceContainerHigh))
				binding.textViewTitle.setTextColor(context.getThemeColorStateList(android.R.attr.textColorPrimary))
				binding.textViewTitle.typeface = Typeface.DEFAULT
			}

			else -> {
				binding.root.setCardBackgroundColor(context.getThemeColor(materialR.attr.colorSurfaceContainerHigh))
				binding.textViewTitle.setTextColor(context.getThemeColorStateList(android.R.attr.textColorHint))
				binding.textViewTitle.typeface = Typeface.DEFAULT
			}
		}
		// The explicit DEFAULT/DEFAULT_BOLD above encodes the read-state weight;
		// re-point the title at the active Font Pack keeping that weight. With
		// no pack active this is a no-op and the system typeface stays.
		AppFontHolder.applyTo(binding.textViewTitle)
	}
}

