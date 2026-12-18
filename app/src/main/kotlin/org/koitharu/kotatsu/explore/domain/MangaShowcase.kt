package org.koitharu.kotatsu.explore.domain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.ContentRating as storedRating
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.MangaSource as resolveSource
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.explore.data.ExploreContentPreferences
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.suggestions.domain.TagsBlacklist
import javax.inject.Inject

internal data class ShowcaseOptions(
	val visibility: ExploreVisibility,
	val suggestions: Boolean,
	val hideLibrary: Boolean,
	val excludeAdult: Boolean,
	val excludedTags: Set<String>,
)

internal data class Showcase(
	val options: ShowcaseOptions,
	val top: List<Manga>,
	val taste: List<Manga>,
	val groups: Map<ShowcaseGenre, List<Manga>>,
)

class MangaShowcase @Inject constructor(
	private val db: MangaDatabase,
	private val settings: AppSettings,
	private val content: ExploreContentPreferences,
) {
	private fun options(generation: Long) = ShowcaseOptions(
		ExploreVisibility(generation, content.contentState.value, content.overrides.value, settings.isNsfwContentDisabled),
		settings.isSuggestionsEnabled, settings.isSuggestionsHideLibrary,
		settings.isSuggestionsExcludeNsfw, settings.suggestionsTagsBlacklist,
	)

	internal fun current(data: Showcase): Boolean {
		val revision = PrivateFavouritesIsolation.searchRevision.value
		return revision.mutations == 0 && data.options == options(revision.generation)
	}

	internal fun observe(): Flow<Showcase?> = PrivateFavouritesIsolation.observeDiscovery { revision, _ ->
		combine(
			db.invalidationTracker.createFlow(
				"tracks", "manga", "manga_tags", "tags", "suggestions", "history",
				"favourites", "private_favourites", "favourite_categories",
			),
			settings.observeChanges().filter {
				it == AppSettings.KEY_DISABLE_NSFW || it?.startsWith("suggestions") == true
			}.onStart { emit(null) },
			content.contentState,
			content.overrides,
		) { _, _, _, _ -> options(revision.generation) }
			.mapLatest { load(it).takeIf(::current) }
	}.flowOn(Dispatchers.IO)

	internal suspend fun load(options: ShowcaseOptions): Showcase {
		val dao = db.getMangaDao()
		fun visible(source: MangaSource, nsfw: Boolean): Boolean =
			!(options.excludeAdult && nsfw) && options.visibility.allows(source, nsfw, content)

		// Keep the original weight per tag without reading entire library records into memory.
		val preference = mutableMapOf<ShowcaseGenre, Int>()
		for (tag in dao.findShowcaseTasteTags()) {
			val genre = ShowcaseGenre.fromTag(tag.title) ?: continue
			val source = resolveSource(tag.source)
			val adult = storedRating(tag.contentRating)?.let { it == ContentRating.ADULT } ?: tag.nsfw
			if (visible(source, adult || source.isNsfw())) {
				preference[genre] = preference.getOrDefault(genre, 0) + tag.frequency
			}
		}
		val excluded = TagsBlacklist(options.excludedTags, 0.4f)
		val groups = mutableMapOf<ShowcaseGenre, MutableList<Manga>>()
		val ranked = mutableListOf<Pair<Manga, Int>>()
		val top = mutableListOf<Manga>()
		// Local relevance and most recent tracked chapter are the only ranking signals available.
		for (row in dao.findShowcaseManga(options.suggestions, options.hideLibrary)) {
			val manga = row.toManga()
			if (manga.isNovelContent || !visible(manga.source, manga.isNsfw()) || manga in excluded) continue
			if (top.size < 5) top.add(manga)
			val genres = manga.tags.mapNotNull { ShowcaseGenre.fromTag(it.title) }.distinct()
			for (genre in genres) groups.getOrPut(genre) { mutableListOf() }.add(manga)
			val score = genres.sumOf { preference[it] ?: 0 }
			if (score > 0) ranked.add(manga to score)
		}
		return Showcase(options, top, ranked.sortedByDescending { it.second }.map { it.first }, groups)
	}
}
