package tsuki.model

enum class MangaParserSource : MangaSource {
	P2_SEARCH, P2_SIBLING;

	override val title = "P2 executable fixture"
	override val locale = "en"
	override val contentType = ContentType.MANGA
}
