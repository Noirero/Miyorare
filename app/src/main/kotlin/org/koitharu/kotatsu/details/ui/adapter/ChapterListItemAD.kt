package org.koitharu.kotatsu.details.ui.adapter

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.fonts.AppFontHolder
import org.koitharu.kotatsu.core.ui.list.AdapterDelegateClickListenerAdapter
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.ui.normalChoicePalette
import org.koitharu.kotatsu.core.util.ext.drawableStart
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.getThemeColorStateList
import org.koitharu.kotatsu.core.util.ext.textAndVisible
import org.koitharu.kotatsu.databinding.ItemChapterBinding
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.list.ui.model.ListModel
import com.google.android.material.R as materialR

fun chapterListItemAD(
	clickListener: OnListItemClickListener<ChapterListItem>,
	onDownloadClick: (ChapterListItem) -> Unit,
	onDeleteClick: (ChapterListItem) -> Unit,
	onPersonalClick: (ChapterListItem) -> Unit,
	onNoteClick: (ChapterListItem) -> Unit,
	accentColorProvider: () -> Int? = { null },
) = adapterDelegateViewBinding<ChapterListItem, ListModel, ItemChapterBinding>(
	viewBinding = { inflater, parent -> ItemChapterBinding.inflate(inflater, parent, false) },
	on = { item, _, _ -> item is ChapterListItem && !item.isGrid },
) {

	AdapterDelegateClickListenerAdapter(this, clickListener).attach(itemView)
	itemView.isFocusable = false
	itemView.isFocusableInTouchMode = false

	binding.imageButtonDownload.setOnClickListener {
		if (item.canDownload && !item.isDownloaded && !item.isDownloading) onDownloadClick(item)
	}
	binding.imageViewDownloaded.setOnClickListener { anchor ->
		if (!item.isDownloaded) return@setOnClickListener
		PopupMenu(context, anchor).apply {
			menu.add(0, R.id.action_delete, 0, R.string.delete)
			setOnMenuItemClickListener { menuItem ->
				if (menuItem.itemId == R.id.action_delete) {
					onDeleteClick(item)
					true
				} else false
			}
			show()
		}
	}
	binding.imageViewPersonal.setOnClickListener {
		onPersonalClick(item)
	}
	binding.imageViewPersonal.setOnNoteClickListener {
		onNoteClick(item)
	}

	bind {
		binding.textViewTitle.text = item.getTitle(context.resources)
		binding.textViewTitle.isSelected = true
		binding.textViewDescription.textAndVisible = item.getDescription(context.resources)
		if (item.isUnread) {
			binding.textViewTitle.setTextColor(context.getThemeColorStateList(android.R.attr.textColorPrimary))
			binding.textViewDescription.setTextColor(context.getThemeColorStateList(materialR.attr.colorOutline))
			binding.textViewTitle.drawableStart = if (item.isNew) {
				ContextCompat.getDrawable(context, R.drawable.ic_new)
			} else {
				ContextCompat.getDrawable(context, R.drawable.ic_eye_off)?.mutate()?.apply {
					setTint(context.getThemeColor(androidx.appcompat.R.attr.colorPrimary))
				}
			}
		} else {
			binding.textViewTitle.setTextColor(context.getThemeColorStateList(android.R.attr.textColorHint))
			binding.textViewDescription.setTextColor(context.getThemeColorStateList(android.R.attr.textColorHint))
			binding.textViewTitle.drawableStart = ContextCompat.getDrawable(context, R.drawable.ic_eye_check)?.mutate()?.apply {
				setTint(context.getThemeColor(materialR.attr.colorOutline))
			}
		}
		if (item.isCurrent) {
			val accent = accentColorProvider() ?: context.getThemeColor(androidx.appcompat.R.attr.colorPrimary)
			val radius = context.resources.displayMetrics.density * 2f
			binding.viewCurrentIndicator.background = GradientDrawable().apply {
				shape = GradientDrawable.RECTANGLE
				cornerRadius = radius
				setColor(accent)
			}
			binding.viewCurrentIndicator.isVisible = true
			binding.textViewTitle.typeface = Typeface.DEFAULT_BOLD
			binding.textViewDescription.typeface = Typeface.DEFAULT_BOLD
			binding.textViewTitle.textSize = 17f
		} else {
			binding.viewCurrentIndicator.background = null
			binding.viewCurrentIndicator.isVisible = false
			binding.textViewTitle.typeface = if (item.isUnread) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
			binding.textViewDescription.typeface = Typeface.DEFAULT
			binding.textViewTitle.textSize = 16f
		}
		// The explicit DEFAULT/DEFAULT_BOLD above encodes the read-state weight;
		// re-point both texts at the active Font Pack keeping that weight. With
		// no pack active this is a no-op and the system typefaces stay.
		AppFontHolder.applyTo(binding.textViewTitle)
		AppFontHolder.applyTo(binding.textViewDescription)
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
		if (context.normalChoicePalette() != null) {
			binding.imageViewDownloaded.imageTintList = binding.imageViewBookmarked.imageTintList
		}
		binding.imageViewDownloaded.isVisible = item.isDownloaded
		binding.progressBarDownload.isVisible = item.isDownloading && !item.isDownloaded
		binding.imageButtonDownload.isVisible = item.canDownload && !item.isDownloaded && !item.isDownloading
	}
}
