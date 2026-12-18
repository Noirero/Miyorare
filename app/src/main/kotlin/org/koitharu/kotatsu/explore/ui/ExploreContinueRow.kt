package org.koitharu.kotatsu.explore.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.flow.Flow
import com.google.android.material.carousel.CarouselLayoutManager
import com.google.android.material.carousel.MultiBrowseCarouselStrategy
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.MiyorareViewPalette
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.databinding.ItemMangaCarouselBinding
import org.koitharu.kotatsu.databinding.LayoutExploreHeaderBinding
import org.koitharu.kotatsu.explore.domain.ContinueCard
import org.koitharu.kotatsu.explore.domain.ContinueShelf
import org.koitharu.kotatsu.parsers.model.Manga
import kotlin.math.roundToInt

internal fun LayoutExploreHeaderBinding.bindContinue(
	owner: LifecycleOwner,
	shelves: Flow<ContinueShelf?>,
	isCurrent: (ContinueShelf) -> Boolean,
	settings: AppSettings,
	open: (Manga) -> Unit,
) {
	val context = root.context
	var shelf: ContinueShelf? = null
	var more: BottomSheetDialog? = null
	fun openCard(card: ContinueCard) {
		val current = shelf?.takeIf(isCurrent) ?: return
		if (card !in current.cards) return
		more?.dismiss()
		open(card.manga)
	}

	continueCards.layoutManager = CarouselLayoutManager(MultiBrowseCarouselStrategy())
	continueCards.itemAnimator = null
	val palette = context.miyorareViewPaletteFromPreferences()
	palette?.let {
		continueHeader.textViewTitle.setTextColor(it.onSurface)
		val action = if (ColorUtils.calculateContrast(it.primary, it.surface) >= 4.5) it.primary else it.onSurface
		continueHeader.buttonMore.setTextColor(action)
		continueHeader.buttonVisibility.iconTint = ColorStateList.valueOf(action)
	}
	continueHeader.textViewTitle.setText(R.string.explore_continue)
	continueHeader.buttonMore.setText(R.string.explore_continue_more)
	continueHeader.buttonMore.isVisible = true
	continueHeader.buttonVisibility.isVisible = true
	fun render() {
		val cards = shelf?.cards.orEmpty()
		val show = settings.isExploreContinueVisible
		continueSection.isVisible = cards.isNotEmpty()
		continueCards.isVisible = show
		continueCards.adapter = if (show && cards.isNotEmpty()) ContinueAdapter(cards.take(12), false, palette, ::openCard) else null
		continueHeader.buttonVisibility.apply {
			setIconResource(if (show) R.drawable.ic_eye else R.drawable.ic_eye_off)
			contentDescription = context.getString(if (show) R.string.hide else R.string.show)
		}
	}
	continueHeader.buttonVisibility.setOnClickListener {
		settings.isExploreContinueVisible = !settings.isExploreContinueVisible
		render()
	}
	continueHeader.buttonMore.setOnClickListener {
		val current = shelf?.takeIf(isCurrent) ?: return@setOnClickListener
		val dialog = BottomSheetDialog(context)
		val grid = RecyclerView(dialog.context).apply {
			val columns = (resources.configuration.screenWidthDp / 122).coerceAtLeast(1)
			layoutManager = GridLayoutManager(context, columns)
			adapter = ContinueAdapter(current.cards, true, null, ::openCard)
		}
		more = dialog
		dialog.setTitle(R.string.explore_continue)
		dialog.setContentView(grid)
		dialog.setOnDismissListener { if (more === dialog) more = null }
		dialog.show()
	}

	// Drop obsolete cards before drawing, including the separate window opened by More.
	fun clear() {
		more?.dismiss()
		shelf = null
		continueCards.adapter = null
		continueSection.isVisible = false
	}
	val guard = ViewTreeObserver.OnPreDrawListener {
		if (shelf?.let(isCurrent) == false) clear()
		true
	}
	root.viewTreeObserver.addOnPreDrawListener(guard)
	owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
		override fun onStop(owner: LifecycleOwner) {
			more?.dismiss()
		}
		override fun onDestroy(owner: LifecycleOwner) {
			if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnPreDrawListener(guard)
		}
	})
	// Keep the same subscription and header geometry across Details. Privacy changes
	// still clear the shelf immediately, including while the host is stopped.
	shelves.observe(owner) { value ->
		val current = value?.takeIf(isCurrent)
		if (shelf != current) {
			more?.dismiss()
			shelf = current
			render()
		}
	}
}

private class ContinueAdapter(
	private val cards: List<ContinueCard>,
	private val grid: Boolean,
	private val palette: MiyorareViewPalette?,
	private val open: (ContinueCard) -> Unit,
) : RecyclerView.Adapter<ContinueAdapter.Holder>() {
	class Holder(val binding: ItemMangaCarouselBinding) : RecyclerView.ViewHolder(binding.root)

	override fun getItemCount() = cards.size

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
		val binding = ItemMangaCarouselBinding.inflate(LayoutInflater.from(parent.context), parent, false)
		if (grid) binding.root.layoutParams.height = (206 * parent.resources.displayMetrics.density).roundToInt()
		// The More sheet uses its own Material surface and the matching XML text colors.
		palette?.let {
			binding.textViewTitle.setTextColor(it.onSurface)
			binding.continueProgress.setTextColor(it.onSurfaceVariant)
		}
		binding.progressView.isVisible = false
		binding.iconsView.isVisible = false
		binding.badge.isVisible = true
		binding.continueProgress.isVisible = true
		return Holder(binding)
	}

	override fun onBindViewHolder(holder: Holder, position: Int) = with(holder.binding) {
		val card = cards[position]
		val context = root.context
		textViewTitle.text = card.manga.title
		imageViewCover.setImageAsync(card.manga.coverUrl, card.manga.source)
		badge.number = card.unread
		badge.contentDescription = context.getString(R.string.explore_continue_unread, card.unread)
		continueProgress.text = when {
			!card.chapter.isNullOrBlank() -> context.getString(R.string.explore_continue_last, card.chapter)
			card.progress != null -> context.getString(R.string.explore_continue_percent, (card.progress * 100).toInt())
			else -> context.getString(R.string.explore_continue_new)
		}
		root.setOnClickListener { open(card) }
	}
}
