package org.koitharu.kotatsu.scrobbling.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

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
			assertTrue(AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR !in fresh)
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
	fun updatesKeepValidSettingsButImportsCannotChangeLocalConsent() {
		val valid = local + mapOf(AppSettings.KEY_DISCORD_SCHEDULE_START to 0,
			AppSettings.KEY_DISCORD_SCHEDULE_END to 1439, AppSettings.KEY_DISCORD_ACTIVITY to "LISTENING",
			AppSettings.KEY_DISCORD_MEMBER_DISPLAY to "CHAPTER", AppSettings.KEY_DISCORD_PAUSED_UNTIL to 0L,
			AppSettings.KEY_DISCORD_PROVIDER to "com.discord")
		for (values in listOf(empty, mapOf(AppSettings.KEY_DISCORD_RPC to true), valid)) {
			assertTrue(DiscordPreferencePolicy.repairs(values).isEmpty())
			val restored = DiscordPreferencePolicy.forRestore(values) { error("unexpected repair") }
			assertEquals(values - AppSettings.KEY_DISCORD_RPC - AppSettings.KEY_DISCORD_PROVIDER -
				AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR, restored)
		}
	}

	@Test
	fun restoreAttemptsBothStoresWhenEitherCommitFailsOrThrows() {
		val dir = java.nio.file.Files.createTempDirectory("discord-restore").toFile()
		try {
			val marker = File(dir, "pending")
			for (failed in listOf("settings", "recipient", "both")) {
				for (throws in listOf(false, true)) {
					val calls = mutableListOf<String>()
					val restored = mutableSetOf("settings", "recipient")
					fun clear(store: String): Boolean {
						calls += store
						if (store == failed || failed == "both") {
							if (throws) throw java.io.IOException("Unavailable preferences")
							return false
						}
						return restored.remove(store)
					}
					val result = runCatching {
						DiscordRestore.sanitize(marker, { clear("settings") }, { clear("recipient") })
					}
					assertTrue(result.isFailure)
					assertEquals(listOf("settings", "recipient"), calls)
					assertEquals(if (failed == "both") setOf("settings", "recipient") else setOf(failed), restored)
					assertTrue(marker.isFile)
					DiscordRestore.sanitize(marker, {
						restored.remove("settings")
						true
					}, {
						restored.remove("recipient")
						true
					})
					assertTrue(restored.isEmpty())
					assertTrue(!marker.exists())
				}
			}
		} finally {
			check(dir.deleteRecursively())
		}
	}

	@Test
	fun androidBackupAndTransferExcludeBothRecipientFiles() {
		val xml = listOf(File("src/main/res/xml"), File("app/src/main/res/xml")).first { it.isDirectory }
		val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
		val modern = parser.parse(File(xml, "diagnostic_backup_rules.xml"))
		val legacy = parser.parse(File(xml, "diagnostic_legacy_backup_rules.xml"))
		for (policy in listOf(legacy.documentElement, modern.getElementsByTagName("cloud-backup").item(0),
			modern.getElementsByTagName("device-transfer").item(0))) {
			val rules = (policy as Element).getElementsByTagName("exclude")
			val paths = (0 until rules.length).map { rules.item(it) as Element }
				.filter { it.getAttribute("domain") == "sharedpref" }.map { it.getAttribute("path") }
			assertTrue(policy.nodeName, "discord_provider.xml" in paths && "discord_provider.xml.bak" in paths)
		}
	}
}
