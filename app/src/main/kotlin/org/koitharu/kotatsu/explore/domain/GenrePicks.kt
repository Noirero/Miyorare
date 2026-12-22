package org.koitharu.kotatsu.explore.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.core.model.getLanguageCode
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.text.Normalizer
import java.util.Locale

internal const val PICKS_PREVIEW = 8
private const val SOURCE_BATCH = 5
private const val REFRESH_INTERVAL = 30 * 60_000L
private val whitespace = Regex("[\\s\\p{Z}]+")

internal fun pickTitle(title: String) = Normalizer.normalize(title, Normalizer.Form.NFKC)
	.trim().lowercase(Locale.ROOT).replace(whitespace, " ")

internal data class PickSource(
	val source: MangaSource,
	val pinned: Boolean,
	val sessions: Int,
	val language: String?,
)

internal fun rankPickSources(sources: List<PickSource>, language: String?): List<MangaSource> =
	sources.sortedWith(
		compareByDescending<PickSource> { it.pinned }
			.thenByDescending { it.sessions }
			.thenByDescending { language != null && language == it.language }
			.thenBy { it.source.name },
	).map { it.source }.distinctBy { it.name }

internal fun MangaSourceInfo.pickSource(usage: Map<String, Int>): PickSource {
	val language = mangaSource.getLanguageCode()?.lowercase(Locale.ROOT)
	return PickSource(mangaSource, isPinned, usage[name] ?: 0, if (language == "in") "id" else language?.ifBlank { "other" } ?: "other")
}

internal fun uniquePicks(books: Sequence<Manga>): List<Manga> {
	val ids = hashSetOf<Long>()
	val titles = hashSetOf<String>()
	return books.filter {
		val title = pickTitle(it.title)
		title.isNotEmpty() && it.id !in ids && titles.add(title) && ids.add(it.id)
	}.toList()
}

internal data class PickState(
	val books: List<Manga> = emptyList(),
	val asked: Int = 0,
	val loading: Boolean = false,
	val refreshing: Boolean = false,
	val refreshVersion: Int = 0,
	val retry: Boolean = false,
	val hasMore: Boolean = true,
	val lastSuccess: Long? = null,
) {
	val finished get() = !hasMore && !retry && !loading

	fun minutesLeft(now: Long): Int {
		val elapsed = (now - (lastSuccess ?: return 0)).coerceAtLeast(0L)
		return ((REFRESH_INTERVAL - elapsed).coerceAtLeast(0) + 59_999L).div(60_000L).toInt()
	}

	fun preview(local: List<Manga>): List<Manga> =
		if (books.size >= PICKS_PREVIEW) books.take(PICKS_PREVIEW)
		else uniquePicks(books.asSequence() + local.asSequence()).take(PICKS_PREVIEW)

	fun items(first: List<Manga>, local: List<Manga>): List<Manga> {
		val tail = if (books.isEmpty() && (finished || retry)) local else books
		return uniquePicks(first.asSequence() + tail.asSequence())
	}
}

internal data class PickResult(val books: List<Manga>, val received: Int = books.size)

internal enum class PickAction { NEXT, RETRY, REFRESH }

/** One ViewModel-local shelf. The visible screen owns the jobs, never this cache. */
internal class GenrePicks(
	private val sources: List<MangaSource>,
	private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
	private val fetch: suspend (MangaSource, Int) -> PickResult,
) {
	private data class Page(val source: Int, val offset: Int)
	private val pending = ArrayDeque(sources.indices.map { Page(it, 0) })
	private val failed = linkedMapOf<Int, Page>()
	private val pages = mutableMapOf<Int, List<Manga>>()
	private val progress = MutableStateFlow(PickState(hasMore = sources.isNotEmpty()))
	val state = progress.asStateFlow()

	// A stable source index breaks ties even when a slower source responds last.
	private fun merge(): List<Manga> {
		val ordered = pages.toSortedMap().values
		return uniquePicks(sequence {
			for (rank in 0 until (ordered.maxOfOrNull { it.size } ?: 0)) {
				for (books in ordered) books.getOrNull(rank)?.let { yield(it) }
			}
		})
	}

	/** Calls are serialized on the UI dispatcher. The repository performs I/O off that dispatcher. */
	suspend fun load(action: PickAction) {
		val old = state.value
		if (old.loading) return
		val refresh = action == PickAction.REFRESH
		val batch = when (action) {
			PickAction.NEXT -> pending.take(SOURCE_BATCH).takeWhile { (it.offset == 0) == (pending.first().offset == 0) }
			PickAction.RETRY -> failed.values.sortedBy { it.source }.take(SOURCE_BATCH)
			PickAction.REFRESH -> {
				if (old.minutesLeft(clock()) > 0) return
				sources.indices.take(SOURCE_BATCH).map { Page(it, 0) }
			}
		}
		if (batch.isEmpty()) return
		val attempted = maxOf(old.asked, batch.maxOf { it.source } + 1)
		progress.value = old.copy(loading = true, refreshing = refresh, asked = attempted)
		val completed = mutableSetOf<Page>()
		val next = mutableMapOf<Int, Page>()
		var refreshed = false
		try {
			coroutineScope {
				for (page in batch) launch {
					val result = try {
						withTimeoutOrNull(10_000L) { fetch(sources[page.source], page.offset) }
					} catch (e: CancellationException) {
						currentCoroutineContext().ensureActive()
						null
					} catch (_: Exception) {
						null
					}
					currentCoroutineContext().ensureActive()
					completed += page
					if (result == null) {
						failed[page.source] = page
						return@launch
					}
					failed.remove(page.source)
					val books = result.books
					if (books.isEmpty()) return@launch
					val previous = pages[page.source].orEmpty()
					val combined = uniquePicks((if (page.offset == 0) emptyList() else previous).asSequence() + books.asSequence())
					if (combined.isEmpty() || (page.offset != 0 && combined.size == previous.size)) return@launch
					if (refresh && !refreshed) {
						refreshed = true
						// Retain the last good answers until each source actually replaces its own.
						pending.clear()
						pending.addAll(sources.indices.drop(batch.size).map { Page(it, 0) })
						failed.keys.removeAll { it >= batch.size }
					}
					pages[page.source] = combined
					next[page.source] = Page(page.source, page.offset + result.received)
					progress.value = progress.value.copy(books = merge(), lastSuccess = clock())
				}
			}
		} finally {
			// Unfinished work stays available after a cancelled screen. Queue the next round in
			// source order, behind all sources that have not had their first turn.
			pending.removeAll { it in completed || it.source in next || it.source in failed }
			if (refreshed) batch.asReversed().filterNot { it in completed }.forEach { pending.addFirst(it) }
			next.toSortedMap().values.forEach { pending.addLast(it) }
			progress.value = progress.value.copy(
				loading = false, refreshing = false, retry = failed.isNotEmpty(), hasMore = pending.isNotEmpty(),
				refreshVersion = if (refreshed) old.refreshVersion + 1 else old.refreshVersion,
			)
		}
	}
}
