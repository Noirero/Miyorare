package org.koitharu.kotatsu.local.ui

import androidx.activity.result.contract.ActivityResultContracts
import android.os.Bundle
import android.content.Intent
import androidx.core.content.FileProvider
import org.koitharu.kotatsu.BuildConfig
import android.widget.EditText
import androidx.core.content.ContextCompat
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.appcompat.view.ActionMode
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.os.OpenDocumentTreeHelper
import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.core.ui.list.FitHeightLinearLayoutManager
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.tryLaunch
import org.koitharu.kotatsu.databinding.FragmentListBinding
import org.koitharu.kotatsu.filter.ui.FilterCoordinator
import org.koitharu.kotatsu.list.ui.MangaListFragment
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.adapter.MangaListAdapter
import org.koitharu.kotatsu.list.ui.adapter.TypedListSpacingDecoration
import org.koitharu.kotatsu.list.ui.adapter.listHeaderAD
import org.koitharu.kotatsu.list.ui.adapter.loadingStateAD
import org.koitharu.kotatsu.list.ui.adapter.smartLocalGroupRowAD
import org.koitharu.kotatsu.list.ui.adapter.smartLocalResumeAD
import org.koitharu.kotatsu.list.ui.adapter.smartLocalSummaryAD
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.size.DynamicItemSizeResolver
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.local.library.*
import org.koitharu.kotatsu.remotelist.ui.RemoteListFragment

class LocalListFragment : MangaListFragment(), FilterCoordinator.Owner {
	override val viewModel by viewModels<LocalListViewModel>()
	override val filterCoordinator get() = viewModel.filterCoordinator
	override fun onCreateAdapter() = MangaListAdapter(
		listener = this,
		coverContext = coverContext,
		sizeResolver = DynamicItemSizeResolver(resources, viewLifecycleOwner, settings, adjustWidth = false),
		localCinematic = true,
	)
	private var overview: FragmentListBinding? = null
	internal var collectionVisible = false
		private set
	private var openCollection: (() -> Unit)? = null
	private var openFiles: (() -> Unit)? = null

	override val recyclerView: RecyclerView?
		get() = if (collectionVisible) super.recyclerView else overview?.recyclerView

