package org.koitharu.kotatsu.search.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.CheckedTextView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.hannesdorfmann.adapterdelegates4.ListDelegationAdapter
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.MiyorareViewPalette
import org.koitharu.kotatsu.core.ui.applyNormalChoiceColors
import org.koitharu.kotatsu.core.ui.dialog.setCheckbox
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.list.ui.MangaSelectionDecoration
import org.koitharu.kotatsu.list.ui.adapter.MangaDetailsClickListener
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.size.DynamicItemSizeResolver
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.ui.multi.SearchActivity
import org.koitharu.kotatsu.search.ui.multi.SearchViewModel
import org.koitharu.kotatsu.search.ui.multi.SearchResultsListModel
import org.koitharu.kotatsu.search.ui.multi.adapter.searchResultsAD
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Measure real grouped-search rows, with offline synthetic data and no changes to app code. */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class GlobalSearchGeometryRuntimeTest {

    @get:Rule val hiltRule = HiltAndroidRule(this)
    @Inject lateinit var imageLoaderProvider: Provider<coil3.ImageLoader>
    @Inject lateinit var settings: AppSettings

    @Before fun setUp() {
        hiltRule.inject()
        imageLoaderProvider.get()
    }

    @Test fun resultSegmentsKeepExplicitScopeAcrossRecreationAndRouteTheSameQuery() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val keys = listOf(AppSettings.KEY_GLOBAL_SEARCH_NOVEL_SCOPE, AppSettings.KEY_SEARCH_LOCAL_ONLY)
        val previous = keys.associateWith { key -> prefs.all[key] }
        try {
            settings.isSearchLocalOnly = true
            for (initialNovel in listOf(false, true)) {
                // Contextual entry must not replace the last manual scope.
                settings.isGlobalSearchNovelScope = !initialNovel
                val query = "scope regression fixture"
                val intent = Intent(context, SearchActivity::class.java)
                    .putExtra(AppRouter.KEY_QUERY, query)
                    .putExtra(AppRouter.KEY_KIND, SearchKind.TITLE)
                    .putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, initialNovel)
                ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
                    val initial = if (initialNovel) R.id.button_search_novel else R.id.button_search_manga
                    val target = if (initialNovel) R.id.button_search_manga else R.id.button_search_novel
                    fun assertInitialScope(activity: SearchActivity) {
                        val segments = activity.findViewById<MaterialButtonToggleGroup>(R.id.search_content_type)
                        assertEquals(initial, segments.checkedButtonId)
                        assertEquals(!initialNovel, settings.isGlobalSearchNovelScope)
                        val manga = segments.findViewById<View>(R.id.button_search_manga)
                        val novel = segments.findViewById<View>(R.id.button_search_novel)
                        assertTrue(manga.width > 0 && novel.width > 0)
                        assertTrue("Equal segment widths", abs(manga.width - novel.width) <= 1)
                    }
                    instrumentation.waitForIdleSync()
                    scenario.onActivity(::assertInitialScope)
                    scenario.recreate()
                    instrumentation.waitForIdleSync()
                    scenario.onActivity(::assertInitialScope)

                    // Change the preference independently so only a manual selection can restore it.
                    settings.isGlobalSearchNovelScope = initialNovel
                    val captured = AtomicReference<Intent?>(null)
                    val before = AtomicReference<SearchActivity>()
                    val beforeVm = AtomicReference<SearchViewModel>()
                    val monitor = object : Instrumentation.ActivityMonitor() {
                        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                            if (intent.component?.className != SearchActivity::class.java.name) return null
                            captured.set(Intent(intent))
                            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                        }
                    }
                    instrumentation.addMonitor(monitor)
                    try {
                        scenario.onActivity { activity ->
                            before.set(activity)
                            beforeVm.set(ViewModelProvider(activity)[SearchViewModel::class.java])
                            val segments = activity.findViewById<MaterialButtonToggleGroup>(R.id.search_content_type)
                            val button = segments.findViewById<View>(target)
                            assertTrue("Target segment must be enabled and clickable", button.isEnabled && button.isClickable)
                            button.performClick()
                            assertEquals(target, segments.checkedButtonId)
                            assertEquals(!initialNovel, beforeVm.get().isNovelScope)
                            val original = segments.findViewById<View>(initial)
                            assertTrue("Both tabs remain interactive while searches change", original.isEnabled && original.isClickable)
                            original.performClick()
                            assertEquals(initial, segments.checkedButtonId)
                            button.performClick()
                            assertEquals(target, segments.checkedButtonId)
                        }
                        instrumentation.waitForIdleSync()
                        scenario.onActivity { activity ->
                            val vm = ViewModelProvider(activity)[SearchViewModel::class.java]
                            assertTrue("Scope switch must preserve Activity instance", activity === before.get())
                            assertTrue("Scope switch must preserve session ViewModel", vm === beforeVm.get())
                            assertEquals(query, vm.query)
                            assertEquals(SearchKind.TITLE, vm.kind)
                            assertEquals(!initialNovel, vm.isNovelScope)
                            assertEquals(!initialNovel, settings.isGlobalSearchNovelScope)
                            assertTrue(settings.isSearchLocalOnly)
                        }
                        assertTrue("A tab switch must not launch a new SearchActivity", captured.get() == null)
                        scenario.recreate()
                        instrumentation.waitForIdleSync()
                        scenario.onActivity { activity ->
                            val vm = ViewModelProvider(activity)[SearchViewModel::class.java]
                            assertEquals(!initialNovel, vm.isNovelScope)
                            assertEquals(target, activity.findViewById<MaterialButtonToggleGroup>(R.id.search_content_type).checkedButtonId)
                            assertEquals(query, vm.query)
                            assertEquals(SearchKind.TITLE, vm.kind)
                        }
                    } finally {
                        instrumentation.removeMonitor(monitor)
                    }
                }
            }
        } finally {
            prefs.edit().apply {
                previous.forEach { (key, value) ->
                    if (value is Boolean) putBoolean(key, value) else remove(key)
                }
            }.commit()
        }
    }

    @Test fun normalSearchAndMixedChoicesFollowTheModernPaletteAfterRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val keys = listOf(
            AppSettings.KEY_SEARCH_LOCAL_ONLY, MiyorareAppearance.KEY_DESIGN_STYLE,
            MiyorareAppearance.KEY_THEME_PRESET, MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
            MiyorareAppearance.KEY_CUSTOM_ACCENT, MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC,
        )
        val previous = keys.associateWith { prefs.all[it] }
        try {
            prefs.edit()
                .putBoolean(AppSettings.KEY_SEARCH_LOCAL_ONLY, true)
                .putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
                .putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
                .putString(MiyorareAppearance.KEY_THEME_PRESET, MiyorareThemePreset.CUSTOM.name)
                .putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#D62232")
                .putBoolean(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC, false)
                .commit()
            val intent = Intent(context, SearchActivity::class.java)
                .putExtra(AppRouter.KEY_QUERY, "offline selection fixture")
                .putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
                .putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)
            ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
                for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
                    if (preset == MiyorareThemePreset.EMERALD) {
                        prefs.edit().putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name).commit()
                        scenario.recreate()
                    }
                    val filters = AtomicReference<StateFlow<Boolean>>()
                    scenario.onActivity { filters.set(ViewModelProvider(it)[SearchViewModel::class.java].hasActiveFilters) }
                    runBlocking { withTimeout(5_000) { filters.get().first { it } } }
                    instrumentation.waitForIdleSync()
                    scenario.onActivity { activity ->
                        val palette = checkNotNull(activity.miyorareViewPaletteFromPreferences())
                        assertEquals(preset, palette.preset)
                        val manga = activity.findViewById<MaterialButton>(R.id.button_search_manga)
                        val novel = activity.findViewById<MaterialButton>(R.id.button_search_novel)
                        assertTrue(manga.isChecked && !novel.isChecked)
                        assertEquals(palette.primaryContainer, manga.backgroundTintList!!.forView(manga))
                        assertEquals(palette.onPrimaryContainer, manga.currentTextColor)
                        assertEquals(palette.onPrimaryContainer, manga.iconTint!!.forView(manga))
                        assertEquals(palette.surfaceContainer, novel.backgroundTintList!!.forView(novel))
                        assertEquals(palette.onSurfaceVariant, novel.iconTint!!.forView(novel))
                        manga.isEnabled = false
                        assertEquals(97, Color.alpha(manga.currentTextColor))
                        manga.isEnabled = true
                        assertEquals(palette.primary, checkNotNull(activity.filterBadgeColor))
                        val menu = activity.viewBinding.toolbar.menu
                        val icon = checkNotNull(menu.findItem(R.id.action_search_kind).icon)
                        val oldBounds = icon.copyBounds()
                        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                        icon.setBounds(0, 0, 96, 96)
                        icon.draw(Canvas(bitmap))
                        icon.bounds = oldBounds
                        val pixels = IntArray(96 * 96)
                        bitmap.getPixels(pixels, 0, 96, 0, 0, 96, 96)
                        assertTrue("Active filter icon must render in primary", palette.primary in pixels)
                        val simple = menu.findItem(R.id.action_kind_simple)
                        assertTrue(simple.isChecked)
                        val radio = activity.layoutInflater.inflate(
                            R.layout.abc_list_menu_item_radio, null,
                        ) as RadioButton
                        radio.isChecked = simple.isChecked
                        assertEquals(palette.primary, radio.buttonTintList!!.forView(radio))
                        radio.isChecked = false
                        assertEquals(palette.onSurfaceVariant, radio.buttonTintList!!.forView(radio))
                        val checkbox = activity.layoutInflater.inflate(
                            R.layout.abc_list_menu_item_checkbox, null,
                        ) as CheckBox
                        checkbox.isChecked = menu.findItem(R.id.action_filter_local_only).isChecked
                        assertTrue(checkbox.isChecked)
                        assertEquals(palette.primary, checkbox.buttonTintList!!.forView(checkbox))
                        checkMixedChoices(activity, palette)
                    }
                }
            }
        } finally {
            prefs.edit().apply {
                previous.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        else -> remove(key)
                    }
                }
            }.commit()
        }
    }

    private fun ColorStateList.forView(view: View) = getColorForState(view.drawableState, defaultColor)

    private fun checkMixedChoices(activity: SearchActivity, palette: MiyorareViewPalette) {
        var toggles = 0
        val dialog = MaterialAlertDialogBuilder(activity)
            .setSingleChoiceItems(arrayOf("One", "Two"), 0) { _, _ -> error("Unexpected selection") }
            .setCheckbox(R.string.local_library_only, true) { _, _ -> toggles++ }
            .show()
        try {
            val list = dialog.listView
            assertEquals(0, list.checkedItemPosition)
            val row = list.adapter.getView(0, null, list) as CheckedTextView
            row.isChecked = true
            val colors = checkNotNull(row.compoundDrawableTintList ?: row.checkMarkTintList)
            assertEquals(palette.primary, colors.forView(row))
            row.isChecked = false
            assertEquals(palette.onSurfaceVariant, colors.forView(row))
            val checkbox = checkNotNull(dialog.findViewById<MaterialCheckBox>(R.id.checkbox))
            assertTrue(checkbox.isChecked)
            assertEquals(palette.primary, checkbox.buttonTintList!!.forView(checkbox))
            assertEquals(palette.onPrimary, checkbox.buttonIconTintList!!.forView(checkbox))
            checkbox.isEnabled = false
            assertEquals(97, Color.alpha(checkbox.buttonTintList!!.forView(checkbox)))
            assertEquals(0, toggles)
            assertEquals(0, list.checkedItemPosition)
            val toggle = MaterialSwitch(dialog.context).apply {
                isChecked = true
                applyNormalChoiceColors()
            }
            assertEquals(palette.primary, toggle.trackTintList!!.forView(toggle))
            assertEquals(palette.onPrimary, toggle.thumbTintList!!.forView(toggle))
            toggle.isChecked = false
            assertEquals(palette.onSurfaceVariant, toggle.thumbTintList!!.forView(toggle))
        } finally {
            dialog.dismiss()
        }
    }

    @Test fun narrowHeadersKeepMetadataAndActionsReadable() = withRows { row, width, scale, bind ->
        val failures = mutableListOf<String>()
        val header = row.findViewById<LinearLayout>(R.id.source_header)
        val title = row.findViewById<TextView>(R.id.textView_title)
        val language = row.findViewById<TextView>(R.id.text_view_source_language)
        val count = row.findViewById<TextView>(R.id.text_view_result_count)
        val status = row.findViewById<TextView>(R.id.text_view_status)
        val more = row.findViewById<TextView>(R.id.button_more)
        for (loading in listOf(false, true)) for (longName in listOf(false, true)) {
            bind(0, loading, null)
            // Simulate extension metadata without requiring a third-party extension or network.
            title.text = if (longName) "A Very Long Extension Source Name" else "Shinigami"
            language.text = "EN-GB"
            measureRow(row, width)
            val tag = "${width}dp font=$scale loading=$loading longName=$longName"
            val views = listOf("title" to title, "language" to language, "count" to count,
                "status" to status, "showAll" to more)
            val report = views.joinToString { (name, view) ->
                val layout = view.layout
                "$name=${view.width}x${view.height}px lines=${layout?.lineCount} ellipsis=" +
                    (layout?.let { l -> (0 until l.lineCount).sumOf { l.getEllipsisCount(it) } } ?: -1)
            }
            Log.i("GlobalSearchGeometry", "$tag header=${header.width}x${header.height}px $report")
            if (scale == 1f && header.orientation != LinearLayout.HORIZONTAL) {
                failures += "$tag ordinary header must remain horizontal"
            }
            if (scale == 2f && header.orientation != LinearLayout.VERTICAL) {
                failures += "$tag constrained header must give the action its own row"
            }
            if (header.orientation == LinearLayout.VERTICAL &&
                more.top < row.findViewById<View>(R.id.source_identity).bottom) {
                failures += "$tag action overlaps identity row"
            }
            for ((name, view) in views) {
                val bounds = Rect(0, 0, view.width, view.height)
                header.offsetDescendantRectToMyCoords(view, bounds)
                val textLayout = view.layout
                val fits = view.visibility == View.VISIBLE && view.width > 0 && view.height > 0 &&
                    bounds.left >= 0 && bounds.top >= 0 &&
                    bounds.right <= header.width && bounds.bottom <= header.height &&
                    view.width > view.compoundPaddingLeft + view.compoundPaddingRight &&
                    textLayout != null && textLayout.lineCount > 0 &&
                    textLayout.height <= view.height - view.compoundPaddingTop - view.compoundPaddingBottom
                val complete = textLayout != null && textLayout.lineCount > 0 &&
                    (0 until textLayout.lineCount).all { textLayout.getEllipsisCount(it) == 0 } &&
                    textLayout.getLineEnd(textLayout.lineCount - 1) >= textLayout.text.length
                // Long source names may intentionally ellipsize; metadata/actions and short
                // names must remain readable. Do not fail merely because a header grows taller.
                val readable = if (name == "title" && longName) {
                    textLayout != null && textLayout.lineCount > 0 &&
                        (textLayout.lineCount > 1 || textLayout.getEllipsisCount(0) == 0 ||
                            textLayout.getEllipsisStart(0) > 0)
                } else complete
                if (!fits || !readable) failures += "$tag $name fits=$fits readable=$readable $report"
            }
        }
        // The same holder must recover its horizontal layout when the available width
        // increases, then return to stacked rows without stale state on a narrow screen.
        if (scale == 2f) {
            bind(0, false, null)
            title.text = "Shinigami"
            language.text = "EN-GB"
            for ((probeWidth, expected) in listOf(width to LinearLayout.VERTICAL,
                600 to LinearLayout.HORIZONTAL, width to LinearLayout.VERTICAL)) {
                measureRow(row, probeWidth)
                if (header.orientation != expected) {
                    failures += "font=$scale width=$probeWidth stale orientation=${header.orientation}, expected=$expected"
                }
            }
        }
        failures
    }

    @Test fun sourceStatusStaysBesideShortTitleAcrossBindings() = withRows { row, width, scale, bind ->
        val failures = mutableListOf<String>()
        val title = row.findViewById<TextView>(R.id.textView_title)
        val status = row.findViewById<TextView>(R.id.text_view_status)
        val language = row.findViewById<TextView>(R.id.text_view_source_language)
        val margin = (status.layoutParams as ViewGroup.MarginLayoutParams).marginStart
        val tolerance = ceil(2f * row.resources.displayMetrics.density).toInt()
        val states = listOf(
            Triple(false, null, "✓"),
            Triple(true, null, "…"),
            Triple(false, IllegalStateException("Synthetic source failure"), "⚠"),
        )
        // Use actual adapter bindings, including error and loading transitions on the same holder.
        for ((loading, error, symbol) in states) for (name in listOf("A", "Komi")) {
            bind(0, loading, error)
            title.text = name
            language.text = "EN-GB"
            measureRow(row, width)
            val textLayout = title.layout
            val tag = "${width}dp font=$scale status=$symbol title=$name"
            if (textLayout == null || textLayout.lineCount != 1 ||
                textLayout.getEllipsisCount(0) != 0 || status.visibility != View.VISIBLE ||
                status.text.toString() != symbol || title.parent !== status.parent) {
                failures += "$tag expected a visible bound status and complete single-line title"
                continue
            }
            // Compare the rendered text edge, not the weighted TextView's right bound.
            val textEnd = title.left + title.compoundPaddingLeft + textLayout.getLineRight(0)
            val gap = status.left - textEnd
            Log.i("GlobalSearchGeometry", "$tag statusGap=${gap}px expectedMargin=${margin}px")
            if (gap < margin - tolerance || gap > margin + tolerance) {
                failures += "$tag status gap=${gap}px expected=${margin}px ±${tolerance}px"
            }
        }
        failures
    }

    @Test fun singleAndMultipleResultsKeepSameMeasuredCoverGeometry() = withRows { row, width, scale, bind ->
        val failures = mutableListOf<String>()
        val rail = row.findViewById<RecyclerView>(R.id.recyclerView)
        var reference: Pair<Int, Int>? = null
        for (count in listOf(1, 5, 1)) {
            bind(count, false, null)
            measureRow(row, width)
            // A second layout lets the attach-driven DynamicItemSizeResolver settle.
            measureRow(row, width)
            val covers = (0 until rail.childCount).map { index ->
                val cover = rail.getChildAt(index).findViewById<View>(R.id.imageView_cover)
                cover.width to cover.height
            }
            val tag = "${width}dp font=$scale count=$count"
            Log.i("GlobalSearchGeometry", "$tag rail=${rail.width}x${rail.height}px covers=$covers")
            if (covers.isEmpty() || (count == 5 && covers.size < 2)) {
                failures += "$tag missing visible cover measurements: $covers"
                continue
            }
            if (reference == null) reference = covers.first()
            for ((w, h) in covers) {
                if (w <= 0 || h <= 0 || abs(h - w * 18f / 13f) > 2f ||
                    (w to h) != reference) {
                    failures += "$tag cover=${w}x${h}px reference=$reference (expected same 13:18 geometry)"
                }
            }
        }
        failures
    }

    private fun withRows(probe: (View, Int, Float, (Int, Boolean, Throwable?) -> Unit) -> List<String>) {
        val failures = mutableListOf<String>()
        ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
                val styleKey = MiyorareAppearance.KEY_DESIGN_STYLE
                val oldStyle = prefs.getString(styleKey, null)
                val hadGridSize = prefs.contains(AppSettings.KEY_GRID_SIZE)
                val oldGridSize = settings.gridSize
                try {
                    prefs.edit().putString(styleKey, MiyorareDesignStyle.MODERN.name)
                        .putInt(AppSettings.KEY_GRID_SIZE, 100).commit()
                    for (width in listOf(320, 360)) for (scale in listOf(1f, 1.3f, 2f)) {
                        val config = Configuration(activity.resources.configuration).apply {
                            screenWidthDp = width
                            fontScale = scale
                            setLocale(java.util.Locale.ENGLISH)
                        }
                        // Keep the Activity in the context chain for Hilt-injected image views.
                        val themed = ContextThemeWrapper(activity, R.style.Theme_Kotatsu).apply {
                            applyOverrideConfiguration(config)
                            theme.applyStyle(R.style.ThemeOverlay_MiyorareModern, true)
                        }
                        val host = FrameLayout(themed)
                        activity.addContentView(host, ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                        try {
                            val resolver = DynamicItemSizeResolver(themed.resources, activity, settings, adjustWidth = true)
                            val listener = object : MangaDetailsClickListener {
                                override fun onReadClick(manga: Manga, view: View) = Unit
                                override fun onTagClick(manga: Manga, tag: MangaTag, view: View) = Unit
                                override fun onItemClick(item: MangaListModel, view: View) = Unit
                            }
                            val adapter = ListDelegationAdapter(searchResultsAD(
                                RecyclerView.RecycledViewPool(), resolver, MangaSelectionDecoration(themed),
                                listener, OnListItemClickListener<SearchResultsListModel> { _, _ -> },
                            ))
                            fun group(count: Int, loading: Boolean, error: Throwable? = null) = SearchResultsListModel(
                                titleResId = 0, source = LocalMangaSource, listFilter = null, sortOrder = null,
                                list = List(count) { index ->
                                    MangaGridModel(
                                        manga = SampleData.manga.copy(id = SampleData.manga.id + index,
                                            coverUrl = null, source = UnknownMangaSource),
                                        override = null, counter = 0, progress = null, isFavorite = false,
                                        isSaved = false, isTitleOverCover = true, unreadCount = null,
                                    )
                                }, error = error, isLoading = loading,
                            )
                            adapter.items = listOf(group(0, false))
                            val holder = adapter.createViewHolder(host, adapter.getItemViewType(0))
                            val row = holder.itemView
                            host.addView(row)
                            failures += probe(row, width, scale) { count, loading, error ->
                                adapter.items = listOf(group(count, loading, error))
                                adapter.bindViewHolder(holder, 0)
                            }
                        } finally {
                            host.removeAllViews()
                            (host.parent as? ViewGroup)?.removeView(host)
                        }
                    }
                } finally {
                    prefs.edit().apply {
                        if (oldStyle == null) remove(styleKey) else putString(styleKey, oldStyle)
                        if (hadGridSize) putInt(AppSettings.KEY_GRID_SIZE, oldGridSize)
                        else remove(AppSettings.KEY_GRID_SIZE)
                    }.commit()
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun measureRow(row: View, widthDp: Int) {
        val width = (widthDp * row.resources.displayMetrics.density).roundToInt()
        row.requestLayout()
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
    }
}
