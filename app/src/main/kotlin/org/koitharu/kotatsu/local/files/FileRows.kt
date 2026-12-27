package org.koitharu.kotatsu.local.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.local.data.input.LocalPdfCache
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.zip.ZipFile

internal fun ColorScheme.fileSurface(selected: Boolean) = if (selected) primaryContainer else surface
internal fun ColorScheme.fileInk(selected: Boolean) = if (selected) onPrimaryContainer else onSurface

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FileRows(
	access: FileAccess,
	rows: List<DiskItem>,
	searchRoot: File?,
	grid: Boolean,
	selected: Set<DiskItem>,
	open: (DiskItem) -> Unit,
	toggle: (DiskItem) -> Unit,
) {
	val context = LocalContext.current
	val colors = MaterialTheme.colorScheme
	LazyVerticalGrid(if (grid) GridCells.Adaptive(140.dp) else GridCells.Fixed(1)) {
		items(rows, key = { it.file.path }) { item ->
			val marked = item in selected
			val info = if (item.directory) stringResource(R.string.fm_folder)
				else remember(item) { Formatter.formatFileSize(context, item.size) }
			Surface(
				color = colors.fileSurface(marked), contentColor = colors.fileInk(marked),
				modifier = Modifier.combinedClickable(
					onLongClickLabel = stringResource(R.string.fm_select), onLongClick = { toggle(item) },
					onClick = { if (selected.isEmpty()) open(item) else toggle(item) },
				),
			) {
				Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
					if (!grid) Thumbnail(access, item, Modifier.size(44.dp))
					Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
						if (grid) Thumbnail(access, item, Modifier.fillMaxWidth().height(76.dp))
						Text(item.file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
						if (searchRoot != null) Text(item.file.relativeParent(searchRoot),
							style = MaterialTheme.typography.bodySmall, color = colors.fileInk(marked))
						Text(info, style = MaterialTheme.typography.bodySmall)
					}
					Checkbox(checked = marked, onCheckedChange = { toggle(item) })
				}
			}
		}
	}
}

private val decoding = Dispatchers.IO.limitedParallelism(2)

private fun decode(file: File, edge: Int): Bitmap? {
	val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
	fun read() = Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { BitmapFactory.decodeStream(it, null, options) }
	read()
	if (options.outWidth <= 0 || options.outHeight <= 0) return null
	options.inJustDecodeBounds = false
	while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > edge) {
		options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
	}
	return read()
}

@Composable
private fun Thumbnail(access: FileAccess, item: DiskItem, modifier: Modifier) {
	val bitmap by produceState<Bitmap?>(null, access, item) {
		value = null
		if (item.kind == FileKind.IMAGE) value = withContext(decoding) {
			runCatching {
				access.verify(item)
				decode(item.file, 256).also { access.verify(item) }
			}.getOrNull()
		}
	}
	val image = bitmap
	when {
		image != null -> Image(image.asImageBitmap(), null, modifier)
		item.directory -> Icon(painterResource(R.drawable.ic_folder_file), null, modifier.padding(8.dp))
		else -> Box(modifier, contentAlignment = Alignment.Center) {
			Text(item.file.extension.take(5).uppercase(), style = MaterialTheme.typography.labelSmall)
		}
	}
}

internal fun File.isZip() = extension.lowercase() in setOf("zip", "cbz", "epub", "apk")
private fun DiskItem.textPreview() = file.extension.lowercase() in
	setOf("txt", "md", "log", "csv", "json", "xml", "html", "yaml", "yml", "ini", "srt", "css", "js", "kt")
internal fun DiskItem.canPreview() = kind == FileKind.IMAGE || file.isZip() ||
	file.extension.equals("pdf", true) || textPreview()

internal data class Content(val text: String = "", val image: Bitmap? = null, val pages: Int = 1, val limited: Boolean = false)

internal fun readPreview(item: DiskItem, page: Int): Content {
	val file = item.file
	return when {
		item.kind == FileKind.IMAGE -> Content(image = decode(file, 2048) ?: throw UnsupportedOperationException())
		file.extension.equals("pdf", true) -> {
			val (image, count) = LocalPdfCache.previewPage(file, page)
			Content(image = image, pages = count)
		}
		file.isZip() -> ZipFile(file).use { zip ->
			var limited = zip.size() > 500
			val names = zip.entries().asSequence().take(500).joinToString("\n") {
				if (it.name.length <= 256) it.name else {
					limited = true
					it.name.take(256).trimEnd { c -> c.isHighSurrogate() } + "…"
				}
			}
			Content(text = names, limited = limited)
		}
		else -> Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).bufferedReader().use { reader ->
			val buffer = CharArray(65536)
			var size = 0
			while (size < buffer.size) {
				val n = reader.read(buffer, size, buffer.size - size)
				if (n < 0) break
				size += n
			}
			val limited = reader.read() >= 0
			if (limited && buffer[size - 1].isHighSurrogate()) size--
			Content(text = String(buffer, 0, size), limited = limited)
		}
	}
}

@Composable
internal fun Preview(files: DeviceFiles, item: DiskItem, close: () -> Unit, edit: () -> Unit, external: () -> Unit) {
	var page by remember(item) { mutableIntStateOf(0) }
	var failed by remember(page) { mutableIntStateOf(0) }
	val content by produceState<Content?>(null, item, page) {
		value = null
		try {
			value = withContext(decoding) {
				val access = files.access()
				access.verify(item)
				if (item.textPreview() && item.size <= TEXT_LIMIT) Content(text = access.openText(item, protected = true).text)
				else readPreview(item, page).also { access.verify(item) }
			}
		} catch (e: CancellationException) {
			throw e
		} catch (_: UnsupportedText) {
			failed = R.string.fm_binary
		} catch (_: UnsupportedOperationException) {
			failed = R.string.fm_unsupported
		} catch (_: Exception) {
			failed = R.string.fm_preview_error
		}
	}
	AlertDialog(onDismissRequest = close, title = { Text(item.file.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
		text = {
			val result = content
			when {
				failed != 0 -> Text(stringResource(failed))
				result == null -> CircularProgressIndicator()
				else -> Column {
					if (result.image != null) Image(result.image.asImageBitmap(), item.file.name,
						Modifier.fillMaxWidth().weight(1f, fill = false))
					else Text(result.text, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
					if (item.file.isZip()) Text(stringResource(R.string.fm_zip_listing))
					if (item.textPreview()) {
						if (item.size > TEXT_LIMIT) Text(stringResource(R.string.fm_too_large))
						else Action(R.string.fm_edit_text, edit)
					}
					if (result.limited) Text(stringResource(if (item.file.isZip()) R.string.fm_zip_limited else R.string.fm_limited))
					if (result.pages > 1) Row(verticalAlignment = Alignment.CenterVertically) {
						TextButton(onClick = { page-- }, enabled = page > 0) { Text("‹") }
						Text("${page + 1} / ${result.pages}")
						TextButton(onClick = { page++ }, enabled = page + 1 < result.pages) { Text("›") }
					}
				}
			}
		}, confirmButton = { Action(R.string.fm_close, close) }, dismissButton = { Action(R.string.fm_open, external) })
}
