package org.koitharu.kotatsu.local.files

import android.os.Environment
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import java.io.File

internal data class Capacity(val total: Long, val available: Long) {
	val used get() = 1.0 - available.toDouble() / total
}
internal enum class Shortcut(val label: Int, val icon: Int, val path: String) {
	DOWNLOADS(R.string.fm_downloads, R.drawable.ic_download, Environment.DIRECTORY_DOWNLOADS),
	DOCUMENTS(R.string.fm_documents, R.drawable.ic_folder_file, Environment.DIRECTORY_DOCUMENTS),
	CAMERA(R.string.fm_camera, R.drawable.ic_fm_camera, "${Environment.DIRECTORY_DCIM}/Camera"),
	PICTURES(R.string.fm_pictures, R.drawable.ic_images, Environment.DIRECTORY_PICTURES),
}

internal data class Places(val storage: Map<File, Capacity?>, val shortcuts: Map<Shortcut, File?>)

internal fun FileAccess.places(): Places {
	val storage = volumes.filter { allows(it) }.associateWith { root ->
		try {
			Capacity(root.totalSpace, root.usableSpace).takeIf { it.total > 0 && it.available in 0..it.total }
		} catch (_: SecurityException) {
			null
		}
	}
	val shortcuts = Shortcut.entries.associateWith { shortcut ->
		try {
			primary?.resolve(shortcut.path)?.takeIf { allows(it) && it.isDirectory && it.canRead() }
		} catch (_: SecurityException) {
			null
		}
	}
	return Places(storage, shortcuts)
}

@Composable
internal fun StoragePlace(label: String, capacity: Capacity?, open: () -> Unit) {
	val colors = MaterialTheme.colorScheme
	val context = LocalContext.current
	Surface(onClick = open, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
		shape = MaterialTheme.shapes.large, color = colors.surfaceContainer, contentColor = colors.onSurface) {
		Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(14.dp)) {
			Surface(shape = CircleShape, color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
				Icon(painterResource(R.drawable.ic_storage), null, Modifier.padding(10.dp))
			}
			Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
				Text(label, style = MaterialTheme.typography.titleMedium)
				if (capacity != null) {
					LinearProgressIndicator(
						progress = { capacity.used.toFloat() },
						modifier = Modifier.fillMaxWidth(), color = colors.primary, trackColor = colors.primaryContainer,
					)
					Text(stringResource(R.string.fm_capacity, Formatter.formatFileSize(context, capacity.available),
						Formatter.formatFileSize(context, capacity.total),
						java.text.NumberFormat.getPercentInstance().format(capacity.used)),
						style = MaterialTheme.typography.bodySmall)
				} else Text(stringResource(R.string.fm_capacity_unknown), style = MaterialTheme.typography.bodySmall)
			}
			Icon(painterResource(R.drawable.ic_arrow_forward), null, tint = colors.primary)
		}
	}
}

@Composable
internal fun PlaceShortcuts(shortcuts: Map<Shortcut, File?>, open: (File) -> Unit) {
	val colors = MaterialTheme.colorScheme
	Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
		for (pair in Shortcut.entries.chunked(2)) {
			Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
				for (shortcut in pair) {
					val folder = shortcuts[shortcut]
					Surface(onClick = { folder?.let(open) }, enabled = folder != null,
						modifier = Modifier.weight(1f).fillMaxHeight(), shape = MaterialTheme.shapes.medium,
						color = if (folder != null) colors.primaryContainer else colors.surfaceContainer,
						contentColor = if (folder != null) colors.onPrimaryContainer else colors.onSurfaceVariant) {
						Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
							Icon(painterResource(shortcut.icon), null)
							Text(stringResource(shortcut.label), style = MaterialTheme.typography.labelLarge)
							if (folder == null) Text(stringResource(R.string.fm_no_shortcut),
								style = MaterialTheme.typography.bodySmall)
						}
					}
				}
			}
		}
	}
}
