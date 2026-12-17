package org.koitharu.kotatsu.settings.sources.catalog

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ManualExtensionDownloadsTest {

	@Test fun hundredsOfRequestsStayBoundedThroughSlowInstallerAndCompleteInOrder() = runTest {
		val batch = Batch(this, 310)
		try {
			batch.pump()
			runCurrent()
			assertEquals(listOf(1L, 2L, 3L, 4L), batch.started)
			batch.finishDownload(1)
			batch.install(1)
			runCurrent()
			assertEquals(listOf(1L, 2L, 3L, 4L, 5L), batch.started)
			// Completing downloads cannot create more slots while the installer is waiting.
			for (id in 2L..5L) batch.finishDownload(id)
			assertEquals(listOf(2L, 3L, 4L, 5L), batch.ready.toList())
			assertFalse(batch.downloads.canStart)
			assertEquals(5, batch.started.size)
			for (id in 2L..310L) {
				if (id > 5) batch.finishDownload(id)
				batch.install(id)
				runCurrent()
				assertTrue(batch.ready.size <= 4)
				assertTrue(batch.files().size <= 4)
				assertTrue(batch.running.size <= 4)
			}
			assertEquals((1L..310L).toList(), batch.started)
			assertEquals(batch.started, batch.installed)
			assertEquals(310, batch.results.values.count { it })
			assertTrue(batch.pending.isEmpty())
			assertTrue(batch.files().isEmpty())
			assertTrue(batch.downloads.canStart)
		} finally {
			batch.close()
		}
	}

	@Test fun cancellingReadyAndActiveDownloadsDoesNotStartOrInstallCancelledRequests() = runTest {
		val batch = Batch(this, 310)
		try {
			batch.pump()
			runCurrent()
			batch.finishDownload(1)
			batch.cancelPending()
			runCurrent()
			assertEquals(listOf(1L, 2L, 3L, 4L), batch.started)
			assertEquals(setOf(1L, 2L, 3L, 4L), batch.cancelled)
			assertTrue(batch.ready.isEmpty())
			assertTrue(batch.installed.isEmpty())
			assertEquals(310, batch.results.values.count { !it })
			assertTrue(batch.running.isEmpty())
			assertTrue(batch.files().isEmpty())
			assertTrue(batch.downloads.canStart)
			assertEquals(setOf(1L, 2L, 3L, 4L), batch.cleaned.toSet())
		} finally {
			batch.close()
		}
	}

	@Test fun failureFreesItsSlotAndDoesNotStopTheRemainingBatch() = runTest {
		val batch = Batch(this, 20)
		try {
			batch.pump()
			runCurrent()
			batch.completions.getValue(1).completeExceptionally(IOException("Network failure"))
			runCurrent()
			assertEquals(listOf(1L, 2L, 3L, 4L, 5L), batch.started)
			assertEquals(false, batch.results[1])
			assertFalse(batch.file(1).exists())
			assertFalse(batch.temp(1).exists())
			for (id in 2L..20L) {
				batch.finishDownload(id)
				batch.install(id)
				runCurrent()
			}
			assertEquals((2L..20L).toList(), batch.installed)
			assertEquals(19, batch.results.values.count { it })
			assertEquals(1, batch.results.values.count { !it })
		} finally {
			batch.close()
		}
	}

	@Test fun cancellationPreservesCompletedSuccessesAndCountsEveryOtherRequestOnce() = runTest {
		val batch = Batch(this, 20)
		try {
			batch.pump()
			runCurrent()
			batch.finishDownload(1)
			batch.install(1)
			runCurrent()
			batch.finishDownload(2)
			batch.cancelPending()
			runCurrent()
			assertEquals((1L..5L).toList(), batch.started)
			assertEquals(listOf(1L), batch.installed)
			assertEquals(20, batch.results.size)
			assertEquals(1, batch.results.values.count { it })
			assertEquals(19, batch.results.values.count { !it })
			assertTrue(batch.files().isEmpty())
		} finally {
			batch.close()
		}
	}

	@Test fun cancellationBeforeTheCoroutineStartsDoesNotRunTheDownload() = runTest {
		var started = 0
		var delivered = 0
		var cleaned = 0
		val downloads = ManualExtensionDownloads(this) {}
		downloads.start(1, {}, { cleaned++ }, { started++ }, { delivered++ }, { throw it })
		downloads.cancel(1)
		runCurrent()
		assertEquals(0, started)
		assertEquals(0, delivered)
		assertEquals(1, cleaned)
		assertTrue(downloads.canStart)
	}

	@Test fun singleRequestStartsWithoutABatchOrTimer() = runTest {
		val batch = Batch(this, 1)
		try {
			batch.pump()
			runCurrent()
			assertEquals(listOf(1L), batch.started)
			assertEquals(0L, testScheduler.currentTime)
			batch.finishDownload(1)
			batch.install(1)
			assertEquals(listOf(1L), batch.installed)
			assertEquals(mapOf(1L to true), batch.results)
			assertTrue(batch.files().isEmpty())
		} finally {
			batch.close()
		}
	}

	@Test fun cancelledBlockingIoKeepsItsSlotUntilCleanupAndCannotDeliverLateSuccess() = runTest {
		val downloads = ManualExtensionDownloads(this) {}
		val allowExit = CompletableDeferred<Unit>()
		val pendingIo = mutableListOf<CompletableDeferred<Unit>>()
		var delivered = 0
		var cleaned = 0
		for (id in 1L..4L) {
			val waiting = CompletableDeferred<Unit>()
			pendingIo.add(waiting)
			downloads.start(id, {}, { cleaned++ }, {
				withContext(NonCancellable) { waiting.await(); allowExit.await() }
			}, { delivered++ }, { fail("Cancelled IO must not report an ordinary failure") })
		}
		runCurrent()
		downloads.cancel(1)
		pendingIo[0].complete(Unit)
		runCurrent()
		assertFalse(downloads.canStart)
		assertEquals(0, cleaned)
		allowExit.complete(Unit)
		runCurrent()
		assertTrue(downloads.canStart)
		assertEquals(1, cleaned)
		assertEquals(0, delivered)
		for (id in 2L..4L) downloads.cancel(id)
		pendingIo.drop(1).forEach { it.complete(Unit) }
		runCurrent()
		assertEquals(4, cleaned)
		assertEquals(0, delivered)
	}

	@Test fun parentCancellationCleansStartedDownloadsWithoutCallingInstaller() = runTest {
		val childScope = CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
		var cleaned = 0
		var delivered = 0
		var advanced = 0
		val downloads = ManualExtensionDownloads(childScope) { advanced++ }
		downloads.start(1, {}, { cleaned++ }, { CompletableDeferred<Unit>().await() }, { delivered++ }, { throw it })
		runCurrent()
		childScope.cancel()
		runCurrent()
		assertEquals(1, cleaned)
		assertEquals(0, delivered)
		assertEquals(1, advanced)
		assertTrue(downloads.canStart)
	}

	/** Existing Activity queues simulated with explicit network and installer completion signals. */
	private class Batch(private val scope: CoroutineScope, total: Int) : AutoCloseable {
		private val dir = Files.createTempDirectory("extension-downloads").toFile()
		val pending = ArrayDeque((1L..total).toList())
		val ready = ArrayDeque<Long>()
		val running = mutableSetOf<Long>()
		val completions = mutableMapOf<Long, CompletableDeferred<Unit>>()
		val started = mutableListOf<Long>()
		val cancelled = mutableSetOf<Long>()
		val installed = mutableListOf<Long>()
		val cleaned = mutableListOf<Long>()
		val results = mutableMapOf<Long, Boolean>()
		val downloads = ManualExtensionDownloads(scope, ::pump)

		fun file(id: Long) = File(dir, "$id.apk")
		fun temp(id: Long) = File(dir, "$id.apk.tmp")
		fun files() = dir.listFiles().orEmpty().toList()

		fun pump() {
			while (pending.isNotEmpty() && downloads.canStart) {
				val id = pending.removeFirst()
				val done = CompletableDeferred<Unit>().also { completions[id] = it }
				downloads.start(id,
					cancelDownload = { cancelled.add(id) },
					cleanup = { file(id).delete(); temp(id).delete(); cleaned.add(id) },
					download = {
						assertTrue(running.add(id))
						started.add(id)
						try {
							temp(id).writeText("partial")
							done.await()
							assertTrue(temp(id).renameTo(file(id)))
						} finally {
							temp(id).delete()
							running.remove(id)
						}
					},
					onReady = { ready.addLast(id) },
					onFailure = { results[id] = false },
				)
			}
		}

		suspend fun finishDownload(id: Long) {
			completions.getValue(id).complete(Unit)
			// Yield to the real coroutine pipeline, never use wall-clock sleeps.
			kotlinx.coroutines.yield()
		}

		fun install(id: Long) {
			assertEquals(id, ready.removeFirst())
			installed.add(id)
			results[id] = true
			downloads.finish(id)
		}

		fun cancelPending() {
			val aborted = pending.toList() + ready + running
			pending.clear()
			val accepted = (ready + running).toSet()
			ready.clear()
			accepted.forEach(downloads::cancel)
			aborted.forEach { results[it] = false }
		}

		override fun close() { dir.deleteRecursively() }
	}
}