	private var scanProgressSnackbar: Snackbar? = null
	private var pendingMoveIds: Set<Long> = emptySet()
	private val moveFolderPicker = OpenDocumentTreeHelper(this) { uri ->
		val selected = pendingMoveIds
		pendingMoveIds = emptySet()
		if (uri != null && selected.isNotEmpty()) viewModel.moveSelected(selected, uri)
	}
	private val pdfPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
		uri?.let(viewModel::importPdf)
	}
	private val folderPicker = OpenDocumentTreeHelper(this) { uri ->
		uri?.let {
			scanProgressSnackbar?.dismiss()
			scanProgressSnackbar = Snackbar.make(requireView(), R.string.smart_local_scan_running, Snackbar.LENGTH_INDEFINITE).also { snackbar -> snackbar.show() }
			viewModel.addFolder(it)
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		arguments = (arguments ?: Bundle()).apply { putString(RemoteListFragment.ARG_SOURCE, LocalMangaSource.name) }
	}

	override fun onViewBindingCreated(binding: FragmentListBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		setupPages(binding)
		addMenuProvider(
			LocalListMenuProvider(
				onImportClick = ::addFolder,
				onPdfClick = { pdfPicker.tryLaunch(arrayOf("application/pdf")) },
				onRefreshClick = viewModel::onRefresh,
				onFoldersClick = ::showFolderManager,
				onFiltersClick = {
					openCollection?.invoke()
					showFilters()
				},
				onRestoreClick = viewModel::requestExclusions,
				onCacheClick = viewModel::requestCoverCacheReport,
			),
		)
		viewModel.coverCacheReport.observeEvent(viewLifecycleOwner) { showCoverCache(it) }
		viewModel.coverCacheCleared.observeEvent(viewLifecycleOwner) {
			Snackbar.make(binding.recyclerView, R.string.smart_local_cover_cache_cleared, Snackbar.LENGTH_SHORT).show()
		}
		viewModel.moveResults.observeEvent(viewLifecycleOwner) { count ->
			Snackbar.make(binding.recyclerView, getString(R.string.smart_local_move_complete, count), Snackbar.LENGTH_LONG).show()
		}
		viewModel.exportedArchives.observeEvent(viewLifecycleOwner) { files ->
			if (files.isNotEmpty()) {
				val uris = ArrayList(files.map { FileProvider.getUriForFile(requireContext(), "${BuildConfig.APPLICATION_ID}.files", it) })
				val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
					type = "application/zip"
					addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
					if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.single())
					else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
				}
				startActivity(Intent.createChooser(intent, getString(R.string.smart_local_export_selected)))
			}
		}
		viewModel.resumeIntent.observeEvent(viewLifecycleOwner) { router.openReader(it) }
		viewModel.scanCompleted.observeEvent(viewLifecycleOwner) { complete ->
			scanProgressSnackbar?.dismiss()
			scanProgressSnackbar = null
			Snackbar.make(binding.recyclerView, if (complete) R.string.smart_local_scan_complete else R.string.smart_local_scan_attention, Snackbar.LENGTH_LONG).show()
		}
		viewModel.bulkDeleteResults.observeEvent(viewLifecycleOwner) { result ->
			val message = getString(R.string.smart_local_bulk_result,
				result.requested, result.succeeded, result.failed)
			Snackbar.make(binding.recyclerView, message, Snackbar.LENGTH_LONG).show()
		}
		viewModel.exclusions.observeEvent(viewLifecycleOwner) { exclusions ->
			val entries = exclusions.entries.toList()
			MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(R.string.smart_local_restore)
				.setItems(entries.map { it.value }.toTypedArray()) { _, index -> viewModel.restore(entries[index].key) }
				.setNegativeButton(android.R.string.cancel, null).show()
		}
	}

	private fun setupPages(binding: FragmentListBinding) {
		// Keep the original list, selection controller and book navigation on the collection page.
		val collection = binding.swipeRefreshLayout
		binding.root.removeView(collection)
		collection.pauseIndicatorWhenIdle()
		val background = ContextCompat.getColor(requireContext(), R.color.smart_local_ink)
		binding.recyclerView.setBackgroundColor(background)
		val main = FragmentListBinding.inflate(layoutInflater, binding.root, false)
		overview = main
		val rows = BaseListAdapter<ListModel>()
			.addDelegate(ListItemType.STATE_LOADING, loadingStateAD())
			.addDelegate(ListItemType.SMART_LOCAL_PANEL, smartLocalSummaryAD(this,
				manageFiles = { openFiles?.invoke() },
				viewCollection = { openCollection?.invoke() },
			))
			.addDelegate(ListItemType.HEADER, listHeaderAD(this, localCinematic = true))
			.addDelegate(ListItemType.SMART_LOCAL_RESUME, smartLocalResumeAD(this))
			.addDelegate(ListItemType.SMART_LOCAL_GROUP_ROW, smartLocalGroupRowAD(this))
		with(main.recyclerView) {
			id = R.id.smart_local_overview_list
			setBackgroundColor(background)
			layoutManager = FitHeightLinearLayoutManager(context)
			addItemDecoration(TypedListSpacingDecoration(context, false))
			adapter = rows
		}
		main.swipeRefreshLayout.id = R.id.smart_local_overview_refresh
		main.swipeRefreshLayout.pauseIndicatorWhenIdle()
		main.swipeRefreshLayout.setOnRefreshListener(viewModel::onRefresh)
		viewModel.overview.observe(viewLifecycleOwner, rows)

		val lifecycleState = viewLifecycleOwner.lifecycle.currentStateFlow
		binding.root.addView(ComposeView(requireContext()).apply {
			id = R.id.smart_local_pager
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				LocalFilesPager(
					files = viewModel.deviceFiles,
					editor = viewModel.fileEditor,
					overview = main.root,
					collection = collection,
					resumed = lifecycleState.collectAsState().value == Lifecycle.State.RESUMED,
					onOpenActions = { collectionAction, filesAction ->
						openCollection = collectionAction
						openFiles = filesAction
					},
					onPickFolder = ::addFolder,
					onPageSettled = { showingCollection ->
						if (collectionVisible && !showingCollection) {
							clearListSelection()
							if (collection.hasFocus()) {
								ViewCompat.getWindowInsetsController(collection)?.hide(WindowInsetsCompat.Type.ime())
								collection.clearFocus()
							}
						}
						collectionVisible = showingCollection
					},
				)
			}
		})
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val remaining = super.onApplyWindowInsets(v, insets)
		viewBinding?.recyclerView?.run {
			overview?.recyclerView?.setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom)
		}
		return remaining
	}

	override fun onLoadingStateChanged(isLoading: Boolean) {
		super.onLoadingStateChanged(isLoading)
		overview?.swipeRefreshLayout?.run {
			isEnabled = isRefreshing || isSwipeRefreshEnabled && !isLoading
			if (!isLoading) isRefreshing = false
		}
	}

	override fun onDestroyView() {
		overview = null
		collectionVisible = false
		openCollection = null
		openFiles = null
		scanProgressSnackbar?.dismiss()
		scanProgressSnackbar = null
		super.onDestroyView()
	}

	override fun onEmptyActionClick() = addFolder()
	override fun onFilterClick(view: View?) = showFilters()
	override fun onSmartLocalQueryChanged(query: String) = viewModel.setLocalQuery(query)
	override fun onSmartLocalGroupSelected(name: String) = showGroupCollection(name)
	override fun onSmartLocalFilterClick(view: View) = showFilters()
	override fun onSmartLocalTypeChanged(type: LocalContentType?) = viewModel.setContentType(type)
	override fun onSmartLocalResume(manga: org.koitharu.kotatsu.parsers.model.Manga) = viewModel.resume(manga)
	override fun onSmartLocalSortClick(view: View) = showSort()
	override fun onSmartLocalListModeChanged(mode: org.koitharu.kotatsu.core.prefs.ListMode) = viewModel.setLocalListMode(mode)
	override fun onSmartLocalManageFoldersClick(view: View) = showFolderManager()
	override fun onScrolledToEnd() = Unit

	override fun onListHeaderClick(item: ListHeader, view: View) {
		when (val action = item.payload) {
			LocalLibraryAction.ContinueAll -> viewModel.showAllContinueReading()
			LocalLibraryAction.Restore -> viewModel.requestExclusions()
			LocalLibraryAction.Groups -> showGroups()
			LocalLibraryAction.ToggleGroups -> viewModel.toggleGroups()
			is LocalLibraryAction.GroupCard -> showGroupCollection(action.name)
			is LocalLibraryAction.Acknowledge -> viewModel.acknowledgeDiscoveries(action.ids)
			is LocalLibraryAction.Diagnosis -> showDiagnosis(action.issue)
			is List<*> -> {
				val diagnoses = action.filterIsInstance<LocalDiagnosis>()
				MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(R.string.smart_local_diagnosis)
					.setItems(diagnoses.map { diagnosisLabel(it) }.toTypedArray()) { _, i -> showDiagnosis(diagnoses[i]) }
					.setNegativeButton(android.R.string.cancel, null).show()
			}
		}
	}

	override fun onCreateActionMode(controller: ListSelectionController, menuInflater: MenuInflater, menu: Menu): Boolean {
		menuInflater.inflate(R.menu.mode_local, menu)
		menu.add(Menu.NONE, R.id.action_smart_local_info, 90, R.string.smart_local_information)
		return super.onCreateActionMode(controller, menuInflater, menu)
	}

	override fun onPrepareActionMode(controller: ListSelectionController, mode: ActionMode?, menu: Menu): Boolean {
		val result = super.onPrepareActionMode(controller, mode, menu)
		menu.findItem(R.id.action_share)?.isVisible = false
		menu.findItem(R.id.action_smart_local_info)?.apply {
			val id = selectedItemsIds.singleOrNull()
			isVisible = id != null
			val pdf = id != null && viewModel.library.state.value.books.firstOrNull { it.id == id }?.hasPdf == true
			setTitle(if (pdf) R.string.pdf_file_info else R.string.smart_local_information)
		}
		return result
	}

	override fun onActionItemClicked(controller: ListSelectionController, mode: ActionMode?, item: MenuItem): Boolean = when (item.itemId) {
		R.id.action_remove -> { showDeletionChoices(selectedItemsIds, mode); true }
		R.id.action_smart_local_deselect -> { controller.clear(); true }
		R.id.action_smart_local_refresh_selected -> { viewModel.refreshSelected(controller.snapshot()); mode?.finish(); true }
		R.id.action_smart_local_edit_authors -> { showBulkAuthorEditor(controller.snapshot(), mode); true }
		R.id.action_smart_local_edit_text -> { showBulkTextEditor(controller.snapshot(), mode); true }
		R.id.action_smart_local_create_group -> { showCreateGroup(controller.snapshot(), mode); true }
		R.id.action_smart_local_add_group -> { showAddGroup(controller.snapshot(), mode); true }
		R.id.action_smart_local_ungroup -> { viewModel.ungroup(controller.snapshot()); mode?.finish(); true }
		R.id.action_smart_local_export -> { viewModel.exportSelected(controller.snapshot()); mode?.finish(); true }
		R.id.action_smart_local_move -> {
			pendingMoveIds = controller.snapshot()
			if (!moveFolderPicker.tryLaunch(null)) {
				pendingMoveIds = emptySet()
				Snackbar.make(requireView(), R.string.operation_not_supported, Snackbar.LENGTH_LONG).show()
			}
			mode?.finish()
			true
		}
		R.id.action_smart_local_info -> {
			viewModel.library.state.value.books.firstOrNull { it.id in selectedItemsIds }?.let(::showInformation)
			true
		}
		else -> super.onActionItemClicked(controller, mode, item)
	}

	private fun addFolder() {
		if (!folderPicker.tryLaunch(null)) Snackbar.make(requireView(), R.string.operation_not_supported, Snackbar.LENGTH_LONG).show()
	}

	private fun showFolderManager() {
		val roots = viewModel.library.state.value.roots
		val labels = roots.map { it.name } + getString(R.string.smart_local_add_folder)
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(R.string.smart_local_manage_folders)
			.setItems(labels.toTypedArray()) { _, index ->
				if (index == roots.size) addFolder() else showFolderActions(roots[index])
			}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showFolderActions(root: LocalFolder) {
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(root.name)
			.setItems(arrayOf(getString(R.string.rescan), getString(R.string.smart_local_detach))) { _, index ->
				if (index == 0) viewModel.onRefresh() else MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
					.setTitle(R.string.smart_local_detach).setMessage(R.string.smart_local_detach_message)
					.setPositiveButton(R.string.smart_local_detach) { _, _ -> viewModel.removeFolder(root.uri) }
					.setNegativeButton(android.R.string.cancel, null).show()
			}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showBulkTextEditor(ids: Set<Long>, mode: ActionMode?) {
		if (ids.isEmpty()) return
		val fields = arrayOf(getString(R.string.smart_local_edit_title), getString(R.string.smart_local_edit_description),
			getString(R.string.smart_local_reset_text))
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
			.setTitle(R.string.smart_local_edit_text)
			.setItems(fields) { _, selected ->
				if (selected == 2) {
					MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
						.setTitle(R.string.smart_local_reset_text)
						.setMessage(getString(R.string.smart_local_bulk_edit_count, ids.size))
						.setPositiveButton(android.R.string.ok) { _, _ -> viewModel.resetTextMetadata(ids); mode?.finish() }
						.setNegativeButton(android.R.string.cancel, null).show()
				} else {
				val input = EditText(requireContext()).apply { setSingleLine(selected == 0) }
				MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
					.setTitle(fields[selected])
					.setMessage(getString(R.string.smart_local_bulk_edit_count, ids.size))
					.setView(input)
					.setPositiveButton(android.R.string.ok) { _, _ ->
						val value = input.text.toString()
						if (selected == 0) viewModel.updateTextMetadata(ids, value, null)
						else viewModel.updateTextMetadata(ids, null, value)
						mode?.finish()
					}
					.setNegativeButton(android.R.string.cancel, null).show()
				}
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showCreateGroup(ids: Set<Long>, mode: ActionMode?) {
		if (ids.isEmpty()) return
		val input = EditText(requireContext()).apply { hint = getString(R.string.smart_local_group_name); setSingleLine(true) }
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
			.setTitle(R.string.smart_local_create_group).setView(input)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				val name = input.text.toString().trim()
				if (name.isNotEmpty() && name.length <= 80) { viewModel.createGroup(name, ids); mode?.finish() }
			}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showAddGroup(ids: Set<Long>, mode: ActionMode?) {
		val groups = viewModel.library.groups().keys.sorted()
		if (groups.isEmpty()) { showCreateGroup(ids, mode); return }
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
			.setTitle(R.string.smart_local_add_group).setItems(groups.toTypedArray()) { _, index ->
				viewModel.addToGroup(groups[index], ids); mode?.finish()
			}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showGroupCollection(name: String?) {
		viewModel.setGroupFilter(name)
		openCollection?.invoke()
	}

	private fun showGroups() {
		val groups = viewModel.library.groups()
		val names = groups.keys.sorted()
		val labels = arrayOf(getString(R.string.smart_local_all_groups)) + names.map { it + " (" + (groups[it]?.size ?: 0) + ")" }
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
			.setTitle(R.string.smart_local_manage_groups).setItems(labels) { _, index ->
				if (index == 0) showGroupCollection(null) else {
					val name = names[index - 1]
					MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
						.setTitle(name).setItems(arrayOf(getString(R.string.smart_local_show_group), getString(R.string.smart_local_rename_group), getString(R.string.smart_local_delete_group))) { _, choice ->
							when (choice) {
								0 -> showGroupCollection(name)
								1 -> showRenameGroup(name)
								else -> {
									MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
										.setTitle(R.string.smart_local_delete_group).setMessage(R.string.smart_local_delete_group_message)
										.setPositiveButton(android.R.string.ok) { _, _ -> viewModel.deleteGroup(name) }
										.setNegativeButton(android.R.string.cancel, null).show()
								}
							}
						}.setNegativeButton(android.R.string.cancel, null).show()
				}
			}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showRenameGroup(name: String) {
		val input = EditText(requireContext()).apply { setText(name); setSingleLine(true) }
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
			.setTitle(R.string.smart_local_rename_group).setView(input)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				val renamed = input.text.toString().trim()
				if (renamed.isNotEmpty() && renamed.length <= 80) viewModel.renameGroup(name, renamed)
			}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showBulkAuthorEditor(ids: Set<Long>, mode: ActionMode?) {
		if (ids.isEmpty()) return
		val input = EditText(requireContext()).apply {
			hint = getString(R.string.smart_local_authors_hint)
			setSingleLine(false)
			setPadding(48, 24, 48, 24)
		}
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
			.setTitle(R.string.smart_local_edit_authors)
			.setMessage(getString(R.string.smart_local_authors_warning, ids.size))
			.setView(input)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				viewModel.updateAuthors(ids, input.text.toString())
				mode?.finish()
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showDeletionChoices(ids: Set<Long>, mode: ActionMode?) {
		if (ids.isEmpty()) return
		showLocalLibraryDeletionDialog(requireContext(),
			{ viewModel.delete(ids, false); mode?.finish() },
			{ viewModel.delete(ids, true); mode?.finish() }, ids.size)
	}

	private fun showFilters() {
		val options = arrayOf(getString(R.string.smart_local_reading_filter),
			getString(R.string.smart_local_extensions), getString(R.string.smart_local_restore),
            getString(R.string.pdf_filter_format))
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(R.string.filter).setItems(options) { _, index ->
			when (index) {
				0 -> MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(options[0])
					.setSingleChoiceItems(resources.getStringArray(R.array.smart_local_reading_filters), viewModel.library.readingFilter.ordinal) { dialog, choice ->
						viewModel.updateOptions(viewModel.library.showExtensions, LocalReadingFilter.entries[choice], viewModel.library.sort); dialog.dismiss()
					}.setNegativeButton(android.R.string.cancel, null).show()
				1 -> MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(options[1])
					.setSingleChoiceItems(arrayOf(getString(R.string.smart_local_extension_off), getString(R.string.smart_local_extension_on)),
						if (viewModel.library.showExtensions) 1 else 0) { dialog, choice ->
						viewModel.updateOptions(choice == 1, viewModel.library.readingFilter, viewModel.library.sort); dialog.dismiss()
					}.setNegativeButton(android.R.string.cancel, null).show()
				2 -> viewModel.requestExclusions()
                3 -> MaterialAlertDialogBuilder(requireContext()).setTitle(options[3])
                    .setSingleChoiceItems(arrayOf(getString(R.string.pdf_all_formats), getString(R.string.pdf_format)),
                        if (viewModel.pdfOnly) 1 else 0) { dialog, choice ->
                        viewModel.filterPdf(choice == 1)
                        dialog.dismiss()
                    }.show()
			}
		}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showSort() {
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(R.string.sort_order)
			.setSingleChoiceItems(resources.getStringArray(R.array.smart_local_sorts), viewModel.library.sort.ordinal) { dialog, choice ->
				viewModel.updateOptions(viewModel.library.showExtensions, viewModel.library.readingFilter, LocalLibrarySort.entries[choice])
				dialog.dismiss()
			}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun diagnosisLabel(issue: LocalDiagnosis): String {
		val status = when (issue.reason) {
			"review" -> R.string.smart_local_needs_review
			"unavailable" -> R.string.smart_local_unavailable
			"unreadable" -> R.string.smart_local_unreadable
			else -> R.string.smart_local_unsupported
		}
		return "${issue.node?.name ?: viewModel.library.state.value.roots.firstOrNull { it.uri == issue.rootUri }?.name.orEmpty()} • ${getString(status)}"
	}

	private fun showDiagnosis(issue: LocalDiagnosis) {
		val builder = MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(diagnosisLabel(issue))
			.setNegativeButton(android.R.string.cancel, null)
		if (issue.candidates.isNotEmpty()) builder.setItems(issue.candidates.map { it.name }.toTypedArray()) { _, i ->
			MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(R.string.smart_local_confirm_boundary)
				.setMessage(getString(R.string.smart_local_confirm_boundary_message, issue.candidates[i].name))
				.setPositiveButton(android.R.string.ok) { _, _ -> viewModel.confirmFolder(issue, issue.candidates[i]) }
				.setNegativeButton(android.R.string.cancel, null).show()
		} else builder.setMessage(getString(R.string.smart_local_diagnosis_message, issue.node?.uri ?: issue.rootUri))
		builder.show()
	}

	private fun showCoverCache(report: SmartLocalCoverCacheReport) {
		val storage = report.storage
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(R.string.smart_local_cover_cache)
			.setMessage(getString(R.string.smart_local_cover_cache_summary,
				android.text.format.Formatter.formatFileSize(requireContext(), storage.bytes), storage.entries))
			.setPositiveButton(R.string.smart_local_cover_cache_clear) { _, _ ->
				MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(R.string.smart_local_cover_cache_clear)
					.setMessage(R.string.smart_local_cover_cache_clear_message)
					.setPositiveButton(R.string.smart_local_cover_cache_clear) { _, _ -> viewModel.clearCoverCache() }
					.setNegativeButton(android.R.string.cancel, null).show()
			}.setNeutralButton(R.string.smart_local_cover_cache_diagnostics) { _, _ -> showCoverDiagnostics(report) }
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showCoverDiagnostics(report: SmartLocalCoverCacheReport) {
		val text = buildString {
			appendLine("${report.storage.entries} thumbnails · ${report.storage.bytes} bytes")
			appendLine("Entry bytes median/p90/p95: ${report.storage.medianEntryBytes}/${report.storage.p90EntryBytes}/${report.storage.p95EntryBytes}")
			for ((reason, count) in report.diagnostics.counts) if (count > 0) appendLine("$reason: $count")
			for (event in report.diagnostics.recent.takeLast(12)) {
				appendLine("${event.reason} ${event.cacheKey?.take(12).orEmpty()} ${event.sourceKind.orEmpty()} candidate=${event.candidateIndex} bytes=${event.entryBytes} sourceBytes=${event.sourceBytes} ms=${event.elapsedNanos / 1_000_000}")
			}
		}
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog).setTitle(R.string.smart_local_cover_cache_diagnostics)
			.setMessage(text).setPositiveButton(android.R.string.ok, null)
			.setNeutralButton(R.string.smart_local_cover_cache_reset_measurement) { _, _ -> viewModel.resetCoverDiagnostics() }.show()
	}

	private fun showInformation(book: LocalBook) {
		val location = if (book.hasPdf) book.node.name + "\n" + book.node.uri else book.node.uri
		MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Miyorare_SmartLocalDialog)
			.setTitle(if (book.hasPdf) R.string.pdf_file_info else R.string.smart_local_information)
			.setMessage(getString(R.string.smart_local_information_message_localized, location,
				resources.getQuantityString(R.plurals.smart_local_chapters, book.chapters.size, book.chapters.size),
				android.text.format.Formatter.formatFileSize(requireContext(), book.size),
				java.text.DateFormat.getDateTimeInstance().format(java.util.Date(book.scannedAt)),
				resources.getQuantityString(R.plurals.smart_local_ignored_files, book.ignored, book.ignored)))
			.setPositiveButton(android.R.string.ok, null).show()
	}
}
