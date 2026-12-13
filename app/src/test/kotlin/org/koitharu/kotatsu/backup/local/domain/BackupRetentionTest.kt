package org.koitharu.kotatsu.backup.local.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class BackupRetentionTest {
	@Test fun disabledWithinLimitAndUnreadableAreDistinct() = runBlocking {
		suspend fun check(files: List<Int>?) = trimBackups(2, 2, { files }) { error("unexpected delete") }
		assertEquals(BackupRetention.COMPLETE, trimBackups(Int.MAX_VALUE, 2, { error("unexpected query") }) { false })
		assertEquals(BackupRetention.COMPLETE, check(listOf(2, 1)))
		assertEquals(BackupRetention.UNVERIFIED, check(null))
		assertEquals(BackupRetention.UNVERIFIED, check(emptyList()))
		assertEquals(BackupRetention.UNVERIFIED, check(listOf(5, 4, 3)))
	}

	@Test fun oneSuccessCannotHideAnotherFailure() = runBlocking {
		val files = listOf(4, 3, 2, 1)
		val attempted = mutableListOf<Int>()
		val result = trimBackups(1, 4, { files }) {
			attempted.add(it)
			if (it == 2) throw IOException()
			it == 1
		}
		assertEquals(listOf(3, 2, 1), attempted)
		assertEquals(BackupRetention.INCOMPLETE, result)
		assertEquals(BackupRetention.COMPLETE, trimBackups(3, 4, { files }) { it == 1 })
		assertEquals(BackupRetention.INCOMPLETE, trimBackups(3, 4, { files }) { false })
	}

	@Test fun neverDeletesJustSavedCopyAndPropagatesCancellation() = runBlocking {
		val files = listOf(2, 1)
		val removed = mutableListOf<Int>()
		assertEquals(BackupRetention.INCOMPLETE, trimBackups(1, 1, { files }) { removed.add(it) })
		assertTrue(removed.isEmpty())
		val cancelled = CancellationException()
		assertSame(cancelled, runCatching { trimBackups(1, 2, { files }) { throw cancelled } }.exceptionOrNull())
	}
}
