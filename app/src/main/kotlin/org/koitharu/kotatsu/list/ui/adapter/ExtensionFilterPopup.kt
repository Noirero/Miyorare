package org.koitharu.kotatsu.list.ui.adapter

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.radiobutton.MaterialRadioButton
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.MiyorareViewPalette
import org.koitharu.kotatsu.core.ui.choiceTints
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isExternalSource
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.ui.createMiyorareOverlayBackground
import org.koitharu.kotatsu.core.ui.image.FaviconView
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.getThemeResId
import org.koitharu.kotatsu.core.util.ext.resolveDp
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.ui.model.ExtensionFilter
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import kotlin.math.ceil
import com.google.android.material.R as materialR
import androidx.appcompat.R as appcompatR

internal object ExtensionFilterPopup {

	fun show(
		anchor: View,
		filter: ExtensionFilter,
		listener: QuickFilterClickListener,
	): PopupWindow {
		val context = anchor.context
		val modernPalette = context.miyorareViewPaletteFromPreferences(filter.privateFavourites)
		val popupWidth = resolvePopupWidth(context, filter)
		val rows = ArrayList<Row>(filter.options.size)
		val selectedSourceNames = filter.selectedOptions.mapTo(HashSet()) { it.mangaSource.name }
		val resetButton = createResetButton(context, modernPalette)
		lateinit var popupWindow: PopupWindow
		var selectedProgress: ListFilterOption? = filter.readingProgress
		var selectedPublicationState: ListFilterOption? = filter.publicationState
		var selectedDownloadStatus: ListFilterOption? = filter.downloadStatus
		var selectedGroup: ListFilterOption? = filter.group
		var groupChoices: ChoiceGroup? = null
		var progressGroup: ChoiceGroup? = null
		var publicationGroup: ChoiceGroup? = null
		var downloadStatusGroup: ChoiceGroup? = null
		var allSourcesRow: MaterialRadioButton? = null

		fun updateResetState() {
			val isEnabled = if (filter.isAdvanced) {
				selectedProgress != null || selectedPublicationState != null || selectedDownloadStatus != null ||
					selectedGroup != null || selectedSourceNames.isNotEmpty()
			} else {
				selectedSourceNames.isNotEmpty()
			}
			updateResetButton(resetButton, isEnabled)
		}

		val content = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			layoutParams = ViewGroup.LayoutParams(popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
			if (modernPalette != null) {
				if (filter.privateFavourites) {
					background = GradientDrawable().apply {
						setColor(modernPalette.surfaceContainerHigh)
						cornerRadius = context.resources.resolveDp(28).toFloat()
					}
				} else {
					background = context.createMiyorareOverlayBackground(radiusDp = 28f)
				}
				setPadding(context.resources.resolveDp(6), context.resources.resolveDp(6), context.resources.resolveDp(6), context.resources.resolveDp(6))
			}
			addView(
				createHeader(context, if (filter.isAdvanced) R.string.favorites_filter else R.string.extension_filters, modernPalette),
				LinearLayout.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			)

			if (filter.isAdvanced) {
				addView(createSectionHeader(context, R.string.favorites_reading_progress, modernPalette))
				progressGroup = addChoiceRows(
					context = context,
					palette = modernPalette,
					selected = filter.readingProgress,
					options = ListFilterOption.ReadingProgress.entries.toList(),
					onSelection = { option ->
						listener.onFilterOptionsCleared(ListFilterOption.ReadingProgress.entries.toList())
						if (option != null) listener.onFilterOptionChanged(option, true)
						selectedProgress = option
						updateResetState()
					},
				)

				if (filter.isDownloadStatusAvailable) {
					addView(createSectionHeader(context, R.string.favorites_download_status, modernPalette))
					val downloadOptions = listOf(ListFilterOption.Downloaded, ListFilterOption.NOT_DOWNLOADED)
					downloadStatusGroup = addChoiceRows(
						context = context,
						palette = modernPalette,
						selected = filter.downloadStatus,
						options = downloadOptions,
						titleResId = { option ->
							if (option == ListFilterOption.Downloaded) R.string.favorites_downloaded else option.titleResId
						},
						onSelection = { option ->
							listener.onFilterOptionsCleared(downloadOptions)
							if (option != null) listener.onFilterOptionChanged(option, true)
							selectedDownloadStatus = option
							updateResetState()
						},
					)
				}

				addView(createSectionHeader(context, R.string.favorites_publication_status, modernPalette))
				val stateOptions = ListFilterOption.State.CYCLE.map { ListFilterOption.State(it) }
				publicationGroup = addChoiceRows(
					context = context,
					palette = modernPalette,
					selected = filter.publicationState,
					options = stateOptions,
					onSelection = { option ->
						listener.onFilterOptionsCleared(stateOptions)
						if (option != null) listener.onFilterOptionChanged(option, true)
						selectedPublicationState = option
						updateResetState()
					},
				)
				addView(createSectionHeader(context, R.string.favorites_group, modernPalette))
				groupChoices = addChoiceRows(
					context = context,
					palette = modernPalette,
					selected = filter.group,
					options = ListFilterOption.Group.entries,
					onSelection = { option ->
						if (option == null) listener.onFilterOptionsCleared(ListFilterOption.Group.entries)
						else listener.onFilterOptionChanged(option, true)
						selectedGroup = option
						updateResetState()
					},
				)
				addView(createSectionHeader(context, R.string.favorites_source, modernPalette))
			}
			if (filter.options.isNotEmpty() || filter.selectedOptions.isNotEmpty()) {
				if (filter.isAdvanced) {
					allSourcesRow = createChoiceRow(context, modernPalette, R.string.favorites_all, selectedSourceNames.isEmpty()) {
						selectedSourceNames.clear()
						rows.forEach { it.checkBox.isChecked = false }
						listener.onFilterOptionsCleared(filter.options + filter.selectedOptions)
						allSourcesRow?.isChecked = true
						updateResetState()
					}
					addView(allSourcesRow)
				}
				for (option in filter.options) {
					val row = createRow(
						context = context,
						palette = modernPalette,
						option = option,
						selectedSourceNames = selectedSourceNames,
						listener = listener,
						onSelectionChanged = {
							allSourcesRow?.isChecked = selectedSourceNames.isEmpty()
							updateResetState()
						},
					)
					rows += row.binding
					addView(row.view, LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
				}
			} else if (filter.isAdvanced) {
				addView(createUnavailableSourcesRow(context, modernPalette))
			}

			addView(
				resetButton,
				LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
					topMargin = context.resources.resolveDp(8)
					bottomMargin = context.resources.resolveDp(12)
					marginStart = context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal)
					marginEnd = context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal)
				},
			)
		}

		resetButton.setOnClickListener {
			val allOptions = buildList<ListFilterOption> {
				addAll(filter.options)
				addAll(filter.selectedOptions)
				if (filter.isAdvanced) {
					addAll(ListFilterOption.ReadingProgress.entries)
					addAll(ListFilterOption.Group.entries)
					if (filter.isDownloadStatusAvailable) {
						add(ListFilterOption.Downloaded)
						add(ListFilterOption.NOT_DOWNLOADED)
					}
					addAll(ListFilterOption.State.CYCLE.map { ListFilterOption.State(it) })
				}
			}
			listener.onFilterOptionsCleared(allOptions)
			if (filter.isAdvanced) {
				selectedProgress = null
				selectedPublicationState = null
				selectedDownloadStatus = null
				selectedGroup = null
				groupChoices?.select(null)
				selectedSourceNames.clear()
				progressGroup?.select(null)
				downloadStatusGroup?.select(null)
				publicationGroup?.select(null)
				rows.forEach { it.checkBox.isChecked = false }
				allSourcesRow?.isChecked = true
				updateResetState()
			} else {
				popupWindow.dismiss()
			}
		}
		updateResetState()

		val scrollView = MaxHeightScrollView(context).apply {
			maxHeight = context.resources.resolveDp(520)
			addView(content, ViewGroup.LayoutParams(popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
			isFillViewport = false
			clipToPadding = false
		}
		popupWindow = PopupWindow(scrollView, popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
			setBackgroundDrawable(
				if (modernPalette != null) ColorDrawable(Color.TRANSPARENT)
				else ContextCompat.getDrawable(context, R.drawable.m3_menu_background),
			)
			isOutsideTouchable = true
			elevation = if (modernPalette != null) 0f else context.resources.resolveDp(8).toFloat()
			showAsDropDown(anchor, 0, context.resources.resolveDp(4), Gravity.NO_GRAVITY)
		}
		return popupWindow
	}

	private fun LinearLayout.addChoiceRows(
		context: Context,
		palette: MiyorareViewPalette?,
		selected: ListFilterOption?,
		options: List<ListFilterOption>,
		titleResId: (ListFilterOption) -> Int = { it.titleResId },
		onSelection: (ListFilterOption?) -> Unit,
	): ChoiceGroup {
		val group = ChoiceGroup()
		fun addChoice(option: ListFilterOption?, @StringRes titleResId: Int) {
			val row = createChoiceRow(context, palette, titleResId, selected == option) {
				group.select(option)
				onSelection(option)
			}
			group.rows += option to row
			addView(row)
		}
		addChoice(null, R.string.favorites_all)
		for (option in options) {
			addChoice(option, titleResId(option))
		}
		return group
	}

	private fun createChoiceRow(
		context: Context,
		palette: MiyorareViewPalette?,
		@StringRes titleResId: Int,
		isChecked: Boolean,
		onClick: () -> Unit,
	): MaterialRadioButton = MaterialRadioButton(context).apply {
		setText(titleResId)
		this.isChecked = isChecked
		minimumHeight = context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_min_height)
		setPadding(
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal),
			0,
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal),
			0,
		)
		if (palette != null) {
			setTextColor(palette.onSurface)
			buttonTintList = ColorStateList(
				arrayOf(
					intArrayOf(android.R.attr.state_checked),
					intArrayOf(),
				),
				intArrayOf(palette.primary, palette.onSurfaceVariant),
			)
			background = ColorDrawable(Color.TRANSPARENT)
		}
		setOnClickListener { onClick() }
	}

	private fun createUnavailableSourcesRow(context: Context, palette: MiyorareViewPalette?): View = TextView(context).apply {
		setText(R.string.favorites_no_sources)
		palette?.let { setTextColor(it.onSurfaceVariant) }
		setPadding(
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal),
			context.resources.resolveDp(8),
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal),
			context.resources.resolveDp(12),
		)
	}

	private fun createHeader(context: Context, @StringRes titleResId: Int, palette: MiyorareViewPalette?): View = TextView(context).apply {
		setText(titleResId)
		setTextAppearanceAttr(materialR.attr.textAppearanceTitleMedium)
		setTextColor(palette?.onSurface ?: context.getThemeColor(android.R.attr.textColorPrimary, currentTextColor))
		gravity = Gravity.CENTER_VERTICAL
		minimumHeight = context.resources.resolveDp(48)
		setPadding(
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal), 0,
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal), 0,
		)
	}

	private fun createSectionHeader(context: Context, @StringRes titleResId: Int, palette: MiyorareViewPalette?): View = TextView(context).apply {
		setText(titleResId)
		setTextAppearanceAttr(materialR.attr.textAppearanceLabelLarge)
		setTextColor(palette?.primary ?: context.getThemeColor(android.R.attr.textColorSecondary, currentTextColor))
		setPadding(
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal),
			context.resources.resolveDp(10),
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal),
			context.resources.resolveDp(4),
		)
	}

	private fun createResetButton(context: Context, palette: MiyorareViewPalette?): MaterialButton =
		MaterialButton(context, null, materialR.attr.materialButtonTonalStyle).apply {
			setText(R.string.reset)
			gravity = Gravity.CENTER
			minimumHeight = context.resources.resolveDp(48)
			minimumWidth = context.resources.getDimensionPixelSize(R.dimen.menu_popup_min_width)
			if (palette != null) {
				backgroundTintList = ColorStateList.valueOf(palette.selectedSurface)
				rippleColor = ColorStateList.valueOf(palette.borderHighlight)
				setTextColor(palette.onSurface)
				strokeColor = ColorStateList.valueOf(palette.borderHighlight)
				strokeWidth = context.resources.resolveDp(1)
				cornerRadius = context.resources.resolveDp(18)
			}
		}

	private fun createRow(
		context: Context,
		palette: MiyorareViewPalette?,
		option: ListFilterOption.Source,
		selectedSourceNames: MutableSet<String>,
		listener: QuickFilterClickListener,
		onSelectionChanged: () -> Unit,
	): RowView {
		val row = LinearLayout(context).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_min_height)
			minimumWidth = context.resources.getDimensionPixelSize(R.dimen.menu_popup_min_width)
			setPadding(
				context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal), 0,
				context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal), 0,
			)
			background = ContextCompat.getDrawable(context, R.drawable.extension_filter_row_selector)
		}
		val icon = FaviconView(context).apply {
			applyExternalSourceStyle(option.mangaSource.isExternalSource())
			setImageAsync(option.mangaSource)
		}
		val title = TextView(context).apply {
			text = option.getMenuTitle(context)
			setTextAppearanceAttr(appcompatR.attr.textAppearanceLargePopupMenu)
			palette?.let { setTextColor(it.onSurface) }
			isSingleLine = true
			ellipsize = TextUtils.TruncateAt.END
			maxWidth = context.resources.displayMetrics.widthPixels - context.resources.resolveDp(144)
		}
		val checkBox = MaterialCheckBox(context).apply {
			if (palette != null) {
				buttonTintList = choiceTints(palette.primary, palette.onSurfaceVariant, palette.onSurface)
				buttonIconTintList = choiceTints(palette.onPrimary, palette.onPrimary, palette.surface)
			}
			isClickable = false
			isFocusable = false
			isChecked = option.mangaSource.name in selectedSourceNames
			minimumWidth = 0
			minimumHeight = 0
			gravity = Gravity.CENTER
			setPadding(0, 0, 0, 0)
			background = null
		}
		row.addView(icon, LinearLayout.LayoutParams(
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_icon_size),
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_icon_size),
		).apply { marginEnd = context.resources.getDimensionPixelSize(R.dimen.menu_icon_text_spacing_extra) })
		row.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
			marginEnd = context.resources.resolveDp(8)
		})
		row.addView(checkBox, LinearLayout.LayoutParams(
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_icon_size),
			context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_min_height),
		))
		val rowBinding = Row(checkBox)
		row.setOnClickListener {
			val checked = !checkBox.isChecked
			checkBox.isChecked = checked
			if (checked) selectedSourceNames += option.mangaSource.name else selectedSourceNames -= option.mangaSource.name
			listener.onFilterOptionChanged(option, checked)
			onSelectionChanged()
		}
		return RowView(row, rowBinding)
	}

	private fun resolvePopupWidth(context: Context, filter: ExtensionFilter): Int {
		val horizontalPadding = context.resources.getDimensionPixelSize(R.dimen.menu_popup_item_padding_horizontal)
		val iconSize = context.resources.getDimensionPixelSize(R.dimen.menu_popup_icon_size)
		val iconTextGap = context.resources.getDimensionPixelSize(R.dimen.menu_icon_text_spacing_extra)
		val textCheckGap = context.resources.resolveDp(8)
		val menuMinWidth = context.resources.getDimensionPixelSize(R.dimen.menu_popup_min_width)
		val maxAvailableWidth = context.resources.displayMetrics.widthPixels - context.resources.resolveDp(32)
		val widestSourceWidth = filter.options.maxOfOrNull {
			context.measureTextWidth(it.getMenuTitle(context), appcompatR.attr.textAppearanceLargePopupMenu)
		} ?: 0
		val sourceRowWidth = horizontalPadding + iconSize + iconTextGap + widestSourceWidth + textCheckGap + iconSize + horizontalPadding
		val headerRes = if (filter.isAdvanced) R.string.favorites_filter else R.string.extension_filters
		val headerWidth = horizontalPadding + context.measureTextWidth(
			context.getString(headerRes), materialR.attr.textAppearanceTitleMedium,
		) + horizontalPadding
		val advancedWidth = if (filter.isAdvanced) context.resources.resolveDp(280) else 0
		return maxOf(menuMinWidth, sourceRowWidth, headerWidth, advancedWidth).coerceAtMost(maxAvailableWidth)
	}

	private fun updateResetButton(resetButton: MaterialButton, isEnabled: Boolean) {
		resetButton.isEnabled = isEnabled
	}

	private fun ListFilterOption.Source.getMenuTitle(context: Context): String = when (val source = mangaSource.unwrap()) {
		is MihonMangaSource -> if (source.hasLanguageSuffix) {
			"${source.displayName} (${source.languageDisplayName})"
		} else source.displayName
		else -> mangaSource.getTitle(context)
	}

	private fun Context.measureTextWidth(text: CharSequence, @AttrRes textAppearanceAttr: Int): Int {
		val textView = TextView(this)
		textView.setTextAppearanceAttr(textAppearanceAttr)
		return ceil(textView.paint.measureText(text, 0, text.length)).toInt()
	}

	private fun TextView.setTextAppearanceAttr(@AttrRes attr: Int) {
		val style = context.getThemeResId(attr, 0)
		if (style != 0) setTextAppearance(style)
	}

	private class MaxHeightScrollView(context: Context) : ScrollView(context) {
		var maxHeight = 0
		override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
			val resolvedHeight = if (maxHeight > 0) MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST) else heightMeasureSpec
			super.onMeasure(widthMeasureSpec, resolvedHeight)
		}
	}

	private class ChoiceGroup {
		val rows = ArrayList<Pair<ListFilterOption?, MaterialRadioButton>>()

		fun select(option: ListFilterOption?) {
			for ((value, button) in rows) {
				button.isChecked = value == option
			}
		}
	}

	private data class Row(val checkBox: MaterialCheckBox)
	private data class RowView(val view: View, val binding: Row)
}
