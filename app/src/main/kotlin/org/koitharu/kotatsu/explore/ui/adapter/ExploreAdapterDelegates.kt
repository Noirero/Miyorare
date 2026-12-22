package org.koitharu.kotatsu.explore.ui.adapter

import android.content.Context
import androidx.appcompat.widget.PopupMenu
import org.koitharu.kotatsu.core.ui.actionText
import org.koitharu.kotatsu.core.ui.applyAccentIcon
import org.koitharu.kotatsu.core.ui.applyActionColors
import org.koitharu.kotatsu.core.ui.controlTint
import org.koitharu.kotatsu.core.ui.normalChoicePalette
import org.koitharu.kotatsu.explore.ui.exploreIcon
import org.koitharu.kotatsu.explore.ui.exploreLabel
import org.koitharu.kotatsu.explore.ui.usesGrid
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.carousel.CarouselLayoutManager
import com.google.android.material.carousel.MultiBrowseCarouselStrategy
import com.google.android.material.color.MaterialColors
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isExternalSource
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.core.ui.MiyorareViewPalette
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.list.AdapterDelegateClickListenerAdapter
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.ui.explicitPrivateViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.drawableStart
import org.koitharu.kotatsu.core.util.ext.setTooltipCompat
import org.koitharu.kotatsu.databinding.ItemExploreButtonsBinding
import org.koitharu.kotatsu.databinding.ItemExploreSourceFiltersBinding
import org.koitharu.kotatsu.databinding.ItemExploreSourceGridBinding
import org.koitharu.kotatsu.databinding.ItemExploreSourceListBinding
import org.koitharu.kotatsu.databinding.ItemExploreSuggestionsHeaderBinding
import org.koitharu.kotatsu.databinding.ItemMangaCarouselBinding
import org.koitharu.kotatsu.databinding.ItemRecommendationBinding
import org.koitharu.kotatsu.explore.ui.model.ExploreButtons
import org.koitharu.kotatsu.explore.ui.model.MangaSourceItem
import org.koitharu.kotatsu.explore.ui.model.RecommendationsItem
import org.koitharu.kotatsu.extensions.runtime.getExternalExtensionLanguageDisplayName
import org.koitharu.kotatsu.extensions.runtime.getExternalExtensionLanguageFlag
import org.koitharu.kotatsu.kotatsumigration.ui.KotatsuMigrationService
import org.koitharu.kotatsu.list.ui.adapter.ListHeaderClickListener
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.parsers.model.Manga

private const val PREF_EXPLORE_SUGGESTIONS_VISIBLE = "explore_suggestions_visible"

fun exploreButtonsAD(
	clickListener: View.OnClickListener,
) = adapterDelegateViewBinding<ExploreButtons, ListModel, ItemExploreButtonsBinding>(
	{ layoutInflater, parent -> ItemExploreButtonsBinding.inflate(layoutInflater, parent, false) },
) {
	val privatePalette = context.explicitPrivateViewPaletteFromPreferences()
	val modernPalette = privatePalette ?: context.miyorareViewPaletteFromPreferences()
	binding.buttonDownloads.setOnClickListener(clickListener)
	binding.buttonLocal.setOnClickListener(clickListener)
	binding.buttonMigration.setOnClickListener {
		buildAlertDialog(context) {
			setTitle(R.string.explore_migration)
			setItems(arrayOf(context.getString(R.string.migrate_broken_sources), context.getString(R.string.migrate_from_kotatsu))) { _, which ->
				if (which == 0) {
					context.startActivity(android.content.Intent(context, org.koitharu.kotatsu.settings.SettingsActivity::class.java)
						.setAction(org.koitharu.kotatsu.core.nav.AppRouter.ACTION_MIGRATION))
				} else {
					buildAlertDialog(context) {
						setTitle(R.string.migrate_from_kotatsu)
						setMessage(R.string.migrate_from_kotatsu_confirm)
						setNegativeButton(android.R.string.cancel, null)
						setPositiveButton(R.string.migrate_from_kotatsu) { _, _ ->
							if (KotatsuMigrationService.start(context)) {
								Toast.makeText(context, R.string.kotatsu_migration_running, Toast.LENGTH_SHORT).show()
							}
						}
					}.show()
				}
			}
		}.show()
	}
	bind {
		binding.applyModernResolvedPalette(modernPalette)
		privatePalette?.let { palette ->
			for (button in listOf(binding.buttonLocal, binding.buttonDownloads, binding.buttonMigration)) {
				button.rippleColor = ColorStateList.valueOf(palette.glow)
			}
		}
	}
}

