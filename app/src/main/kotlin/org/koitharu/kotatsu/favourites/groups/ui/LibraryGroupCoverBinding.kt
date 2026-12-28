package org.koitharu.kotatsu.favourites.groups.ui

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.constraintlayout.widget.ConstraintLayout
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.image.ui.CoverImageView

internal class LibraryGroupCoverActions(
	private val style: MiyorareDesignStyle,
	private val space: FavouriteSpace,
	val selecting: () -> Boolean,
	val openMember: (Long) -> Unit,
) {
	val normalModern = style == MiyorareDesignStyle.MODERN && space == FavouriteSpace.NORMAL

	fun enabled(group: LibraryGroup): Boolean =
		normalModern && group.space == space && group.coverUrl == null && group.members.size >= 2
}

/** Keep the existing cover as the layout anchor and put the pager below badges and menus. */
internal class LibraryGroupCoverBinding(
	private val card: View,
	private val anchor: CoverImageView,
	private val actions: LibraryGroupCoverActions,
) {
	private var pager: GroupCoverPager? = null

	fun bind(group: LibraryGroup): Boolean {
		if (!actions.enabled(group)) {
			clear()
			return false
		}
		val cover = pager ?: createPager().also { pager = it }
		cover.visibility = View.VISIBLE
		cover.submit(group.members)
		return true
	}

	fun clear() {
		pager?.let {
			it.visibility = View.GONE
			it.submit(emptyList())
		}
	}

	private fun createPager(): GroupCoverPager {
		val parent = anchor.parent as ViewGroup
		val compact = parent is ConstraintLayout
		val params = if (parent is ConstraintLayout) {
			ConstraintLayout.LayoutParams(0, 0).apply {
				startToStart = anchor.id
				endToEnd = anchor.id
				topToTop = anchor.id
				bottomToBottom = anchor.id
			}
		} else {
			FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
		}
		val cover = GroupCoverPager(
			card.context, anchor.coil, compact,
			onMember = { id -> if (actions.selecting()) card.performClick() else actions.openMember(id) },
			onAll = { card.performClick() },
			canSwipe = { !actions.selecting() },
		)
		cover.setOnLongClickListener { card.performLongClick() }
		cover.groupCard = card as? GroupGridLayout
		parent.addView(cover, parent.indexOfChild(anchor) + 1, params)
		return cover
	}
}
