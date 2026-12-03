package org.koitharu.kotatsu.settings.sources.catalog

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.databinding.ItemCatalogPublishedSourceBinding
import org.koitharu.kotatsu.databinding.SheetExtensionCatalogSourcesBinding
import org.koitharu.kotatsu.extensions.runtime.getExternalExtensionLanguageAutonym
import org.koitharu.kotatsu.extensions.runtime.getExternalExtensionLanguageDisplayName
import org.koitharu.kotatsu.extensions.runtime.getExternalExtensionLanguageFlag
import com.google.android.material.R as materialR

/** Design B shell. Published mode is strictly read-only; installed actions will use validated runtime IDs. */
internal class CatalogSourcesSheet : BottomSheetDialogFragment() {

	private val viewModel by activityViewModels<SourcesCatalogViewModel>()

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		SheetExtensionCatalogSourcesBinding.inflate(inflater, container, false).root

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		val binding = SheetExtensionCatalogSourcesBinding.bind(view)
		val adapter = PublishedSourcesAdapter()
		binding.sourcesList.layoutManager = LinearLayoutManager(requireContext())
		binding.sourcesList.adapter = adapter
		binding.closeButton.setOnClickListener { dismiss() }
		binding.root.requestFocus()
		ViewCompat.setOnApplyWindowInsetsListener(binding.root) { root, insets ->
			root.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
			insets
		}
		var rows = emptyList<PublishedSourceDisplayRow>()
		fun render() {
			val query = binding.searchInput.text?.toString()?.trim().orEmpty()
			val visible = rows.filter {
				query.isEmpty() || it.source.name.contains(query, ignoreCase = true) ||
					it.source.language.contains(query, ignoreCase = true) ||
					it.languageLabel.contains(query, ignoreCase = true) ||
					it.languageAutonym.contains(query, ignoreCase = true)
			}
			adapter.submitList(visible)
			binding.emptyState.isVisible = visible.isEmpty()
			binding.sourcesList.isVisible = visible.isNotEmpty()
		}
		binding.searchInput.doAfterTextChanged { render() }
		binding.searchInput.setOnFocusChangeListener { _, focused ->
			if (focused) (dialog as? BottomSheetDialog)?.behavior?.state = BottomSheetBehavior.STATE_EXPANDED
		}
		requireContext().miyorareViewPaletteFromPreferences()?.let { palette ->
			binding.sheetTitle.setTextColor(palette.onSurface)
			binding.extensionTitle.setTextColor(palette.onSurface)
			binding.summary.setTextColor(palette.onSurfaceVariant)
			binding.emptyState.setTextColor(palette.onSurfaceVariant)
			binding.closeButton.iconTint = ColorStateList.valueOf(palette.onSurfaceVariant)
			binding.searchInput.setTextColor(palette.onSurface)
			binding.searchLayout.defaultHintTextColor = ColorStateList.valueOf(palette.onSurfaceVariant)
			binding.searchLayout.boxStrokeColor = palette.primary
		}
		val args = requireArguments()
		val packageName = args.getString(ARG_PACKAGE) ?: return dismiss()
		val storeId = args.getString(ARG_STORE) ?: return dismiss()
		viewLifecycleOwner.lifecycleScope.launch {
			viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
				viewModel.observePublishedSources(packageName, storeId, args.getBoolean(ARG_PRIVATE)).collect { preview ->
					if (preview == null) {
						dismissAllowingStateLoss()
						return@collect
					}
					binding.extensionTitle.text = getString(R.string.extension_catalog_preview_title, preview.title, preview.version)
					binding.summary.text = resources.getQuantityString(
						R.plurals.extension_catalog_published_count, preview.sources.size, preview.sources.size,
					)
					val duplicateLabels = preview.sources.groupingBy { it.name to it.language }.eachCount()
					rows = preview.sources.map { source ->
						PublishedSourceDisplayRow(
							source,
							getExternalExtensionLanguageDisplayName(source.language),
							getExternalExtensionLanguageAutonym(source.language),
							(duplicateLabels[source.name to source.language] ?: 0) > 1,
						)
					}
					render()
				}
			}
		}
	}

	override fun onStart() {
		super.onStart()
		val sheet = dialog as? BottomSheetDialog ?: return
		sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
		sheet.findViewById<View>(materialR.id.design_bottom_sheet)?.apply {
			updateLayoutParams { height = ViewGroup.LayoutParams.MATCH_PARENT }
			clipToOutline = true
			context.miyorareViewPaletteFromPreferences()?.let {
				backgroundTintList = ColorStateList.valueOf(it.surfaceContainerHighest)
			}
		}
		sheet.behavior.apply {
			isFitToContents = false
			halfExpandedRatio = 0.62f
			skipCollapsed = true
			state = BottomSheetBehavior.STATE_HALF_EXPANDED
		}
	}

	companion object {
		private const val TAG = "extension_catalog_sources"
		private const val ARG_PACKAGE = "package"
		private const val ARG_STORE = "store"
		private const val ARG_PRIVATE = "private"

		fun showPublished(manager: FragmentManager, packageName: String, storeId: String, privateMode: Boolean) {
			if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
			CatalogSourcesSheet().apply {
				arguments = bundleOf(ARG_PACKAGE to packageName, ARG_STORE to storeId, ARG_PRIVATE to privateMode)
			}.show(manager, TAG)
		}
	}
}

private data class PublishedSourceDisplayRow(
	val source: CatalogPublishedSource,
	val languageLabel: String,
	val languageAutonym: String,
	val showId: Boolean,
)

private class PublishedSourcesAdapter : ListAdapter<PublishedSourceDisplayRow, PublishedSourcesAdapter.Holder>(
	object : DiffUtil.ItemCallback<PublishedSourceDisplayRow>() {
		override fun areItemsTheSame(oldItem: PublishedSourceDisplayRow, newItem: PublishedSourceDisplayRow): Boolean =
			oldItem.source.id == newItem.source.id

		override fun areContentsTheSame(oldItem: PublishedSourceDisplayRow, newItem: PublishedSourceDisplayRow): Boolean =
			oldItem == newItem
	},
) {
	class Holder(val binding: ItemCatalogPublishedSourceBinding) : RecyclerView.ViewHolder(binding.root)

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
		Holder(ItemCatalogPublishedSourceBinding.inflate(LayoutInflater.from(parent.context), parent, false))

	override fun onBindViewHolder(holder: Holder, position: Int) {
		val row = getItem(position)
		val binding = holder.binding
		val context = binding.root.context
		binding.flag.text = getExternalExtensionLanguageFlag(row.source.language)
		binding.sourceName.text = row.source.name
		binding.language.text = if (row.showId) {
			context.getString(R.string.extension_catalog_language_disambiguation, row.languageLabel, row.source.id.toString())
		} else row.languageLabel
		context.miyorareViewPaletteFromPreferences()?.let {
			binding.sourceName.setTextColor(it.onSurface)
			binding.language.setTextColor(it.onSurfaceVariant)
		}
	}
}
