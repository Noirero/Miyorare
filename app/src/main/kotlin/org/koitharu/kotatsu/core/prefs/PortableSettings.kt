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
	startsWith("details_chapter_options_v1_") -> contains("_private")
	// In older Normal keys the final number is the chapter ID, which can itself be 1.
	startsWith("chapter_page_reset_stamp_") -> !NORMAL_RESET_STAMP.matches(this)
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
private val NORMAL_RESET_STAMP = Regex("""chapter_page_reset_stamp_-?\d+_-?\d+(_0)?""")

// Group pins contain group IDs, even when a number also identifies a Private manga.
internal fun String.isMangaPinOrder(): Boolean = startsWith(AppSettings.KEY_FAVORITES_PINNED) &&
	removePrefix(AppSettings.KEY_FAVORITES_PINNED).toLongOrNull() != NORMAL_GROUP_PINS
