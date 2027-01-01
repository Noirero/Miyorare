package org.koitharu.kotatsu.settings.work

/** Called on the main thread by Application.onCreate and its preference listener. */
internal class InitialWorkSchedule(private val schedule: () -> Unit) {
	var started = false
		private set

	fun initialize(freshInstall: Boolean, onboardingComplete: () -> Boolean) {
		if (!freshInstall || onboardingComplete()) start()
	}

	fun onboardingChanged(onboardingComplete: Boolean) {
		if (onboardingComplete) start()
	}

	private fun start() {
		if (started) return
		started = true
		schedule()
	}
}