fun exploreSourceFiltersAD(
	onOriginClick: (View) -> Unit,
	onLanguageClick: (View) -> Unit,
	onToggle: (View) -> Unit = {},
	onSelectMode: (ListMode) -> Unit = {},
) = adapterDelegateViewBinding<ExploreSourceFiltersItem, ListModel, ItemExploreSourceFiltersBinding>(
	{ layoutInflater, parent -> ItemExploreSourceFiltersBinding.inflate(layoutInflater, parent, false) },
) {
	binding.textViewTitle.setOnClickListener { onToggle(it) }
	binding.sourceMode.setOnClickListener { anchor ->
		val active = item.mode
		PopupMenu(context, anchor).apply {
			for (mode in ListMode.entries) {
				menu.add(1, mode.ordinal + 1, mode.ordinal, mode.exploreLabel).isChecked = mode == active
			}
			menu.setGroupCheckable(1, true, true)
			setOnMenuItemClickListener {
				onSelectMode(ListMode.entries[it.itemId - 1])
				true
			}
			show()
		}
	}
	binding.buttonOrigin.setOnClickListener { view -> onOriginClick(view) }
	binding.buttonLanguage.setOnClickListener { view -> onLanguageClick(view) }
	context.normalChoicePalette()?.let { palette ->
		binding.sourceMode.applyAccentIcon(palette)
		binding.textViewTitle.setTextColor(palette.controlTint(palette.actionText()))
		for (button in listOf(binding.buttonOrigin, binding.buttonLanguage)) {
			button.applyActionColors(palette)
			button.strokeColor = palette.controlTint(palette.outline)
		}
	}
	context.explicitPrivateViewPaletteFromPreferences()?.let { palette ->
		binding.textViewTitle.setTextColor(palette.onSurface)
		binding.sourceMode.imageTintList = ColorStateList.valueOf(palette.primary)
		for (button in listOf(binding.buttonOrigin, binding.buttonLanguage)) {
			button.setTextColor(palette.onSurfaceVariant)
			button.iconTint = ColorStateList.valueOf(palette.onSurfaceVariant)
			button.strokeColor = ColorStateList.valueOf(palette.outlineVariant)
			button.rippleColor = ColorStateList.valueOf(palette.glow)
		}
	}
	bind {
		binding.sourceMode.apply {
			isVisible = item.expanded
			isEnabled = item.modeEnabled
			setImageResource(item.mode.exploreIcon)
			contentDescription = context.getString(R.string.miyorare_display_mode) + ", " + context.getString(item.mode.exploreLabel)
		}
		binding.sourceFilters.isVisible = item.expanded && item.hasSources
		binding.textViewTitle.apply {
			isEnabled = !item.searching
			val chevron = if (item.expanded) R.drawable.ic_sources_expanded else R.drawable.ic_sources_collapsed
			setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, chevron, 0)
			compoundDrawablesRelative[2]?.mutate()?.setTint(currentTextColor)
			androidx.core.view.ViewCompat.setStateDescription(
				this, context.getString(if (item.expanded) R.string.explore_expanded else R.string.explore_collapsed),
			)
		}
		val origin = context.getString(item.origin.titleRes())
		binding.buttonOrigin.text = "${context.getString(R.string.explore_source_origin_filter)}: $origin"
		val language = item.language?.let(::buildExploreLanguageLabel)
			?: context.getString(R.string.explore_content_filter_all)
		binding.buttonLanguage.text = "${context.getString(R.string.language)}: $language"
	}
}

