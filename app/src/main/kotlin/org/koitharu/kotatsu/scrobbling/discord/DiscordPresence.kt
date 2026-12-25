package org.koitharu.kotatsu.scrobbling.discord

import android.content.Context
import org.koitharu.kotatsu.R
import java.net.URI

enum class DiscordContentKind { MANGA, NOVEL, PDF_TEXT, PDF_IMAGE, LOCAL_FILE, DOWNLOAD }

enum class DiscordPresenceProfile { FULL, COMPACT, HIDDEN, CUSTOM }

enum class DiscordPrivateBehaviour { GENERIC, EMPTY }

data class DiscordPresenceOptions(
	val profile: DiscordPresenceProfile = DiscordPresenceProfile.FULL,
	val showTitle: Boolean = true,
	val showChapter: Boolean = true,
	val showPage: Boolean = true,
	val showCover: Boolean = true,
	val showSource: Boolean = true,
	val showButton: Boolean = false,
	val privateBehaviour: DiscordPrivateBehaviour = DiscordPrivateBehaviour.GENERIC,
)

data class DiscordPresenceInput(
	val title: String,
	val kind: DiscordContentKind,
	val chapterNumber: Int? = null,
	val chaptersTotal: Int? = null,
	val pageNumber: Int? = null,
	val pagesTotal: Int? = null,
	val sourceName: String? = null,
	val coverUrl: String? = null,
	val startedAtMillis: Long = 0L,
	val idle: Boolean = false,
)

data class DiscordPresenceLabels(
	val generic: String,
	val kind: (DiscordContentKind) -> String,
	val chapterOnly: (Int) -> String,
	val pageOf: (Int, Int) -> String,
	val pageOnly: (Int) -> String,
	val source: (String) -> String,
	val button: String,
)

fun Context.discordPresenceLabels(): DiscordPresenceLabels = DiscordPresenceLabels(
	generic = getString(R.string.discord_presence_generic),
	kind = { kind ->
		getString(
			when (kind) {
				DiscordContentKind.MANGA -> R.string.discord_kind_manga
				DiscordContentKind.NOVEL -> R.string.discord_kind_novel
				DiscordContentKind.PDF_TEXT -> R.string.discord_kind_pdf_text
				DiscordContentKind.PDF_IMAGE -> R.string.discord_kind_pdf_image
				DiscordContentKind.LOCAL_FILE -> R.string.discord_kind_local_file
				DiscordContentKind.DOWNLOAD -> R.string.discord_kind_download
			},
		)
	},
	chapterOnly = { getString(R.string.discord_chapter_only, it) },
	pageOf = { page, total -> getString(R.string.discord_page_of, page, total) },
	pageOnly = { getString(R.string.discord_page_only, it) },
	source = { getString(R.string.discord_source_label, it) },
	button = getString(R.string.discord_button_view_miyorare),
)

data class DiscordPresence(
	val details: String,
	val state: String? = null,
	val largeImageUrl: String? = null,
	val largeText: String? = null,
	val buttonLabel: String? = null,
	val buttonUrl: String? = null,
	val startedAtMillis: Long = 0L,
)

object DiscordPresenceFormatter {

	private const val MAX_TEXT = 128
	private const val BUTTON_URL = "https://miyorare.my.id"

	fun generic(
		labels: DiscordPresenceLabels,
		options: DiscordPresenceOptions,
		input: DiscordPresenceInput,
	): DiscordPresence = DiscordPresence(
		details = labels.generic,
		buttonLabel = labels.button.takeIf { options.showButton },
		buttonUrl = BUTTON_URL.takeIf { options.showButton },
		startedAtMillis = input.startedAtMillis,
	)

	fun format(
		input: DiscordPresenceInput,
		options: DiscordPresenceOptions,
		labels: DiscordPresenceLabels,
	): DiscordPresence {
		if (options.profile == DiscordPresenceProfile.HIDDEN) {
			return generic(labels, options, input)
		}
		val custom = options.profile == DiscordPresenceProfile.CUSTOM
		val showTitle = !custom || options.showTitle
		val showChapter = options.profile != DiscordPresenceProfile.COMPACT &&
			(!custom || options.showChapter)
		val showPage = options.profile == DiscordPresenceProfile.FULL ||
			(custom && options.showPage)
		val showCover = options.profile != DiscordPresenceProfile.COMPACT &&
			(!custom || options.showCover)
		val showSource = options.profile == DiscordPresenceProfile.FULL ||
			(custom && options.showSource)

		val details = if (showTitle) truncate(input.title) else labels.generic
		val stateParts = buildList {
			add(labels.kind(input.kind))
			if (showChapter) {
				input.chapterNumber?.let { add(labels.chapterOnly(it)) }
			}
			if (showPage) {
				val page = input.pageNumber
				val total = input.pagesTotal
				when {
					page != null && total != null -> add(labels.pageOf(page, total))
					page != null -> add(labels.pageOnly(page))
				}
			}
			if (showSource) {
				input.sourceName?.takeIf { it.isNotBlank() }?.let { add(labels.source(it)) }
			}
		}
		return DiscordPresence(
			details = details,
			state = truncate(stateParts.joinToString(" · ")).takeIf { it.isNotBlank() },
			largeImageUrl = input.coverUrl?.takeIf { showCover && isPublicHttps(it) },
			largeText = labels.kind(input.kind).takeIf { showCover },
			buttonLabel = labels.button.takeIf { options.showButton },
			buttonUrl = BUTTON_URL.takeIf { options.showButton },
			startedAtMillis = input.startedAtMillis,
		)
	}

