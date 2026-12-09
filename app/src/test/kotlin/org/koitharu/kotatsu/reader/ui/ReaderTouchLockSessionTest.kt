package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTouchLockSessionTest {
    @Test
    fun `lock is opt-in and does not leak between reader sessions`() {
        val session = ReaderTouchLockSession()
        assertFalse(session.isLocked.value)
        session.setLocked(locked = true, supported = true)
        assertTrue(session.isLocked.value)
        assertFalse(ReaderTouchLockSession().isLocked.value)
        session.setLocked(locked = false, supported = true)
        assertFalse(session.isLocked.value)
    }

    @Test
    fun `unsupported content never retains touch lock`() {
        val session = ReaderTouchLockSession()
        session.setLocked(locked = true, supported = false)
        assertFalse(session.isLocked.value)
        session.setLocked(locked = true, supported = true)
        assertTrue(session.isLocked.value)
        session.setLocked(locked = true, supported = false)
        assertFalse(session.isLocked.value)
    }
}