fun exploreListHeaderAD(
	listener: ListHeaderClickListener?,
) = adapterDelegateViewBinding<ListHeader, ListModel, ItemExploreSuggestionsHeaderBinding>(
	{ layoutInflater, parent -> ItemExploreSuggestionsHeaderBinding.inflate(layoutInflater, parent, false) },
) {
	val preferences = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
	val privatePalette = context.explicitPrivateViewPaletteFromPreferences()
	val normalPalette = context.normalChoicePalette()
	normalPalette?.let { palette ->
		binding.textViewTitle.setTextColor(palette.controlTint(palette.onSurface))
		binding.buttonVisibility.applyActionColors(palette)
		binding.buttonMore.applyActionColors(palette)
	}
	val defaultHeaderTitleColors = binding.textViewTitle.textColors

	binding.buttonMore.setOnClickListener {
		listener?.onListHeaderClick(item, it)
	}
	binding.buttonVisibility.setOnClickListener {
		when (item.payload) {
			R.id.nav_suggestions -> {
				val currentlyVisible = preferences.getBoolean(PREF_EXPLORE_SUGGESTIONS_VISIBLE, true)
				preferences.edit().putBoolean(PREF_EXPLORE_SUGGESTIONS_VISIBLE, !currentlyVisible).apply()
				(itemView.parent as? RecyclerView)?.adapter?.notifyDataSetChanged()
			}

			is ExplorePinnedHeaderPayload -> listener?.onListHeaderClick(item, it)
			is ExploreSourceSectionHeaderPayload -> listener?.onListHeaderClick(item, it)
			is ExploreSourceOriginHeaderPayload -> listener?.onListHeaderClick(item, it)
			is ExploreSourceLanguageHeaderPayload -> listener?.onListHeaderClick(item, it)
		}
	}

	bind {
		val currentItem = item
		val pinnedSection = currentItem.payload as? ExplorePinnedHeaderPayload
		val sourceSection = currentItem.payload as? ExploreSourceSectionHeaderPayload
		val sourceOrigin = currentItem.payload as? ExploreSourceOriginHeaderPayload
		val sourceLanguage = currentItem.payload as? ExploreSourceLanguageHeaderPayload
		binding.textViewTitle.text = currentItem.getText(context)
		binding.textViewCount.isVisible =
			pinnedSection != null || sourceSection != null || sourceOrigin != null || sourceLanguage != null
		binding.textViewCount.text = when {
			pinnedSection != null -> pinnedSection.sourceCount.toString()
			sourceSection != null -> sourceSection.sourceCount.toString()
			sourceOrigin != null -> sourceOrigin.sourceCount.toString()
			sourceLanguage != null -> sourceLanguage.sourceCount.toString()
			else -> ""
		}
		val isSourceAccordion =
			pinnedSection != null || sourceSection != null || sourceOrigin != null || sourceLanguage != null
		itemView.setOnClickListener(
			if (isSourceAccordion) {
				View.OnClickListener { listener?.onListHeaderClick(currentItem, it) }
			} else {
				null
			},
		)
		binding.root.background = if (sourceLanguage != null) {
			ContextCompat.getDrawable(context, R.drawable.bg_explore_language_header)
		} else {
			null
		}
		binding.textViewTitle.drawableStart = if (pinnedSection != null) {
			ContextCompat.getDrawable(context, R.drawable.ic_pin_small)?.mutate()?.also { icon ->
				icon.setTint(
					privatePalette?.secondary ?: normalPalette?.secondary ?: MaterialColors.getColor(
						binding.textViewTitle,
						com.google.android.material.R.attr.colorSecondary,
					),
				)
			}
		} else {
			null
		}
		binding.textViewTitle.compoundDrawablePadding = if (pinnedSection != null) {
			(8 * context.resources.displayMetrics.density).toInt()
		} else {
			0
		}
		if (privatePalette != null) {
			binding.textViewTitle.setTextColor(if (sourceSection?.section == ExploreSourceSection.MIYORARE_PACKS) privatePalette.primary else privatePalette.onSurface)
			binding.textViewCount.setTextColor(privatePalette.onSurfaceVariant)
			(binding.textViewCount.background?.mutate() as? GradientDrawable)?.setColor(privatePalette.surfaceContainerHigh)
			(binding.root.background?.mutate() as? GradientDrawable)?.apply {
				setColor(privatePalette.surfaceContainerLow)
				setStroke(context.resources.displayMetrics.density.toInt().coerceAtLeast(1), privatePalette.outlineVariant)
			}
			for (button in listOf(binding.buttonVisibility, binding.buttonMore)) {
				button.setTextColor(privatePalette.primary)
				button.iconTint = ColorStateList.valueOf(privatePalette.primary)
				button.rippleColor = ColorStateList.valueOf(privatePalette.glow)
			}
		} else if (sourceSection?.section == ExploreSourceSection.MIYORARE_PACKS) {
			binding.textViewTitle.setTextColor(
				normalPalette?.actionText() ?: MaterialColors.getColor(binding.textViewTitle, androidx.appcompat.R.attr.colorPrimary),
			)
		} else {
			binding.textViewTitle.setTextColor(defaultHeaderTitleColors)
		}

		val isSuggestions = currentItem.payload == R.id.nav_suggestions
		val expanded = pinnedSection?.expanded ?: sourceSection?.expanded ?: sourceOrigin?.expanded ?: sourceLanguage?.expanded
		binding.buttonVisibility.isVisible = isSuggestions || expanded != null
		when {
			isSuggestions -> {
				val isVisible = preferences.getBoolean(PREF_EXPLORE_SUGGESTIONS_VISIBLE, true)
				binding.buttonVisibility.rotation = 0f
				binding.buttonVisibility.setIconResource(if (isVisible) R.drawable.ic_eye else R.drawable.ic_eye_off)
				binding.buttonVisibility.contentDescription = context.getString(if (isVisible) R.string.hide else R.string.show)
				binding.buttonVisibility.setTooltipCompat(if (isVisible) R.string.hide else R.string.show)
			}

			expanded != null -> {
				val description = if (expanded) R.string.hide else R.string.show
				binding.buttonVisibility.setIconResource(R.drawable.ic_expand_more)
				binding.buttonVisibility.rotation = if (expanded) 180f else 0f
				binding.buttonVisibility.contentDescription = context.getString(description)
				binding.buttonVisibility.setTooltipCompat(description)
			}

			else -> binding.buttonVisibility.rotation = 0f
		}

		binding.buttonMore.isVisible = currentItem.buttonTextRes != 0
		if (currentItem.buttonTextRes != 0) {
			binding.buttonMore.setText(currentItem.buttonTextRes)
			binding.buttonMore.contentDescription = context.getString(currentItem.buttonTextRes)
		}
	}
}

