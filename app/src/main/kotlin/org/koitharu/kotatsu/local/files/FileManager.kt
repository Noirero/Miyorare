package org.koitharu.kotatsu.local.files

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.FileProvider
import androidx.core.content.edit
import kotlinx.coroutines.*
import org.json.JSONArray
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.isPrivateFavouritesHost
import java.io.File
import java.text.DateFormat
import java.util.Date

private const val GRID = "device_files_grid"
private const val HIDDEN = "device_files_hidden"
private const val SORT = "device_files_order"
private const val RECENT = "recent"
private const val STARS = "stars"

private data class Clipboard(val items: List<DiskItem>, val cut: Boolean)
private data class Prompt(val label: Int, val initial: String, val confirm: (String) -> Unit)
private data class Conflict(val file: File, val generation: Long, val answer: CompletableDeferred<Collision>)
private data class Progress(val item: Int, val total: Int, val bytes: Long = 0)
private data class Page(
	val access: FileAccess,
	val rows: List<DiskItem>,
	val recent: List<File>,
	val bookmarks: List<File>,
	val trash: List<FileRecord>,
	val pending: Boolean,
	val partial: Boolean,
)

internal fun fileManagerDialog(privateHost: Boolean) = DialogProperties(
	usePlatformDefaultWidth = false,
	securePolicy = if (privateHost) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
)

// Validation strips broad storage permissions from the installed manifest.
internal fun storagePermission(sdk: Int, declared: Array<String>?): String? {
	val permission = if (sdk >= 30) Manifest.permission.MANAGE_EXTERNAL_STORAGE else Manifest.permission.WRITE_EXTERNAL_STORAGE
	return permission.takeIf { declared?.contains(it) == true }
}

@Suppress("DEPRECATION")
private fun Context.storagePermission(): String? = try {
	val info = packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
	storagePermission(Build.VERSION.SDK_INT, info.requestedPermissions)
} catch (_: PackageManager.NameNotFoundException) {
	null
} catch (_: SecurityException) {
	null
}

@Composable
internal fun FileAccessPrompt(permission: String?, attempted: Boolean, request: (String) -> Unit, pickFolder: () -> Unit) {
	Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
		val message = when {
			permission == null -> R.string.fm_permission_missing
			attempted -> R.string.fm_permission_denied
			else -> R.string.fm_permission
		}
		Text(stringResource(message))
		if (permission != null) {
			Button(onClick = { request(permission) }) { Text(stringResource(R.string.fm_allow)) }
		}
		Text(stringResource(R.string.fm_folder_scope))
		OutlinedButton(onClick = pickFolder) { Text(stringResource(R.string.fm_pick_folder)) }
	}
}

