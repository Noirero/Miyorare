package org.koitharu.kotatsu.bookmarks.domain

import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.isImage
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaPage
import java.time.Instant
import java.util.Base64

/** Bookmark ownership is persisted so a Details swipe cannot delete a Reader bookmark. */
const val BOOKMARK_ORIGIN_READER = "READER"
const val BOOKMARK_ORIGIN_DETAILS_SWIPE = "DETAILS_SWIPE"

data class Bookmark(
	val manga: Manga,
	val pageId: Long,
	val chapterId: Long,
	val page: Int,
	val scroll: Int,
	val imageUrl: String,
	val createdAt: Instant,
	val percent: Float,
	val note: String? = null,
	val origin: String = BOOKMARK_ORIGIN_READER,
	val access: BookmarkAccess,
	val updatedAt: Long = 0,
	val selectionId: Long = -1L,
) : ListModel {
	override fun toString() = "Bookmark(space=${access.space})"

	override fun areItemsTheSame(other: ListModel): Boolean {
		return other is Bookmark &&
			manga.id == other.manga.id &&
			access.id == other.access.id && pageId == other.pageId
	}

	fun toMangaPage() = MangaPage(
		id = pageId,
		url = imageUrl,
		preview = imageUrl.takeIf {
			MimeTypes.getMimeTypeFromUrl(it)?.isImage == true
		},
		source = manga.source,
	)
}

/** Screen-local handles for the Long-only selection controller. Replaced rows get fresh handles. */
internal class BookmarkSelectionIds {
	private data class Key(val owner: BookmarkAccess, val title: Long, val page: Long, val created: Instant)
	private var next = java.util.UUID.randomUUID().leastSignificantBits
	private var previous = emptyMap<Key, Long>()

	fun assign(items: List<ListModel>): List<ListModel> {
		val current = HashMap<Key, Long>()
		val result = items.map { item ->
			if (item !is Bookmark) return@map item
			val key = Key(item.access, item.manga.id, item.pageId, item.createdAt)
			val id = previous[key] ?: ++next
			current[key] = id
			item.copy(selectionId = id)
		}
		previous = current
		return result
	}
}

fun List<ListModel>.selectedBookmarks(ids: Set<Long>): List<Bookmark> {
	val rows = filterIsInstance<Bookmark>().filter { it.selectionId in ids }
	require(rows.map { it.selectionId }.toSet() == ids && rows.size == ids.size)
	return rows
}

data class EpubHighlight(
	val start: Int,
	val end: Int,
	val text: String,
)

val Bookmark.epubHighlight: EpubHighlight?
	get() = decodeEpubHighlight(page, imageUrl)

internal fun decodeEpubHighlight(start: Int, url: String): EpubHighlight? {
	if (!url.startsWith(EPUB_HIGHLIGHT_PREFIX)) return null
	val payload = url.removePrefix(EPUB_HIGHLIGHT_PREFIX)
	val separator = payload.indexOf(':').takeIf { it > 0 } ?: return null
	val end = payload.substring(0, separator).toIntOrNull() ?: return null
	val text = runCatching {
		String(Base64.getUrlDecoder().decode(payload.substring(separator + 1)), Charsets.UTF_8)
	}.getOrNull() ?: return null
	return EpubHighlight(start, end, text).takeIf { it.start in 0 until it.end }
}

fun epubHighlightUrl(end: Int, text: String): String {
	val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))
	return "$EPUB_HIGHLIGHT_PREFIX$end:$encoded"
}

private const val EPUB_HIGHLIGHT_PREFIX = "epub-highlight:"
