package org.koitharu.kotatsu.settings

import android.app.Activity
import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration as DeviceConfiguration
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import androidx.appcompat.widget.AppCompatEditText
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import eu.kanade.tachiyomi.source.CatalogueSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.MihonRestoreTarget
import org.koitharu.kotatsu.backup.local.ui.restore.RestoreDialogFragment
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.PrivateFavouritesThemePreset
import org.koitharu.kotatsu.core.ui.MiyorarePrivateFavouritesHeaderDrawable
import org.koitharu.kotatsu.core.ui.isPrivateFavouritesHost
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.putAll
import org.koitharu.kotatsu.explore.ui.ExploreFragment
import org.koitharu.kotatsu.explore.ui.ExploreGridSpanSizeLookup
import org.koitharu.kotatsu.explore.ui.adapter.ExploreAdapter
import org.koitharu.kotatsu.explore.ui.adapter.ExploreSourceFiltersItem
import org.koitharu.kotatsu.explore.ui.adapter.ExploreSourceLanguageHeaderPayload
import org.koitharu.kotatsu.explore.ui.model.MangaSourceItem
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.favourites.ui.PrivateWorkspaceFragment
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.main.ui.protect.ProtectActivity
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.scrobbling.discord.DiscordPrivateBehaviour
import org.koitharu.kotatsu.settings.search.SettingsSearchHelper
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Provider

/** Actual hosts, synthetic test-session state only. Never relax window capture to collect evidence. */
@HiltAndroidTest
class PrivateSanctuaryHostRuntimeTest {
	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	private val securityDir = File(context.cacheDir, "private-host-${System.nanoTime()}")
	private val isolated = object : ContextWrapper(context) {
		override fun getNoBackupFilesDir() = securityDir
	}
	@BindValue @JvmField val security = PrivateFavouritesSecurityStore(isolated)
	@Inject lateinit var session: PrivateFavouritesSession
	@Inject lateinit var settings: AppSettings
	@Inject @BaseHttpClient lateinit var baseHttpClient: Provider<OkHttpClient>

	private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
	private val context get() = instrumentation.targetContext

	@After fun cleanUp() {
		instrumentation.runOnMainSync { ProcessLifecycleOwner.get().lifecycle.removeObserver(session) }
		securityDir.deleteRecursively()
	}

	@Before
	fun setUp() {
		if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
		instrumentation.runOnMainSync {
			hilt.inject()
		}
		runBlocking { withContext(Dispatchers.IO) { baseHttpClient.get() } }
	}

	@Test
	fun settingsHeaderDoesNotLeakAcrossDestinationsOrFollowNormal() = withPrivateFixture {
		val intent = Intent(context, FavouritesActivity::class.java)
			.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
		ActivityScenario.launch<FavouritesActivity>(intent).use { scenario ->
			awaitWorkspace(scenario, settings = false, fade = false)
			navigate(scenario, R.id.private_nav_settings)
			awaitWorkspace(scenario, settings = true, fade = true)
			scenario.onActivity {
				selectTheme(PrivateFavouritesThemePreset.AMBER)
				it.findViewById<BottomNavigationView>(R.id.private_workspace_navigation).selectedItemId = R.id.private_nav_explore
			}
			awaitWorkspace(scenario, settings = false, fade = false)
			navigate(scenario, R.id.private_nav_history)
			awaitWorkspace(scenario, settings = false, fade = false)
			navigate(scenario, R.id.private_nav_settings)
			awaitWorkspace(scenario, settings = true, fade = true)
			scenario.onActivity { selectTheme(PrivateFavouritesThemePreset.FOLLOW_NORMAL) }
			awaitWorkspace(scenario, settings = true, fade = false)
			scenario.onActivity { selectTheme(PrivateFavouritesThemePreset.SAKURA) }
			awaitWorkspace(scenario, settings = true, fade = true)
			scenario.recreate()
			awaitWorkspace(scenario, settings = true, fade = true)
			scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
			await {
				var landscape = false
				scenario.onActivity { landscape = it.resources.configuration.orientation == DeviceConfiguration.ORIENTATION_LANDSCAPE }
				landscape
			}
			awaitWorkspace(scenario, settings = true, fade = true)
			scenario.onActivity { selectTheme(PrivateFavouritesThemePreset.CYAN) }
			awaitWorkspace(scenario, settings = true, fade = true)
			compose.onNodeWithText(context.getString(R.string.private_favourites_security)).assertHasClickAction()
			scenario.onActivity {
				assertTrue(session.isUnlocked.value)
				assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
				it.onBackPressedDispatcher.onBackPressed()
			}
			awaitWorkspace(scenario, settings = false, fade = false)
		}
	}

