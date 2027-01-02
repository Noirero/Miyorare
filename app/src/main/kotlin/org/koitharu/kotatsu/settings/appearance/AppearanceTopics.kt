package org.koitharu.kotatsu.settings.appearance

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset

/** Titles identify destinations independently of the language used to find them. */
internal enum class AppearanceTopic(
    @StringRes val title: Int,
    @DrawableRes val icon: Int,
    vararg val controls: Int,
) {
    THEME(
        R.string.appearance_topic_theme, R.drawable.ic_palette,
        R.string.miyorare_design_style, R.string.miyorare_settings_icon_style,
        R.string.miyorare_settings_icon_custom, R.string.miyorare_display_mode,
        R.string.miyorare_modern_visual_theme, R.string.miyorare_colour_palette,
        R.string.miyorare_custom_background_choose, R.string.miyorare_custom_background_use_colors,
        R.string.miyorare_custom_background_intensity, R.string.miyorare_custom_accent,
        R.string.miyorare_custom_background_remove, R.string.black_dark_theme,
        R.string.visual_effects, R.string.ui_scale, R.string.color_theme, R.string.miyorare_reset_appearance,
    ),
    LIST(
        R.string.manga_list, R.drawable.ic_grid,
        R.string.list_mode, R.string.grid_size, R.string.show_quick_filters,
        R.string.show_reading_indicators, R.string.badges_in_lists, R.string.favourites_title_animation,
        R.string.miyorare_favourites_border_style, R.string.favourites_title_opacity, R.string.favourites_scroll_mode,
        R.string.favourites_loading_mode, R.string.title_tap_to_read, R.string.duplicates_check,
    ),
    DETAILS(
        R.string.appearance_topic_details, R.drawable.ic_list_detailed,
        R.string.manga_details_styles, R.string.collapse_long_description, R.string.show_pages_thumbs,
        R.string.default_tab, R.string.details_appearance,
    ),
    HOME(
        R.string.appearance_topic_home, R.drawable.ic_drawer_menu,
        R.string.search_suggestions, R.string.main_screen_sections, R.string.navigation_transition_title,
        R.string.main_screen_fab, R.string.main_continue_button_position,
        R.string.navigation_bar_background, R.string.show_labels_in_navbar,
        R.string.settings_feed, R.string.settings_advanced,
    ),
    PACKS(
        R.string.appearance_topic_packs, R.drawable.ic_font,
        R.string.font_title, R.string.icon_title,
    ),
    LANGUAGE(R.string.language, R.drawable.ic_language, R.string.language),
    HAPTICS(R.string.haptic_feedback, R.drawable.ic_haptic, R.string.haptic_feedback);

    companion object {
        fun containing(@StringRes control: Int) =
            if (control == THEME.title) THEME else entries.firstOrNull { control in it.controls }
    }
}

internal data class AppearanceResult(
    val topic: AppearanceTopic,
    @StringRes val control: Int,
    val keywords: String,
)

private val separators = Regex("[^\\p{L}\\p{N}]+")
private fun String.normalized() = lowercase().replace(separators, " ").trim()

internal fun List<(Int) -> String>.matchesTitle(@StringRes title: Int, query: String): Boolean {
    val name = query.normalized()
    return name.isNotEmpty() && any { name in it(title).normalized() }
}

internal fun appearanceIndex(languages: List<(Int) -> String>, normalModern: Boolean = false): List<AppearanceResult> =
    AppearanceTopic.entries.flatMap { topic ->
        topic.controls.map { control ->
            val terms = listOf(control, topic.title) + relatedLabels(control, normalModern)
            val keywords = languages.joinToString(" ") { lookup -> terms.joinToString(" ") { lookup(it) } }
            AppearanceResult(topic, control, keywords.normalized())
        }
    }

internal fun List<AppearanceResult>.matching(query: String): List<AppearanceResult> {
    val words = query.normalized().split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    return filter { entry -> words.all { it in entry.keywords } }
}

// Match names on previews and deeper screens to the existing row that opens them.
private fun relatedLabels(control: Int, normalModern: Boolean): List<Int> = when (control) {
    R.string.black_dark_theme -> listOf(R.string.black_dark_theme_summary)
    R.string.miyorare_modern_visual_theme -> MiyorareThemePreset.entries.map { it.titleResId }
    R.string.miyorare_custom_background_choose -> listOf(R.string.miyorare_custom_background_preview)
    R.string.manga_details_styles -> MangaDetailsVisualStyle.entries.map { it.title } +
        R.string.manga_details_style_current_preview
    R.string.details_appearance -> listOf(R.string.details_ui, R.string.details_backdrop, R.string.details_backdrop_blur)
    R.string.navigation_transition_title -> listOf(
        R.string.navigation_motion_title, R.string.navigation_screen_transition_title, R.string.navigation_transition_reset,
    )
    R.string.navigation_bar_background -> listOf(R.string.navigation_bar_background_preview)
    R.string.settings_feed -> listOf(R.string.feed_swipe_gestures, R.string.feed_counter_dot)
    R.string.settings_advanced -> listOf(
        R.string.hide_status_bar, R.string.use_legacy_navigation_bar, R.string.pin_navigation_ui,
        R.string.exit_confirmation, R.string.history_shortcuts,
    ) + if (normalModern) listOf(
        R.string.nav_layout_title, R.string.nav_layout_legacy, R.string.nav_layout_side, R.string.nav_layout_below,
    ) else emptyList()
    R.string.font_title -> listOf(R.string.appearance_topic_font)
    R.string.icon_title -> listOf(R.string.appearance_topic_icons)
    else -> emptyList()
}

internal fun listSummary(mode: ListMode, name: String, gridSize: Int): String = when (mode) {
    ListMode.GRID, ListMode.COVER_ONLY -> "$name $gridSize%"
    else -> name
}

internal data class AppearanceConditions(
    val modern: Boolean,
    val custom: Boolean = false,
    val hasImage: Boolean = false,
    val syncColors: Boolean = false,
    val hasPreview: Boolean = hasImage,
) {
    @StringRes
    fun hintFor(control: Int): Int? = when (control) {
        R.string.color_theme -> if (modern) R.string.appearance_topic_needs_classic else null
        R.string.miyorare_modern_visual_theme, R.string.miyorare_colour_palette,
        R.string.visual_effects, R.string.miyorare_favourites_border_style, R.string.favourites_title_opacity ->
            if (!modern) R.string.appearance_topic_needs_modern else null
        R.string.miyorare_custom_background_choose, R.string.miyorare_custom_background_use_colors,
        R.string.miyorare_custom_background_intensity, R.string.miyorare_custom_accent,
        R.string.miyorare_custom_background_remove -> when {
            !modern -> R.string.appearance_topic_needs_modern
            !custom -> R.string.appearance_topic_needs_custom
            control == R.string.miyorare_custom_accent ->
                if (hasImage && syncColors) R.string.appearance_topic_needs_accent else null
            control == R.string.miyorare_custom_background_choose -> null
            !hasImage || (!hasPreview && control != R.string.miyorare_custom_background_remove) ->
                R.string.appearance_topic_needs_image
            control == R.string.miyorare_custom_background_intensity && !syncColors ->
                R.string.appearance_topic_needs_sync
            else -> null
        }
        else -> null
    }
}
