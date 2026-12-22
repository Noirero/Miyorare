package org.koitharu.kotatsu.explore.domain

import org.koitharu.kotatsu.R

internal enum class ShowcaseGenre(val label: Int, val symbol: String, vararg val aliases: String) {
	ACTION(R.string.showcase_action, "⚔️", "action", "aksi"),
	ADVENTURE(R.string.showcase_adventure, "🧭", "adventure", "petualangan"),
	COMEDY(R.string.showcase_comedy, "😄", "comedy", "komedi"),
	FANTASY(R.string.showcase_fantasy, "🪄", "fantasy", "fantasi"),
	HORROR(R.string.showcase_horror, "👻", "horror", "horor"),
	PSYCHOLOGICAL(R.string.showcase_psychological, "🧠", "psychological", "psikologis"),
	DRAMA(R.string.showcase_drama, "🎭", "drama"),
	ROMANCE(R.string.showcase_romance, "💕", "romance", "romansa", "romantis"),
	MYSTERY(R.string.showcase_mystery, "🔍", "mystery", "misteri"),
	THRILLER(R.string.showcase_thriller, "🕯️", "thriller", "cerita seru"),
	SCIFI(R.string.showcase_scifi, "🚀", "sci-fi", "fiksi ilmiah", "science fiction", "sci fi"),
	SLICE(R.string.showcase_slice, "🌱", "slice of life", "kehidupan sehari-hari"),
	SPORTS(R.string.showcase_sports, "🏅", "sports", "olahraga", "sport"),
	SUPERNATURAL(R.string.showcase_supernatural, "🌙", "supernatural", "supranatural"),
	HISTORY(R.string.showcase_history, "📜", "historical", "sejarah", "historis"),
	MARTIAL(R.string.showcase_martial, "🥋", "martial arts", "bela diri"),
	SCHOOL(R.string.showcase_school, "🎓", "school life", "kehidupan sekolah", "school"),
	ISEKAI(R.string.showcase_isekai, "🌌", "isekai");

	val priorityRow get() = this == HORROR || this == PSYCHOLOGICAL || this == DRAMA

	companion object {
		private val byName = entries.flatMap { genre -> genre.aliases.map { it to genre } }.toMap()

		fun fromTag(tag: String) = byName[tag.trim().lowercase()]
	}
}
