package org.koitharu.kotatsu.settings.sources.catalog

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.parser.favicon.extensionPackageFaviconUri
import org.koitharu.kotatsu.core.ui.image.FaviconDrawable
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.setEmptyStateIcon
import org.koitharu.kotatsu.core.util.ext.drawableStart
import org.koitharu.kotatsu.core.util.ext.setTextAndVisible
import org.koitharu.kotatsu.databinding.ItemEmptyCardBinding
import org.koitharu.kotatsu.databinding.ItemSourceCatalogBinding
import org.koitharu.kotatsu.list.ui.model.ListModel

interface ExtensionActionListener {
	fun onExtensionActionClick(item: SourceCatalogItem.Extension)
	fun onExtensionSettingsClick(item: SourceCatalogItem.Extension)
	fun onExtensionItemClick(item: SourceCatalogItem.Extension)
	fun onExtensionHideClick(item: SourceCatalogItem.Extension)
	fun onExtensionWebsiteClick(item: SourceCatalogItem.Extension)
	fun onExtensionLanguagesClick(item: SourceCatalogItem.Extension)
}


fun sourceCatalogItemExtensionAD(
	listener: ExtensionActionListener,
) = adapterDelegateViewBinding<SourceCatalogItem.Extension, ListModel, ItemSourceCatalogBinding>(
	{ layoutInflater, parent ->
		ItemSourceCatalogBinding.inflate(layoutInflater, parent, false)
	},
) {

	binding.imageViewAdd.setOnClickListener {
		listener.onExtensionActionClick(item)
	}
	binding.root.setOnClickListener {
		listener.onExtensionItemClick(item)
	}
	bind {
		val isInProgress = item.isInProgress
		val isPrivateMode = item.isPrivateMode
		binding.imageViewAdd.isVisible = true
		binding.imageViewAdd.isEnabled = !isInProgress
		binding.imageViewAdd.alpha = if (isInProgress) 0.45f else 1f
		binding.progressIcon.isVisible = isInProgress
		val isInstalled = item.isInstalled
		// Preserve installed actions; install candidates can preview a known website without loading code.
		val canPreviewLanguages = item.canPreviewLanguages
		val canManageSources = isInstalled && item.installedContext != null
		val canChooseSources = canPreviewLanguages || canManageSources
		binding.imageViewMore.isVisible = isInstalled || item.canPreviewWebsite || canPreviewLanguages
		val showPublishedSources = !isInstalled && item.publishedSourceCount != null
		binding.textViewSources.isVisible = canManageSources || showPublishedSources
		binding.textViewSources.text = when {
			canManageSources -> item.installedSourceCount?.let {
				context.resources.getQuantityString(R.plurals.extension_catalog_manage_sources, it, it)
			} ?: context.getString(R.string.extension_catalog_manage_unknown)
			canPreviewLanguages -> (item.publishedSourceCount ?: 0).let {
				context.resources.getQuantityString(R.plurals.extension_catalog_view_languages, it, it)
			}
			else -> context.getString(R.string.extension_catalog_sources_unavailable)
		}
		binding.textViewSources.setOnClickListener(if (canChooseSources) {
			View.OnClickListener { listener.onExtensionLanguagesClick(item) }
		} else null)
		binding.textViewSources.isEnabled = !isInProgress && canChooseSources
		binding.textViewSources.isClickable = canChooseSources && !isInProgress
		binding.textViewSources.isFocusable = canChooseSources && !isInProgress
		binding.imageViewMore.isEnabled = !isInProgress
		binding.imageViewMore.setOnClickListener { anchor ->
			val selectedItem = item
			PopupMenu(context, anchor).apply {
				if (selectedItem.isInstalled) {
					if (selectedItem.installedContext != null) menu.add(0, 4, 0, R.string.extension_catalog_manage_sources_title)
					if (selectedItem.sourceName != null || (selectedItem.installedSourceCount ?: 0) > 0) menu.add(0, 1, 1, R.string.settings)
					menu.add(0, 2, 2, if (selectedItem.isHidden) R.string.unhide else R.string.hide)
				} else {
					if (selectedItem.canPreviewWebsite) menu.add(0, 3, 0, R.string.open_in_webview)
					if (selectedItem.canPreviewLanguages) menu.add(0, 4, 1, R.string.extension_catalog_view_languages_title)
				}
				setOnMenuItemClickListener { option ->
					when (option.itemId) {
						1 -> listener.onExtensionSettingsClick(selectedItem)
						2 -> listener.onExtensionHideClick(selectedItem)
						3 -> listener.onExtensionWebsiteClick(selectedItem)
						4 -> listener.onExtensionLanguagesClick(selectedItem)
						else -> return@setOnMenuItemClickListener false
					}
					true
				}
			}.show()
		}
		binding.buttonGroupActions.isVisible = true
		// The action button already communicates Update / Install / Enable / Disable.
		// Show a separate badge only when it conveys different information.
		binding.textViewStatus.isVisible = !isInProgress &&
			item.action == SourceCatalogItem.Extension.Action.UNINSTALL
		if (binding.textViewStatus.isVisible) binding.textViewStatus.setText(R.string.installed)
		// The Android View theme may differ from Miyorare's active Modern color scheme.
		// Bridge only in Modern; leave Classic's authored theme and components intact.
		context.miyorareViewPaletteFromPreferences()?.let { palette ->
			// AMOLED collapses the regular container and background to black. Elevate only these
			// Store cards using existing semantic tones; preserve Light and other palettes unchanged.
			val cardSurface = if (palette.background == Color.BLACK && palette.surfaceContainer == palette.background) {
				ColorUtils.blendARGB(palette.surfaceContainerHighest, palette.onSurface, 0.08f)
			} else palette.surfaceContainer
			binding.root.backgroundTintList = ColorStateList.valueOf(cardSurface)
			binding.textViewSources.setTextColor(if (canChooseSources && !isInProgress) palette.primary else palette.onSurfaceVariant)
			binding.textViewTitle.setTextColor(palette.onSurface)
			binding.textViewDescription.setTextColor(palette.onSurfaceVariant)
			binding.textViewStatus.backgroundTintList = ColorStateList.valueOf(palette.primaryContainer)
			binding.textViewStatus.setTextColor(palette.onPrimaryContainer)
			binding.imageViewAdd.backgroundTintList = ColorStateList.valueOf(palette.primary)
			binding.imageViewAdd.setTextColor(palette.onPrimary)
			binding.imageViewAdd.iconTint = ColorStateList.valueOf(palette.onPrimary)
			binding.imageViewMore.iconTint = ColorStateList.valueOf(palette.onSurfaceVariant)
		}
		binding.imageViewAdd.setIconResource(item.action.iconRes)
		val actionDescription = if (isInProgress) {
			context.getString(R.string.in_progress)
		} else {
			context.getString(item.action.titleRes)
		}
		binding.imageViewAdd.contentDescription = actionDescription
		binding.imageViewAdd.text = actionDescription
		TooltipCompat.setTooltipText(binding.imageViewAdd, actionDescription)
		binding.textViewTitle.text = item.title
		binding.textViewDescription.text = item.subtitle
		binding.textViewDescription.drawableStart = null
		binding.imageViewIcon.applyExternalSourceStyle(true)
		val sourceIconName = item.sourceIconName
		val iconUrl = item.iconUrl
		// An installed APK extension carries its icon inside itself, so read it from there rather
		// than from the repo's icon url: that url needs the network, and survives only as long as
		// the shared thumbnail disk cache doesn't evict it — which is why installed rows dropped to
		// the letter placeholder at random. Novel plugins are not packages (their icon only ever
		// exists as a url), so they keep the url path.
		val isLnPlugin = sourceIconName?.startsWith("LN_") == true
		if (isInstalled && !isLnPlugin) {
			binding.imageViewIcon.setImageFromUrlAsync(
				url = extensionPackageFaviconUri(item.packageName),
				fallbackName = sourceIconName ?: item.packageName,
			)
		} else if (iconUrl != null) {
			binding.imageViewIcon.setImageFromUrlAsync(
				url = iconUrl,
				fallbackName = sourceIconName ?: item.packageName,
			)
		} else if (sourceIconName != null) {
			binding.imageViewIcon.setImageAsync(MangaSource(sourceIconName))
		} else {
			// Cancel any pending async load left over from a recycled row first; otherwise a
			// late-resolving request can clobber this generated favicon with another extension's icon.
			binding.imageViewIcon.disposeImage()
			binding.imageViewIcon.setImageDrawable(
				FaviconDrawable(
					context = context,
					styleResId = R.style.FaviconDrawable_Small,
					name = item.packageName,
				),
			)
		}
	}
}


fun sourceCatalogItemHintAD() = adapterDelegateViewBinding<SourceCatalogItem.Hint, ListModel, ItemEmptyCardBinding>(
	{ inflater, parent -> ItemEmptyCardBinding.inflate(inflater, parent, false) },
) {

	binding.buttonRetry.isVisible = false

	bind {
		binding.icon.setEmptyStateIcon(item.icon)
		binding.textPrimary.setText(item.title)
		binding.textSecondary.setTextAndVisible(item.text)
	}
}