fun exploreRecommendationItemAD(
	itemClickListener: OnListItemClickListener<Manga>,
) = adapterDelegateViewBinding<RecommendationsItem, ListModel, ItemRecommendationBinding>(
	{ layoutInflater, parent -> ItemRecommendationBinding.inflate(layoutInflater, parent, false) },
) {

	val preferences = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
	(context.explicitPrivateViewPaletteFromPreferences() ?: context.miyorareViewPaletteFromPreferences())?.let {
		binding.textViewHidden.setTextColor(it.onSurfaceVariant)
	}
	val adapter = BaseListAdapter<MangaCompactListModel>()
		.addDelegate(ListItemType.MANGA_CAROUSEL, recommendationCarouselItemAD(itemClickListener))
	with(binding.recyclerView) {
		this.adapter = adapter
		layoutManager = CarouselLayoutManager(MultiBrowseCarouselStrategy())
		isNestedScrollingEnabled = false
		clipChildren = false
		clipToPadding = false
	}

	bind {
		val isSuggestionsVisible = preferences.getBoolean(PREF_EXPLORE_SUGGESTIONS_VISIBLE, true)
		val show = isSuggestionsVisible && item.isCurrent &&
			preferences.getBoolean(AppSettings.KEY_SUGGESTIONS, false) &&
			preferences.getBoolean(AppSettings.KEY_SUGGESTIONS_HIDE_LIBRARY, true) == item.hideLibrary &&
			preferences.getBoolean(AppSettings.KEY_DISABLE_NSFW, false) == item.nsfwDisabled
		binding.root.isVisible = show
		binding.recyclerView.isVisible = show && item.manga.isNotEmpty()
		binding.textViewHidden.isVisible = show && item.manga.isEmpty() && item.hiddenCount > 0
		binding.textViewHidden.text = context.resources.getQuantityString(
			R.plurals.discovery_library_hidden, item.hiddenCount, item.hiddenCount,
		)
		adapter.items = if (show) item.manga else emptyList()
	}
}

fun recommendationCarouselItemAD(
	itemClickListener: OnListItemClickListener<Manga>,
) = adapterDelegateViewBinding<MangaCompactListModel, MangaCompactListModel, ItemMangaCarouselBinding>(
	{ layoutInflater, parent -> ItemMangaCarouselBinding.inflate(layoutInflater, parent, false) },
) {

	binding.root.setOnClickListener { v ->
		itemClickListener.onItemClick(item.manga, v)
	}
	binding.progressView.isVisible = false
	binding.iconsView.isVisible = false
	binding.badge.isVisible = false
	context.explicitPrivateViewPaletteFromPreferences()?.let { palette ->
		binding.textViewTitle.setTextColor(palette.onSurface)
		binding.imageViewCover.setBackgroundColor(palette.surfaceContainer)
	}

	bind {
		binding.textViewTitle.text = item.manga.title
		binding.imageViewCover.setImageAsync(item.manga.coverUrl, item.manga.source)
	}
}

