package org.koitharu.kotatsu.scrobbling.discord.ui

import android.content.Context
import android.os.SystemClock
import androidx.annotation.AnyThread
import dagger.hilt.android.ViewModelLifecycle
import dagger.hilt.android.lifecycle.RetainedLifecycle
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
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
import org.koitharu.kotatsu.scrobbling.discord.DiscordGateDecision
import org.koitharu.kotatsu.scrobbling.discord.DiscordGateInput
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceFormatter
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceGate
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceInput
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceTransport
import org.koitharu.kotatsu.scrobbling.discord.DiscordPrivateBehaviour
import org.koitharu.kotatsu.scrobbling.discord.InstalledDiscordTransport
import org.koitharu.kotatsu.scrobbling.discord.discordPresenceLabels
import java.time.LocalTime
import javax.inject.Inject

/** Minimum spacing between presence publishes; page turns coalesce. */
private const val DEBOUNCE_TIMEOUT = 16_000L
private const val DEBOUNCE_POLL = 250L

/**
 * Reader-side Discord presence publisher.
 *
 * One shared worker owns every publish and clear: a newer reading snapshot
 * replaces the pending one instead of cancelling a send halfway, and a clear
 * requested during a send runs right after it. The disclosure gate is
 * evaluated fresh inside the worker (settings, Private classification,
 * hidden source/category), and Private classification is checked once more
 * immediately before publishing, so a membership change during the debounce
 * can never leak a stale title. No account credential is involved at any
 * point; publishing goes through [DiscordPresenceTransport] only.
 */
