package org.koitharu.kotatsu.favourites.groups.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.children
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.neonGlass
import org.koitharu.kotatsu.databinding.ItemLibraryGroupGridBinding
import org.koitharu.kotatsu.image.ui.CoverImageView
import org.koitharu.kotatsu.list.ui.FavouriteCoverOverlayView
import org.koitharu.kotatsu.list.ui.adapter.BorderColors
import org.koitharu.kotatsu.list.ui.adapter.FavouritesCoverBorder
import org.koitharu.kotatsu.list.ui.adapter.titleClearanceDp
import org.koitharu.kotatsu.list.ui.model.ModernCoverReadingState
import org.koitharu.kotatsu.list.ui.model.ModernCoverState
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
	private lateinit var border: FavouritesCoverBorder
	private lateinit var strip: LinearLayout
	private lateinit var shortTitle: TextView
	private lateinit var shortCount: TextView
	private var coverOnly = false
	private var edge = 0f
	private val density get() = resources.displayMetrics.density

	fun useCoverLabels(views: ItemLibraryGroupGridBinding) {
		binding = views
		views.textViewTitle.isVisible = false
		views.textViewSubtitle.isVisible = false
		labels = FavouriteCoverOverlayView(context)
		metadata = labels.findViewById(R.id.cover_metadata)
		countView = labels.findViewById(R.id.cover_language)
		val frame = views.imageViewCustom.parent as FrameLayout
		frame.addView(labels, FrameLayout.LayoutParams(-1, -1))
		// Keep the action names on the card and pager, even when the visual title is truncated.
		views.groupBadge.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
		views.textViewTitle.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
		views.textViewTitle.setPadding(views.textViewTitle.paddingLeft, views.textViewTitle.paddingTop,
			views.textViewTitle.paddingRight, views.textViewTitle.paddingTop)
		fun compactText() = TextView(context).apply {
			includeFontPadding = false
			maxLines = 1
			ellipsize = TextUtils.TruncateAt.END
			setTextColor(Color.WHITE)
		}
		val palette = context.miyorareViewPaletteFromPreferences()
		val glass = palette?.neonGlass()
		if (glass != null) views.textViewTitle.setTextColor(glass.content)
		val stroke = glass?.borderStrong ?: context.getColor(R.color.favourite_cover_outline)
		val surface = palette?.background ?: context.getColor(R.color.favourite_cover_protection)
		val accent = palette?.customAccentIdentity ?: palette?.primary ?: stroke
		val panel = GroupPanelColors(surface, palette?.onSurface ?: surface, accent, accent)
		shortTitle = compactText()
		shortCount = compactText().apply { setTextColor(panel.memberAccent) }
		strip = LinearLayout(context).apply {
			importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
			gravity = Gravity.CENTER_VERTICAL or Gravity.END
			setBackgroundColor(panel.background)
			addView(shortTitle, LinearLayout.LayoutParams(0, -2, 1f))
			addView(shortCount, LinearLayout.LayoutParams(-2, -2))
		}
		frame.addView(strip, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
		border = FavouritesCoverBorder(labels, BorderColors(stroke, palette?.accent ?: accent, surface))
		views.cardCover.strokeWidth = 0
		views.imageViewCustom.strokeWidth = 0f
		views.layoutCollage.children.filterIsInstance<CoverImageView>().forEach { it.strokeWidth = 0f }
	}

	fun bindCover(item: LibraryGroupGridModel, count: String) {
		val px = (item.marginDp * density).roundToInt()
		val params = layoutParams as ViewGroup.MarginLayoutParams
		if (params.leftMargin != px) {
			params.setMargins(px, px, px, px)
			layoutParams = params
		}
		ratio = item.coverRatio
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val style = MiyorareFavouritesCardBorderStyle.resolve(
			prefs.getString(MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE, null),
		)
		edge = style.titleClearanceDp
		border.show(style, ready = true)
		coverOnly = item.coverOnly
		val external = !coverOnly && !item.titleOverCover
		binding.textViewTitle.isVisible = external
		binding.textViewTitle.text = item.title
		shortTitle.isVisible = !external
		shortTitle.text = item.title
		shortCount.text = String.format(resources.configuration.locales[0], "%d", item.memberCount)
		val pin = if (item.isPinned) R.string.library_group_pinned else R.string.library_group_not_pinned
		contentDescription = "${item.title}, $count, ${context.getString(pin)}"
		val opacity = prefs.getInt(
			MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY, MiyorareAppearance.DEFAULT_TITLE_OPACITY,
		)
		labels.configureTitlePanel(opacity, edge, hasProgress = false)
		labels.bind(ModernCoverState(
			title = item.title, isTitleOverCover = !external, isTitleHidden = false, languageLabel = count,
			isFavorite = false, isSaved = false, isPinned = false, isLocalSource = false,
			unreadCount = null, readingState = ModernCoverReadingState.NONE, showContinueReading = false, legacyCounter = 0,
		)) {}
		requestLayout()
	}

	override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
		super.onInitializeAccessibilityNodeInfo(info)
		if (!::labels.isInitialized) return
		info.contentDescription = contentDescription
		info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,
			context.getString(R.string.library_group_open, contentDescription)))
		info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.imageView_more,
			context.getString(R.string.library_group_manage)))
	}

	override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
		if (::labels.isInitialized && action == R.id.imageView_more) binding.imageViewMore.performClick()
		else super.performAccessibilityAction(action, arguments)

	internal fun hitsGroupLabel(x: Float, y: Float): Boolean {
		if (strip.isVisible) return y >= strip.top
		fun View.hit() = isVisible && x >= left && x < right && y >= top && y < bottom
		return metadata.hit() || labels.titleView.hit()
	}

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		if (!::labels.isInitialized) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
		val w = MeasureSpec.getSize(widthMeasureSpec)
		// Match CoverImageView even when the grid remeasures the root to a taller row.
		val h = (w / ratio).roundToInt()
		val title = binding.textViewTitle
		if (title.isVisible) title.measure(exact(w), MeasureSpec.UNSPECIFIED)
		setMeasuredDimension(w, resolveSize(h + if (title.isVisible) title.measuredHeight else 0, heightMeasureSpec))
		// Keep an actual text size floor. Only the compact line caps the scaled font to leave
		// a separate member target and space for the indicators on the shortest covers.
		val font = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
		val size = minOf(font, h * .36f, w * .22f).coerceAtLeast(10f * density)
		shortTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
		shortCount.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
		val side = (maxOf(5f, edge) * density).roundToInt()
		strip.setPadding(side, 0, side, minOf(side, (h * .11f).roundToInt()))
		shortCount.setPaddingRelative((2 * density).roundToInt(), 0, 0, 0)
		// Give the number priority on narrow cards; the full title remains on the accessibility node.
		val maxCountWidth = (w - 2 * side - if (shortTitle.isVisible) size.roundToInt() else 0).coerceAtLeast(0)
		if (shortCount.maxWidth != maxCountWidth) shortCount.maxWidth = maxCountWidth
		binding.cardCover.measure(exact(w), exact(h))
		// The pin and menu must both be measured before fitting the corner, even in six columns.
		binding.groupActions.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
		if (w == 0 || h == 0) return
		val countWidth = countView.paint.measureText(countView.text.toString()) + countView.paddingLeft + countView.paddingRight
		val top = (metadata.layoutParams as MarginLayoutParams).topMargin
		val compact = coverOnly || !metadata.isVisible || (!title.isVisible && !labels.titleView.isVisible) ||
			top < h * .36f || countWidth > countView.measuredWidth || countView.textSize < 10 * density ||
			labels.titleView.textSize < 10 * density
		labels.isInvisible = compact
		strip.isInvisible = !compact
		labels.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
	}

	override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
		if (!::labels.isInitialized) return super.onLayout(changed, left, top, right, bottom)
		val w = binding.cardCover.measuredWidth
		val h = binding.cardCover.measuredHeight
		binding.cardCover.layout(0, 0, w, h)
		val title = binding.textViewTitle
		if (title.isVisible) title.layout(0, h, w, h + title.measuredHeight)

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
		val labelTop = if (strip.isVisible) strip.top else metadata.top
		// Keep the centre free for the member. Long-press and the card action remain available
		// when an entire cover is shorter than a 48 dp target.
		val target = (48 * density).roundToInt()
		val end = minOf(target, w / 2)
		val limit = minOf(target, labelTop, h / 2)
		val start = if (rtl) 0 else w - end
		if (menuBounds.left != start || menuBounds.width() != end || menuBounds.bottom != limit) {
			menuBounds.set(start, 0, start + end, limit)
			menuTouch = TouchDelegate(menuBounds, binding.imageViewMore)
		}
		pager?.artworkBottom = labelTop.toFloat()
	}

	override fun dispatchTouchEvent(event: MotionEvent): Boolean =
		menuTouch?.onTouchEvent(event) == true || super.dispatchTouchEvent(event)

	private fun exact(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
}
