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
	private val activity = elapsed()
	private var ready = -1L
	private var compose = -1L
	private var details = -1L
	private var style = -1L
	private var membership = -1L
	private var gate = -1L
	private var content = -1L
	private var draw = -1L
	private var contentDraw = -1L
	private var hasContent = false
	private var published = false

	fun activityReady() {
		if (ready < 0) ready = elapsed()
	}

	fun composition(hasDetails: Boolean, styleReady: Boolean, membershipReady: Boolean, contentComposed: Boolean) {
		if (published) return
		val now = elapsed()
		if (compose < 0) compose = now
		if (hasDetails && details < 0) details = now
		if (styleReady && style < 0) style = now
		if (membershipReady && membership < 0) membership = now
		if (hasDetails && !contentComposed && gate < 0) gate = now
		hasContent = hasDetails && contentComposed
		if (hasContent && content < 0) content = now
	}

	fun expired(): Boolean = elapsed() > 10_000L

	fun preDraw(allowExport: Boolean): Sample? {
		if (published || expired()) return null
		val now = elapsed()
		if (draw < 0) draw = now
		if (hasContent && contentDraw < 0) contentDraw = now
		if (!allowExport || !hasContent) return null
		published = true
		return Sample(activity, ready, compose, details, style, membership, gate, content, draw, contentDraw, now)
	}

	private fun elapsed(): Long = ((clock() - startedNanos) / 1_000_000L).coerceAtLeast(0L)

	internal data class Sample(
		val activityMs: Long,
		val activityReadyMs: Long,
		val composeMs: Long,
		val detailsMs: Long,
		val styleMs: Long,
		val membershipMs: Long,
		val gateMs: Long,
		val contentMs: Long,
		val drawMs: Long,
		val contentDrawMs: Long,
		val publicDrawMs: Long,
	) {
		fun fields(): String =
			"activity_ms=$activityMs ready_ms=$activityReadyMs compose_ms=$composeMs " +
				"details_ms=$detailsMs style_ms=$styleMs membership_ms=$membershipMs gate_ms=$gateMs " +
				"content_ms=$contentMs draw_ms=$drawMs content_draw_ms=$contentDrawMs public_draw_ms=$publicDrawMs"
	}

	companion object {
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
