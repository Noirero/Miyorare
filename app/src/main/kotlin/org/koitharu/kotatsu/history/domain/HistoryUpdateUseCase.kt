package org.koitharu.kotatsu.history.domain

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.ui.ReaderState
import javax.inject.Inject

class HistoryUpdateUseCase @Inject constructor(
	private val historyRepository: HistoryRepository,
	session: PrivateFavouritesSession,
) {
	// Bound to the Reader instance, before any asynchronous progress saves can outlive it.
	private val access = session.Access()

	suspend operator fun invoke(
		manga: Manga,
		readerState: ReaderState,
		percent: Float,
		space: FavouriteSpace,
		active: () -> Boolean = { true },
	) {
		historyRepository.addOrUpdate(
			manga = manga,
			chapterId = readerState.chapterId,
			page = readerState.page,
			scroll = readerState.scroll,
			percent = percent,
			force = false,
			space = space,
			feedAuthorized = { active() && (space == FavouriteSpace.NORMAL || access.isValid()) },
		)
	}

	@OptIn(DelicateCoroutinesApi::class)
	fun invokeAsync(
		manga: Manga,
		readerState: ReaderState,
		percent: Float,
		space: FavouriteSpace,
	) = processLifecycleScope.launch(Dispatchers.Default, CoroutineStart.ATOMIC) {
		val readerJob = coroutineContext[kotlinx.coroutines.Job]
		runCatchingCancellable {
			withContext(NonCancellable) {
				invoke(manga, readerState, percent, space) { readerJob?.isActive == true }
			}
		}.onFailure {
			it.printStackTraceDebug()
		}
	}
}
