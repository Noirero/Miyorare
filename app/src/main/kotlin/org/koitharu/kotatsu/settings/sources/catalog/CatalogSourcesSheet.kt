package org.koitharu.kotatsu.settings.sources.catalog

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.graphics.ColorUtils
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

/** Design B: published metadata is read-only; installed actions require a fresh artifact/context. */
internal class CatalogSourcesSheet : BottomSheetDialogFragment() {

	private val viewModel by activityViewModels<SourcesCatalogViewModel>()

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		SheetExtensionCatalogSourcesBinding.inflate(inflater, container, false).root

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		val binding = SheetExtensionCatalogSourcesBinding.bind(view)
		val owner = viewLifecycleOwner
		val args = requireArguments()
		@Suppress("DEPRECATION")
		val installedContext = args.getParcelable<CatalogInstalledContext>(ARG_INSTALLED)
		var rows = emptyList<CatalogSourceDisplayRow>()
		var installedState: CatalogInstalledState.Ready? = null
		var statusMessage: Int? = null
		var busy = false

		fun render(adapter: CatalogSourcesAdapter) {
			val query = binding.searchInput.text?.toString()?.trim().orEmpty()
			val visible = rows.filter {
				query.isEmpty() || it.source.name.contains(query, ignoreCase = true) ||
					it.source.language.contains(query, ignoreCase = true) ||
					it.languageLabel.contains(query, ignoreCase = true) ||
					it.languageAutonym.contains(query, ignoreCase = true)
			}.map { it.copy(actionsEnabled = !busy) }
			adapter.submitList(visible)
			binding.emptyState.isVisible = visible.isEmpty()
			binding.emptyState.setText(statusMessage ?: R.string.nothing_found)
			binding.sourcesList.isVisible = visible.isNotEmpty()
			val manageable = installedState?.rows.orEmpty()
			binding.bulkActions.isVisible = installedContext != null && manageable.isNotEmpty()
			binding.enableAll.isEnabled = !busy && manageable.any { !it.individualEnabled }
			binding.disableAll.isEnabled = !busy && manageable.any { it.individualEnabled }
			binding.enableAll.text = getString(R.string.extension_catalog_enable_all, manageable.size)
			binding.disableAll.text = getString(R.string.extension_catalog_disable_all, manageable.size)
			binding.bulkScope.isVisible = binding.bulkActions.isVisible && query.isNotEmpty()
			binding.bulkScope.text = getString(R.string.extension_catalog_bulk_scope, manageable.size)
		}

		fun applyInstalled(state: CatalogInstalledState, adapter: CatalogSourcesAdapter) {
			installedState = state as? CatalogInstalledState.Ready
			statusMessage = null
			when (state) {
				CatalogInstalledState.Stale -> {
					rows = emptyList()
					render(adapter)
					Toast.makeText(requireContext(), R.string.extension_catalog_context_changed, Toast.LENGTH_SHORT).show()
					dismissAllowingStateLoss()
					return
				}
				CatalogInstalledState.Loading -> {
					rows = emptyList()
					statusMessage = R.string.extension_catalog_sources_loading
					binding.summary.setText(R.string.extension_catalog_sources_loading)
				}
				CatalogInstalledState.Unavailable -> {
					rows = emptyList()
					statusMessage = R.string.extension_catalog_runtime_unavailable
					binding.summary.setText(R.string.extension_catalog_runtime_unavailable)
				}
				is CatalogInstalledState.Ready -> {
					binding.extensionTitle.text = getString(R.string.extension_catalog_preview_title, state.title, state.version)
					val mode = getString(if (state.context.mode == ExtensionInstallMode.SANDBOX) R.string.extension_catalog_mode_private else R.string.extension_catalog_mode_system)
					val counts = resources.getQuantityString(
						R.plurals.extension_catalog_runtime_count, state.rows.size,
						state.rows.size, state.rows.count { it.individualEnabled }, state.rows.count { it.canOpen },
					)
					binding.summary.text = listOfNotNull(counts, listOfNotNull(state.provider, mode).joinToString(" · "), state.context.packageName).joinToString("\n")
					rows = displayRows(state.rows.map { row ->
						val source = row.source
						CatalogPublishedSource(source.sourceId, source.displayName, source.language) to CatalogRowControls(
							row.individualEnabled, row.canOpen, buildList {
								if (row.packageHidden) add(R.string.extension_catalog_blocked_hidden)
								if (!row.languageEnabled) add(R.string.extension_catalog_blocked_language)
								if (!row.individualEnabled) add(R.string.extension_catalog_blocked_individual)
							},
						)
					})
					if (rows.isEmpty()) statusMessage = R.string.extension_catalog_no_usable_sources
				}
			}
			render(adapter)
		}

