package org.koitharu.kotatsu.local.files

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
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

private data class Prompt(val label: Int, val initial: String, val confirm: (String) -> Unit)
private data class MoveWarning(val destination: File, val proceed: () -> Unit)
private data class Conflict(val source: File?, val file: File, val generation: Long, val answer: CompletableDeferred<Collision>)
private data class Page(
	val access: FileAccess,
	val places: Places?,
	val rows: List<DiskItem>,
	val recent: List<File>,
	val bookmarks: List<File>,
	val trash: List<FileRecord>,
	val pending: Boolean,
	val partial: Boolean,
	val unreadable: Int,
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
internal fun FileManager(
	files: DeviceFiles, resumed: Boolean, onPickFolder: () -> Unit,
	editor: FileEditorState = rememberFileEditor(),
	close: () -> Unit,
) {
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	val revision by files.revision.collectAsState()
	var refresh by remember { mutableIntStateOf(0) }
	LaunchedEffect(editor.result) {
		if (editor.result != null) refresh++
	}
	val permitted = remember(resumed, refresh) { resumed && files.permitted() }
	var folder by rememberSaveable { mutableStateOf<File?>(null) }
	var root by rememberSaveable { mutableStateOf<File?>(null) }
	var query by rememberSaveable { mutableStateOf("") }
	var filter by rememberSaveable { mutableStateOf(FileKind.ALL) }
	var grid by remember { mutableStateOf(files.settings.getBoolean(GRID, false)) }
	var hidden by remember { mutableStateOf(files.settings.getBoolean(HIDDEN, false)) }
	var order by remember {
		mutableStateOf(FileOrder.entries.getOrNull(files.settings.getInt(SORT, 0)) ?: FileOrder.NAME)
	}
	var page by remember(folder, query, hidden, revision, resumed, refresh) { mutableStateOf<Page?>(null) }
	var loadError by remember(folder, query, hidden, revision, resumed, refresh) { mutableStateOf(false) }
	var selected by remember(folder, query, filter, hidden, revision, resumed, refresh) { mutableStateOf(setOf<DiskItem>()) }
	val clipboard by files.clipboard.collectAsState()
	val report by files.report.collectAsState()
	var prompt by remember(revision, resumed, refresh) { mutableStateOf<Prompt?>(null) }
	var preview by remember(revision, resumed, refresh) { mutableStateOf<DiskItem?>(null) }
	var analyzing by remember(revision, resumed, refresh) { mutableStateOf<File?>(null) }
	var detail by remember(revision, resumed) { mutableStateOf<String?>(null) }
	var deleting by remember(revision, resumed, refresh) { mutableStateOf(false) }
	var pasting by remember(revision, resumed, refresh) { mutableStateOf<Clipboard?>(null) }
	var warning by remember(revision, resumed, refresh) { mutableStateOf<MoveWarning?>(null) }
	var recreating by remember(revision, resumed, refresh) { mutableStateOf<FileRecord?>(null) }
	var purging by remember(revision, resumed) { mutableStateOf<Pair<FileRecord, TreeProof>?>(null) }
	var conflict by remember { mutableStateOf<Conflict?>(null) }
	val operation by files.progress.collectAsState()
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

	DisposableEffect(context) {
		val receiver = object : BroadcastReceiver() {
			override fun onReceive(context: Context, intent: Intent) {
				active?.cancel()
				files.clipboard.value = null
				refresh++
			}
		}
		val media = IntentFilter().apply {
			addDataScheme("file")
			addAction(Intent.ACTION_MEDIA_EJECT)
			addAction(Intent.ACTION_MEDIA_UNMOUNTED)
			addAction(Intent.ACTION_MEDIA_MOUNTED)
			addAction(Intent.ACTION_MEDIA_REMOVED)
		}
		ContextCompat.registerReceiver(context, receiver, media, ContextCompat.RECEIVER_NOT_EXPORTED)
		onDispose { context.unregisterReceiver(receiver) }
	}
	LaunchedEffect(resumed, permitted) {
		if (!resumed || !permitted) active?.cancel()
	}
	LaunchedEffect(dir, query, hidden, revision, resumed, refresh, operation != null) {
		if (!permitted || revision.mutations != 0 || operation != null) return@LaunchedEffect
		loadError = false
		try {
			if (query.isNotEmpty()) delay(200)
			page = withContext(Dispatchers.IO) {
				val access = files.access()
				files.clipboard.value?.let { clip ->
					if (clip.items.any { !access.allows(it.file, writing = clip.cut) }) {
						files.clipboard.compareAndSet(clip, null)
					}
				}
				val places = files.places
				val history = JSONArray(places.getString(RECENT, "[]").orEmpty())
				val recent = List(history.length()) { history.getString(it) }
				fun visible(paths: Collection<String>) = paths.map(::File).filter { access.allows(it) && it.isDirectory }
				var partial = false
				val rows = if (dir == null) emptyList() else access.list(dir, query, hidden = hidden) { partial = true }
				if (dir != null && query.isEmpty()) {
					places.edit { putString(RECENT, JSONArray((listOf(dir.path) + recent).distinct().take(8)).toString()) }
				}
				val bookmarks = visible(places.getStringSet(STARS, emptySet()).orEmpty())
				var unreadable = 0
				val trash = if (dir == null) files.trash(access) { unreadable++ } else emptyList()
				Page(access, if (dir == null) access.places() else null, rows,
					if (dir == null) visible(recent) else emptyList(), bookmarks,
					trash, files.pending(), partial, unreadable).also { access.checkStorage() }
			}
		} catch (e: CancellationException) {
			throw e
		} catch (_: Exception) {
			loadError = true
			if (permitted && !files.permitted()) refresh++
		}
	}

	fun navigate(to: File?) {
		if (to != null && page != null) root = page?.access?.volume(to)
		query = ""
		filter = FileKind.ALL
		selected = emptySet()
		folder = to
	}
	fun back() {
		when {
			operation?.finishing == true -> Unit
			active != null -> active?.cancel()
			selected.isNotEmpty() -> selected = emptySet()
			query.isNotEmpty() || filter != FileKind.ALL -> navigate(dir)
			dir != null -> navigate(dir.navigationParent(root))
			else -> { files.clipboard.value = null; close() }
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
	fun perform(items: List<FileTask>, clip: Clipboard? = null) = run(items.size) {
		withContext(Dispatchers.IO) {
			files.runBatch(items, clip) { source, target, generation ->
				val request = Conflict(source, target, generation, CompletableDeferred())
				withContext(Dispatchers.Main) { conflict = request }
				request.answer.await()
			}
		}
	}
	fun single(source: File? = null, action: suspend FileOperations.() -> Boolean) = perform(listOf(FileTask(source, action)))
	fun pasteHere(clip: Clipboard, destination: File) {
		val access = page?.access ?: return
		val leaving = clip.items.filter { clip.cut && access.leavesDownloads(it.file, File(destination, it.file.name)) }.toSet()
		fun start() = perform(clip.items.map { item ->
			FileTask(item.file) { paste(item, destination.child(item.file.name), clip.cut, item in leaving) }
		}, clip)
		if (leaving.isEmpty()) start() else warning = MoveWarning(destination, ::start)
	}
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
	val rows = key(data?.access, filter, order) {
		produceState<List<DiskItem>?>(null) {
			if (data != null) value = withContext(Dispatchers.Default) {
				val visible = if (filter == FileKind.ALL) data.rows else data.rows.filter { it.kind == filter }
				if (order == FileOrder.NAME) visible else visible.sortedWith(order.comparator())
			}
		}
	}.value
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
					TextButton(onClick = { files.clipboard.value = null; close() }, enabled = active == null && operation == null) {
						Text(stringResource(R.string.fm_close))
					}
				}
				when {
					!resumed || revision.mutations != 0 -> Unit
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
					dir == null && data?.places != null -> LazyColumn {
						item {
							Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.SpaceBetween) {
								Heading(R.string.fm_home)
								Action(R.string.fm_refresh) { refresh++ }
							}
						}
						items(data.places.storage.keys.toList()) { volume ->
							val name = if (volume == data.access.primary) stringResource(R.string.fm_internal)
								else stringResource(R.string.fm_sd, volume.name)
							StoragePlace(name, data.places.storage[volume]) { navigate(volume) }
						}
						item {
							Heading(R.string.fm_shortcuts)
							PlaceShortcuts(data.places.shortcuts, ::navigate)
						}
						for ((label, list) in listOf(R.string.fm_bookmarks to data.bookmarks, R.string.fm_recent to data.recent)) {
							if (list.isNotEmpty()) item { Heading(label) }
							items(list) { path ->
								TextButton(onClick = { navigate(path) }, modifier = Modifier.fillMaxWidth()) {
									val icon = if (label == R.string.fm_bookmarks) R.drawable.ic_bookmark else R.drawable.ic_history
									Icon(painterResource(icon), null)
									Text(path.path, Modifier.weight(1f).padding(start = 12.dp))
								}
							}
						}
						item {
							Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
								Icon(painterResource(R.drawable.ic_delete), null, tint = MaterialTheme.colorScheme.primary)
								Heading(R.string.fm_trash)
								Text(data.trash.size.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant)
							}
						}
						if (data.unreadable > 0) item { Text(stringResource(R.string.fm_trash_unreadable, data.unreadable)) }
						if (data.pending) item {
							Text(stringResource(R.string.fm_pending))
						}
						if (data.trash.isEmpty() && data.unreadable == 0) item { Text(stringResource(R.string.fm_empty)) }
						if (data.trash.isNotEmpty()) item { Text(stringResource(R.string.fm_retention)) }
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
								Text(DateFormat.getDateTimeInstance().format(Date(item.recordedAt)))
								Text(stringResource(kind) + (item.proof?.let { " · " + Formatter.formatFileSize(context, it.bytes) } ?: ""))
								Strip {
									Action(R.string.fm_restore) {
										if (item.original.parentFile?.isDirectory != true) recreating = item
										else single(item.original) { restore(item.stored, item.original, item.owned) }
									}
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
									Text("› " + if (crumb == data.access.primary) stringResource(R.string.fm_internal) else crumb.name)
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
						if (data == null || rows == null) {
							LinearProgressIndicator(Modifier.fillMaxWidth())
						} else {
							key(batch.isEmpty()) {
								Strip {
									if (batch.isEmpty()) {
										clipboard?.let { clip ->
											Button(onClick = {
												if (clip.items.any { it.directory }) pasting = clip else pasteHere(clip, dir)
											}) { Text(stringResource(R.string.fm_paste, clip.items.size)) }
											Action(R.string.fm_cancel) { files.clipboard.value = null }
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
										Action(R.string.fm_analyze) { analyzing = dir }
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
										Action(R.string.fm_copy) { files.clipboard.value = Clipboard(batch, false); selected = emptySet() }
										Action(R.string.fm_cut) { files.clipboard.value = Clipboard(batch, true); selected = emptySet() }
										Action(R.string.fm_delete) { deleting = true }
										if (one != null) {
											if (one.directory) Action(R.string.fm_analyze) { analyzing = one.file }
											else Action(R.string.fm_edit_text) { editor.open(one) }
											Action(R.string.fm_rename) {
												prompt = Prompt(R.string.fm_rename, one.file.name) { name ->
													val target = requireNotNull(one.file.parentFile).child(name)
													val leaving = data.access.leavesDownloads(one.file, target)
													fun start() = single(one.file) { paste(one, target, true, leaving) }
													if (leaving) warning = MoveWarning(target, ::start) else start()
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
													single(one.file) { extract(one, dir.child(one.file.nameWithoutExtension)) }
												}
											}
										}
										if (batch.none { it.directory }) Action(R.string.fm_share) { external(batch, true) }
										Action(R.string.fm_zip) {
											prompt = Prompt(R.string.fm_zip, batch.first().file.nameWithoutExtension + ".zip") { name ->
												single(batch.first().file) { compress(batch, dir.child(if (name.endsWith(".zip", true)) name else "$name.zip")) }
											}
										}
									}
									if (rows.isNotEmpty()) Action(R.string.fm_all) { selected = rows.toSet() }
								}
							}
							if (data.partial) Text(stringResource(R.string.fm_partial))
							if (rows.isEmpty()) Text(stringResource(R.string.fm_empty))
							key(dir, query, filter) {
								FileRows(data.access, rows, dir.takeIf { query.isNotBlank() }, grid, selected, ::open) {
									selected = if (it in selected) selected - it else selected + it
								}
							}
						}
					}
					else -> CircularProgressIndicator()
				}
			}
		}
		if (!resumed || revision.mutations != 0) {
			LaunchedEffect(conflict) { conflict?.answer?.cancel() }
			return@Dialog
		}
		if (!permitted) {
			LaunchedEffect(conflict) { conflict?.answer?.cancel() }
			if (editor.request != null) AlertDialog(onDismissRequest = {},
				text = { Text(stringResource(R.string.fm_editor_no_access)) },
				confirmButton = { Action(R.string.fm_refresh) { refresh++ } },
				dismissButton = { Action(if (editor.request?.dirty == true) R.string.fm_discard else R.string.fm_close, editor::close) })
			return@Dialog
		}
		preview?.let { item ->
			Preview(files, item, { preview = null }, { preview = null; editor.open(item) }) { external(listOf(item), false) }
		}
		analyzing?.let { path ->
			data?.let { AnalysisDialog(it.access, path, hidden) { analyzing = null } }
		}
		editor.result?.let { result ->
			Notice(stringResource(when (result) {
				TextSave.SAVED -> R.string.fm_saved_backup
				TextSave.CONFLICT_BACKUP -> R.string.fm_changed_backup
				TextSave.COPY -> R.string.fm_copy_saved
				TextSave.PENDING -> R.string.fm_saved_pending
				TextSave.REFRESH_NEEDED -> R.string.fm_saved_refresh
			})) { editor.result = null }
		}
		editor.request?.let { request ->
			key(request, revision, refresh) {
				EditorDialog(files, editor, request, properties)
			}
		}
		warning?.let { request ->
			AlertDialog(onDismissRequest = { warning = null },
				title = { Text(stringResource(R.string.fm_leave_downloads)) },
				text = { Text(stringResource(R.string.fm_leave_downloads_detail, request.destination.path),
					Modifier.verticalScroll(rememberScrollState())) },
				confirmButton = { Action(R.string.fm_move_anyway) { warning = null; request.proceed() } },
				dismissButton = { Action(R.string.fm_cancel) { warning = null } })
		}
		if (active == null && operation == null) report?.let { result ->
			Notice(result.message(context)) { files.report.value = null }
		}
		recreating?.let { item ->
			AlertDialog(onDismissRequest = { recreating = null },
				text = { Text(stringResource(R.string.fm_recreate, item.original.path)) },
				confirmButton = { Action(R.string.fm_restore) {
					recreating = null
					single(item.original) { restore(item.stored, item.original, item.owned, recreate = true) }
				} }, dismissButton = { Action(R.string.fm_cancel) { recreating = null } })
		}
		if (dir != null) pasting?.let { clip ->
			AlertDialog(onDismissRequest = { pasting = null },
				text = { Text(stringResource(R.string.fm_paste_target, dir.path) + selectionSummary(context, clip.items),
					Modifier.verticalScroll(rememberScrollState())) },
				confirmButton = { Action(R.string.fm_done) { pasting = null; pasteHere(clip, dir) } },
				dismissButton = { Action(R.string.fm_cancel) { pasting = null } })
		}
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
			text = { Text(stringResource(R.string.fm_confirm, batch.size) + selectionSummary(context, batch),
				Modifier.verticalScroll(rememberScrollState())) },
			confirmButton = { Action(R.string.fm_delete) {
				deleting = false
				perform(batch.map { item -> FileTask(item.file) { trash(item) } })
			} },
			dismissButton = { Action(R.string.fm_cancel) { deleting = false } },
		)
		prompt?.let { request ->
			var text by remember(request) { mutableStateOf(request.initial) }
			AlertDialog(onDismissRequest = { prompt = null }, title = { Text(stringResource(request.label)) },
				text = {
					Column(Modifier.verticalScroll(rememberScrollState())) {
						OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(stringResource(R.string.fm_name)) })
						if (batch.any { it.directory }) Text(selectionSummary(context, batch))
					}
				},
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
				Column(Modifier.verticalScroll(rememberScrollState())) {
					ask.source?.let { Text(stringResource(R.string.fm_incoming, it.path)) }
					Text(stringResource(R.string.fm_exists, ask.file.path))
					Action(R.string.fm_both) { answer(Collision.KEEP_BOTH) }
					Action(R.string.fm_skip) { answer(Collision.SKIP) }
					Action(R.string.fm_replace) { answer(Collision.REPLACE) }
				}
			}, confirmButton = { Action(R.string.fm_cancel) { active?.cancel() } })
		} else (operation ?: progress)?.let {
			AlertDialog(onDismissRequest = {}, text = {
				Column {
					LinearProgressIndicator()
					Text(stringResource(R.string.fm_busy, it.item, it.total, Formatter.formatFileSize(context, it.bytes)))
					if (it.finishing) Text(stringResource(R.string.fm_finishing))
				}
			}, confirmButton = {
				if (active != null && !it.finishing) Action(R.string.fm_cancel) { active?.cancel() }
			})
		}
	}
}

internal fun selectionSummary(context: Context, items: List<DiskItem>): String = buildString {
	if (items.any { it.directory }) append("\n\n").append(context.getString(R.string.fm_whole_folder))
	items.take(5).forEach { append('\n').append(it.file.path) }
	if (items.size > 5) append("\n…")
}

internal fun BatchReport.message(context: Context): String = buildString {
	val labels = context.resources.getStringArray(R.array.fm_results)
	for ((state, indices) in results.indices.groupBy { results[it] }) {
		append(labels[state.ordinal]).append(" (").append(indices.size).append("): ")
		appendLine(indices.joinToString { "#${it + 1}" })
	}
	when (problem) {
		ArchiveProblem.DAMAGED -> R.string.fm_archive_damaged
		ArchiveProblem.LIMIT -> R.string.fm_archive_limit
		ArchiveProblem.DUPLICATE -> R.string.fm_archive_duplicate
		ArchiveProblem.SPACE -> R.string.fm_archive_space
		null -> if (Outcome.FAILED in results) R.string.fm_error else null
	}?.let { append(context.getString(it)) }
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
