package org.koitharu.kotatsu.mihon

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.view.LayoutInflater
import android.widget.LinearLayout
import androidx.appcompat.view.ContextThemeWrapper
import android.os.Handler
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.source.CatalogueSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.mihon.model.MihonLoadResult
import org.koitharu.kotatsu.mihon.model.MihonApkProvenance
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.settings.sources.catalog.CatalogPublishedSource
import org.koitharu.kotatsu.settings.sources.catalog.CatalogRowControls
import org.koitharu.kotatsu.settings.sources.catalog.CatalogSourceAction
import org.koitharu.kotatsu.settings.sources.catalog.CatalogSourcesAdapter
import org.koitharu.kotatsu.settings.sources.catalog.catalogMutationIds
import org.koitharu.kotatsu.settings.sources.catalog.displayRows
import org.koitharu.kotatsu.databinding.SheetExtensionCatalogSourcesBinding
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@SdkSuppress(minSdkVersion = 33)
class MihonNovelIdentityRuntimeTest {

	@Test
	fun samePathSameSizeAndTimeReplacementInvalidatesLoadedArtifact() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val dir = File.createTempFile("extension_provenance", ".fixture", context.cacheDir)
		assertTrue(dir.delete() && dir.mkdir())
		try {
			val target = File(dir, "fixture.apk").apply { writeText("old") }
			val staged = File(dir, "fixture.new").apply { writeText("new") }
			assertTrue(staged.setLastModified(target.lastModified()))
			val old = checkNotNull(MihonApkProvenance.capture(target.path))
			assertEquals(old, old.verifiedAt(target.path))
			assertTrue(target.renameTo(File(dir, "fixture.bak")))
			assertTrue(staged.renameTo(target))
			val replacement = checkNotNull(MihonApkProvenance.capture(target.path))
			assertEquals(old.path, replacement.path)
			assertEquals(old.size, replacement.size)
			assertEquals(old.modifiedSeconds, replacement.modifiedSeconds)
			assertNotEquals(old.inode, replacement.inode)
			assertNull(old.verifiedAt(target.path))
			assertNotNull(replacement.verifiedAt(target.path))
			assertTrue(target.delete())
			assertNull(replacement.verifiedAt(target.path))
			assertNull(MihonApkProvenance.capture(dir.path))
			assertNull(MihonApkProvenance.capture(null))
		} finally {
			dir.deleteRecursively()
		}
	}

	@Test
	fun catalogBulkWritesOnlyExplicitValidatedSourceIds() {
		val base = InstrumentationRegistry.getInstrumentation().targetContext
		val prefix = "catalog_fixture_" + UUID.randomUUID()
		val names = mutableSetOf<String>()
		val context = object : ContextWrapper(base) {
			override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
				val isolated = prefix + "_" + name
				names += isolated
				return base.getSharedPreferences(isolated, mode)
			}
		}
		try {
			val settings = AppSettings(context)
			val repository = MangaSourcesRepository(context, settings)
			val unrelated = setOf("lang:id", "900")
			settings.mihonDisabledSourceIds = unrelated
			settings.mihonHiddenPackages = setOf("fixture")
			settings.isNsfwContentDisabled = true
			val all = setOf(11L, 12L, 13L)
			val ids = checkNotNull(catalogMutationIds(all, all, null))
			repository.setMihonSourcesEnabled(ids, false)
			assertEquals(unrelated + setOf("11", "12", "13"), settings.mihonDisabledSourceIds)
			repository.setMihonSourcesEnabled(checkNotNull(catalogMutationIds(all, all, 12L)), true)
			assertEquals(unrelated + setOf("11", "13"), settings.mihonDisabledSourceIds)
			repository.setMihonSourcesEnabled(ids, true)
			assertEquals(unrelated, settings.mihonDisabledSourceIds)
			assertEquals(setOf("fixture"), settings.mihonHiddenPackages)
			assertTrue(settings.isNsfwContentDisabled)
		} finally {
			names.forEach { name ->
				base.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
				base.deleteSharedPreferences(name)
			}
		}
	}

	@Test
	fun catalogPublishedRowsAreReadOnlyAndInstalledActionsKeepExactId() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val base = instrumentation.targetContext
		instrumentation.runOnMainSync {
			for (dark in listOf(false, true)) {
				for (large in listOf(false, true)) {
					val config = Configuration(base.resources.configuration).apply {
						uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
							(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
						fontScale = if (large) 1.5f else 1f
						screenWidthDp = if (large) 320 else 411
					}
					val themed = ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_Kotatsu)
					val parent = LinearLayout(themed)
					val sheet = SheetExtensionCatalogSourcesBinding.inflate(LayoutInflater.from(themed))
					assertEquals(android.view.View.GONE, sheet.bulkActions.visibility)
					val id = 1707768678643970514L
					val source = CatalogPublishedSource(id, "Fixture", "id")
					val actions = mutableListOf<Pair<Long, CatalogSourceAction>>()
					val toggles = mutableListOf<Pair<Long, Boolean>>()
					fun bind(controls: CatalogRowControls?): CatalogSourcesAdapter.Holder {
						val adapter = CatalogSourcesAdapter({ selected, action -> actions += selected to action }, { selected, enabled -> toggles += selected to enabled })
						adapter.submitList(displayRows(listOf(source to controls)))
						return adapter.onCreateViewHolder(parent, 0).also { adapter.onBindViewHolder(it, 0) }
					}
					val preview = bind(null).binding
					assertEquals(android.view.View.GONE, preview.rowActions.visibility)
					assertFalse(preview.openSource.isEnabled)
					assertFalse(preview.configureSource.isEnabled)
					assertFalse(preview.sourceToggle.isEnabled)
					assertTrue(actions.isEmpty() && toggles.isEmpty())
					val installed = bind(CatalogRowControls(true, false, listOf(R.string.extension_catalog_blocked_language))).binding
					assertEquals(android.view.View.VISIBLE, installed.rowActions.visibility)
					assertEquals(android.view.View.VISIBLE, installed.blockedReason.visibility)
					assertFalse(installed.openSource.isEnabled)
					assertTrue(installed.configureSource.isEnabled)
					assertTrue(installed.sourceToggle.isChecked)
					assertEquals(if (large) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL, installed.root.orientation)
					installed.configureSource.performClick()
					installed.sourceToggle.performClick()
					assertEquals(listOf(id to CatalogSourceAction.SETTINGS), actions)
					assertEquals(listOf(id to false), toggles)
					assertTrue(installed.sourceToggle.isChecked) // No optimistic preference state.
					bind(CatalogRowControls(true, true, emptyList())).binding.openSource.performClick()
					assertEquals(listOf(id to CatalogSourceAction.SETTINGS, id to CatalogSourceAction.OPEN), actions)
				}
			}
		}
	}

	@Test
	fun automaticPackageAndExplicitLoadsRetainIdentityInPreferences() = runBlocking {
		val context = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
		val name = "p1_identity_fixture_" + UUID.randomUUID()
		val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
		val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
		val scope = CoroutineScope(SupervisorJob() + dispatcher)
		try {
			AppSettings.writeNovelSourceIds(prefs, setOf(100L))
			val identity = MihonNovelIdentityRegistry(AppSettings.readNovelSourceIds(prefs))
			val results = AtomicReference<List<MihonLoadResult>>(listOf(novel(101L, "en")))
			val facade = createMihonExtensionFacade(context, scope, { results.get() }, identity) {
				AppSettings.writeNovelSourceIds(prefs, it)
			}
			assertTrue(identity.contains(100L))
			assertFalse(facade.isReady.value)
			facade.initialize()
			withTimeout(10_000) { facade.isReady.first { it } }
			assertEquals(setOf(100L, 101L), AppSettings.readNovelSourceIds(prefs))
			assertTrue(facade.getWrappedSourceById(101L)!!.isNovel)
			withTimeout(10_000) { facade.isLoading.first { !it } }

			results.set(listOf(novel(101L, "en", 102L to "id")))
			context.packageChanged(Intent.ACTION_PACKAGE_ADDED)
			withTimeout(10_000) { identity.state.first { 102L in it.knownNovelIds } }
			assertTrue(facade.getWrappedSourceById(102L)!!.isNovel)
			withTimeout(10_000) { facade.isLoading.first { !it } }

			results.set(emptyList())
			context.packageChanged(Intent.ACTION_PACKAGE_REMOVED)
			withTimeout(10_000) { facade.installedExtensions.first { it.isEmpty() } }
			withTimeout(10_000) { facade.isLoading.first { !it } }
			assertNull(facade.getWrappedSourceById(101L))
			assertTrue(identity.contains(101L))
			assertTrue(identity.contains(102L))

			results.set(listOf(
				MihonLoadResult.Error("fixture.failed", "synthetic failure"),
				MihonLoadResult.Untrusted("fixture.untrusted", "Fixture", 1L, "1.0"),
				manga(103L),
			))
			withContext(dispatcher) { facade.loadExtensions() }
			assertEquals(setOf(100L, 101L, 102L), AppSettings.readNovelSourceIds(prefs))
			assertFalse(facade.getWrappedSourceById(103L)!!.isNovel)
			assertNull(facade.getWrappedSourceById(101L))

			val restored = MihonNovelIdentityRegistry(AppSettings.readNovelSourceIds(prefs))
			assertTrue(restored.contains(100L))
			assertTrue(restored.contains(102L))
			assertFalse(restored.contains(103L))

			results.set(listOf(novel(101L, "en")))
			withContext(dispatcher) { facade.loadExtensions() }
			assertTrue(facade.getWrappedSourceById(101L)!!.isNovel)
			assertEquals(setOf(100L, 101L, 102L), identity.state.value.knownNovelIds)

			// The loader succeeded but the extension cannot expose its type. This is not Manga evidence.
			val unavailable = object : CatalogueSource {
				override val id = 102L
				override val name = "Fixture"
				override val lang = "id"
				override val isNovelSource: Boolean get() = throw AbstractMethodError("synthetic ABI failure")
			}
			results.set(listOf(novel(104L, "en"), MihonLoadResult.Success(
				"fixture.extension.id.source", "Fixture", 1L, "1.0", 1.4, "id", false, listOf(unavailable),
			)))
			withContext(dispatcher) { facade.loadExtensions() }
			assertEquals(setOf(102L), identity.state.value.unclassifiedIds)
			assertTrue(identity.state.value.conflictingIds.isEmpty())
			assertTrue(identity.contains(102L))
			assertTrue(identity.contains(104L))
			assertTrue(facade.getWrappedSourceById(102L) != null)
			assertEquals(setOf(100L, 101L, 102L, 104L), AppSettings.readNovelSourceIds(prefs))
			assertTrue(MissingMangaSource("LN_fixture").isNovelSource)
		} finally {
			scope.cancel()
			prefs.edit().clear().commit()
			context.deleteSharedPreferences(name)
			dispatcher.close()
		}
	}

	@Test
	fun overlappingLoadsShareScanLockAndConflictDoesNotEraseHistory() = runBlocking {
		val context = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
		val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
		try {
			val identity = MihonNovelIdentityRegistry(setOf(200L))
			val scans = AtomicInteger()
			val entered = CompletableDeferred<Unit>()
			val release = CompletableDeferred<Unit>()
			val results = AtomicReference<List<MihonLoadResult>>(listOf(novel(201L, "en")))
			var persisted = setOf(200L)
			val facade = createMihonExtensionFacade(context, scope, {
				if (scans.incrementAndGet() == 1) {
					entered.complete(Unit)
					release.await()
				}
				results.get()
			}, identity) { persisted = it }
			withTimeout(10_000) {
				val first = async(Dispatchers.Default) { facade.loadExtensions() }
				entered.await()
				val second = async(start = CoroutineStart.UNDISPATCHED) { facade.loadExtensions() }
				assertFalse(facade.isReady.value)
				release.complete(Unit)
				first.await()
				second.await()
			}
			assertEquals(1, scans.get())
			assertEquals(setOf(200L, 201L), persisted)
			assertEquals(persisted, identity.state.value.knownNovelIds)

			results.set(listOf(manga(201L), novel(202L, "en")))
			facade.loadExtensions()
			assertEquals(setOf(201L), identity.state.value.conflictingIds)
			assertFalse(facade.getWrappedSourceById(201L)!!.isNovel)
			assertTrue(identity.contains(201L))
			assertEquals(setOf(200L, 201L, 202L), persisted)
		} finally {
			scope.cancel()
		}
	}

	@Test
	fun searchTicketsFollowActualFacadePublicationAndEligibility() = runBlocking {
		val context = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
		val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
		try {
			var hidden = emptySet<String>()
			var disabled = emptySet<String>()
			val catalog = MihonSearchCatalog({ hidden }, { disabled }, { false })
			val identity = MihonNovelIdentityRegistry()
			val results = AtomicReference<List<MihonLoadResult>>(listOf(novel(301L, "en", 302L to "id")))
			val facade = createMihonExtensionFacade(
				context, scope, { results.get() }, identity,
				onSearchInvalidated = catalog::invalidate,
				onSearchPublished = { catalog.publish(it, false) },
			) {}
			facade.loadExtensions()
			val first = checkNotNull(catalog.capture("MIHON_301"))
			val sibling = checkNotNull(catalog.capture("MIHON_302"))
			catalog.mutateEligibility { disabled = setOf("301") }
			assertNull(catalog.capture("MIHON_301"))
			assertFalse(catalog.isCurrent(first))
			assertTrue(catalog.isCurrent(sibling))
			catalog.mutateEligibility { disabled = emptySet() }
			val second = checkNotNull(catalog.capture("MIHON_301"))
			assertTrue(second.generation > first.generation)
			assertTrue(catalog.isCurrent(sibling))

			results.set(listOf(novel(301L, "en", 302L to "id")))
			facade.loadExtensions()
			val replaced = checkNotNull(catalog.capture("MIHON_301"))
			assertFalse(catalog.isCurrent(second))
			assertTrue(replaced.source !== second.source)
			var committed = false
			assertFalse(catalog.publishIfCurrent(second) { committed = true })
			assertFalse(committed)
			facade.beginExternalMutation()
			assertNull(catalog.capture("MIHON_301"))
			facade.loadExtensions()
			assertNull(catalog.capture("MIHON_301"))
			facade.endExternalMutation()
			results.set(listOf(MihonLoadResult.Untrusted("fixture.novelextension.en.source", "Fixture", 1L, "1.0")))
			facade.loadExtensions()
			assertNull(catalog.capture("MIHON_301"))
			assertTrue(identity.contains(301L))
		} finally {
			scope.cancel()
		}
	}

	private fun novel(id: Long, language: String, vararg siblings: Pair<Long, String>) =
		MihonLoadResult.Success(
			"fixture.novelextension.en.source", "Fixture", 1L, "1.0", 1.4, language, false,
			listOf(source(id, language)) + siblings.map { source(it.first, it.second) },
		)

	private fun manga(id: Long) = MihonLoadResult.Success(
		"fixture.extension.en.source", "Fixture", 1L, "1.0", 1.4, "en", false, listOf(source(id, "en")),
	)

	private fun source(idValue: Long, language: String) = object : CatalogueSource {
		override val id = idValue
		override val name = "Fixture"
		override val lang = language
	}

	/** Capture the actual registered observer without sending protected system broadcasts. */
	private class FixtureContext(base: Context) : ContextWrapper(base) {
		private lateinit var observer: BroadcastReceiver

		override fun registerReceiver(
			receiver: BroadcastReceiver?,
			filter: IntentFilter?,
			broadcastPermission: String?,
			scheduler: Handler?,
			flags: Int,
		): Intent? {
			observer = requireNotNull(receiver)
			return null
		}

		override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?, flags: Int): Intent? {
			observer = requireNotNull(receiver)
			return null
		}

		fun packageChanged(action: String) {
			observer.onReceive(this, Intent(action))
		}
	}
}
