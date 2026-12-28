package org.koitharu.kotatsu.core.db.dao

// Alias the outer row as item so each keyset page uses indexed lookups. A Private history
// tombstone still owns the shared chapter cache. Only an active Normal membership overrides it.
private const val NORMAL_MEMBER =
	"EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = item.manga_id AND f.deleted_at = 0)"
private const val NO_PRIVATE_OWNER = """
	NOT EXISTS(SELECT 1 FROM private_favourites p WHERE p.manga_id = item.manga_id AND p.deleted_at = 0)
	AND NOT EXISTS(SELECT 1 FROM history h WHERE h.manga_id = item.manga_id AND h.space = 1)"""

internal const val NORMAL_EXPORT_OWNER = "($NORMAL_MEMBER OR ($NO_PRIVATE_OWNER))"

// Only chapter caches and Journey awards use the additional cache evidence.
internal const val NORMAL_CACHE_EXPORT_OWNER = """($NORMAL_MEMBER OR ($NO_PRIVATE_OWNER
	AND NOT EXISTS(SELECT 1 FROM private_chapter_cache c WHERE c.manga_id = item.manga_id)))"""

internal const val PRIVATE_CACHE_ONLY_IDS =
	"SELECT item.manga_id FROM private_chapter_cache item WHERE NOT $NORMAL_MEMBER"
