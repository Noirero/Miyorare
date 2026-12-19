package org.koitharu.kotatsu.core.diagnostics

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.util.ArrayDeque
import javax.net.ssl.SSLException

/** Only application-defined labels cross this boundary. Never accept a route, title or view text. */
internal enum class PublicScreen {
	Home, Favourites, Explore, History, Feed, Local, Suggestions, Bookmarks, Updates, ReaderJourney,
	Discovery, Settings, Diagnostics, Extensions, DeveloperTools, Catalogue, Downloads;

	companion object {
		fun destination(name: String, normal: Boolean): PublicScreen? = if (!normal) null else when (name) {
			"MainActivity" -> Home
			"FavouritesContainerFragment" -> Favourites
			"ExploreFragment" -> Explore
			"HistoryListFragment" -> History
			"FeedFragment" -> Feed
			"LocalListFragment" -> Local
			"SuggestionsFragment" -> Suggestions
			"AllBookmarksFragment" -> Bookmarks
			"UpdatesFragment" -> Updates
			"ReaderJourneyFragment" -> ReaderJourney
			"DiscoveryHubFragment" -> Discovery
			"SettingsActivity", "AboutSettingsFragment" -> Settings
			"DiagnosticsFragment" -> Diagnostics
			"DeveloperToolsFragment" -> DeveloperTools
			"SourcesCatalogActivity" -> Extensions
			"MangaListActivity" -> Catalogue
			"DownloadsActivity" -> Downloads
			else -> null
		}
	}
}

internal enum class ActivityKind { opening, scrolling, animation, idle }
internal enum class ExtensionStep { load_failed, list, update, installed, install_failed }
internal enum class NetworkFailure { timeout, dns, tls, http, io }

internal fun networkFailure(error: Throwable?, status: Int?): NetworkFailure? = when {
	error is SocketTimeoutException -> NetworkFailure.timeout
	error is UnknownHostException -> NetworkFailure.dns
	error is SSLException -> NetworkFailure.tls
	status != null && status in 400..599 -> NetworkFailure.http
	error is IOException -> NetworkFailure.io
	else -> null
}

internal object DiagnosticPrivacy {
	private val sensitive = Regex(
		"""(?iu)token|bearer|authorization|cookie|pwd\b|pin\b|otp\b|session[_ -]?id|alamat|address|pass(?:word|wd|phrase)?\b|secret|credential|sandi|kata\s*laluan|kunci\s*api|api[\s_-]*key|auth\b|private|privat|incognito|localhost|[\p{Cf}\p{Cc}@:/\\=%#?&]|[\p{L}\d]\.[\p{L}\d]|\b\d{5,}\b|(?=\w*[a-z])(?=\w*\d)[\w-]{8,}|[a-z0-9_-]{24,}""",
	)
	private val unsafeExport = Regex(
		"""(?iu)(?:\b(?:bearer|basic)\s+\S+|(?:token|authorization|cookie|password|passwd|pwd|secret|api[_-]?key|sandi)\s*[:=]|[a-z]+://|[\w.+-]+@[\w.-]+|\b(?:\d{1,3}\.){3}\d{1,3}\b|(?:^|\s)/(?:data|storage|sdcard|home)/)""",
	)
	private val label = Regex("""[\p{L}\d _()+-]{1,64}""")
	private val version = Regex("""[vV]?\d{1,10}(?:[._+-][a-zA-Z0-9]{1,12}){0,7}""")
	private val language = Regex("""[a-zA-Z]{2,5}(?:[-_][a-zA-Z0-9]{2,8}){0,2}""")
	private val identifier = Regex("""[A-Za-z0-9_$.<>-]{1,180}""")

	fun publicDownload(normal: Boolean, optedIn: Boolean, privateMember: Boolean): Boolean =
		normal && optedIn && !privateMember

	/** A second boundary for stored checkpoints, including those written by an older version. */
	fun export(text: String): String = text.lineSequence().joinToString("\n") { line ->
		if (unsafeExport.containsMatchIn(line)) "[redacted]" else line
	}

	// Reject the whole note on a match, including wrapped or multiline credentials.
	fun note(input: String): String {
		val text = input.trim()
		if (text.isEmpty()) return ""
		return if (text.length > 240 || sensitive.containsMatchIn(text)) "[redacted]" else text
	}

	fun extension(name: String?, release: String?, lang: String?): String {
		val safe = name?.takeIf { label.matches(it) && !sensitive.containsMatchIn(it) } ?: "unknown"
		val ver = release?.takeIf { version.matches(it) } ?: "unknown"
		val code = lang?.takeIf { language.matches(it) } ?: "unknown"
		return "source=[$safe] version=$ver language=$code"
	}

