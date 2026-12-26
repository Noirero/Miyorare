package org.koitharu.kotatsu.list.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.StaticLayout
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.widgets.BadgeView
import org.koitharu.kotatsu.list.ui.model.ModernCoverReadingState
import org.koitharu.kotatsu.list.ui.model.ModernCoverState
import kotlin.math.max
import kotlin.math.roundToInt

/** Shared Modern cover presentation. The historic name is retained to avoid resource churn. */
class FavouriteCoverOverlayView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
	FrameLayout(context, attrs) {

	private val unread: FrameLayout
	private val number: BadgeView
	private val caughtUp: ImageView
	private val chapterCounter: LinearLayout
	private val counterIcon: ImageView
	private val counterNumber: BadgeView
	private val statuses: LinearLayout
	private val statusItems: List<ImageView>
	private val metadata: LinearLayout
	private val local: TextView
	private val language: TextView
	val titleView: TextView
	private val action: ImageView
	private var model: ModernCoverState? = null
	private var readClick: ((View) -> Unit)? = null
	private var styledRevision = -1L
	private var styledWidth = -1
	private var styledHeight = -1
	private var badgesChanged = true
	/** Debug-only trace hook enabled by the History A/B probe. */
	internal var debugTraceHistoryMeasure = false
	private val density get() = resources.displayMetrics.density

	init {
		inflate(context, R.layout.view_favourite_cover_overlays, this)
		unread = findViewById(R.id.cover_unread)
		number = findViewById(R.id.cover_unread_number)
		caughtUp = findViewById(R.id.cover_caught_up)
		chapterCounter = findViewById(R.id.cover_chapter_counter)
		counterIcon = findViewById(R.id.cover_counter_icon)
		counterNumber = findViewById(R.id.cover_legacy_counter)
		statuses = findViewById(R.id.cover_permanent_status)
		statusItems = listOf(R.id.cover_library, R.id.cover_downloaded, R.id.cover_pinned).map { findViewById<ImageView>(it) }
		metadata = findViewById(R.id.cover_metadata)
		local = findViewById(R.id.cover_local)
		language = findViewById(R.id.cover_language)
		titleView = findViewById(R.id.cover_title)
		action = findViewById(R.id.cover_continue)
		clipChildren = true
	}

	private var titlePaint: Paint? = null
	private var fadeEnd = -1f
	private var edgeDp = 0f
	private var reserveProgress = true
	internal val titlePanel = RectF()
	internal val titlePanelAlpha: Int get() = titlePaint?.alpha ?: 0

	/** Opt-in only for Normal Favourites book grids and their previews. */
	internal fun configureTitlePanel(percent: Int, edge: Float, hasProgress: Boolean) {
		if (titlePaint == null || edgeDp != edge) styledRevision = -1L
		if (reserveProgress != hasProgress) requestLayout()
		val paint = titlePaint ?: Paint(Paint.ANTI_ALIAS_FLAG).also { titlePaint = it }
		paint.alpha = (MiyorareAppearance.titleOpacity(percent) * 255f / 100f).roundToInt()
		edgeDp = edge
		reserveProgress = hasProgress
		invalidate()
	}

	override fun dispatchDraw(canvas: Canvas) {
		val paint = titlePaint
		if (paint != null && paint.alpha != 0 && !titlePanel.isEmpty) {
			// The border is a separate layer above the cover. Only the text needs its clearance.
			val r = MiyorareVisualTokens.RADIUS_COVER_DP * density
			val save = canvas.save()
			canvas.clipRect(titlePanel)
			canvas.drawRoundRect(0f, 0f, titlePanel.right, titlePanel.bottom, r, r, paint)
			canvas.restoreToCount(save)
		}
		super.dispatchDraw(canvas)
	}

	override fun onConfigurationChanged(newConfig: Configuration) {
		super.onConfigurationChanged(newConfig)
		styledRevision = -1L
		requestLayout()
	}

	fun bind(value: ModernCoverState, onReadClick: (View) -> Unit) {
		val previous = model
		if (previous == null) CoverOverlayAppearance.observe(context)
		readClick = onReadClick.takeIf { value.showContinueReading }
		isSelected = false
		if (previous == value && styledRevision == CoverOverlayAppearance.revision && !isLayoutRequested) return
		val titleChanged = previous?.title != value.title
		// Multiple binds can precede one exact measure. Keep pending badge work until that pass.
		badgesChanged = badgesChanged || previous == null || previous.readingState != value.readingState ||
			previous.unreadCount != value.unreadCount ||
			previous.useDarkReadingBadgeForeground != value.useDarkReadingBadgeForeground ||
			previous.isFavorite != value.isFavorite || previous.isSaved != value.isSaved ||
			previous.isPinned != value.isPinned || previous.isLocalSource != value.isLocalSource
		model = value
		contentDescription = null
		number.number = value.unreadCount ?: 0
		if (value.readingState == ModernCoverReadingState.PENDING) number.text = "…"
		counterNumber.number = value.legacyCounter
		titleView.text = value.title
		// place() stores fixed child dimensions. TextView can reflow the new text without
		// invalidating its measured height. Remeasure it in this bind's layout pass.
		if (titlePaint != null && titleChanged) titleView.forceLayout()
		language.text = value.languageLabel
		// Recycled views must not retain a listener, slot, selection transform or compacted visibility.
		(children + statuses.children + metadata.children + chapterCounter.children + sequenceOf(number, caughtUp)).forEach {
			it.translationX = 0f
			it.translationY = 0f
			it.scaleX = 1f
			it.scaleY = 1f
			it.alpha = 1f
			it.contentDescription = null
		}
		action.contentDescription = context.getString(R.string.favourites_show_continue_reading)
		action.setOnLongClickListener { (parent?.parent as? View)?.performLongClick() == true }
		resetVisibility(value)
		requestLayout()
	}

	private fun resetVisibility(value: ModernCoverState) {
		listOf(value.isFavorite, value.isSaved, value.isPinned).forEachIndexed { index, active ->
			statusItems[index].isVisible = active
		}
		statuses.isVisible = statusItems.any { it.isVisible }
		val hasReadingState = value.readingState != ModernCoverReadingState.NONE
		unread.isVisible = hasReadingState
		number.isVisible = value.readingState == ModernCoverReadingState.UNREAD ||
			value.readingState == ModernCoverReadingState.IN_PROGRESS ||
			value.readingState == ModernCoverReadingState.PENDING
		caughtUp.isVisible = value.readingState == ModernCoverReadingState.CAUGHT_UP
		chapterCounter.isVisible = value.legacyCounter > 0
		local.isVisible = value.isLocalSource
		language.isVisible = !value.languageLabel.isNullOrBlank()
		metadata.isVisible = local.isVisible || language.isVisible
		titleView.isVisible = value.isTitleOverCover && !value.isTitleHidden
		action.isVisible = value.showContinueReading
		action.setOnClickListener(if (value.showContinueReading) OnClickListener { readClick?.invoke(it) } else null)
		action.isClickable = value.showContinueReading
	}

	override fun setSelected(selected: Boolean) {
		if (isSelected == selected) return
		super.setSelected(selected)
		requestLayout()
	}

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		val w = MeasureSpec.getSize(widthMeasureSpec)
		// Only the cover parent's final exact pass owns height; neither wrap-content pass may grow it.
		val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else 0
		setMeasuredDimension(w, h)
		if (w <= 0 || h <= 0) return
		val value = model ?: return
		val tracing = BuildConfig.DEBUG && debugTraceHistoryMeasure && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q && android.os.Trace.isEnabled()
		if (tracing) android.os.Trace.beginSection("HistoryModernOverlayMeasure")
		try {
		val metrics = FavouriteCoverOverlayMetrics.resolve(w / density, h / density)
		fun px(dp: Float) = (dp * density).roundToInt()
		val panel = titlePaint != null
		val inset = if (panel) maxOf(px(metrics.inset), px(edgeDp + 1f)) else px(metrics.inset)
		val textInset = if (panel) maxOf(inset, px(edgeDp + 4f), px(9f)) else inset
		val titleWidth = (w - textInset * 2).coerceAtLeast(1)
		val titlePadding = if (panel) px(4f) else 0
		val gap = px(metrics.gap)
		val padding = px(metrics.padding)
		val radius = px(metrics.radius).toFloat()
		val innerWidth = (w - inset * 2).coerceAtLeast(0)
		// All Modern covers reserve the accepted 14dp Progress track plus its 4dp bottom inset.
		val bottom = if (reserveProgress) h - px(FavouriteCoverOverlayMetrics.PROGRESS_RESERVED_DP) - gap else h - textInset
		val metadataGap = gap + titlePadding
		val selectionSize = resources.getDimensionPixelSize(R.dimen.manga_status_ribbon_width)
		val top = inset + if (isSelected) selectionSize +
			resources.getDimensionPixelSize(R.dimen.library_indicator_spacing) else 0

		val restyle = styledRevision != CoverOverlayAppearance.revision || styledWidth != w || styledHeight != h
		if (restyle || badgesChanged) {
			val readingOutline = when (value.readingState) {
				ModernCoverReadingState.IN_PROGRESS -> R.color.cover_reading_in_progress_outline
				ModernCoverReadingState.CAUGHT_UP -> R.color.cover_caught_up_outline
				else -> R.color.favourite_cover_unread_outline
			}
			val readingFill = if (value.readingState == ModernCoverReadingState.IN_PROGRESS) {
				R.color.cover_reading_in_progress
			} else {
				R.color.favourite_cover_unread
			}
			if (restyle) {
				unread.background = shape(R.color.favourite_cover_protection, readingOutline, radius)
				unread.setPadding(padding, padding, padding, padding)
				number.backgroundTintList = null
				number.background = shape(readingFill, readingOutline, px(metrics.unreadSize) / 2f)
				number.setTextSize(TypedValue.COMPLEX_UNIT_SP, metrics.badgeSp)
				number.includeFontPadding = false
			} else {
				val stroke = max(1, density.roundToInt())
				(unread.background as GradientDrawable).setStroke(stroke, color(readingOutline))
				(number.background as GradientDrawable).apply {
					setStroke(stroke, color(readingOutline))
					setColor(color(readingFill))
				}
			}
			val readingBadgeForeground = if (value.useDarkReadingBadgeForeground) {
				color(R.color.cover_reading_badge_foreground)
			} else {
				Color.WHITE
			}
			number.setTextColor(if (value.readingState == ModernCoverReadingState.IN_PROGRESS) readingBadgeForeground else Color.WHITE)
			val diameter = maxOf(px(metrics.unreadSize), number.paint.measureText(number.text.toString()).roundToInt() + padding * 2,
				(number.paint.fontMetrics.descent - number.paint.fontMetrics.ascent).roundToInt() + padding * 2)
			(number.background as GradientDrawable).cornerRadius = diameter / 2f
			number.layoutParams = LayoutParams(diameter, diameter)
			if (restyle) {
				caughtUp.backgroundTintList = null
				caughtUp.background = shape(R.color.cover_caught_up, R.color.cover_caught_up_outline, diameter / 2f)
				caughtUp.setPadding(padding, padding, padding, padding)
			} else {
				(caughtUp.background as GradientDrawable).cornerRadius = diameter / 2f
			}
			caughtUp.imageTintList = ColorStateList.valueOf(readingBadgeForeground)
			caughtUp.layoutParams = LayoutParams(diameter, diameter)
			// Fit the real badge + visible status count before choosing horizontal/vertical packing.
			// For 3-digit unread counts the natural measured badge width, not the nominal
			// circle diameter, is the constraint. Do not reduce the clickable action target.
			val activeStatuses = statusItems.filter { it.isVisible }
			val compact = metrics.scale < 0.8f
			val statusGap = if (compact) px(minOf(metrics.gap, 1f)) else gap
			val horizontalStatusPadding = if (compact) px(minOf(metrics.padding, 1f)) else padding
			// Outer unread width includes frame padding; otherwise rounded icon tiles can
			// overflow by a pixel and force a second row on 5-column compact covers.
			val leadingWidth = if (value.readingState == ModernCoverReadingState.NONE) 0f
				else (diameter + padding * 2) / density
			val fittedStatusSize = px(metrics.fittedStatusSize(innerWidth / density, leadingWidth, activeStatuses.size))
			// dp-fit can round each of three tiles up independently. Reserve real pixel
			// widths for the unread frame, between-group gap and all status spacing.
			val statusSize = if (compact && value.readingState != ModernCoverReadingState.NONE &&
				activeStatuses.size > 1) {
				val remainingPx = innerWidth - (diameter + padding * 2) - gap -
					horizontalStatusPadding * 2 - statusGap * (activeStatuses.size - 1)
				minOf(fittedStatusSize, (remainingPx / activeStatuses.size).coerceAtLeast(px(12f)))
			} else fittedStatusSize
			val counterIconSize = (statusSize * 0.7f).roundToInt()
			counterIcon.layoutParams = LinearLayout.LayoutParams(counterIconSize, counterIconSize).apply { marginEnd = gap }
			if (restyle) {
				// The rectangular chapter shield stays distinct from the circular reading badge.
				chapterCounter.background = shape(R.color.favourite_cover_protection, R.color.favourite_cover_outline, radius)
				chapterCounter.setPadding(padding * 2, padding, padding * 2, padding)
				counterIcon.imageTintList = ColorStateList.valueOf(Color.WHITE)
				counterNumber.backgroundTintList = null
				counterNumber.background = null
				counterNumber.setTextColor(Color.WHITE)
				counterNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, metrics.badgeSp)
				counterNumber.includeFontPadding = false
				counterNumber.setPadding(0, 0, 0, 0)
				statuses.background = shape(R.color.favourite_cover_protection, R.color.favourite_cover_outline, radius)
				statuses.setPadding(horizontalStatusPadding, padding, horizontalStatusPadding, padding)
			}
			statuses.orientation = if (activeStatuses.size * statusSize +
				max(0, activeStatuses.size - 1) * statusGap + horizontalStatusPadding * 2 <= innerWidth) {
				LinearLayout.HORIZONTAL
			} else LinearLayout.VERTICAL
			statusItems.forEachIndexed { index, icon ->
				if (restyle) {
					icon.imageTintList = ColorStateList.valueOf(if (index == 2) color(R.color.favourite_cover_pin) else Color.WHITE)
					icon.background = shape(R.color.favourite_cover_item, R.color.favourite_cover_outline, radius * 0.7f)
					val iconPadding = px(if (metrics.scale < 0.8f) 2f * metrics.scale else 3f * metrics.scale)
					icon.setPadding(iconPadding, iconPadding, iconPadding, iconPadding)
				}
				icon.layoutParams = LinearLayout.LayoutParams(statusSize, statusSize).apply {
					if (icon.isVisible && icon !== activeStatuses.firstOrNull()) {
						if (statuses.orientation == LinearLayout.HORIZONTAL) leftMargin = statusGap else topMargin = gap
					}
				}
			}
			language.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
				if (local.isVisible) marginStart = gap
			}
			badgesChanged = false
		}
		if (restyle) {
			metadata.background = shape(R.color.favourite_cover_protection, R.color.favourite_cover_action_outline, radius)
			metadata.setPadding(padding, padding, padding, padding)
			listOf(local, language).forEach { badge ->
				badge.setTextColor(Color.WHITE)
				badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, metrics.metadataSp)
				badge.includeFontPadding = false
				badge.setPadding(padding * 2, padding, padding * 2, padding)
				badge.background = if (badge === local) shape(R.color.favourite_cover_local, R.color.favourite_cover_local_outline, radius * 0.7f)
					else shape(R.color.favourite_cover_item, R.color.favourite_cover_outline, radius * 0.7f)
				if (badge === local) badge.layoutParams = LinearLayout.LayoutParams(-2, -2)
			}
			titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, metrics.titleSp)
			titleView.setTextColor(Color.WHITE)
			titleView.setLineSpacing(0f, 0.96f)
		}
		measureNatural(statuses, innerWidth)
		var showStatuses = statusItems.any { it.isVisible }
		var showTitle = value.isTitleOverCover && !value.isTitleHidden
		val naturalTitle = StaticLayout.Builder.obtain(value.title, 0, value.title.length, titleView.paint, titleWidth)
			.setIncludePad(false).setLineSpacing(0f, 0.96f).setMaxLines(2).build()
		val titleLines = if (naturalTitle.height > bottom ||
			(showStatuses && top + statuses.measuredHeight + gap > bottom - naturalTitle.height)) 1 else 2
		if (titleView.maxLines != titleLines) titleView.maxLines = titleLines
		measureNatural(titleView, titleWidth)
		if (titleView.measuredHeight > bottom) showTitle = false
		var titleTop = bottom - if (showTitle) titleView.measuredHeight else 0
		var topLimit = titleTop - gap
		// Compact cards can be shorter than a title + reading badge + permanent statuses.
		// Preserve the status information before the optional over-cover title, rather than
		// silently dropping unread/bookmark/download indicators just to keep two title lines.
		// The full title remains available via the existing tooltip/accessibility description.
		measureNatural(unread, w)
		if (metrics.scale < 0.8f && showTitle) {
			val statusesPresent = statusItems.any { it.isVisible }
			val hasUnread = value.readingState != ModernCoverReadingState.NONE
			val bothOnTop = !statusesPresent || !hasUnread ||
				unread.measuredWidth + statuses.measuredWidth + gap <= innerWidth
			val requiredTopHeight = when {
				!statusesPresent && !hasUnread -> 0
				!statusesPresent -> unread.measuredHeight
				!hasUnread -> statuses.measuredHeight
				bothOnTop -> maxOf(unread.measuredHeight, statuses.measuredHeight)
				else -> statuses.measuredHeight + gap + unread.measuredHeight
			}
			// In compact covers the title yields to status information even if it is
			// physically impossible to show *every* indicator. Previous logic kept the
			// title precisely when the badges needed its space, hiding all indicators.
			if (top + requiredTopHeight + gap > titleTop) {
				showTitle = false
				titleTop = bottom
				// Reserved 18dp progress zone begins here. No second padding is needed
				// between an omitted title and the progress boundary.
				topLimit = h - px(FavouriteCoverOverlayMetrics.PROGRESS_RESERVED_DP)
			}
		}
		if (statuses.measuredHeight + top > topLimit || statuses.measuredWidth > innerWidth) showStatuses = false
		place(statuses, w - inset - statuses.measuredWidth, top)
		var usedTop = if (showStatuses) top + statuses.measuredHeight else if (isSelected) top else inset
		measureNatural(unread, w)
		val unreadTop = when {
			showStatuses && unread.measuredWidth + statuses.measuredWidth + gap > innerWidth -> usedTop + gap
			isSelected && unread.measuredWidth + selectionSize + gap > innerWidth -> top
			else -> inset
		}
		val showUnread = value.readingState != ModernCoverReadingState.NONE &&
			unread.measuredWidth <= innerWidth && unreadTop + unread.measuredHeight <= topLimit
		place(unread, inset, unreadTop)
		if (showUnread) usedTop = max(usedTop, unreadTop + unread.measuredHeight)
		measureNatural(chapterCounter, w)
		val counterTop = when {
			showUnread -> usedTop + gap
			showStatuses && chapterCounter.measuredWidth + statuses.measuredWidth + gap > innerWidth -> usedTop + gap
			isSelected && chapterCounter.measuredWidth + selectionSize + gap > innerWidth -> top
			else -> inset
		}
		val showCounter = value.legacyCounter > 0 && chapterCounter.measuredWidth <= innerWidth &&
			counterTop + chapterCounter.measuredHeight <= topLimit
		place(chapterCounter, inset, counterTop)
		if (showCounter) usedTop = max(usedTop, counterTop + chapterCounter.measuredHeight)

		// Metadata precedes the action in compaction priority. Measure even a previously GONE group.
		measureNatural(metadata, w)
		val showMetadata = (value.isLocalSource || !value.languageLabel.isNullOrBlank()) &&
			metadata.measuredWidth <= innerWidth && (usedTop + gap <= titleTop - metadataGap - metadata.measuredHeight ||
				// Legacy LOCAL fallback ignores usedTop; on compact cards it could overlap
				// unread/status chrome after the title yields its slot to those indicators.
				(metrics.scale >= 0.8f && value.isLocalSource && !showTitle &&
					metadata.measuredHeight + inset <= titleTop))
		val target = px(FavouriteCoverOverlayMetrics.ACTION_TOUCH_DP)
		if (restyle) {
			val circleInset = ((target - px(metrics.actionSize)) / 2).coerceAtLeast(0)
			action.backgroundTintList = null
			action.background = InsetDrawable(shape(R.color.favourite_cover_action, R.color.favourite_cover_action_outline, target / 2f), circleInset)
			action.imageTintList = ColorStateList.valueOf(Color.WHITE)
			// ic_play already contains optical insets; the glyph follows the blue circle's size.
			action.setPadding(circleInset, circleInset, circleInset, circleInset)
			styledRevision = CoverOverlayAppearance.revision
			styledWidth = w
			styledHeight = h
		}
		action.measure(exact(target), exact(target))
		val textWidthBesideAction = innerWidth - target - gap - (textInset - inset)
		var showAction = value.showContinueReading && target <= innerWidth && usedTop + gap <= bottom - target &&
			(!showTitle || textWidthBesideAction >= px(FavouriteCoverOverlayMetrics.MIN_ACTION_TEXT_WIDTH_DP)) &&
			(!showMetadata || metadata.measuredWidth <= textWidthBesideAction)
		if (showAction && showTitle) {
			measureNatural(titleView, textWidthBesideAction)
			val candidateTop = bottom - titleView.measuredHeight
			val contentTop = candidateTop - if (showMetadata) metadataGap + metadata.measuredHeight else titlePadding
			if (usedTop + gap > contentTop) {
				showAction = false
				measureNatural(titleView, titleWidth)
			} else titleTop = candidateTop
		}
		// Apply final visibility once; temporary visibility toggles during measure can cause layout loops.
		titleView.isVisible = showTitle
		statuses.isVisible = showStatuses
		unread.isVisible = showUnread
		chapterCounter.isVisible = showCounter
		metadata.isVisible = showMetadata
		action.isVisible = showAction
		action.setOnClickListener(if (showAction) OnClickListener { readClick?.invoke(it) } else null)
		action.isClickable = showAction
		place(titleView, textInset, titleTop)
		place(metadata, inset, titleTop - metadataGap - metadata.measuredHeight)
		place(action, w - inset - target, bottom - target)
		updateAccessibility(value)
		} finally {
			if (tracing) android.os.Trace.endSection()
		}
	}

	private fun updateAccessibility(value: ModernCoverState) {
		val permanent = listOfNotNull(
			context.getString(R.string.in_library).takeIf { value.isFavorite },
			context.getString(R.string.favourites_show_downloaded).takeIf { value.isSaved },
			context.getString(R.string.pin).takeIf { value.isPinned },
		).joinToString(", ")
		statuses.contentDescription = permanent.ifEmpty { null }
		val readingText = when (value.readingState) {
			ModernCoverReadingState.CAUGHT_UP -> context.getString(R.string.done)
			ModernCoverReadingState.UNREAD,
			ModernCoverReadingState.IN_PROGRESS,
			-> "${context.getString(R.string.unread)}: ${value.unreadCount ?: 0}"
			ModernCoverReadingState.PENDING -> context.getString(R.string.loading_)
			ModernCoverReadingState.NONE -> null
		}
		unread.contentDescription = readingText
		val counterText = "${context.getString(R.string.chapters)}: ${value.legacyCounter}"
		chapterCounter.contentDescription = counterText.takeIf { value.legacyCounter > 0 }
		val omitted = listOfNotNull(
			permanent.takeIf { !statuses.isVisible && it.isNotEmpty() },
			readingText.takeIf { !unread.isVisible },
			counterText.takeIf { !chapterCounter.isVisible && value.legacyCounter > 0 },
			"LOCAL".takeIf { !metadata.isVisible && value.isLocalSource },
			value.languageLabel.takeIf { !metadata.isVisible || !language.isVisible },
		)
		titleView.contentDescription = (listOf(value.title) + omitted).joinToString(", ")
		contentDescription = titleView.contentDescription.takeIf { !titleView.isVisible }
		importantForAccessibility = if (titleView.isVisible) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_YES
	}

	/** Selection retains its fill/outline even when its extra marker cannot fit above the title. */
	fun canShowSelectionMarker(): Boolean {
		if (isLayoutRequested) return false
		val markerBottom = resources.getDimensionPixelSize(R.dimen.card_indicator_offset) +
			resources.getDimensionPixelSize(R.dimen.manga_status_ribbon_width)
		return markerBottom <= height - (FavouriteCoverOverlayMetrics.PROGRESS_RESERVED_DP * density).roundToInt() &&
			(!titleView.isVisible || markerBottom < titleView.top)
	}

	private fun measureNatural(view: View, maxWidth: Int) {
		view.measure(MeasureSpec.makeMeasureSpec(maxWidth.coerceAtLeast(0), MeasureSpec.AT_MOST),
			MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
	}

	private fun place(view: View, left: Int, top: Int) {
		val x = left.coerceAtLeast(0)
		val y = top.coerceAtLeast(0)
		val old = view.layoutParams as LayoutParams
		if (old.width != view.measuredWidth || old.height != view.measuredHeight || old.leftMargin != x || old.topMargin != y) {
			view.layoutParams = LayoutParams(view.measuredWidth, view.measuredHeight).apply {
				leftMargin = x
				topMargin = y
			}
		}
	}

	override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
		children.forEach { child ->
			val params = child.layoutParams as LayoutParams
			val w = if (child.isVisible) child.measuredWidth else 0
			val h = if (child.isVisible) child.measuredHeight else 0
			child.layout(params.leftMargin, params.topMargin, params.leftMargin + w, params.topMargin + h)
		}
		val paint = titlePaint ?: return
		if (!titleView.isVisible || width == 0 || height == 0) {
			titlePanel.setEmpty()
			return
		}

		// Reach the slider's maximum at the first line. Limit the fade above it on compact cards.
		val end = titleView.top.coerceAtLeast(1).toFloat()
		val fade = minOf(height * 0.18f, height * 0.08f + titleView.height * 0.6f)
		val start = (end - fade).coerceAtLeast(0f)
		if (titlePanel.isEmpty || titlePanel.top != start || fadeEnd != end) {
			// Ease both ends of the transition. Opacity changes only modulate the cached shader.
			paint.shader = LinearGradient(
				0f, start, 0f, end,
				intArrayOf(Color.TRANSPARENT, 0x24000000, 0x80000000.toInt(), 0xdc000000.toInt(), Color.BLACK),
				null, Shader.TileMode.CLAMP,
			)
			fadeEnd = end
		}
		titlePanel.set(0f, start, width.toFloat(), height.toFloat())
	}

	private fun exact(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
	private fun color(id: Int) = ContextCompat.getColor(context, id)
	private fun shape(fill: Int, outline: Int, radius: Float) = GradientDrawable().apply {
		setColor(color(fill))
		cornerRadius = radius
		setStroke(max(1, density.roundToInt()), color(outline))
	}
}
