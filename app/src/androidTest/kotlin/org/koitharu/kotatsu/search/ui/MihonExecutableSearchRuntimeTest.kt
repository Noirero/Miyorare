package org.koitharu.kotatsu.search.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.util.Log
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.mihon.MihonExtensionLoader
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.SearchV2Helper
import java.io.File
import javax.inject.Inject
import javax.inject.Provider

/**
 * Exercise the real private installer, external classloader and Search helper using one
 * isolated AppSettings preference namespace. Hilt recreates singleton components between
 * tests in the same process; toggling the shared installer mode wakes obsolete managers
 * and can exhaust Binder reply buffers before the lifecycle assertion is reported.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class MihonExecutableSearchRuntimeTest {
	@get:Rule val hiltRule = HiltAndroidRule(this)
	private val context = InstrumentationRegistry.getInstrumentation().targetContext
	private val query = "p2ownership" + System.nanoTime().toString().replace("-", "")
	private val root = File(context.cacheDir, query)
	private val preferenceNames = mutableSetOf<String>()
	private val isolatedContext = object : ContextWrapper(context) {
		override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
			val isolated = "${query}_$name"
			preferenceNames += isolated
			return context.getSharedPreferences(isolated, mode)
		}
	}
	@BindValue @JvmField val settings = AppSettings(isolatedContext)
	@Inject lateinit var mihonManager: Provider<MihonExtensionManager>
	@Inject lateinit var helper: SearchV2Helper.Factory

	private val installerKeys = setOf(
		AppSettings.KEY_PRIVATE_INSTALLER, AppSettings.KEY_SHIZUKU_INSTALLER,
		AppSettings.KEY_AUTO_UPDATE_EXTENSIONS, AppSettings.KEY_MIHON_HIDDEN_PACKAGES,
		AppSettings.KEY_MIHON_DISABLED_SOURCE_IDS,
	)
	private val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
	private var originalInstallerPreferences: Map<String, *>? = null

	@Before fun prepare() {
		assertNotSame(sharedPreferences, PreferenceManager.getDefaultSharedPreferences(isolatedContext))
		originalInstallerPreferences = sharedPreferences.all.filterKeys { it in installerKeys }
		check(root.mkdir())
		runCatching { WorkManager.getInstance(context) }.getOrElse {
			WorkManager.initialize(context, Configuration.Builder().build())
		}
		// Select private mode before the isolated component creates its manager and observers.
		settings.isPrivateInstallEnabled = true
		hiltRule.inject()
	}

	@After fun cleanup() {
		try {
			originalInstallerPreferences?.let {
				assertEquals("Executable fixture must not change shared installer preferences",
					it, sharedPreferences.all.filterKeys { key -> key in installerKeys })
			}
		} finally {
			root.deleteRecursively()
			for (name in preferenceNames) context.deleteSharedPreferences(name)
		}
	}

	private fun executableFixture(name: String): File = File(root, name).also { target ->
		InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input ->
			target.outputStream().use { input.copyTo(it) }
		}
		check(target.length() > 0)
	}

	@Test fun executableMihonReplacementAndEligibilityRetireSearchCache(): Unit = runBlocking {
		val manager = mihonManager.get()
		val packageName = "org.noirero.miyorare.p2fixture.extension.en.search"
		val sourceId = 8_742_010_001L
		val siblingId = 8_742_010_002L
		val sourceName = "MIHON_$sourceId"
		val target = File(MihonExtensionLoader.getPrivateExtensionDir(context), "$packageName.ext")
		check(listOf(target, File(target.parentFile, "$packageName.new"), File(target.parentFile, "$packageName.bak")).none { it.exists() }) {
			"Fixture must not replace an existing extension or recovery file"
		}
		check(manager.getMihonMangaSourceById(sourceId) == null)
		val oldPrivate = settings.isPrivateInstallEnabled
		val oldShizuku = settings.isShizukuInstallerEnabled
		val oldAutoUpdate = settings.isAutoUpdateExtensionsEnabled
		val oldHidden = settings.mihonHiddenPackages.toSet()
		val oldDisabled = settings.mihonDisabledSourceIds.toSet()
		val disabledWithoutFixture = oldDisabled - setOf(sourceId.toString(), siblingId.toString(), "lang:en")
		val v1 = executableFixture("p2-provider-v1.apk")
		val v2 = executableFixture("p2-provider-v2.apk")
		val unsigned = executableFixture("p2-provider-unsigned.apk")
		suspend fun search(source: org.koitharu.kotatsu.parsers.model.MangaSource): String? =
			helper.create(source)(query, SearchKind.SIMPLE)?.manga?.single()?.title
		suspend fun awaitTicket(version: Long) = withTimeout(20_000) {
			var ticket: org.koitharu.kotatsu.search.domain.SourceRevisionCatalog.Ticket<org.koitharu.kotatsu.mihon.model.MihonMangaSource>? = null
			while (ticket == null) {
				if (!manager.isLoading.value && manager.installedExtensions.value.any {
						it.pkgName == packageName && it.versionCode == version
					}) {
					ticket = manager.captureSearchSource(sourceName)
				}
				if (ticket == null) delay(20)
			}
			requireNotNull(ticket)
		}
		var primaryFailure: Throwable? = null
		try {
			withContext(Dispatchers.Main) {
				settings.isPrivateInstallEnabled = true
				settings.mihonHiddenPackages = oldHidden - packageName
				settings.mihonDisabledSourceIds = disabledWithoutFixture
			}
			// Complete the real one-time initialization before capturing a provider ticket.
			// An explicit scan alone does not mark the runtime initialized; the repository
			// factory would otherwise start another scan during the first search.
			manager.initialize()
			withTimeout(20_000) {
				manager.isReady.first { it }
				manager.isLoading.first { !it }
			}
			assertNull(manager.captureSearchSource(sourceName))
			assertTrue(MihonExtensionLoader.installPrivateExtensionFile(context, v1, expectedPackageName = packageName))
			val first = awaitTicket(1L)
			val sibling = requireNotNull(manager.captureSearchSource("MIHON_$siblingId"))
			assertTrue(first.source.catalogueSource.javaClass.classLoader !== context.classLoader)
			assertTrue(runCatching { context.classLoader.loadClass("org.miyorare.p2.fixture.MihonFixtureFactory") }.exceptionOrNull() is ClassNotFoundException)
			val initialResult = search(first.source)
			assertTrue("Initial search retired the captured ticket; loading=${manager.isLoading.value}",
				manager.isSearchSourceCurrent(first))
			assertEquals("First eligible executable search", "$query v1 1", initialResult)
			assertEquals("$query v1 1", search(first.source))
			assertTrue(manager.isSearchSourceCurrent(first))
			assertEquals("$query v1 1", search(sibling.source))

			withContext(Dispatchers.Main) { settings.mihonDisabledSourceIds = disabledWithoutFixture + sourceId.toString() }
			assertNull(search(first.source))
			assertFalse(manager.publishIfSearchSourceCurrent(first) { fail("Disabled Mihon ticket published") })
			assertSame(sibling, manager.captureSearchSource("MIHON_$siblingId"))
			assertEquals("$query v1 1", search(sibling.source))
			withContext(Dispatchers.Main) { settings.mihonDisabledSourceIds = disabledWithoutFixture }
			val restored = requireNotNull(manager.captureSearchSource(sourceName))
			assertEquals("$query v1 2", search(first.source))

			assertTrue(MihonExtensionLoader.installPrivateExtensionFile(context, v2, expectedPackageName = packageName))
			val replacement = awaitTicket(2L)
			assertEquals(first.source.name, replacement.source.name)
			assertFalse(manager.isSearchSourceCurrent(restored))
			assertFalse(manager.publishIfSearchSourceCurrent(restored) { fail("Replaced Mihon ticket published") })
			assertEquals("$query v2 1", search(first.source))
			assertEquals("$query v2 1", search(first.source))
			assertTrue(manager.isSearchSourceCurrent(replacement))
			withContext(Dispatchers.Main) { settings.mihonHiddenPackages = oldHidden + packageName }
			assertNull(search(first.source))
			assertFalse(manager.publishIfSearchSourceCurrent(replacement) { fail("Hidden Mihon package published") })
			withContext(Dispatchers.Main) { settings.mihonHiddenPackages = oldHidden - packageName }
			assertEquals("$query v2 2", search(first.source))
			val installedBytes = target.readBytes()
			assertFalse("Unsigned fixture must not replace the signed extension",
				MihonExtensionLoader.installPrivateExtensionFile(context, unsigned, expectedPackageName = packageName))
			assertArrayEquals(installedBytes, target.readBytes())
			val afterReject = awaitTicket(2L)
			assertTrue(search(afterReject.source)?.startsWith("$query v2 ") == true)
			MihonExtensionLoader.uninstallPrivateExtension(context, packageName)
			withTimeout(20_000) {
				manager.installedExtensions.first { entries -> entries.none { it.pkgName == packageName } }
			}
			assertFalse(target.exists())
			assertNull(search(first.source))
			assertFalse(manager.publishIfSearchSourceCurrent(afterReject) { fail("Removed Mihon ticket published") })
		} catch (failure: Throwable) {
			primaryFailure = failure
			Log.e("P2MihonFixture", "Primary executable lifecycle failure before cleanup", failure)
			throw failure
		} finally {
			try {
				if (target.exists()) MihonExtensionLoader.uninstallPrivateExtension(context, packageName)
				withContext(Dispatchers.Main) {
					settings.mihonDisabledSourceIds = oldDisabled
					settings.mihonHiddenPackages = oldHidden
					settings.isPrivateInstallEnabled = oldPrivate
					settings.isShizukuInstallerEnabled = oldShizuku
					settings.isAutoUpdateExtensionsEnabled = oldAutoUpdate
				}
				manager.loadExtensions()
			} catch (cleanupFailure: Throwable) {
				val primary = primaryFailure
				if (primary != null) primary.addSuppressed(cleanupFailure) else throw cleanupFailure
			}
		}
	}
}
