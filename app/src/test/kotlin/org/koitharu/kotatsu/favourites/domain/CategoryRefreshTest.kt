package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryRefreshTest {
	@Test fun balancedReusesPositiveAndNegativeChecksOnlyAtTheSameKnownTimestamp() {
		for (cached in listOf(0L, 5L, -5L, 6L)) {
			assertEquals(false, DownloadScanMode.FAST.needsChapterCheck(5, cached))
			assertEquals(true, DownloadScanMode.THOROUGH.needsChapterCheck(5, cached))
			assertEquals(cached != 5L && cached != -5L, DownloadScanMode.BALANCED.needsChapterCheck(5, cached))
			assertEquals(true, DownloadScanMode.BALANCED.needsChapterCheck(0, cached))
		}
	}

	@Test fun modesOnlyVisitTheSelectedTitlesOnce() = runBlocking {
		for (mode in RefreshMode.entries) {
			val web = mutableListOf<Long>()
			val files = mutableListOf<Long>()
			val progress = mutableListOf<RefreshCounts>()
			runCategoryRefresh(listOf(9L, 2L, 9L), mode, {
				web.add(it)
				RefreshResult.CHECKED
			}, {
				files.add(it)
				RefreshResult.UPDATED
			}, { progress.add(it) })
			val expected = listOf(9L, 2L)
			assertEquals(if (mode == RefreshMode.DOWNLOADS) emptyList() else expected, web)
			assertEquals(if (mode == RefreshMode.CHAPTERS) emptyList() else expected, files)
			assertEquals(RefreshCounts(web.size + files.size, web.size, files.size), progress.last())
			assertEquals(100, progress.last().percent)
		}
	}

	@Test fun emptyCategoryDoesNotStartAndOfflineStopsBeforeDiskWork() = runBlocking {
		val progress = mutableListOf<RefreshCounts>()
		runCategoryRefresh(emptyList(), RefreshMode.BOTH, { error("unexpected") }, { error("unexpected") }) { progress.add(it) }
		assertTrue(progress.isEmpty())
		val result = runCatching {
			runCategoryRefresh(setOf(1L), RefreshMode.BOTH, { throw RefreshOffline() }, { error("unexpected") }) { progress.add(it) }
		}
		assertTrue(result.exceptionOrNull() is RefreshOffline)
		assertEquals(2, progress.single().remaining)
	}

	@Test fun sourceFailureDoesNotPreventLaterChecks() = runBlocking {
		var summary = RefreshCounts(0)
		runCategoryRefresh(listOf(1L, 2L, 3L), RefreshMode.CHAPTERS, {
			when (it) {
				1L -> error("unavailable")
				2L -> RefreshResult.SKIPPED
				else -> RefreshResult.UPDATED
			}
		}, { error("unexpected") }) { summary = it }
		assertEquals(RefreshCounts(3, updated = 1, skipped = 1, failed = 1), summary)
	}

	@Test fun cancellationBetweenStepsPreservesCompletedWork() = runBlocking {
		val scanning = CompletableDeferred<Unit>()
		var summary = RefreshCounts(0)
		val job = launch {
			runCategoryRefresh(listOf(1L, 2L), RefreshMode.BOTH, { RefreshResult.UPDATED }, {
				scanning.complete(Unit)
				awaitCancellation()
			}) { summary = it }
		}
		scanning.await()
		job.cancelAndJoin()
		assertEquals(RefreshCounts(4, updated = 1), summary)
		assertEquals(3, summary.remaining)
		assertEquals(25, summary.percent)
	}
}
