package org.koitharu.kotatsu.settings.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.ListMode

class AppearanceTopicsTest {

    @Test fun directoryTitlesAndLegacyThemeControlsResolveInBothLanguages() {
        val theme = R.string.appearance_topic_theme
        val surface = R.string.surface_style_title
        val labels = listOf<(Int) -> String>(
            { if (it == theme) "Theme & colours" else "Surface style" },
            { if (it == theme) "Tema & warna" else "Gaya permukaan" },
        )
        for (name in listOf("Tema & warna", " theme COLOURS ")) {
            assertTrue(labels.matchesTitle(theme, name))
            assertTrue(!labels.matchesTitle(surface, name))
        }
        for (name in listOf("gaya permukaan", "Surface style")) {
            assertTrue(labels.matchesTitle(surface, name))
            assertTrue(!labels.matchesTitle(theme, name))
        }
        assertTrue(!labels.matchesTitle(theme, "&"))
        assertEquals(AppearanceTopic.THEME, AppearanceTopic.containing(theme))
        assertNull(AppearanceTopic.containing(surface))
    }

    @Test fun bothLayoutNamesFindAdvancedOnlyInNormalModern() {
        val labels = mapOf(R.string.nav_layout_below to "Modern bawah", R.string.nav_layout_side to "Modern with side label")
        val languages = listOf<(Int) -> String>({ labels[it].orEmpty() })
        for (query in labels.values) {
            assertTrue(appearanceIndex(languages, false).matching(query).isEmpty())
            assertEquals(R.string.settings_advanced, appearanceIndex(languages, true).matching(query).single().control)
        }
    }

    @Test fun allOriginalControlsHaveExactlyOneDoor() {
        val expected = mapOf(
            AppearanceTopic.THEME to listOf(
                R.string.miyorare_design_style, R.string.miyorare_settings_icon_style,
                R.string.miyorare_settings_icon_custom, R.string.miyorare_display_mode,
                R.string.miyorare_modern_visual_theme, R.string.miyorare_colour_palette,
                R.string.miyorare_custom_background_choose, R.string.miyorare_custom_background_use_colors,
                R.string.miyorare_custom_background_intensity, R.string.miyorare_custom_accent,
                R.string.miyorare_custom_background_remove, R.string.black_dark_theme,
                R.string.visual_effects, R.string.ui_scale, R.string.color_theme, R.string.miyorare_reset_appearance,
            ),
            AppearanceTopic.LIST to listOf(
                R.string.list_mode, R.string.grid_size, R.string.show_quick_filters, R.string.show_reading_indicators,
                R.string.badges_in_lists, R.string.favourites_title_animation, R.string.miyorare_favourites_border_style,
                R.string.favourites_title_opacity, R.string.favourites_scroll_mode, R.string.favourites_loading_mode,
                R.string.title_tap_to_read, R.string.duplicates_check,
            ),
            AppearanceTopic.DETAILS to listOf(
                R.string.manga_details_styles, R.string.collapse_long_description, R.string.show_pages_thumbs,
                R.string.default_tab, R.string.details_appearance,
            ),
            AppearanceTopic.HOME to listOf(
                R.string.search_suggestions, R.string.main_screen_sections, R.string.navigation_transition_title,
                R.string.main_screen_fab, R.string.main_continue_button_position,
                R.string.navigation_bar_background, R.string.show_labels_in_navbar,
                R.string.settings_feed, R.string.settings_advanced,
            ),
            AppearanceTopic.PACKS to listOf(R.string.font_title, R.string.icon_title),
            AppearanceTopic.LANGUAGE to listOf(R.string.language),
            AppearanceTopic.HAPTICS to listOf(R.string.haptic_feedback),
        )
        assertEquals(expected.keys.toList(), AppearanceTopic.entries)
        val controls = AppearanceTopic.entries.flatMap { it.controls.asList() }
        assertEquals(46, controls.size)
        assertEquals(46, controls.distinct().size)
        expected.forEach { (topic, titles) ->
            assertEquals(titles, topic.controls.asList())
            titles.forEach { assertEquals(topic, AppearanceTopic.containing(it)) }
        }
        assertNull(AppearanceTopic.containing(0))
    }

