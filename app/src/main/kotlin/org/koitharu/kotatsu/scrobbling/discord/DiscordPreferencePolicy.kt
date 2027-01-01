package org.koitharu.kotatsu.scrobbling.discord

import org.koitharu.kotatsu.core.prefs.AppSettings

internal object DiscordPreferencePolicy {
	// Missing keys are normal on older installations. Only replace malformed values.
	private fun replacement(key: String, value: Any?): Any? = when (key) {
		AppSettings.KEY_DISCORD_RPC, AppSettings.KEY_DISCORD_SHOW_TITLE,
		AppSettings.KEY_DISCORD_SHOW_CHAPTER, AppSettings.KEY_DISCORD_SHOW_PAGE,
		AppSettings.KEY_DISCORD_SHOW_COVER, AppSettings.KEY_DISCORD_SHOW_SOURCE,
		AppSettings.KEY_DISCORD_SHOW_BUTTON, AppSettings.KEY_DISCORD_SCHEDULE_ENABLED ->
			false.takeUnless { value is Boolean }
		AppSettings.KEY_DISCORD_RPC_SKIP_NSFW -> true.takeUnless { value is Boolean }
		AppSettings.KEY_DISCORD_PROFILE -> DiscordPresenceProfile.HIDDEN.name.takeUnless {
			DiscordPresenceProfile.entries.any { it.name == value }
		}
		AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR -> DiscordPrivateBehaviour.EMPTY.name.takeUnless {
			DiscordPrivateBehaviour.entries.any { it.name == value }
		}
		AppSettings.KEY_DISCORD_ACTIVITY -> DiscordActivity.WATCHING.name.takeUnless {
			DiscordActivity.entries.any { it.name == value }
		}
		AppSettings.KEY_DISCORD_MEMBER_DISPLAY -> DiscordMemberDisplay.NAME.name.takeUnless {
			DiscordMemberDisplay.entries.any { it.name == value }
		}
		AppSettings.KEY_DISCORD_SCHEDULE_START, AppSettings.KEY_DISCORD_SCHEDULE_END ->
			0.takeUnless { value is Int && value in 0..1439 }
		AppSettings.KEY_DISCORD_HIDDEN_CATEGORIES, AppSettings.KEY_DISCORD_HIDDEN_SOURCES,
		AppSettings.KEY_DISCORD_PROVIDER, AppSettings.KEY_DISCORD_FAILURE_HISTORY ->
			"".takeUnless { value is String }
		AppSettings.KEY_DISCORD_PAUSED_UNTIL -> 0L.takeUnless { value is Long && value >= 0L }
		else -> null
	}

	fun repairs(values: Map<String, *>, disable: Boolean = false): Map<String, Any> = buildMap {
		for ((key, value) in values) {
			replacement(key, value)?.let { put(key, it) }
		}
		if (disable || keys.any { it != AppSettings.KEY_DISCORD_FAILURE_HISTORY }) {
			put(AppSettings.KEY_DISCORD_RPC, false)
			if (AppSettings.KEY_DISCORD_PROFILE !in values) {
				put(AppSettings.KEY_DISCORD_PROFILE, DiscordPresenceProfile.HIDDEN.name)
			}
			if (AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR !in values) {
				put(AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR, DiscordPrivateBehaviour.EMPTY.name)
			}
		}
	}

	// A partial import could combine an enabled switch with a different device's filters.
	// Reject the entire malformed group, keep local choices and require explicit re-enabling.
	fun forRestore(values: Map<String, *>, local: () -> Map<String, *>): Map<String, *> {
		val restored = if (values.none { (key, value) -> replacement(key, value) != null }) {
			// A valid import may change presentation, never the local switch or recipient.
			values - AppSettings.KEY_DISCORD_RPC - AppSettings.KEY_DISCORD_PROVIDER
		} else {
			values.filterKeys { !it.startsWith("discord_") } + repairs(local(), disable = true)
		}
		// Even a repair must leave the local Private choice (including an absent key) alone.
		return restored - AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR
	}
}