fun exploreSourceListItemAD(
	listener: OnListItemClickListener<MangaSourceItem>,
) = adapterDelegateViewBinding<MangaSourceItem, ListModel, ItemExploreSourceListBinding>(
	{ layoutInflater, parent ->
		ItemExploreSourceListBinding.inflate(
			layoutInflater,
			parent,
			false,
		)
	},
	on = { item, _, _ -> item is MangaSourceItem && !item.mode.usesGrid },
) {

	AdapterDelegateClickListenerAdapter(this, listener).attach(itemView)
	val iconPinned = ContextCompat.getDrawable(context, R.drawable.ic_pin_small)
	val privatePalette = context.explicitPrivateViewPaletteFromPreferences()
	privatePalette?.let { iconPinned?.mutate()?.setTint(it.onSurfaceVariant) }
	val modernPalette = privatePalette ?: context.miyorareViewPaletteFromPreferences()

	bind {
		val origin = item.exploreSourceOrigin()
		val isExternal = item.source.mangaSource.isExternalSource()
		binding.textViewTitle.text = item.source.getTitle(context)
		binding.textViewTitle.drawableStart = if (item.source.isPinned) iconPinned else null
		val details = item.mode == ListMode.DETAILED_LIST
		binding.textViewSubtitle.text = if (details) formatExploreSourceDetails(origin, item.summary) else null
		binding.textViewSubtitle.isVisible = details && !binding.textViewSubtitle.text.isNullOrBlank()
		binding.textViewOrigin.isVisible = details
		binding.textViewOrigin.bindExploreSourceOriginBadge(origin)
		binding.imageViewIcon.applyExternalSourceStyle(isExternal)
		binding.applyModernResolvedPalette(modernPalette, isExternal, preserveOriginIdentity = privatePalette != null)
		val inset = sourceIconInsetPx(
			binding.imageViewIcon.layoutParams.width,
			item.source.mangaSource.isNovelSource,
		)
		binding.imageViewIcon.setPadding(inset, inset, inset, inset)
		binding.imageViewIcon.setImageAsync(item.source)
	}
}

fun exploreSourceGridItemAD(
	listener: OnListItemClickListener<MangaSourceItem>,
) = adapterDelegateViewBinding<MangaSourceItem, ListModel, ItemExploreSourceGridBinding>(
	{ layoutInflater, parent ->
		ItemExploreSourceGridBinding.inflate(
			layoutInflater,
			parent,
			false,
		)
	},
	on = { item, _, _ -> item is MangaSourceItem && item.mode.usesGrid },
) {

	AdapterDelegateClickListenerAdapter(this, listener).attach(itemView)
	val iconPinned = ContextCompat.getDrawable(context, R.drawable.ic_pin_small)
	val privatePalette = context.explicitPrivateViewPaletteFromPreferences()
	privatePalette?.let { iconPinned?.mutate()?.setTint(it.onSurfaceVariant) }

	bind {
		val baseTitle = item.source.getTitle(context)
		val mihonSource = item.source.mangaSource.unwrap() as? MihonMangaSource
		val title = if (mihonSource?.hasLanguageSuffix == true) {
			"$baseTitle (${mihonSource.languageDisplayName})"
		} else {
			baseTitle
		}
		val origin = item.exploreSourceOrigin()
		val originLabel = context.getString(origin.titleRes())
		val compactSummary = item.summary.toCompactExploreSourceSummary()
		val detailSummary = formatExploreSourceListSummary(origin, item.summary, compactSummary)
		itemView.setTooltipCompat(
			buildSpannedString {
				bold {
					append(title)
				}
				detailSummary?.let { details ->
					appendLine()
					append(details)
				}
				appendLine()
				append(originLabel)
			},
		)
		val iconsOnly = item.mode == ListMode.COVER_ONLY
		binding.textViewTitle.isVisible = !iconsOnly
		binding.textViewOrigin.isVisible = !iconsOnly
		itemView.contentDescription = title.takeIf { iconsOnly }
		binding.textViewTitle.text = title
		binding.textViewTitle.drawableStart = if (item.source.isPinned) iconPinned else null
		binding.textViewOrigin.bindExploreSourceOriginBadge(origin)
		val isExternal = item.source.mangaSource.isExternalSource()
		binding.imageViewIcon.applyExternalSourceStyle(isExternal)
		privatePalette?.let { palette ->
			binding.textViewTitle.setTextColor(palette.onSurface)
			if (!isExternal) {
				binding.imageViewIcon.setBackgroundColor(palette.surfaceContainer)
				binding.imageViewIcon.strokeColor = ColorStateList.valueOf(palette.outline)
			}
		}
		val inset = sourceIconInsetPx(
			binding.imageViewIcon.layoutParams.width,
			item.source.mangaSource.isNovelSource,
		)
		binding.imageViewIcon.setPadding(inset, inset, inset, inset)
		binding.imageViewIcon.setImageAsync(item.source)
	}
}

