package org.koitharu.kotatsu.sync.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SyncAuthPolicyTest {
	@Test
	fun foregroundAndBackgroundRequireBothProfileAndLiveGoogleAccount() {
		for (metadata in listOf(true, false)) for (google in listOf(true, false)) {
			assertEquals(metadata && google, SyncAuthPolicy.hasAccountSession(metadata, google))
			assertEquals(metadata && google, SyncAuthPolicy.isAccountReady(metadata, google))
			assertFalse(SyncAuthPolicy.isAccountReady(metadata, google, authorizationRequired = true))
		}
	}

	@Test
	fun settingsOnlyOfferGoogleSignIn() {
		val path = "src/main/kotlin/org/koitharu/kotatsu/sync/ui/SyncSettingsFragment.kt"
		val screen = listOf(File(path), File("app", path)).first { it.isFile }.readText()
		assertTrue(screen.contains("R.string.sync_sign_in)"))
		assertTrue(screen.contains("onSignIn = viewModel::signIn"))
		assertTrue(screen.contains("onClick = onSignIn"))
		assertFalse(screen.contains("browser", ignoreCase = true))
	}

	@Test
	fun interactiveRecoveryIsBoundedToOneLaunch() {
		assertTrue(SyncAuthPolicy.canLaunchInteractiveRecovery(recoveryAlreadyAttempted = false))
		assertFalse(SyncAuthPolicy.canLaunchInteractiveRecovery(recoveryAlreadyAttempted = true))
	}
}
