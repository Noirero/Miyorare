package org.koitharu.kotatsu.backup.local.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.backup.local.ui.periodical.persistBackupDirectory
import java.io.IOException

class BackupRetentionTest {
	@Test fun folderRequiresDurableAccessBeforeChangingSettings() {
		assertFalse(persistBackupDirectory({ throw SecurityException() }, { true }))
		assertFalse(persistBackupDirectory({}, { throw IllegalArgumentException() }))
		assertFalse(persistBackupDirectory({}, { false }))
		assertTrue(persistBackupDirectory({}, { true }))
		assertThrows(CancellationException::class.java) {
			persistBackupDirectory({}, { throw CancellationException() })
		}
	}

	@Test fun successfulDatesComeFromWriterReceipts() {
		val digest = "ab".repeat(32)
		assertNull(backupReceiptTime(null))
		assertNull(backupReceiptTime("2099-01-01.zip"))
		assertNull(backupReceiptTime("123:incomplete"))
		assertNull(backupReceiptTime("-1:$digest"))
		assertEquals(123L, backupReceiptTime("123:$digest"))
	}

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

	@Test fun ownershipRequiresTheSameTreeDocumentAndName() {
		val name = "miyorare_20250101-1200.bk.zip"
		val key = backupReceiptKey("tree/A/document/1", name)
		assertNotEquals(key, backupReceiptKey("tree/B/document/1", name))
		assertNotEquals(key, backupReceiptKey("tree/A/document/2", name))
		assertNotEquals(key, backupReceiptKey("tree/A/document/1", "notes_20250101-1200.txt"))
		assertNull(BackupUtils.parseBackupDateTime("notes_20250101-1200.txt"))
		assertNull(BackupUtils.parseBackupDateTime("miyorare_20250231-1200.bk.zip"))
		assertNotNull(BackupUtils.parseBackupDateTime(name))
	}

	@Test fun replacedDocumentDoesNotMatchOriginalReceipt() {
		val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
		assertTrue(matchesBackupReceipt("abc".byteInputStream(), sha))
		assertFalse(matchesBackupReceipt("xyz".byteInputStream(), sha))
	}
}