private fun ItemExploreButtonsBinding.applyModernResolvedPalette(palette: MiyorareViewPalette?) {
	palette ?: return
	for (button in listOf(buttonLocal, buttonDownloads, buttonMigration)) {
		button.applyResolvedExploreButtonPalette(palette.surfaceContainerHigh, palette.onSurfaceVariant)
	}
}

private fun MaterialButton.applyResolvedExploreButtonPalette(container: Int, content: Int) {
	backgroundTintList = ColorStateList.valueOf(container)
	setTextColor(content)
	iconTint = ColorStateList.valueOf(content)
}

private fun ItemExploreSourceListBinding.applyModernResolvedPalette(
	palette: MiyorareViewPalette?,
	isExternalSource: Boolean,
	preserveOriginIdentity: Boolean,
) {
	palette ?: return
	val context = root.context
	root.background = createExploreSourceRowBackground(
		context = context,
		normalColor = palette.surfaceContainerLow,
		pressedColor = palette.surfaceContainerHigh,
		outlineColor = palette.outlineVariant,
		rippleColor = palette.glow,
	)
	textViewTitle.setTextColor(palette.onSurface)
	textViewSubtitle.setTextColor(palette.onSurfaceVariant)
	// Source provenance badges encode origin, not theme identity.
	if (!preserveOriginIdentity) {
		textViewOrigin.setTextColor(palette.onSurfaceVariant)
		textViewOrigin.background = GradientDrawable().apply {
			shape = GradientDrawable.RECTANGLE
			setColor(palette.surfaceContainerHighest)
			cornerRadius = 999f * context.resources.displayMetrics.density
		}
	}
	if (!isExternalSource) {
		imageViewIcon.setBackgroundColor(palette.surfaceContainer)
		imageViewIcon.strokeColor = ColorStateList.valueOf(palette.outline)
	}
}

private fun createExploreSourceRowBackground(
	context: Context,
	normalColor: Int,
	pressedColor: Int,
	outlineColor: Int,
	rippleColor: Int,
): RippleDrawable {
	val density = context.resources.displayMetrics.density
	val radius = 12f * density
	val strokeWidth = density.toInt().coerceAtLeast(1)
	fun shape(color: Int, stroke: Boolean): GradientDrawable = GradientDrawable().apply {
		shape = GradientDrawable.RECTANGLE
		setColor(color)
		cornerRadius = radius
		if (stroke) setStroke(strokeWidth, outlineColor)
	}
	val states = StateListDrawable().apply {
		addState(intArrayOf(android.R.attr.state_pressed), shape(pressedColor, false))
		addState(intArrayOf(), shape(normalColor, true))
	}
	return RippleDrawable(ColorStateList.valueOf(rippleColor), states, null)
}

private fun String?.toCompactExploreSourceSummary(): String? =
	this?.takeIf { it.isNotBlank() }?.substringBefore(" • ")?.trim()?.takeIf { it.isNotBlank() }

private fun buildExploreLanguageLabel(language: String): String {
	val flag = getExternalExtensionLanguageFlag(language)
	return buildString {
		if (flag.isNotBlank()) {
			append(flag)
			append(' ')
		}
		append(getExternalExtensionLanguageDisplayName(language))
	}
}

internal fun sourceIconInsetPx(iconSizePx: Int, isNovel: Boolean): Int =
	if (isNovel) iconSizePx / 10 else 0
