package org.koitharu.kotatsu.details.ui

import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.forContent

internal enum class PrivateContentState { UNKNOWN, NORMAL, PRIVATE }

/** A completed lookup can still be UNKNOWN. Failure keeps the protected, unstyled renderer usable. */
internal data class DetailsMembership(
	val mangaId: Long?,
	val state: PrivateContentState = PrivateContentState.UNKNOWN,
	val pending: Boolean = true,
) {
	/** Null uses the existing loading presentation until the first eligible content has its material. */
	fun presentationStyle(
		detailsId: Long?,
		inScope: Boolean,
		applied: MangaDetailsVisualStyle?,
		alreadyPresented: Boolean,
	): MangaDetailsVisualStyle? {
		val classic = MangaDetailsVisualStyle.CLASSIC
		if (!inScope || applied == classic || detailsId == null) return classic
		if (mangaId != detailsId || pending) return if (alreadyPresented) classic else null
		if (applied == null && state == PrivateContentState.NORMAL) return null
		return (applied ?: classic).forContent(isNormal = state == PrivateContentState.NORMAL, isManga = inScope)
	}
}
