package org.koitharu.kotatsu.tsuki

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.tsuki.model.TsukiPluginProvider
import org.koitharu.kotatsu.tsuki.model.TsukiSourceIdentity
import java.io.File
import javax.inject.Inject

/** Exercises the production metadata owner, not parser loading or artifact trust. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class TsukiSearchLifecycleRuntimeTest {
	@get:Rule val hiltRule = HiltAndroidRule(this)
	@Inject lateinit var manager: TsukiPluginManager
	private val provider = TsukiPluginProvider.MIYORARE
	private val pluginId = MiyorareOfficialSourcePacks.GLOBAL_PLUGIN_ID
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val directory get() = File(context.filesDir, "tsuki_plugins/miyorare__$pluginId")
	private var fixtureCreated = false

	@Before
	fun prepare() {
		check(!directory.exists()) { "The synthetic metadata fixture must not overwrite an installed pack" }
		check(directory.mkdirs())
		fixtureCreated = true
		// Metadata-only fixture: no parser call is permitted with these bytes.
		File(directory, "plugin.jar").writeBytes(byteArrayOf(1))
		val sources = JSONArray()
		for (name in listOf("P2_A", "P2_B", "P2_HIDDEN")) {
			sources.put(JSONObject().put("name", name).put("title", name).put("locale", "en").put("contentType", "MANGA"))
		}
		File(directory, "plugin.json").writeText(JSONObject()
			.put("pluginId", pluginId).put("provider", provider.wireName)
			.put("displayName", "P2 synthetic pack").put("version", "test")
			.put("sha256", "fixture-only").put("fileSize", 1).put("lastModified", 0)
			.put("compatibility", "COMPATIBLE").put("state", "ENABLED")
			.put("enabledSources", JSONArray(listOf("P2_A", "P2_B")))
			.put("sources", sources).toString())
		hiltRule.inject()
	}

	@After
	fun cleanup() {
		if (fixtureCreated) {
			if (::manager.isInitialized) manager.remove(provider, pluginId)
			directory.deleteRecursively()
		}
	}

	@Test
	fun sourceAndPluginEligibilityRetireAffectedTicketsWithoutChangingMigrationPolicy() {
		val a = TsukiSourceIdentity(provider, pluginId, "P2_A")
		val b = TsukiSourceIdentity(provider, pluginId, "P2_B")
		val hidden = TsukiSourceIdentity(provider, pluginId, "P2_HIDDEN")
		val oldA = requireNotNull(manager.captureSearchSource(a.storedName, false))
		val oldB = requireNotNull(manager.captureSearchSource(b.storedName, false))
		assertNull(manager.captureSearchSource(hidden.storedName, false))
		val migration = requireNotNull(manager.captureSearchSource(hidden.storedName, true))
		assertFalse(migration.source.isEnabled)

		manager.setSourceEnabled(a, false)
		assertNull(manager.captureSearchSource(a.storedName, false))
		assertFalse(manager.publishIfSearchSourceCurrent(oldA) { fail("Disabled source published") })
		assertSame(oldB, manager.captureSearchSource(b.storedName, false))
		assertSame(migration, manager.captureSearchSource(hidden.storedName, true))

		manager.setSourceEnabled(a, true)
		val freshA = requireNotNull(manager.captureSearchSource(a.storedName, false))
		assertTrue(freshA.generation > oldA.generation)
		assertSame(oldB, manager.captureSearchSource(b.storedName, false))

		manager.setEnabled(provider, pluginId, false)
		assertNull(manager.captureSearchSource(a.storedName, false))
		assertNull(manager.captureSearchSource(hidden.storedName, true))
		assertFalse(manager.isSearchSourceCurrent(oldB))
		assertFalse(manager.isSearchSourceCurrent(migration))
		manager.setEnabled(provider, pluginId, true)
		assertTrue(requireNotNull(manager.captureSearchSource(a.storedName, false)).generation > freshA.generation)

		manager.markSourceBroken(b)
		assertNull(manager.captureSearchSource(b.storedName, true))
		val beforeRemove = requireNotNull(manager.captureSearchSource(a.storedName, false))
		manager.remove(provider, pluginId)
		assertNull(manager.captureSearchSource(a.storedName, false))
		assertFalse(manager.publishIfSearchSourceCurrent(beforeRemove) { fail("Removed plugin published") })
	}
}
