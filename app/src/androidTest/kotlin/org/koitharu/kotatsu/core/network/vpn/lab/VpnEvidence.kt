package org.koitharu.kotatsu.core.network.vpn.lab

import android.os.SystemClock
import android.util.Log

internal fun evidence(text: String) {
	Log.i("MiyoVpnProbe", text)
}

internal fun awaitEvidence(label: String, timeout: Long, predicate: () -> Boolean) {
	val deadline = SystemClock.elapsedRealtime() + timeout
	while (!predicate()) {
		check(SystemClock.elapsedRealtime() < deadline) { "Missing Android VPN evidence: $label" }
		SystemClock.sleep(50)
	}
}
