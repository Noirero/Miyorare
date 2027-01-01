package org.koitharu.kotatsu.explore.domain

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.isNormalChapterReadKey
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.explore.data.ExploreContentClass
import org.koitharu.kotatsu.explore.data.ExploreContentFilter
import org.koitharu.kotatsu.explore.data.ExploreContentPreferences
import org.koitharu.kotatsu.explore.data.ExploreContentState
import org.koitharu.kotatsu.favourites.domain.FavouriteUnreadCounter
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import javax.inject.Inject

internal data class ContinueCard(
	val manga: Manga,
	val unread: Int,
	val chapter: String?,
	val progress: Float?,
)

internal data class ExploreVisibility(
	val generation: Long,
	val state: ExploreContentState,
	val overrides: Map<String, ExploreContentClass>,
	val disableNsfw: Boolean,
) {
	fun allows(manga: Manga, content: ExploreContentPreferences): Boolean =
		allows(manga.source, manga.isNsfw(), content)

	fun allows(source: MangaSource, nsfw: Boolean, content: ExploreContentPreferences): Boolean {
		val adult = nsfw || content.classify(source, overrides) == ExploreContentClass.NSFW
		if (adult && (disableNsfw || !state.isNsfwVisible)) return false
		return when (state.filter) {
			ExploreContentFilter.ALL -> true
			ExploreContentFilter.SFW -> !adult
			ExploreContentFilter.NSFW -> adult
		}
	}

	fun current(settings: AppSettings, content: ExploreContentPreferences): Boolean {
		val revision = PrivateFavouritesIsolation.searchRevision.value
		return revision.mutations == 0 && generation == revision.generation &&
			state == content.contentState.value && overrides == content.overrides.value &&
			disableNsfw == settings.isNsfwContentDisabled
	}
}

internal data class ContinueShelf(val visibility: ExploreVisibility, val cards: List<ContinueCard>)

class ExploreContinue @Inject constructor(
	private val db: MangaDatabase,
	private val settings: AppSettings,
	private val content: ExploreContentPreferences,
	private val counter: FavouriteUnreadCounter,
) {
	internal fun observe(): Flow<ContinueShelf?> =
		settings.observeAsFlow(AppSettings.KEY_EXPLORE_CONTINUE) { isExploreContinueEnabled }
			.flatMapLatest { enabled ->
				if (!enabled) return@flatMapLatest flowOf(null)
				PrivateFavouritesIsolation.observeDiscovery { revision, _ ->
					val changes = db.invalidationTracker.createFlow(
						"tracks", "manga", "history", "chapters", "chapter_progress",
						"favourites", "private_favourites", "favourite_categories",
					)
					combine(
						changes,
						settings.observeChanges().filter {
							it == AppSettings.KEY_TRACK_SOURCES || it == AppSettings.KEY_TRACKER_ENABLED ||
								it?.isNormalChapterReadKey() == true
						}
							.onStart { emit(null) },
						settings.observeAsFlow(AppSettings.KEY_DISABLE_NSFW) { isNsfwContentDisabled },
						content.contentState,
						content.overrides,
					) { _, _, disabled, state, overrides ->
						ExploreVisibility(revision.generation, state, overrides, disabled)
					}.mapLatest { visibility ->
						val cards = read(visibility)
						if (cards.isEmpty() || !visibility.current(settings, content)) null
						else ContinueShelf(visibility, cards)
					}
				}
			}.flowOn(Dispatchers.IO)

	// Keep the track order. The Feed's new-chapter counter is not the user's unread count.
	internal suspend fun read(visibility: ExploreVisibility): List<ContinueCard> {
		val result = mutableListOf<ContinueCard>()
		if (!settings.isTrackerEnabled) return emptyList()
		// Smart-update skips control network checks, not which titles the user follows.
		val sources = settings.trackSources
		val tracks = db.getMangaDao().findExploreTracks(
			trackHistory = AppSettings.TRACK_HISTORY in sources,
			trackFavourites = AppSettings.TRACK_FAVOURITES in sources,
		)
		for (batch in tracks.chunked(32)) {
			val candidates = batch.mapNotNull { row ->
				val manga = row.manga.toManga(emptySet(), null)
				if (visibility.allows(manga, content)) row to manga else null
			}
			val snapshot = db.withTransaction {
				counter.getSnapshot(
					mangaIds = candidates.map { it.second.id },
					includeUnread = true,
					legacyNovelIds = candidates.filter { it.second.isNovelContent }.mapTo(hashSetOf()) { it.second.id },
				)
			}
			for ((row, manga) in candidates) {
				val unread = snapshot.getUnreadCountOrNull(manga.id) ?: continue
				if (unread > 0) result += ContinueCard(manga, unread, row.chapter, row.progress)
			}
		}
		return result
	}
}
