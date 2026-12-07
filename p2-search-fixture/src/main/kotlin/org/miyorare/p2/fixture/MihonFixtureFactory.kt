package org.miyorare.p2.fixture

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import java.util.concurrent.atomic.AtomicInteger

class MihonFixtureFactory : SourceFactory {
	override fun createSources(): List<Source> = listOf(
		FixtureSource(8_742_010_001L),
		FixtureSource(8_742_010_002L),
	)
}

private class FixtureSource(override val id: Long) : CatalogueSource {
	override val name = "P2 executable fixture"
	override val lang = "en"
	private val calls = AtomicInteger()

	override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
		MangasPage(listOf(SManga.create().apply {
			url = "/p2-fixture"
			title = query + " v" + BuildConfig.VERSION_CODE + " " + calls.incrementAndGet()
			initialized = false
		}), false)
}