@ViewModelScoped
class DiscordRpc @Inject constructor(
	@LocalizedAppContext private val context: Context,
	private val settings: AppSettings,
	private val database: MangaDatabase,
	private val favouritesRepository: FavouritesRepository,
	private val transport: InstalledDiscordTransport,
	lifecycle: ViewModelLifecycle,
) : RetainedLifecycle.OnClearedListener {

	private val coroutineScope = lifecycle.lifecycleScope + Dispatchers.Default
	private val lock = Any()

	/** Immutable snapshot of one reading state plus its privacy flags. */
	private data class Request(
		val mangaId: Long,
		val input: DiscordPresenceInput,
		val isPrivateSpace: Boolean,
		val isIncognito: Boolean,
		val isPeek: Boolean,
		val isNsfw: Boolean,
		val sourceCandidates: List<String>,
	)

	private var pending: Request? = null
	private var lastRequest: Request? = null
	private var clearRequested = false
	private var worker: Job? = null
	private var lastPublishElapsed = 0L
	private var sessionMangaId: Long? = null
	private var sessionStartedAt = 0L

	init {
		lifecycle.addOnClearedListener(this)
		coroutineScope.launch {
			settings.observe(*DISCORD_SETTING_KEYS).collect {
				// Any presence setting change re-evaluates the current reading
				// state through the gate: disabling, pausing, hiding the source
				// or narrowing the profile all take effect without waiting for
				// the next page turn.
				val request = synchronized(lock) { lastRequest } ?: return@collect
				enqueue(request)
			}
		}
		coroutineScope.launch {
			merge(
				favouritesRepository.observeFavouritesChanges(FavouriteSpace.NORMAL),
				favouritesRepository.observeFavouritesChanges(FavouriteSpace.PRIVATE),
			).collect {
				val request = synchronized(lock) { lastRequest } ?: return@collect
				enqueue(request)
			}
		}
	}

	override fun onCleared() {
		clearRpc()
	}

	/** Clears the published presence; runs after any send already in flight. */
	@AnyThread
	fun clearRpc() {
		synchronized(lock) {
			pending = null
			clearRequested = true
			ensureWorkerLocked()
		}
	}

	/** Marks the current presence idle, keeping the same gate checks. */
	@AnyThread
	fun setIdle() {
		val request = synchronized(lock) { lastRequest } ?: return
		enqueue(request.copy(input = request.input.copy(idle = true)))
	}

	@AnyThread
	fun updateRpc(
		manga: Manga,
		state: ReaderUiState,
		coverUrl: String?,
		kind: DiscordContentKind,
		isPrivateSpace: Boolean,
		isIncognito: Boolean,
		isPeek: Boolean,
	) {
		val startedAt = synchronized(lock) {
			if (sessionMangaId != manga.id) {
				sessionMangaId = manga.id
				sessionStartedAt = System.currentTimeMillis()
			}
			sessionStartedAt
		}
		val sourceTitle = manga.source.getTitle(context)
		enqueue(
			Request(
				mangaId = manga.id,
				input = DiscordPresenceInput(
					title = state.mangaName?.takeIf { it.isNotBlank() } ?: manga.title,
					kind = kind,
					chapterNumber = state.chapterNumber.takeIf { state.chaptersTotal > 0 },
					chaptersTotal = state.chaptersTotal.takeIf { it > 0 },
					pageNumber = (state.currentPage + 1).takeIf { state.totalPages > 0 },
					pagesTotal = state.totalPages.takeIf { it > 0 },
					sourceName = sourceTitle,
					sourceUrl = manga.publicUrl.takeUnless { manga.isLocal },
					coverUrl = coverUrl,
					startedAtMillis = startedAt,
					idle = false,
				),
				isPrivateSpace = isPrivateSpace,
				isIncognito = isIncognito,
				isPeek = isPeek,
				isNsfw = manga.isNsfw(),
				sourceCandidates = listOf(sourceTitle, manga.source.name),
			),
		)
	}

	private fun enqueue(request: Request) {
		synchronized(lock) {
			lastRequest = request
			pending = request
			clearRequested = false
			ensureWorkerLocked()
		}
	}

	private fun ensureWorkerLocked() {
		if (worker?.isActive == true) return
		worker = coroutineScope.launch { runWorker() }
	}

	private suspend fun runWorker() {
		while (true) {
			val work = synchronized(lock) {
				when {
					clearRequested -> {
						clearRequested = false
						Work.Clear
					}

					pending != null -> Work.Publish(pending!!).also { pending = null }

					else -> {
						// Release the worker slot atomically with the empty
						// check, so a snapshot arriving as this worker exits
						// starts a new worker instead of being stranded.
						worker = null
						null
					}
				}
			} ?: return
			when (work) {
				Work.Clear -> withContext(NonCancellable) { transport.clear() }
				is Work.Publish -> publish(work.request)
			}
		}
	}

	private sealed interface Work {
		data object Clear : Work
		data class Publish(val request: Request) : Work
	}

	private suspend fun publish(request: Request) {
		// Debounce page turns, but wake up promptly when a newer snapshot or
		// a clear supersedes this one so stale data is never published.
		while (true) {
			val remaining = lastPublishElapsed + DEBOUNCE_TIMEOUT - SystemClock.elapsedRealtime()
			if (remaining <= 0L) break
			val superseded = synchronized(lock) { clearRequested || pending != null }
			if (superseded) {
				// The newer work is already queued; the worker loop picks it
				// up next and this stale snapshot is dropped unpublished.
				return
			}
			delay(minOf(remaining, DEBOUNCE_POLL))
		}

		val options = settings.discordPresenceOptions()
		val gate = DiscordPresenceGate.evaluate(gateInput(request, options.privateBehaviour))
		val labels = context.discordPresenceLabels()
		when (gate.decision) {
			DiscordGateDecision.CLEAR -> transport.clear()

			DiscordGateDecision.SHOW_GENERIC -> {
				// The generic status contains no reading data by construction,
				// so no further classification check is needed before sending.
				transport.update(DiscordPresenceFormatter.generic(labels, options, request.input))
				lastPublishElapsed = SystemClock.elapsedRealtime()
			}

			DiscordGateDecision.SHOW -> {
				// Classification can change while gate inputs are gathered;
				// verify once more immediately before publishing details.
				if (isPrivateOnly(request.mangaId)) {
					val privateGate = DiscordPresenceGate.evaluate(
						gateInput(request, options.privateBehaviour, forcePrivateOnly = true),
					)
					if (privateGate.decision == DiscordGateDecision.SHOW_GENERIC) {
						transport.update(
							DiscordPresenceFormatter.generic(labels, options, request.input),
						)
						lastPublishElapsed = SystemClock.elapsedRealtime()
					} else {
						transport.clear()
					}
				} else {
					transport.update(
						DiscordPresenceFormatter.format(request.input, options, labels),
					)
					lastPublishElapsed = SystemClock.elapsedRealtime()
				}
			}
		}
	}

	private suspend fun gateInput(
		request: Request,
		privateBehaviour: DiscordPrivateBehaviour,
		forcePrivateOnly: Boolean = false,
	): DiscordGateInput {
		val hiddenCategories = DiscordPresenceGate.parseHiddenList(settings.discordHiddenCategories)
		return DiscordGateInput(
			enabled = settings.isDiscordRpcEnabled,
			pausedUntilMillis = settings.discordPausedUntilMillis,
			nowMillis = System.currentTimeMillis(),
			scheduleEnabled = settings.isDiscordScheduleEnabled,
			scheduleStartMinute = settings.discordScheduleStartMinute,
			scheduleEndMinute = settings.discordScheduleEndMinute,
			minuteOfDay = LocalTime.now().let { it.hour * 60 + it.minute },
			isPrivateSpace = request.isPrivateSpace,
			isPrivateOnly = forcePrivateOnly || isPrivateOnly(request.mangaId),
			privateBehaviour = privateBehaviour,
			isIncognito = request.isIncognito,
			isPeek = request.isPeek,
			isNsfw = request.isNsfw,
			skipNsfw = settings.isDiscordRpcSkipNsfw,
			sourceCandidates = request.sourceCandidates,
			hiddenSources = DiscordPresenceGate.parseHiddenList(settings.discordHiddenSources),
			categoryNames = if (hiddenCategories.isEmpty()) {
				emptyList()
			} else {
				categoryNames(request.mangaId, hiddenCategories)
			},
			hiddenCategories = hiddenCategories,
		)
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
			AppSettings.KEY_DISCORD_ACTIVITY_NAME,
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
