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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import java.io.File

@Composable
internal fun AnalysisDialog(access: FileAccess, folder: File, hidden: Boolean, close: () -> Unit) {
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
internal class FileEditorState {
	var request by mutableStateOf<EditRequest?>(null)
		private set

	fun open(item: DiskItem) { request = EditRequest(item) }
	fun close() { request = null }
}

internal class EditRequest(val item: DiskItem) {
	var document by mutableStateOf<TextDocument?>(null)
	var text by mutableStateOf("")
	val dirty get() = document?.text?.let { it != text } == true
}

private fun Exception.editorMessage(fallback: Int) = when (this) {
	is TextTooLarge -> R.string.fm_too_large
	is UnsupportedText -> R.string.fm_binary
	is CancellationException -> throw this
	else -> fallback
}

@Composable
internal fun EditorDialog(files: DeviceFiles, request: EditRequest, properties: DialogProperties, close: (Boolean) -> Unit) {
	val scope = rememberCoroutineScope()
	var loaded by remember { mutableStateOf(false) }
	var saving by remember { mutableStateOf(false) }
	var confirm by remember { mutableStateOf(false) }
	var error by remember { mutableIntStateOf(0) }
	val colors = MaterialTheme.colorScheme
	LaunchedEffect(request) {
		try {
			val previous = request.document
			val document = withContext(Dispatchers.IO) { files.openText(request.item, previous) }
			if (previous == null) request.text = document.text
			request.document = document
			loaded = true
		} catch (e: Exception) {
			error = e.editorMessage(R.string.fm_preview_error)
		}
	}
	fun exit() {
		if (saving) return
		if (request.dirty) confirm = true else close(false)
	}
	fun save(document: TextDocument) {
		if (saving) return
		saving = true
		val text = request.text
		scope.launch {
			try {
				withContext(Dispatchers.IO) { files.saveText(document, text) }
				close(true)
			} catch (e: Exception) {
				error = e.editorMessage(R.string.fm_save_error)
			} finally {
				saving = false
			}
		}
	}
	Dialog(onDismissRequest = ::exit, properties = properties) {
		Surface(Modifier.fillMaxSize(), color = colors.surface, contentColor = colors.onSurface) {
			Column(Modifier.safeDrawingPadding().imePadding().padding(12.dp),
				verticalArrangement = Arrangement.spacedBy(8.dp)) {
				val document = request.document.takeIf { loaded }
				Row(verticalAlignment = Alignment.CenterVertically) {
					Action(R.string.fm_close, ::exit)
					Text(document?.item?.file?.name ?: stringResource(R.string.fm_edit_text), Modifier.weight(1f),
						maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
					if (document?.writable == true) {
						Button(onClick = { save(document) }, enabled = request.dirty && !saving,
							colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary)) {
							Text(stringResource(R.string.fm_save))
						}
					}
				}
				if (error != 0) Text(stringResource(error), color = colors.error)
				if (saving || (!loaded && error == 0)) LinearProgressIndicator(Modifier.fillMaxWidth(),
					color = colors.primary, trackColor = colors.primaryContainer)
				if (document != null) {
					if (!document.writable) Text(stringResource(R.string.fm_read_only))
					CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
						OutlinedTextField(request.text, { value ->
							if (value.length > TEXT_LIMIT) error = R.string.fm_too_large
							else {
								request.text = value
								error = 0
							}
						}, modifier = Modifier.fillMaxWidth().weight(1f), readOnly = !document.writable || saving,
							label = { Text(document.charset.name()) },
							colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = colors.primary,
								focusedLabelColor = colors.primary, cursorColor = colors.primary))
					}
				}
			}
		}
		if (confirm) AlertDialog(onDismissRequest = { confirm = false }, containerColor = colors.surfaceContainerHigh,
			title = { Text(stringResource(R.string.fm_unsaved)) },
			confirmButton = { Action(R.string.fm_discard) { close(false) } },
			dismissButton = { Action(R.string.fm_keep_editing) { confirm = false } })
	}
}
