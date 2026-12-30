package org.koitharu.kotatsu.reader.ui.epub.translation

/** Pure eligibility rules for per-novel automatic translation. */
internal object NovelAutoTranslationPolicy {

	fun shouldStart(
		enabled: Boolean,
		readerActive: Boolean,
		chapterReady: Boolean,
		hasTranslation: Boolean,
		translationInFlight: Boolean,
		chapterId: Long,
		lastAttemptedChapterId: Long,
	): Boolean = enabled &&
		readerActive &&
		chapterReady &&
		!hasTranslation &&
		!translationInFlight &&
		chapterId > 0L &&
		chapterId != lastAttemptedChapterId


	/** Page auto mode only reacts to an opened paged viewport, never pagination reflow or prefetch. */
	fun shouldStartPage(
		enabled: Boolean,
		readerActive: Boolean,
		chapterReady: Boolean,
		pagedReader: Boolean,
		pageOpened: Boolean,
		translationInFlight: Boolean,
	): Boolean = enabled && readerActive && chapterReady && pagedReader && pageOpened && !translationInFlight

	fun shouldRetainProjection(chapterIndex: Int, currentIndex: Int, radius: Int): Boolean =
		kotlin.math.abs(chapterIndex - currentIndex) <= radius.coerceAtLeast(0)

	fun providerBinding(engine: NovelTranslationEngineKind, config: NovelAiTranslationConfiguration?): String? {
		if (engine == NovelTranslationEngineKind.ONLINE) return engine.id
		val binding = config?.credentialBinding() ?: return null
		return "ai:${config.provider.id}:$binding"
	}
}
