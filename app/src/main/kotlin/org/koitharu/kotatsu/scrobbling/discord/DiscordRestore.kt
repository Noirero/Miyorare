package org.koitharu.kotatsu.scrobbling.discord

import android.content.Context
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.core.prefs.AppSettings
import java.io.File

/** A temporary cleanup marker, never a grant of consent. Ordinary upgrades have no marker. */
internal object DiscordRestore {
	fun pending(context: Context) = File(context.noBackupFilesDir, "discord_restore_pending")

	fun begin(marker: File) {
		check(marker.createNewFile() || marker.isFile) { "Could not mark Discord cleanup pending" }
	}

	fun sanitize(context: Context) = sanitize(
		pending(context),
		clearSettings = {
			PreferenceManager.getDefaultSharedPreferences(context).edit()
				.remove(AppSettings.KEY_DISCORD_TOKEN)
				.remove(AppSettings.KEY_DISCORD_ACTIVITY_NAME)
				.remove(AppSettings.KEY_DISCORD_RPC)
				.remove(AppSettings.KEY_DISCORD_PROVIDER)
				.commit()
		},
		clearRecipient = {
			// Clear cached readers and remove both the dedicated file and Android's .bak.
			val committed = context.getSharedPreferences("discord_provider", Context.MODE_PRIVATE).edit().clear().commit()
			context.deleteSharedPreferences("discord_provider") && committed
		},
	)

	internal fun sanitize(marker: File, clearSettings: () -> Boolean, clearRecipient: () -> Boolean) {
		// A failed commit may still change the in-memory map. Retry on the next
		// startup before AppSettings can migrate any restored recipient.
		val marked = runCatching { begin(marker) }
		val settings = runCatching(clearSettings)
		val recipient = runCatching(clearRecipient)
		check(settings.getOrThrow()) { "Could not sanitize restored Discord settings" }
		check(recipient.getOrThrow()) { "Could not reset Discord recipient confirmation" }
		marked.getOrThrow()
		check(marker.delete()) { "Could not finish Discord cleanup" }
	}
}
