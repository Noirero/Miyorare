package org.koitharu.kotatsu.settings.sources.catalog

import eu.kanade.tachiyomi.source.CatalogueSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.mihon.model.MihonApkProvenance
import org.koitharu.kotatsu.mihon.model.MihonExtensionInfo
import org.koitharu.kotatsu.mihon.model.MihonLoadResult
import org.koitharu.kotatsu.mihon.model.MihonMangaSource

class CatalogInstalledSourcesTest {
	private val stamp = MihonApkProvenance("/fixture.apk", 1, 2, 3, 4, 5, 6, 7)
	private val local = MihonExtensionInfo(
		"fixture", "Fixture", 10, "1.0", 1.6, "all", false, "Source",
		stamp.path, isShared = false, apkProvenance = stamp,
	)
	private val context = local.catalogContext(ExtensionInstallMode.SANDBOX, "store", ExtensionStoreContentType.MANGA)

	@Test
	fun `same version replacement and unknown provenance cannot match old context`() {
		assertTrue(context.matches(local))
		assertFalse(context.matches(local.copy(apkProvenance = stamp.copy(inode = 9))))
		assertFalse(context.matches(local.copy(apkProvenance = null)))
		assertFalse(context.matches(local.copy(isShared = true)))
		assertFalse(context.matches(local.copy(pkgName = "other")))
		assertFalse(context.copy(artifact = null).matches(local.copy(apkProvenance = null)))
	}

	@Test
	fun `runtime must match artifact mode version and exact source objects`() {
		val en = source(8524619729907384865L, "en")
		val id = source(1707768678643970514L, "id")
		val loaded = loaded(listOf(en, id))
		val wrappers = listOf(MihonMangaSource(en, "fixture"), MihonMangaSource(id, "fixture"))
		assertEquals(wrappers.map { it.sourceId }, CatalogRuntimeIndex(listOf(loaded), wrappers).resolve(context)?.map { it.sourceId })
		assertNull(CatalogRuntimeIndex(listOf(loaded.copy(apkProvenance = stamp.copy(inode = 9))), wrappers).resolve(context))
		assertNull(CatalogRuntimeIndex(listOf(loaded.copy(isShared = true)), wrappers).resolve(context))
		assertNull(CatalogRuntimeIndex(listOf(loaded.copy(versionCode = 11)), wrappers).resolve(context))
		assertNull(CatalogRuntimeIndex(listOf(loaded), listOf(wrappers.first(), MihonMangaSource(source(id.id, "id"), "fixture"))).resolve(context))
		assertNull(CatalogRuntimeIndex(listOf(loaded), listOf(wrappers.first(), MihonMangaSource(id, "other"))).resolve(context))
		assertNull(CatalogRuntimeIndex(emptyList(), wrappers).resolve(context))
	}

	@Test
	fun `duplicate IDs within or across packages are ambiguous`() {
		val source = source(1L, "en")
		val wrapper = MihonMangaSource(source, "fixture")
		val loaded = loaded(listOf(source))
		assertNull(CatalogRuntimeIndex(listOf(loaded.copy(sources = listOf(source, source))), listOf(wrapper)).resolve(context))
		assertNull(CatalogRuntimeIndex(listOf(loaded, loaded.copy(pkgName = "other")), listOf(wrapper)).resolve(context))
		assertEquals(emptyList<MihonMangaSource>(), CatalogRuntimeIndex(listOf(loaded.copy(sources = emptyList())), emptyList()).resolve(context))
	}

	@Test
	fun `bulk includes all package IDs and rejects stale or filtered sets`() {
		val ids = setOf(1L, 2L, 3L)
		assertEquals(ids, catalogMutationIds(ids, listOf(1L, 2L, 3L), null))
		assertEquals(setOf(2L), catalogMutationIds(ids, ids, 2L))
		assertNull(catalogMutationIds(setOf(1L), ids, null))
		assertNull(catalogMutationIds(ids, listOf(1L, 2L, 4L), null))
		assertNull(catalogMutationIds(ids, listOf(1L, 2L, 3L, 3L), 2L))
		assertNull(catalogMutationIds(ids, ids, 99L))
		assertNull(catalogMutationIds(emptySet(), emptyList(), null))
	}

	private fun loaded(sources: List<CatalogueSource>) = MihonLoadResult.Success(
		"fixture", "Fixture", 10, "1.0", 1.6, "all", false, sources,
		isShared = false, apkProvenance = stamp,
	)

	private fun source(sourceId: Long, language: String) = object : CatalogueSource {
		override val id = sourceId
		override val name = "Reader"
		override val lang = language
		override val supportsLatest = false
	}
}
