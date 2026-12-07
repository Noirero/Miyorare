@file:OptIn(tsuki.InternalParsersApi::class)

package tsuki

import org.miyorare.p2.fixture.BuildConfig
import tsuki.config.ConfigKey
import tsuki.core.AbstractMangaParser
import tsuki.model.*
import java.util.concurrent.atomic.AtomicInteger

fun newParser(source: MangaParserSource, context: MangaLoaderContext): MangaParser =
	FixtureParser(context, source)

private class FixtureParser(context: MangaLoaderContext, source: MangaParserSource) :
	AbstractMangaParser(context, source) {
	override val availableSortOrders = setOf(SortOrder.RELEVANCE)
	override val filterCapabilities = MangaListFilterCapabilities(isSearchSupported = true)
	override val configKeyDomain = ConfigKey.Domain("example.invalid")
	private val calls = AtomicInteger()

	override suspend fun getList(offset: Int, order: SortOrder, filter: MangaListFilter): List<Manga> =
		listOf(Manga(
			id = 1L,
			title = filter.query.orEmpty() + " v" + BuildConfig.VERSION_CODE + " " + calls.incrementAndGet(),
			altTitles = emptySet(),
			url = "/p2-fixture",
			publicUrl = "https://example.invalid/p2-fixture",
			rating = -1f,
			contentRating = null,
			coverUrl = null,
			tags = emptySet(),
			state = null,
			authors = emptySet(),
			source = source,
		))

	override suspend fun getDetails(manga: Manga) = manga
	override suspend fun getPages(chapter: MangaChapter): List<MangaPage> = emptyList()
	override suspend fun getFilterOptions() = MangaListFilterOptions()
}
