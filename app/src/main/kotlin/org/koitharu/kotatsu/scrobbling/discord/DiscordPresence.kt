package org.koitharu.kotatsu.scrobbling.discord

import android.content.Context
import org.koitharu.kotatsu.R
import java.net.URI

enum class DiscordContentKind { MANGA, NOVEL, PDF_TEXT, PDF_IMAGE, LOCAL_FILE, DOWNLOAD }

enum class DiscordPresenceProfile { FULL, COMPACT, HIDDEN, CUSTOM }

enum class DiscordPrivateBehaviour { GENERIC, EMPTY }

enum class DiscordActivity(val type: Int) { PLAYING(0), WATCHING(3), LISTENING(2), COMPETING(5) }

enum class DiscordMemberDisplay(val field: Int) { NAME(0), TITLE(2), CHAPTER(1) }

const val DEFAULT_DISCORD_NAME = "🌸 Miyorare 🌸"
const val DISCORD_NAME_LIMIT = 128
internal const val DISCORD_LOGO = "https://raw.githubusercontent.com/Noirero/Miyorare/" +
	"60380149b7ef36f9b3c0d861dee4729813b53b76/app/src/main/res/drawable-nodpi/ic_launcher_main_art.webp"

data class DiscordPresenceOptions(
	val profile: DiscordPresenceProfile = DiscordPresenceProfile.FULL,
	val showTitle: Boolean = true,
	val showChapter: Boolean = true,
	val showPage: Boolean = true,
	val showCover: Boolean = true,
	val showSource: Boolean = true,
	val showButton: Boolean = false,
	val privateBehaviour: DiscordPrivateBehaviour = DiscordPrivateBehaviour.GENERIC,
	val activity: DiscordActivity = DiscordActivity.WATCHING,
	val activityName: String = DEFAULT_DISCORD_NAME,
	val memberDisplay: DiscordMemberDisplay = DiscordMemberDisplay.TITLE,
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
	val sourceUrl: String? = null,
)

data class DiscordPresenceLabels(
	val generic: String,
	val kind: (DiscordContentKind) -> String,
	val chapterOnly: (Int) -> String,
	val pageOf: (Int, Int) -> String,
	val pageOnly: (Int) -> String,
	val button: String,
)

fun Context.discordPresenceLabels(): DiscordPresenceLabels = DiscordPresenceLabels(
	generic = getString(R.string.discord_presence_generic),
	kind = { kind ->
		getString(
			when (kind) {
				DiscordContentKind.MANGA, DiscordContentKind.LOCAL_FILE, DiscordContentKind.DOWNLOAD ->
					R.string.discord_kind_manga
				DiscordContentKind.NOVEL -> R.string.discord_kind_novel
				DiscordContentKind.PDF_TEXT, DiscordContentKind.PDF_IMAGE -> R.string.discord_kind_pdf
			},
		)
	},
	chapterOnly = { getString(R.string.discord_chapter_only, it) },
	pageOf = { page, total -> getString(R.string.discord_page_of, page, total) },
	pageOnly = { getString(R.string.discord_page_only, it) },
	button = getString(R.string.discord_button_view_miyorare),
)

data class DiscordButton(val label: String, val url: String)

data class DiscordPresence(
	val details: String,
	val state: String? = null,
	val largeImageUrl: String? = null,
	val largeText: String? = null,
	val buttons: List<DiscordButton> = emptyList(),
	val startedAtMillis: Long = 0L,
	val activity: DiscordActivity = DiscordActivity.WATCHING,
	val activityName: String = DEFAULT_DISCORD_NAME,
	val memberDisplay: DiscordMemberDisplay = DiscordMemberDisplay.NAME,
) {
	val memberText: String get() = when (memberDisplay) {
		DiscordMemberDisplay.NAME -> activityName
		DiscordMemberDisplay.TITLE -> details
		DiscordMemberDisplay.CHAPTER -> state ?: activityName
	}
}

object DiscordPresenceFormatter {

	private const val BUTTON_URL = "https://miyorare.my.id"
	private val marker = Regex("""\{(title|source)\}""")
	private val whitespace = Regex("""\s+""")
	private val publicSuffix = Regex("""[a-z]{2,63}|xn--[a-z0-9-]+""")
	private val localSuffixes = setOf("local", "localhost", "internal", "lan", "home", "arpa", "onion")

