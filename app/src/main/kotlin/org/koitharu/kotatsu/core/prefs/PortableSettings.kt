package org.koitharu.kotatsu.core.prefs

import org.koitharu.kotatsu.favourites.domain.DOWNLOADED_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.LOCAL_FAVOURITES_CATEGORY_ID

/** Settings ZIPs and Drive carry Normal preferences only, including when merging an older snapshot. */
internal fun <T> Map<String, T>.portableSettings(): Map<String, T> = filterKeys { key ->
	key !in AppSettings.SENSITIVE_BACKUP_KEYS && !key.isPrivateLibraryPreference()
}

private fun String.isPrivateLibraryPreference(): Boolean = when {
	startsWith(CHAPTER_READ_PREFIX) -> !isNormalChapterReadKey()
	this == MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME ||
		this == AppSettings.KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS ||
		this == "private_download_root" || this == "private_download_legacy_roots" ||
		this == "private_pages_save_dir" -> true
	startsWith("favourites_hidden_virtual_category_ids_private") -> true
	startsWith(AppSettings.KEY_FAVORITES_PINNED) -> {
		// Allow known Normal ids. Checking bit 62 alone misclassifies negative and virtual ids.
		val id = removePrefix(AppSettings.KEY_FAVORITES_PINNED).toLongOrNull()
		id == null || (id !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() &&
			id != LOCAL_FAVOURITES_CATEGORY_ID && id != DOWNLOADED_FAVOURITES_CATEGORY_ID &&
			id != NORMAL_GROUP_PINS)
	}
	else -> false
}

private const val NORMAL_GROUP_PINS = 1L shl 61
