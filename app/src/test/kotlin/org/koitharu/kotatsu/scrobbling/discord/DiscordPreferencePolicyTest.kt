package org.koitharu.kotatsu.scrobbling.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.AppSettings

class DiscordPreferencePolicyTest {
	private val empty = emptyMap<String, Any>()
	private val local = mapOf(
		AppSettings.KEY_DISCORD_RPC to true,
		AppSettings.KEY_DISCORD_PROFILE to "CUSTOM",
		AppSettings.KEY_DISCORD_SHOW_TITLE to false,
		AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR to "EMPTY",
		AppSettings.KEY_DISCORD_HIDDEN_SOURCES to "blocked",
	)

	@Test
	fun malformedRestoreDisablesSharingAndCannotPartiallyReplaceLocalChoices() {
		for ((key, value) in listOf(
			AppSettings.KEY_DISCORD_RPC to "true",
			AppSettings.KEY_DISCORD_RPC_SKIP_NSFW to 0,
			AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR to "unknown",
			AppSettings.KEY_DISCORD_PROFILE to "future",
			AppSettings.KEY_DISCORD_PROFILE to 2,
			AppSettings.KEY_DISCORD_ACTIVITY to "bad",
			AppSettings.KEY_DISCORD_MEMBER_DISPLAY to null,
			AppSettings.KEY_DISCORD_PROVIDER to false,
			AppSettings.KEY_DISCORD_SHOW_TITLE to "yes",
			AppSettings.KEY_DISCORD_SHOW_BUTTON to 1,
			AppSettings.KEY_DISCORD_HIDDEN_SOURCES to listOf("name"),
			AppSettings.KEY_DISCORD_HIDDEN_CATEGORIES to false,
			AppSettings.KEY_DISCORD_SCHEDULE_ENABLED to 1,
			AppSettings.KEY_DISCORD_SCHEDULE_START to -1,
			AppSettings.KEY_DISCORD_SCHEDULE_END to 1440,
			AppSettings.KEY_DISCORD_SCHEDULE_START to 10L,
			AppSettings.KEY_DISCORD_PAUSED_UNTIL to -1L,
		)) {
			val incoming = mapOf("other" to 7, AppSettings.KEY_DISCORD_RPC to true,
				AppSettings.KEY_DISCORD_PROFILE to "FULL", AppSettings.KEY_DISCORD_SHOW_TITLE to true,
				AppSettings.KEY_DISCORD_HIDDEN_SOURCES to "", key to value)
			val restored = DiscordPreferencePolicy.forRestore(incoming) { local }
			assertEquals(key, mapOf("other" to 7, AppSettings.KEY_DISCORD_RPC to false), restored)
			val fresh = DiscordPreferencePolicy.forRestore(incoming) { empty }
			assertEquals(false, fresh[AppSettings.KEY_DISCORD_RPC])
			assertEquals("HIDDEN", fresh[AppSettings.KEY_DISCORD_PROFILE])
			assertEquals("EMPTY", fresh[AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR])
		}
	}

	@Test
	fun damagedLocalValuesAreRepairedOnceWithoutResettingOtherKeys() {
		val broken = local + mapOf(AppSettings.KEY_DISCORD_PROFILE to "future",
			AppSettings.KEY_DISCORD_RPC to "true", AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR to 1,
			AppSettings.KEY_DISCORD_RPC_SKIP_NSFW to "false", AppSettings.KEY_DISCORD_SCHEDULE_START to "9",
			AppSettings.KEY_DISCORD_FAILURE_HISTORY to false)
		val fixed = broken + DiscordPreferencePolicy.repairs(broken)
		assertEquals(false, fixed[AppSettings.KEY_DISCORD_RPC])
		assertEquals("HIDDEN", fixed[AppSettings.KEY_DISCORD_PROFILE])
		assertEquals("EMPTY", fixed[AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR])
		assertEquals(true, fixed[AppSettings.KEY_DISCORD_RPC_SKIP_NSFW])
		assertEquals(0, fixed[AppSettings.KEY_DISCORD_SCHEDULE_START])
		assertEquals("", fixed[AppSettings.KEY_DISCORD_FAILURE_HISTORY])
		assertEquals("blocked", fixed[AppSettings.KEY_DISCORD_HIDDEN_SOURCES])
		assertTrue(DiscordPreferencePolicy.repairs(fixed).isEmpty())
	}

	@Test
	fun missingLegacyAndValidSettingsKeepTheirOriginalValues() {
		val valid = local + mapOf(AppSettings.KEY_DISCORD_SCHEDULE_START to 0,
			AppSettings.KEY_DISCORD_SCHEDULE_END to 1439, AppSettings.KEY_DISCORD_ACTIVITY to "LISTENING",
			AppSettings.KEY_DISCORD_MEMBER_DISPLAY to "CHAPTER", AppSettings.KEY_DISCORD_PAUSED_UNTIL to 0L)
		for (values in listOf(empty, mapOf(AppSettings.KEY_DISCORD_RPC to true), valid)) {
			assertTrue(DiscordPreferencePolicy.repairs(values).isEmpty())
			assertEquals(values, DiscordPreferencePolicy.forRestore(values) { error("unexpected repair") })
		}
	}
}