@Composable
internal fun FileManager(files: DeviceFiles, resumed: Boolean, onPickFolder: () -> Unit, close: () -> Unit) {
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	val revision by files.revision.collectAsState()
	var refresh by remember { mutableIntStateOf(0) }
	val permitted = remember(resumed, refresh) { resumed && files.permitted() }
	var folder by rememberSaveable { mutableStateOf<File?>(null) }
	var query by remember { mutableStateOf("") }
	var filter by remember { mutableStateOf(FileKind.ALL) }
	var grid by remember { mutableStateOf(files.settings.getBoolean(GRID, false)) }
	var hidden by remember { mutableStateOf(files.settings.getBoolean(HIDDEN, false)) }
	var order by remember {
		mutableStateOf(FileOrder.entries.getOrNull(files.settings.getInt(SORT, 0)) ?: FileOrder.NAME)
	}
	var page by remember(folder, query, filter, hidden, order, revision, resumed, refresh) { mutableStateOf<Page?>(null) }
	var loadError by remember(folder, query, filter, revision, resumed, refresh) { mutableStateOf(false) }
	var selected by remember(folder, query, filter, revision, resumed, refresh) { mutableStateOf(setOf<DiskItem>()) }
	var clipboard by remember { mutableStateOf<Clipboard?>(null) }
	var prompt by remember(revision, resumed) { mutableStateOf<Prompt?>(null) }
	var preview by remember(revision, resumed) { mutableStateOf<DiskItem?>(null) }
	var detail by remember(revision, resumed) { mutableStateOf<String?>(null) }
	var deleting by remember(revision, resumed) { mutableStateOf(false) }
	var purging by remember(revision, resumed) { mutableStateOf<Pair<FileRecord, TreeProof>?>(null) }
	var conflict by remember { mutableStateOf<Conflict?>(null) }
	var progress by remember { mutableStateOf<Progress?>(null) }
	var active by remember { mutableStateOf<Job?>(null) }
	var failed by remember { mutableStateOf(false) }
	val dir = folder
	var attempted by rememberSaveable { mutableStateOf(false) }
	var unavailable by remember { mutableStateOf(false) }
	val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
		attempted = true
		refresh++
	}
	val legacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
		attempted = true
		refresh++
	}

	LaunchedEffect(dir, query, filter, order, hidden, revision, resumed, refresh) {
		if (!permitted || revision.mutations != 0) return@LaunchedEffect
		loadError = false
		try {
			if (query.isNotEmpty()) delay(200)
			page = withContext(Dispatchers.IO) {
				val access = files.access()
				val places = files.places
				val history = JSONArray(places.getString(RECENT, "[]").orEmpty())
				val recent = List(history.length()) { history.getString(it) }
				fun visible(paths: Collection<String>) = paths.map(::File).filter { access.allows(it) && it.isDirectory }
				var partial = false
				val rows = if (dir == null) emptyList() else access.list(dir, query, filter, order, hidden) { partial = true }
				if (dir != null && query.isEmpty()) {
					places.edit { putString(RECENT, JSONArray((listOf(dir.path) + recent).distinct().take(8)).toString()) }
				}
				val bookmarks = visible(places.getStringSet(STARS, emptySet()).orEmpty())
				Page(access, rows, if (dir == null) visible(recent) else emptyList(), bookmarks,
					if (dir == null) files.trash(access) else emptyList(), files.pending(), partial)
			}
		} catch (e: CancellationException) {
			throw e
		} catch (_: Exception) {
			loadError = true
		}
	}

	fun navigate(to: File?) {
		query = ""
		filter = FileKind.ALL
		selected = emptySet()
		folder = to
	}
	fun back() {
		when {
			active != null -> active?.cancel()
			selected.isNotEmpty() -> selected = emptySet()
			query.isNotEmpty() || filter != FileKind.ALL -> navigate(dir)
			dir != null -> navigate(if (dir in page?.access?.volumes.orEmpty() || page == null) null else dir.parentFile)
			else -> close()
		}
	}
	fun run(total: Int = 1, action: suspend () -> Unit) {
		if (active != null) return
		progress = Progress(1, total)
		active = scope.launch(start = CoroutineStart.LAZY) {
			try {
				action()
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				failed = true
			} finally {
				conflict = null
				active = null
				progress = null
				refresh++
			}
		}
		active?.start()
	}
	fun perform(items: List<suspend FileOperations.() -> Unit>) = run(items.size) {
		for ((i, action) in items.withIndex()) {
			progress = Progress(i + 1, items.size)
			withContext(Dispatchers.IO) {
				files.operate(conflict = { target, generation ->
					val request = Conflict(target, generation, CompletableDeferred())
					withContext(Dispatchers.Main) { conflict = request }
					request.answer.await()
				}, progress = { bytes ->
					val old = progress
					if (old != null && bytes - old.bytes >= 256 * 1024) progress = old.copy(bytes = bytes)
				}, action = action)
			}
		}
		clipboard = null
	}
	fun single(action: suspend FileOperations.() -> Unit) = perform(listOf(action))
	fun external(items: List<DiskItem>, share: Boolean) = run {
		val (access, intent) = withContext(Dispatchers.IO) {
			val access = files.access()
			items.forEach { access.verify(it) }
			access to externalIntent(context, items, share)
		}
		access.checkCurrent()
		context.startActivity(Intent.createChooser(intent, null))
	}
	fun open(item: DiskItem) {
		when {
			item.directory -> navigate(item.file)
			item.canPreview() -> preview = item
			else -> external(listOf(item), false)
		}
	}
	val data = page
	val batch = remember(selected) {
		// Search results can include both a directory and some of its descendants.
		val directories = selected.filter { it.directory }.mapTo(HashSet()) { it.file }
		selected.filter { entry -> generateSequence(entry.file.parentFile) { it.parentFile }.none { it in directories } }
	}
	val one = batch.singleOrNull()
	val properties = fileManagerDialog(context.isPrivateFavouritesHost())
	Dialog(onDismissRequest = ::back, properties = properties) {
		Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
			Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 12.dp)) {
				Row(verticalAlignment = Alignment.CenterVertically) {
					TextButton(onClick = ::back) { Text(stringResource(R.string.fm_back)) }
					Text(stringResource(R.string.fm_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
					TextButton(onClick = close, enabled = active == null) { Text(stringResource(R.string.fm_close)) }
				}
				when {
					!resumed -> Unit
					!permitted -> FileAccessPrompt(
						permission = if (unavailable) null else remember(context) { context.storagePermission() },
						attempted = attempted,
						request = { permission ->
							try {
								if (Build.VERSION.SDK_INT >= 30) launcher.launch(
									Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
								) else legacy.launch(permission)
							} catch (_: ActivityNotFoundException) {
								unavailable = true
							} catch (_: SecurityException) {
								unavailable = true
							}
						},
						pickFolder = {
							close()
							onPickFolder()
						},
					)
					loadError -> {
						Text(stringResource(R.string.fm_unavailable))
						Action(R.string.fm_refresh) { refresh++ }
					}
					dir == null && data != null -> LazyColumn {
						item { Heading(R.string.fm_home) }
						items(data.access.volumes) { root ->
							TextButton(onClick = { navigate(root) }) {
								Text(if (root == data.access.volumes.first()) stringResource(R.string.fm_internal)
								else stringResource(R.string.fm_sd, root.name))
							}
						}
						for ((label, list) in listOf(R.string.fm_bookmarks to data.bookmarks, R.string.fm_recent to data.recent)) {
							if (list.isNotEmpty()) item { Heading(label) }
							items(list) { TextButton(onClick = { navigate(it) }) { Text(it.path) } }
						}
						item { Heading(R.string.fm_trash) }
						if (data.pending) item {
							Text(stringResource(R.string.fm_pending))
							Action(R.string.fm_refresh) { refresh++ }
						}
						if (data.trash.isEmpty()) item { Text(stringResource(R.string.fm_empty)) }
						else item { Text(stringResource(R.string.fm_retention)) }
						for ((volume, records) in data.trash.groupBy { data.access.volume(it.original) }) {
							item {
								val total = records.sumOf { it.proof?.bytes ?: 0L }
								HeadingText(stringResource(R.string.fm_retained, volume.path, Formatter.formatFileSize(context, total)))
							}
							items(records) { item ->
								val kind = when {
									item.proof == null -> R.string.fm_legacy
									item.change.backup -> R.string.fm_backup
									item.change.target != null -> R.string.fm_moved
									else -> R.string.fm_deleted
								}
								Text(item.original.path)
								Text(stringResource(kind) + (item.proof?.let { " · " + Formatter.formatFileSize(context, it.bytes) } ?: ""))
								Strip {
									Action(R.string.fm_restore) { single { restore(item.stored, item.original, item.owned) } }
									Action(R.string.fm_purge) { run {
										val proof = withContext(Dispatchers.IO) { files.inspect(item) }
										data.access.checkCurrent()
										purging = item to proof
									} }
								}
							}
						}
					}
					dir != null -> {
						Strip {
							Action(R.string.fm_home) { navigate(null) }
							if (data != null) {
								val root = data.access.volume(dir)
								val crumbs = generateSequence(dir) { if (it == root) null else it.parentFile }.toList()
								for (crumb in crumbs.asReversed()) TextButton(onClick = { navigate(crumb) }) {
									Text("› " + if (crumb == data.access.volumes.first()) stringResource(R.string.fm_internal) else crumb.name)
								}
							}
						}
						OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
							label = { Text(stringResource(R.string.fm_search)) },
							trailingIcon = { if (query.isNotEmpty()) Action(R.string.fm_cancel) { query = "" } })
						Strip {
							val types = stringArrayResource(R.array.fm_types)
							for (kind in FileKind.entries) FilterChip(
								selected = filter == kind, onClick = { filter = kind }, label = { Text(types[kind.ordinal]) },
							)
						}
						if (data == null) {
							LinearProgressIndicator(Modifier.fillMaxWidth())
						} else {
							key(batch.isEmpty()) {
								Strip {
									if (batch.isEmpty()) {
										clipboard?.let { clip ->
											Button(onClick = {
												perform(clip.items.map { item -> { paste(item, dir.child(item.file.name), clip.cut) } })
											}) { Text(stringResource(R.string.fm_paste, clip.items.size)) }
											Action(R.string.fm_cancel) { clipboard = null }
										}
										ViewMenu(grid, hidden, order, { newGrid ->
											grid = newGrid
											files.settings.edit { putBoolean(GRID, newGrid) }
										}, { newHidden ->
											hidden = newHidden
											files.settings.edit { putBoolean(HIDDEN, newHidden) }
										}, { sort ->
											order = sort
											files.settings.edit { putInt(SORT, sort.ordinal) }
										})
										Action(R.string.fm_new_folder) {
											prompt = Prompt(R.string.fm_new_folder, "") { single { create(dir.child(it), true) } }
										}
										Action(R.string.fm_new_file) {
											prompt = Prompt(R.string.fm_new_file, "") { single { create(dir.child(it), false) } }
										}
										val starred = dir in data.bookmarks
										Action(if (starred) R.string.fm_unbookmark else R.string.fm_bookmark) {
											val stars = files.places.getStringSet(STARS, emptySet()).orEmpty()
											files.places.edit { putStringSet(STARS, if (starred) stars - dir.path else stars + dir.path) }
											refresh++
										}
										Action(R.string.fm_refresh) { refresh++ }
									} else {
										Text("${batch.size}")
										Action(R.string.fm_cancel) { selected = emptySet() }
										Action(R.string.fm_copy) { clipboard = Clipboard(batch, false); selected = emptySet() }
										Action(R.string.fm_cut) { clipboard = Clipboard(batch, true); selected = emptySet() }
										Action(R.string.fm_delete) { deleting = true }
										if (one != null) {
											Action(R.string.fm_rename) {
												prompt = Prompt(R.string.fm_rename, one.file.name) { name ->
													single { paste(one, requireNotNull(one.file.parentFile).child(name), true) }
												}
											}
											Action(R.string.fm_info) { run {
												detail = withContext(Dispatchers.IO) { details(context, files.access(), one) }
											} }
											Action(R.string.fm_path) { run {
												val access = withContext(Dispatchers.IO) { files.access().also { it.verify(one) } }
												access.checkCurrent()
												requireNotNull(context.getSystemService(ClipboardManager::class.java))
													.setPrimaryClip(ClipData.newPlainText(null, one.file.path))
											} }
											if (!one.directory) {
												Action(R.string.fm_open) { external(batch, false) }
												if (one.file.isZip()) Action(R.string.fm_extract) {
													single { extract(one, dir.child(one.file.nameWithoutExtension)) }
												}
											}
										}
										if (batch.none { it.directory }) Action(R.string.fm_share) { external(batch, true) }
										Action(R.string.fm_zip) {
											prompt = Prompt(R.string.fm_zip, batch.first().file.nameWithoutExtension + ".zip") { name ->
												single { compress(batch, dir.child(if (name.endsWith(".zip", true)) name else "$name.zip")) }
											}
										}
									}
									if (data.rows.isNotEmpty()) Action(R.string.fm_all) { selected = data.rows.toSet() }
								}
							}
							if (data.partial) Text(stringResource(R.string.fm_partial))
							if (data.rows.isEmpty()) Text(stringResource(R.string.fm_empty))
							key(dir, query, filter) {
								FileRows(data.access, data.rows, grid, selected, ::open) {
									selected = if (it in selected) selected - it else selected + it
								}
							}
						}
					}
					else -> CircularProgressIndicator()
				}
			}
		}
		if (resumed && permitted) preview?.let { Preview(files, it, { preview = null }) { external(listOf(it), false) } }
		detail?.let { message -> Notice(message) { detail = null } }
		if (failed) Notice(stringResource(R.string.fm_error)) { failed = false }
		purging?.let { (item, proof) ->
			AlertDialog(onDismissRequest = { purging = null },
				text = { Text(stringResource(R.string.fm_confirm_purge, item.original.path,
					Formatter.formatFileSize(context, proof.bytes))) },
				confirmButton = { Action(R.string.fm_purge) {
					purging = null
					run { withContext(Dispatchers.IO) { files.purge(item, proof) } }
				} },
				dismissButton = { Action(R.string.fm_cancel) { purging = null } })
		}
		if (deleting) AlertDialog(
			onDismissRequest = { deleting = false },
			text = { Text(stringResource(R.string.fm_confirm, batch.size)) },
			confirmButton = { Action(R.string.fm_delete) {
				deleting = false
				perform(batch.map { item -> { trash(item) } })
			} },
			dismissButton = { Action(R.string.fm_cancel) { deleting = false } },
		)
		prompt?.let { request ->
			var text by remember(request) { mutableStateOf(request.initial) }
			AlertDialog(onDismissRequest = { prompt = null }, title = { Text(stringResource(request.label)) },
				text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(stringResource(R.string.fm_name)) }) },
				confirmButton = { TextButton(onClick = { prompt = null; request.confirm(text) },
					enabled = text.isNotBlank() && text != "." && text != ".." && text.none { it in "/\\" }) {
					Text(stringResource(R.string.fm_done))
				} }, dismissButton = { Action(R.string.fm_cancel) { prompt = null } })
		}
		val ask = conflict
		if (ask != null && (!permitted || ask.generation != revision.generation || revision.mutations != 0)) {
			LaunchedEffect(ask) { ask.answer.cancel() }
		} else if (ask != null) {
			fun answer(value: Collision) { conflict = null; ask.answer.complete(value) }
			AlertDialog(onDismissRequest = { active?.cancel() }, text = {
				Column {
					Text(stringResource(R.string.fm_exists, ask.file.path))
					Action(R.string.fm_both) { answer(Collision.KEEP_BOTH) }
					Action(R.string.fm_skip) { answer(Collision.SKIP) }
					Action(R.string.fm_replace) { answer(Collision.REPLACE) }
				}
			}, confirmButton = { Action(R.string.fm_cancel) { active?.cancel() } })
		} else progress?.let {
			AlertDialog(onDismissRequest = {}, text = {
				Column {
					LinearProgressIndicator()
					Text(stringResource(R.string.fm_busy, it.item, it.total, Formatter.formatFileSize(context, it.bytes)))
				}
			}, confirmButton = { Action(R.string.fm_cancel) { active?.cancel() } })
		}
	}
}

