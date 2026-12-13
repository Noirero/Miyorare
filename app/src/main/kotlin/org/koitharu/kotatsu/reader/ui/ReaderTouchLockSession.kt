package org.koitharu.kotatsu.reader.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Owned by one ReaderViewModel; deliberately not persisted across process recreation. */
internal class ReaderTouchLockSession {
    private val mutableLocked = MutableStateFlow(false)
    val isLocked = mutableLocked.asStateFlow()

    fun setLocked(locked: Boolean, supported: Boolean) {
        mutableLocked.value = locked && supported
    }
}
