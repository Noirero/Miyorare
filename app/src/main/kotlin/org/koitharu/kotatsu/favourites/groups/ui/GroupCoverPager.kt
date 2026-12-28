package org.koitharu.kotatsu.favourites.groups.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import androidx.core.animation.doOnEnd
import androidx.core.graphics.withTranslation
import coil3.ImageLoader
import coil3.asDrawable
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.size.Scale
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupMember
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

/** A finite, circular member preview. The caller owns ordering, navigation and group policy. */
internal class GroupCoverPager(
	context: Context,
	private val loader: ImageLoader,
	private val compact: Boolean,
	onMember: (Long) -> Unit,
	private val onAll: () -> Unit,
	private val canSwipe: () -> Boolean = { true },
) : View(context) {
	private val radius = resources.displayMetrics.density * if (compact) 6f else 12f
	private val border = if (!compact) null else Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		color = GroupCoverArtwork.ACCENT
		strokeWidth = resources.displayMetrics.density
	}
	private val allLabel = resources.getString(R.string.all_short)
	internal val panelColors = if (compact) GroupPanelColors(
		context.getThemeColor(materialR.attr.colorSurface, Color.BLACK),
		context.getThemeColor(materialR.attr.colorSurfaceInverse, Color.BLACK),
		context.getThemeColor(appcompatR.attr.colorPrimary, Color.WHITE),
		context.getThemeColor(materialR.attr.colorPrimaryInverse, Color.WHITE),
	) else {
		val palette = context.miyorareViewPaletteFromPreferences()
		val surface = palette?.background ?: context.getColor(R.color.favourite_cover_protection)
		val accent = palette?.customAccentIdentity ?: palette?.primary ?: context.getColor(R.color.favourite_cover_outline)
		GroupPanelColors(surface, palette?.onSurface ?: surface, accent, accent)
	}
	// The grid owns the count badge. Reserve its actual bounds without resizing or reloading pages.
	internal var artworkBottom: Float = 0f
		set(value) {
			if (field == value) return
			field = value
			invalidate()
		}
	private var countLabel = ""
	private var members = emptyList<LibraryGroupMember>()
	private var total = 0
	private var artwork: GroupCoverArtwork? = null
	private var current: Page? = null
	private var adjacent: Page? = null
	private var offset = 0f
	private var settling: ValueAnimator? = null
	private val direction get() = if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1
	internal val pageCount get() = if (members.isEmpty()) 0 else members.size + 1
	internal val activePage get() = (if (abs(offset) >= .5f) adjacent else current)?.index ?: 0
	internal val isSettled get() = settling == null && offset == 0f
	internal val failedCoverTitle get() = current?.failedTitle
	internal var groupCard: GroupGridLayout? = null
	private var startedOnLabel = false

	init {
		isFocusable = true
		clipToOutline = true
		outlineProvider = object : ViewOutlineProvider() {
			override fun getOutline(view: View, outline: Outline) {
				outline.setRoundRect(0, 0, view.width, view.height, radius)
			}
		}
		setOnClickListener {
			if (isSettled && current != null) {
				val member = members.getOrNull(activePage)
				if (member == null) onAll() else onMember(member.mangaId)
			}
		}
	}

	fun submit(ordered: List<LibraryGroupMember>) {
		val preview = ordered.take(4)
		if (total == ordered.size && members == preview) return
		releasePages()
		total = ordered.size
		members = preview
		countLabel = resources.getQuantityString(R.plurals.library_group_members, total, total)
		current = if (members.isEmpty()) null else Page(0)
		prepare()
		describePage()
	}

	private fun describePage() {
		val page = current
		contentDescription = if (page == null) null else {
			val label = members.getOrNull(page.index)?.displayTitle ?: "$allLabel, $countLabel"
			"$label, ${page.index + 1} / $pageCount"
		}
	}

	private fun prepare() {
		if (!isAttachedToWindow || width == 0 || height == 0 || current == null) return
		// The 48 dp row already displays the full plural beside the cover and in its accessible name.
		val count = if (compact) String.format(resources.configuration.locales[0], "%d", total) else countLabel
		artwork = GroupCoverArtwork(width.toFloat(), height.toFloat(), compact, members, allLabel, count, panelColors)
		current?.load()
		invalidate()
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		prepare()
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
		super.onSizeChanged(w, h, oldw, oldh)
		releasePages()
		prepare()
	}

	override fun onDetachedFromWindow() {
		releasePages()
		super.onDetachedFromWindow()
	}

	private fun releasePages() {
		tracking = false
		settling?.removeAllListeners()
		settling?.cancel()
		settling = null
		offset = 0f
		current?.clear()
		adjacent?.clear()
		adjacent = null
		artwork = null
		invalidate()
	}

	// Only the attached page and the neighbour actually revealed by a drag may own requests.
	private inner class Page(val index: Int) {
		private val member = members.getOrNull(index)
		private var request: Disposable? = null
		private var drawable: Drawable? = null
		private var titleCover: GroupCoverArtwork.TitleCover? = null
		var failedTitle: String? = null
			private set

		fun load() {
			val url = member?.displayCoverUrl?.takeIf { it.isNotBlank() } ?: return
			request = loader.enqueue(
				ImageRequest.Builder(context)
					.data(url)
					.mangaSourceExtra(MangaSource(member.source))
					.size(width, height)
					.scale(Scale.FILL)
					.target(
						onError = {
							failedTitle = member.displayTitle
							invalidate()
						},
						onSuccess = {
							val image = it.asDrawable(resources)
							val w = image.intrinsicWidth.coerceAtLeast(1)
							val h = image.intrinsicHeight.coerceAtLeast(1)
							val scale = max(width.toFloat() / w, height.toFloat() / h)
							val x = ((width - w * scale) / 2).roundToInt()
							val y = ((height - h * scale) / 2).roundToInt()
							image.setBounds(x, y, width - x, height - y)
							drawable = image
							titleCover = null
							invalidate()
						},
					)
					.build(),
			)
		}

		fun clear() {
			request?.dispose()
			request = null
			drawable = null
			titleCover = null
			failedTitle = null
		}

		fun draw(canvas: Canvas, art: GroupCoverArtwork, translation: Float) {
			canvas.withTranslation(translation, 0f) {
				clipRect(0, 0, this@GroupCoverPager.width, this@GroupCoverPager.height)
				val image = drawable
				when {
					member == null -> art.drawAll(this, artworkBottom)
					image != null -> image.draw(this)
					else -> {
						val title = titleCover ?: art.TitleCover(member.displayTitle, index).also { titleCover = it }
						title.draw(this, artworkBottom)
					}
				}
			}
		}
	}

	override fun onDraw(canvas: Canvas) {
		val art = artwork ?: return
		val x = -direction * offset * width
		current?.draw(canvas, art, x)
		if (offset != 0f) adjacent?.draw(canvas, art, x + direction * offset.sign * width)
		art.drawIndicator(canvas, activePage)
		val border = border ?: return
		border.color = art.accent(activePage)
		val inset = border.strokeWidth / 2
		canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius - inset, radius - inset, border)
	}

	private fun reveal(step: Int) {
		val start = current ?: return
		val index = (start.index + step + pageCount) % pageCount
		if (adjacent?.index == index) return
		adjacent?.clear()
		adjacent = Page(index).also { it.load() }
	}

	private fun settle(step: Int) {
		if (step != 0) reveal(step)
		val end = step.toFloat()
		val animator = ValueAnimator.ofFloat(offset, end)
		settling = animator
		animator.duration = (220 * abs(end - offset)).toLong()
		animator.interpolator = DecelerateInterpolator()
		animator.addUpdateListener {
			offset = it.animatedValue as Float
			invalidate()
		}
		animator.doOnEnd {
			if (step != 0) {
				current?.clear()
				current = adjacent
			} else {
				adjacent?.clear()
			}
			adjacent = null
			offset = 0f
			settling = null
			invalidate()
			if (step != 0) {
				describePage()
				sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
			}
		}
		animator.start()
	}

	private var tracking = false
	private var horizontal: Boolean? = null
	private var fling = 0
	private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
		override fun onDown(e: MotionEvent) = true
		override fun onSingleTapUp(e: MotionEvent): Boolean {
			if (!tracking) return false
			if (startedOnLabel) onAll() else performClick()
			return true
		}
		override fun onLongPress(e: MotionEvent) {
			if (tracking) performLongClick()
		}

		override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
			if (e1 == null || width == 0) return false
			val dx = e2.x - e1.x
			if (horizontal == null) {
				horizontal = abs(dx) > abs(e2.y - e1.y)
				if (horizontal == false) parent?.requestDisallowInterceptTouchEvent(false)
			}
			if (horizontal != true) return false
			offset = (-direction * dx / width).coerceIn(-1f, 1f)
			if (offset != 0f) reveal(offset.sign.toInt())
			invalidate()
			return true
		}

		override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
			if (abs(velocityX) > 400 * resources.displayMetrics.density) fling = -direction * velocityX.sign.toInt()
			return true
		}
	}).apply { setOnDoubleTapListener(null) }

	override fun onTouchEvent(event: MotionEvent): Boolean {
		if (event.actionMasked == MotionEvent.ACTION_DOWN) {
			if (current == null || !canSwipe()) return false
			settling?.end()
			startedOnLabel = groupCard?.hitsGroupLabel(event.x, event.y) == true
			tracking = true
			horizontal = null
			fling = 0
			// Same arbitration as NestedHorizontalScrollView inside a category ViewPager2.
			parent?.requestDisallowInterceptTouchEvent(true)
		}
		if (!tracking) return false
		gestures.onTouchEvent(event)
		if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
			tracking = false
			parent?.requestDisallowInterceptTouchEvent(false)
			if (horizontal == true) {
				val step = offset.sign.toInt()
				val commit = event.actionMasked == MotionEvent.ACTION_UP &&
					if (fling == 0) abs(offset) >= .5f else fling == step && abs(offset) >= .15f
				settle(if (commit) step else 0)
			}
		}
		return true
	}

	override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
		super.onInitializeAccessibilityEvent(event)
		if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
			event.itemCount = pageCount
			event.fromIndex = activePage
			event.toIndex = activePage
		}
	}

	override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
		super.onInitializeAccessibilityNodeInfo(info)
		groupCard?.let { card ->
			val member = members.getOrNull(activePage).takeIf { canSwipe() }
			val openGroup = context.getString(R.string.library_group_open, card.contentDescription)
			info.contentDescription = "${card.contentDescription}, $contentDescription"
			val action = if (member == null) openGroup else context.getString(R.string.library_group_open_member)
			info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, action))
			if (member != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.card_cover, openGroup))
		}
		if (pageCount > 1 && canSwipe()) {
			info.isScrollable = true
			info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
			info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
		}
	}

	override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
		R.id.card_cover -> groupCard?.performClick() == true
		AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> advance(1)
		AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> advance(-1)
		else -> super.performAccessibilityAction(action, arguments)
	}

	override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
		KeyEvent.KEYCODE_DPAD_LEFT -> advance(-direction)
		KeyEvent.KEYCODE_DPAD_RIGHT -> advance(direction)
		else -> super.onKeyDown(keyCode, event)
	}

	private fun advance(step: Int): Boolean {
		if (!isSettled || tracking || current == null || !canSwipe()) return false
		settle(step)
		return true
	}
}