@Composable
private fun ViewMenu(
	grid: Boolean, hidden: Boolean, order: FileOrder,
	onGrid: (Boolean) -> Unit, onHidden: (Boolean) -> Unit, onOrder: (FileOrder) -> Unit,
) {
	var expanded by remember { mutableStateOf(false) }
	Box {
		Action(R.string.fm_view) { expanded = true }
		DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
			DropdownMenuItem(text = { Text(stringResource(if (grid) R.string.fm_list else R.string.fm_grid)) },
				onClick = { expanded = false; onGrid(!grid) })
			DropdownMenuItem(text = { Text(stringResource(if (hidden) R.string.fm_hide else R.string.fm_hidden)) },
				onClick = { expanded = false; onHidden(!hidden) })
			HorizontalDivider()
			val labels = stringArrayResource(R.array.fm_order)
			for (sort in FileOrder.entries) DropdownMenuItem(
				text = { Text(labels[sort.ordinal]) },
				leadingIcon = { RadioButton(selected = order == sort, onClick = null) },
				onClick = { expanded = false; onOrder(sort) },
			)
		}
	}
}

@Composable
private fun Strip(content: @Composable RowScope.() -> Unit) {
	Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp),
		Alignment.CenterVertically, content)
}

@Composable
private fun Heading(label: Int) = HeadingText(stringResource(label))

