package org.koitharu.kotatsu.explore.ui

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.explore.ui.adapter.ExploreAdapter
import org.koitharu.kotatsu.explore.ui.adapter.ExploreListEventListener
import org.koitharu.kotatsu.explore.ui.model.MangaSourceItem
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.PrivateFavouritesThemePreset
import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.core.ui.PrivateFavouritesVisualResolver
import org.koitharu.kotatsu.core.ui.explicitPrivateViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.neonGlass
import org.koitharu.kotatsu.explore.ui.adapter.ExploreSourceFiltersItem
import org.koitharu.kotatsu.explore.ui.adapter.ExploreSourceOriginFilter
import org.koitharu.kotatsu.explore.ui.adapter.exploreButtonsAD
import org.koitharu.kotatsu.explore.ui.adapter.exploreListHeaderAD
import org.koitharu.kotatsu.explore.ui.adapter.exploreSourceFiltersAD
import org.koitharu.kotatsu.explore.ui.model.ExploreButtons
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity
import javax.inject.Inject
import javax.inject.Provider

/** Synthetic host and real header/delegate Views; no Private data, session mutation or security bypass. */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class ExplorePrivatePaletteRuntimeTest {

	@get:Rule(order = 0) val hiltRule = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	@Inject lateinit var imageLoaderProvider: Provider<coil3.ImageLoader>

	@Test
	fun hidingContinueKeepsSuggestionsAndHeaderAcrossDetailStop() {
		hiltRule.inject()
		imageLoaderProvider.get()
		compose.checkContinueHeader()
	}

	@Test
	fun genrePicksExplainSourcesAndRetryWithoutDroppingLocalTitles() {
		hiltRule.inject()
		compose.checkGenrePicks(imageLoaderProvider.get())
	}

	@Test
	fun showcaseHeadingsFollowLightDarkAndAmoledThemes() {
		hiltRule.inject()
		compose.checkShowcaseHeadings(imageLoaderProvider.get())
	}

	@Test
	fun showcaseKeepsContentAndScrollAcrossDetailAndTabLifecycles() {
		hiltRule.inject()
		compose.checkShowcaseContinuity(imageLoaderProvider.get())
	}

	@Test
	fun showcaseRetainsAnchorsThroughRecreationRemovalAndReopening() {
		hiltRule.inject()
		compose.checkShowcaseAnchors(imageLoaderProvider.get())
	}

	@Test
	fun showcaseRailPaintsTheActiveAccentInBothDirections() {
		checkShowcaseRailColors()
	}

	@Test
	fun sourcesRememberCollapseAndSearchTemporarilyRevealsPinnedResults() = runBlocking {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val key = AppSettings.KEY_EXPLORE_SOURCES_EXPANDED
		val saved = prefs.all[key] as? Boolean
		try {
			prefs.edit().remove(key).commit()
			withContext(Dispatchers.Main) {
				val settings = AppSettings(context)
				assertTrue(settings.isExploreSourcesExpanded)
				val host = RecyclerView(ContextThemeWrapper(context, R.style.Theme_Kotatsu))
				host.layoutManager = LinearLayoutManager(host.context)
				lateinit var adapter: ExploreAdapter
				val listener = object : ExploreListEventListener {
					override fun onClick(v: View) {
						settings.isExploreSourcesExpanded = !settings.isExploreSourcesExpanded
						adapter.sourcesExpanded = settings.isExploreSourcesExpanded
					}
					override fun onRetryClick(error: Throwable) = Unit
					override fun onSourceModeSelected(mode: ListMode) = Unit
					override fun onEmptyActionClick() = Unit
					override fun onListHeaderClick(item: ListHeader, view: View) = Unit
				}
				adapter = ExploreAdapter(listener, { _, _ -> }, { _, _ -> }, {})
				host.adapter = adapter
				val pinned = MangaSourceItem(MangaSourceInfo(LocalMangaSource, true, true), mode = ListMode.GRID)
				val rows = listOf(pinned)
				fun row(index: Int): View {
					val holder = adapter.createViewHolder(host, adapter.getItemViewType(index))
					adapter.bindViewHolder(holder, index)
					return holder.itemView
				}
				adapter.emit(rows)
				assertTrue(pinned in adapter.items)
				row(1).performClick()
				adapter.emit(rows)
				assertFalse(pinned in adapter.items)
				row(0).findViewById<View>(R.id.textView_title).performClick()
				adapter.emit(rows)
				assertFalse(AppSettings(context).isExploreSourcesExpanded)
				assertEquals(1, adapter.items.size)
				assertEquals(View.GONE, row(0).findViewById<View>(R.id.source_filters).visibility)
				adapter.setSourceQuery(context.getString(R.string.local_storage))
				adapter.emit(rows)
				assertTrue(pinned in adapter.items)
				assertFalse(settings.isExploreSourcesExpanded)
				adapter.setSourceQuery("")
				adapter.emit(rows)
				assertEquals(1, adapter.items.size)
				row(0).findViewById<View>(R.id.textView_title).performClick()
				adapter.emit(rows)
				assertTrue(AppSettings(context).isExploreSourcesExpanded)
				assertEquals(2, adapter.items.size)
				assertFalse(pinned in adapter.items)
				host.adapter = null
			}
		} finally {
			if (saved == null) prefs.edit().remove(key).commit() else prefs.edit().putBoolean(key, saved).commit()
		}
	}

	@Test
	fun sourceModesRestoreLegacyChoicesAndBindAllFourLayouts() {
		hiltRule.inject()
		// Initialize Coil off the main thread before binding the Hilt-backed source icons.
		imageLoaderProvider.get()
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val oldKey = AppSettings.KEY_SOURCES_GRID
		val newKey = AppSettings.KEY_EXPLORE_SOURCE_MODE
		val saved = prefs.all
		try {
			prefs.edit().remove(newKey).putBoolean(oldKey, false).commit()
			val settings = AppSettings(context)
			assertEquals(ListMode.DETAILED_LIST, settings.exploreSourceMode)
			prefs.edit().putBoolean(oldKey, true).commit()
			assertEquals(ListMode.GRID, settings.exploreSourceMode)
			ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
				scenario.onActivity { activity ->
					val parent = FrameLayout(ContextThemeWrapper(activity, R.style.Theme_Kotatsu))
					val source = MangaSourceInfo(LocalMangaSource, true, true)
					for (mode in ListMode.entries) {
						settings.exploreSourceMode = mode
						assertEquals(mode, AppSettings(context).exploreSourceMode)
						val adapter = BaseListAdapter<ListModel>()
							.addDelegate(ListItemType.EXPLORE_SOURCE_GRID,
								org.koitharu.kotatsu.explore.ui.adapter.exploreSourceGridItemAD { _, _ -> })
							.addDelegate(ListItemType.EXPLORE_SOURCE_LIST,
								org.koitharu.kotatsu.explore.ui.adapter.exploreSourceListItemAD { _, _ -> })
						adapter.items = listOf(MangaSourceItem(source, mode, "Summary"))
						val type = adapter.getItemViewType(0)
						val grid = mode == ListMode.GRID || mode == ListMode.COVER_ONLY
						assertEquals((if (grid) ListItemType.EXPLORE_SOURCE_GRID else ListItemType.EXPLORE_SOURCE_LIST).ordinal, type)
						val holder = adapter.createViewHolder(parent, type)
						adapter.bindViewHolder(holder, 0)
						val row = holder.itemView
						val title = row.findViewById<android.widget.TextView>(R.id.textView_title)
						assertEquals(mode != ListMode.COVER_ONLY, title.visibility == View.VISIBLE)
						assertEquals(View.VISIBLE, row.findViewById<View>(R.id.imageView_icon).visibility)
						if (mode == ListMode.COVER_ONLY) assertEquals(title.text.toString(), row.contentDescription)
						if (!grid) {
							val summary = row.findViewById<android.widget.TextView>(R.id.textView_subtitle)
							assertEquals(mode == ListMode.DETAILED_LIST, summary.visibility == View.VISIBLE)
							if (mode == ListMode.DETAILED_LIST) {
								assertEquals("Summary", summary.text.toString())
								val large = ContextThemeWrapper(activity, R.style.Theme_Kotatsu).apply {
									applyOverrideConfiguration(android.content.res.Configuration().apply { fontScale = 1.5f })
								}
								val largeAdapter = BaseListAdapter<ListModel>().addDelegate(
									ListItemType.EXPLORE_SOURCE_LIST,
									org.koitharu.kotatsu.explore.ui.adapter.exploreSourceListItemAD { _, _ -> },
								)
								largeAdapter.items = listOf(MangaSourceItem(source, mode, "Indonesia • CUSTOM • 1.2.3"))
								val largeHolder = largeAdapter.createViewHolder(FrameLayout(large), type)
								largeAdapter.bindViewHolder(largeHolder, 0)
								val view = largeHolder.itemView
								val width = (320 * large.resources.displayMetrics.density).toInt()
								view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
									View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
								view.layout(0, 0, width, view.measuredHeight)
								val text = view.findViewById<android.widget.TextView>(R.id.textView_subtitle)
								assertEquals("Indonesia • 1.2.3", text.text.toString())
								assertTrue(text.lineCount in 1..2)
								assertEquals(0, text.layout.getEllipsisCount(text.lineCount - 1))
								assertEquals(View.VISIBLE, view.findViewById<View>(R.id.textView_origin).visibility)
							}
						}
					}
				}
			}
		} finally {
			prefs.edit().apply {
				if (oldKey in saved) putBoolean(oldKey, saved[oldKey] as Boolean) else remove(oldKey)
				putString(newKey, saved[newKey] as? String)
			}.commit()
		}
	}

	@Test
	fun headerAndRowsUseAllSixPrivatePalettesAndRestoreNormalAndClassic() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val keys = listOf(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET, MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME)
		val before = keys.associateWith { prefs.getString(it, null) }
		try {
			prefs.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
				.putString(MiyorareAppearance.KEY_THEME_PRESET, MiyorareThemePreset.EMERALD.name).commit()
			ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
				scenario.onActivity { activity ->
					val themed = ContextThemeWrapper(activity, R.style.Theme_Kotatsu)
					fun colors(): List<Int?> {
						// Reinflate and recreate holders as PrivateWorkspace does when returning from Settings.
						val header = LayoutInflater.from(themed).inflate(R.layout.layout_explore_header, null)
						val headerColors = listOf(R.id.button_content_filter_all, R.id.button_content_filter_sfw, R.id.button_content_filter_nsfw).flatMap { id ->
							val button = header.findViewById<MaterialButton>(id)
							val checked = intArrayOf(android.R.attr.state_checked, android.R.attr.state_enabled)
							listOf(button.backgroundTintList?.getColorForState(checked, 0),
								button.strokeColor?.getColorForState(checked, 0))
						}
						val adapter = BaseListAdapter<ListModel>()
							.addDelegate(ListItemType.EXPLORE_BUTTONS, exploreButtonsAD(View.OnClickListener {}))
							.addDelegate(ListItemType.HEADER, exploreListHeaderAD(null))
							.addDelegate(ListItemType.EXPLORE_SOURCE_FILTERS, exploreSourceFiltersAD({}, {}))
						adapter.items = listOf(ExploreButtons, ListHeader(R.string.suggestions, R.string.more, R.id.nav_suggestions),
							ExploreSourceFiltersItem(ExploreSourceOriginFilter.ALL, null))
						val parent = FrameLayout(themed)
						fun row(position: Int): View {
							val holder = adapter.createViewHolder(parent, adapter.getItemViewType(position))
							adapter.bindViewHolder(holder, position)
							return holder.itemView
						}
						val shortcuts = row(0)
						val suggestions = row(1)
						val filters = row(2)
						return headerColors + listOf(
							shortcuts.findViewById<MaterialButton>(R.id.button_downloads).backgroundTintList?.defaultColor,
							suggestions.findViewById<MaterialButton>(R.id.button_more).currentTextColor,
							suggestions.findViewById<MaterialButton>(R.id.button_visibility).iconTint?.defaultColor,
							filters.findViewById<MaterialButton>(R.id.button_origin).strokeColor?.defaultColor,
							filters.findViewById<android.widget.ImageButton>(R.id.source_mode).imageTintList?.defaultColor,
							filters.findViewById<android.widget.TextView>(R.id.textView_title).currentTextColor,
						)
					}
					activity.intent.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue)
					val normal = colors()
					assertNull(themed.explicitPrivateViewPaletteFromPreferences())
					val allPrivateColors = mutableSetOf<List<Int?>>()
					for (preset in PrivateFavouritesThemePreset.entries.filter { it != PrivateFavouritesThemePreset.FOLLOW_NORMAL }) {
						prefs.edit().putString(MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME, preset.name).commit()
						activity.intent.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
						val actual = requireNotNull(themed.explicitPrivateViewPaletteFromPreferences())
						val expected = requireNotNull(PrivateFavouritesVisualResolver.resolve(preset))
						assertEquals(preset.name, expected.primary, actual.primary)
						assertEquals(themed.miyorareViewPaletteFromPreferences(privateFavourites = true), actual)
						val glass = actual.neonGlass()
						val rendered = colors()
						assertEquals(List(3) { listOf(glass.selectedSurface, glass.selectedBorder) }.flatten() +
							listOf(actual.surfaceContainerHigh, actual.primary, actual.primary, actual.outlineVariant, actual.primary, actual.onSurface), rendered)
						allPrivateColors.add(rendered)
						activity.intent.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue)
						assertNull(themed.explicitPrivateViewPaletteFromPreferences())
						assertEquals(normal, colors())
					}
					assertEquals(6, allPrivateColors.size)
					prefs.edit().putString(MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME, PrivateFavouritesThemePreset.FOLLOW_NORMAL.name).commit()
					activity.intent.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
					assertNull(themed.explicitPrivateViewPaletteFromPreferences())
					assertEquals(normal, colors())
					prefs.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.CLASSIC.name)
						.putString(MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME, PrivateFavouritesThemePreset.AMBER.name).commit()
					assertNull(themed.explicitPrivateViewPaletteFromPreferences())
					assertNull(themed.miyorareViewPaletteFromPreferences(privateFavourites = true))
					val classicPrivate = colors()
					activity.intent.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue)
					assertEquals(classicPrivate, colors())
				}
			}
		} finally {
			prefs.edit().apply { before.forEach { (key, value) -> if (value == null) remove(key) else putString(key, value) } }.commit()
		}
	}
}
