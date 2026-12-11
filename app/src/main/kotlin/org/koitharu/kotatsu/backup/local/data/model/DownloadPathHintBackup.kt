package org.koitharu.kotatsu.backup.local.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Where a favourite's download container lived, relative to its download root.
 * A hint only: restore re-verifies the folder exists and belongs to the manga
 * before anything is marked downloaded. Older backups have no such entry.
 */
@Serializable
data class DownloadPathHintBackup(
	@SerialName("manga_id") val mangaId: Long,
	@SerialName("space") val space: Int,
	@SerialName("relative_path") val relativePath: String,
)