@Composable
private fun HeadingText(label: String) {
	Text(label, Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.primary,
		style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun Action(label: Int, click: () -> Unit) {
	TextButton(onClick = click) { Text(stringResource(label)) }
}

@Composable
private fun Notice(message: String, close: () -> Unit) {
	AlertDialog(onDismissRequest = close, text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
		confirmButton = { Action(R.string.fm_close, close) })
}

private suspend fun details(context: Context, access: FileAccess, item: DiskItem): String {
	var bytes = 0L
	var count = 0
	access.walk(item) {
		bytes += it.size
		if (it != item || !it.directory) count++
	}
	access.checkCurrent()
	fun answer(value: Boolean) = context.getString(if (value) R.string.fm_yes else R.string.fm_no)
	return context.getString(R.string.fm_details, item.file.path, Formatter.formatFileSize(context, bytes),
		DateFormat.getDateTimeInstance().format(Date(item.modified)), answer(item.file.canRead()), answer(item.file.canWrite()), count)
}

private fun externalIntent(context: Context, items: List<DiskItem>, share: Boolean): Intent {
	require(items.isNotEmpty() && items.none { it.directory })
	val uris = ArrayList(items.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it.file) })
	val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(items.first().file.extension.lowercase())
	val intent = when {
		!share -> Intent(Intent.ACTION_VIEW).setDataAndType(uris.single(), mime ?: "*/*")
		uris.size == 1 -> Intent(Intent.ACTION_SEND).setType(mime ?: "*/*").putExtra(Intent.EXTRA_STREAM, uris.single())
		else -> Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
	}
	intent.clipData = ClipData.newRawUri(null, uris.first()).apply {
		uris.drop(1).forEach { addItem(ClipData.Item(it)) }
	}
	return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
