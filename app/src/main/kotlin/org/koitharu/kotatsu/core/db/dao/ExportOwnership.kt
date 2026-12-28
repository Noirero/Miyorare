package org.koitharu.kotatsu.core.db.dao

// Alias the outer row as item so each keyset page uses indexed lookups. A Private history
// tombstone still owns the shared chapter cache. Only an active Normal membership overrides it.
private const val NORMAL_MEMBER =
	"EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = item.manga_id AND f.deleted_at = 0)"
private const val NO_PRIVATE_OWNER = """
	NOT EXISTS(SELECT 1 FROM private_favourites p WHERE p.manga_id = item.manga_id AND p.deleted_at = 0)
	AND NOT EXISTS(SELECT 1 FROM history h WHERE h.manga_id = item.manga_id AND h.space = 1)"""

internal const val NORMAL_EXPORT_OWNER = "($NORMAL_MEMBER OR ($NO_PRIVATE_OWNER))"

private const val NO_PRIVATE_CACHE = """($NO_PRIVATE_OWNER
	AND NOT EXISTS(SELECT 1 FROM private_chapter_cache c WHERE c.manga_id = item.manga_id))"""

// A verified Normal award can outlive its library and history entries.
internal const val NORMAL_JOURNEY_EXPORT_OWNER = "($NORMAL_MEMBER OR $NO_PRIVATE_CACHE)"

// Cached chapters require positive Normal ownership. A deleted history entry cannot grant it.
internal const val NORMAL_CHAPTER_EXPORT_OWNER = """(
	EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = item.manga_id AND f.deleted_at = 0
		AND EXISTS(SELECT 1 FROM favourite_categories fc WHERE fc.category_id = f.category_id
			AND fc.space = 0 AND fc.deleted_at = 0))
	OR (EXISTS(SELECT 1 FROM history h WHERE h.manga_id = item.manga_id AND h.space = 0 AND h.deleted_at = 0)
		AND $NO_PRIVATE_CACHE)
)"""

// A personal note can survive eviction. It must never authorize exporting a cached chapter list.
internal const val NORMAL_CHAPTER_BACKUP_ITEM = """(
	CASE WHEN EXISTS(SELECT 1 FROM chapters c WHERE c.manga_id = item.manga_id)
	THEN $NORMAL_CHAPTER_EXPORT_OWNER
	ELSE EXISTS(SELECT 1 FROM chapter_personal p WHERE p.manga_id = item.manga_id) AND $NORMAL_EXPORT_OWNER
	END
)"""

internal const val PRIVATE_CACHE_ONLY_IDS =
	"SELECT item.manga_id FROM private_chapter_cache item WHERE NOT $NORMAL_MEMBER"
