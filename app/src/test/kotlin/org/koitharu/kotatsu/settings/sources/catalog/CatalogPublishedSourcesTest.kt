package org.koitharu.kotatsu.settings.sources.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogPublishedSourcesTest {

	@Test
	fun `published count uses exact IDs not language names`() {
		val sources = listOf(
			ExternalExtensionRepoSource("1843646695111412994", "Reader", "all"),
			ExternalExtensionRepoSource("8524619729907384865", "Reader", "en"),
			ExternalExtensionRepoSource("1707768678643970514", "Reader", "id"),
			ExternalExtensionRepoSource("5330127039501257395", "Reader", "ja"),
		) + (1..23).map { ExternalExtensionRepoSource(it.toString(), "Reader", "fr") }
		val rows = entry(sources + sources.first()).catalogPublishedSources()
		assertEquals(27, rows.size)
		assertEquals(1707768678643970514L, rows.first { it.language == "id" }.id)
		assertEquals(23, rows.count { it.language == "fr" })
	}

	@Test
	fun `missing or contradictory metadata is unknown and LNReader is not an APK list`() {
		assertTrue(entry(emptyList()).catalogPublishedSources().isEmpty())
		assertTrue(entry(listOf(ExternalExtensionRepoSource("bad", "Reader", "en"))).catalogPublishedSources().isEmpty())
		assertTrue(entry(listOf(ExternalExtensionRepoSource("0", "Reader", "en"))).catalogPublishedSources().isEmpty())
		val sources = listOf(ExternalExtensionRepoSource("1", "Reader", "en"), ExternalExtensionRepoSource("1", "Reader", "id"))
		assertTrue(entry(sources).catalogPublishedSources().isEmpty())
		assertTrue(entry(listOf(sources.first())).copy(apkName = "reader.js").catalogPublishedSources().isEmpty())
	}

	@Test
	fun `website and language preview gates remain independent in both modes`() {
		for (privateMode in listOf(false, true)) {
			val item = SourceCatalogItem.Extension(
				packageName = "extension.reader",
				title = "Reader",
				subtitle = "",
				action = if (privateMode) SourceCatalogItem.Extension.Action.ENABLE else SourceCatalogItem.Extension.Action.INSTALL,
				isPrivateMode = privateMode,
			)
			assertFalse(item.canPreviewWebsite)
			assertFalse(item.canPreviewLanguages)
			assertFalse(item.copy(publishedSourceCount = 0).canPreviewLanguages)
			assertTrue(item.copy(publishedSourceCount = 27).canPreviewLanguages)
			assertFalse(item.copy(publishedSourceCount = 27).canPreviewWebsite)
			assertTrue(item.copy(websiteUrls = listOf("https://example.org")).canPreviewWebsite)
			assertFalse(item.copy(websiteUrls = listOf("https://example.org")).canPreviewLanguages)
			val both = item.copy(publishedSourceCount = 27, websiteUrls = listOf("https://example.org"))
			assertTrue(both.canPreviewLanguages)
			assertTrue(both.canPreviewWebsite)
			val installed = both.copy(action = SourceCatalogItem.Extension.Action.UPDATE)
			assertFalse(installed.canPreviewLanguages)
			assertFalse(installed.canPreviewWebsite)
		}
	}

	private fun entry(sources: List<ExternalExtensionRepoSource>) = ExternalExtensionRepoEntry(
		name = "Reader", packageName = "extension.reader", apkName = "reader.apk",
		versionCode = 1, versionName = "1.0", sources = sources,
	)
}
