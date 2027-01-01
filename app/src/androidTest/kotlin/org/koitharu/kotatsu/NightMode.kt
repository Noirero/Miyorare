package org.koitharu.kotatsu

import android.app.Instrumentation
import androidx.appcompat.app.AppCompatDelegate
import org.junit.Assert.assertEquals

internal fun Instrumentation.restoreDefaultNightMode(previous: Int) {
	// AppCompat 1.7.1 starts at UNSPECIFIED but its public setter rejects that value.
	// Notify live delegates with the equivalent FOLLOW_SYSTEM, then restore the exact sentinel.
	val unspecified = previous == AppCompatDelegate.MODE_NIGHT_UNSPECIFIED
	val field = if (unspecified) {
		AppCompatDelegate::class.java.getDeclaredField("sDefaultNightMode").apply { isAccessible = true }
	} else null
	runOnMainSync {
		AppCompatDelegate.setDefaultNightMode(if (unspecified) AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM else previous)
		field?.setInt(null, previous)
	}
	assertEquals("AppCompat default after test", previous, AppCompatDelegate.getDefaultNightMode())
}