	@Test
	fun privateExploreSearchOpensFromMenuFiltersSourcesAndClearsOnBack() = withPrivateFixture {
		val workspace = Intent(context, FavouritesActivity::class.java)
			.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
		fun source(number: Long, title: String, language: String): MangaSourceItem {
			val extension = MihonMangaSource(object : CatalogueSource {
				override val id = number
				override val name = title
				override val lang = language
			}, "fixture.explore")
			return MangaSourceItem(MangaSourceInfo(extension, true, false), ListMode.GRID)
		}
		val rows = listOf(source(901, "Maple", "id"), source(902, "Maple", "en"), source(903, "Birch", "en"))
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
			prefs.edit().putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
				.putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#D62232")
				.putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
				.putString(MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME, PrivateFavouritesThemePreset.FOLLOW_NORMAL.name)
				.commit()
			ActivityScenario.launch<FavouritesActivity>(workspace).use { scenario ->
				navigate(scenario, R.id.private_nav_explore)
				awaitWorkspace(scenario, settings = false, fade = false)
				fun FavouritesActivity.input() = (window.decorView as ViewGroup).descendants
					.filterIsInstance<AppCompatEditText>().singleOrNull { it.isShown && it.hint.toString() == getString(R.string.explore_search_sources) }
				fun until(predicate: (FavouritesActivity) -> Boolean) = await {
					var ready = false
					scenario.onActivity { ready = predicate(it) }
					ready
				}
				until { it.findViewById<MaterialToolbar>(R.id.toolbar).menu.findItem(R.id.action_source_search)?.isVisible == true }
				lateinit var adapter: ExploreAdapter
				scenario.onActivity {
					val menu = it.findViewById<MaterialToolbar>(R.id.toolbar).menu
					assertTrue(menu.performIdentifierAction(R.id.action_source_search, 0))
				}
				instrumentation.waitForIdleSync()
				scenario.onActivity {
					val field = checkNotNull(it.input()) { "Private Explore consumed Search sources without opening an input" }
					val palette = checkNotNull(it.miyorareViewPaletteFromPreferences())
					assertEquals(preset, palette.preset)
					assertEquals(palette.onSurface, field.currentTextColor)
					assertEquals(palette.onSurfaceVariant, field.currentHintTextColor)
					assertEquals(androidx.core.graphics.ColorUtils.setAlphaComponent(palette.primary, 56), field.highlightColor)
					assertFalse(field.isSaveEnabled)
					val host = it.supportFragmentManager.findFragmentById(R.id.container) as PrivateWorkspaceFragment
					val explore = host.childFragmentManager.primaryNavigationFragment as ExploreFragment
					val pager = explore.requireView().findViewById<ViewPager2>(R.id.pager)
					val page = (pager.getChildAt(0) as RecyclerView).findViewHolderForAdapterPosition(pager.currentItem)
					val list = checkNotNull(page).itemView.findViewById<RecyclerView>(R.id.recyclerView)
					// Keep the real page and filtering code, but isolate the fixture from live source discovery.
					adapter = ExploreAdapter(explore, explore, { _, _ -> }, {})
					list.adapter = adapter
					(list.layoutManager as? GridLayoutManager)?.let { grid ->
						grid.spanSizeLookup = ExploreGridSpanSizeLookup(adapter, grid)
					}
					adapter.submitSourceItems(rows)
				}
				fun visible() = adapter.items.filterIsInstance<MangaSourceItem>()
				fun groups() = adapter.items.filterIsInstance<ListHeader>()
					.mapNotNull { it.payload as? ExploreSourceLanguageHeaderPayload }
				fun searching() = adapter.items.filterIsInstance<ExploreSourceFiltersItem>().single().searching
				// Only the preferred language starts expanded. Search reveals matches in both groups.
				until { groups().sumOf { group -> group.sourceCount } == rows.size }
				lateinit var originalGroups: List<ExploreSourceLanguageHeaderPayload>
				lateinit var originalRows: List<MangaSourceItem>
				scenario.onActivity { activity ->
					originalGroups = groups()
					originalRows = visible()
					assertEquals(2, originalGroups.size)
					assertEquals(1, originalGroups.count { it.expanded })
					checkNotNull(activity.input()).setText("  mApLe ")
				}
				until { visible().toSet() == rows.take(2).toSet() }
				scenario.onActivity { checkNotNull(it.input()).setText("missing") }
				until { visible().isEmpty() && adapter.items.any { row -> row is EmptyState } }
				scenario.onActivity {
					val row = checkNotNull(it.input()).parent as ViewGroup
					row.descendants.single { child -> child.contentDescription == context.getString(R.string.clear) }.performClick()
					assertTrue(checkNotNull(it.input()).text.isNullOrEmpty())
				}
				until { !searching() && groups() == originalGroups && visible() == originalRows }
				scenario.onActivity { checkNotNull(it.input()).setText("Birch") }
				until { visible() == rows.takeLast(1) }
				scenario.onActivity {
					assertTrue(searching())
					it.onBackPressedDispatcher.onBackPressed()
					assertTrue(it.input() == null)
					assertEquals(R.id.private_nav_explore, it.findViewById<BottomNavigationView>(R.id.private_workspace_navigation).selectedItemId)
				}
				until { !searching() && groups() == originalGroups && visible() == originalRows }
			}
		}
	}

	@Test
	fun downloadDetailsStayInPrivateAndReuseTheOriginalPreference() = withPrivateFixture {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val key = "private_download_notification_details"
		assertEquals(key, AppSettings.KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS)
		val old = prefs.all[key] as? Boolean
		val title = context.getString(R.string.private_download_notification_details)
		val summary = context.getString(R.string.private_download_notification_details_summary)
		for (modern in listOf(false, true)) {
			val index = SettingsSearchHelper(context).inflatePreferences(normalModern = modern)
			assertTrue(index.any { it.key == AppSettings.KEY_DOWNLOADS_FORMAT })
			assertFalse(index.any { it.key == key || it.title == title || it.searchText.contains(summary) })
		}
		val downloads = Intent(context, SettingsActivity::class.java).setAction(AppRouter.ACTION_MANAGE_DOWNLOADS)
		ActivityScenario.launch<SettingsActivity>(downloads).use {
			compose.onNodeWithText(context.getString(R.string.preferred_download_format)).assertExists()
			compose.onNodeWithText(title).assertDoesNotExist()
			compose.onNodeWithText(summary).assertDoesNotExist()
		}
		val workspace = Intent(context, FavouritesActivity::class.java)
			.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
		fun seed(value: Boolean?) {
			check(prefs.edit().apply { if (value == null) remove(key) else putBoolean(key, value) }.commit())
		}
		try {
			for (legacy in listOf(null, true, false)) {
				seed(legacy)
				ActivityScenario.launch<FavouritesActivity>(workspace).use { scenario ->
					navigate(scenario, R.id.private_nav_settings)
					awaitWorkspace(scenario, settings = true, fade = true)
					compose.onNodeWithText(summary).assertExists()
					assertEquals(legacy, prefs.all[key])
					compose.onNodeWithText(title).performScrollTo().performClick()
					assertEquals(legacy != true, prefs.all[key])
					compose.onNodeWithText(title).performClick()
					assertEquals(legacy == true, prefs.all[key])
				}
			}
		} finally {
			seed(old)
		}
	}

	@Test
	fun discordStatusStaysInPrivateWithoutEnablingSharing() = withPrivateFixture {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val key = "discord_private_behaviour"
		assertEquals(key, AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR)
		val keys = setOf(key, AppSettings.KEY_DISCORD_RPC)
		val old = prefs.all.filterKeys { it in keys }
		val title = context.getString(R.string.discord_private_behaviour)
		val summary = context.getString(R.string.discord_private_behaviour_summary)
		for (modern in listOf(false, true)) {
			val index = SettingsSearchHelper(context).inflatePreferences(normalModern = modern)
			assertTrue(index.any { it.key == AppSettings.KEY_DISCORD_SCHEDULE_ENABLED })
			assertFalse(index.any { it.key == key || it.title == title || it.searchText.contains(summary) })
		}
		try {
			check(prefs.edit().putBoolean(AppSettings.KEY_DISCORD_RPC, false).remove(key).commit())
			val general = Intent(context, SettingsActivity::class.java).setAction(AppRouter.ACTION_MANAGE_DISCORD)
			ActivityScenario.launch<SettingsActivity>(general).use {
				compose.onNodeWithText(context.getString(R.string.discord_privacy)).performScrollTo().performClick()
				compose.onNodeWithText(context.getString(R.string.discord_hidden_sources)).assertExists()
				compose.onNodeWithText(context.getString(R.string.discord_schedule)).assertExists()
				compose.onNodeWithText(title).assertDoesNotExist()
				compose.onNodeWithText(summary).assertDoesNotExist()
				assertFalse(prefs.contains(key))
			}
			val workspace = Intent(context, FavouritesActivity::class.java)
				.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
			ActivityScenario.launch<FavouritesActivity>(workspace).use { scenario ->
				navigate(scenario, R.id.private_nav_settings)
				awaitWorkspace(scenario, settings = true, fade = true)
				compose.onNodeWithText(summary).assertExists()
				for (legacy in listOf(null, "GENERIC", "EMPTY", "unknown", 7)) {
					check(prefs.edit().apply { remove(key); putAll(mapOf(key to legacy)) }.commit())
					compose.waitForIdle()
					val generic = legacy == null || legacy == "GENERIC"
					assertEquals(legacy, prefs.all[key])
					assertEquals(generic, settings.discordPresenceOptions().privateBehaviour == DiscordPrivateBehaviour.GENERIC)
					compose.onNodeWithText(title).performScrollTo().performClick()
					assertEquals(if (generic) "EMPTY" else "GENERIC", prefs.all[key])
					compose.onNodeWithText(title).performClick()
					assertEquals(if (generic) "GENERIC" else "EMPTY", prefs.all[key])
					assertFalse(settings.isDiscordRpcEnabled)
				}
			}
		} finally {
			check(prefs.edit().apply { keys.forEach { remove(it) }; putAll(old) }.commit())
		}
	}

	@Test
	fun importDialogUsesActiveColorsAndOnlyDispatchesTheChosenDestination() = withPrivateFixture {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val accents = mutableSetOf<Int>()
		for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
			check(prefs.edit().putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
				.putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#D62232")
				.putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
				.commit())
			ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
				val choices = mutableListOf<MihonRestoreTarget>()
				fun color(id: Int): Int {
					val layouts = mutableListOf<TextLayoutResult>()
					compose.onNodeWithText(context.getString(id), useUnmergedTree = true)
						.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
					return layouts.single().layoutInput.style.color.toArgb()
				}
				for (id in listOf(android.R.string.cancel, R.string.mihon_restore_target_private, R.string.mihon_restore_target_normal)) {
					scenario.onActivity { activity -> showMihonRestoreTargetDialog(activity) { choices.add(it) } }
					val message = color(R.string.mihon_restore_target_settings)
					val accent = color(android.R.string.cancel)
					scenario.onActivity {
						val palette = checkNotNull(it.miyorareViewPaletteFromPreferences())
						assertEquals(preset, palette.preset)
						assertEquals(palette.onSurfaceVariant, message)
						assertEquals(palette.primary, accent)
					}
					accents.add(accent)
					compose.onNodeWithText(context.getString(id)).performClick()
					compose.onNodeWithText(context.getString(R.string.mihon_restore_target_settings)).assertDoesNotExist()
					when (id) {
						android.R.string.cancel -> assertTrue(choices.isEmpty())
						R.string.mihon_restore_target_private -> assertEquals(listOf(MihonRestoreTarget.PRIVATE), choices)
						else -> assertEquals(listOf(MihonRestoreTarget.PRIVATE, MihonRestoreTarget.NORMAL), choices)
					}
				}
			}
		}
		assertEquals(2, accents.size)
	}

	@Test
	fun generalSettingsRejectsLegacyActionAndStaleSearchResultsEvenWhenUnlocked() = withPrivateFixture {
		val index = SettingsSearchHelper(context).inflatePreferences()
		assertFalse(index.any { it.titleRes == R.string.feed_review_title || it.title == context.getString(R.string.feed_review_title) })
		assertTrue(index.any { it.fragmentClass == PrivacySecuritySettingsFragment::class.java })
		assertFalse(index.any { it.key == "private_favourites" || it.fragmentClass == PrivateFavouritesSettingsFragment::class.java })
		for (locked in listOf(true, false)) {
			if (locked) session.lock() else session.unlock()
			val legacyAction = "${context.packageName}.action.MANAGE_PRIVATE_FAVOURITES"
			val intent = Intent(context, SettingsActivity::class.java).setAction(legacyAction)
			ActivityScenario.launch<SettingsActivity>(intent).use { scenario ->
				scenario.onActivity {
					assertEquals(legacyAction, it.intent.action)
					assertFalse(it.isPrivateFavouritesHost())
					val fm = it.supportFragmentManager
					assertFalse(fm.fragments.any { f -> f is PrivateFavouritesSettingsFragment })
					it.openFragment(PrivacySecuritySettingsFragment::class.java, null, true)
					fm.executePendingTransactions()
					for (fromRoot in listOf(true, false)) {
						it.openFragment(PrivateFavouritesSettingsFragment::class.java, null, fromRoot)
						fm.executePendingTransactions()
						assertTrue(fm.findFragmentById(R.id.container) is PrivacySecuritySettingsFragment)
						assertFalse(fm.findFragmentById(R.id.container_master) is PrivateFavouritesSettingsFragment)
					}
				}
				scenario.recreate()
				scenario.onActivity {
					val config = it.resources.configuration
					if (config.screenWidthDp >= 840 ||
						(config.screenWidthDp >= 600 && config.orientation == DeviceConfiguration.ORIENTATION_LANDSCAPE)
					) {
						assertTrue(it.supportFragmentManager.findFragmentById(R.id.container_master) is RootSettingsFragment)
					}
				}
				compose.onNodeWithText(context.getString(R.string.screenshots_policy)).assertExists()
				compose.onNodeWithText(context.getString(R.string.private_favourites)).assertDoesNotExist()
				compose.onNodeWithText(context.getString(R.string.private_favourites_security)).assertDoesNotExist()
				compose.onNodeWithText(context.getString(R.string.feed_review_title)).assertDoesNotExist()
				compose.onNodeWithText(context.getString(R.string.feed_review_summary)).assertDoesNotExist()
				assertEquals(!locked, session.isUnlocked.value)
			}
		}
	}

	@Test
	fun viewIntentAndRestoredFragmentCannotRenderPrivateValues() = withPrivateFixture {
		val intent = Intent(context, SettingsActivity::class.java)
			.setAction(Intent.ACTION_VIEW).setData(Uri.parse("miyorare://private_favourites"))
		ActivityScenario.launch<SettingsActivity>(intent).use { scenario ->
			scenario.onActivity {
				val fm = it.supportFragmentManager
				assertFalse(fm.fragments.any { f -> f is PrivateFavouritesSettingsFragment })
				// Bypass the router, as FragmentManager does when restoring an old back stack.
				val stale = PrivateFavouritesSettingsFragment()
				fm.beginTransaction().replace(R.id.container, stale).commitNow()
				assertTrue(stale.view == null)
			}
			await { scenario.state == Lifecycle.State.DESTROYED }
		}
	}

	@Test
	fun firstSetupAndCancelledPinLeaveManagementClosedUntilUnlock() = withPrivateFixture {
		security.protection = PrivateFavouritesProtection.PIN
		session.lock()
		val intent = Intent(context, ProtectActivity::class.java)
			.putExtra(ProtectActivity.EXTRA_PRIVATE_FAVOURITES, true)
			.putExtra(ProtectActivity.EXTRA_OPEN_PRIVATE_ON_SUCCESS, false)
		assertFalse(security.isConfigured)
		val pin = kotlin.random.Random.nextInt(100000, 1000000).toString()
		ActivityScenario.launch<ProtectActivity>(intent).use { scenario ->
			compose.onNodeWithText(context.getString(R.string.create_pin)).assertExists()
			compose.onNodeWithText(context.getString(R.string.private_favourites_security)).assertDoesNotExist()
			assertFalse(session.isUnlocked.value)
			// The unlock field in the activity behind the setup dialog must stay untouched.
			fun enterPin(title: Int, button: Int) {
				val setup = hasAnyAncestor(hasAnyDescendant(hasText(context.getString(title))))
				compose.onNode(hasSetTextAction() and setup).performTextInput(pin)
				compose.onNodeWithText(context.getString(button)).performClick()
			}
			enterPin(R.string.create_pin, R.string.next)
			enterPin(R.string.confirm_pin, R.string.confirm)
			await { scenario.state == Lifecycle.State.DESTROYED }
			assertTrue(security.isConfigured && session.isUnlocked.value)
		}
		session.lock()
		ActivityScenario.launch<ProtectActivity>(intent).use { scenario ->
			compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
			await { scenario.state == Lifecycle.State.DESTROYED }
			assertFalse(session.isUnlocked.value)
		}
		ActivityScenario.launch<ProtectActivity>(intent).use { scenario ->
			compose.onNode(hasSetTextAction()).performTextInput(pin)
			compose.onNodeWithText(context.getString(R.string.unlock_app)).performClick()
			await { scenario.state == Lifecycle.State.DESTROYED }
			assertTrue(session.isUnlocked.value)
		}
		val workspace = Intent(context, FavouritesActivity::class.java)
			.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
		ActivityScenario.launch<FavouritesActivity>(workspace).use { scenario ->
			navigate(scenario, R.id.private_nav_settings)
			awaitWorkspace(scenario, settings = true, fade = true)
			compose.onNodeWithText(context.getString(R.string.private_favourites_security)).assertHasClickAction()
			compose.onNodeWithText(context.getString(R.string.private_favourites_allow_screenshots)).performScrollTo().performClick()
			scenario.onActivity {
				// A new process has the persisted mode but no in-memory grant.
				val fresh = PrivateFavouritesSession(PrivateFavouritesSecurityStore(isolated))
				try {
					assertFalse(fresh.Access().isValid())
				} finally {
					ProcessLifecycleOwner.get().lifecycle.removeObserver(fresh)
				}
				session.lock()
			}
			await { scenario.state == Lifecycle.State.DESTROYED }
			assertFalse(session.isUnlocked.value)
			assertFalse(security.allowPrivateScreenshots)
		}
	}

	@Test
	fun lockAndUnlockCannotReviveAnyPendingSecurityChange() {
		security.protection = PrivateFavouritesProtection.BIOMETRIC
		session.lock()
		val denied = session.Access()
		val priorPrompt = session.Challenge()
		session.unlock()
		assertFalse(priorPrompt.isCurrent())
		assertFalse(security.Change(denied).backup(true))
		val access = session.Access()
		val pending = security.Change(access)
		val challenge = session.Challenge()
		assertTrue(pending.isValid())
		session.lock()
		session.unlock()
		assertFalse(challenge.isCurrent())
		assertFalse(pending.protection(PrivateFavouritesProtection.PIN, "123456"))
		assertFalse(pending.protection(PrivateFavouritesProtection.NONE))
		assertFalse(pending.screenshots(true))
		assertFalse(pending.backup(true))
		assertFalse(pending.disable(keepPrivate = true))
		assertFalse(pending.disable(keepPrivate = false))
		val persisted = PrivateFavouritesSecurityStore(isolated)
		assertEquals(PrivateFavouritesProtection.BIOMETRIC, persisted.protection)
		assertFalse(persisted.hasPin)
		assertFalse(persisted.allowPrivateScreenshots)
		assertFalse(persisted.privateScreenshotWarningAcknowledged)
		assertFalse(persisted.includePrivateInBackup)
	}

	@Test
	fun changedMethodOrPinInvalidatesEarlierDialogsAndFirstSetup() {
		val firstSetup = session.Challenge()
		assertTrue(security.setupPin(PrivateFavouritesProtection.PIN, "123456", firstSetup::isCurrent))
		assertFalse(firstSetup.isCurrent())
		assertFalse(security.setupPin(PrivateFavouritesProtection.PIN, "987654") { true })
		session.unlock()
		val access = session.Access()
		val pending = security.Change(access)
		val challenge = session.Challenge()
		assertTrue(security.Change(access).protection(PrivateFavouritesProtection.PIN, "654321"))
		assertFalse(challenge.isCurrent())
		assertFalse(pending.disable(keepPrivate = false))
		assertTrue(PrivateFavouritesSecurityStore(isolated).verifyPin("654321"))
		assertFalse(security.verifyPin("123456"))
		val backup = security.Change(access)
		assertTrue(security.Change(access).protection(PrivateFavouritesProtection.NONE))
		assertTrue(security.hasPin)
		assertTrue(security.Change(access).protection(PrivateFavouritesProtection.BIOMETRIC))
		assertFalse(security.hasPin)
		assertFalse(backup.backup(true))
		assertFalse(security.includePrivateInBackup)
	}

	@Test
	fun pinCommitRechecksAfterDerivationAndDoesNotWriteOnRevocation() {
		security.protection = PrivateFavouritesProtection.BIOMETRIC
		session.unlock()
		val access = session.Access()
		var checks = 0
		val pending = security.Change(access) {
			if (++checks == 3) session.lock()
			true
		}
		assertFalse(pending.protection(PrivateFavouritesProtection.BIOMETRIC_PIN, "123456"))
		assertFalse(session.isUnlocked.value)
		val persisted = PrivateFavouritesSecurityStore(isolated)
		assertFalse(persisted.hasPin)
		assertEquals(PrivateFavouritesProtection.BIOMETRIC, persisted.protection)
	}

	@Test
	fun noneRequiresLiveActionsAndKeepPreservesExplicitBackupChoice() {
		security.protection = PrivateFavouritesProtection.NONE
		session.unlock()
		val access = session.Access()
		val backup = security.Change(access)
		assertTrue(backup.backup(true))
		assertFalse(backup.backup(false))
		assertTrue(security.Change(access).screenshots(true))
		assertTrue(security.privateScreenshotWarningAcknowledged)
		assertTrue(security.Change(access).screenshots(false))
		assertTrue(security.Change(access).disable(keepPrivate = true))
		assertTrue(security.includePrivateInBackup)
		assertTrue(security.allowPrivateScreenshots)
		assertFalse(security.privateScreenshotWarningAcknowledged)
		assertTrue(security.Change(access).backup(false))
		assertTrue(security.Change(access).disable(keepPrivate = true))
		assertFalse(PrivateFavouritesSecurityStore(isolated).includePrivateInBackup)
	}

	@Test
	fun feedReviewRequiresFreshPinAndClosesOnRevocation() = withPrivateFixture {
		val pin = kotlin.random.Random.nextInt(100000, 1000000).toString()
		assertTrue(security.Change(session.Access()).protection(PrivateFavouritesProtection.PIN, pin))
		val workspace = Intent(context, FavouritesActivity::class.java)
			.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
		ActivityScenario.launch<FavouritesActivity>(workspace).use { scenario ->
			navigate(scenario, R.id.private_nav_settings)
			awaitWorkspace(scenario, settings = true, fade = true)
			val title = context.getString(R.string.feed_review_title)
			val close = context.getString(R.string.feed_review_close)
			val unlock = context.getString(R.string.unlock_app)
			compose.onNodeWithText(title).performScrollTo().performClick()
			compose.onNodeWithText(close).assertDoesNotExist()
			compose.onNode(hasSetTextAction()).performTextInput("000000")
			compose.onNodeWithText(unlock).performClick()
			compose.waitUntil(15_000) { compose.onAllNodes(hasText(context.getString(R.string.wrong_pin))).fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithText(close).assertDoesNotExist()
			compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
			compose.onNodeWithText(title).performScrollTo().performClick()
			compose.onNode(hasSetTextAction()).performTextInput(pin)
			compose.onNodeWithText(unlock).performClick()
			compose.waitUntil(15_000) { compose.onAllNodes(hasText(close)).fetchSemanticsNodes().isNotEmpty() }
			scenario.onActivity { security.allowPrivateScreenshots = false }
			compose.onNodeWithText(close).assertDoesNotExist()
			compose.onNodeWithText(title).performScrollTo().performClick()
			compose.onNodeWithText(unlock).assertExists()
			scenario.onActivity { session.lock(); session.unlock() }
			await { scenario.state == Lifecycle.State.DESTROYED }
		}
	}

	@Test
	fun mixedZipOffersPrivateRestoreOnlyInTheLiveWorkspace() = withPrivateFixture {
		val archive = File.createTempFile("mixed_", ".zip", context.cacheDir)
		val uri = Uri.fromFile(archive)
		val monitor = object : Instrumentation.ActivityMonitor() {
			override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
				if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
				return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
			}
		}
		instrumentation.addMonitor(monitor)
		try {
			ZipOutputStream(archive.outputStream()).use { out ->
				fun entry(name: String, data: String) {
					out.putNextEntry(ZipEntry(name))
					out.write(data.encodeToByteArray())
					out.closeEntry()
				}
				entry("index", """[{"app_id":"org.noirero.miyorare","app_version":1,"created_at":1}]""")
				entry("miyorare_metadata", "1")
				entry("history", "[]")
				entry("private_favourites", """{"categories":[],"favourites":[]}""")
			}
			val title = context.getString(R.string.private_favourites_restore)
			val prompt = context.getString(R.string.private_zip_confirm)
			fun waitFor(text: String) {
				compose.waitUntil(5000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
			}
			ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
				scenario.onActivity { RestoreDialogFragment.show(it.supportFragmentManager, uri) }
				waitFor(context.getString(R.string.backup_include_source_settings))
				compose.onNodeWithText(title).assertDoesNotExist()
				compose.onNodeWithText(context.getString(R.string.private_favourites_restore_summary)).assertDoesNotExist()
				compose.onNodeWithText(context.getString(R.string.private_zip_progress_titles, 0)).assertDoesNotExist()
			}
			val workspace = Intent(context, FavouritesActivity::class.java)
				.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
			ActivityScenario.launch<FavouritesActivity>(workspace).use { scenario ->
				navigate(scenario, R.id.private_nav_settings)
				awaitWorkspace(scenario, settings = true, fade = true)
				fun choose() {
					compose.onNodeWithText(title).performScrollTo().performClick()
					waitFor(prompt)
				}
				choose()
				compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
				compose.onNodeWithText(prompt).assertDoesNotExist()
				choose()
				compose.onNodeWithText(context.getString(R.string.restore_backup)).performClick()
				waitFor(context.getString(R.string.restore_report_completed))
				compose.onNodeWithText(context.getString(R.string.private_zip_progress_categories, 0)).assertExists()
				compose.onNodeWithText(context.getString(R.string.private_zip_progress_titles, 0)).assertExists()
				compose.onNodeWithText(context.getString(android.R.string.ok)).performClick()
				choose()
				scenario.onActivity { session.lock(); session.unlock() }
				await { scenario.state == Lifecycle.State.DESTROYED }
				assertFalse(security.includePrivateInBackup)
			}
		} finally {
			instrumentation.removeMonitor(monitor)
			archive.delete()
		}
	}

	@Test
	fun privateZipShowsStageAndCountsOnlyInsideThePrivateDialog() = withPrivateFixture {
		val pipe = ParcelFileDescriptor.createPipe()
		val read = ParcelFileDescriptor.AutoCloseInputStream(pipe[0])
		val write = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
		val uri = Uri.fromFile(File("/proc/self/fd/${pipe[0].fd}"))
		val monitor = object : Instrumentation.ActivityMonitor() {
			override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
				if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
				return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
			}
		}
		instrumentation.addMonitor(monitor)
		try {
			// Pause inside the favourites array after committing one category.
			val prefix = """{"categories":[{"category_id":1,"created_at":1,"sort_key":1,"title":"HiddenFixture"}],"favourites":["""
			val payload = (prefix.padEnd(8192) + "]}").encodeToByteArray()
			val bytes = ByteArrayOutputStream()
			val split: Int
			ZipOutputStream(bytes).use { zip ->
				zip.putNextEntry(ZipEntry("private_favourites").apply {
					method = ZipEntry.STORED
					size = payload.size.toLong()
					compressedSize = size
					crc = CRC32().apply { update(payload) }.value
				})
				split = bytes.size() + 8192
				zip.write(payload)
			}
			val archive = bytes.toByteArray()
			val categories = context.getString(R.string.private_zip_progress_categories, 1)
			val total = context.getString(R.string.private_zip_progress_total, categories, 1, 100)
			val titles = context.getString(R.string.private_zip_progress_titles, 0)
			val notifications = checkNotNull(context.getSystemService(android.app.NotificationManager::class.java))
			fun waitFor(text: String) {
				compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
			}
			val workspace = Intent(context, FavouritesActivity::class.java)
				.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
			ActivityScenario.launch<FavouritesActivity>(workspace).use { scenario ->
				navigate(scenario, R.id.private_nav_settings)
				awaitWorkspace(scenario, settings = true, fade = true)
				fun start() {
					compose.onNodeWithText(context.getString(R.string.private_favourites_restore)).performScrollTo().performClick()
					waitFor(context.getString(R.string.private_zip_confirm))
					compose.onNodeWithText(context.getString(R.string.restore_backup)).performClick()
					waitFor(context.getString(R.string.private_zip_stage_reading))
					write.write(archive, 0, split)
					waitFor(context.getString(R.string.private_zip_stage_titles))
					compose.onNodeWithText(total).assertExists()
					compose.onNodeWithText(titles).assertExists()
					compose.onNodeWithText("HiddenFixture", substring = true).assertDoesNotExist()
					assertFalse(notifications.activeNotifications.any { notification ->
						val extras = notification.notification.extras
						extras.keySet().any { key ->
							val text = extras.get(key)?.toString().orEmpty()
							text.contains("HiddenFixture") || text.contains(categories) || text.contains(titles)
						}
					})
				}
				fun stopped(reason: Int) {
					waitFor(context.getString(reason) + "\n\n" + context.getString(R.string.restore_report_partial_committed))
					compose.onNodeWithText(total).assertDoesNotExist()
					compose.onNodeWithText(context.getString(android.R.string.ok)).performClick()
				}
				start()
				compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
				stopped(R.string.private_zip_cancelled)
				start()
				scenario.onActivity { security.allowPrivateScreenshots = false }
				stopped(R.string.private_zip_access_expired)
				start()
				write.close()
				stopped(R.string.private_zip_failed)
			}
		} finally {
			instrumentation.removeMonitor(monitor)
			write.close()
			read.close()
		}
	}

	@Test
	fun privateZipStopsWaitingForAStalledDocumentAndCanRetry() = withPrivateFixture {
		val bytes = ByteArrayOutputStream().also { buffer ->
			ZipOutputStream(buffer).use { zip ->
				zip.putNextEntry(ZipEntry("history"))
				zip.write("[]".encodeToByteArray())
				zip.putNextEntry(ZipEntry("private_favourites"))
				zip.write("""{"categories":[],"favourites":[]}""".encodeToByteArray())
			}
		}.toByteArray()
		val archive = File.createTempFile("retry_", ".zip", context.cacheDir)
		val pipe = ParcelFileDescriptor.createPipe()
		val read = ParcelFileDescriptor.AutoCloseInputStream(pipe[0])
		val write = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
		var uri = Uri.fromFile(File("/proc/self/fd/${pipe[0].fd}"))
		val monitor = object : Instrumentation.ActivityMonitor() {
			override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
				if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
				return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
			}
		}
		instrumentation.addMonitor(monitor)
		try {
			archive.writeBytes(bytes)
			// Supply a real ZIP header, but keep the writer open without delivering the rest.
			write.write(bytes, 0, 20)
			assertEquals(20, read.available())
			val workspace = Intent(context, FavouritesActivity::class.java)
				.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
			ActivityScenario.launch<FavouritesActivity>(workspace).use { scenario ->
				navigate(scenario, R.id.private_nav_settings)
				awaitWorkspace(scenario, settings = true, fade = true)
				fun restore() {
					compose.onNodeWithText(context.getString(R.string.private_favourites_restore)).performScrollTo().performClick()
					compose.waitUntil(5000) { compose.onAllNodes(hasText(context.getString(R.string.private_zip_confirm))).fetchSemanticsNodes().isNotEmpty() }
					compose.onNodeWithText(context.getString(R.string.restore_backup)).performClick()
				}
				restore()
				await { read.available() == 0 }
				compose.onNodeWithText(context.getString(R.string.private_zip_stage_reading)).assertExists()
				val ok = context.getString(android.R.string.ok)
				compose.waitUntil("Stalled ZIP read must leave loading while the writer is still open", 40_000) {
					compose.onAllNodes(hasText(ok)).fetchSemanticsNodes().isNotEmpty()
				}
				compose.onNodeWithText(context.getString(R.string.private_zip_timeout)).assertExists()
				compose.onNodeWithText(context.getString(R.string.restore_report_completed)).assertDoesNotExist()
				compose.onNodeWithText(ok).performClick()
				uri = Uri.fromFile(archive)
				restore()
				compose.waitUntil(5000) { compose.onAllNodes(hasText(context.getString(R.string.restore_report_completed))).fetchSemanticsNodes().isNotEmpty() }
			}
		} finally {
			instrumentation.removeMonitor(monitor)
			write.close()
			read.close()
			archive.delete()
		}
	}

	@Test
	fun staleBackupConfirmationCannotEnableBackupInANewSession() = withPrivateFixture {
		val workspace = Intent(context, FavouritesActivity::class.java)
			.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
		ActivityScenario.launch<FavouritesActivity>(workspace).use { scenario ->
			navigate(scenario, R.id.private_nav_settings)
			awaitWorkspace(scenario, settings = true, fade = true)
			compose.onNodeWithText(context.getString(R.string.private_favourites_include_backup)).performScrollTo().performClick()
			scenario.onActivity {
				session.lock()
				session.unlock()
			}
			await { scenario.state == Lifecycle.State.DESTROYED }
			assertFalse(PrivateFavouritesSecurityStore(isolated).includePrivateInBackup)
		}
	}

	@Test
	fun followNormalUsesActiveCustomRedAndEmeraldInPrivateSettings() = withPrivateFixture {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val colors = mutableSetOf<Int>()
		for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
			prefs.edit().putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
				.putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#D62232")
				.putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
				.putString(MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME, PrivateFavouritesThemePreset.FOLLOW_NORMAL.name)
				.commit()
			val intent = Intent(context, FavouritesActivity::class.java)
				.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
			ActivityScenario.launch<FavouritesActivity>(intent).use { scenario ->
				navigate(scenario, R.id.private_nav_settings)
				awaitWorkspace(scenario, settings = true, fade = false)
				val layouts = mutableListOf<TextLayoutResult>()
				for (id in listOf(R.string.private_download_notification_details_summary, R.string.discord_private_behaviour_summary,
					R.string.private_favourites_restore_summary)) {
					compose.onNodeWithText(context.getString(id), useUnmergedTree = true)
						.performScrollTo().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
				}
				scenario.onActivity {
					val nav = it.findViewById<BottomNavigationView>(R.id.private_workspace_navigation)
					val expected = checkNotNull(it.miyorareViewPaletteFromPreferences()).onSurfaceVariant
					assertEquals(listOf(expected, expected, expected), layouts.map { layout -> layout.layoutInput.style.color.toArgb() })
					val checked = intArrayOf(android.R.attr.state_checked)
					val actual = checkNotNull(nav.itemIconTintList).getColorForState(checked, 0)
					assertEquals(checkNotNull(it.miyorareViewPaletteFromPreferences()).primary, actual)
					colors.add(actual)
				}
			}
		}
		assertEquals(2, colors.size)
	}

	private fun selectTheme(theme: PrivateFavouritesThemePreset) {
		PreferenceManager.getDefaultSharedPreferences(context).edit()
			.putString(MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME, theme.name).apply()
	}

	private fun navigate(scenario: ActivityScenario<FavouritesActivity>, id: Int) {
		scenario.onActivity { it.findViewById<BottomNavigationView>(R.id.private_workspace_navigation).selectedItemId = id }
	}

	private fun awaitWorkspace(scenario: ActivityScenario<FavouritesActivity>, settings: Boolean, fade: Boolean) {
		await {
			var matches = false
			scenario.onActivity {
				val workspace = it.supportFragmentManager.findFragmentById(R.id.container) as? PrivateWorkspaceFragment
				val current = workspace?.childFragmentManager?.primaryNavigationFragment
				val actualFade = (it.appBar.background as? MiyorarePrivateFavouritesHeaderDrawable)?.hasSanctuaryFade == true
				matches = current?.view != null && (current is PrivateFavouritesSettingsFragment) == settings && actualFade == fade
			}
			matches
		}
	}

	private fun await(predicate: () -> Boolean) {
		val deadline = SystemClock.elapsedRealtime() + 15_000
		while (SystemClock.elapsedRealtime() < deadline) {
			instrumentation.waitForIdleSync()
			if (predicate()) return
			SystemClock.sleep(50)
		}
		assertTrue("Expected active destination and header state were not reached", predicate())
	}

	private fun withPrivateFixture(block: () -> Unit) {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val keys = listOf(
			MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME,
			MiyorareAppearance.KEY_THEME_PRESET, MiyorareAppearance.KEY_CUSTOM_ACCENT,
			MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
		)
		val old = keys.associateWith { prefs.getString(it, null) }
		val oldProtection = security.protection
		val oldScreenshots = security.allowPrivateScreenshots
		val oldUnlocked = session.isUnlocked.value
		val trace = ConcurrentLinkedQueue<String>()
		val observerScope = CoroutineScope(Dispatchers.Main.immediate + Job())
		fun record(event: String) {
			val entry = "${SystemClock.elapsedRealtime()} $event unlocked=${session.isUnlocked.value}"
			trace.add(entry)
			Log.i("PrivateHostDiagnostic", entry)
		}
		val observer = LifecycleEventObserver { _, event -> record("process:$event") }
		instrumentation.runOnMainSync {
			ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
			observerScope.launch { session.isUnlocked.collect { record("session:$it") } }
		}
		try {
			security.protection = PrivateFavouritesProtection.BIOMETRIC
			security.allowPrivateScreenshots = false
			session.unlock()
			prefs.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
				.putString(MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME, PrivateFavouritesThemePreset.MIYORARE.name).commit()
			record("fixture before host launch")
			block()
			record("host block completed")
		} catch (failure: Throwable) {
			record("host block failed:${failure.javaClass.simpleName}")
			throw AssertionError("Private host lifecycle diagnostic: ${trace.joinToString(" | ")}", failure)
		} finally {
			observerScope.cancel()
			instrumentation.runOnMainSync { ProcessLifecycleOwner.get().lifecycle.removeObserver(observer) }
			prefs.edit().apply { old.forEach { (key, value) -> if (value == null) remove(key) else putString(key, value) } }.commit()
			security.protection = oldProtection
			security.allowPrivateScreenshots = oldScreenshots
			if (oldUnlocked) session.unlock() else session.lock()
		}
	}
}
