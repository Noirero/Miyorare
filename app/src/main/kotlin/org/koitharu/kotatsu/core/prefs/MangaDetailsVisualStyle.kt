package org.koitharu.kotatsu.core.prefs

import androidx.annotation.StringRes
import org.koitharu.kotatsu.R

internal enum class MangaDetailsVisualStyle(val id: String, @StringRes val title: Int) {
	CLASSIC("classic", R.string.manga_details_style_classic),
	SIGNATURE("signature", R.string.manga_details_style_signature),
	AURORA("aurora", R.string.manga_details_style_aurora),
	TITANIUM("titanium", R.string.manga_details_style_titanium),
	OBSIDIAN("obsidian", R.string.manga_details_style_obsidian),
	CINEMATIC("cinematic", R.string.manga_details_style_cinematic),
	MANGA_INK("manga_ink", R.string.manga_details_style_manga_ink),
	NEXUS("nexus", R.string.manga_details_style_nexus),
	ROYAL("royal", R.string.manga_details_style_royal),
	ATELIER("atelier", R.string.manga_details_style_atelier),
	BLOOM("bloom", R.string.manga_details_style_bloom);

	companion object {
		fun fromStoredValue(value: Any?): MangaDetailsVisualStyle = entries.firstOrNull { it.id == value } ?: CLASSIC
	}
}

internal fun MangaDetailsVisualStyle.forContent(isNormal: Boolean, isManga: Boolean): MangaDetailsVisualStyle =
	if (isNormal && isManga) this else MangaDetailsVisualStyle.CLASSIC
