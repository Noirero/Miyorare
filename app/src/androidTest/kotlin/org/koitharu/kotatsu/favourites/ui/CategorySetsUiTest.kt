package org.koitharu.kotatsu.favourites.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.content.res.Configuration as AndroidConfiguration
import androidx.core.view.doOnNextLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import org.koitharu.kotatsu.core.util.ext.findCurrentPagerFragment
import org.koitharu.kotatsu.core.ui.list.fastscroll.FastScrollRecyclerView
import org.koitharu.kotatsu.core.ui.widgets.LoadingIndicatorSwipeRefreshLayout
import android.os.Bundle
import android.view.WindowManager
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import androidx.core.view.descendants
import androidx.preference.PreferenceManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.drawToBitmap
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.work.Configuration
import androidx.work.WorkManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as materialR
import com.google.android.material.search.SearchBar
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.*
import org.junit.Assert.*
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.local.data.model.BackupPrimitive
import org.koitharu.kotatsu.backup.local.data.restoreNormalSettings
import org.koitharu.kotatsu.restoreDefaultNightMode
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewStateStore
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.core.prefs.SurfacePart
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.miyorareThemeColors
import org.koitharu.kotatsu.core.ui.neonGlass
import org.koitharu.kotatsu.favourites.ui.sets.CategorySetsDialog
import org.koitharu.kotatsu.favourites.ui.sets.showCategorySets
import org.koitharu.kotatsu.settings.compose.MiyorareThemePreview
import org.koitharu.kotatsu.core.ui.readableActionText
import org.koitharu.kotatsu.core.ui.surfaceMaterial
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.details.ui.DetailsExpressiveActivity
import org.koitharu.kotatsu.favourites.data.*
import org.koitharu.kotatsu.favourites.domain.*
import org.koitharu.kotatsu.favourites.ui.categories.FavouriteCategoriesActivity
import org.koitharu.kotatsu.favourites.ui.categories.FavouritesCategoriesViewModel
import org.koitharu.kotatsu.favourites.ui.categories.adapter.AllCategoriesListModel
import org.koitharu.kotatsu.favourites.ui.categories.edit.FavouritesCategoryEditActivity
import org.koitharu.kotatsu.favourites.ui.categories.select.FavoriteDialog
import org.koitharu.kotatsu.favourites.ui.categories.select.FavoriteDialogViewModel
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerAdapter
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerViewModel
import org.koitharu.kotatsu.favourites.ui.container.LocalShortcut
import org.koitharu.kotatsu.favourites.ui.container.RefreshChoice
import org.koitharu.kotatsu.favourites.ui.container.RefreshChoices
import org.koitharu.kotatsu.favourites.ui.container.RefreshNotifications
import org.koitharu.kotatsu.favourites.ui.container.refreshChoiceDialog
import org.koitharu.kotatsu.favourites.ui.list.FavouriteEmptyReason
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListFragment
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListViewModel
import org.koitharu.kotatsu.favourites.ui.list.applyTransferPalette
import org.koitharu.kotatsu.core.ui.miyorareViewPalette
import org.koitharu.kotatsu.favourites.ui.list.LocalFavouritesListFragment
import org.koitharu.kotatsu.favourites.ui.list.LocalFavouritesListViewModel
import org.koitharu.kotatsu.list.ui.config.ListConfigSection
import org.koitharu.kotatsu.list.ui.config.ListConfigViewModel
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.ui.adapter.ExtensionFilterPopup
import org.koitharu.kotatsu.list.ui.adapter.MangaListAdapter
import org.koitharu.kotatsu.list.ui.adapter.QuickFilterClickListener
import org.koitharu.kotatsu.list.ui.model.ExtensionFilter
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.main.ui.MainActivity
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

/** Exercises the production dialogs and Favourites with the owner's 80 / 15 category library. */
@HiltAndroidTest
class CategorySetsUiTest {
	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	@Inject lateinit var database: MangaDatabase
	@Inject lateinit var repository: FavouritesRepository
	@Inject lateinit var types: FavouriteContentTypeStore
	@Inject lateinit var selection: FavouriteSetSelectionStore
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var quickFilters: FavouriteQuickFilterStore
	@Inject lateinit var sourceFilters: FavouriteSourceFilterStore
	@Inject lateinit var display: FavouriteDisplayPreferences
	@Inject lateinit var navigation: FavouriteNavigationPreferences
	@Inject lateinit var destinations: DownloadDestinationStore
	@Inject lateinit var privateSessionProvider: javax.inject.Provider<PrivateFavouritesSession>
	@Inject lateinit var imageLoaderProvider: javax.inject.Provider<coil3.ImageLoader>
	private lateinit var privateSession: PrivateFavouritesSession
	private var originalUnlock: Boolean? = null
	private val instrumentation = InstrumentationRegistry.getInstrumentation()
	private val context get() = instrumentation.targetContext
	private val manga get() = SampleData.manga.copy(id = 9_900_001L, title = "SET_ONLY_MAIN", source = MangaSource("MIHON_123"), coverUrl = "", tags = emptySet(), contentRating = null)
	private val otherManga get() = manga.copy(id = 9_900_002L, title = "SET_ONLY_SECOND")
	private val sets = HashMap<FavouriteSpace, List<FavouriteCategorySetEntity>>()
	private val categoryIds = HashMap<FavouriteSpace, List<List<Long>>>()

	@Inject lateinit var whatsNew: WhatsNewStateStore
	private var fixture: CategoryUiFixture? = null

	@After fun restoreFixture() {
		try {
			if (::display.isInitialized) runBlocking { display.awaitPrivateWrites() }
			if (::navigation.isInitialized) runBlocking { navigation.awaitPrivateWrites() }
			fixture?.restore()
		} finally {
			originalUnlock?.let { initial ->
				instrumentation.runOnMainSync {
					if (initial) privateSession.unlock() else privateSession.lock()
					check(privateSession.isUnlocked.value == initial)
				}
			}
		}
	}