	fun isPublicHttps(url: String): Boolean = runCatching {
		val uri = URI(url)
		uri.scheme.equals("https", ignoreCase = true) &&
			!uri.host.isNullOrBlank() &&
			uri.userInfo == null
	}.getOrDefault(false)

	private fun truncate(text: String): String {
		val clean = text.trim().replace(Regex("\\s+"), " ")
		return if (clean.length <= MAX_TEXT) clean else clean.take(MAX_TEXT - 1).trimEnd() + "…"
	}
}

enum class DiscordGateDecision { SHOW, SHOW_GENERIC, CLEAR }

data class DiscordGateInput(
	val enabled: Boolean,
	val pausedUntilMillis: Long,
	val nowMillis: Long,
	val scheduleEnabled: Boolean,
	val scheduleStartMinute: Int,
	val scheduleEndMinute: Int,
	val minuteOfDay: Int,
	val isPrivateSpace: Boolean,
	val isPrivateOnly: Boolean,
	val privateBehaviour: DiscordPrivateBehaviour,
	val isIncognito: Boolean,
	val isPeek: Boolean,
	val isNsfw: Boolean,
	val skipNsfw: Boolean,
	val sourceCandidates: List<String>,
	val hiddenSources: Set<String>,
	val categoryNames: List<String>,
	val hiddenCategories: Set<String>,
)

data class DiscordGateResult(val decision: DiscordGateDecision)

object DiscordPresenceGate {

	fun parseHiddenList(raw: String): Set<String> = raw.lines()
		.map { it.trim().lowercase() }
		.filter { it.isNotEmpty() }
		.toSet()

	fun evaluate(input: DiscordGateInput): DiscordGateResult {
		val decision = when {
			!input.enabled -> DiscordGateDecision.CLEAR
			input.pausedUntilMillis > input.nowMillis -> DiscordGateDecision.CLEAR
			input.scheduleEnabled && !inSchedule(input) -> DiscordGateDecision.CLEAR
			input.isIncognito || input.isPeek -> DiscordGateDecision.CLEAR
			input.isPrivateSpace || input.isPrivateOnly -> when (input.privateBehaviour) {
				DiscordPrivateBehaviour.GENERIC -> DiscordGateDecision.SHOW_GENERIC
				DiscordPrivateBehaviour.EMPTY -> DiscordGateDecision.CLEAR
			}
			input.isNsfw && input.skipNsfw -> DiscordGateDecision.CLEAR
			input.sourceCandidates.any { it.trim().lowercase() in input.hiddenSources } ->
				DiscordGateDecision.CLEAR
			input.categoryNames.any { it.trim().lowercase() in input.hiddenCategories } ->
				DiscordGateDecision.CLEAR
			else -> DiscordGateDecision.SHOW
		}
		return DiscordGateResult(decision)
	}

	private fun inSchedule(input: DiscordGateInput): Boolean {
		val start = input.scheduleStartMinute.mod(24 * 60)
		val end = input.scheduleEndMinute.mod(24 * 60)
		val minute = input.minuteOfDay.mod(24 * 60)
		return if (start <= end) minute in start..end else minute >= start || minute <= end
	}
}

enum class DiscordFailureCode {
	NOT_INSTALLED,
	UNAVAILABLE_IN_BUILD,
	NOT_LOGGED_IN,
	REJECTED,
	DISCONNECTED,
	UPDATE_FAILED,
	CLEAR_FAILED,
}

data class DiscordFailureEntry(val timeMillis: Long, val code: DiscordFailureCode)

object DiscordFailureLog {

	private const val MAX_ENTRIES = 20

	fun append(
		entries: List<DiscordFailureEntry>,
		entry: DiscordFailureEntry,
	): List<DiscordFailureEntry> = (entries + entry).takeLast(MAX_ENTRIES)

	fun encode(entries: List<DiscordFailureEntry>): String =
		entries.joinToString("\n") { "${it.timeMillis}:${it.code.name}" }

	fun decode(raw: String?): List<DiscordFailureEntry> = raw.orEmpty().lines()
		.mapNotNull { line ->
			val parts = line.split(':', limit = 2)
			val time = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
			val code = DiscordFailureCode.entries.firstOrNull { it.name == parts.getOrNull(1) }
				?: return@mapNotNull null
			DiscordFailureEntry(time, code)
		}
		.takeLast(MAX_ENTRIES)
}

/** Bounded reconnect delays; presence never retries in a tight loop. */
object DiscordReconnectBackoff {
	fun delayMillis(attempt: Int): Long = when (attempt.coerceAtLeast(0)) {
		0 -> 0L
		1 -> 2_000L
		2 -> 5_000L
		else -> 15_000L
	}
}
