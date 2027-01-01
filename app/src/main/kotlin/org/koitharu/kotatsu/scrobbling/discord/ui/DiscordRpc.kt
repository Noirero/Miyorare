package org.koitharu.kotatsu.scrobbling.discord.ui

import android.content.Context
import dagger.hilt.android.ViewModelLifecycle
import dagger.hilt.android.lifecycle.RetainedLifecycle
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.core.LocalizedAppContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.lifecycleScope
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.ui.pager.ReaderUiState
import org.koitharu.kotatsu.scrobbling.discord.DiscordContentKind
import org.koitharu.kotatsu.scrobbling.discord.DiscordGateInput
import org.koitharu.kotatsu.scrobbling.discord.DiscordReadingResult
import org.koitharu.kotatsu.scrobbling.discord.DiscordSuppression
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceGate
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceInput
import org.koitharu.kotatsu.scrobbling.discord.DiscordReading
import org.koitharu.kotatsu.scrobbling.discord.InstalledDiscordTransport
import org.koitharu.kotatsu.scrobbling.discord.discordPresenceLabels
import java.time.LocalTime
import javax.inject.Inject

/** Only a visible reader can supply a fresh, privacy-checked card to the transport. */
@ViewModelScoped
class DiscordRpc @Inject constructor(
	@LocalizedAppContext private val context: Context,
	private val settings: AppSettings,
	private val database: MangaDatabase,
	private val favouritesRepository: FavouritesRepository,
	private val transport: InstalledDiscordTransport,
	lifecycle: ViewModelLifecycle,
) : RetainedLifecycle.OnClearedListener {

	private val coroutineScope = lifecycle.lifecycleScope
	private var observers: Job? = null
	@Volatile private var current: DiscordReading? = null
	private val libraryCheck = MutableStateFlow<LibraryCheck?>(null)
	private var sessionMangaId: Long? = null
	private var sessionStartedAt = 0L

	init {
		lifecycle.addOnClearedListener(this)
	}

	fun start(
		pages: StateFlow<ReaderUiState?>,
		incognito: StateFlow<Boolean?>,
		peek: StateFlow<Boolean>,
		card: suspend (ReaderUiState) -> DiscordReadingResult?,
	) {
		stop()
		lateinit var read: DiscordReading
		val privacy = DiscordPrivacyWatch()
		fun visible() = current === read && incognito.value == false && !peek.value
		read = {
			when {
				current !== read || incognito.value == null || privacy.unavailable -> null
				incognito.value == true -> DiscordSuppression.INCOGNITO
				peek.value -> DiscordSuppression.PEEK
				else -> pages.value?.let {
					card(it.copy(incognito = false, isPeek = false))
				}?.takeIf { visible() && !privacy.unavailable }
			}
		}
		current = read
		fun refresh(page: Boolean = false) {
			if (current !== read) return
			if (pages.value == null || incognito.value == null) transport.waiting(read)
			else transport.update(read, page)
		}
		observers = coroutineScope.launch {
			launch(start = CoroutineStart.UNDISPATCHED) {
				var chapter = pages.value?.chapter
				pages.drop(1).collect {
					refresh(page = it?.chapter == chapter)
					chapter = it?.chapter
				}
			}
			// Compare the first Room emission too: privacy can change while the observer starts.
			launch {
				libraryCheck.collectLatest { check ->
					if (check == null) return@collectLatest
					val decisions = observeDiscordLibraryPrivacy(database, favouritesRepository, check.mangaId, check.hidden)
					privacy.observe(decisions, check.decision) { refresh() }
				}
			}
			combine(settings.observe(*DISCORD_SETTING_KEYS), incognito, peek) { _, _, _ -> Unit }
				.collectLatest {
					while (isActive) {
						refresh()
						if (!visible() || !settings.isDiscordRpcEnabled) break
						val pause = settings.discordPausedUntilMillis - System.currentTimeMillis()
						when {
							pause > 0 -> delay(pause)
							settings.isDiscordScheduleEnabled -> delay(untilScheduleChange())
							else -> break
						}
					}
				}
		}
	}

	private fun untilScheduleChange(): Long {
		val now = LocalTime.now().toNanoOfDay() / 1_000_000L
		val start = settings.discordScheduleStartMinute * 60_000L
		val end = (settings.discordScheduleEndMinute + 1) * 60_000L
		fun remaining(boundary: Long) = (boundary - now - 1).mod(86_400_000L) + 1
		return minOf(remaining(start), remaining(end))
	}

	override fun onCleared() = stop()

	fun stop() {
		val read = current ?: return
		current = null
		observers?.cancel()
		libraryCheck.value = null
		transport.stop(read)
	}

	suspend fun presence(
		manga: Manga,
		state: ReaderUiState,
		coverUrl: String?,
		kind: DiscordContentKind,
		isPrivateSpace: Boolean,
	): DiscordReadingResult? {
		if (sessionMangaId != manga.id) {
			sessionMangaId = manga.id
			sessionStartedAt = System.currentTimeMillis()
		}
		val sourceTitle = manga.source.getTitle(context)
		val input = DiscordPresenceInput(
			title = manga.discordTitle(state.mangaName),
			kind = kind,
			chapterNumber = state.chapterNumber.takeIf { state.chaptersTotal > 0 },
			chaptersTotal = state.chaptersTotal.takeIf { it > 0 },
			pageNumber = (state.currentPage + 1).takeIf { state.totalPages > 0 },
			pagesTotal = state.totalPages.takeIf { it > 0 },
			chapterPercent = discordChapterPercent(state.isEpub, state.isEpubPaged, state.currentPage),
			sourceName = sourceTitle,
			sourceUrl = manga.publicUrl.takeUnless { manga.isLocal },
			coverUrl = coverUrl,
			startedAtMillis = sessionStartedAt,
		)
		val hiddenCategories = DiscordPresenceGate.parseHiddenList(settings.discordHiddenCategories)
		val categories = if (hiddenCategories.isEmpty()) emptyList() else categoryNames(manga.id, hiddenCategories)
		val privateOnly = isPrivateOnly(manga.id)
		// A Normal category can also hide a dual member while its Private reader is open.
		libraryCheck.value = if (isPrivateSpace && hiddenCategories.isEmpty()) null else LibraryCheck(
			manga.id, hiddenCategories, libraryDecision(privateOnly, categories.any { it.trim().lowercase() in hiddenCategories }),
		)
		val options = settings.discordPresenceOptions()
		val gate = DiscordGateInput(
			enabled = settings.isDiscordRpcEnabled,
			pausedUntilMillis = settings.discordPausedUntilMillis,
			nowMillis = System.currentTimeMillis(),
			scheduleEnabled = settings.isDiscordScheduleEnabled,
			scheduleStartMinute = settings.discordScheduleStartMinute,
			scheduleEndMinute = settings.discordScheduleEndMinute,
			minuteOfDay = LocalTime.now().let { it.hour * 60 + it.minute },
			isPrivateSpace = isPrivateSpace,
			isPrivateOnly = privateOnly,
			privateBehaviour = options.privateBehaviour,
			isIncognito = state.incognito,
			isPeek = state.isPeek,
			isNsfw = manga.isAdultForDiscord(),
			skipNsfw = settings.isDiscordRpcSkipNsfw,
			sourceCandidates = listOf(sourceTitle, manga.source.name),
			hiddenSources = DiscordPresenceGate.parseHiddenList(settings.discordHiddenSources),
			categoryNames = categories,
			hiddenCategories = hiddenCategories,
		)
		return DiscordPresenceGate.card(gate, input, options, context.discordPresenceLabels())
	}

	/** Atomic SQL classification plus fail-closed DB errors at the disclosure boundary. */
	private suspend fun isPrivateOnly(mangaId: Long): Boolean = runCatchingCancellable {
		database.getPrivateFavouritesDao().isPrivateOnly(mangaId)
	}.getOrDefault(true)

	/**
	 * Normal-space category names for the hidden-category check. Private
	 * categories are never read here. On error the hidden names themselves
	 * are reported back so the gate matches and fails closed.
	 */
	private suspend fun categoryNames(mangaId: Long, hidden: Set<String>): List<String> =
		runCatchingCancellable {
			favouritesRepository.observeCategories(mangaId, FavouriteSpace.NORMAL)
				.first()
				.map { it.title }
		}.getOrElse { hidden.toList() }

	private companion object {
		val DISCORD_SETTING_KEYS = arrayOf(
			AppSettings.KEY_DISCORD_RPC,
			AppSettings.KEY_DISCORD_RPC_SKIP_NSFW,
			AppSettings.KEY_DISCORD_PROFILE,
			AppSettings.KEY_DISCORD_ACTIVITY,
			AppSettings.KEY_DISCORD_PROVIDER,
			AppSettings.KEY_DISCORD_MEMBER_DISPLAY,
			AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR,
			AppSettings.KEY_DISCORD_SHOW_TITLE,
			AppSettings.KEY_DISCORD_SHOW_CHAPTER,
			AppSettings.KEY_DISCORD_SHOW_PAGE,
			AppSettings.KEY_DISCORD_SHOW_COVER,
			AppSettings.KEY_DISCORD_SHOW_SOURCE,
			AppSettings.KEY_DISCORD_SHOW_BUTTON,
			AppSettings.KEY_DISCORD_SCHEDULE_ENABLED,
			AppSettings.KEY_DISCORD_SCHEDULE_START,
			AppSettings.KEY_DISCORD_SCHEDULE_END,
			AppSettings.KEY_DISCORD_HIDDEN_SOURCES,
			AppSettings.KEY_DISCORD_HIDDEN_CATEGORIES,
			AppSettings.KEY_DISCORD_PAUSED_UNTIL,
		)
	}
}

