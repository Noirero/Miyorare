package org.koitharu.kotatsu.local.files

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import java.io.File

@Composable
internal fun AnalysisDialog(access: FileAccess, folder: File, hidden: Boolean, close: () -> Unit) {
	var attempt by remember { mutableIntStateOf(0) }
	key(access, folder, hidden, attempt) {
		FolderScan(access, folder, hidden, close) { attempt++ }
	}
}

@Composable
private fun FolderScan(access: FileAccess, folder: File, hidden: Boolean, close: () -> Unit, retry: () -> Unit) {
	var failed by remember { mutableStateOf(false) }
	val result by produceState<FolderAnalysis?>(null, access, folder, hidden) {
		try {
			value = withContext(Dispatchers.IO) { access.analyze(folder, hidden) }
		} catch (e: CancellationException) {
			throw e
		} catch (_: Exception) {
			failed = true
		}
	}
	val colors = MaterialTheme.colorScheme
	AlertDialog(onDismissRequest = close, containerColor = colors.surfaceContainerHigh,
		title = { Text(stringResource(R.string.fm_analyze), color = colors.primary) },
		text = {
			Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				Text(folder.path, style = MaterialTheme.typography.bodySmall)
				when {
					failed -> Text(stringResource(R.string.fm_unavailable))
					result == null -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.primary,
						trackColor = colors.primaryContainer)
					else -> AnalysisResult(folder, requireNotNull(result), hidden)
				}
			}
		},
		dismissButton = { if (result != null || failed) Action(R.string.fm_rescan, retry) },
		confirmButton = { Action(if (result == null && !failed) R.string.fm_cancel else R.string.fm_close, close) })
}

@Composable
private fun AnalysisResult(folder: File, result: FolderAnalysis, hidden: Boolean) {
	val context = LocalContext.current
	val colors = MaterialTheme.colorScheme
	val kinds = stringArrayResource(R.array.fm_types)
	fun size(bytes: Long) = Formatter.formatFileSize(context, bytes)
	if (result.partial) Text(stringResource(R.string.fm_scan_partial), color = colors.error)
	Text(stringResource(if (hidden) R.string.fm_scope_hidden else R.string.fm_scope_visible))
	Text(stringResource(R.string.fm_scan_time), style = MaterialTheme.typography.bodySmall)
	Text(stringResource(R.string.fm_totals, result.files, result.folders, size(result.bytes)),
		style = MaterialTheme.typography.titleMedium)
	for ((kind, bytes) in result.byKind.entries.sortedByDescending { it.value }) {
		Row {
			Text(kinds[kind.ordinal], Modifier.weight(1f))
			Text(size(bytes))
		}
		if (result.bytes > 0) LinearProgressIndicator(progress = { bytes.toFloat() / result.bytes },
			modifier = Modifier.fillMaxWidth(), color = colors.primary, trackColor = colors.primaryContainer)
	}
	if (result.largest.isNotEmpty()) Text(stringResource(R.string.fm_largest), color = colors.primary)
	for (item in result.largest) Text("${item.file.relativeTo(folder).path} · ${size(item.size)}")
	if (result.possibleCopies.isNotEmpty()) Text(stringResource(R.string.fm_possible_copies), color = colors.primary)
	for ((first, second) in result.possibleCopies) {
		Text("${first.relativeTo(folder).path}\n${second.relativeTo(folder).path}")
	}
	if (result.limitedCopies) Text(stringResource(R.string.fm_copies_limit))
}

// Keep drafts in the Local screen's ViewModel across rotation, never in a saved-state Bundle.
@Composable
internal fun rememberFileEditor(): FileEditorState {
	val scope = rememberCoroutineScope()
	return remember { FileEditorState(scope) }
}

internal class FileEditorState(private val scope: CoroutineScope) {
	var request by mutableStateOf<EditRequest?>(null)
		private set
	var result by mutableStateOf<TextSave?>(null)

	fun open(item: DiskItem) { request = EditRequest(item) }
	fun close() { if (request?.saving != true) request = null }

	fun save(files: DeviceFiles, edit: EditRequest, copyName: String? = null) {
		val document = edit.document ?: return
		if (edit !== request || edit.saving) return
		edit.saving = true
		val text = edit.text
		scope.launch {
			try {
				result = withContext(Dispatchers.IO) {
					val copy = copyName?.let { requireNotNull(edit.item.file.parentFile).child(it) }
					files.saveText(document, text, copy)
				}
				request = null
			} catch (e: Exception) {
				edit.error = e.editorMessage(R.string.fm_save_error)
			} finally {
				edit.saving = false
			}
		}
	}
}

internal class EditRequest(val item: DiskItem) {
	var document by mutableStateOf<TextDocument?>(null)
	var text by mutableStateOf("")
	var saving by mutableStateOf(false)
	var error by mutableIntStateOf(0)
	val dirty get() = document?.text?.let { it != text } == true
}