	@Before fun prepare() {
		fixture = CategoryUiFixture(instrumentation)
		// Hilt's graph contains both a network provider that must be created off-main and the
		// ProcessLifecycle-backed Private session that must be created on main. Keep each on its
		// owning thread instead of forcing the whole graph onto either side.
		hilt.inject()
		checkNotNull(fixture).acknowledgeRelease(whatsNew)
		imageLoaderProvider.get()
		instrumentation.runOnMainSync {
			privateSession = privateSessionProvider.get()
			originalUnlock = privateSession.isUnlocked.value
			runCatching { WorkManager.getInstance(context) }.getOrElse { WorkManager.initialize(context, Configuration.Builder().build()) }
		}
		runBlocking {
			database.clearAllTables()
			context.getSharedPreferences("normal_favourite_category_memory", 0).edit().clear().commit()
			context.getSharedPreferences("favourite_set_navigation", 0).edit().clear().commit()
			types.removeCategories(types.novelCategoryIds.value)
			for (space in FavouriteSpace.entries) display.setMenuSetCollapsed(space, false)
			settings.isOnboardingCompleted = true
			settings.setMiyorareDesignStyle(org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle.MODERN)
			for (space in FavouriteSpace.entries) for (type in FavouriteContentType.entries) {
				display.setShowCategoryTabs(type, true, space)
			}
			settings.isAllFavouritesVisible = true
			navigation.setAllVisible(FavouriteSpace.PRIVATE, true)
			settings.mainNavItems = listOf(NavItem.FAVORITES, NavItem.UPDATED, NavItem.HISTORY, NavItem.EXPLORE)
			for (space in FavouriteSpace.entries) {
				types.setSelectedType(FavouriteContentType.MANGA, space)
				for (type in FavouriteContentType.entries) { quickFilters.clear(type, space); sourceFilters.clear(type, space) }
				display.setVirtualCategoryVisible(space, FavouriteContentType.MANGA, DOWNLOADED_FAVOURITES_CATEGORY_ID, true)
				display.setVirtualCategoryVisible(space, FavouriteContentType.MANGA, LOCAL_FAVOURITES_CATEGORY_ID, true)
				val first = repository.getSets(space).first()
				val second = repository.createSet("Second", space)
				sets[space] = listOf(first, second)
				categoryIds[space] = listOf(first, second).mapIndexed { setIndex, set ->
					List(if (setIndex == 0) 80 else 15) { index ->
						repository.createCategory("${if (setIndex == 0) "U" else "S"} ${index.toString().padStart(3, '0')}", ListSortOrder.NEWEST, false, false, true, space, set.setId).id
					}
				}
				selection.select(first, space, FavouriteContentType.MANGA)
			}
			types.activateSpace(FavouriteSpace.NORMAL)
		}
		// Authenticate this test's Private fixture after seeding, before launching any workspace.
		// Hilt components are per test; the production process lifecycle still owns relocking.
		instrumentation.runOnMainSync { privateSession.unlock() }
	}
	private fun launch(space: FavouriteSpace = FavouriteSpace.NORMAL) = ActivityScenario.launch<FavouriteCategoriesActivity>(Intent(context, FavouriteCategoriesActivity::class.java).putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue)).also { awaitWindowFocus(it) }
	private fun showPicker(scenario: ActivityScenario<FavouriteCategoriesActivity>, space: FavouriteSpace, multi: Boolean = false) {
		awaitWindowFocus(scenario)
		scenario.onActivity { activity ->
			FavoriteDialog().apply { arguments = Bundle().apply {
				putParcelableArrayList(AppRouter.KEY_MANGA_LIST, arrayListOf(ParcelableManga(manga)).also { if (multi) it += ParcelableManga(otherManga) })
				putInt(EXTRA_FAVOURITE_SPACE, space.dbValue)
			} }.showNow(activity.supportFragmentManager, "category_sets_picker")
		}
		awaitPickerWindow(scenario)
		await { compose.onAllNodesWithTag("category-pages").fetchSemanticsNodes().isNotEmpty() }
	}
	private fun awaitPickerWindow(scenario: ActivityScenario<FavouriteCategoriesActivity>) = await {
		var ready = false
		scenario.onActivity { activity ->
			val picker = activity.supportFragmentManager.findFragmentByTag("category_sets_picker") as? FavoriteDialog
			ready = picker?.dialog?.window?.decorView?.hasWindowFocus() == true && picker.isResumed
		}
		ready
	}
	private fun <A : android.app.Activity> awaitWindowFocus(scenario: ActivityScenario<A>) = await {
		var ready = false
		scenario.onActivity { activity ->
			ready = !activity.isFinishing && !activity.isDestroyed && activity.window.decorView.hasWindowFocus()
		}
		ready
	}
	private fun await(condition: () -> Boolean) = compose.waitUntil(30_000, condition)
	private fun checkbox(id: Long) = compose.onNodeWithTag("category-checkbox:$id", useUnmergedTree = true)
	private fun choose(title: String, current: String) {
		compose.onNodeWithText(context.getString(R.string.category_set_selector, current)).performClick()
		compose.onNodeWithText(title, useUnmergedTree = true).performClick()
	}
	private fun pages(): List<Int> = Regex("\\d+").findAll(compose.onNodeWithTag("category-pages").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()).map { it.value.toInt() }.toList()
	private fun awaitPages(first: Int, last: Int) {
		var observed: List<Int>? = null
		try {
			await {
				observed = runCatching { pages() }.getOrNull()
				observed == listOf(first, last)
			}
		} catch (error: ComposeTimeoutException) {
			throw AssertionError("Category pages did not become [$first, $last]: observed=$observed", error)
		}
	}
	private fun memberships(space: FavouriteSpace = FavouriteSpace.NORMAL) = runBlocking { repository.getCategoriesIds(manga.id, space) }
	private fun awaitSelected(tag: String) = await {
		compose.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()?.let {
			it.config.contains(SemanticsProperties.Selected) && it.config[SemanticsProperties.Selected]
		} == true
	}
	private fun closed(scenario: ActivityScenario<FavouriteCategoriesActivity>) {
		try {
			await {
				var removed = false
				scenario.onActivity { removed = it.supportFragmentManager.findFragmentByTag("category_sets_picker") == null }
				removed
			}
		} catch (error: ComposeTimeoutException) {
			var state = ""
			scenario.onActivity { activity ->
				val picker = activity.supportFragmentManager.findFragmentByTag("category_sets_picker") as? FavoriteDialog
				if (picker != null) {
					val model = ViewModelProvider(picker)[org.koitharu.kotatsu.favourites.ui.categories.select.FavoriteDialogViewModel::class.java]
					state = "resumed=${picker.isResumed}, focus=${picker.dialog?.window?.decorView?.hasWindowFocus()}, saving=${model.isSaving.value}, saved=${model.onSaved.value}, error=${model.onError.value}"
				}
			}
			throw AssertionError("Picker did not dismiss: $state", error)
		}
	}
	private fun swipeCategorySetsSheetDown(scenario: ActivityScenario<FavouriteCategoriesActivity>) {
		val boundsRef = AtomicReference<android.graphics.Rect>()
		scenario.onActivity { activity ->
			val sheet = activity.supportFragmentManager.findFragmentByTag("category_sets") as org.koitharu.kotatsu.favourites.ui.sets.CategorySetsDialog
			val bottomSheet = (sheet.dialog as com.google.android.material.bottomsheet.BottomSheetDialog)
				.findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)!!
			val bounds = android.graphics.Rect()
			assertTrue(bottomSheet.getGlobalVisibleRect(bounds))
			boundsRef.set(bounds)
		}
		val bounds = boundsRef.get()
		val density = context.resources.displayMetrics.density
		val x = bounds.exactCenterX()
		val startY = bounds.top + 24f * density
		val endY = (startY + 600f * density).coerceAtMost(bounds.bottom - 1f)
		val downTime = android.os.SystemClock.uptimeMillis()
		fun pointer(action: Int, y: Float) {
			val event = android.view.MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
			event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
			try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
			instrumentation.waitForIdleSync()
		}
		pointer(android.view.MotionEvent.ACTION_DOWN, startY)
		for (step in 1..12) pointer(android.view.MotionEvent.ACTION_MOVE, startY + (endY - startY) * step / 12)
		pointer(android.view.MotionEvent.ACTION_UP, endY)
	}

	@Test fun ownerScenarioPendingStateIndependentPagesOkCancelAndRecreation() {
		val space = FavouriteSpace.NORMAL
		val first = categoryIds.getValue(space)[0]
		val second = categoryIds.getValue(space)[1]
		launch().use { scenario ->
			showPicker(scenario, space)
			val count = pages().last()
			assertTrue(count >= 4)
			compose.onNodeWithText(context.getString(android.R.string.ok)).assertIsDisplayed().assertIsEnabled()
			compose.onNodeWithContentDescription(context.getString(R.string.title_over_cover)).performClick()
			await { pages().last() >= count }
			compose.onNodeWithText(context.getString(android.R.string.ok)).assertIsDisplayed().assertIsEnabled()
			compose.onNodeWithContentDescription(context.getString(R.string.title_over_cover)).performClick()
			await { pages().last() == count }
			checkbox(first[0]).performClick()
			compose.onNodeWithTag("category-pages").performTouchInput { swipeLeft() }
			await { pages().first() == 2 }
			choose("Second", "Utama")
			await { compose.onAllNodesWithTag("category-checkbox:${second[0]}", true).fetchSemanticsNodes().isNotEmpty() }
			assertEquals(listOf(1, 1), pages())
			checkbox(second[0]).performClick()
			assertTrue(memberships().isEmpty())
			choose("Utama", "Second")
			awaitPages(2, count)
			compose.onNodeWithTag("category-pages").performTouchInput { swipeRight() }
			await { pages().first() == 1 }
			checkbox(first[0]).assertIsOn()
			scenario.recreate()
			awaitPickerWindow(scenario)
			await { compose.onAllNodesWithTag("category-checkbox:${first[0]}", true).fetchSemanticsNodes().isNotEmpty() }
			checkbox(first[0]).assertIsOn()
			compose.onNodeWithText(context.getString(android.R.string.ok)).assertIsDisplayed().assertIsEnabled().performClick()
			closed(scenario)
			assertEquals(setOf(first[0], second[0]), memberships())
			showPicker(scenario, space)
			checkbox(first[0]).assertIsOn()
			checkbox(first[1]).performClick()
			choose("Second", "Utama")
			await { compose.onAllNodesWithTag("category-checkbox:${second[1]}", true).fetchSemanticsNodes().isNotEmpty() }
			checkbox(second[0]).assertIsOn()
			checkbox(second[1]).performClick()
			compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
			closed(scenario)
			assertEquals(setOf(first[0], second[0]), memberships())
		}
	}

	@Test fun privatePickerOnNormalDetailsClosesAndRejectsSaveAfterRelock() {
		val space = FavouriteSpace.PRIVATE
		val id = categoryIds.getValue(space)[0][0]
		val normal = categoryIds.getValue(FavouriteSpace.NORMAL)[0][0]
		runBlocking { repository.updateCategoryMemberships(listOf(manga), mapOf(normal to true)) }
		val intent = AppRouter.detailsIntent(context, manga, FavouriteSpace.NORMAL)
		var pending = ""
		ActivityScenario.launch<DetailsExpressiveActivity>(intent).use { scenario ->
			awaitWindowFocus(scenario)
			scenario.onActivity { activity ->
				val lifecycle = activity.lifecycle as androidx.lifecycle.LifecycleRegistry
				val count = lifecycle.observerCount
				repeat(50) {
					val handle = activity.pendingFavouriteSearch.offer(space, "Fixture")
					assertEquals("Fixture", FavouriteContextSearch.requests.take(space, handle))
				}
				pending = activity.pendingFavouriteSearch.offer(space, "Pending")
				assertEquals(count, lifecycle.observerCount)
				FavoriteDialog().apply {
					arguments = Bundle().apply {
						putParcelableArrayList(AppRouter.KEY_MANGA_LIST, arrayListOf(ParcelableManga(manga)))
						putInt(EXTRA_FAVOURITE_SPACE, space.dbValue)
					}
				}.showNow(activity.supportFragmentManager, "private-picker")
			}
			await { compose.onAllNodesWithTag("category-checkbox:$id", true).fetchSemanticsNodes().isNotEmpty() }
			checkbox(id).performClick()
			scenario.onActivity { activity ->
				val picker = activity.supportFragmentManager.findFragmentByTag("private-picker") as FavoriteDialog
				val model = ViewModelProvider(picker)[FavoriteDialogViewModel::class.java]
				assertTrue(model.hasAccess())
				privateSession.lock()
				model.save()
				assertFalse(model.hasAccess())
				assertFalse(model.isSaving.value)
				privateSession.unlock()
				assertFalse(model.hasAccess())
			}
			await {
				var closed = false
				scenario.onActivity { closed = it.supportFragmentManager.findFragmentByTag("private-picker") == null }
				closed
			}
			compose.onNodeWithTag("category-checkbox:$id", true).assertDoesNotExist()
			assertTrue(memberships(space).isEmpty())
			assertEquals(setOf(normal), memberships())
		}
		assertNull(FavouriteContextSearch.requests.take(space, pending))
	}

	@Test fun expiredDetailsSearchShowsOnlyBackInCustomRedAndEmerald() {
		val normal = FavouriteSpace.NORMAL
		val first = categoryIds.getValue(normal)[0][0]
		runBlocking { repository.updateCategoryMemberships(listOf(manga), mapOf(first to true)) }
		settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
		settings.isMiyorareCustomBackgroundColorSync = false
		assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
		val requests = FavouriteContextSearch.requests
		val wrong = requests.offer(FavouriteSpace.PRIVATE, "Hidden fixture")
		val used = requests.offer(normal, manga.title)
		assertEquals(manga.title, requests.take(normal, used))
		for ((index, token) in listOf(null, wrong, used, null).withIndex()) {
			val space = if (index == 3) FavouriteSpace.PRIVATE else normal
			val preset = if (index == 1) MiyorareThemePreset.EMERALD else MiyorareThemePreset.CUSTOM
			settings.setMiyorareThemePreset(preset)
			val intent = Intent(context, FavouritesActivity::class.java)
				.putExtra(FavouriteContextSearch.REQUESTED, true)
				.putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue)
			if (token != null) intent.putExtra(FavouriteContextSearch.EXTRA, token)
			ActivityScenario.launch<FavouritesActivity>(intent).use { scenario ->
				awaitWindowFocus(scenario)
				await {
					var ready = false
					scenario.onActivity { ready = it.findViewById<View>(R.id.button_retry)?.isShown == true }
					ready
				}
				scenario.onActivity { activity ->
					val fragment = activity.supportFragmentManager.findFragmentById(R.id.container) as FavouritesListFragment
					val model = ViewModelProvider(fragment)[FavouritesListViewModel::class.java]
					assertTrue(model.isContextSearchExpired)
					assertEquals(space, model.favouriteSpace)
					assertEquals(1, model.content.value.size)
					val message = activity.findViewById<TextView>(R.id.textPrimary)
					val back = activity.findViewById<MaterialButton>(R.id.button_retry)
					val palette = checkNotNull(activity.miyorareViewPaletteFromPreferences(space == FavouriteSpace.PRIVATE))
					if (space == normal) {
						assertEquals(preset, palette.preset)
						if (preset == MiyorareThemePreset.CUSTOM) assertEquals(android.graphics.Color.RED, palette.customAccentIdentity)
					}
					assertEquals(activity.getString(R.string.favourite_search_expired), message.text.toString())
					assertEquals(activity.getString(R.string.back), back.text.toString())
					assertEquals(palette.onSurface, message.currentTextColor)
					assertEquals(palette.primary, back.backgroundTintList?.defaultColor)
					assertEquals(palette.onPrimary, back.currentTextColor)
					fragment.onEmptyActionClick(FavouriteEmptyReason.FILTERED.row())
					assertFalse(activity.isFinishing)
					assertTrue(back.performClick())
					assertTrue(activity.isFinishing)
				}
			}
		}
		assertNull(requests.take(FavouriteSpace.PRIVATE, wrong))
	}

	@Test fun privateEquivalentHasIndependentSetsMembershipAndSecureWindow() {
		val space = FavouriteSpace.PRIVATE
		val first = categoryIds.getValue(space)[0][0]
		val second = categoryIds.getValue(space)[1][0]
		launch(space).use { scenario ->
			showPicker(scenario, space)
			scenario.onActivity { activity ->
				val dialog = activity.supportFragmentManager.findFragmentByTag("category_sets_picker") as FavoriteDialog
				assertTrue(dialog.dialog!!.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
			}
			assertTrue(pages().last() >= 4)
			checkbox(first).performClick()
			choose("Second", "Utama")
			await { compose.onAllNodesWithTag("category-checkbox:$second", true).fetchSemanticsNodes().isNotEmpty() }
			assertEquals(listOf(1, 1), pages())
			checkbox(second).performClick()
			compose.onNodeWithText(context.getString(android.R.string.ok)).assertIsDisplayed().assertIsEnabled().performClick()
			closed(scenario)
			assertEquals(setOf(first, second), memberships(space))
			assertTrue(memberships(FavouriteSpace.NORMAL).isEmpty())
		}
	}

	@Test fun savingAnExistingFavouriteRemembersUnchangedCategoriesAcrossSets() {
		val normal = FavouriteSpace.NORMAL
		val a = categoryIds.getValue(normal)[0][0]
		val b = categoryIds.getValue(normal)[1][0]
		val memory = context.getSharedPreferences("normal_favourite_category_memory", 0)
		runBlocking { repository.updateCategoryMemberships(listOf(manga), mapOf(a to true)) }
		launch().use { scenario ->
			showPicker(scenario, normal)
			checkbox(a).assertIsOn()
			compose.onNodeWithText(context.getString(android.R.string.ok)).performClick()
			closed(scenario)
			assertEquals(setOf(a.toString()), memory.getStringSet(manga.id.toString(), null))
			showPicker(scenario, normal)
			choose("Second", "Utama")
			await { compose.onAllNodesWithTag("category-checkbox:$b", true).fetchSemanticsNodes().isNotEmpty() }
			checkbox(b).performClick()
			compose.onNodeWithText(context.getString(android.R.string.ok)).performClick()
			closed(scenario)
			assertEquals(setOf(a.toString(), b.toString()), memory.getStringSet(manga.id.toString(), null))
			showPicker(scenario, normal)
			checkbox(a).performClick()
			choose("Second", "Utama")
			await { compose.onAllNodesWithTag("category-checkbox:$b", true).fetchSemanticsNodes().isNotEmpty() }
			checkbox(b).performClick()
			compose.onNodeWithText(context.getString(android.R.string.ok)).performClick()
			closed(scenario)
			assertTrue(memberships().isEmpty())
			assertTrue(memory.getStringSet(manga.id.toString(), null).isNullOrEmpty())
		}
	}

	@Test fun searchHeaderAndMultiSelectIndeterminateRemainSetScoped() {
		val space = FavouriteSpace.NORMAL
		val first = categoryIds.getValue(space)[0][0]
		val second = categoryIds.getValue(space)[1][0]
		runBlocking { repository.updateCategoryMemberships(listOf(manga), mapOf(first to true)) }
		launch().use { scenario ->
			showPicker(scenario, space, multi = true)
			checkbox(first).assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Indeterminate))
			checkbox(first).performClick()
			compose.onNodeWithText(context.getString(R.string.category_set_search)).performTextInput("U 079")
			await { compose.onAllNodesWithTag("category-checkbox:${categoryIds.getValue(space)[0][79]}", true).fetchSemanticsNodes().isNotEmpty() }
			compose.onNode(isToggleable() and !hasTestTag("category-checkbox:${categoryIds.getValue(space)[0][79]}"), useUnmergedTree = true).performClick()
			assertEquals(listOf(1, 1), pages())
			choose("Second", "Utama")
			await { compose.onAllNodesWithTag("category-checkbox:$second", true).fetchSemanticsNodes().isNotEmpty() }
			checkbox(second).performClick()
			compose.onNodeWithText(context.getString(android.R.string.ok)).assertIsDisplayed().assertIsEnabled().performClick()
			closed(scenario)
			assertEquals(setOf(first, second), memberships())
			assertEquals(setOf(first, second), runBlocking { repository.getCategoriesIds(otherManga.id) })
		}
	}

	@Test fun plusCreatesInActiveSetAndEditingExistingCategoryKeepsItsOwnSet() {
		val space = FavouriteSpace.NORMAL
		val first = categoryIds.getValue(space)[0][0]
		launch().use { scenario ->
			showPicker(scenario, space)
			choose("Second", "Utama")
			await { compose.onAllNodesWithTag("category-checkbox:${categoryIds.getValue(space)[1][0]}", true).fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithContentDescription(context.getString(R.string.add_new_category)).performClick()
			await { var found = false; instrumentation.runOnMainSync { found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).any { it is FavouritesCategoryEditActivity } }; found }
			instrumentation.runOnMainSync {
				val editor = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<FavouritesCategoryEditActivity>().single()
				editor.findViewById<EditText>(R.id.edit_name).setText("Created in Second")
				editor.findViewById<android.view.View>(R.id.button_done).performClick()
			}
			await { runBlocking { repository.observeCategories(space).first().any { it.title == "Created in Second" } } }
			val created = runBlocking { repository.observeCategories(space).first().first { it.title == "Created in Second" } }
			assertEquals(sets.getValue(space)[1].setId, runBlocking { repository.getCategorySet(created.id, space).setId })
			val intent = Intent(context, FavouritesCategoryEditActivity::class.java).putExtra(AppRouter.KEY_ID, first)
			ActivityScenario.launch<FavouritesCategoryEditActivity>(intent).use { editor ->
				await { var ready = false; editor.onActivity { ready = it.findViewById<EditText>(R.id.edit_name).text.isNotEmpty() }; ready }
				editor.onActivity { it.findViewById<EditText>(R.id.edit_name).setText("Edited in place"); it.findViewById<android.view.View>(R.id.button_done).performClick() }
				await { runBlocking { repository.getCategory(first).title == "Edited in place" } }
			}
			assertEquals(sets.getValue(space)[0].setId, runBlocking { repository.getCategorySet(first, space).setId })
		}
	}

	@Test fun categoryManagementDragReordersOnlyTheActiveSet() {
		val normal = FavouriteSpace.NORMAL
		val first = categoryIds.getValue(normal)[0]
		val second = categoryIds.getValue(normal)[1]
		launch().use { scenario ->
			var position = -1
			await {
				scenario.onActivity { activity ->
					val model = ViewModelProvider(activity)[org.koitharu.kotatsu.favourites.ui.categories.FavouritesCategoriesViewModel::class.java]
					position = model.content.value.indexOfFirst { it is org.koitharu.kotatsu.favourites.ui.categories.adapter.CategoryListModel && it.category.id == first[0] }
					if (position >= 0) activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerView).scrollToPosition(position)
				}
				position >= 0
			}
			val start = android.graphics.Rect()
			val end = android.graphics.Rect()
			await {
				var visible = false
				scenario.onActivity { activity ->
					val list = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerView)
					val firstRow = list.findViewHolderForAdapterPosition(position)?.itemView
					val secondRow = list.findViewHolderForAdapterPosition(position + 1)?.itemView
					visible = firstRow?.findViewById<android.view.View>(R.id.imageView_handle)?.getGlobalVisibleRect(start) == true && secondRow?.getGlobalVisibleRect(end) == true
				}
				visible
			}
			val downTime = android.os.SystemClock.uptimeMillis()
			fun pointer(action: Int, y: Float) {
				val event = android.view.MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, start.exactCenterX(), y, 0)
				event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
				try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
				instrumentation.waitForIdleSync()
			}
			pointer(android.view.MotionEvent.ACTION_DOWN, start.exactCenterY())
			val destination = end.exactCenterY() + end.height() * 0.2f
			for (step in 1..12) pointer(android.view.MotionEvent.ACTION_MOVE, start.exactCenterY() + (destination - start.exactCenterY()) * step / 12)
			pointer(android.view.MotionEvent.ACTION_UP, destination)
			await { runBlocking { repository.observeCategoriesInSet(sets.getValue(normal)[0].setId, normal).first().first().id == first[1] } }
			assertEquals(second, runBlocking { repository.observeCategoriesInSet(sets.getValue(normal)[1].setId, normal).first().map { it.id } })
		}
	}

	@Test fun manageSetsCreatesRenamesReordersAndConfirmsSafeAndDestructiveDeletion() {
		val normal = FavouriteSpace.NORMAL
		val first = sets.getValue(normal)[0]
		val second = sets.getValue(normal)[1]
		val category = categoryIds.getValue(normal)[1][0]
		runBlocking { repository.updateCategoryMemberships(listOf(manga), mapOf(category to true)) }
		launch().use { scenario ->
			showPicker(scenario, normal)
			compose.onNodeWithText(context.getString(R.string.category_set_selector, "Utama")).performClick()
			compose.onNodeWithText(context.getString(R.string.category_set_manage)).performClick()
			await { compose.onAllNodesWithText(context.resources.getQuantityString(R.plurals.category_set_category_count, 80, 80)).fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithTag("category-sets-sheet").assertIsDisplayed()
			compose.onNodeWithText(context.resources.getQuantityString(R.plurals.category_set_category_count, 80, 80)).assertIsDisplayed()
			compose.onNodeWithText(context.resources.getQuantityString(R.plurals.category_set_category_count, 15, 15)).assertIsDisplayed()
			capture("manage-two-sets")
			compose.onNodeWithTag("set-create").performClick()
			compose.onNodeWithText(context.getString(R.string.category_set_name)).performTextInput("Third")
			compose.onNodeWithText(context.getString(R.string.save)).performClick()
			await { runBlocking { repository.getSets(normal).size == 3 } }
			val third = runBlocking { repository.getSets(normal).first { it.title == "Third" } }
			// Creating a Set must not activate it: the previously active Set stays selected.
			awaitSelected("set-row:${first.setId}")
			compose.onNodeWithTag("set-row:${first.setId}").assertIsSelected()
			// The explicit "Set as active" menu item is the way to activate it.
			compose.onNodeWithTag("set-overflow:${third.setId}").performScrollTo().performClick()
			compose.onNodeWithTag("set-activate:${third.setId}").performClick()
			awaitSelected("set-row:${third.setId}")
			compose.onNodeWithTag("set-row:${third.setId}").assertIsSelected()
			compose.onNodeWithTag("set-overflow:${third.setId}").performScrollTo().performClick()
			compose.onNodeWithTag("set-rename:${third.setId}").performClick()
			compose.onNodeWithText(context.getString(R.string.category_set_name)).performTextReplacement("Archive")
			capture("set-rename")
			compose.onNodeWithText(context.getString(R.string.save)).performClick()
			await { runBlocking { repository.getSets(normal).any { it.syncKey == third.syncKey && it.title == "Archive" } } }
			compose.onNodeWithText(context.getString(R.string.category_set_no_categories)).assertIsDisplayed()
			awaitSelected("set-row:${third.setId}")
			compose.onNodeWithTag("set-row:${third.setId}").assertIsSelected()
			val beforeDrag = memberships()
			val destination = compose.onNodeWithTag("set-row:${second.setId}").fetchSemanticsNode().boundsInRoot.center.y
			val handle = compose.onNodeWithTag("set-drag:${third.setId}").fetchSemanticsNode().boundsInRoot.center.y
			compose.mainClock.autoAdvance = false
			try {
				compose.onNodeWithTag("set-drag:${third.setId}").performTouchInput {
					down(center)
					moveTo(center.copy(y = center.y + destination - handle), delayMillis = 800)
				}
				compose.mainClock.advanceTimeBy(64)
				capture("set-drag-in-progress")
				compose.onNodeWithTag("set-drag:${third.setId}").performTouchInput { up() }
			} finally { compose.mainClock.autoAdvance = true }
			await { runBlocking { repository.getSets(normal)[1].syncKey == third.syncKey } }
			assertEquals(beforeDrag, memberships())
			awaitSelected("set-row:${third.setId}")
			compose.onNodeWithTag("set-row:${third.setId}").assertIsSelected()
			// A committed order can arrive before Compose updates the row's actions.
			// Middle rows expose both moves. After moving up, only Down may remain.
			val up = context.getString(R.string.category_set_up)
			val down = context.getString(R.string.category_set_down)
			fun awaitMoves(vararg expected: String): List<CustomAccessibilityAction> {
				var actions = emptyList<CustomAccessibilityAction>()
				await {
					val row = compose.onAllNodesWithTag("set-row:${third.setId}").fetchSemanticsNodes().singleOrNull()
					actions = row?.config?.getOrNull(SemanticsActions.CustomActions).orEmpty()
					actions.map { it.label }.toSet() == expected.toSet()
				}
				return actions
			}
			val upActions = awaitMoves(up, down)
			compose.runOnIdle { assertTrue(upActions.single { it.label == up }.action()) }
			await { runBlocking { repository.getSets(normal).first().setId == third.setId } }
			val downActions = awaitMoves(down)
			compose.runOnIdle { assertTrue(downActions.single { it.label == down }.action()) }
			await { runBlocking { repository.getSets(normal)[1].setId == third.setId } }
			awaitMoves(up, down)
			compose.onNodeWithTag("set-overflow:${second.setId}").performScrollTo().performClick()
			capture("set-overflow")
			compose.onNodeWithTag("set-delete:${second.setId}").performClick()
			await { compose.onAllNodesWithText(context.getString(R.string.category_set_delete_confirm, "Second", 15, 1)).fetchSemanticsNodes().isNotEmpty() }
			capture("set-safe-delete")
			compose.onNodeWithText(context.getString(R.string.category_set_move_delete)).performClick()
			await { runBlocking { repository.getSets(normal).none { it.setId == second.setId } } }
			assertEquals(first.setId, runBlocking { repository.getCategorySet(category, normal).setId })
			assertEquals(setOf(category), memberships())
			compose.onNodeWithTag("set-overflow:${third.setId}").performScrollTo().performClick()
			compose.onNodeWithTag("set-delete:${third.setId}").performClick()
			await { compose.onAllNodesWithText(context.getString(R.string.category_set_delete_confirm, "Archive", 0, 0)).fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithText(context.getString(R.string.category_set_delete_categories)).performClick()
			assertTrue(runBlocking { repository.getSets(normal).any { it.setId == third.setId } })
			capture("set-destructive-confirmation")
			compose.onNodeWithText(context.getString(R.string.category_set_delete_categories)).performClick()
			await { runBlocking { repository.getSets(normal).size == 1 } }
			await { compose.onAllNodesWithText(context.getString(R.string.category_set_last)).fetchSemanticsNodes().isNotEmpty() }
			capture("manage-one-set")
			compose.onNodeWithTag("set-overflow:${first.setId}").performScrollTo().performClick()
			compose.onNodeWithTag("set-delete:${first.setId}").assertIsNotEnabled()
		}
	}

	@Test fun localLayoutUpdatesTheListWithoutChangingPrivateOrGlobalPreferences() {
		val previousGlobal = settings.listMode
		val previousLocal = settings.favoritesListMode
		val type = FavouriteContentType.MANGA
		val normal = FavouriteSpace.NORMAL
		val privateLayout = display.current(type, FavouriteSpace.PRIVATE)
		val mainMode = display.current(type).listMode
		settings.listMode = ListMode.COVER_ONLY
		settings.favoritesListMode = ListMode.GRID
		types.setShelfFilter(normal, FavouriteShelfFilter.MANGA)
		display.setLocalListMode(type, ListMode.GRID, normal)
		display.setLocalGridColumns(type, null, normal)
		types.setLastCategoryId(FavouriteContentType.MANGA, LOCAL_FAVOURITES_CATEGORY_ID, FavouriteSpace.NORMAL)
		try {
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
				val local = AtomicReference<LocalFavouritesListViewModel?>()
				await {
					scenario.onActivity { activity ->
						val fragment = descendants(activity.supportFragmentManager.fragments)
							.filterIsInstance<LocalFavouritesListFragment>().firstOrNull()
						val model = fragment?.let { ViewModelProvider(it)[LocalFavouritesListViewModel::class.java] }
						local.set(model)
					}
					local.get()?.listMode?.value == ListMode.GRID
				}
				scenario.onActivity {
					val config = ListConfigViewModel(
						SavedStateHandle(mapOf(AppRouter.KEY_LIST_SECTION to ListConfigSection.LocalFavourites)),
						settings, types, display, navigation,
					)
					assertEquals(ListMode.GRID, config.listMode)
					assertNull(config.gridColumns)
					config.gridColumns = 4
					config.gridSize = 125
					config.listMode = ListMode.LIST
				}
				await {
					local.get()?.listMode?.value == ListMode.LIST &&
						local.get()?.gridColumns?.value == 4 && local.get()?.gridScale?.value == 1.25f
				}
				assertEquals(privateLayout, display.current(type, FavouriteSpace.PRIVATE))
				assertEquals(mainMode, display.current(type).listMode)
				assertEquals(ListMode.GRID, settings.favoritesListMode)
				assertEquals(ListMode.COVER_ONLY, settings.listMode)
			}
		} finally {
			settings.listMode = previousGlobal
			settings.favoritesListMode = previousLocal
		}
	}

	@Test fun contentTypeRestoresItsCategoryAcrossSetsWithLocalHidden() {
		val space = FavouriteSpace.NORMAL
		val mangaCategory = categoryIds.getValue(space).first()[3]
		val novelCategory = categoryIds.getValue(space)[1][6]
		types.setCategoryType(novelCategory, FavouriteContentType.NOVEL)
		selection.select(sets.getValue(space)[0], space, FavouriteContentType.MANGA)
		types.setLastCategoryId(FavouriteContentType.MANGA, mangaCategory, space)
		types.setLastCategoryId(FavouriteContentType.NOVEL, novelCategory, space)
		// Mirror the device library: the remembered Novel category holds a real item
		// (non-zero count, so count emissions keep flowing) and the Novel system
		// shelves are all visible next to it.
		runBlocking { repository.updateCategoryMemberships(listOf(manga), mapOf(novelCategory to true), space) }
		settings.isAllFavouritesVisible = true
		display.setVirtualCategoryVisible(space, FavouriteContentType.NOVEL, DOWNLOADED_FAVOURITES_CATEGORY_ID, true)
		display.setVirtualCategoryVisible(space, FavouriteContentType.NOVEL, LOCAL_FAVOURITES_CATEGORY_ID, true)
		display.setVirtualCategoryVisible(space, FavouriteContentType.MANGA, LOCAL_FAVOURITES_CATEGORY_ID, false)

		try {
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
				fun awaitCategory(expected: Long) {
					var selected: Long? = null
					var tabIds: List<Long> = emptyList()
					try {
						await {
							scenario.onActivity { activity ->
								val container = descendants(activity.supportFragmentManager.fragments)
									.filterIsInstance<FavouritesContainerFragment>().firstOrNull()
								val pager = container?.view?.findViewById<ViewPager2>(R.id.pager)
								if (container != null && pager != null) {
									selected = (container.childFragmentManager.findCurrentPagerFragment(pager) as? FavouritesListFragment)?.categoryId
									tabIds = (pager.adapter as? FavouritesContainerAdapter)?.let { adapter ->
										(0 until adapter.itemCount).map { adapter.getItem(it).id }
									}.orEmpty()
								}
							}
							selected == expected
						}
					} catch (error: ComposeTimeoutException) {
						throw AssertionError(
							"Category $expected was not restored: selected=$selected, tabs=$tabIds, " +
								"lastManga=${types.getLastCategoryId(FavouriteContentType.MANGA, space)}, " +
								"lastNovel=${types.getLastCategoryId(FavouriteContentType.NOVEL, space)}",
							error,
						)
					}
				}

				awaitCategory(mangaCategory)
				// The Set selection is unified per space now: switching types keeps the Set,
				// so the test selects the other Set explicitly, as a user would.
				scenario.onActivity {
					types.setSelectedType(FavouriteContentType.NOVEL, space)
					selection.select(sets.getValue(space)[1], space, FavouriteContentType.NOVEL)
				}
				awaitCategory(novelCategory)
				scenario.onActivity {
					types.setSelectedType(FavouriteContentType.MANGA, space)
					selection.select(sets.getValue(space)[0], space, FavouriteContentType.MANGA)
				}
				awaitCategory(mangaCategory)
				assertEquals(novelCategory, types.getLastCategoryId(FavouriteContentType.NOVEL, space))
				// Pure Set switch with the type fixed (owner scenario): Novel in the first
				// Set has no Novel category and falls back to All favourites, then the
				// second Set restores the remembered Novel category. Switching back to
				// the first Set must not overwrite that memory with the fallback page,
				// and returning to the second Set must restore the category again.
				scenario.onActivity { types.setSelectedType(FavouriteContentType.NOVEL, space) }
				awaitCategory(FavouritesListFragment.NO_ID)
				scenario.onActivity { it.findViewById<android.view.View>(R.id.button_category_set).performClick() }
				tapNativeMenu("Second")
				awaitCategory(novelCategory)
				// Change the Novel category's membership immediately before switching
				// Sets, without awaiting the resulting count emission: on device a
				// late emission from the Set being left could commit after the tap
				// and must not consume the restore bound for the target Set. The
				// deterministic commit ordering is covered by
				// CategoryRestoreDecisionTest; this keeps the device shape (real
				// item, live counts) in the UI sequence.
				runBlocking { repository.updateCategoryMemberships(listOf(otherManga), mapOf(novelCategory to true), space) }
				scenario.onActivity { it.findViewById<android.view.View>(R.id.button_category_set).performClick() }
				tapNativeMenu("Utama")
				awaitCategory(FavouritesListFragment.NO_ID)
				assertEquals(novelCategory, types.getLastCategoryId(FavouriteContentType.NOVEL, space))
				scenario.onActivity { it.findViewById<android.view.View>(R.id.button_category_set).performClick() }
				tapNativeMenu("Second")
				awaitCategory(novelCategory)
				assertEquals(novelCategory, types.getLastCategoryId(FavouriteContentType.NOVEL, space))
				// Manual navigation on the fallback page wins over the retained
				// restore: choosing the Downloaded shelf in the Set without the
				// Novel category is remembered, and returning to the other Set
				// restores that shelf instead of the Novel category.
				fun selectCategoryTab(categoryId: Long) {
					// Wait for the tab itself, not just the selected category: after
					// switching back to the second Set, awaitCategory(Downloaded) can
					// return while the first Set's tabs are still committed, because
					// Downloaded is the selected category on both sides of the switch.
					// The target tab is guaranteed once the target Set's tabs commit,
					// which is also when its pending restore has resolved.
					var selected: Long? = null
					var tabIds: List<Long> = emptyList()
					try {
						await {
							scenario.onActivity { activity ->
								val container = descendants(activity.supportFragmentManager.fragments)
									.filterIsInstance<FavouritesContainerFragment>().firstOrNull()
								val pager = container?.view?.findViewById<ViewPager2>(R.id.pager)
								if (container != null && pager != null) {
									selected = (container.childFragmentManager.findCurrentPagerFragment(pager) as? FavouritesListFragment)?.categoryId
									tabIds = (pager.adapter as? FavouritesContainerAdapter)?.let { adapter ->
										(0 until adapter.itemCount).map { adapter.getItem(it).id }
									}.orEmpty()
								}
							}
							categoryId in tabIds
						}
					} catch (error: ComposeTimeoutException) {
						throw AssertionError(
							"Category tab $categoryId did not appear: selected=$selected, tabs=$tabIds, " +
								"lastManga=${types.getLastCategoryId(FavouriteContentType.MANGA, space)}, " +
								"lastNovel=${types.getLastCategoryId(FavouriteContentType.NOVEL, space)}",
							error,
						)
					}
					scenario.onActivity { activity ->
						val container = descendants(activity.supportFragmentManager.fragments)
							.filterIsInstance<FavouritesContainerFragment>().first()
						val pager = checkNotNull(container.view?.findViewById<ViewPager2>(R.id.pager))
						val adapter = pager.adapter as FavouritesContainerAdapter
						val index = (0 until adapter.itemCount).firstOrNull { adapter.getItem(it).id == categoryId }
							?: error(
								"Category tab $categoryId disappeared after appearing: " +
									"tabs=${(0 until adapter.itemCount).map { adapter.getItem(it).id }}",
							)
						pager.setCurrentItem(index, false)
					}
				}
				scenario.onActivity { it.findViewById<android.view.View>(R.id.button_category_set).performClick() }
				tapNativeMenu("Utama")
				awaitCategory(FavouritesListFragment.NO_ID)
				assertEquals(novelCategory, types.getLastCategoryId(FavouriteContentType.NOVEL, space))
				selectCategoryTab(DOWNLOADED_FAVOURITES_CATEGORY_ID)
				awaitCategory(DOWNLOADED_FAVOURITES_CATEGORY_ID)
				assertEquals(
					DOWNLOADED_FAVOURITES_CATEGORY_ID,
					types.getLastCategoryId(FavouriteContentType.NOVEL, space),
				)
				scenario.onActivity { it.findViewById<android.view.View>(R.id.button_category_set).performClick() }
				tapNativeMenu("Second")
				awaitCategory(DOWNLOADED_FAVOURITES_CATEGORY_ID)
				selectCategoryTab(novelCategory)
				awaitCategory(novelCategory)
				assertEquals(novelCategory, types.getLastCategoryId(FavouriteContentType.NOVEL, space))
			}
		} finally {
			display.setVirtualCategoryVisible(space, FavouriteContentType.MANGA, LOCAL_FAVOURITES_CATEGORY_ID, true)
		}
	}

	@Test fun implicitSaveBetweenTypeObserverAndTabCommitKeepsDestinationPreferenceEmpty() {
		val space = FavouriteSpace.NORMAL
		val ids = categoryIds.getValue(space).first()
		types.setCategoryType(ids[1], FavouriteContentType.NOVEL)
		fun pagerOf(activity: MainActivity): ViewPager2 = descendants(activity.supportFragmentManager.fragments)
			.filterIsInstance<FavouritesContainerFragment>().first().requireView().findViewById(R.id.pager)
		val prefs = context.getSharedPreferences("favourite_content_types", 0)
		for (source in FavouriteContentType.entries) {
			val target = FavouriteContentType.entries.single { it != source }
			val sourceCategory = if (source == FavouriteContentType.MANGA) ids[0] else ids[1]
			val targetCategory = if (target == FavouriteContentType.MANGA) ids[0] else ids[1]
			for (sourcePage in listOf(LOCAL_FAVOURITES_CATEGORY_ID, DOWNLOADED_FAVOURITES_CATEGORY_ID, sourceCategory)) {
				display.setVirtualCategoryVisible(space, source, LOCAL_FAVOURITES_CATEGORY_ID, true)
				display.setVirtualCategoryVisible(space, source, DOWNLOADED_FAVOURITES_CATEGORY_ID, true)
				types.setSelectedType(source, space)
				types.setLastCategoryId(source, sourcePage, space)
				prefs.edit().remove("last_category_${target.name.lowercase()}").apply()
				ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
					awaitPagerCategory(scenario, sourcePage, sourceCategory)
					scenario.onActivity { activity ->
						val container = descendants(activity.supportFragmentManager.fragments)
							.filterIsInstance<FavouritesContainerFragment>().first()
						// Deliver the type observer and the dropdown's implicit save in one main-loop turn.
						types.setSelectedType(target, space)
						container.onContentTypeChanged(target)
						assertNull(types.getLastCategoryId(target, space))
						val oldPager = pagerOf(activity)
						assertEquals(sourcePage, (oldPager.adapter as FavouritesContainerAdapter).getItem(oldPager.currentItem).id)
						container.rememberCurrentCategory()
						assertNull(types.getLastCategoryId(target, space))
					}
					await {
						var applied = false
						scenario.onActivity { activity ->
							val pager = pagerOf(activity)
							val adapter = pager.adapter as? FavouritesContainerAdapter
							applied = adapter != null && (0 until adapter.itemCount).any { adapter.getItem(it).id == targetCategory }
						}
						applied
					}
					scenario.onActivity { activity ->
						val pager = pagerOf(activity)
						val adapter = pager.adapter as FavouritesContainerAdapter
						// Make a real page transition even if both ordinary categories occupy the same index.
						pager.setCurrentItem((0 until adapter.itemCount).first { adapter.getItem(it).id == 0L }, false)
						pager.setCurrentItem((0 until adapter.itemCount).first { adapter.getItem(it).id == targetCategory }, false)
					}
					await { types.getLastCategoryId(target, space) == targetCategory }
				}
			}
		}
	}

	@Test fun fallbackUsesAllFromEitherShelfAndBothTypes() {
		val space = FavouriteSpace.NORMAL
		val (setA, setB) = sets.getValue(space)
		val ids = categoryIds.getValue(space)
		val categories = mapOf(FavouriteContentType.MANGA to ids[0][0], FavouriteContentType.NOVEL to ids[0][1])
		types.setCategoryType(ids[0][1], FavouriteContentType.NOVEL)
		types.setCategoryType(ids[1][1], FavouriteContentType.NOVEL)
		for (target in FavouriteContentType.entries) {
			val other = FavouriteContentType.entries.single { it != target }
			val remembered = categories.getValue(target)
			val markerB = if (target == FavouriteContentType.NOVEL) ids[1][1] else ids[1][0]
			for (shelf in listOf(LOCAL_FAVOURITES_CATEGORY_ID, DOWNLOADED_FAVOURITES_CATEGORY_ID)) {
				for (type in FavouriteContentType.entries) display.setVirtualCategoryVisible(space, type, shelf, true)
				selection.select(setA, space, target)
				types.setSelectedType(target, space)
				types.setLastCategoryId(target, remembered, space)
				types.setLastCategoryId(other, shelf, space)
				ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
					awaitPagerCategory(scenario, remembered, remembered)
					scenario.onActivity { types.setSelectedType(other, space) }
					awaitPagerCategory(scenario, shelf, categories.getValue(other))
					switchSet(scenario, setB)
					awaitPagerCategory(scenario, shelf, if (other == FavouriteContentType.NOVEL) ids[1][1] else ids[1][0])
					scenario.onActivity { types.setSelectedType(target, space) }
					awaitPagerCategory(scenario, FavouritesListFragment.NO_ID, markerB)
					assertEquals(remembered, types.getLastCategoryId(target, space))
					switchSet(scenario, setA)
					awaitPagerCategory(scenario, remembered, remembered)
				}
			}
		}
	}

	private fun switchSet(scenario: ActivityScenario<MainActivity>, set: FavouriteCategorySetEntity) {
		scenario.onActivity { it.findViewById<android.view.View>(R.id.button_category_set).performClick() }
		tapNativeMenu(set.title)
	}

	private fun awaitPagerCategory(scenario: ActivityScenario<MainActivity>, expected: Long, marker: Long) = await {
		var matched = false
		scenario.onActivity { activity ->
			val container = descendants(activity.supportFragmentManager.fragments)
				.filterIsInstance<FavouritesContainerFragment>().firstOrNull()
			val pager = container?.view?.findViewById<ViewPager2>(R.id.pager)
			val adapter = pager?.adapter as? FavouritesContainerAdapter
			if (pager != null && adapter != null && pager.currentItem in 0 until adapter.itemCount) {
				matched = adapter.getItem(pager.currentItem).id == expected &&
					(0 until adapter.itemCount).any { adapter.getItem(it).id == marker }
			}
		}
		matched
	}

	@Test fun globalManagementSwitchesPreserveMemoryUntilExplicitReselectionOrDeletion() {
		val space = FavouriteSpace.NORMAL
		val type = FavouriteContentType.NOVEL
		val (setA, setB) = sets.getValue(space)
		val ids = categoryIds.getValue(space)
		val remembered = ids[0][0]
		val markerB = ids[1][0]
		val markerA = ids[0][1]
		types.setCategoryType(markerA, type)
		val all = FavouritesListFragment.NO_ID
		types.setCategoryType(remembered, type)
		types.setCategoryType(markerB, type)
		types.setSelectedType(type, space)
		types.setLastCategoryId(type, remembered, space)
		val previousMode = navigation.mode(space).value
		val previousCounts = display.current(type).showCategoryCounts
		navigation.setMode(space, FavouriteCategoryNavigationMode.TAP)
		display.setShowCategoryCounts(type, false)
		try {
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
				awaitPagerCategory(scenario, remembered, remembered)
				for (useSetManager in listOf(true, false)) {
					scenario.onActivity { activity ->
						val models = ViewModelProvider(activity)
						if (useSetManager) models[org.koitharu.kotatsu.favourites.ui.sets.CategorySetsViewModel::class.java].setActive(setB)
						else models[org.koitharu.kotatsu.favourites.ui.categories.FavouritesCategoriesViewModel::class.java].selectSet(setB)
					}
					awaitPagerCategory(scenario, all, markerB)
					assertEquals(remembered, types.getLastCategoryId(type, space))
					switchSet(scenario, setA)
					awaitPagerCategory(scenario, remembered, remembered)
				}
				switchSet(scenario, setB)
				awaitPagerCategory(scenario, all, markerB)
				// All is already visible as a fallback. Only an explicit selection should replace the saved ID.
				awaitWindowFocus(scenario)
				assertEquals(remembered, types.getLastCategoryId(type, space))
				scenario.onActivity { activity ->
					assertTrue(activity.findViewById<android.view.View>(R.id.button_category_picker).performClick())
				}
				fun hostHasFocus(): Boolean {
					var focused = false
					scenario.onActivity { focused = it.hasWindowFocus() }
					return focused
				}
				await { !hostHasFocus() }
				tapNativeMenu(context.getString(R.string.all_favourites))
				try {
					await { hostHasFocus() && types.getLastCategoryId(type, space) == all }
				} catch (error: ComposeTimeoutException) {
					val saved = types.getLastCategoryId(type, space)
					throw AssertionError("All favourites reselection expected ID $all, saved=$saved, hostFocused=${hostHasFocus()}", error)
				}
				assertEquals(all, types.getLastCategoryId(type, space))
				switchSet(scenario, setA)
				awaitPagerCategory(scenario, all, remembered)
				scenario.onActivity { it.findViewById<android.view.View>(R.id.button_category_picker).performClick() }
				tapNativeMenu("U 000")
				awaitPagerCategory(scenario, remembered, remembered)
				switchSet(scenario, setB)
				awaitPagerCategory(scenario, all, markerB)
				runBlocking { repository.removeCategoriesInSet(listOf(remembered), setA.setId, space) }
				await { types.getLastCategoryId(type, space) == all }
				switchSet(scenario, setA)
				awaitPagerCategory(scenario, all, markerA)
				assertEquals(all, types.getLastCategoryId(type, space))
			}
		} finally {
			navigation.setMode(space, previousMode)
			display.setShowCategoryCounts(type, previousCounts)
		}
	}

	@Test fun expandedShelfTabsUseCustomRed() = checkShelfTabs(FavouriteSpace.NORMAL, MiyorareThemePreset.CUSTOM)

	@Test fun collapsedShelfTabsUseEmerald() = checkShelfTabs(FavouriteSpace.NORMAL, MiyorareThemePreset.EMERALD, collapsed = true)

	@Test fun privateShelfTabsKeepThePrivateHeading() = checkShelfTabs(FavouriteSpace.PRIVATE, MiyorareThemePreset.EMERALD)

	@Test fun classicShelfTabsKeepTheClassicHeader() = checkShelfTabs(FavouriteSpace.NORMAL, null)

	private fun checkShelfTabs(space: FavouriteSpace, preset: MiyorareThemePreset?, collapsed: Boolean = false) {
		val privateSpace = space == FavouriteSpace.PRIVATE
		val other = FavouriteSpace.entries.single { it != space }
		val (mangaId, novelId, emptyId) = categoryIds.getValue(space).first()
		val novels = (1..2).map { manga.copy(id = manga.id + it, title = "Novel $it", source = MangaSource("LN_SHELF"), url = "/novel/$it") }
		runBlocking {
			types.awaitPrivateRestore()
			types.setCategoryType(novelId, FavouriteContentType.NOVEL)
			repository.updateCategoryMemberships(listOf(manga), mapOf(mangaId to true), space)
			repository.updateCategoryMemberships(novels, mapOf(novelId to true, emptyId to true), space)
		}
		val otherFilter = types.shelfFilter(other).value
		val otherQuery = FavouritesContainerFragment.queryFor(other).value
		val config = ListConfigViewModel(
			SavedStateHandle(mapOf(AppRouter.KEY_LIST_SECTION to ListConfigSection.Favorites(0L, space))),
			settings, types, display, navigation,
		)
		fun select(filter: FavouriteShelfFilter) {
			instrumentation.runOnMainSync { config.setShelfFilter(filter) }
			await { types.shelfFilter(space).value == filter }
		}
		select(FavouriteShelfFilter.BOTH)
		types.setSelectedType(FavouriteContentType.MANGA, space)
		for (type in FavouriteContentType.entries) types.setLastCategoryId(type, FavouritesListFragment.NO_ID, space)
		FavouriteHeadingPreferences.setCollapsed(context, collapsed)
		if (preset == null) {
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.CLASSIC)
		} else {
			settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
			settings.isMiyorareCustomBackgroundColorSync = false
			assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
			settings.setMiyorareThemePreset(preset)
		}
		val intent = if (privateSpace) Intent(context, FavouritesActivity::class.java)
			.putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue) else Intent(context, MainActivity::class.java)
		ActivityScenario.launch<FragmentActivity>(intent).use { scenario ->
			awaitWindowFocus(scenario)
			for (filter in listOf(FavouriteShelfFilter.BOTH, FavouriteShelfFilter.MANGA, FavouriteShelfFilter.NOVEL, FavouriteShelfFilter.BOTH)) {
				select(filter)
				val novel = filter == FavouriteShelfFilter.NOVEL
				val both = filter == FavouriteShelfFilter.BOTH
				val expected = if (novel) novels.map { it.id } else listOf(manga.id)
				await {
					var ready = false
					scenario.onActivity { activity ->
						val host = descendants(activity.supportFragmentManager.fragments)
							.filterIsInstance<FavouritesContainerFragment>().firstOrNull() ?: return@onActivity
						val pager = host.view?.findViewById<ViewPager2>(R.id.pager) ?: return@onActivity
						val adapter = pager.adapter as? FavouritesContainerAdapter ?: return@onActivity
						val tabs = (0 until adapter.itemCount).map { adapter.getItem(it) }.associate { it.id to it.count }
						val rows = (host.recyclerView?.adapter as? MangaListAdapter)?.items ?: return@onActivity
						val active = activity.findViewById<MaterialButton>(if (novel) R.id.button_content_novel else R.id.button_content_manga)
						val sibling = activity.findViewById<MaterialButton>(if (novel) R.id.button_content_manga else R.id.button_content_novel)
						ready = active.isShown && active.isChecked && (if (both) sibling.isShown else sibling.visibility == View.GONE) &&
							(both || active.width > (active.parent as View).width / 2) &&
							tabs[0L] == expected.size && tabs[if (novel) novelId else mangaId] == expected.size &&
							(novel || tabs[emptyId] == 0) && rows.filterIsInstance<MangaListModel>().map { it.id }.sorted() == expected
					}
					ready
				}
				scenario.onActivity { activity ->
					val active = activity.findViewById<MaterialButton>(if (novel) R.id.button_content_novel else R.id.button_content_manga)
					assertEquals(activity.getString(if (novel) R.string.content_type_novel else R.string.content_type_manga), active.text.toString())
					if (!both) assertEquals(activity.getString(if (novel) R.string.favourites_tab_novel else R.string.favourites_tab_manga), active.contentDescription)
					val hint = if (privateSpace) activity.findViewById<EditText>(R.id.private_search).hint
						else activity.findViewById<SearchBar>(R.id.search_bar).hint
					assertEquals(activity.getString(if (novel) R.string.search_novel else R.string.search_manga), hint.toString())
					val controls = preset != null && !privateSpace
					val show = activity.findViewById<View>(R.id.button_favourites_heading_show)
					val toolbar = activity.findViewById<View>(R.id.landscape_favourites_heading)?.isShown == true
					val hide = activity.findViewById<View>(if (toolbar) R.id.button_landscape_favourites_heading_hide else R.id.button_favourites_heading_hide)
					val copy = activity.findViewById<View>(if (toolbar) R.id.landscape_favourites_copy else R.id.favourites_heading_copy)
					assertEquals(controls && collapsed, show.isShown)
					assertEquals(controls && !collapsed, hide.isShown)
					assertEquals(preset != null && !collapsed, copy.isShown)
					assertEquals(collapsed, FavouriteHeadingPreferences.isCollapsed(activity))
					if (controls) {
						val palette = checkNotNull(activity.miyorareViewPaletteFromPreferences())
						assertEquals(preset, palette.preset)
						if (preset == MiyorareThemePreset.CUSTOM) assertEquals(android.graphics.Color.RED, palette.customAccentIdentity)
						assertEquals(active.surfaceMaterial(SurfacePart.SEARCH, palette)?.selectedInk ?: palette.neonGlass().content, active.currentTextColor)
						val last = if (both) activity.findViewById<View>(R.id.button_content_novel) else active
						val anchor = if (collapsed) last else activity.findViewById<View>(
							if (toolbar) R.id.text_landscape_favourites_title else R.id.text_favourites_title,
						)
						val control = if (collapsed) show else hide
						val left = Rect().also { assertTrue(anchor.getGlobalVisibleRect(it)) }
						val right = Rect().also { assertTrue(control.getGlobalVisibleRect(it)) }
						assertTrue(left.right <= right.left && left.top < right.bottom && right.top < left.bottom)
						assertTrue(control.hasOnClickListeners())
						val target = (48 * activity.resources.displayMetrics.density + .5f).toInt()
						assertEquals(target, control.width)
						assertEquals(target, control.height)
					}
					if (privateSpace) assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
					assertEquals(otherFilter, types.shelfFilter(other).value)
					assertEquals(otherQuery, FavouritesContainerFragment.queryFor(other).value)
				}
				if (collapsed && !both) await {
					var revealed = false
					scenario.onActivity { activity ->
						val show = activity.findViewById<View>(R.id.button_favourites_heading_show)
						if (show.alpha != 0f || show.contentDescription != activity.getString(R.string.favourites_heading_reveal_control)) return@onActivity
						val faded = Rect().also(show::getHitRect)
						assertTrue(show.performClick())
						assertEquals(activity.getString(R.string.favourites_heading_show), show.contentDescription)
						assertEquals(faded, Rect().also(show::getHitRect))
						assertTrue(FavouriteHeadingPreferences.isCollapsed(activity))
						revealed = true
					}
					revealed
				}
			}
			val otherLayouts = display.state(other).value
			scenario.onActivity {
				config.showCategoryCounts = false
				config.showCategoryTabs = false
			}
			val label = AtomicReference<String>()
			await {
				scenario.onActivity {
					val picker = it.findViewById<TextView>(R.id.button_category_picker)
					if (picker.isShown) label.set(picker.text.toString())
				}
				!label.get().isNullOrBlank()
			}
			scenario.onActivity { config.showCategoryCounts = true }
			await {
				var updated = false
				scenario.onActivity {
					val picker = it.findViewById<TextView>(R.id.button_category_picker)
					updated = picker.isShown && picker.text.toString() != label.get()
				}
				updated
			}
			assertEquals(otherLayouts, display.state(other).value)
			val model = containerModel(scenario, space)
			val otherMode = navigation.mode(other).value
			for (mode in FavouriteCategoryNavigationMode.entries) {
				scenario.onActivity { config.setCategoryNavigationMode(mode) }
				await {
					var ready = false
					scenario.onActivity { activity ->
						val host = descendants(activity.supportFragmentManager.fragments)
							.filterIsInstance<FavouritesContainerFragment>().first { it.isResumed }
						val pager = host.requireView().findViewById<ViewPager2>(R.id.pager)
						// Normal moves the category row into the activity's shared app bar.
						val picker = activity.findViewById<View>(R.id.button_category_picker)
						ready = picker.isShown && pager.isUserInputEnabled == mode.allowsSwipe &&
							picker.isClickable == mode.allowsTap
					}
					ready
				}
				assertEquals(otherMode, navigation.mode(other).value)
			}
			lateinit var manager: FavouritesCategoriesViewModel
			scenario.onActivity {
				manager = ViewModelProvider(it)[FavouritesCategoriesViewModel::class.java]
				assertEquals(space, manager.favouriteSpace)
				model.hide(FavouritesListFragment.NO_ID)
			}
			fun awaitAll(visible: Boolean) = await {
				val tabs = model.categories.value?.items ?: return@await false
				val all = manager.content.value.filterIsInstance<AllCategoriesListModel>().singleOrNull()
				all?.isVisible == visible && tabs.any { it.id == FavouritesListFragment.NO_ID } == visible &&
					tabs.any { it.id == DOWNLOADED_FAVOURITES_CATEGORY_ID } && tabs.any { it.id == LOCAL_FAVOURITES_CATEGORY_ID }
			}
			awaitAll(false)
			assertTrue(runBlocking { navigation.allVisible(other).first() })
			scenario.onActivity { manager.setAllCategoriesVisible(true) }
			awaitAll(true)
			assertTrue(runBlocking { navigation.allVisible(other).first() })
		}
	}

	@Test fun privateSortShortcutChangesOnlyPrivateAllAndProgress() {
		val space = FavouriteSpace.PRIVATE
		runBlocking { types.awaitPrivateRestore() }
		types.setShelfFilter(space, FavouriteShelfFilter.MANGA)
		await { types.shelfFilter(space).value == FavouriteShelfFilter.MANGA }
		types.setLastCategoryId(FavouriteContentType.MANGA, FavouritesListFragment.NO_ID, space)
		navigation.setAllOrder(space, ListSortOrder.NEWEST)
		settings.allFavoritesSortOrder = ListSortOrder.ALPHABETIC
		val layout = display.state(space).value
		val intent = Intent(context, FavouritesActivity::class.java).putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue)
		ActivityScenario.launch<FavouritesActivity>(intent).use { scenario ->
			awaitWindowFocus(scenario)
			var opened = false
			await {
				scenario.onActivity { activity ->
					val page = descendants(activity.supportFragmentManager.fragments)
						.filterIsInstance<FavouritesListFragment>()
						.firstOrNull { it.isResumed && it.categoryId == FavouritesListFragment.NO_ID } ?: return@onActivity
					page.onFilterClick(null)
					opened = true
				}
				opened
			}
			val title = context.getString(R.string.favourites_all_sort_private)
			await { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithText(context.getString(R.string.by_name)).performClick()
			await { navigation.allOrder(space) == ListSortOrder.ALPHABETIC_REVERSE }
			assertEquals(ListSortOrder.ALPHABETIC, settings.allFavoritesSortOrder)
			assertEquals(layout, display.state(space).value)
		}
	}

	@Test fun onlyLocalDisablesCategoryPullInNormalAndPrivate() {
		runBlocking { types.awaitPrivateRestore() }
		settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
		settings.isMiyorareCustomBackgroundColorSync = false
		assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
		for (space in FavouriteSpace.entries) {
			val privateSpace = space == FavouriteSpace.PRIVATE
			settings.setMiyorareThemePreset(if (privateSpace) MiyorareThemePreset.EMERALD else MiyorareThemePreset.CUSTOM)
			types.setShelfFilter(space, FavouriteShelfFilter.MANGA)
			if (privateSpace) instrumentation.runOnMainSync { privateSession.unlock() }
			val intent = if (privateSpace) Intent(context, FavouritesActivity::class.java)
				.putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue) else Intent(context, MainActivity::class.java)
			ActivityScenario.launch<FragmentActivity>(intent).use { scenario ->
				awaitWindowFocus(scenario)
				containerModel(scenario, space).awaitLocal(FavouriteContentType.MANGA, true)
				val ordinary = categoryIds.getValue(space).first().first()
				for (id in listOf(LOCAL_FAVOURITES_CATEGORY_ID, DOWNLOADED_FAVOURITES_CATEGORY_ID, FavouritesListFragment.NO_ID, ordinary)) {
					await {
						var ready = false
						scenario.onActivity { activity ->
							val host = descendants(activity.supportFragmentManager.fragments)
								.filterIsInstance<FavouritesContainerFragment>().firstOrNull { it.isResumed } ?: return@onActivity
							val pager = host.requireView().findViewById<ViewPager2>(R.id.pager)
							val adapter = pager.adapter as? FavouritesContainerAdapter ?: return@onActivity
							val index = (0 until adapter.itemCount).firstOrNull { adapter.getItem(it).id == id } ?: return@onActivity
							if (pager.currentItem != index) {
								pager.setCurrentItem(index, false)
								return@onActivity
							}
							val page = host.childFragmentManager.findCurrentPagerFragment(pager) ?: return@onActivity
							if (!page.isResumed || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return@onActivity
							val pull = page.requireView().findViewById<LoadingIndicatorSwipeRefreshLayout>(R.id.swipeRefreshLayout)
							if (id == LOCAL_FAVOURITES_CATEGORY_ID) {
								assertEquals(space, (page as LocalFavouritesListFragment).favouriteSpace)
								assertFalse(page.isSwipeRefreshEnabled)
								assertFalse(pull.isEnabled)
								assertNull(pull.categoryPullAllowed)
								ready = true
							} else {
								assertEquals(id, (page as FavouritesListFragment).categoryId)
								ready = pull.isEnabled && pull.categoryPullAllowed?.invoke() == true
							}
						}
						ready
					}
				}
			}
		}
	}

	@Test fun categoryRefreshChoicesStayInTheirSpaceAcrossRecreation() {
		val notification = RefreshNotifications(context).build(37)
		assertEquals(android.app.Notification.VISIBILITY_SECRET, notification.visibility)
		assertEquals(context.getString(R.string.category_refresh), notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
		assertEquals("37%", notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
		assertEquals(37, notification.extras.getInt(android.app.Notification.EXTRA_PROGRESS))
		assertEquals(100, notification.extras.getInt(android.app.Notification.EXTRA_PROGRESS_MAX))
		val saved = FavouriteSpace.entries.associate {
			val file = File(context.noBackupFilesDir, "category_refresh_${it.dbValue}")
			file to file.takeIf(File::exists)?.readBytes()
		}
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		assertFalse(prefs.all.keys.any { it.startsWith("category_refresh_") })
		try {
			File(context.noBackupFilesDir, "category_refresh_0").writeText("DOWNLOADS:true")
			assertEquals(RefreshChoice(RefreshMode.DOWNLOADS, true, DownloadScanMode.BALANCED), RefreshChoices(context, FavouriteSpace.NORMAL).read())
			val normal = RefreshChoice(RefreshMode.DOWNLOADS, true, DownloadScanMode.FAST)
			val hidden = RefreshChoice(RefreshMode.BOTH, false, DownloadScanMode.THOROUGH)
			RefreshChoices(context, FavouriteSpace.NORMAL).save(normal)
			RefreshChoices(context, FavouriteSpace.PRIVATE).save(hidden)
			assertFalse(settings.getAllValues().keys.any { it.startsWith("category_refresh_") })
			settings.restoreNormalSettings(
				saved.keys.associate { it.name to BackupPrimitive.StringValue("CHAPTERS:true") },
				privateOnly = emptySet(),
				personalBlocked = emptySet(),
			) { error("Category refresh choices are not personal book settings") }
			assertEquals(normal, RefreshChoices(context, FavouriteSpace.NORMAL).read())
			assertEquals(hidden, RefreshChoices(context, FavouriteSpace.PRIVATE).read())
			RefreshChoices(context, FavouriteSpace.NORMAL).save(RefreshChoice())
			assertEquals(hidden, RefreshChoices(context, FavouriteSpace.PRIVATE).read())
		} finally {
			prefs.edit().apply { for (file in saved.keys) remove(file.name) }.commit()
			for ((file, bytes) in saved) if (bytes == null) file.delete() else file.writeBytes(bytes)
		}
	}

	@Test fun categoryRefreshConfirmsOrCancelsInCustomRedAndEmerald() {
		settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
		settings.isMiyorareCustomBackgroundColorSync = false
		assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
		for (style in listOf(MiyorareDesignStyle.CLASSIC, MiyorareDesignStyle.MODERN)) {
			settings.setMiyorareDesignStyle(style)
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				settings.setMiyorareThemePreset(preset)
				launch().use { scenario ->
					val calls = mutableListOf<Pair<Boolean, RefreshChoice>>()
					scenario.onActivity { activity ->
						val menu = android.widget.PopupMenu(activity, activity.window.decorView).apply {
							inflate(R.menu.opt_favourites_container)
						}.menu
						assertEquals(activity.getString(R.string.category_refresh), menu.findItem(R.id.action_category_refresh).title)
						assertEquals(activity.getString(R.string.category_refresh_settings), menu.findItem(R.id.action_category_refresh_settings).title)
						val palette = activity.miyorareViewPalette(settings, org.koitharu.kotatsu.core.prefs.VisualEffectLevel.BALANCED)
						assertEquals(preset, palette.preset)
						for (confirm in listOf(false, true)) {
							val dialog = refreshChoiceDialog(activity, palette, 17, RefreshChoice(RefreshMode.DOWNLOADS), false) {
								calls.add(confirm to it)
							}
							try {
								dialog.show()
								dialog.applyTransferPalette(palette)
								val choices = (checkNotNull(dialog.window).decorView as ViewGroup).descendants.filterIsInstance<RadioButton>().toList()
								assertEquals(6, choices.size)
								assertEquals(activity.getString(R.string.category_scan_fast), choices[3].text.toString())
								assertTrue(choices[4].isChecked)
								for (option in choices.drop(3)) {
									assertEquals(palette.onSurface, option.currentTextColor)
									option.performClick()
									assertEquals(palette.primary, option.buttonTintList?.getColorForState(option.drawableState, 0))
								}
								choices[0].performClick()
								assertEquals(View.GONE, (choices[3].parent as View).visibility)
								choices[1].performClick()
								assertEquals(View.VISIBLE, (choices[3].parent as View).visibility)
								assertTrue(choices[1].isChecked)
								assertEquals(palette.onSurface, choices[1].currentTextColor)
								assertTrue(choices[1].isEnabled)
								assertEquals(palette.primary, choices[1].buttonTintList?.getColorForState(choices[1].drawableState, 0))
								assertEquals(palette.onSurfaceVariant, choices[2].buttonTintList?.getColorForState(choices[2].drawableState, 0))
								choices[2].performClick()
								assertTrue(choices[2].isChecked)
								assertEquals(palette.primary, choices[2].buttonTintList?.getColorForState(choices[2].drawableState, 0))
								val button = dialog.getButton(if (confirm) android.content.DialogInterface.BUTTON_POSITIVE else android.content.DialogInterface.BUTTON_NEGATIVE)
								assertEquals(palette.primary, button.currentTextColor)
								button.performClick()
							} finally {
								dialog.dismiss()
							}
						}
					}
					instrumentation.waitForIdleSync()
					assertEquals(listOf(true to RefreshChoice(RefreshMode.BOTH, scanMode = DownloadScanMode.THOROUGH)), calls)
				}
			}
		}
	}

	@Test fun transferConfirmationUsesCustomRedAndEmeraldInBothDesigns() {
		settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
		settings.isMiyorareCustomBackgroundColorSync = false
		assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
		for (style in listOf(MiyorareDesignStyle.CLASSIC, MiyorareDesignStyle.MODERN)) {
			settings.setMiyorareDesignStyle(style)
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				settings.setMiyorareThemePreset(preset)
				launch().use { scenario ->
					scenario.onActivity { activity ->
						val palette = activity.miyorareViewPalette(settings, org.koitharu.kotatsu.core.prefs.VisualEffectLevel.BALANCED)
						assertEquals(preset, palette.preset)
						if (preset == MiyorareThemePreset.CUSTOM) assertEquals(android.graphics.Color.RED, palette.customAccentIdentity)
						val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
							.setTitle(R.string.private_transfer_title).setMessage(R.string.private_transfer_storage_note)
							.setPositiveButton(R.string._continue, null).setNegativeButton(android.R.string.cancel, null).show()
						try {
							dialog.applyTransferPalette(palette)
							assertEquals(palette.onSurface, checkNotNull(dialog.findViewById<TextView>(android.R.id.message)).currentTextColor)
							assertEquals(palette.primary, dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).currentTextColor)
							assertEquals(palette.primary, dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).currentTextColor)
						} finally {
							dialog.dismiss()
						}
					}
				}
			}
		}
	}

	@Test fun groupFilterUsesCustomRedAndEmeraldAndResetsToAll() {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val keys = listOf(
			MiyorareAppearance.KEY_THEME_PRESET, MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
			MiyorareAppearance.KEY_CUSTOM_ACCENT, MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC,
		)
		val saved = prefs.all.filterKeys { it in keys }
		try {
			settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
			settings.isMiyorareCustomBackgroundColorSync = false
			assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				settings.setMiyorareThemePreset(preset)
				launch().use { scenario ->
					scenario.onActivity { activity ->
						val palette = checkNotNull(activity.miyorareViewPaletteFromPreferences())
						assertEquals(preset, palette.preset)
						if (preset == MiyorareThemePreset.CUSTOM) assertEquals(android.graphics.Color.RED, palette.customAccentIdentity)
						val filter = ExtensionFilter(emptyList(), emptySet(), isAdvanced = true)
						val listener = object : QuickFilterClickListener {
							override fun onFilterOptionClick(option: ListFilterOption) = Unit
							override fun onFilterOptionChanged(option: ListFilterOption, isApplied: Boolean) =
								quickFilters.set(FavouriteContentType.MANGA, option, isApplied)
							override fun onFilterOptionsCleared(options: Collection<ListFilterOption>) {
								options.forEach { onFilterOptionChanged(it, false) }
							}
						}
						// Use an attached Material view like the production chip. DecorView has a window context.
						val anchor = checkNotNull(activity.findViewById<TextView>(R.id.button_category_set))
						val popup = ExtensionFilterPopup.show(anchor, filter, listener)
						try {
							val labels = (popup.contentView as ViewGroup).descendants.filterIsInstance<TextView>().toList()
							val header = labels.indexOfFirst { it.text.toString() == activity.getString(R.string.favorites_group) }
							assertTrue(header >= 0)
							assertEquals(palette.primary, labels[header].currentTextColor)
							val (all, only, ungrouped) = labels.drop(header + 1).take(3).map { it as RadioButton }
							val reset = labels.single { it.text.toString() == activity.getString(R.string.reset) }
							assertTrue(all.isChecked)
							assertFalse(reset.isEnabled)
							for ((button, choice) in listOf(only to ListFilterOption.Group.ONLY, ungrouped to ListFilterOption.Group.UNGROUPED)) {
								button.performClick()
								assertTrue(button.isChecked && !all.isChecked && reset.isEnabled)
								assertEquals(activity.getString(choice.titleResId), button.text.toString())
								assertEquals(palette.onSurface, button.currentTextColor)
								assertEquals(palette.primary, checkNotNull(button.buttonTintList).getColorForState(button.drawableState, 0))
								assertEquals(setOf(choice), quickFilters.state.value.filtersFor(FavouriteContentType.MANGA))
							}
							reset.performClick()
							assertTrue(all.isChecked && !only.isChecked && !ungrouped.isChecked && !reset.isEnabled)
							assertTrue(quickFilters.state.value.filtersFor(FavouriteContentType.MANGA).isEmpty())
						} finally {
							popup.dismiss()
						}
					}
				}
			}
		} finally {
			val editor = prefs.edit()
			for (key in keys) when (val value = saved[key]) {
				null -> editor.remove(key)
				is Boolean -> editor.putBoolean(key, value)
				is String -> editor.putString(key, value)
			}
			assertTrue(editor.commit())
		}
	}

	@Test fun localShortcutSnackbarKeepsPrivatePreferencesHiddenInClassicAndModern() {
		val space = FavouriteSpace.PRIVATE
		runBlocking { types.awaitPrivateRestore() }
		types.setShelfFilter(space, FavouriteShelfFilter.BOTH)
		await { types.shelfFilter(space).value == FavouriteShelfFilter.BOTH }
		for (style in listOf(MiyorareDesignStyle.CLASSIC, MiyorareDesignStyle.MODERN)) {
			settings.setMiyorareDesignStyle(style)
			instrumentation.runOnMainSync { privateSession.unlock() }
			val intent = Intent(context, FavouritesActivity::class.java).putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue)
			ActivityScenario.launch<FavouritesActivity>(intent).use { scenario ->
				awaitWindowFocus(scenario)
				val model = containerModel(scenario, space)
				for (type in FavouriteContentType.entries) {
					scenario.onActivity {
						assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
						types.setSelectedType(type, space)
						display.setVirtualCategoryVisible(space, type, LOCAL_FAVOURITES_CATEGORY_ID, false)
						model.showLocalShortcut.value = null
					}
					model.awaitLocal(type, false)
					val before = hiddenTabPreferences()
					// Supply the visit at the same boundary as openLocalOnAttach.
					val visit = LocalShortcut(type)
					model.showLocalShortcut.value = visit
					model.awaitLocal(type, true)
					scenario.onActivity { model.hide(LOCAL_FAVOURITES_CATEGORY_ID) }
					model.awaitLocal(type, false)
					assertEquals(before, hiddenTabPreferences())
					tapLocalUndo(scenario)
					model.awaitLocal(type, true)
					assertSame(visit, model.showLocalShortcut.value)
					assertTrue(LOCAL_FAVOURITES_CATEGORY_ID in display.currentHiddenVirtualCategoryIds(space, type))
					assertEquals(before, hiddenTabPreferences())
				}
			}
		}
	}

	@Test fun normalLocalSnackbarRestoresOnlyTheOriginalTypeInCustomRedAndEmerald() {
		val space = FavouriteSpace.NORMAL
		types.setShelfFilter(space, FavouriteShelfFilter.BOTH)
		settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
		settings.isMiyorareCustomBackgroundColorSync = false
		assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
		for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
			settings.setMiyorareThemePreset(preset)
			val type = if (preset == MiyorareThemePreset.CUSTOM) FavouriteContentType.MANGA else FavouriteContentType.NOVEL
			val other = FavouriteContentType.entries.single { it != type }
			types.setSelectedType(type, space)
			display.setVirtualCategoryVisible(space, type, LOCAL_FAVOURITES_CATEGORY_ID, true)
			display.setVirtualCategoryVisible(space, other, LOCAL_FAVOURITES_CATEGORY_ID, false)
			val before = hiddenTabPreferences()
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
				awaitWindowFocus(scenario)
				val model = containerModel(scenario, space)
				model.awaitLocal(type, true)
				scenario.onActivity { model.hide(LOCAL_FAVOURITES_CATEGORY_ID) }
				model.awaitLocal(type, false)
				assertTrue(LOCAL_FAVOURITES_CATEGORY_ID in display.currentHiddenVirtualCategoryIds(space, type))
				tapLocalUndo(scenario, preset) { types.setSelectedType(other, space) }
				model.awaitLocal(other, false)
				await { LOCAL_FAVOURITES_CATEGORY_ID !in display.currentHiddenVirtualCategoryIds(space, type) }
				assertEquals(before, hiddenTabPreferences())
				scenario.onActivity { types.setSelectedType(type, space) }
				model.awaitLocal(type, true)
			}
		}
	}

	private fun hiddenTabPreferences() = PreferenceManager.getDefaultSharedPreferences(context).all
		.filterKeys { it.startsWith("favourites_hidden_virtual_category_ids") }

	private fun <A : FragmentActivity> containerModel(scenario: ActivityScenario<A>, space: FavouriteSpace): FavouritesContainerViewModel {
		var model: FavouritesContainerViewModel? = null
		await {
			scenario.onActivity { activity ->
				val host = descendants(activity.supportFragmentManager.fragments)
					.filterIsInstance<FavouritesContainerFragment>().firstOrNull { it.isResumed } ?: return@onActivity
				model = ViewModelProvider(host)[FavouritesContainerViewModel::class.java]
			}
			model?.favouriteSpace == space
		}
		return checkNotNull(model)
	}

	private fun FavouritesContainerViewModel.awaitLocal(type: FavouriteContentType, visible: Boolean) = await {
		val tabs = categories.value ?: return@await false
		tabs.type == type && tabs.items.any { it.id == LOCAL_FAVOURITES_CATEGORY_ID } == visible
	}

	private fun <A : FragmentActivity> tapLocalUndo(
		scenario: ActivityScenario<A>,
		preset: MiyorareThemePreset? = null,
		beforeClick: () -> Unit = {},
	) {
		var clicked = false
		await {
			scenario.onActivity { activity ->
				val action = activity.findViewById<TextView>(materialR.id.snackbar_action) ?: return@onActivity
				if (!action.isShown || action.text.toString() != activity.getString(R.string.undo)) return@onActivity
				assertEquals(activity.getString(R.string.category_hidden_done),
					checkNotNull(activity.findViewById<TextView>(materialR.id.snackbar_text)).text.toString())
				if (preset != null) {
					val palette = checkNotNull(activity.miyorareViewPaletteFromPreferences())
					assertEquals(preset, palette.preset)
					if (preset == MiyorareThemePreset.CUSTOM) assertEquals(android.graphics.Color.RED, palette.customAccentIdentity)
					assertEquals(readableActionText(
						activity.getThemeColor(materialR.attr.colorPrimaryInverse),
						MaterialColors.getColor(action, materialR.attr.colorOnSurfaceInverse),
						MaterialColors.getColor(action, materialR.attr.colorSurfaceInverse),
					), action.currentTextColor)
				}
				beforeClick()
				clicked = action.performClick()
			}
			clicked
		}
		await {
			var gone = false
			scenario.onActivity { gone = it.findViewById<View>(materialR.id.snackbar_action) == null }
			gone
		}
	}

	@Test fun shortShelfReturnsToTopWithoutAnAdapterChange() {
		val type = FavouriteContentType.MANGA
		val oldMode = display.current(type).listMode
		val query = FavouritesContainerFragment.searchQuery
		val oldQuery = query.value
		val books = (1..32).map { manga.copy(id = 9_946_000L + it, title = "Short $it", url = "/short/$it") }
		val category = categoryIds.getValue(FavouriteSpace.NORMAL).first().first()
		runBlocking { repository.updateCategoryMemberships(books, mapOf(category to true)) }
		try {
			query.value = ""
			display.setListMode(type, ListMode.LIST)
			settings.allFavoritesSortOrder = ListSortOrder.ALPHABETIC
			settings.setPinnedFavourites(FavouritesListFragment.NO_ID, emptyList())
			val intent = Intent(context, FavouritesActivity::class.java).putExtra(AppRouter.KEY_ID, FavouritesListFragment.NO_ID)
			ActivityScenario.launch<FavouritesActivity>(intent).use { scenario ->
				awaitWindowFocus(scenario)
				fun atEdge(bottom: Boolean, action: (FavouritesListFragment) -> Unit) = await {
					var reached = false
					scenario.onActivity { activity ->
						val page = activity.supportFragmentManager.findFragmentById(R.id.container) as? FavouritesListFragment
							?: return@onActivity
						val list = page.recyclerView ?: return@onActivity
						val layout = list.layoutManager as? LinearLayoutManager ?: return@onActivity
						val rows = (list.adapter as? MangaListAdapter)?.items ?: return@onActivity
						if (list.hasPendingAdapterUpdates() || rows.count { it is MangaListModel } != books.size) return@onActivity
						reached = if (bottom) {
							layout.findFirstVisibleItemPosition() > 0 && layout.findLastVisibleItemPosition() == rows.lastIndex
						} else layout.findFirstVisibleItemPosition() == 0
						if (reached) action(page)
					}
					reached
				}
				atEdge(false) { it.scrollToBottom() }
				atEdge(true) { it.scrollToTop() }
				atEdge(false) { }
			}
		} finally {
			display.setListMode(type, oldMode)
			query.value = oldQuery
		}
	}

	@Test fun distantNormalCategoryRestoresRowsBeforeQueryAndRejectsPrivateTransfer() {
		val normal = FavouriteSpace.NORMAL
		val a = categoryIds.getValue(normal).first()[2]
		val neighbour = categoryIds.getValue(normal).first()[3]
		val b = categoryIds.getValue(normal).first()[60]
		val privateId = categoryIds.getValue(FavouriteSpace.PRIVATE).first()[2]
		val query = FavouritesContainerFragment.searchQuery
		val previous = query.value
		try {
			query.value = ""
			types.setLastCategoryId(FavouriteContentType.MANGA, a, normal)
			runBlocking {
				repository.updateCategoryMemberships(listOf(manga), mapOf(a to true), normal)
				repository.updateCategoryMemberships(listOf(otherManga), mapOf(neighbour to true), normal)
				repository.updateCategoryMemberships(listOf(otherManga), mapOf(b to true), normal)
			}
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
				awaitPagerCategory(scenario, a, b)
				lateinit var host: FavouritesContainerFragment
				scenario.onActivity { host = it.supportFragmentManager.fragments.filterIsInstance<FavouritesContainerFragment>().single() }
				fun select(id: Long) = scenario.onActivity {
					val pager = host.requireView().findViewById<ViewPager2>(R.id.pager)
					val adapter = pager.adapter as FavouritesContainerAdapter
					pager.setCurrentItem((0 until adapter.itemCount).first { adapter.getItemId(it) == id }, false)
				}
				fun page(id: Long) = host.childFragmentManager.fragments.filterIsInstance<FavouritesListFragment>()
					.firstOrNull { it.view != null && it.categoryId == id }
				fun rows(fragment: FavouritesListFragment) = (fragment.recyclerView?.adapter as? MangaListAdapter)
					?.items.orEmpty().filterIsInstance<MangaListModel>().map { it.id }
				fun loaded(category: Long, title: Long) = await {
					var ready = false
					scenario.onActivity {
						val current = page(category) ?: return@onActivity
						ready = current.isResumed && rows(current) == listOf(title) &&
							ViewModelProvider(current)[FavouritesListViewModel::class.java].content.value.any { it is MangaListModel }
					}
					ready
				}
				loaded(a, manga.id)
				lateinit var key: org.koitharu.kotatsu.favourites.ui.list.RecentFavouritePages.Key
				scenario.onActivity {
					val model = ViewModelProvider(checkNotNull(page(a)))[FavouritesListViewModel::class.java]
					key = checkNotNull(model.recentPageKey(checkNotNull(host.activePageSet)))
					assertNotNull(host.recentPages.read(key))
					assertNull(host.recentPages.read(key.copy(space = FavouriteSpace.PRIVATE)))
					assertNull(host.recentPages.read(key.copy(set = sets.getValue(normal).last().setId)))
				}
				select(b)
				loaded(b, otherManga.id)
				val firstRows = AtomicReference<List<Long>>()
				val callback = object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
					override fun onFragmentViewCreated(fm: androidx.fragment.app.FragmentManager, f: Fragment, v: View, savedInstanceState: android.os.Bundle?) {
						if (f is FavouritesListFragment && f.categoryId == a) firstRows.set(rows(f))
					}
				}
				scenario.onActivity { host.childFragmentManager.registerFragmentLifecycleCallbacks(callback, false) }
				select(a)
				loaded(a, manga.id)
				scenario.onActivity {
					host.childFragmentManager.unregisterFragmentLifecycleCallbacks(callback)
					// ViewPager may retain the original holder. A newly created holder must also have rows immediately.
					assertEquals(listOf(manga.id), firstRows.get() ?: rows(checkNotNull(page(a))))
				}
				select(neighbour)
				loaded(neighbour, otherManga.id)
				// The previous page stays in the pager with live holders, even with no active query.
				scenario.onActivity { assertEquals(listOf(manga.id), rows(checkNotNull(page(a)))) }
				runBlocking {
					repository.updateCategoryMemberships(listOf(manga), mapOf(privateId to true), FavouriteSpace.PRIVATE)
					repository.updateCategoryMemberships(listOf(manga), mapOf(a to false), normal)
				}
				val exposed = java.util.concurrent.atomic.AtomicBoolean()
				scenario.onActivity {
					assertNull(host.recentPages.read(key))
					val grid = checkNotNull(page(a)?.recyclerView)
					grid.viewTreeObserver.addOnPreDrawListener {
						if (grid.isShown && page(a)?.isListWorkActive == true && manga.id in rows(checkNotNull(page(a)))) {
							exposed.set(true)
						}
						true
					}
				}
				select(a)
				await {
					var ready = false
					scenario.onActivity {
						val current = page(a) ?: return@onActivity
						if (current.isResumed) {
							ready = current.recyclerView?.isShown == true && (current.recyclerView?.adapter as? MangaListAdapter)?.items.orEmpty()
								.any { it is org.koitharu.kotatsu.list.ui.model.EmptyState }
						}
					}
					ready
				}
				assertFalse("Private-only title drawn on return to Normal", exposed.get())
			}
		} finally { query.value = previous }
	}

	@Test fun exposedPageKeepsScrollAndStopsNeighboursInCustomRedAndEmerald() {
		val (a, b) = categoryIds.getValue(FavouriteSpace.NORMAL).first()
		val books = (0 until 60).map { manga.copy(id = 9_945_000L + it, title = "Window $it", url = "/window/$it") }
		val type = FavouriteContentType.MANGA
		val oldPreset = settings.miyorareThemePreset
		val oldSource = settings.miyorareModernPaletteSource
		val oldAccent = settings.miyorareCustomAccent
		val oldSync = settings.isMiyorareCustomBackgroundColorSync
		val oldDisplay = display.current(type)
		val oldPins = settings.getPinnedFavourites(a)
		val oldQuery = FavouritesContainerFragment.searchQuery.value
		runBlocking {
			repository.updateCategoryMemberships(books, mapOf(a to true))
			repository.updateCategoryMemberships(listOf(otherManga), mapOf(b to true))
		}
		try {
			FavouritesContainerFragment.searchQuery.value = ""
			display.setListMode(type, ListMode.GRID)
			display.setGridColumns(type, 3)
			settings.setPinnedFavourites(a, listOf(books.first().id))
			settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
			settings.isMiyorareCustomBackgroundColorSync = false
			assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				settings.setMiyorareThemePreset(preset)
				types.setLastCategoryId(type, a, FavouriteSpace.NORMAL)
				ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
					awaitPagerCategory(scenario, a, b)
					fun onPage(id: Long, check: (RecyclerView, List<MangaGridModel>) -> Boolean) = await {
						var matched = false
						scenario.onActivity { activity ->
							val host = descendants(activity.supportFragmentManager.fragments)
								.filterIsInstance<FavouritesContainerFragment>().firstOrNull() ?: return@onActivity
							val pager = host.view?.findViewById<ViewPager2>(R.id.pager) ?: return@onActivity
							if (pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return@onActivity
							val pages = host.childFragmentManager.fragments.filterIsInstance<FavouritesListFragment>()
							val selected = pages.singleOrNull { it.isListWorkActive } ?: return@onActivity
							if (selected.categoryId != id || !selected.isResumed || pages.none { it !== selected && it.isStartedForTest() }) return@onActivity
							val grid = selected.recyclerView ?: return@onActivity
							val cards = (grid.adapter as? MangaListAdapter)?.items?.filterIsInstance<MangaGridModel>() ?: return@onActivity
							if (grid.childCount > 0 && !grid.hasPendingAdapterUpdates()) matched = check(grid, cards)
						}
						matched
					}
					fun select(id: Long) = scenario.onActivity { activity ->
						val host = descendants(activity.supportFragmentManager.fragments).filterIsInstance<FavouritesContainerFragment>().first()
						val pager = host.requireView().findViewById<ViewPager2>(R.id.pager)
						val adapter = pager.adapter as FavouritesContainerAdapter
						pager.setCurrentItem((0 until adapter.itemCount).first { adapter.getItemId(it) == id }, false)
					}
					var order = emptyList<Long>()
					var first = -1
					var offset = 0
					var targetRow = -1
					onPage(a) { grid, cards ->
						if (cards.size != books.size || cards.none { it.isPinned }) return@onPage false
						val palette = checkNotNull(grid.context.miyorareViewPaletteFromPreferences())
						assertEquals(preset, palette.preset)
						if (preset == MiyorareThemePreset.CUSTOM) assertEquals(android.graphics.Color.RED, palette.customAccentIdentity)
						assertTrue(cards.all { it.isFavorite })
						order = cards.map { it.manga.id }
						val layout = grid.layoutManager as GridLayoutManager
						targetRow = 24 - layout.spanSizeLookup.getSpanIndex(24, layout.spanCount)
						layout.scrollToPositionWithOffset(24, 0)
						true
					}
					onPage(a) { grid, _ ->
						val layout = grid.layoutManager as LinearLayoutManager
						first = layout.findFirstVisibleItemPosition()
						offset = layout.findViewByPosition(first)?.top ?: return@onPage false
						first > 0
					}
					assertEquals("$preset: row containing position 24", targetRow, first)
					fun checkAnchor(stage: String) = onPage(a) { grid, cards ->
						val layout = grid.layoutManager as LinearLayoutManager
						assertEquals("$preset $stage: order", order, cards.map { it.manga.id })
						assertEquals("$preset $stage: pin", books.first().id, cards.singleOrNull { it.isPinned }?.manga?.id)
						assertEquals("$preset $stage: first row", first, layout.findFirstVisibleItemPosition())
						assertEquals("$preset $stage: pixel offset", offset, layout.findViewByPosition(first)?.top)
						true
					}
					// Force the boundary case independently of asynchronous cover/layout timing.
					val laidOut = java.util.concurrent.atomic.AtomicBoolean()
					onPage(a) { grid, _ ->
						grid.doOnNextLayout { laidOut.set(true) }
						grid.requestLayout()
						true
					}
					await { laidOut.get() }
					checkAnchor("after relayout")
					select(b)
					onPage(b) { _, cards -> cards.singleOrNull()?.manga?.id == otherManga.id }
					select(a)
					checkAnchor("after returning from B")
				}
			}
		} finally {
			FavouritesContainerFragment.searchQuery.value = oldQuery
			settings.setMiyorareThemePreset(oldPreset)
			settings.setMiyorareModernPaletteSource(oldSource)
			settings.setMiyorareCustomAccent(oldAccent)
			settings.isMiyorareCustomBackgroundColorSync = oldSync
			settings.setPinnedFavourites(a, oldPins)
			display.setGridColumns(type, oldDisplay.gridColumns)
			display.setListMode(type, oldDisplay.listMode)
		}
	}

	private fun FavouritesListFragment.isStartedForTest() =
		lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

	@Test fun normalDownloadedBadgeRefreshKeepsTheLastPrivateCategory() {
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		val type = FavouriteContentType.MANGA
		val normalCategory = categoryIds.getValue(normal).first()[3]
		val privateCategory = categoryIds.getValue(privateSpace).first()[6]
		runBlocking {
			repository.updateCategoryMemberships(listOf(manga), mapOf(normalCategory to true), normal)
			repository.updateCategoryMemberships(listOf(otherManga), mapOf(privateCategory to true), privateSpace)
		}
		types.setLastCategoryId(type, normalCategory, normal)
		types.setLastCategoryId(type, privateCategory, privateSpace)

		fun selectedContainer(activity: FragmentActivity, categoryId: Long): FavouritesContainerFragment? {
			val container = descendants(activity.supportFragmentManager.fragments)
				.filterIsInstance<FavouritesContainerFragment>().firstOrNull() ?: return null
			val pager = container.view?.findViewById<ViewPager2>(R.id.pager) ?: return null
			val current = container.childFragmentManager.findCurrentPagerFragment(pager) as? FavouritesListFragment
			return container.takeIf {
				current?.categoryId == categoryId && current.isListWorkActive &&
					container.childFragmentManager.fragments.filterIsInstance<FavouritesListFragment>().count { it.isListWorkActive } == 1
			}
		}

		ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { normalScenario ->
			var selectedNormal: FavouritesContainerFragment? = null
			await {
				normalScenario.onActivity { selectedNormal = selectedContainer(it, normalCategory) }
				selectedNormal != null
			}
			val normalContainer = checkNotNull(selectedNormal)
			val privateIntent = Intent(context, FavouritesActivity::class.java)
				.putExtra(EXTRA_FAVOURITE_SPACE, privateSpace.dbValue)
			var privateActivity: FavouritesActivity? = null
			try {
				// Start from Normal so its activity and pager stay in the same back stack.
				normalScenario.onActivity { it.startActivity(privateIntent) }
				await {
					var ready = false
					instrumentation.runOnMainSync {
						privateActivity = ActivityLifecycleMonitorRegistry.getInstance()
							.getActivitiesInStage(Stage.RESUMED).filterIsInstance<FavouritesActivity>().singleOrNull()
						ready = privateActivity?.let { selectedContainer(it, privateCategory) } != null
					}
					ready
				}
				assertEquals(privateCategory, types.getLastCategoryId(type, privateSpace))

				// Mirror completion at the ownership index boundary while the Normal view is retained.
				val root = checkNotNull(destinations.effectiveRoot(normal))
				val downloadDir = File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME)
				runBlocking {
					database.getFavouriteDownloadIndexDao().upsert(
						listOf(FavouriteDownloadIndexEntity(manga.id, normal.dbValue, File(downloadDir, "badge-fixture.cbz").absolutePath)),
					)
				}
				await {
					var count: Int? = null
					instrumentation.runOnMainSync {
						val pager = normalContainer.view?.findViewById<ViewPager2>(R.id.pager)
						val adapter = pager?.adapter as? FavouritesContainerAdapter
						count = adapter?.let { rows ->
							(0 until rows.itemCount).asSequence().map(rows::getItem)
								.firstOrNull { it.id == DOWNLOADED_FAVOURITES_CATEGORY_ID }?.count
						}
					}
					count == 1
				}
				assertEquals("Normal badge refresh changed the Private category", privateCategory, types.getLastCategoryId(type, privateSpace))
				assertEquals(normalCategory, types.getLastCategoryId(type, normal))
			} finally {
				instrumentation.runOnMainSync { privateActivity?.finish() }
				instrumentation.waitForIdleSync()
			}
		}
	}

	@Test fun mainFavouritesNavigationAllCountsAndVirtualShelvesFollowSetSelection() {
		val first = categoryIds.getValue(FavouriteSpace.NORMAL)[0]
		val second = categoryIds.getValue(FavouriteSpace.NORMAL)[1]
		runBlocking {
			repository.updateCategoryMemberships(listOf(manga), mapOf(first[0] to true, first[1] to true))
			repository.updateCategoryMemberships(listOf(otherManga), mapOf(second[0] to true))
		}
		ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
			val container = AtomicReference<FavouritesContainerFragment?>()
			await { scenario.onActivity { activity -> container.set(descendants(activity.supportFragmentManager.fragments).filterIsInstance<FavouritesContainerFragment>().firstOrNull()) }; container.get()?.view != null }
			val model = AtomicReference<FavouritesContainerViewModel>()
			scenario.onActivity { model.set(ViewModelProvider(container.get()!!)[FavouritesContainerViewModel::class.java]) }
			val before = runBlocking { withTimeout(30_000) { model.get().categories.filterNotNull().first { it.items.count { row -> row.id > 0 } == 80 && it.items.firstOrNull { row -> row.id == 0L }?.count == 1 }.items } }
			assertTrue(before.any { it.id == DOWNLOADED_FAVOURITES_CATEGORY_ID })
			assertTrue(before.any { it.id == LOCAL_FAVOURITES_CATEGORY_ID })
			scenario.onActivity { assertNavigationGeometry(it, tabsMode = true) }
			capture("normal-manga-tabs")
			scenario.onActivity { it.findViewById<android.view.View>(R.id.button_category_set).performClick() }
			tapNativeMenu("Second")
			val after = runBlocking { withTimeout(30_000) { model.get().categories.filterNotNull().first { it.items.count { row -> row.id > 0 } == 15 && it.items.firstOrNull { row -> row.id == 0L }?.count == 1 }.items } }
			assertEquals(second.toSet(), after.filter { it.id > 0 }.map { it.id }.toSet())
			assertTrue(after.any { it.id == DOWNLOADED_FAVOURITES_CATEGORY_ID })
			assertTrue(after.any { it.id == LOCAL_FAVOURITES_CATEGORY_ID })
			val allModel = AtomicReference<FavouritesListViewModel?>()
			await { scenario.onActivity {
				allModel.set(descendants(container.get()!!.childFragmentManager.fragments).filterIsInstance<FavouritesListFragment>().map { ViewModelProvider(it)[FavouritesListViewModel::class.java] }.firstOrNull { it.categoryId == 0L })
			}; allModel.get() != null }
			assertEquals(setOf(otherManga.id), runBlocking { allModel.get()!!.getAllSelectableIds() })
			instrumentation.runOnMainSync { display.setShowCategoryTabs(FavouriteContentType.MANGA, false) }
			await { var ready = false; scenario.onActivity { ready = it.findViewById<android.view.View>(R.id.button_category_picker).isShown }; ready }
			scenario.onActivity { assertNavigationGeometry(it, tabsMode = false) }
			capture("normal-manga-picker")
			scenario.onActivity { activity ->
				val mode = checkNotNull(activity.startSupportActionMode(object : androidx.appcompat.view.ActionMode.Callback {
					override fun onCreateActionMode(mode: androidx.appcompat.view.ActionMode, menu: android.view.Menu) = true
					override fun onPrepareActionMode(mode: androidx.appcompat.view.ActionMode, menu: android.view.Menu) = false
					override fun onActionItemClicked(mode: androidx.appcompat.view.ActionMode, item: android.view.MenuItem) = false
					override fun onDestroyActionMode(mode: androidx.appcompat.view.ActionMode) = Unit
				}))
				container.get()!!.onActionModeStarted(mode)
				assertFalse(activity.findViewById<android.view.View>(R.id.button_category_set).isEnabled)
				assertFalse(activity.findViewById<android.view.View>(R.id.button_category_set_collapse).isEnabled)
				assertFalse(activity.findViewById<android.view.View>(R.id.button_category_picker).isEnabled)
				container.get()!!.onActionModeFinished(mode)
				mode.finish()
				assertTrue(activity.findViewById<android.view.View>(R.id.button_category_set).isEnabled)
				assertTrue(activity.findViewById<android.view.View>(R.id.button_category_set_collapse).isEnabled)
			}
			assertEquals(setOf(first[0], first[1]), memberships())
			scenario.onActivity { it.findViewById<android.view.View>(R.id.button_category_set).performClick() }
			tapNativeMenu("Utama")
			await { model.get().categories.value?.items?.count { it.id > 0 } == 80 }
			await { runBlocking { allModel.get()!!.getAllSelectableIds() == setOf(manga.id) }
			}
		}
	}
	@Test fun managementContextCountsPrivateIsolationAndCategoryRoute() {
		val space = FavouriteSpace.PRIVATE
		val normal = sets.getValue(FavouriteSpace.NORMAL)[0]
		val first = sets.getValue(space)[0]
		val second = sets.getValue(space)[1]
		runBlocking { repository.renameSet(normal.setId, "NORMAL_ONLY_SECRET", FavouriteSpace.NORMAL) }
		types.setCategoryType(categoryIds.getValue(space)[1][0], FavouriteContentType.NOVEL)
		selection.select(first, space, FavouriteContentType.MANGA)
		selection.select(second, space, FavouriteContentType.NOVEL)
		types.setSelectedType(FavouriteContentType.NOVEL, space)
		launch(space).use { scenario ->
			scenario.onActivity { org.koitharu.kotatsu.favourites.ui.sets.showCategorySets(it.supportFragmentManager, space) }
			await { compose.onAllNodesWithTag("set-row:${second.setId}").fetchSemanticsNodes().isNotEmpty() }
			compose.onNodeWithTag("set-row:${second.setId}").assertIsSelected()
			compose.onNodeWithTag("set-row:${first.setId}").assertIsNotSelected()
			// The second Set holds 14 Manga categories and 1 Novel category: breakdown, not a mixed total.
			compose.onNodeWithText(context.getString(R.string.category_set_category_breakdown, 14, 1)).assertIsDisplayed()
			compose.onNodeWithText("NORMAL_ONLY_SECRET").assertDoesNotExist()
			scenario.onActivity { activity ->
				val sheet = activity.supportFragmentManager.findFragmentByTag("category_sets") as org.koitharu.kotatsu.favourites.ui.sets.CategorySetsDialog
				assertTrue(sheet.dialog is com.google.android.material.bottomsheet.BottomSheetDialog)
				assertTrue(sheet.dialog!!.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
				assertEquals(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED, (sheet.dialog as com.google.android.material.bottomsheet.BottomSheetDialog).behavior.state)
			}
			captureSecureFixture("private-fixture-management", scenario, "category_sets")
			compose.onNodeWithTag("set-overflow:${first.setId}").performClick()
			compose.onNodeWithTag("set-categories:${first.setId}").performClick()
			await {
				var routed = false
				instrumentation.runOnMainSync {
					val manager = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<FavouriteCategoriesActivity>().firstOrNull()
					if (manager != null && manager.intent.getLongExtra(EXTRA_FAVOURITE_SET_ID, -1) == first.setId) {
						val model = ViewModelProvider(manager)[org.koitharu.kotatsu.favourites.ui.categories.FavouritesCategoriesViewModel::class.java]
						routed = model.activeSet.value?.setId == first.setId && model.favouriteSpace == space && model.selectedContentType == FavouriteContentType.NOVEL
					}
				}
				routed
			}
			assertEquals(normal.setId, runBlocking { selection.observe(FavouriteSpace.NORMAL, kotlinx.coroutines.flow.flowOf(FavouriteContentType.MANGA)).first().setId })
			// Opening the categories screen for a Set scopes that screen only; the global
			// selection still points at the Set chosen before (second).
			assertEquals(second.setId, runBlocking { selection.observe(space, kotlinx.coroutines.flow.flowOf(FavouriteContentType.MANGA)).first().setId })
			instrumentation.runOnMainSync {
				ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<FavouriteCategoriesActivity>().filter { it.intent.hasExtra(EXTRA_FAVOURITE_SET_ID) }.forEach { it.finish() }
			}
		}
	}

	@Test fun manageSetsGlassUsesCustomRedAndEmeraldInLightAndDark() {
		val space = FavouriteSpace.NORMAL
		val id = sets.getValue(space).first().setId
		val title = "📚🌸 " + "Koleksi favorit ".repeat(12).trim()
		runBlocking { repository.renameSet(id, title, space) }
		settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
		settings.isMiyorareCustomBackgroundColorSync = false
		assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
		for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
			settings.setMiyorareThemePreset(preset)
			launch().use { scenario ->
				scenario.onActivity { showCategorySets(it.supportFragmentManager, space) }
				awaitSelected("set-row:$id")
				for (dark in listOf(false, true)) for (wallpaper in listOf(Color.White, Color.Black)) {
					val key = "glass-$preset-$dark-${wallpaper.toArgb()}"
					lateinit var host: ComposeView
					scenario.onActivity { activity ->
						val sheet = activity.supportFragmentManager.findFragmentByTag("category_sets") as CategorySetsDialog
						host = sheet.requireView() as ComposeView
						// Exercise the real sheet and its ViewModel without changing device settings or wallpaper.
						host.setContent {
							MiyorareThemePreview(dark) {
								val density = Density(LocalDensity.current.density, if (dark) 1.45f else 1f)
								CompositionLocalProvider(
									LocalDensity provides density,
									LocalLayoutDirection provides if (dark) LayoutDirection.Rtl else LayoutDirection.Ltr,
								) {
									Box(Modifier.testTag(key).widthIn(max = if (dark) 320.dp else 420.dp).background(wallpaper)) {
										sheet.ManageSetsSheet()
									}
								}
							}
						}
					}
					await { compose.onAllNodesWithTag(key).fetchSemanticsNodes().isNotEmpty() }
					awaitSelected("set-row:$id")
					compose.waitForIdle()
					fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
						.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
					val badge = bounds("set-active-badge")
					val name = bounds("set-title:$id")
					val menu = bounds("set-overflow:$id")
					val drag = bounds("set-drag:$id")
					assertFalse(key, name.overlaps(badge) || name.overlaps(menu) || badge.overlaps(menu))
					assertTrue(key, if (dark) drag.left > menu.right && badge.top >= name.bottom else drag.right < menu.left)
					compose.onNodeWithTag("set-title:$id", useUnmergedTree = true).assertTextEquals(title)
					compose.onNodeWithTag("set-drag:$id").assertContentDescriptionEquals(context.getString(R.string.category_set_drag, title))
					compose.onNodeWithTag("set-overflow:$id").assertContentDescriptionEquals(context.getString(R.string.category_set_overflow, title))
					compose.onNodeWithTag("set-close").assertContentDescriptionEquals(context.getString(R.string.close))
					compose.onNodeWithTag("set-create").assertTextEquals(context.getString(R.string.category_set_create_new))
					compose.onNodeWithTag("set-done").assertTextEquals(context.getString(R.string.done))
					val primary = miyorareThemeColors(
						preset, "#FF0000", darkTheme = dark, amoled = false,
						effectLevel = org.koitharu.kotatsu.core.prefs.VisualEffectLevel.BALANCED,
					).visualPalette.primary.toArgb()
					val bitmap = compose.runOnIdle { host.drawToBitmap() }
					try {
						// Inspect the actual top stroke on the card and dashed button, not their icons.
						for (tag in listOf("set-row:$id", "set-active-badge", "set-create", "set-done")) {
							val rect = bounds(tag)
							val stroke = tag == "set-create" || tag == "set-row:$id"
							val y0 = rect.top.toInt()
							val y1 = if (stroke) y0 + (4 * compose.density.density).toInt() else rect.bottom.toInt()
							val hits = (y0 until y1).sumOf { y ->
								(rect.left.toInt() until rect.right.toInt()).count { x ->
									val pixel = bitmap.getPixel(x, y)
									absChannelDifference(pixel, primary) <= 6
								}
							}
							assertTrue("$key $tag primary pixels=$hits", hits > rect.width / 5)
						}
						for (tag in listOf("set-title:$id", "set-count:$id")) {
							val rect = bounds(tag)
							var light = 0.0
							var shade = 1.0
							for (y in rect.top.toInt() until rect.bottom.toInt()) {
								for (x in rect.left.toInt() until rect.right.toInt()) {
									val value = androidx.core.graphics.ColorUtils.calculateLuminance(bitmap.getPixel(x, y))
									light = maxOf(light, value)
									shade = minOf(shade, value)
								}
							}
							assertTrue("$key $tag", (light + 0.05) / (shade + 0.05) >= 4.5)
						}
					} finally { bitmap.recycle() }
				}
			}
		}
	}

	private fun absChannelDifference(a: Int, b: Int): Int = maxOf(
		kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)),
		kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)),
		kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b)),
	)

	@Test fun manySetsScrollAndCloseDoneAndSwipeDismiss() {
		val space = FavouriteSpace.NORMAL
		val extra = runBlocking { (1..10).map { repository.createSet("Archive $it with a very long collection name", space) } }
		launch().use { scenario ->
			fun open() {
				scenario.onActivity { org.koitharu.kotatsu.favourites.ui.sets.showCategorySets(it.supportFragmentManager, space) }
				await { compose.onAllNodesWithTag("category-sets-sheet").fetchSemanticsNodes().isNotEmpty() }
			}
			fun closed() = await { var absent = false; scenario.onActivity { absent = it.supportFragmentManager.findFragmentByTag("category_sets") == null }; absent }
			open()
			val first = sets.getValue(space)[0]
			val viewport = compose.onNodeWithTag("set-list").fetchSemanticsNode().boundsInRoot
			val handleBounds = compose.onNodeWithTag("set-drag:${first.setId}").fetchSemanticsNode().boundsInRoot
			compose.onNodeWithTag("set-drag:${first.setId}").performTouchInput {
				swipe(center, center.copy(y = viewport.bottom - handleBounds.top - 4f), durationMillis = 2000)
			}
			await { runBlocking { repository.getSets(space).indexOfFirst { it.setId == first.setId } > 2 } }
			compose.onNodeWithTag("set-overflow:${extra.last().setId}").performScrollTo().assertIsDisplayed().performClick()
			compose.onNodeWithTag("set-rename:${extra.last().setId}").assertIsDisplayed()
			compose.onNodeWithTag("set-rename:${extra.last().setId}").performClick()
			compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
			capture("manage-many-sets-long-names")
			compose.onNodeWithTag("set-done").assertIsDisplayed().performClick()
			closed()
			open()
			compose.onNodeWithTag("set-close").performClick()
			closed()
			open()
			swipeCategorySetsSheetDown(scenario)
			closed()
		}
	}

	@Test fun landscapeFavouritesPagerPagesStayFullWidthWhileScrollingTopTwoRowsAndRotating() {
		val category = categoryIds.getValue(FavouriteSpace.NORMAL)[0][0]
		val items = (0 until 65).map { index ->
			manga.copy(id = 9_930_000L + index, title = "LANDSCAPE_GRID_$index")
		}
		runBlocking { repository.updateCategoryMemberships(items, mapOf(category to true)) }
		ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
			fun inspect(orientation: Int): Boolean {
				var ready = false
				scenario.onActivity { activity ->
					val container = descendants(activity.supportFragmentManager.fragments)
						.filterIsInstance<FavouritesContainerFragment>().firstOrNull()
					val pager = container?.view?.findViewById<ViewPager2>(R.id.pager)
					val list = if (container != null && pager != null) {
						container.childFragmentManager.findCurrentPagerFragment(pager) as? FavouritesListFragment
					} else null
					val grid = list?.recyclerView as? FastScrollRecyclerView
					if (activity.resources.configuration.orientation == orientation && pager != null &&
						grid != null && pager.width > 0 && grid.width > 0) {
						val inner = pager.getChildAt(0) as RecyclerView
						assertTrue("Keep the original nested-list workaround in both orientations",
							grid.isVP2BugWorkaroundEnabled)
						val expectedInnerLayoutWidth = if (
							Build.VERSION.SDK_INT >= 36 && orientation == AndroidConfiguration.ORIENTATION_LANDSCAPE
						) pager.width - pager.paddingLeft - pager.paddingRight else ViewGroup.LayoutParams.MATCH_PARENT
						assertEquals("Only Android 16 landscape uses exact internal pager width",
							expectedInnerLayoutWidth, inner.layoutParams.width)
						assertEquals("Pager's RecyclerView must fill the pager", pager.width, inner.width)
						assertEquals("Pager's measured viewport must match its laid-out viewport",
							pager.width, inner.measuredWidth)
						assertEquals("Favourites grid must fill its page", pager.width, grid.width)
						assertTrue("Unexpected extra horizontal category pages: ${inner.childCount}",
							inner.childCount in 1..5)
						for (index in 0 until inner.childCount) {
							assertEquals("Page holder $index must fill its pager, not shrink to cover width",
								pager.width, inner.getChildAt(index).width)
						}
						grid.scrollBy(0, 120)
						grid.requestLayout()
						ready = true
					}
				}
				return ready
			}
			scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
			await { inspect(AndroidConfiguration.ORIENTATION_PORTRAIT) }
			scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
			await { inspect(AndroidConfiguration.ORIENTATION_LANDSCAPE) }
			// Repeatedly cross the first two three-cover rows; then return and cross again.
			repeat(12) {
				instrumentation.waitForIdleSync()
				assertTrue("Favourites lost its full-width page on the initial top-row scroll",
					inspect(AndroidConfiguration.ORIENTATION_LANDSCAPE))
			}
			scenario.onActivity { activity ->
				val container = descendants(activity.supportFragmentManager.fragments)
					.filterIsInstance<FavouritesContainerFragment>().firstOrNull()
				val pager = container?.view?.findViewById<ViewPager2>(R.id.pager)
				if (container != null && pager != null) {
					(container.childFragmentManager.findCurrentPagerFragment(pager) as? FavouritesListFragment)
						?.recyclerView?.scrollToPosition(0)
				}
			}
			repeat(12) {
				instrumentation.waitForIdleSync()
				assertTrue("Favourites lost its full-width page when returning to the top",
					inspect(AndroidConfiguration.ORIENTATION_LANDSCAPE))
			}
			scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
			await { inspect(AndroidConfiguration.ORIENTATION_PORTRAIT) }
		}
	}

	@Test fun longAndEmptySetRemainNavigableAcrossContentTypesAndWidths() {
		val space = FavouriteSpace.NORMAL
		val longName = "A very long category Set title that must leave categories usable"
		val empty = runBlocking { repository.createSet(longName, space) }
		ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
			awaitWindowFocus(scenario)
			val container = AtomicReference<FavouritesContainerFragment?>()
			val model = AtomicReference<FavouritesContainerViewModel>()
			for (style in org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle.entries) {
				scenario.onActivity { settings.setMiyorareDesignStyle(style) }
				// BaseActivity applies the design overlay in onCreate, as in the actual settings flow.
				scenario.recreate()
				awaitWindowFocus(scenario)
				await { scenario.onActivity { container.set(descendants(it.supportFragmentManager.fragments).filterIsInstance<FavouritesContainerFragment>().firstOrNull()) }; container.get()?.view != null }
				scenario.onActivity { model.set(ViewModelProvider(container.get()!!)[FavouritesContainerViewModel::class.java]) }
				await { model.get().activeSet.value != null }
				for (type in FavouriteContentType.entries) {
					instrumentation.runOnMainSync { types.setSelectedType(type, space); selection.select(empty, space, type) }
					await { var ready = false; scenario.onActivity { ready = it.findViewById<android.widget.TextView>(R.id.button_category_set)?.text?.toString() == longName }; ready }
					for (tabs in listOf(true, false)) {
						instrumentation.runOnMainSync { display.setShowCategoryTabs(type, tabs) }
						// Empty Sets keep the chip even if the existing empty state hides all category entries.
						scenario.onActivity { activity ->
							val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
							assertTrue(chip.isShown)
							assertEquals(longName, chip.text.toString())
							assertEquals(context.getString(R.string.category_set_accessibility, longName), chip.contentDescription)
						}
						capture("empty-set-$style-$type-tabs-$tabs")
						scenario.onActivity { assertTrue(it.findViewById<android.view.View>(R.id.button_category_set).performClick()) }
						await { instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Utama")?.isNotEmpty() == true }
						tapNativeMenu("Utama")
						await { var ready = false; scenario.onActivity { ready = it.findViewById<android.widget.TextView>(R.id.button_category_set)?.text == "Utama" }; ready }
						instrumentation.runOnMainSync { selection.select(empty, space, type) }
						await { var ready = false; scenario.onActivity { ready = it.findViewById<android.widget.TextView>(R.id.button_category_set)?.text == longName }; ready }
					}
				}
			}
			runBlocking { repository.renameSet(sets.getValue(space)[0].setId, longName + " populated", space) }
			// Populated Set: measure the actual navigation row at narrow, reference and landscape widths.
			instrumentation.runOnMainSync { types.setSelectedType(FavouriteContentType.MANGA, space); selection.select(sets.getValue(space)[0], space, FavouriteContentType.MANGA) }
			await { model.get().categories.value?.items?.count { it.id > 0 } == 80 }
			await {
				var ready = false
				scenario.onActivity { ready = it.findViewById<android.widget.TextView>(R.id.button_category_set)?.text?.toString() == longName + " populated" }
				ready
			}
			for (widthDp in listOf(320, 432, 720)) {
				for (tabs in listOf(true, false)) {
					instrumentation.runOnMainSync { display.setShowCategoryTabs(FavouriteContentType.MANGA, tabs) }
					await { var ready = false; scenario.onActivity { ready = it.findViewById<android.view.View>(if (tabs) R.id.tabs else R.id.button_category_picker).isShown }; ready }
					scenario.onActivity { activity ->
						val row = activity.findViewById<org.koitharu.kotatsu.favourites.ui.container.CategoryNavigationRow>(R.id.category_navigation_row)
						val originalWidth = row.width
						val heightSpec = android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
						val width = (widthDp * activity.resources.displayMetrics.density).toInt()
						row.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY), heightSpec)
						row.layout(0, 0, width, row.measuredHeight)
						val chip = row.findViewById<android.widget.TextView>(R.id.button_category_set)
						val category = row.findViewById<android.view.View>(if (tabs) R.id.tabs else R.id.button_category_picker)
						assertTrue(chip.right <= category.left)
						assertTrue(category.width > chip.width)
						val expandedWidth = category.width
						val originalTextSize = chip.textSize
						try {
							chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, originalTextSize * 1.5f)
							row.setMenuSetCollapsed(true)
							row.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY), heightSpec)
							row.layout(0, 0, width, row.measuredHeight)
							val toggle = row.findViewById<android.view.View>(R.id.button_category_set_collapse)
							assertEquals(chip.minWidth, chip.width)
							assertTrue(category.width > expandedWidth)
							assertTrue(chip.right <= toggle.left && toggle.right <= category.left)
							assertTrue(chip.text.isEmpty())
							assertEquals(context.getString(R.string.category_set_accessibility, longName + " populated"), chip.contentDescription)
							row.setMenuSetCollapsed(false)
							row.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY), heightSpec)
							row.layout(0, 0, width, row.measuredHeight)
							assertEquals(longName + " populated", chip.text.toString())
							assertTrue(chip.right <= toggle.left && toggle.right <= category.left)
						} finally {
							row.setMenuSetCollapsed(false)
							chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, originalTextSize)
						}
						row.measure(android.view.View.MeasureSpec.makeMeasureSpec(originalWidth, android.view.View.MeasureSpec.EXACTLY), heightSpec)
						row.requestLayout()
					}
				}
			}
			capture("long-set-picker")
		}
	}

	@Test fun normalMenuSetCollapsePreservesNavigationAndPersistsAcrossContentTypes() {
		val space = FavouriteSpace.NORMAL
		val first = sets.getValue(space)[0]
		val category = categoryIds.getValue(space)[0][3]
		val title = "A long Set title for the collapse regression"
		runBlocking {
			repository.renameSet(first.setId, title, space)
			repository.updateCategoryMemberships(listOf(manga), mapOf(category to true))
		}
		types.setLastCategoryId(FavouriteContentType.MANGA, category, space)
		val beforeMemberships = memberships()
		display.setMenuSetCollapsed(FavouriteSpace.NORMAL, false)
		val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
		try {
			ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
				awaitWindowFocus(scenario)
				fun chipText(expected: String) = await {
					var ready = false
					scenario.onActivity { activity ->
						val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
						ready = chip?.isShown == true && chip.text.toString() == expected
					}
					ready
				}
				chipText(title)
				assertFalse(prefs.getBoolean(FavouriteDisplayPreferences.KEY_MENU_SET_COLLAPSED, false))
				var initialWidth = 0
				var initialPage = -1
				await {
					var ready = false
					scenario.onActivity { activity ->
						val tabs = activity.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabs)
						val pager = activity.findViewById<ViewPager2>(R.id.pager)
						val adapter = pager.adapter as? FavouritesContainerAdapter
						ready = tabs.isShown && tabs.width > 0 && adapter != null &&
							pager.currentItem < adapter.itemCount && adapter.getItem(pager.currentItem).id == category
						if (ready) {
							initialWidth = tabs.width
							initialPage = pager.currentItem
						}
					}
					ready
				}
				scenario.onActivity { activity ->
					val toggle = activity.findViewById<android.view.View>(R.id.button_category_set_collapse)
					assertTrue(toggle.isShown)
					assertEquals(context.getString(R.string.menu_set_collapse), toggle.contentDescription)
					assertTrue(toggle.performClick())
				}
				chipText("")
				await {
					var ready = false
					scenario.onActivity { activity ->
						val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
						ready = chip.width == chip.minWidth &&
							activity.findViewById<android.view.View>(R.id.tabs).width > initialWidth
					}
					ready
				}
				scenario.onActivity { activity ->
					val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
					val toggle = activity.findViewById<android.view.View>(R.id.button_category_set_collapse)
					assertTrue((chip.width + toggle.width) / activity.resources.displayMetrics.density <= 80f)
					assertEquals(context.getString(R.string.category_set_accessibility, title), chip.contentDescription)
					assertEquals(initialPage, activity.findViewById<ViewPager2>(R.id.pager).currentItem)
					assertEquals(initialPage, activity.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabs).selectedTabPosition)
				}
				assertEquals(category, types.getLastCategoryId(FavouriteContentType.MANGA, space))
				assertEquals(beforeMemberships, memberships())
				assertTrue(prefs.getBoolean(FavouriteDisplayPreferences.KEY_MENU_SET_COLLAPSED, false))

				// The same presentation preference follows both shelves without changing their Set selection.
				scenario.onActivity { types.setSelectedType(FavouriteContentType.NOVEL, space) }
				await {
					var ready = false
					scenario.onActivity { activity ->
						val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
						ready = chip.text.isEmpty() && chip.contentDescription == context.getString(R.string.category_set_accessibility, title)
					}
					ready
				}
				scenario.onActivity { types.setSelectedType(FavouriteContentType.MANGA, space) }
				await {
					var ready = false
					scenario.onActivity { activity ->
						val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
						ready = chip.text.isEmpty() && chip.contentDescription == context.getString(R.string.category_set_accessibility, title)
					}
					ready
				}
				scenario.recreate()
				awaitWindowFocus(scenario)
				chipText("")
				await {
					var ready = false
					scenario.onActivity { activity ->
						val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
						ready = chip?.contentDescription == context.getString(R.string.category_set_accessibility, title) && chip.width == chip.minWidth
					}
					ready
				}
				scenario.onActivity { activity ->
					assertTrue(activity.findViewById<android.view.View>(R.id.button_category_set).performClick())
				}
				await { instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(title)?.isNotEmpty() == true }
				val popupWindow = instrumentation.uiAutomation.rootInActiveWindow
				val activeRow = popupWindow.findAccessibilityNodeInfosByText(title).first { it.text?.toString() == title }
				assertTrue(activeRow.isCheckable)
				assertTrue(activeRow.isChecked)
				val bounds = android.graphics.Rect()
				activeRow.getBoundsInScreen(bounds)
				assertTrue(bounds.width() / context.resources.displayMetrics.density <= 200f)
				val manageTitle = context.getString(R.string.category_set_manage)
				val manageRow = popupWindow.findAccessibilityNodeInfosByText(manageTitle).first { it.text?.toString() == manageTitle }
				assertFalse(manageRow.isCheckable)
				tapNativeMenu("Second")
				await {
					var ready = false
					scenario.onActivity { activity ->
						val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
						ready = chip.text.isEmpty() && chip.contentDescription == context.getString(R.string.category_set_accessibility, "Second")
					}
					ready
				}
				scenario.onActivity { activity ->
					assertTrue(activity.findViewById<android.view.View>(R.id.button_category_set_collapse).performClick())
				}
				chipText("Second")
				assertFalse(prefs.getBoolean(FavouriteDisplayPreferences.KEY_MENU_SET_COLLAPSED, true))
				assertEquals(beforeMemberships, memberships())
			}
		} finally {
			display.setMenuSetCollapsed(FavouriteSpace.NORMAL, false)
		}
	}

	@Test fun privateFavouritesUsesIntegratedRailForMangaAndNovelWithoutNormalNames() {
		val space = FavouriteSpace.PRIVATE
		fun normalTabs() = FavouriteContentType.entries.associateWith { display.current(it, FavouriteSpace.NORMAL).showCategoryTabs }
		val before = normalTabs()
		val selected = sets.getValue(space)[1]
		runBlocking { repository.renameSet(sets.getValue(FavouriteSpace.NORMAL)[0].setId, "NORMAL_ONLY", FavouriteSpace.NORMAL) }
		types.setCategoryType(categoryIds.getValue(space)[1][0], FavouriteContentType.NOVEL)
		for (type in FavouriteContentType.entries) selection.select(selected, space, type)
		ActivityScenario.launch<FavouritesActivity>(Intent(context, FavouritesActivity::class.java).putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue)).use { scenario ->
			awaitWindowFocus(scenario)
			for (type in FavouriteContentType.entries) {
				instrumentation.runOnMainSync { types.setSelectedType(type, space) }
				for (tabs in listOf(true, false)) {
					instrumentation.runOnMainSync { display.setShowCategoryTabs(type, tabs, space) }
					await {
						var ready = false
						scenario.onActivity { activity ->
							ready = activity.findViewById<android.widget.TextView>(R.id.button_category_set)?.text == "Second" && activity.findViewById<android.view.View>(if (tabs) R.id.tabs else R.id.button_category_picker)?.isShown == true
						}
						ready
					}
					scenario.onActivity { activity ->
						assertEquals(tabs, display.current(type, space).showCategoryTabs)
						assertEquals(before, normalTabs())
						assertNavigationGeometry(activity, tabs)
						assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
						assertTrue(activity.findViewById<android.view.View>(R.id.private_search).isShown)
						assertTrue(activity.findViewById<android.view.View>(R.id.button_category_set_collapse).isShown)
					}
					captureSecureFixture("private-fixture-$type-tabs-$tabs", scenario)
				}
			}
		}
	}

	@Test fun privateMenuSetCollapseIsIndependentAndKeepsTheSecureSetPicker() {
		val normal = FavouriteSpace.NORMAL
		val space = FavouriteSpace.PRIVATE
		val privateSet = sets.getValue(space)[1]
		val privateTitle = "PRIVATE_FIXTURE_SECOND"
		runBlocking {
			repository.renameSet(sets.getValue(normal)[0].setId, "NORMAL_ONLY", normal)
			repository.renameSet(privateSet.setId, privateTitle, space)
			repository.updateCategoryMemberships(listOf(manga), mapOf(categoryIds.getValue(space)[1][1] to true), space)
		}
		val novelCategory = categoryIds.getValue(space)[1][0]
		types.setCategoryType(novelCategory, FavouriteContentType.NOVEL)
		for (type in FavouriteContentType.entries) selection.select(privateSet, space, type)
		val originalNormalMemberships = memberships(normal)
		val originalPrivateMemberships = memberships(space)
		val privateFile = File(context.noBackupFilesDir, FavouriteDisplayPreferences.PRIVATE_MENU_SET_FILE)
		try {
			display.setMenuSetCollapsed(normal, true)
			assertFalse(display.menuSetCollapsed(space).value)
			ActivityScenario.launch<FavouritesActivity>(Intent(context, FavouritesActivity::class.java).putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue)).use { scenario ->
				awaitWindowFocus(scenario)
				fun awaitChip(collapsed: Boolean) = await {
					var ready = false
					scenario.onActivity { activity ->
						val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
						ready = chip?.isShown == true &&
							chip.contentDescription == context.getString(R.string.category_set_accessibility, privateTitle) &&
							chip.text.toString() == (if (collapsed) "" else privateTitle)
					}
					ready
				}
				awaitChip(false)
				scenario.onActivity { activity ->
					assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
					assertTrue(activity.findViewById<android.view.View>(R.id.button_category_set_collapse).performClick())
				}
				awaitChip(true)
				assertArrayEquals(byteArrayOf(1), privateFile.readBytes())
				assertTrue(display.menuSetCollapsed(normal).value)
				scenario.onActivity { display.setMenuSetCollapsed(normal, false) }
				awaitChip(true)
				assertFalse(display.menuSetCollapsed(normal).value)
				scenario.onActivity { types.setSelectedType(FavouriteContentType.NOVEL, space) }
				await {
					var ready = false
					scenario.onActivity { activity -> ready = activity.findViewById<com.google.android.material.button.MaterialButton>(R.id.button_content_novel)?.isChecked == true }
					ready
				}
				awaitChip(true)
				scenario.onActivity { activity ->
					assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
					assertTrue(activity.findViewById<android.view.View>(R.id.button_category_set).performClick())
				}
				await { instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(privateTitle)?.isNotEmpty() == true }
				val popupWindow = instrumentation.uiAutomation.rootInActiveWindow
				assertTrue(popupWindow.findAccessibilityNodeInfosByText("NORMAL_ONLY").isEmpty())
				val activeRow = popupWindow.findAccessibilityNodeInfosByText(privateTitle).first { it.text?.toString() == privateTitle }
				assertTrue(activeRow.isCheckable)
				assertTrue(activeRow.isChecked)
				val manageTitle = context.getString(R.string.category_set_manage)
				val manageRow = popupWindow.findAccessibilityNodeInfosByText(manageTitle).first { it.text?.toString() == manageTitle }
				assertFalse(manageRow.isCheckable)
				tapNativeMenu(privateTitle)
				awaitChip(true)
				// Reconstruct the preferences from persistent storage; a fresh process reads these same files.
				assertFalse(settings.getAllValues().containsKey(FavouriteDisplayPreferences.PRIVATE_MENU_SET_FILE))
				// Native restore writes only default preferences, not the device-local Private file.
				settings.upsertAll(mapOf(FavouriteDisplayPreferences.KEY_MENU_SET_COLLAPSED to false))
				val restored = FavouriteDisplayPreferences(context, settings, types)
				assertTrue(restored.menuSetCollapsed(space).value)
				assertFalse(restored.menuSetCollapsed(normal).value)
				scenario.onActivity { display.setMenuSetCollapsed(normal, true) }
				awaitChip(true)
				scenario.onActivity { activity ->
					assertTrue(activity.findViewById<android.view.View>(R.id.button_category_set_collapse).performClick())
					assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
				}
				awaitChip(false)
				assertArrayEquals(byteArrayOf(0), privateFile.readBytes())
				assertTrue(display.menuSetCollapsed(normal).value)
				assertEquals(originalNormalMemberships, memberships(normal))
				assertEquals(originalPrivateMemberships, memberships(space))
			}
		} finally {
			for (workspace in FavouriteSpace.entries) display.setMenuSetCollapsed(workspace, false)
		}
	}

	@Test fun renderedModernLightDarkAndNarrowPhoneEvidence() {
		val initialNight = androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode()
		runBlocking { repository.updateCategoryMemberships(listOf(manga), mapOf(categoryIds.getValue(FavouriteSpace.NORMAL)[0][0] to true)) }
		try {
			for (night in listOf(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO, androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES)) {
				instrumentation.runOnMainSync { androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(night) }
				ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
					scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
					await { var portrait = false; scenario.onActivity { portrait = it.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT }; portrait }
					awaitWindowFocus(scenario)
					for (tabs in listOf(true, false)) {
						instrumentation.runOnMainSync { display.setShowCategoryTabs(FavouriteContentType.MANGA, tabs) }
						await { var ready = false; scenario.onActivity { ready = it.findViewById<android.view.View>(if (tabs) R.id.tabs else R.id.button_category_picker)?.isShown == true }; ready }
						scenario.onActivity { assertNavigationGeometry(it, tabs) }
						capture("modern-night-$night-tabs-$tabs")
					}
					scenario.onActivity { activity ->
						activity.window.setLayout((320 * activity.resources.displayMetrics.density).toInt(), android.view.ViewGroup.LayoutParams.MATCH_PARENT)
					}
					await { var narrow = false; scenario.onActivity { narrow = it.findViewById<android.view.View>(R.id.category_navigation_row).width / it.resources.displayMetrics.density < 320 }; narrow }
					scenario.onActivity { assertNavigationGeometry(it, tabsMode = false) }
					capture("modern-night-$night-narrow-picker")
					scenario.onActivity { org.koitharu.kotatsu.favourites.ui.sets.showCategorySets(it.supportFragmentManager, FavouriteSpace.NORMAL) }
					await { compose.onAllNodesWithTag("set-row:${sets.getValue(FavouriteSpace.NORMAL)[0].setId}").fetchSemanticsNodes().isNotEmpty() }
					capture("modern-night-$night-management")
					compose.onNodeWithTag("set-done").performClick()
					scenario.onActivity { activity ->
						activity.window.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
						activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
					}
					awaitWindowFocus(scenario)
					await {
						var landscape = false
						scenario.onActivity { landscape = it.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && it.findViewById<android.view.View>(R.id.button_category_picker)?.isShown == true }
						landscape
					}
					scenario.onActivity { assertNavigationGeometry(it, tabsMode = false) }
					capture("modern-night-$night-landscape")
				}
			}
		} finally {
			instrumentation.restoreDefaultNightMode(initialNight)
		}
	}

	private fun tapNativeMenu(title: String) {
		// Capture the node inside the await: re-querying after it returns can
		// race the menu window being replaced and find no matching item.
		var node: android.view.accessibility.AccessibilityNodeInfo? = null
		try {
			await {
				node = instrumentation.uiAutomation.rootInActiveWindow
					?.findAccessibilityNodeInfosByText(title)
					?.firstOrNull { it.text?.toString() == title }
				node != null
			}
		} catch (error: ComposeTimeoutException) {
			throw AssertionError("Native menu item '$title' did not appear", error)
		}
		val bounds = android.graphics.Rect().also(checkNotNull(node)::getBoundsInScreen)
		assertFalse("Native menu item must be on screen", bounds.isEmpty)
		val downTime = android.os.SystemClock.uptimeMillis()
		for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
			val event = android.view.MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
			event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
			try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
		}
		instrumentation.waitForIdleSync()
	}

	private fun assertNavigationGeometry(activity: android.app.Activity, tabsMode: Boolean) {
		val chip = activity.findViewById<android.widget.TextView>(R.id.button_category_set)
		val category = activity.findViewById<android.view.View>(if (tabsMode) R.id.tabs else R.id.button_category_picker)
		assertTrue(chip.isShown)
		assertTrue(category.isShown)
		assertSame(chip.parent, category.parent)
		val chipBounds = android.graphics.Rect().also { assertTrue(chip.getGlobalVisibleRect(it)) }
		val categoryBounds = android.graphics.Rect().also { assertTrue(category.getGlobalVisibleRect(it)) }
		assertTrue("Set and categories share one vertical navigation band", chipBounds.top < categoryBounds.bottom && categoryBounds.top < chipBounds.bottom)
		assertTrue("Pinned Set precedes categories without overlap", chipBounds.right <= categoryBounds.left)
		assertTrue("Categories retain most of the rail width", categoryBounds.width() > chipBounds.width())
		assertEquals(1, chip.maxLines)
		assertEquals(android.text.TextUtils.TruncateAt.END, chip.ellipsize)
		if (tabsMode) assertEquals(com.google.android.material.tabs.TabLayout.MODE_SCROLLABLE, (category as com.google.android.material.tabs.TabLayout).tabMode)
	}

	private fun capture(name: String) {
		// Hybrid screens can be entirely Views. Flush Compose frames when present without
		// requiring a Compose root on the native rail; drag snapshots keep their manual clock.
		if (compose.mainClock.autoAdvance) compose.onAllNodes(isRoot()).fetchSemanticsNodes(atLeastOneRootRequired = false)
		instrumentation.waitForIdleSync()
		writeCapture(name, checkNotNull(instrumentation.uiAutomation.takeScreenshot()))
	}

	private fun <A : androidx.fragment.app.FragmentActivity> captureSecureFixture(name: String, scenario: ActivityScenario<A>, dialogTag: String? = null) {
		if (compose.mainClock.autoAdvance) compose.onAllNodes(isRoot()).fetchSemanticsNodes(atLeastOneRootRequired = false)
		instrumentation.waitForIdleSync()
		val bitmap = AtomicReference<android.graphics.Bitmap>()
		scenario.onActivity { activity ->
			val window = if (dialogTag == null) activity.window else {
				(activity.supportFragmentManager.findFragmentByTag(dialogTag) as androidx.fragment.app.DialogFragment).requireDialog().window!!
			}
			assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
			// Draw only our seeded fixture inside its own process. OS capture remains blocked;
			// never clear FLAG_SECURE just to obtain Private visual evidence.
			val view = window.decorView
			bitmap.set(android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888).also {
				view.draw(android.graphics.Canvas(it))
			})
			assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
		}
		writeCapture(name, bitmap.get())
	}

	private fun writeCapture(name: String, bitmap: android.graphics.Bitmap) {
		val directory = java.io.File(context.filesDir, "category-sets-ui-evidence").apply { mkdirs() }
		java.io.File(directory, "$name.png").outputStream().use { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
		// AGP uninstalls the app after connected tests. Retain synthetic fixtures using the
		// same MediaStore Downloads path as FavouritesGoldenVisualTest, without changing secure UI.
		if (android.os.Build.VERSION.SDK_INT >= 29) {
			val resolver = context.contentResolver
			val path = "Download/miyorare-category-sets-ui/"
			val collection = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
			resolver.delete(collection, "relative_path=? AND _display_name=?", arrayOf(path, "$name.png"))
			val values = android.content.ContentValues().apply {
				put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
				put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/png")
				put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, path)
			}
			val uri = checkNotNull(resolver.insert(collection, values))
			resolver.openOutputStream(uri, "w").use { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, checkNotNull(it))) }
		}
		bitmap.recycle()
	}

	private fun descendants(fragments: List<Fragment>): Sequence<Fragment> = fragments.asSequence().flatMap { sequenceOf(it) + descendants(it.childFragmentManager.fragments) }
}
