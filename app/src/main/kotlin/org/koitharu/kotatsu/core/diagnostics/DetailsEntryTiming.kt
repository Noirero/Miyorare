package org.koitharu.kotatsu.core.diagnostics

/**
 * A bounded, in-memory, opt-in debug measurement of one Details entry.
 * Pre-draw is a proxy, not compositor completion. No content identifiers or
 * metadata are accepted by the exported sample. Unresolved/protected entries
 * must not publish; the Activity owns the admission and lifecycle checks.
 */
internal class DetailsEntryTiming(
	val recording: String,
	private val startedNanos: Long,
	private val clock: () -> Long,
) {
	private enum class Phase { DATA, MATERIAL, CONTENT }

	private val activity = elapsed()
	private var ready = -1L
	private var compose = -1L
	private var details = -1L
	private var loaded = -1L
	private var style = -1L
	private var membership = -1L
	private var gate = -1L
	private var content = -1L
	private var draw = -1L
	private var contentDraw = -1L
	private var dataWaitDraw = -1L
	private var gateWaitDraw = -1L
	private var styleWaitDraw = -1L
	private var membershipWaitDraw = -1L
	private var readyWaitDraw = -1L
	private var phase: Phase? = null
	private var composedStyleReady = false
	private var composedMembershipReady = false
	private var published = false
	private var closed = false

	// Only these lookup observations cross threads. Keep a single latest token; never export its ID.
	internal class Lookup internal constructor(val subject: Long, val startedMs: Long) {
		internal var completedMs = -1L
	}
	private var latestLookup: Lookup? = null
	private var lookupCount = 0

	@Synchronized fun beginMembershipLookup(subject: Long): Lookup? {
		val now = elapsed()
		if (closed || published || now > LIMIT_MS) return null
		if (latestLookup?.subject != subject) lookupCount = 0
		lookupCount = (lookupCount + 1).coerceAtMost(9_999)
		return Lookup(subject, now).also { latestLookup = it }
	}

	@Synchronized fun finishMembershipLookup(lookup: Lookup) {
		val now = elapsed()
		if (!closed && !published && now <= LIMIT_MS && latestLookup === lookup) {
			lookup.completedMs = now
		}
	}

	fun activityReady() {
		if (ready < 0) ready = elapsed()
	}

	fun composition(
		hasDetails: Boolean,
		styleReady: Boolean,
		membershipReady: Boolean,
		contentComposed: Boolean,
		detailsLoaded: Boolean = false,
	) {
		if (published || closed) return
		val now = elapsed()
		if (compose < 0) compose = now
		if (hasDetails && details < 0) details = now
		if (hasDetails && detailsLoaded && loaded < 0) loaded = now
		if (styleReady && style < 0) style = now
		if (membershipReady && membership < 0) membership = now
		if (hasDetails && !contentComposed && gate < 0) gate = now
		phase = when {
			!hasDetails -> Phase.DATA
			!contentComposed -> Phase.MATERIAL
			else -> Phase.CONTENT
		}
		composedStyleReady = styleReady
		composedMembershipReady = membershipReady
		if (phase == Phase.CONTENT && content < 0) content = now
	}

	fun expired(): Boolean = elapsed() > LIMIT_MS

	/** The caller observes only shown pre-draws and checks current admission before export. */
	@Synchronized fun preDraw(allowExport: Boolean, subject: Long? = null, sourceReady: Boolean = false): Sample? {
		val now = elapsed()
		if (closed || published || now > LIMIT_MS) return null
		if (draw < 0) draw = now
		when (phase) {
			Phase.DATA -> dataWaitDraw = now
			Phase.MATERIAL -> {
				gateWaitDraw = now
				if (!composedStyleReady) styleWaitDraw = now
				if (!composedMembershipReady) membershipWaitDraw = now
				if (sourceReady) readyWaitDraw = now
			}
			Phase.CONTENT -> if (contentDraw < 0) contentDraw = now
			null -> Unit
		}
		if (!allowExport || phase != Phase.CONTENT) return null
		published = true
		val lookup = latestLookup?.takeIf { it.subject == subject }
		return Sample(activity, ready, compose, details, loaded, style, membership, gate, content,
			draw, contentDraw, now, dataWaitDraw, gateWaitDraw, styleWaitDraw, membershipWaitDraw,
			readyWaitDraw, lookup?.startedMs ?: -1L, lookup?.completedMs ?: -1L,
			if (lookup != null) lookupCount else 0)
	}

	@Synchronized fun close() {
		closed = true
		latestLookup = null
		lookupCount = 0
	}

	private fun elapsed(): Long = ((clock() - startedNanos) / 1_000_000L).coerceAtLeast(0L)

	internal data class Sample(
		val activityMs: Long,
		val activityReadyMs: Long,
		val composeMs: Long,
		val detailsMs: Long,
		val loadedMs: Long,
		val styleMs: Long,
		val membershipMs: Long,
		val gateMs: Long,
		val contentMs: Long,
		val drawMs: Long,
		val contentDrawMs: Long,
		val publicDrawMs: Long,
		val dataWaitDrawMs: Long,
		val gateWaitDrawMs: Long,
		val styleWaitDrawMs: Long,
		val membershipWaitDrawMs: Long,
		val readyWaitDrawMs: Long,
		val lookupStartMs: Long,
		val lookupEndMs: Long,
		val lookupCount: Int,
	) {
		/** V2 fits the existing 240-character detail limit even at the measurement bound.
		 * Wait fields are the last observed pre-draw, not durations; reasons may overlap.
		 * Query fields describe the latest matching invocation at export, not necessarily
		 * the invocation consumed by composition. -1 means unobserved; qcount is bounded.
		 */
		fun fields(): String =
			"v=2 act=$activityMs ready=$activityReadyMs cmp=$composeMs data=$detailsMs loaded=$loadedMs " +
				"style=$styleMs mem=$membershipMs gate=$gateMs content=$contentMs draw=$drawMs " +
				"cdraw=$contentDrawMs pdraw=$publicDrawMs dwait=$dataWaitDrawMs gwait=$gateWaitDrawMs " +
				"swait=$styleWaitDrawMs mwait=$membershipWaitDrawMs rwait=$readyWaitDrawMs " +
				"qstart=$lookupStartMs qend=$lookupEndMs qcount=$lookupCount"
	}

	companion object {
		private const val LIMIT_MS = 10_000L

		fun canExport(
			normalSpace: Boolean,
			confirmedNormal: Boolean,
			matchingSubject: Boolean,
			safeManga: Boolean,
			incognito: Boolean,
			secure: Boolean,
		): Boolean = normalSpace && confirmedNormal && matchingSubject && safeManga && !incognito && !secure
	}
}
