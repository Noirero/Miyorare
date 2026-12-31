package org.koitharu.kotatsu.core.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PortableSettingsTest {
	@Test fun onlyNormalAndLegacyResetStampsAndDetailsOptionsArePortable() {
		val normal = listOf(
			"chapter_page_reset_stamp_-42_1", "chapter_page_reset_stamp_1_-7_0",
			"details_chapter_options_v1_manga_normal", "details_chapter_options_v1_novel_normal_grouping",
		).associateWith { "normal" }
		val blocked = listOf(
			"chapter_page_reset_stamp_-42_1_1", "chapter_page_reset_stamp_1_-7_1",
			"chapter_page_reset_stamp_1_2_3", "chapter_page_reset_stamp_1_2_1_extra",
			"details_chapter_options_v1_manga_private", "details_chapter_options_v1_novel_private_grouping",
		).associateWith { "blocked" }
		assertEquals(normal, (normal + blocked).portableSettings())
	}

	@Test fun discordDisplayCanSyncWithoutSharingConsentOrRecipient() {
		val display = mapOf(AppSettings.KEY_DISCORD_PROFILE to "COMPACT", AppSettings.KEY_DISCORD_SHOW_PAGE to false)
		val oldBackup = display + mapOf(
			AppSettings.KEY_DISCORD_RPC to true,
			AppSettings.KEY_DISCORD_PROVIDER to "org.example.chat",
			AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR to "GENERIC",
		)
		assertEquals(display, oldBackup.portableSettings())
	}

	@Test fun normalCategoryGroupAndVirtualPinsRoundTripWithoutPrivateIds() {
		val prefix = AppSettings.KEY_FAVORITES_PINNED
		val ids = listOf(0L, 42L, -1L, Long.MIN_VALUE, Long.MIN_VALUE + 1, 1L shl 61)
		val normal = ids.associate { "$prefix$it" to "public" }
		val privatePins = (ids + listOf(Long.MIN_VALUE + 2, Long.MIN_VALUE + 3))
			.associate { "$prefix${it xor (1L shl 62)}" to "private" }
		val old = normal + privatePins + ("$prefix?" to "unknown")
		assertEquals(normal, old.portableSettings())
		assertEquals("private", old[privatePins.keys.first()])
	}

	@Test fun remoteOnlyKeysCannotReturnThroughMergeOrReplaceLocalPrivateSettings() {
		val privateSettings = listOf(
			"private_download_root", "private_download_legacy_roots", "private_pages_save_dir",
			"private_download_notification_details", "miyorare_private_favourites_theme",
			"favourites_hidden_virtual_category_ids_private",
			"favourites_hidden_virtual_category_ids_private_manga",
			"favourites_hidden_virtual_category_ids_private_novel",
		).associateWith { "local" }
		val normal = mapOf("favourites_hidden_virtual_category_ids_normal_manga" to "visible",
			"favourites_display_novel_grid_size" to "size")
		val remote = privateSettings.mapValues { "remote" } + AppSettings.SENSITIVE_BACKUP_KEYS.associateWith { "secret" }
		assertTrue(remote.portableSettings().isEmpty())
		val merged = (normal + remote).portableSettings()
		assertEquals(normal, merged)
		assertEquals(privateSettings + normal, privateSettings + merged)
	}
}
