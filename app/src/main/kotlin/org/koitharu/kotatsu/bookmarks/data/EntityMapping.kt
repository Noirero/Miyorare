package org.koitharu.kotatsu.bookmarks.data

import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.parsers.model.Manga
import java.time.Instant

fun BookmarkEntity.toBookmark(manga: Manga, access: BookmarkAccess) = Bookmark(
	access = access.also { require(it.id == space && manga.id == mangaId) },
	updatedAt = updatedAt,
	manga = manga,
	pageId = pageId,
	chapterId = chapterId,
	page = page,
	scroll = scroll,
	imageUrl = imageUrl,
	createdAt = Instant.ofEpochMilli(createdAt),
	percent = percent,
	note = note,
	origin = origin,
)

fun Bookmark.toEntity() = BookmarkEntity(
	space = access.id,
	updatedAt = updatedAt,
	mangaId = manga.id,
	pageId = pageId,
	chapterId = chapterId,
	page = page,
	scroll = scroll,
	imageUrl = imageUrl,
	createdAt = createdAt.toEpochMilli(),
	percent = percent,
	note = note,
	origin = origin,
)