	/** No Throwable.message, toString, filenames, paths, request data or third-party frames. */
	fun stack(error: Throwable): String = buildString {
		var cause: Throwable? = error
		repeat(3) {
			val current = cause ?: return@buildString
			val name = current.javaClass.simpleName.takeIf { identifier.matches(it) && !it.contains("Private", true) }
				?: "Throwable"
			if (!isEmpty()) append(" caused_by=")
			append(name)
			current.stackTrace.asSequence().filter { frame ->
				val cls = frame.className
				(cls.startsWith("org.koitharu.kotatsu.") || cls.startsWith("android.") ||
					cls.startsWith("java.") || cls.startsWith("okhttp3.")) &&
					identifier.matches(cls) && identifier.matches(frame.methodName) &&
					!cls.contains("Private", true) && !frame.methodName.contains("Private", true)
			}.take(10).forEach { append(" at ${it.className}.${it.methodName}:${it.lineNumber}") }
			cause = current.cause
		}
	}
}

/** A bounded timeline for one process. Screen visits aggregate even after navigating away. */
internal class DiagnosticJournal(private val clock: () -> Long) {
	private class Smoothness {
		var frames = 0L
		var janky = 0L
		var worst = 0L
		var slowInputs = 0L
		var longestStall = 0L
		var activity = ActivityKind.opening
	}
	private val screens = linkedMapOf<PublicScreen, Smoothness>()
	private val events = ArrayDeque<String>()
	private val marks = ArrayDeque<String>()
	private var errors = 0L
	private var network = 0L
	private var markers = 0L
	private var omitted = 0L
	private var lastError = java.lang.ref.WeakReference<Throwable>(null)
	@Volatile var latestSample: String = ""
	@Volatile var truncated = false
		private set

	@Synchronized fun visit(screen: PublicScreen) {
		screens.getOrPut(screen) { Smoothness() }
		record("screen=$screen action=open")
	}

	@Synchronized fun frame(screen: PublicScreen, durationNs: Long, budgetNs: Long, kind: ActivityKind) {
		if (durationNs < 0 || budgetNs <= 0) return
		val stats = screens.getOrPut(screen) { Smoothness() }
		stats.frames++
		if (durationNs > budgetNs) stats.janky++
		if (durationNs > stats.worst) {
			stats.worst = durationNs
			stats.activity = kind
		}
	}

	@Synchronized fun input(screen: PublicScreen, delayMs: Long) {
		if (delayMs >= 100) screens.getOrPut(screen) { Smoothness() }.slowInputs++
	}

	@Synchronized fun stall(screen: PublicScreen, durationMs: Long) {
		val stats = screens.getOrPut(screen) { Smoothness() }
		stats.longestStall = maxOf(stats.longestStall, durationMs)
	}

	@Synchronized fun mark() {
		markers++
		if (marks.size >= 128) { marks.removeFirst(); omitted++; truncated = true }
		marks.addLast("${Instant.ofEpochMilli(clock())} MARK #$markers")
	}

	@Synchronized fun sample(snapshot: String) = record("marker_sample $snapshot")

	@Synchronized fun changed(key: String) {
		if (key in trackedPreferences) record("screen=Settings action=change setting=$key")
	}

	@Synchronized fun failure(screen: PublicScreen, error: Throwable, crash: Boolean = false) {
		if (!crash && lastError.get() === error) return
		lastError = java.lang.ref.WeakReference(error)
		errors++
		record("screen=$screen crash=$crash error=${DiagnosticPrivacy.stack(error)}\n$latestSample")
	}

	@Synchronized fun extension(
		screen: PublicScreen,
		step: ExtensionStep,
		description: String,
		error: Throwable? = null,
		httpStatus: Int? = null,
	) {
		val kind = networkFailure(error, httpStatus)
		if (error != null) lastError = java.lang.ref.WeakReference(error)
		if (kind != null) network++
		val failed = error != null || kind != null || step == ExtensionStep.install_failed || step == ExtensionStep.load_failed
		if (failed) errors++
		record(buildString {
			append("screen=$screen extension=$step $description")
			kind?.let { append(" network=$it") }
			if (httpStatus != null && httpStatus in 100..599) append(" http=$httpStatus")
			if (error != null) append(" error=${DiagnosticPrivacy.stack(error)}")
			if (failed) {
				append("\n$latestSample")
			}
		})
	}

	private fun record(detail: String) {
		if (events.size >= 128) { events.removeFirst(); omitted++; truncated = true }
		events.addLast("${Instant.ofEpochMilli(clock())} $detail")
	}

	@Synchronized fun snapshot() = buildString {
		appendLine("segment_errors=$errors network_failures=$network markers=$markers omitted_events=$omitted")
		for ((screen, stats) in screens) {
			appendLine("screen=$screen activity_at_worst=${stats.activity} frames=${stats.frames} " +
				"janky=${stats.janky} worst_frame_ms=${stats.worst / 1_000_000} " +
				"late_touch_dispatch_100ms=${stats.slowInputs} longest_stall_ms=${stats.longestStall}")
		}
		marks.forEach(::appendLine)
		events.forEach(::appendLine)
	}

	companion object {
		val trackedPreferences = setOf(
			"theme", "amoled_theme", "list_mode_2", "quick_filter", "reading_indicator_enabled",
			"hide_status_bar", "app_locale", "suggestions_wifi", "list_mode_history", "list_mode_favorites", "explore_source_mode", "no_nsfw", "reader_animation2",
		)
	}
}
