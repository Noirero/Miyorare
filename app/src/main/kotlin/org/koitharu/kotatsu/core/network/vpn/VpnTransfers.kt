package org.koitharu.kotatsu.core.network.vpn

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** Retry the interrupted read only. Never replay archive commits, DB writes or the whole worker. */
internal suspend fun <T> VpnDispatch.transfer(
	checkUserPause: suspend () -> Unit,
	read: suspend () -> T,
): T {
	while (true) {
		currentCoroutineContext().ensureActive()
		awaitAccess()
		checkUserPause()
		val started = generation
		try {
			requireAccess()
			return read()
		} catch (error: IOException) {
			currentCoroutineContext().ensureActive()
			if (generation == started && allowed) throw error
			// A held transfer does not consume the source retry budget or the user's skip choice.
		}
	}
}
