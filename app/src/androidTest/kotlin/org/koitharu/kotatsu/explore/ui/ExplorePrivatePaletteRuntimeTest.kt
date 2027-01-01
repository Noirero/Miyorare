package org.koitharu.kotatsu.explore.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckedTextView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.loadingindicator.LoadingIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.core.image.CoilImageView
import org.koitharu.kotatsu.download.ui.floating.DownloadBadge
import org.koitharu.kotatsu.download.ui.floating.DownloadBadgeStatus
import org.koitharu.kotatsu.download.ui.floating.FloatingDownloadHost
import org.koitharu.kotatsu.download.ui.floating.FloatingDownloadView
import org.koitharu.kotatsu.download.ui.list.DownloadsActivity
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.list.fastscroll.FastScrollRecyclerView
import org.koitharu.kotatsu.core.ui.readableActionText
import org.koitharu.kotatsu.core.ui.setEmptyStateIcon
import org.koitharu.kotatsu.core.ui.sheet.AdaptiveSheetHeaderBar
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.core.ui.widgets.LoadingIndicatorSwipeRefreshLayout
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.details.ui.adapter.missingChaptersAD
import org.koitharu.kotatsu.details.ui.pager.pages.PageThumbnail
import org.koitharu.kotatsu.details.ui.pager.pages.PageThumbnailAdapter
import org.koitharu.kotatsu.explore.ui.adapter.ExploreAdapter
import org.koitharu.kotatsu.explore.ui.adapter.ExploreListEventListener
import org.koitharu.kotatsu.explore.ui.model.MangaSourceItem
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Color as ComposeColor
import org.koitharu.kotatsu.core.ui.warningTagColors
import androidx.compose.ui.platform.ComposeView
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
import org.koitharu.kotatsu.core.ui.normalChoicePalette
import org.koitharu.kotatsu.core.ui.actionText
import org.koitharu.kotatsu.core.ui.MiyorareViewPalette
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
import org.koitharu.kotatsu.filter.ui.mihon.sortOptionDelegate
import org.koitharu.kotatsu.filter.ui.mihon.model.SortOptionModel
import org.koitharu.kotatsu.filter.ui.model.TagCatalogItem
import org.koitharu.kotatsu.filter.ui.tags.TagsCatalogAdapter
import org.koitharu.kotatsu.list.ui.MangaIndicatorsView
import org.koitharu.kotatsu.list.ui.adapter.listHeaderAD
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.model.MissingChapters
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.reader.ui.pager.ReaderPage
import org.koitharu.kotatsu.reader.ui.tts.TtsControlView
import org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity
import org.koitharu.kotatsu.main.ui.nav.composeColorSchemeFromTheme
import org.koitharu.kotatsu.settings.compose.MiyorareTheme
import org.koitharu.kotatsu.core.ui.resolveClassicPaletteForMode
import org.koitharu.kotatsu.core.prefs.ColorScheme as ClassicColorScheme
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider
import com.google.android.material.R as materialR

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
	fun classicComposeFollowsShanaAndRikkaAcrossRecreationWithoutRecoloringModernOrPrivate() {
		hiltRule.inject()
		imageLoaderProvider.get()
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val saved = listOf(
			MiyorareAppearance.KEY_DESIGN_STYLE, AppSettings.KEY_COLOR_THEME, AppSettings.KEY_THEME_AMOLED,
			MiyorareAppearance.KEY_THEME_PRESET, MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
		).associateWith { prefs.all[it] }
		try {
			prefs.edit()
				.putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.CLASSIC.name)
				.putString(AppSettings.KEY_COLOR_THEME, ClassicColorScheme.SHANA.name)
				.putBoolean(AppSettings.KEY_THEME_AMOLED, false)
				.commit()
			checkClassicModes(context)
			ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
				val shana = captureScheme(scenario)
				val isolated = captureScheme(scenario, privateHost = true)
				scenario.onActivity { host ->
					assertEquals(host.getColor(R.color.shana_primary), shana.primary.toArgb())
					assertEquals(host.getColor(R.color.shana_tertiaryContainer), shana.tertiaryContainer.toArgb())
					assertEquals(host.getColor(R.color.shana_surfaceContainerLow), shana.surfaceContainerLow.toArgb())
					assertEquals(host.getColor(R.color.shana_errorContainer), shana.errorContainer.toArgb())
					val night = host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
					val original = if (night == Configuration.UI_MODE_NIGHT_YES) darkColorScheme() else lightColorScheme()
					assertEquals(shana.primary, isolated.primary)
					assertEquals(original.tertiaryContainer, isolated.tertiaryContainer)
					assertEquals(original.surfaceContainerLow, isolated.surfaceContainerLow)
				}
				prefs.edit().putString(AppSettings.KEY_COLOR_THEME, ClassicColorScheme.BLUEBERRY.name).commit()
				scenario.recreate()
				val rikka = captureScheme(scenario)
				scenario.onActivity { host ->
					assertEquals(host.getColor(R.color.rikka_primary), rikka.primary.toArgb())
					assertEquals(host.getColor(R.color.rikka_inversePrimary), rikka.inversePrimary.toArgb())
					assertEquals(host.getColor(R.color.rikka_tertiaryContainer), rikka.tertiaryContainer.toArgb())
					assertEquals(rikka.primary, rikka.surfaceTint)
				}
				prefs.edit()
					.putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
					.putString(MiyorareAppearance.KEY_THEME_PRESET, MiyorareThemePreset.EMERALD.name)
					.putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
					.commit()
				scenario.recreate()
				val modern = captureScheme(scenario)
				scenario.onActivity { host ->
					val emerald = checkNotNull(host.normalChoicePalette())
					assertEquals(MiyorareThemePreset.EMERALD, emerald.preset)
					assertEquals(emerald.primary, modern.primary.toArgb())
					assertTrue(modern.primary != rikka.primary)
				}
			}
		} finally {
			prefs.edit().apply {
				saved.forEach { (key, value) ->
					when (value) {
						is Boolean -> putBoolean(key, value)
						is String -> putString(key, value)
						else -> remove(key)
					}
				}
			}.commit()
		}
	}

	private fun captureScheme(
		scenario: ActivityScenario<MangaUpdatesAuthActivity>,
		privateHost: Boolean = false,
	): ColorScheme {
		val result = AtomicReference<ColorScheme>()
		var sample: ComposeView? = null
		try {
			scenario.onActivity { host ->
				// Mark the synthetic host only while sampling the theme. No Private navigation or content.
				if (privateHost) host.intent.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
				val view = ComposeView(host)
				sample = view
				view.setContent {
					MiyorareTheme {
						val colors = MaterialTheme.colorScheme
						SideEffect { result.set(colors) }
					}
				}
				host.addContentView(view, ViewGroup.LayoutParams(1, 1))
			}
			compose.waitUntil(5_000) { result.get() != null }
			return checkNotNull(result.get())
		} finally {
			scenario.onActivity { host ->
				if (privateHost) host.intent.removeExtra(EXTRA_FAVOURITE_SPACE)
				sample?.let { view ->
					(view.parent as? ViewGroup)?.removeView(view)
					view.disposeComposition()
				}
			}
		}
	}

	private fun checkClassicModes(context: Context) {
		for (dark in listOf(false, true)) {
			val night = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
			val config = Configuration(context.resources.configuration).apply {
				uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
			}
			for (classic in listOf(ClassicColorScheme.SHANA, ClassicColorScheme.BLUEBERRY)) {
				val themed = ContextThemeWrapper(context.createConfigurationContext(config), classic.styleResId)
				val live = composeColorSchemeFromTheme(themed, dark)
				val shana = classic == ClassicColorScheme.SHANA
				val primary = if (shana) R.color.shana_primary else R.color.rikka_primary
				assertEquals(themed.getColor(primary), live.primary.toArgb())
				val low = if (shana) R.color.shana_surfaceContainerLow else R.color.rikka_surfaceContainerLow
				assertEquals(themed.getColor(low), live.surfaceContainerLow.toArgb())
				val preview = context.resolveClassicPaletteForMode(classic, dark, amoled = true)
				assertEquals(live.tertiaryContainer, preview.tertiaryContainer)
				assertEquals(live.inversePrimary, preview.inversePrimary)
				assertEquals(if (dark) Color.BLACK else live.background.toArgb(), preview.background.toArgb())
				assertEquals(if (dark) Color.BLACK else live.surface.toArgb(), preview.surface.toArgb())
			}
		}
	}

	@Test
	fun floatingDownloadHonorsVisibilityPreferenceAndReaderControlGate() {
		hiltRule.inject()
		imageLoaderProvider.get()
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val prefs = PreferenceManager.getDefaultSharedPreferences(instrumentation.targetContext)
		val key = AppSettings.KEY_SHOW_FLOATING_DOWNLOAD
		val saved = prefs.all[key]
		val summary = kotlinx.coroutines.flow.MutableStateFlow<DownloadBadge?>(DownloadBadge(3, 65, DownloadBadgeStatus.ACTIVE))
		var controlsVisible = true
		try {
			prefs.edit().putBoolean(key, false).commit()
			ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
				lateinit var floating: FloatingDownloadHost
				scenario.onActivity { host ->
					floating = FloatingDownloadHost(host, host.viewBinding.root, AppSettings(host), summary) { controlsVisible }
				}
				try {
					instrumentation.waitForIdleSync()
					scenario.onActivity { host -> assertNull(host.findViewById<View>(R.id.floating_download)) }
					prefs.edit().putBoolean(key, true).commit()
					compose.waitUntil(5_000) {
						var shown = false
						scenario.onActivity { shown = it.findViewById<View>(R.id.floating_download)?.isVisible == true }
						shown
					}
					scenario.onActivity {
						controlsVisible = false
						it.viewBinding.root.requestLayout()
					}
					compose.waitUntil(5_000) {
						var hidden = false
						scenario.onActivity { hidden = it.findViewById<View>(R.id.floating_download)?.isVisible == false }
						hidden
					}
				} finally {
					scenario.onActivity { floating.dispose() }
				}
			}
		} finally {
			prefs.edit().apply { if (saved is Boolean) putBoolean(key, saved) else remove(key) }.commit()
		}
	}

	@Test
	fun normalControlsFollowCustomAndEmeraldAcrossRecreationWithoutRecoloringPrivateOrClassic() {
		hiltRule.inject()
		imageLoaderProvider.get()
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val keys = listOf(
			MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
			MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME, MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
			MiyorareAppearance.KEY_CUSTOM_ACCENT, MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC,
		)
		val saved = keys.associateWith { prefs.all[it] }
		try {
			prefs.edit()
				.putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
				.putString(MiyorareAppearance.KEY_THEME_PRESET, MiyorareThemePreset.CUSTOM.name)
				.putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
				.putString(MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME, PrivateFavouritesThemePreset.EMERALD.name)
				.putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#D62232")
				.putBoolean(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC, false)
				.commit()
			ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
				scenario.onActivity { host ->
					val red = checkNotNull(host.miyorareViewPaletteFromPreferences())
					assertEquals(MiyorareThemePreset.CUSTOM, red.preset)
					checkNormalControls(host, red)
					checkNormalWidgets(host, red)
					// Only bind a synthetic source row. Never open a Private destination.
					host.intent.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
					try {
						assertNull(host.normalChoicePalette())
						checkUnmodifiedOrderButton(host)
						val emerald = checkNotNull(host.explicitPrivateViewPaletteFromPreferences())
						assertEquals(MiyorareThemePreset.EMERALD, emerald.preset)
						assertTrue(red.primary != emerald.primary)
						assertEquals(emerald.primary, sourceMode(host).imageTintList!!.defaultColor)
						val chips = host.layoutInflater.inflate(R.layout.fragment_filter_header, null)
							.findViewById<ChipsView>(R.id.chips_tags)
						val model = ChipsView.ChipModel(title = "Tag", tint = R.color.warning)
						chips.setChips(listOf(model))
						val chip = chips.getChildAt(0) as Chip
						checkWarningChip(host, chip, emerald)
						prefs.edit().putString(MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME,
							PrivateFavouritesThemePreset.FOLLOW_NORMAL.name).commit()
						chips.setChips(listOf(model))
						checkWarningChip(host, chip, red)
					} finally {
						host.intent.removeExtra(EXTRA_FAVOURITE_SPACE)
					}
					assertEquals(red.primary, sourceMode(host).imageTintList!!.defaultColor)
				}
				prefs.edit().putString(MiyorareAppearance.KEY_THEME_PRESET, MiyorareThemePreset.EMERALD.name).commit()
				scenario.recreate()
				scenario.onActivity { host ->
					val emerald = checkNotNull(host.miyorareViewPaletteFromPreferences())
					assertEquals(MiyorareThemePreset.EMERALD, emerald.preset)
					checkNormalControls(host, emerald)
					checkNormalWidgets(host, emerald)
				}
			}
			prefs.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.CLASSIC.name).commit()
			ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
				scenario.onActivity { host ->
					assertNull(host.normalChoicePalette())
					checkUnmodifiedOrderButton(host)
					val xml = host.layoutInflater.inflate(R.layout.item_explore_source_filters, null)
					val expected = xml.findViewById<ImageButton>(R.id.source_mode)
					assertEquals(expected.imageTintList!!.defaultColor, sourceMode(host).imageTintList!!.defaultColor)
				}
			}
		} finally {
			val restored = prefs.edit().apply {
				saved.forEach { (key, value) ->
					when (value) {
						is Boolean -> putBoolean(key, value)
						is String -> putString(key, value)
						else -> remove(key)
					}
				}
			}.commit()
			assertTrue(restored)
			assertTrue(saved == keys.associateWith { prefs.all[it] })
		}
	}

	// The wide landscape layout uses a separate filter pane instead of this header.
	private fun orderButtonXml(host: Context) = host.createConfigurationContext(
		Configuration().apply { orientation = Configuration.ORIENTATION_PORTRAIT },
	).resources.getLayout(R.layout.activity_manga_list)

	private fun orderButton(host: Context): MaterialButton = orderButtonXml(host).use { xml ->
		LayoutInflater.from(host).inflate(xml, null).findViewById(R.id.button_order)
	}

	private fun checkUnmodifiedOrderButton(host: Context) {
		val actual = orderButton(host)
		// Construct the reference directly from the same XML, bypassing the Normal inflater.
		orderButtonXml(host).use { xml ->
			while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
				if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG &&
					xml.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", 0) == R.id.button_order
				) {
					val original = MaterialButton((actual.parent as View).context, xml)
					assertEquals(original.currentTextColor, actual.currentTextColor)
					assertEquals(original.iconTint?.defaultColor, actual.iconTint?.defaultColor)
					assertEquals(original.rippleColor?.defaultColor, actual.rippleColor?.defaultColor)
					return
				}
			}
			error("Source order button missing")
		}
	}

	private fun checkNormalWidgets(host: MangaUpdatesAuthActivity, palette: MiyorareViewPalette) {
		val explore = org.koitharu.kotatsu.databinding.FragmentExploreBinding.inflate(host.layoutInflater)
		explore.styleShowcaseControls()
		for (control in listOf(explore.showcaseSettings, explore.showcaseOverflow, explore.showcaseReturn)) {
			assertEquals(palette.primaryContainer, control.backgroundTintList!!.defaultColor)
			assertEquals(palette.onPrimaryContainer, control.currentTextColor)
			assertEquals(palette.onPrimaryContainer, control.iconTint!!.defaultColor)
			assertEquals(control.layoutParams.height / 2, control.cornerRadius)
		}
		val badge = FloatingDownloadView(host)
		assertEquals(palette.primary, badge.badgeColors.accent)
		assertEquals(palette.onPrimary, badge.badgeColors.onAccent)
		assertEquals(palette.surface, badge.badgeColors.surface)
		assertEquals(palette.onSurface, badge.badgeColors.content)
		badge.display(DownloadBadge(3, 65, DownloadBadgeStatus.ACTIVE))
		val description = host.getString(
			R.string.floating_download_description_progress,
			host.getString(R.string.floating_download_active, "3"),
			"65",
		)
		assertEquals(description, badge.contentDescription)
		assertEquals(android.widget.Button::class.java.name, badge.getAccessibilityClassName())
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val monitor = instrumentation.addMonitor(DownloadsActivity::class.java.name, null, true)
		try {
			assertTrue(badge.performClick())
			assertEquals(1, monitor.hits)
		} finally {
			instrumentation.removeMonitor(monitor)
		}
		checkOrderButton(orderButton(host), palette)
		checkActionsAndFocus(host, palette)
		checkProgressAndScroll(host.layoutInflater, palette)
		checkEmptyStates(host.layoutInflater, palette)
	}

	private fun checkOrderButton(order: MaterialButton, palette: MiyorareViewPalette) {
		val action = palette.actionText()
		val listings = listOf(
			R.string.popular to R.drawable.ic_sort_popular,
			R.string.latest to R.drawable.ic_sort_latest,
		)
		for ((label, icon) in listings) {
			order.isEnabled = true
			order.setText(label)
			order.setIconResource(icon)
			assertEquals(action, order.currentTextColor)
			for (state in intArrayOf(android.R.attr.state_focused, android.R.attr.state_pressed)) {
				val enabled = intArrayOf(android.R.attr.state_enabled, state)
				assertEquals(action, order.textColors.getColorForState(enabled, 0))
				assertEquals(action, order.iconTint!!.getColorForState(enabled, 0))
				assertEquals(ColorUtils.setAlphaComponent(palette.primary, 36), order.rippleColor!!.getColorForState(enabled, 0))
			}
			order.isEnabled = false
			assertEquals(97, Color.alpha(order.currentTextColor))
			assertEquals(order.currentTextColor, order.iconTint!!.getColorForState(order.drawableState, 0))
		}
	}

	private fun checkActionsAndFocus(host: MangaUpdatesAuthActivity, palette: MiyorareViewPalette) {
		val action = palette.actionText()
		val inflater = host.layoutInflater
		val preview = inflater.inflate(R.layout.dialog_upscale_preview, null)
		val link = preview.findViewById<TextView>(R.id.textSettings)
		assertEquals(action, link.currentTextColor)
		assertEquals(action, link.linkTextColors.defaultColor)
		val login = host.findViewById<MaterialButton>(R.id.button_sign_in)
		assertEquals(palette.primary, login.backgroundTintList!!.defaultColor)
		assertEquals(palette.onPrimary, login.currentTextColor)
		val input = host.findViewById<TextInputEditText>(R.id.edit_username)
		val field = input.parent.parent as TextInputLayout
		assertEquals(palette.primary, field.boxStrokeColor)
		assertEquals(action, field.hintTextColor!!.defaultColor)
		assertEquals(palette.primary, host.findViewById<ProgressBar>(R.id.progress_login).indeterminateTintList!!.defaultColor)
		val snack = Snackbar.make(login, "Test", Snackbar.LENGTH_SHORT).setAction("Undo") {}
		val undo = snack.view.findViewById<MaterialButton>(materialR.id.snackbar_action)
		val inverseSurface = MaterialColors.getColor(undo, materialR.attr.colorSurfaceInverse)
		val inverse = readableActionText(
			host.getThemeColor(materialR.attr.colorPrimaryInverse),
			MaterialColors.getColor(undo, materialR.attr.colorOnSurfaceInverse),
			inverseSurface,
		)
		assertEquals(inverse, undo.currentTextColor)
		assertTrue(ColorUtils.calculateContrast(undo.currentTextColor, inverseSurface) >= 4.5)

		val scopes = inflater.inflate(R.layout.activity_alternatives, null)
		val pinned = scopes.findViewById<MaterialButton>(R.id.button_scope_pinned)
		val all = scopes.findViewById<MaterialButton>(R.id.button_scope_all)
		pinned.isChecked = true
		assertEquals(palette.onPrimaryContainer, pinned.currentTextColor)
		assertEquals(palette.primaryContainer, pinned.backgroundTintList!!.getColorForState(pinned.drawableState, 0))
		all.isChecked = true
		assertEquals(action, pinned.currentTextColor)
		assertEquals(palette.onPrimaryContainer, all.currentTextColor)
	}

	private fun checkProgressAndScroll(inflater: LayoutInflater, palette: MiyorareViewPalette) {
		val pages = inflater.inflate(R.layout.fragment_pages, null)
		assertEquals(palette.primary, pages.findViewById<LoadingIndicator>(R.id.progressBar).indicatorColor.single())
		val progress = pages.findViewById<LinearProgressIndicator>(R.id.progressBar_top)
		assertEquals(palette.primary, progress.indicatorColor.single())
		assertEquals(palette.outlineVariant, progress.trackColor)
		val list = inflater.inflate(R.layout.fragment_list, null)
		val pull = list.findViewById<LoadingIndicatorSwipeRefreshLayout>(R.id.swipeRefreshLayout)
		assertEquals(palette.primary, pull.children.filterIsInstance<LoadingIndicator>().single().indicatorColor.single())
		val scroller = list.findViewById<FastScrollRecyclerView>(R.id.recyclerView).fastScroller
		assertEquals(palette.onPrimaryContainer, scroller.findViewById<TextView>(R.id.bubble).currentTextColor)
		val thumb = scroller.findViewById<ImageView>(R.id.thumb).drawable.toBitmap(20, 60)
		assertEquals(palette.primary, thumb.getPixel(10, 30))
		if (Build.VERSION.SDK_INT >= 29) {
			val scroll = inflater.inflate(R.layout.sheet_sort_order, null).findViewById<View>(R.id.scrollView)
			assertEquals(palette.primary, scroll.verticalScrollbarThumbDrawable!!.toBitmap(20, 60).getPixel(10, 30))
		}
	}

	private fun checkEmptyStates(inflater: LayoutInflater, palette: MiyorareViewPalette) {
		val empty = inflater.inflate(R.layout.item_empty_state, null)
		val retry = empty.findViewById<MaterialButton>(R.id.button_retry)
		assertEquals(palette.primaryContainer, retry.backgroundTintList!!.defaultColor)
		assertEquals(palette.onPrimaryContainer, retry.currentTextColor)
		val image = empty.findViewById<CoilImageView>(R.id.icon)
		for (id in listOf(R.drawable.ic_empty_favourites, R.drawable.ic_empty_history, R.drawable.ic_empty_feed)) {
			image.setEmptyStateIcon(id)
			val bitmap = image.drawable.toBitmap(200, 240)
			val pixels = IntArray(bitmap.width * bitmap.height)
			bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
			assertTrue("Accent missing from $id", palette.primary in pixels)
			assertTrue("Artwork lost in $id", pixels.any { Color.alpha(it) == 255 && it != palette.primary })
		}
	}

	private fun sourceMode(host: Context): ImageButton {
		val adapter = BaseListAdapter<ListModel>()
			.addDelegate(ListItemType.EXPLORE_SOURCE_FILTERS, exploreSourceFiltersAD({}, {}))
		adapter.items = listOf(ExploreSourceFiltersItem(ExploreSourceOriginFilter.ALL, null))
		val holder = adapter.createViewHolder(FrameLayout(host), adapter.getItemViewType(0))
		adapter.bindViewHolder(holder, 0)
		return holder.itemView.findViewById(R.id.source_mode)
	}

	private fun checkNormalControls(host: Context, palette: MiyorareViewPalette) {
		val parent = FrameLayout(host)
		val mode = sourceMode(host)
		assertEquals(palette.primary, mode.imageTintList!!.defaultColor)
		mode.isEnabled = false
		assertEquals(97, Color.alpha(mode.imageTintList!!.getColorForState(mode.drawableState, 0)))
		val close = AdaptiveSheetHeaderBar(host).findViewById<ImageButton>(R.id.sh_button_close)
		assertEquals(palette.primary, close.imageTintList!!.defaultColor)

		val rows = BaseListAdapter<ListModel>()
			.addDelegate(ListItemType.MIHON_SORT_OPTION, sortOptionDelegate {})
			.addDelegate(ListItemType.HEADER, listHeaderAD(null))
			.addDelegate(ListItemType.MISSING_CHAPTERS, missingChaptersAD())
		rows.items = listOf(
			SortOptionModel(1, "Sort", SortOptionModel.Indicator.ASCENDING, false),
			ListHeader("Updates", R.string.update_all),
			ListHeader("Group", R.string.more, buttonStyle = ListHeader.ButtonStyle.OUTLINED),
			MissingChapters("missing", 2),
		)
		fun row(index: Int) = rows.createViewHolder(parent, rows.getItemViewType(index)).also {
			rows.bindViewHolder(it, index)
		}
		val arrow = row(0).itemView.findViewById<ImageView>(R.id.imageView_arrow)
		assertEquals(palette.primary, arrow.imageTintList!!.defaultColor)
		val header = row(1)
		val action = header.itemView.findViewById<MaterialButton>(R.id.button_more)
		assertEquals(palette.primary, action.backgroundTintList!!.defaultColor)
		assertEquals(palette.onPrimary, action.currentTextColor)
		rows.onBindViewHolder(header, 2)
		assertEquals(Color.TRANSPARENT, action.backgroundTintList!!.defaultColor)
		assertEquals(palette.primary, action.strokeColor!!.defaultColor)
		assertEquals(palette.actionText(), action.currentTextColor)
		assertTrue(ColorUtils.calculateContrast(action.currentTextColor, palette.surface) >= 4.5)
		for (state in intArrayOf(android.R.attr.state_focused, android.R.attr.state_pressed)) {
			val enabled = intArrayOf(android.R.attr.state_enabled, state)
			assertEquals(palette.actionText(), action.textColors.getColorForState(enabled, 0))
			assertEquals(ColorUtils.setAlphaComponent(palette.primary, 36), action.rippleColor!!.getColorForState(enabled, 0))
		}
		action.isEnabled = false
		assertEquals(97, Color.alpha(action.currentTextColor))
		assertEquals(palette.actionText(), row(3).itemView.findViewById<TextView>(R.id.textView_missing).currentTextColor)

		val page = ReaderPage(1L, "file:///synthetic-page", null, 1L, 0, LocalMangaSource)
		val pages = PageThumbnailAdapter({ _, _ -> })
		pages.items = listOf(PageThumbnail(true, page), PageThumbnail(false, page.copy(id = 2L, index = 1)))
		val thumbnail = pages.createViewHolder(parent, pages.getItemViewType(0))
		pages.bindViewHolder(thumbnail, 0)
		val number = thumbnail.itemView.findViewById<TextView>(R.id.textView_number)
		assertEquals(palette.primary, number.backgroundTintList!!.defaultColor)
		assertEquals(palette.onPrimary, number.currentTextColor)
		pages.onBindViewHolder(thumbnail, 1)
		assertNull(number.backgroundTintList)
		assertEquals(palette.onSurface, number.currentTextColor)

		val tag = MangaTag(title = "Tag", key = "tag", source = LocalMangaSource)
		val tags = TagsCatalogAdapter { _, _ -> }
		tags.items = listOf(TagCatalogItem(tag, true), TagCatalogItem(tag, false))
		val holder = tags.createViewHolder(parent, tags.getItemViewType(0))
		tags.bindViewHolder(holder, 0)
		val label = holder.itemView as CheckedTextView
		assertEquals(palette.onPrimaryContainer, label.currentTextColor)
		tags.onBindViewHolder(holder, 1)
		assertEquals(palette.onSurfaceVariant, label.currentTextColor)

		val chips = LayoutInflater.from(host).inflate(R.layout.fragment_filter_header, parent, false)
			.findViewById<ChipsView>(R.id.chips_tags)
		chips.filterPalette = host.normalChoicePalette()
		val selected = ChipsView.ChipModel(title = "Tag", isChecked = true)
		chips.setChips(listOf(selected))
		val chip = chips.getChildAt(0) as Chip
		assertEquals(palette.primaryContainer, chip.chipBackgroundColor!!.getColorForState(chip.drawableState, 0))
		assertEquals(palette.onPrimaryContainer, chip.currentTextColor)
		chips.setChips(listOf(selected.copy(isChecked = false)))
		assertEquals(palette.onSurfaceVariant, chip.currentTextColor)
		chips.setChips(listOf(selected.copy(tint = R.color.warning)))
		checkWarningChip(host, chip, palette)
		chips.setChips(listOf(selected))
		assertEquals(palette.onPrimaryContainer, chip.currentTextColor)

		val indicators = MangaIndicatorsView(host)
		indicators.bind(isSaved = true, isLocalSource = false, isFavorite = false)
		assertEquals(palette.primary, indicators.findViewById<View>(R.id.status_ribbon).backgroundTintList!!.defaultColor)
		assertEquals(palette.onPrimary, indicators.findViewById<ImageView>(R.id.status_downloaded).imageTintList!!.defaultColor)
		val voice = TtsControlView(host).findViewById<MaterialButton>(R.id.button_voice_0)
		voice.isChecked = true
		assertEquals(palette.primary, voice.strokeColor!!.getColorForState(voice.drawableState, 0))
	}

	private fun checkWarningChip(host: Context, chip: Chip, palette: MiyorareViewPalette) {
		val warning = warningTagColors(
			ComposeColor(palette.surface), ComposeColor(palette.onSurface),
			ComposeColor(host.getColor(R.color.miyorare_palette_warning)),
		)
		assertEquals(warning.text.toArgb(), chip.currentTextColor)
		assertEquals(warning.fill.toArgb(), chip.chipBackgroundColor!!.defaultColor)
		assertTrue(ColorUtils.calculateContrast(chip.currentTextColor, chip.chipBackgroundColor!!.defaultColor) >= 4.5)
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
