package org.koitharu.kotatsu.settings.sources.catalog

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceCatalogItemTest {

	@Test
	fun `website preview applies only to install candidates with metadata`() {
		val available = SourceCatalogItem.Extension(
			packageName = "demo",
			title = "Demo",
			subtitle = "English",
			action = SourceCatalogItem.Extension.Action.INSTALL,
			websiteUrls = listOf("https://example.org"),
		)
		assertTrue(available.canPreviewWebsite)
		assertFalse(available.copy(websiteUrls = emptyList()).canPreviewWebsite)
		assertTrue(available.copy(action = SourceCatalogItem.Extension.Action.ENABLE, isPrivateMode = true).canPreviewWebsite)
		for (action in listOf(SourceCatalogItem.Extension.Action.UPDATE, SourceCatalogItem.Extension.Action.UNINSTALL,
			SourceCatalogItem.Extension.Action.DISABLE)) {
			assertFalse(available.copy(action = action).canPreviewWebsite)
			assertFalse(available.copy(action = action, isPrivateMode = true).canPreviewWebsite)
		}
	}

	@Test
	fun `extension item identity includes action`() {
		val installed = SourceCatalogItem.Extension(
			packageName = "eu.kanade.tachiyomi.extension.en.demo",
			title = "Demo",
			subtitle = "English • 1.0.0",
			action = SourceCatalogItem.Extension.Action.UNINSTALL,
		)
		val available = installed.copy(action = SourceCatalogItem.Extension.Action.INSTALL)

		assertFalse(installed.areItemsTheSame(available))
		assertTrue(installed.areItemsTheSame(installed.copy()))
	}
}