    @Test fun bothLanguagesAndPreviewNamesRouteToTheSameControl() {
        val en = mapOf(
            R.string.favourites_title_opacity to "Title background opacity",
            R.string.grid_size to "Grid size", R.string.navigation_bar_background to "Navigation bar background",
            R.string.navigation_bar_background_preview to "Background preview",
            R.string.manga_details_styles to "Manga Details Style", R.string.manga_details_style_bloom to "Bloom",
        )
        val id = mapOf(
            R.string.favourites_title_opacity to "Kepekatan background judul",
            R.string.grid_size to "Ukuran kisi", R.string.navigation_bar_background to "Latar bilah navigasi",
            R.string.manga_details_styles to "Gaya Detail Manga", R.string.ui_scale to "Ukuran tampilan",
            R.string.black_dark_theme_summary to "Menggunakan daya lebih sedikit pada layar AMOLED",
        )
        val index = appearanceIndex(listOf({ en[it].orEmpty() }, { id[it].orEmpty() }))
        for (query in listOf("kepekatan background judul", "title background opacity")) {
            val result = index.matching(query).single()
            assertEquals(AppearanceTopic.LIST, result.topic)
            assertEquals(R.string.favourites_title_opacity, result.control)
        }
        assertEquals(setOf(AppearanceTopic.THEME, AppearanceTopic.LIST), index.matching("ukuran").map { it.topic }.toSet())
        for (query in listOf("  ukuran   KISI", "Grid size", "kisi grid")) {
            assertEquals(R.string.grid_size, index.matching(query).single().control)
        }
        for (query in listOf("latar bilah", "navigation bar", "background preview")) {
            val result = index.matching(query).single()
            assertEquals(AppearanceTopic.HOME, result.topic)
            assertEquals(R.string.navigation_bar_background, result.control)
        }
        assertEquals(R.string.black_dark_theme, index.matching("amoled").single().control)
        assertEquals(R.string.manga_details_styles, index.matching("Bloom").single().control)
        assertTrue(index.matching("  ").isEmpty())
        assertTrue(index.matching("nonexistent").isEmpty())
    }

    @Test fun unavailableRowsRemainDiscoverableWithoutChangingStyleOrImageOptions() {
        val classic = AppearanceConditions(modern = false)
        val modern = AppearanceConditions(modern = true)
        val custom = modern.copy(custom = true)
        val synced = AppearanceConditions(modern = true, custom = true, hasImage = true, syncColors = true)
        val manual = synced.copy(syncColors = false)
        assertNull(classic.hintFor(R.string.color_theme))
        assertEquals(R.string.appearance_topic_needs_modern, classic.hintFor(R.string.miyorare_favourites_border_style))
        assertNull(modern.hintFor(R.string.miyorare_favourites_border_style))
        assertEquals(R.string.appearance_topic_needs_modern, classic.hintFor(R.string.favourites_title_opacity))
        assertNull(modern.hintFor(R.string.favourites_title_opacity))
        assertEquals(R.string.appearance_topic_needs_classic, modern.hintFor(R.string.color_theme))
        assertEquals(R.string.appearance_topic_needs_custom, modern.hintFor(R.string.miyorare_custom_background_choose))
        assertEquals(R.string.appearance_topic_needs_image, custom.hintFor(R.string.miyorare_custom_background_use_colors))
        assertEquals(R.string.appearance_topic_needs_accent, synced.hintFor(R.string.miyorare_custom_accent))
        assertEquals(R.string.appearance_topic_needs_sync, manual.hintFor(R.string.miyorare_custom_background_intensity))
        for (control in AppearanceTopic.entries.flatMap { it.controls.asList() }) {
            assertTrue(listOf(classic, modern, custom, synced, manual).any { it.hintFor(control) == null })
        }
    }

    @Test fun listSummaryOnlyReportsSizeForGridLayouts() {
        assertEquals("Kisi 125%", listSummary(ListMode.GRID, "Kisi", 125))
        assertEquals("Grid 90%", listSummary(ListMode.GRID, "Grid", 90))
        assertEquals("Cover only 95%", listSummary(ListMode.COVER_ONLY, "Cover only", 95))
        assertEquals("List", listSummary(ListMode.LIST, "List", 125))
        assertEquals("Details", listSummary(ListMode.DETAILED_LIST, "Details", 90))
    }
}
