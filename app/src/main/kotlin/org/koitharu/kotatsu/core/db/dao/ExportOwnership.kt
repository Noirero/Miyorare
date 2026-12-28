package org.koitharu.kotatsu.core.db.dao

// Alias the outer row as item so each keyset page uses indexed lookups. A Private history
// tombstone still owns the shared chapter cache. Only an active Normal membership overrides it.
internal const val NORMAL_EXPORT_OWNER = """(
	EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = item.manga_id AND f.deleted_at = 0)
	OR (
		NOT EXISTS(SELECT 1 FROM private_favourites p WHERE p.manga_id = item.manga_id AND p.deleted_at = 0)
		AND NOT EXISTS(SELECT 1 FROM history h WHERE h.manga_id = item.manga_id AND h.space = 1)
	)
)"""