	fun generic(
		labels: DiscordPresenceLabels,
		options: DiscordPresenceOptions,
		input: DiscordPresenceInput,
	): DiscordPresence = DiscordPresence(
		details = labels.generic,
		buttons = if (options.showButton) listOf(DiscordButton(labels.button, BUTTON_URL)) else emptyList(),
		startedAtMillis = input.startedAtMillis,
		activity = options.activity,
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

		val title = input.title.takeIf { showTitle && it.isNotBlank() }
		val source = input.sourceName?.takeIf { showSource && it.isNotBlank() }
		val chapter = input.chapterNumber?.takeIf { showChapter }
		// Expand once, using only fields allowed by this profile. Unknown markers stay literal.
		val name = marker.replace(truncate(options.activityName)) {
			if (it.groupValues[1] == "title") title.orEmpty() else source.orEmpty()
		}
		val stateParts = buildList {
			add("📖 ${labels.kind(input.kind)}")
			chapter?.let { add(labels.chapterOnly(it)) }
			if (showPage) {
				val page = input.pageNumber
				val total = input.pagesTotal
				when {
					page != null && total != null -> add(labels.pageOf(page, total))
					page != null -> add(labels.pageOnly(page))
				}
			}
		}
		val cover = input.coverUrl?.takeIf { showCover && isPublicHttps(it) }
		return DiscordPresence(
			details = title?.let { truncate(it) } ?: labels.generic,
			state = truncate(stateParts.joinToString(" · ")),
			largeImageUrl = cover,
			largeText = cover?.let { labels.kind(input.kind) },
			buttons = buildList {
				val url = input.sourceUrl
				if (title != null && source != null && url != null && isSourcePage(url)) {
					add(DiscordButton(truncate(source, 32), url))
				}
				if (options.showButton) add(DiscordButton(labels.button, BUTTON_URL))
			},
			startedAtMillis = input.startedAtMillis,
			activity = options.activity,
			activityName = truncate(name).ifBlank { DEFAULT_DISCORD_NAME },
			memberDisplay = when (options.memberDisplay) {
				DiscordMemberDisplay.TITLE if title == null -> DiscordMemberDisplay.NAME
				DiscordMemberDisplay.CHAPTER if chapter == null -> DiscordMemberDisplay.NAME
				else -> options.memberDisplay
			},
		)
	}

	fun isPublicHttps(url: String): Boolean = publicUri(url) != null

	private fun publicUri(url: String): URI? = runCatching {
		val uri = URI(url)
		val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
		val suffix = host.substringAfterLast('.')
		uri.takeIf {
			uri.scheme.equals("https", ignoreCase = true) && uri.userInfo == null &&
				'.' in host && publicSuffix.matches(suffix) && suffix !in localSuffixes
		}
	}.getOrNull()

	// Only share canonical title pages. Query strings and fragments can contain credentials.
	private fun isSourcePage(url: String): Boolean {
		if (url.length > 512) return false
		val uri = publicUri(url) ?: return false
		return (uri.port == -1 || uri.port == 443) && uri.query == null && uri.fragment == null &&
			uri.path.trim('/').isNotBlank() && !uri.path.startsWith("//") &&
			uri.path.none { it.isISOControl() || it == '\\' }
	}

	private fun truncate(text: String, limit: Int = DISCORD_NAME_LIMIT): String {
		val clean = text.trim().replace(whitespace, " ")
		if (clean.length <= limit) return clean
		return clean.take(limit - 1).dropLastWhile { it.isHighSurrogate() }.trimEnd() + "…"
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

	internal fun card(
		gate: DiscordGateInput,
		input: DiscordPresenceInput,
		options: DiscordPresenceOptions,
		labels: DiscordPresenceLabels,
	): DiscordPresence? = when (evaluate(gate).decision) {
		DiscordGateDecision.CLEAR -> null
		DiscordGateDecision.SHOW_GENERIC -> DiscordPresenceFormatter.generic(labels, options, input)
		DiscordGateDecision.SHOW -> DiscordPresenceFormatter.format(input, options, labels)
	}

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
