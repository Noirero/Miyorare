package org.koitharu.kotatsu

import android.content.Context
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.platform.app.InstrumentationRegistry

internal object NightModeTrace {
	private val samples = linkedSetOf<String>()

	@Synchronized
	fun sample(step: String, host: Context? = null) {
		val target = InstrumentationRegistry.getInstrumentation().targetContext
		val mode = AppCompatDelegate.getDefaultNightMode()
		val targetUi = target.resources.configuration.uiMode
		val hostUi = host?.resources?.configuration?.uiMode
		samples += "$step default=$mode target=$targetUi host=$hostUi"
	}

	@Synchronized
	fun report() {
		samples.forEach { Log.i("NightModeTrace", it) }
	}
}