// The continuous EPUB slider reports chapter permille, even for a downloaded novel.
internal fun discordChapterPercent(isEpub: Boolean, paged: Boolean, position: Int): Int? =
	if (isEpub && !paged) position.coerceIn(0, 1000) / 10 else null

private data class LibraryCheck(val mangaId: Long, val hidden: Set<String>, val decision: DiscordSuppression?)

private fun libraryDecision(isolated: Boolean, category: Boolean) = when {
	category -> DiscordSuppression.CATEGORY
	isolated -> DiscordSuppression.PRIVATE
	else -> null
}

// One watch per Reader. A failed subscription blocks page and renewal reads too.
internal class DiscordPrivacyWatch {
	@Volatile var unavailable = false
		private set

	suspend fun observe(decisions: Flow<DiscordSuppression?>, initial: DiscordSuppression?, refresh: () -> Unit) {
		decisions.retryWhen { cause, attempt ->
			if (cause is CancellationException || cause !is Exception) throw cause
			if (!unavailable) {
				unavailable = true
				refresh()
			}
			delay(1_000L shl attempt.coerceAtMost(4).toInt())
			true
		}.collect { decision ->
			val recovering = unavailable
			unavailable = false
			if (recovering || decision != initial) refresh()
		}
	}
}

// Recreate both queries on retry. Only a fresh read can authorize a send.
internal fun observeDiscordLibraryPrivacy(
	database: MangaDatabase,
	repository: FavouritesRepository,
	mangaId: Long,
	hidden: Set<String>,
): Flow<DiscordSuppression?> = flow {
	val privateOnly = database.getPrivateFavouritesDao().observePrivateOnly(mangaId)
	val hiddenCategory = if (hidden.isEmpty()) flowOf(false) else {
		repository.observeCategories(mangaId, FavouriteSpace.NORMAL)
			.map { categories -> categories.any { it.title.trim().lowercase() in hidden } }
	}
	emitAll(combine(privateOnly, hiddenCategory, ::libraryDecision).distinctUntilChanged())
}

internal fun Manga.discordTitle(displayTitle: String?): String {
	val effective = displayTitle?.takeIf { it.isNotBlank() } ?: title
	// The LN converter uses the raw path as the title for unnamed novels.
	return if (source.name.startsWith("LN_") && effective == url) "" else effective
}

private val adultGenres = setOf("adult", "hentai", "18+", "nsfw", "mature", "ecchi")

internal fun Manga.isAdultForDiscord(): Boolean = isNsfw() ||
	(contentRating == null && source.name.startsWith("LN_") && tags.any { it.title.trim().lowercase() in adultGenres })