private fun Exception.editorMessage(fallback: Int) = when (this) {
	is TextTooLarge -> R.string.fm_too_large
	is UnsupportedText -> R.string.fm_binary
	is ExchangeUnavailable -> R.string.fm_exchange_unavailable
	is java.nio.file.FileAlreadyExistsException -> R.string.fm_copy_exists
	is CancellationException -> throw this
	else -> fallback
}

@Composable
internal fun EditorDialog(files: DeviceFiles, editor: FileEditorState, request: EditRequest, properties: DialogProperties) {
	var loaded by remember { mutableStateOf(false) }
	var recovery by remember { mutableStateOf(false) }
	var retry by remember { mutableIntStateOf(0) }
	var copyName by remember { mutableStateOf<String?>(null) }
	val saving = request.saving
	var confirm by remember { mutableStateOf(false) }
	val colors = MaterialTheme.colorScheme
	LaunchedEffect(request, retry, saving) {
		if (saving) return@LaunchedEffect
		loaded = false
		recovery = false
		val previous = request.document
		try {
			val document = withContext(Dispatchers.IO) { files.openText(request.item, previous) }
			if (previous == null) request.text = document.text
			request.document = document
			loaded = true
		} catch (e: Exception) {
			if (e is CancellationException) throw e
			if (previous != null && request.dirty && withContext(Dispatchers.IO) { files.canRecover(previous) }) {
				recovery = true
				loaded = true
			} else request.error = e.editorMessage(R.string.fm_preview_error)
		}
	}
	fun exit() {
		if (saving) return
		if (request.dirty) confirm = true else editor.close()
	}
	Dialog(onDismissRequest = ::exit, properties = properties) {
		Surface(Modifier.fillMaxSize(), color = colors.surface, contentColor = colors.onSurface) {
			Column(Modifier.safeDrawingPadding().imePadding().padding(12.dp),
				verticalArrangement = Arrangement.spacedBy(8.dp)) {
				val document = request.document.takeIf { loaded }
				val oversized = document != null && document.encodedSize(request.text) > TEXT_LIMIT
				Row(verticalAlignment = Alignment.CenterVertically) {
					Action(R.string.fm_close, ::exit)
					Column(Modifier.weight(1f)) {
						Text(document?.item?.file?.name ?: stringResource(R.string.fm_edit_text),
							maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
						document?.item?.file?.parentFile?.let {
							Text(it.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
								style = MaterialTheme.typography.bodySmall)
						}
					}
					if (document?.writable == true && !recovery) {
						Button(onClick = { editor.save(files, request) }, enabled = request.dirty && !saving && !oversized,
							colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary)) {
							Text(stringResource(R.string.fm_save))
						}
					}
				}
				if (oversized) Text(stringResource(R.string.fm_too_large), color = colors.error)
				else if (request.error != 0) Text(stringResource(request.error), color = colors.error)
				if (saving || (!loaded && request.error == 0)) LinearProgressIndicator(Modifier.fillMaxWidth(),
					color = colors.primary, trackColor = colors.primaryContainer)
				if (recovery) Text(stringResource(R.string.fm_recover_draft))
				if (!saving && (recovery || !loaded && request.error != 0)) {
					Action(R.string.fm_retry_open) { request.error = 0; retry++ }
				}
				if (document != null) {
					if (!document.writable) Text(stringResource(when {
						document.journalUnavailable -> R.string.fm_journal_unavailable
						document.item.file.name.equals("index.json", true) -> R.string.fm_reserved_index
						else -> R.string.fm_read_only
					}))
					if (document.writable && request.dirty && !saving && !oversized) {
						Action(R.string.fm_save_copy) { copyName = "" }
					}
					CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
						OutlinedTextField(request.text, { value ->
							if (value.length > TEXT_LIMIT) request.error = R.string.fm_too_large
							else {
								request.text = value
								request.error = 0
							}
						}, modifier = Modifier.fillMaxWidth().weight(1f), readOnly = !document.writable || saving,
							label = { Text(document.charset.name()) },
							colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = colors.primary,
								focusedLabelColor = colors.primary, cursorColor = colors.primary))
					}
				}
			}
		}
		copyName?.let { name ->
			AlertDialog(onDismissRequest = { copyName = null },
				title = { Text(stringResource(R.string.fm_save_copy)) },
				text = {
					CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
						OutlinedTextField(name, { copyName = it }, singleLine = true,
							label = { Text(stringResource(R.string.fm_new_copy_name)) })
					}
				}, confirmButton = {
					TextButton(enabled = name.isNotBlank() && name != request.item.file.name,
						onClick = { copyName = null; editor.save(files, request, name) }) {
						Text(stringResource(R.string.fm_save))
					}
				}, dismissButton = { Action(R.string.fm_cancel) { copyName = null } })
		}
		if (confirm) AlertDialog(onDismissRequest = { confirm = false }, containerColor = colors.surfaceContainerHigh,
			title = { Text(stringResource(R.string.fm_unsaved)) },
			confirmButton = { Action(R.string.fm_discard, editor::close) },
			dismissButton = { Action(R.string.fm_keep_editing) { confirm = false } })
	}
}
