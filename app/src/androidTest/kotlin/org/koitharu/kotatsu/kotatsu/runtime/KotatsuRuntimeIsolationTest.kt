package org.koitharu.kotatsu.kotatsu.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.SearchV2Helper
import javax.inject.Inject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class KotatsuRuntimeIsolationTest {
	@get:Rule val hiltRule = HiltAndroidRule(this)
	@Inject lateinit var searchHelper: SearchV2Helper.Factory
	@Inject lateinit var owningManager: KotatsuRuntimeManager
	@Inject lateinit var settings: AppSettings

	private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
	private val targetContext get() = instrumentation.targetContext
	private val runtimeRoot get() = File(targetContext.noBackupFilesDir, "kotatsu-runtime")

	@Before
	fun cleanRuntimeState() {
		runtimeRoot.deleteRecursively()
		targetContext.getSharedPreferences("kotatsu_runtime_sources", android.content.Context.MODE_PRIVATE)
			.edit().clear().commit()
	}

	@After
	fun cleanupRuntimeState() {
		runtimeRoot.deleteRecursively()
		targetContext.getSharedPreferences("kotatsu_runtime_sources", android.content.Context.MODE_PRIVATE)
			.edit().clear().commit()
	}

	@Test
	fun signedRuntimeApkCanShadowHostParserAbiWithoutLeakingRuntimeTypes() {
		val hostParser = targetContext.classLoader.loadClass("org.koitharu.kotatsu.parsers.MangaLoaderContext")
		assertFalse(
			"The target APK parser ABI must not contain the runtime-only fixture marker",
			hostParser.methods.any { it.name == "runtimeFixtureMarker" },
		)

		val runtimeApk = runtimeFixture()
		assertNotEquals(
			"The runtime fixture must not be the instrumentation APK",
			File(instrumentation.context.applicationInfo.sourceDir).canonicalPath,
			runtimeApk.canonicalPath,
		)
		assertNotEquals(
			"The runtime fixture must not be the target APK",
			File(targetContext.applicationInfo.sourceDir).canonicalPath,
			runtimeApk.canonicalPath,
		)

		val manager = KotatsuRuntimeManager(targetContext)
		manager.install(runtimeApk, fixtureManifest(runtimeApk))

		val source = manager.getAvailableSources().single()
		assertEquals("KOTATSU:FIXTURE", source.name)
		assertEquals("Runtime Fixture", source.displayName)
		assertTrue(manager.resolveSource("KOTATSU:FIXTURE") === source)

		manager.setSourceEnabled(source.sourceKey, true)
		assertEquals(listOf(source), manager.getEnabledSources())
	}

	@Test
	fun sameIdentityRuntimeReplacementPublishesFreshCatalog() {
		val runtimeApk = runtimeFixture()
		val manager = KotatsuRuntimeManager(targetContext)
		manager.install(runtimeApk, fixtureManifest(runtimeApk))
		val original = manager.getAvailableSources().single()
		manager.setSourceEnabled(original.sourceKey, true)
		val oldTicket = requireNotNull(manager.captureSearchSource(original.sourceKey))

		// Even a reinstall of identical signed bytes creates a new executable session.
		manager.install(runtimeApk, fixtureManifest(runtimeApk))
		val replacement = manager.getAvailableSources().single()
		assertEquals(original, replacement)
		assertFalse("Logical identity must not retain the previous catalog object", original === replacement)
		assertTrue(manager.resolveSource(original.name) === replacement)
		assertTrue(manager.getEnabledSources().single() === replacement)
		val fresh = requireNotNull(manager.captureSearchSource(original.sourceKey))
		assertTrue(fresh.generation > oldTicket.generation)
		assertFalse(manager.isSearchSourceCurrent(oldTicket))
		assertFalse(manager.publishIfSearchSourceCurrent(oldTicket) { error("Obsolete runtime published") })
		assertTrue(manager.isSearchSourceCurrent(fresh))

		manager.setSourceEnabled(original.sourceKey, false)
		assertTrue(manager.captureSearchSource(original.sourceKey) == null)
		manager.setSourceEnabled(original.sourceKey, true)
		val enabledAgain = requireNotNull(manager.captureSearchSource(original.sourceKey))
		assertTrue(enabledAgain.generation > fresh.generation)
		assertFalse(manager.publishIfSearchSourceCurrent(fresh) { error("Retired eligibility published") })
		manager.setSourceConfigValue(original.sourceKey, "fixture", "changed")
		assertFalse(manager.isSearchSourceCurrent(enabledAgain))
		assertTrue(requireNotNull(manager.captureSearchSource(original.sourceKey)).generation > enabledAgain.generation)
	}

	@Test
	fun catalogMismatchIsRejectedBeforeReplacingCurrentRuntime() {
		val runtimeApk = runtimeFixture()
		val manager = KotatsuRuntimeManager(targetContext)
		manager.install(runtimeApk, fixtureManifest(runtimeApk))
		assertEquals(KotatsuRuntimeManager.RuntimeOrigin.CURRENT, manager.status().origin)
		val original = manager.getAvailableSources().single()
		manager.setSourceEnabled(original.sourceKey, true)
		val ticket = requireNotNull(manager.captureSearchSource(original.sourceKey))

		val failure = runCatching {
			manager.install(runtimeApk, fixtureManifest(runtimeApk, sourceCount = 2))
		}.exceptionOrNull()

		assertNotNull("Catalog mismatch must reject the staged candidate", failure)
		assertEquals(KotatsuRuntimeManager.RuntimeOrigin.CURRENT, manager.status().origin)
		assertEquals("KOTATSU:FIXTURE", manager.getAvailableSources().single().name)
		assertTrue("Rejected staging must retain the active catalog", manager.getAvailableSources().single() === original)
		assertTrue(manager.isSearchSourceCurrent(ticket))
		assertTrue(File(runtimeRoot, "current/runtime.apk").isFile)
		assertFalse("Rejected staging slot must be removed", File(runtimeRoot, "staging.tmp").exists())
	}

	@Test
	fun initializeRecoversPreviousWhenActivationWasInterruptedAfterCurrentRename() {
		val runtimeApk = runtimeFixture()
		KotatsuRuntimeManager(targetContext).install(runtimeApk, fixtureManifest(runtimeApk))

		val current = File(runtimeRoot, "current")
		val previous = File(runtimeRoot, "previous")
		assertTrue("Fixture install must create current runtime slot", current.isDirectory)
		assertTrue("Test must simulate current-to-previous activation step", current.renameTo(previous))
		assertFalse(current.exists())
		assertTrue(File(previous, "runtime.apk").isFile)

		val recovered = KotatsuRuntimeManager(targetContext)
		recovered.initialize()

		assertEquals(KotatsuRuntimeManager.RuntimeOrigin.ROLLED_BACK, recovered.status().origin)
		assertEquals("KOTATSU:FIXTURE", recovered.getAvailableSources().single().name)
		assertTrue("Recovered previous slot must become current again", File(runtimeRoot, "current/runtime.apk").isFile)
		assertFalse("Previous slot is consumed by rollback", previous.exists())
	}

	@Test
	fun mixedSearchPolicyTransitionsAndSourceGateUseActualSignedRuntime(): Unit = runBlocking {
		// Use the Hilt owning manager/factory/cache together; the other runtime ABI tests retain
		// their isolated manually constructed managers.
		hiltRule.inject()
		val fixturePrefs = targetContext.getSharedPreferences("p2_runtime_fixture", android.content.Context.MODE_PRIVATE)
		val previousPolicy = settings.isNsfwContentDisabled
		val apk = runtimeFixture()
		val query = "p2policy-" + System.nanoTime()
		fun calls(): Int {
			val probe = owningManager.runtime().getList("FIXTURE", 0, "POPULARITY",
				JSONObject().put("query", "p2policy-probe").toString())
			return JSONArray(probe).getJSONObject(0).getString("title").removePrefix("calls ").toInt()
		}
		try {
			check(fixturePrefs.edit().putBoolean("hentai", false).commit())
			settings.isNsfwContentDisabled = false
			owningManager.install(apk, fixtureManifest(apk))
			val source = owningManager.getAvailableSources().single()
			owningManager.setSourceEnabled(source.sourceKey, true)
			assertFalse(source.isNsfw())
			val helper = searchHelper.create(source)
			suspend fun verify(ratings: Set<ContentRating>, count: Int) {
				repeat(2) {
					val result = checkNotNull(helper(query, SearchKind.SIMPLE))
					assertEquals(ratings, result.manga.mapNotNull { it.contentRating }.toSet())
					assertEquals(ratings.size, result.manga.size)
					assertEquals(count, calls())
				}
			}
			verify(setOf(ContentRating.SAFE, ContentRating.ADULT), 1)
			settings.isNsfwContentDisabled = true
			verify(setOf(ContentRating.SAFE), 2)
			settings.isNsfwContentDisabled = false
			verify(setOf(ContentRating.SAFE, ContentRating.ADULT), 3)

			// Same signed bytes/ID, different actual catalog metadata. Under the restrictive
			// policy the source-level gate must reject before either parser call or generic reuse.
			check(fixturePrefs.edit().putBoolean("hentai", true).commit())
			settings.isNsfwContentDisabled = true
			owningManager.install(apk, fixtureManifest(apk))
			val restricted = owningManager.getAvailableSources().single()
			assertEquals(source.name, restricted.name)
			assertTrue(restricted.isNsfw())
			assertTrue(owningManager.getEnabledSources().any { it.name == restricted.name })
			assertTrue(helper(query, SearchKind.SIMPLE) == null)
			assertEquals(0, calls())
			settings.isNsfwContentDisabled = false
			verify(setOf(ContentRating.SAFE, ContentRating.ADULT), 1)
			settings.isNsfwContentDisabled = true
			assertTrue(helper(query, SearchKind.SIMPLE) == null)
			assertEquals(1, calls())
		} finally {
			settings.isNsfwContentDisabled = previousPolicy
			fixturePrefs.edit().clear().commit()
			// Retire this fixture's source before the existing cleanup removes its runtime files.
			if (owningManager.getAvailableSources().any { it.sourceKey == "FIXTURE" }) {
				owningManager.setSourceEnabled("FIXTURE", false)
			}
		}
	}

	private fun runtimeFixture(): File {
		val runtimeApkPath = InstrumentationRegistry.getArguments().getString(ARG_RUNTIME_FIXTURE_APK)
			requireNotNull(runtimeApkPath) { "Missing instrumentation argument: $ARG_RUNTIME_FIXTURE_APK" }
		return File(runtimeApkPath).also {
			assertTrue("The separately installed runtime fixture APK must be readable", it.isFile)
		}
	}

	private fun fixtureManifest(file: File, sourceCount: Int = 1) = KotatsuRuntimePackManifest(
		protocolVersion = KotatsuRuntimePackContract.PROTOCOL_VERSION,
		packVersion = "android-runtime-fixture",
		upstreamRevision = "dc223c3d8098415b29cf1acfedc401a88d01c9fe",
		sourceCount = sourceCount,
		sha256 = sha256(file),
		downloadUrl = "https://example.invalid/kotatsu-runtime-fixture.apk",
	)

	private fun sha256(file: File): String {
		val digest = MessageDigest.getInstance("SHA-256")
		FileInputStream(file).use { input ->
			val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
			while (true) {
				val count = input.read(buffer)
				if (count <= 0) break
				digest.update(buffer, 0, count)
			}
		}
		return digest.digest().joinToString("") { "%02x".format(it) }
	}

	companion object {
		private const val ARG_RUNTIME_FIXTURE_APK = "runtimeFixtureApk"
	}
}
