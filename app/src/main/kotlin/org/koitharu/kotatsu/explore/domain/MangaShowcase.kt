package org.koitharu.kotatsu.explore.domain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.dao.PicksMembership
import org.koitharu.kotatsu.core.db.entity.ContentRating as storedRating
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.MangaSource as resolveSource
import org.koitharu.kotatsu.core.model.isBroken
import org.koitharu.kotatsu.core.model.isExternalSource
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.explore.data.ExploreContentPreferences
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.suggestions.domain.TagsBlacklist
import javax.inject.Inject
import javax.inject.Provider

internal data class ShowcaseOptions(
	val visibility: ExploreVisibility,
	val suggestions: Boolean,
	val hideLibrary: Boolean,
	val excludeAdult: Boolean,
	val excludedTags: Set<String>,
)

internal data class PicksInput(val sources: List<MangaSourceInfo>, val language: String?)

internal class PrivatePicks(members: List<PicksMembership>) {
	private val ids = members.mapTo(hashSetOf()) { it.id }
	private val titles = members.mapTo(hashSetOf()) { pickTitle(it.title) }

	operator fun contains(manga: Manga): Boolean = manga.id in ids || pickTitle(manga.title) in titles
}

internal data class Showcase(
	val options: ShowcaseOptions,
	val top: List<Manga>,
	val taste: List<Manga>,
	val groups: Map<ShowcaseGenre, List<Manga>>,
	val picks: Map<ShowcaseGenre, GenrePicks> = emptyMap(),
	val tasteGroups: Map<ShowcaseGenre, List<Manga>> = groups,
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

	// The injected instance belongs to ExploreViewModel. No catalogue survives a visibility change.
	private data class Scope(
		val options: ShowcaseOptions,
		val ranked: List<MangaSource>,
		val membership: Set<PicksMembership>,
	)
	private var scope: Scope? = null
	private val cache = mutableMapOf<ShowcaseGenre, GenrePicks>()

	internal fun observe(
		input: Flow<PicksInput>,
		repositories: Provider<MangaRepository.Factory>,
	): Flow<Showcase?> = PrivateFavouritesIsolation.observeDiscovery { revision, _ ->
		combine(
			db.invalidationTracker.createFlow(
				"tracks", "manga", "manga_tags", "tags", "suggestions", "history", "stats",
				"favourites", "private_favourites", "favourite_categories",
			),
			settings.observeChanges().filter {
				it == AppSettings.KEY_DISABLE_NSFW || it?.startsWith("suggestions") == true
			}.onStart { emit(null) },
			content.contentState,
			content.overrides,
			input,
		) { _, _, _, _, sources -> options(revision.generation) to sources }
			.mapLatest { (options, sources) -> load(options, sources, repositories).takeIf(::current) }
	}.flowOn(Dispatchers.IO)

	internal suspend fun load(
		options: ShowcaseOptions,
		input: PicksInput = PicksInput(emptyList(), null),
		repositories: Provider<MangaRepository.Factory>? = null,
	): Showcase {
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
		val membership = dao.findPrivatePicksMembership()
		val hidden = PrivatePicks(membership)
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
		val usage = dao.findPicksUsage().associate { it.source to it.sessions }
		val sources = rankPickSources(
			input.sources.filter {
				it.isEnabled && it.isExternalSource() && !it.isBroken && !it.isNovelSource &&
					visible(it.mangaSource, it.mangaSource.isNsfw())
			}.map { it.pickSource(usage) }, input.language,
		)
		val identity = Scope(options, sources, membership.toSet())
		currentCoroutineContext().ensureActive()
		if (scope != identity) {
			cache.clear()
			scope = identity
		}
		val local = groups.mapValues { (_, books) ->
			uniquePicks(books.asSequence().filterNot { it in hidden })
		}.filterValues { it.isNotEmpty() }
		val shelves = local.keys.associateWith { genre ->
			cache.getOrPut(genre) {
				GenrePicks(sources) { source, offset ->
					pickSourceRequest {
						val repository = requireNotNull(repositories).get().create(source)
						val candidates = repository.popularGenre(genre, offset)
						val eligible = candidates.filter { manga ->
							manga.source.name == source.name && !manga.isNovelContent && manga !in hidden &&
								visible(manga.source, manga.isNsfw()) && manga !in excluded
						}
						PickResult(eligible, candidates.size)
					}
				}
			}
		}
		return Showcase(
			options, top, ranked.sortedByDescending { it.second }.map { it.first },
			local, shelves, groups,
		)
	}
}
