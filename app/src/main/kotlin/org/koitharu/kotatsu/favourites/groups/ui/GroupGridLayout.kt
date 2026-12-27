package org.koitharu.kotatsu.favourites.groups.ui

import android.content.Context
import android.graphics.Outline
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.databinding.ItemLibraryGroupGridBinding
import org.koitharu.kotatsu.list.ui.FavouriteCoverOverlayView
import org.koitharu.kotatsu.list.ui.model.ModernCoverReadingState
import org.koitharu.kotatsu.list.ui.model.ModernCoverState
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Private and Classic keep the original constraints, including both external labels. */
internal class GroupGridLayout(context: Context, attrs: AttributeSet) : ConstraintLayout(context, attrs) {
	private lateinit var binding: ItemLibraryGroupGridBinding
	private lateinit var labels: FavouriteCoverOverlayView
	private lateinit var metadata: View
	private lateinit var countView: TextView
	private var menuTouch: TouchDelegate? = null
	private val menuBounds = Rect()
	private var ratio = 1f
	private var labelScale = 1f
	private val density get() = resources.displayMetrics.density

	fun useCoverLabels(views: ItemLibraryGroupGridBinding) {
		binding = views
		views.textViewTitle.isVisible = false
		views.textViewSubtitle.isVisible = false
		labels = FavouriteCoverOverlayView(context)
		metadata = labels.findViewById(R.id.cover_metadata)
		countView = labels.findViewById(R.id.cover_language)
		// Leave the existing pager stroke visible even at maximum title opacity.
		labels.outlineProvider = object : ViewOutlineProvider() {
			override fun getOutline(view: View, outline: Outline) {
				val edge = (1.5f * density / labelScale).roundToInt()
				outline.setRoundRect(edge, edge, view.width - edge, view.height - edge,
					(binding.cardCover.radius / labelScale - edge).coerceAtLeast(0f))
			}
		}
		labels.clipToOutline = true
		addView(labels)
	}

	fun bindCover(item: LibraryGroupGridModel, count: String) {
		val px = (item.marginDp * density).roundToInt()
		val params = layoutParams as ViewGroup.MarginLayoutParams
		if (params.leftMargin != px) {
			params.setMargins(px, px, px, px)
			layoutParams = params
		}
		val next = item.coverRatio
		if (ratio != next) {
			ratio = next
			requestLayout()
		}
		val opacity = PreferenceManager.getDefaultSharedPreferences(context).getInt(
			MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY, MiyorareAppearance.DEFAULT_TITLE_OPACITY,
		)
		labels.configureTitlePanel(opacity, edge = 1.5f, hasProgress = false)
		labels.bind(ModernCoverState(
			title = item.title, isTitleOverCover = true, isTitleHidden = false, languageLabel = count,
			isFavorite = false, isSaved = false, isPinned = false, isLocalSource = false,
			unreadCount = null, readingState = ModernCoverReadingState.NONE, showContinueReading = false, legacyCounter = 0,
		)) {}
	}

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		if (!::labels.isInitialized) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
		val w = MeasureSpec.getSize(widthMeasureSpec)
		// Match CoverImageView even when the grid remeasures the root to a taller row.
		val h = (w / ratio).roundToInt()
		setMeasuredDimension(w, resolveSize(h, heightMeasureSpec))
		binding.cardCover.measure(exact(w), exact(h))
		// The pin and menu must both be measured before fitting the corner, even in six columns.
		binding.groupActions.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
		labels.measure(exact(w), exact(h))
		labelScale = 1f
		if (w == 0 || h == 0) return

		// A language badge is optional on books. Keep the full count and the two-line
		// ellipsis on short groups by fitting the same panel below the controls.
		val countWidth = countView.paint.measureText(countView.text.toString()) + countView.paddingLeft + countView.paddingRight
		val top = (metadata.layoutParams as MarginLayoutParams).topMargin
		if (!metadata.isVisible || !labels.titleView.isVisible || top < h * .36f || countWidth > countView.measuredWidth) {
			val width = maxOf(w, ceil(countWidth + 24 * density).toInt())
			val height = maxOf(h, (labels.titleView.lineHeight * 2 + countView.lineHeight + 40 * density).roundToInt())
			labels.measure(exact(width), exact(height))
			val block = height - (metadata.layoutParams as MarginLayoutParams).topMargin
			labelScale = minOf(w.toFloat() / width, h * .64f / block.coerceAtLeast(1))
			val fittedWidth = (w / labelScale).roundToInt()
			if (fittedWidth != width) labels.measure(exact(fittedWidth), exact(height))
		}
	}

	override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
		if (!::labels.isInitialized) return super.onLayout(changed, left, top, right, bottom)
		val w = binding.cardCover.measuredWidth
		val h = binding.cardCover.measuredHeight
		binding.cardCover.layout(0, 0, w, h)
		labels.pivotX = 0f
		labels.pivotY = labels.measuredHeight.toFloat()
		if (labels.scaleX != labelScale) labels.invalidateOutline()
		labels.scaleX = labelScale
		labels.scaleY = labelScale
		labels.layout(0, h - labels.measuredHeight, labels.measuredWidth, h)

		// Keep both corners clear of the centred page indicator, also with a pin.
		val frame = binding.imageViewCustom.parent as ViewGroup
		val pager = frame.children.filterIsInstance<GroupCoverPager>().firstOrNull { it.isVisible }
		val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
		fun corner(view: View, atLeft: Boolean) {
			val inset = minOf(6 * density, w * .05f, h * .05f)
			val room = w * (if (pager == null) .48f else .32f) - inset
			val scale = minOf(1f, room / view.width.coerceAtLeast(1), h * .24f / view.height.coerceAtLeast(1))
			view.pivotX = if (atLeft) 0f else view.width.toFloat()
			view.pivotY = 0f
			view.scaleX = scale
			view.scaleY = scale
			view.translationX = if (atLeft) inset - view.left else w - inset - view.right
			view.translationY = inset - view.top
		}
		corner(binding.groupBadge, !rtl)
		corner(binding.groupActions, rtl)
		// Keep the original menu hit area when its artwork shrinks. The pager handles
		// the rest of the card, including horizontal drags starting on either label.
		val end = minOf((32 * density).roundToInt(), w / 3)
		val limit = minOf((32 * density).roundToInt(), h / 3)
		val start = if (rtl) 0 else w - end
		if (menuBounds.left != start || menuBounds.width() != end || menuBounds.bottom != limit) {
			menuBounds.set(start, 0, start + end, limit)
			menuTouch = TouchDelegate(menuBounds, binding.imageViewMore)
		}
		pager?.artworkBottom = h - (labels.height - metadata.top) * labelScale
	}

	override fun dispatchTouchEvent(event: MotionEvent): Boolean =
		menuTouch?.onTouchEvent(event) == true || super.dispatchTouchEvent(event)

	private fun exact(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
}