		lateinit var adapter: CatalogSourcesAdapter
		fun changeSources(id: Long?, enabled: Boolean) {
			val state = installedState ?: return
			if (busy || !viewModel.isCatalogSnapshotCurrent(state)) {
				Toast.makeText(requireContext(), R.string.extension_catalog_context_changed, Toast.LENGTH_SHORT).show()
				return
			}
			busy = true
			render(adapter)
			owner.lifecycleScope.launch {
				try {
					val changed = viewModel.changeInstalledSources(
						state.context, state.rows.mapTo(LinkedHashSet()) { it.source.sourceId }, id, enabled,
					)
					if (!changed) Toast.makeText(requireContext(), R.string.extension_catalog_context_changed, Toast.LENGTH_SHORT).show()
					applyInstalled(viewModel.readInstalledSources(state.context), adapter)
				} finally {
					busy = false
					if (owner.lifecycle.currentState != Lifecycle.State.DESTROYED && isAdded) render(adapter)
				}
			}
		}

		adapter = CatalogSourcesAdapter(
			onAction = { id, action ->
				val state = installedState
				if (!busy && state != null && viewModel.isCatalogSnapshotCurrent(state)) {
					(activity as? SourcesCatalogActivity)?.openInstalledSource(state.context, id, action)
				} else if (!busy) {
					Toast.makeText(requireContext(), R.string.extension_catalog_context_changed, Toast.LENGTH_SHORT).show()
				}
			},
			onToggle = { id, enabled -> changeSources(id, enabled) },
		)
		binding.sourcesList.layoutManager = LinearLayoutManager(requireContext())
		binding.sourcesList.adapter = adapter
		binding.closeButton.setOnClickListener { dismiss() }
		binding.enableAll.setOnClickListener { changeSources(null, true) }
		binding.disableAll.setOnClickListener { changeSources(null, false) }
		binding.root.requestFocus()
		ViewCompat.setOnApplyWindowInsetsListener(binding.root) { root, insets ->
			root.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
			insets
		}
		binding.searchInput.doAfterTextChanged { render(adapter) }
		binding.searchInput.setOnFocusChangeListener { _, focused ->
			if (focused) (dialog as? BottomSheetDialog)?.behavior?.state = BottomSheetBehavior.STATE_EXPANDED
		}
		val config = resources.configuration
		if (config.screenWidthDp < 360 || config.fontScale >= 1.3f) {
			binding.bulkActions.orientation = LinearLayout.VERTICAL
			listOf(binding.enableAll, binding.disableAll).forEach { button ->
				button.updateLayoutParams<LinearLayout.LayoutParams> {
					width = ViewGroup.LayoutParams.MATCH_PARENT
					weight = 0f
				}
			}
		}
		requireContext().miyorareViewPaletteFromPreferences()?.let { palette ->
			binding.sheetTitle.setTextColor(palette.onSurface)
			binding.extensionTitle.setTextColor(palette.onSurface)
			binding.summary.setTextColor(palette.onSurfaceVariant)
			binding.emptyState.setTextColor(palette.onSurfaceVariant)
			binding.bulkScope.setTextColor(palette.onSurfaceVariant)
			binding.closeButton.iconTint = ColorStateList.valueOf(palette.onSurfaceVariant)
			binding.searchInput.setTextColor(palette.onSurface)
			binding.searchLayout.defaultHintTextColor = ColorStateList.valueOf(palette.onSurfaceVariant)
			binding.searchLayout.boxStrokeColor = palette.primary
			val colors = catalogEnabledColors(palette.primary, palette.onSurface)
			listOf(binding.enableAll, binding.disableAll).forEach {
				it.setTextColor(colors)
				it.strokeColor = colors
			}
		}
		if (installedContext != null) {
			binding.sheetTitle.setText(R.string.extension_catalog_manage_sources_title)
			binding.extensionTitle.text = installedContext.packageName
			applyInstalled(CatalogInstalledState.Loading, adapter)
			viewLifecycleOwner.lifecycleScope.launch {
				viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
					viewModel.observeInstalledSources(installedContext).collect { applyInstalled(it, adapter) }
				}
			}
		} else {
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
						rows = displayRows(preview.sources.map { it to null })
						render(adapter)
					}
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
			if (state == BottomSheetBehavior.STATE_COLLAPSED || state == BottomSheetBehavior.STATE_HIDDEN) {
				state = if (resources.configuration.fontScale >= 1.3f || resources.configuration.screenWidthDp < 360) {
					BottomSheetBehavior.STATE_EXPANDED
				} else BottomSheetBehavior.STATE_HALF_EXPANDED
			}
		}
	}

	companion object {
		private const val TAG = "extension_catalog_sources"
		private const val ARG_PACKAGE = "package"
		private const val ARG_STORE = "store"
		private const val ARG_PRIVATE = "private"
		private const val ARG_INSTALLED = "installed_context"

		fun showPublished(manager: FragmentManager, packageName: String, storeId: String, privateMode: Boolean) {
			if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
			CatalogSourcesSheet().apply {
				arguments = bundleOf(ARG_PACKAGE to packageName, ARG_STORE to storeId, ARG_PRIVATE to privateMode)
			}.show(manager, TAG)
		}

		fun showInstalled(manager: FragmentManager, context: CatalogInstalledContext) {
			if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
			CatalogSourcesSheet().apply {
				arguments = bundleOf(ARG_INSTALLED to context)
			}.show(manager, TAG)
		}
	}
}

internal data class CatalogRowControls(
	val individualEnabled: Boolean,
	val canOpen: Boolean,
	val blockedReasons: List<Int>,
)

internal data class CatalogSourceDisplayRow(
	val source: CatalogPublishedSource,
	val languageLabel: String,
	val languageAutonym: String,
	val showId: Boolean,
	val controls: CatalogRowControls?,
	val actionsEnabled: Boolean = true,
)

internal fun displayRows(sources: List<Pair<CatalogPublishedSource, CatalogRowControls?>>): List<CatalogSourceDisplayRow> {
	val duplicates = sources.groupingBy { it.first.name to it.first.language }.eachCount()
	return sources.map { (source, controls) ->
		CatalogSourceDisplayRow(
			source, getExternalExtensionLanguageDisplayName(source.language),
			getExternalExtensionLanguageAutonym(source.language),
			(duplicates[source.name to source.language] ?: 0) > 1, controls,
		)
	}
}

private fun catalogEnabledColors(enabled: Int, disabledBase: Int) = ColorStateList(
	arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
	intArrayOf(ColorUtils.setAlphaComponent(disabledBase, 153), enabled),
)

internal class CatalogSourcesAdapter(
	private val onAction: (Long, CatalogSourceAction) -> Unit,
	private val onToggle: (Long, Boolean) -> Unit,
) : ListAdapter<CatalogSourceDisplayRow, CatalogSourcesAdapter.Holder>(
	object : DiffUtil.ItemCallback<CatalogSourceDisplayRow>() {
		override fun areItemsTheSame(oldItem: CatalogSourceDisplayRow, newItem: CatalogSourceDisplayRow): Boolean =
			oldItem.source.id == newItem.source.id

		override fun areContentsTheSame(oldItem: CatalogSourceDisplayRow, newItem: CatalogSourceDisplayRow): Boolean =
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
		val config = context.resources.configuration
		val controls = row.controls
		binding.flag.text = getExternalExtensionLanguageFlag(row.source.language)
		binding.sourceName.text = row.source.name
		binding.language.text = if (row.showId) {
			context.getString(R.string.extension_catalog_language_disambiguation, row.languageLabel, row.source.id.toString())
		} else row.languageLabel
		binding.rowActions.isVisible = controls != null
		binding.blockedReason.isVisible = controls?.blockedReasons?.isNotEmpty() == true
		binding.blockedReason.text = controls?.blockedReasons.orEmpty().joinToString(" · ") { context.getString(it) }
		val stack = controls != null && (config.screenWidthDp < 360 || config.fontScale >= 1.3f)
		binding.root.orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
		binding.sourceHeader.updateLayoutParams<LinearLayout.LayoutParams> {
			width = if (stack) ViewGroup.LayoutParams.MATCH_PARENT else 0
			weight = if (stack) 0f else 1f
		}
		binding.rowActions.updateLayoutParams<LinearLayout.LayoutParams> {
			width = if (stack) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
		}
		binding.openSource.isEnabled = controls?.canOpen == true && row.actionsEnabled
		binding.configureSource.isEnabled = controls != null && row.actionsEnabled
		binding.sourceToggle.isEnabled = controls != null && row.actionsEnabled
		binding.sourceToggle.isChecked = controls?.individualEnabled == true
		binding.openSource.contentDescription = context.getString(R.string.extension_catalog_open_accessibility, row.source.name, row.languageLabel)
		binding.configureSource.contentDescription = context.getString(R.string.extension_catalog_settings_accessibility, row.source.name, row.languageLabel)
		binding.sourceToggle.contentDescription = context.getString(R.string.extension_catalog_toggle_accessibility, row.source.name, row.languageLabel)
		binding.openSource.setOnClickListener(if (controls != null) View.OnClickListener { onAction(row.source.id, CatalogSourceAction.OPEN) } else null)
		binding.configureSource.setOnClickListener(if (controls != null) View.OnClickListener { onAction(row.source.id, CatalogSourceAction.SETTINGS) } else null)
		binding.sourceToggle.setOnClickListener(if (controls != null) View.OnClickListener {
			val requested = binding.sourceToggle.isChecked
			binding.sourceToggle.isChecked = controls.individualEnabled
			onToggle(row.source.id, requested)
		} else null)
		context.miyorareViewPaletteFromPreferences()?.let { palette ->
			binding.sourceName.setTextColor(palette.onSurface)
			binding.language.setTextColor(palette.onSurfaceVariant)
			binding.blockedReason.setTextColor(palette.onSurfaceVariant)
			val colors = catalogEnabledColors(palette.primary, palette.onSurface)
			binding.openSource.setTextColor(colors)
			binding.openSource.strokeColor = colors
			binding.configureSource.iconTint = catalogEnabledColors(palette.onSurfaceVariant, palette.onSurface)
			val switchStates = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_checked), intArrayOf())
			binding.sourceToggle.thumbTintList = ColorStateList(switchStates, intArrayOf(
				ColorUtils.setAlphaComponent(palette.onSurface, 153), palette.onPrimary, palette.onSurfaceVariant,
			))
			binding.sourceToggle.trackTintList = ColorStateList(switchStates, intArrayOf(
				palette.surfaceContainerHighest, palette.primary, palette.surfaceContainerHighest,
			))
		}
	}
}
