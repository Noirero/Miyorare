package org.koitharu.kotatsu.settings.search

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import dagger.Reusable
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.local.ui.periodical.PeriodicalBackupSettingsFragment
import org.koitharu.kotatsu.core.LocalizedAppContext
import org.koitharu.kotatsu.core.network.DoHManager
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ColorScheme
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle
import org.koitharu.kotatsu.core.prefs.MiyorareSettingsIconStyle
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.download.ui.worker.DownloadPerformanceSettings
import org.koitharu.kotatsu.favourites.domain.FavouriteHeaderScrollMode
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleMotion
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.settings.AdvancedNetworkSettingsFragment
import org.koitharu.kotatsu.settings.AppearanceAdvancedSettingsFragment
import org.koitharu.kotatsu.settings.AppearanceSettingsFragment
import org.koitharu.kotatsu.settings.nav.NavigationTransitionSettingsFragment
import org.koitharu.kotatsu.core.prefs.NavigationTransitionPreferences
import org.koitharu.kotatsu.settings.BackupSettingsFragment
import org.koitharu.kotatsu.settings.ConnectedServicesSettingsFragment
import org.koitharu.kotatsu.settings.DownloadsSettingsFragment
import org.koitharu.kotatsu.settings.FeedAppearanceSettingsFragment
import org.koitharu.kotatsu.settings.InsightsSettingsFragment
import org.koitharu.kotatsu.settings.NetworkSettingsFragment
import org.koitharu.kotatsu.settings.PrivateFavouritesSettingsFragment
import org.koitharu.kotatsu.settings.PrivacySecuritySettingsFragment
import org.koitharu.kotatsu.settings.ProxySettingsFragment
import org.koitharu.kotatsu.settings.ReaderAdvancedSettingsFragment
import org.koitharu.kotatsu.settings.ReaderSettingsFragment
import org.koitharu.kotatsu.settings.StorageSettingsFragment
import org.koitharu.kotatsu.settings.SuggestionsSettingsFragment
import org.koitharu.kotatsu.settings.about.AboutSettingsFragment
import org.koitharu.kotatsu.settings.about.DiagnosticsFragment
import org.koitharu.kotatsu.settings.about.ProjectCreditsFragment
import org.koitharu.kotatsu.settings.appearance.PreviewSettingsFragment
import org.koitharu.kotatsu.settings.discord.DiscordSettingsFragment
import org.koitharu.kotatsu.settings.fonts.FontSettingsFragment
import org.koitharu.kotatsu.settings.icons.IconSettingsFragment
import org.koitharu.kotatsu.settings.sources.ExtensionsSettingsFragment
import org.koitharu.kotatsu.settings.sources.KotatsuParsersSettingsFragment
import org.koitharu.kotatsu.settings.tracker.TrackerDiagnosticsSettingsFragment
import org.koitharu.kotatsu.settings.tracker.TrackerSettingsFragment
import org.koitharu.kotatsu.settings.userdata.storage.DataCleanupSettingsFragment
import org.koitharu.kotatsu.sync.ui.SyncSettingsFragment
import javax.inject.Inject

@Reusable
@SuppressLint("RestrictedApi")
class SettingsSearchHelper @Inject constructor(
    @LocalizedAppContext private val context: Context,
) {

    fun inflatePreferences(normalModern: Boolean = false): List<SettingsItem> {
        val result = ArrayList<SettingsItem>()
        val ctx = context

        var sectionIconRes = 0
        var sectionPaletteKey = ""

        fun addItem(
            key: String,
            titleRes: Int,
            summaryRes: Int? = null,
            breadcrumbs: List<String>,
            fragmentClass: Class<out Fragment>,
            keywordRes: IntArray = IntArray(0),
            keywordArrayRes: IntArray = IntArray(0),
            keywordText: List<String> = emptyList(),
        ) {
            val title = ctx.getString(titleRes)
            val summary = summaryRes?.let(ctx::getString).orEmpty()
            val keywords = keywordRes.map(ctx::getString) +
                keywordArrayRes.flatMap { ctx.resources.getStringArray(it).asList() } +
                keywordText
            val searchText = buildSearchText(title, key, summary, breadcrumbs, keywords)
            result.add(
                SettingsItem(
                    key = key,
                    titleRes = titleRes,
                    title = title,
                    breadcrumbs = breadcrumbs,
                    searchText = searchText,
                    fragmentClass = fragmentClass,
                    sectionIconRes = sectionIconRes,
                    sectionPaletteKey = sectionPaletteKey,
                ),
            )
        }

        fun section(
            @StringRes titleRes: Int,
            @DrawableRes iconRes: Int,
            paletteKey: String,
            block: (List<String>) -> Unit,
        ) {
            sectionIconRes = iconRes
            sectionPaletteKey = paletteKey
            block(listOf(ctx.getString(titleRes)))
        }

        fun group(
            sectionCrumbs: List<String>,
            @StringRes groupTitleRes: Int,
            block: (List<String>) -> Unit,
        ) {
            block(sectionCrumbs + ctx.getString(groupTitleRes))
        }

        section(R.string.settings_appearance_navigation, R.drawable.ic_appearance, "appearance") { sectionCrumbs ->
            group(sectionCrumbs, R.string.appearance_topic_theme) { crumbs ->
                addItem(MiyorareAppearance.KEY_DESIGN_STYLE, R.string.miyorare_design_style, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(MiyorareAppearance.KEY_SETTINGS_ICON_STYLE, R.string.miyorare_settings_icon_style, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java, keywordText = MiyorareSettingsIconStyle.entries.map { ctx.getString(it.titleResId) } + ctx.getString(R.string.miyorare_settings_icon_custom))
                addItem(
                    MiyorareAppearance.KEY_THEME_PRESET,
                    R.string.miyorare_modern_visual_theme,
                    breadcrumbs = crumbs,
                    fragmentClass = AppearanceSettingsFragment::class.java,
                    keywordText = MiyorareThemePreset.entries.map { ctx.getString(it.titleResId) },
                )
                addItem(
                    MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
                    R.string.miyorare_colour_palette,
                    R.string.miyorare_colour_palette_summary,
                    crumbs,
                    AppearanceSettingsFragment::class.java,
                    keywordRes = intArrayOf(R.string.miyorare_palette_match_theme),
                    keywordText = ColorScheme.getAvailableList().map { ctx.getString(it.titleResId) },
                )
                addItem("appearance_custom_icons", R.string.miyorare_settings_icon_custom, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(MiyorareAppearance.KEY_CUSTOM_ACCENT, R.string.miyorare_custom_accent, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_REVISION, R.string.miyorare_custom_background_choose, R.string.miyorare_custom_background_choose_summary, crumbs, AppearanceSettingsFragment::class.java)
                addItem(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC, R.string.miyorare_custom_background_use_colors, R.string.miyorare_custom_background_use_colors_summary, crumbs, AppearanceSettingsFragment::class.java)
                addItem(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_INTENSITY, R.string.miyorare_custom_background_intensity, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem("appearance_remove_background", R.string.miyorare_custom_background_remove, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_COLOR_THEME, R.string.color_theme, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_THEME, R.string.miyorare_display_mode, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.themes))
                addItem(AppSettings.KEY_THEME_AMOLED, R.string.black_dark_theme, R.string.black_dark_theme_summary, crumbs, AppearanceSettingsFragment::class.java)
                addItem(VisualEffectPreferences.KEY_LEVEL, R.string.visual_effects, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_APP_LOCALE, R.string.language, breadcrumbs = sectionCrumbs + ctx.getString(R.string.language), fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_UI_SCALE, R.string.ui_scale, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java, keywordRes = intArrayOf(R.string.ui_scale_smallest, R.string.ui_scale_smaller, R.string.ui_scale_default, R.string.ui_scale_larger, R.string.ui_scale_largest))
                addItem(AppSettings.KEY_HAPTIC_FEEDBACK, R.string.haptic_feedback, R.string.haptic_feedback_summary, sectionCrumbs + ctx.getString(R.string.haptic_feedback), AppearanceSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.manga_list) { crumbs ->
                addItem(AppSettings.KEY_LIST_MODE, R.string.list_mode, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.list_modes))
                addItem(AppSettings.KEY_GRID_SIZE, R.string.grid_size, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_QUICK_FILTER, R.string.show_quick_filters, R.string.show_quick_filters_summary, crumbs, AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_PROGRESS_INDICATORS, R.string.show_reading_indicators, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_MANGA_LIST_BADGES, R.string.badges_in_lists, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.list_badges))
                addItem(FavouriteTitleMotion.KEY, R.string.favourites_title_animation, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY, R.string.favourites_title_opacity, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java, keywordText = listOf("Kepekatan background judul", "Title background opacity"))
                addItem(MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE, R.string.miyorare_favourites_border_style, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java, keywordText = MiyorareFavouritesCardBorderStyle.entries.map { ctx.getString(it.titleResId) })
                addItem(FavouriteHeaderScrollMode.KEY_PREFERENCE, R.string.favourites_scroll_mode, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_FAVOURITES_LIST_LOADING_MODE, R.string.favourites_loading_mode, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_TITLE_TAP_TO_READ, R.string.title_tap_to_read, R.string.title_tap_to_read_summary, crumbs, AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_CHECK_DUPLICATES, R.string.duplicates_check, R.string.duplicates_check_summary, crumbs, AppearanceSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.appearance_topic_details) { crumbs ->
                addItem("appearance_details_styles", R.string.manga_details_styles, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_COLLAPSE_DESCRIPTION, R.string.collapse_long_description, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_PAGES_TAB, R.string.show_pages_thumbs, R.string.show_pages_thumbs_summary, crumbs, AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_DETAILS_TAB, R.string.default_tab, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.details_tabs))
                addItem("details_appearance_nav", R.string.details_appearance, R.string.details_appearance_summary, crumbs, AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_APP_FONT_PACK_ID, R.string.font_title, R.string.font_settings_summary, sectionCrumbs + ctx.getString(R.string.appearance_topic_packs), FontSettingsFragment::class.java)
                addItem(AppSettings.KEY_APP_ICON_PACK_ID, R.string.icon_title, R.string.icon_settings_summary, sectionCrumbs + ctx.getString(R.string.appearance_topic_packs), IconSettingsFragment::class.java)
                val previewCrumbs = crumbs + ctx.getString(R.string.details_appearance)
                addItem(AppSettings.KEY_DETAILS_UI, R.string.details_ui, breadcrumbs = previewCrumbs, fragmentClass = PreviewSettingsFragment::class.java, keywordRes = intArrayOf(R.string.details_ui_compact, R.string.details_ui_expressive))
                addItem(AppSettings.KEY_DETAILS_BACKDROP, R.string.details_backdrop, R.string.details_backdrop_summary, previewCrumbs, PreviewSettingsFragment::class.java)
                addItem(AppSettings.KEY_DETAILS_BACKDROP_BLUR_AMOUNT, R.string.details_backdrop_blur, breadcrumbs = previewCrumbs, fragmentClass = PreviewSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.appearance_topic_home) { crumbs ->
                addItem(AppSettings.KEY_SEARCH_SUGGESTION_TYPES, R.string.search_suggestions, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_NAV_MAIN, R.string.main_screen_sections, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem("navigation_transition", R.string.navigation_transition_title, R.string.navigation_transition_summary, crumbs, AppearanceSettingsFragment::class.java)
                val motionCrumbs = crumbs + ctx.getString(R.string.navigation_transition_title)
                addItem(NavigationTransitionPreferences.KEY_MOTION, R.string.navigation_motion_title, breadcrumbs = motionCrumbs, fragmentClass = NavigationTransitionSettingsFragment::class.java, keywordRes = intArrayOf(R.string.navigation_motion_classic, R.string.navigation_motion_elastic, R.string.navigation_motion_fluid))
                addItem(NavigationTransitionPreferences.KEY_TRANSITION, R.string.navigation_screen_transition_title, breadcrumbs = motionCrumbs, fragmentClass = NavigationTransitionSettingsFragment::class.java, keywordRes = intArrayOf(R.string.navigation_transition_directional))
                addItem(AppSettings.KEY_MAIN_FAB, R.string.main_screen_fab, R.string.main_screen_fab_summary, crumbs, AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_NAV_CONTINUE_POSITION, R.string.main_continue_button_position, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_NAV_LABELS, R.string.show_labels_in_navbar, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem("appearance_feed", R.string.settings_feed, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem("appearance_advanced", R.string.settings_advanced, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_NAV_SOLID_BACKGROUND, R.string.navigation_bar_background, breadcrumbs = crumbs, fragmentClass = AppearanceSettingsFragment::class.java, keywordRes = intArrayOf(R.string.navigation_bar_background_transparent, R.string.navigation_bar_background_solid))
                val feedCrumbs = crumbs + ctx.getString(R.string.settings_feed)
                addItem(AppSettings.KEY_FEED_SWIPE_GESTURES, R.string.feed_swipe_gestures, R.string.feed_swipe_gestures_summary, feedCrumbs, FeedAppearanceSettingsFragment::class.java)
                addItem(AppSettings.KEY_FEED_COUNTER_DOT, R.string.feed_counter_dot, R.string.feed_counter_dot_summary, feedCrumbs, FeedAppearanceSettingsFragment::class.java)
                val advancedCrumbs = crumbs + ctx.getString(R.string.settings_advanced)
                addItem(AppSettings.KEY_HIDE_STATUS_BAR, R.string.hide_status_bar, R.string.hide_status_bar_summary, advancedCrumbs, AppearanceAdvancedSettingsFragment::class.java)
                if (normalModern) {
                    addItem(AppSettings.KEY_NORMAL_NAV_LAYOUT, R.string.nav_layout_title, breadcrumbs = advancedCrumbs,
                        fragmentClass = AppearanceAdvancedSettingsFragment::class.java, keywordRes = intArrayOf(
                            R.string.use_legacy_navigation_bar, R.string.nav_layout_legacy, R.string.nav_layout_side, R.string.nav_layout_below,
                        ))
                } else {
                    addItem(AppSettings.KEY_NAV_LEGACY, R.string.use_legacy_navigation_bar, R.string.use_legacy_navigation_bar_summary, advancedCrumbs, AppearanceAdvancedSettingsFragment::class.java)
                }
                addItem(AppSettings.KEY_NAV_PINNED, R.string.pin_navigation_ui, R.string.pin_navigation_ui_summary, advancedCrumbs, AppearanceAdvancedSettingsFragment::class.java)
                addItem(AppSettings.KEY_EXIT_CONFIRM, R.string.exit_confirmation, R.string.exit_confirmation_summary, advancedCrumbs, AppearanceAdvancedSettingsFragment::class.java)
                addItem(AppSettings.KEY_SHORTCUTS, R.string.history_shortcuts, R.string.history_shortcuts_summary, advancedCrumbs, AppearanceAdvancedSettingsFragment::class.java)
            }
            addItem("miyorare_reset_appearance", R.string.miyorare_reset_appearance, R.string.miyorare_reset_appearance_summary, sectionCrumbs + ctx.getString(R.string.appearance_topic_theme), AppearanceSettingsFragment::class.java)
        }

        section(R.string.reader_settings, R.drawable.ic_book_page, "reader") { sectionCrumbs ->
            group(sectionCrumbs, R.string.settings_group_reader_mode) { crumbs ->
                addItem(AppSettings.KEY_READER_MODE, R.string.default_mode, breadcrumbs = crumbs, fragmentClass = ReaderSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.reader_modes))
                addItem(AppSettings.KEY_READER_MODE_DETECT, R.string.detect_reader_mode, R.string.detect_reader_mode_summary, crumbs, ReaderSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.settings_group_reader_zoom) { crumbs ->
                addItem(AppSettings.KEY_ZOOM_MODE, R.string.scale_mode, breadcrumbs = crumbs, fragmentClass = ReaderSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.zoom_modes))
                addItem(AppSettings.KEY_READER_ZOOM_BUTTONS, R.string.reader_zoom_buttons, R.string.reader_zoom_buttons_summary, crumbs, ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_WEBTOON_ZOOM, R.string.webtoon_zoom, R.string.webtoon_zoom_summary, crumbs, ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_WEBTOON_ZOOM_OUT, R.string.default_webtoon_zoom_out, breadcrumbs = crumbs, fragmentClass = ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_WEBTOON_GAPS, R.string.webtoon_gaps, R.string.webtoon_gaps_summary, crumbs, ReaderSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.settings_group_reader_controls) { crumbs ->
                addItem(AppSettings.KEY_READER_CONTROLS, R.string.reader_controls_in_bottom_bar, R.string.reader_controls_in_bottom_bar_summary, crumbs, ReaderSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.reader_controls))
                addItem("reader_tap_actions", R.string.reader_actions, R.string.reader_actions_summary, crumbs, ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_READER_ANIMATION, R.string.pages_animation, breadcrumbs = crumbs, fragmentClass = ReaderSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.reader_animation))
                addItem(AppSettings.KEY_WEBTOON_PULL_GESTURE, R.string.enable_pull_gesture_title, R.string.enable_pull_gesture_summary, crumbs, ReaderSettingsFragment::class.java)
                val advancedCrumbs = crumbs + ctx.getString(R.string.settings_advanced)
                addItem(AppSettings.KEY_READER_VOLUME_BUTTONS, R.string.switch_pages_volume_buttons, R.string.switch_pages_volume_buttons_summary, advancedCrumbs, ReaderAdvancedSettingsFragment::class.java)
                addItem(AppSettings.KEY_READER_CONTROL_LTR, R.string.reader_control_ltr, R.string.reader_control_ltr_summary, advancedCrumbs, ReaderAdvancedSettingsFragment::class.java)
                addItem(AppSettings.KEY_READER_NAVIGATION_INVERTED, R.string.reader_navigation_inverted, R.string.reader_navigation_inverted_summary, advancedCrumbs, ReaderAdvancedSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.settings_group_reader_image) { crumbs ->
                addItem(AppSettings.KEY_32BIT_COLOR, R.string.enhanced_colors, R.string.enhanced_colors_summary, crumbs, ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_READER_OPTIMIZE, R.string.reader_optimize, R.string.reader_optimize_summary, crumbs, ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_READER_UPSCALE, R.string.reader_upscale, R.string.reader_upscale_summary, crumbs, ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_READER_CROP, R.string.crop_pages, breadcrumbs = crumbs, fragmentClass = ReaderSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.reader_crop))
            }
            group(sectionCrumbs, R.string.settings_group_reader_display) { crumbs ->
                addItem(AppSettings.KEY_READER_FULLSCREEN, R.string.fullscreen_mode, R.string.reader_fullscreen_summary, crumbs, ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_READER_ORIENTATION, R.string.screen_orientation, breadcrumbs = crumbs, fragmentClass = ReaderSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.screen_orientations))
                addItem(AppSettings.KEY_READER_SCREEN_ON, R.string.keep_screen_on, R.string.keep_screen_on_summary, crumbs, ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_READER_MULTITASK, R.string.reader_multitask, R.string.reader_multitask_summary, crumbs, ReaderSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.settings_group_reader_info) { crumbs ->
                addItem(AppSettings.KEY_READER_BAR, R.string.reader_info_bar, R.string.reader_info_bar_summary, crumbs, ReaderSettingsFragment::class.java)
                addItem(AppSettings.KEY_CHAPTER_JUMP_DIALOG, R.string.chapter_jump_setting_title, R.string.chapter_jump_setting_summary, crumbs, ReaderSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.settings_group_reader_background) { crumbs ->
                addItem(AppSettings.KEY_READER_BACKGROUND, R.string.background, breadcrumbs = crumbs, fragmentClass = ReaderSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.reader_backgrounds))
                addItem(AppSettings.KEY_PAGES_NUMBERS, R.string.show_pages_numbers, R.string.show_pages_numbers_summary, crumbs, ReaderSettingsFragment::class.java)
            }
        }

        section(R.string.settings_sources_extensions, R.drawable.ic_manga_source, "extensions") { sectionCrumbs ->
            group(sectionCrumbs, R.string.sources_section_library) { crumbs ->
                addItem("miyorare_source_packs", R.string.miyorare_source_packs_manage, R.string.miyorare_source_packs_manage_summary, crumbs, ExtensionsSettingsFragment::class.java)
                addItem("sources_catalog", R.string.manage_extensions, R.string.manage_extensions_summary, crumbs, ExtensionsSettingsFragment::class.java)
                addItem("extension_stores", R.string.manage_stores, R.string.manage_stores_summary, crumbs, ExtensionsSettingsFragment::class.java)
                addItem("kotatsu_parsers", R.string.kotatsu_parsers, R.string.kotatsu_parsers_summary, crumbs, KotatsuParsersSettingsFragment::class.java)
                addItem("tsuki_plugins", R.string.tsuki_plugins_manage, R.string.tsuki_plugins_manage_summary, crumbs, ExtensionsSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.sources_section_maintenance) { crumbs ->
                addItem("extension_installer_method", R.string.extension_installer_method, breadcrumbs = crumbs, fragmentClass = ExtensionsSettingsFragment::class.java)
                addItem("migrate_broken_sources", R.string.migrate_broken_sources, R.string.migrate_broken_sources_summary, crumbs, ExtensionsSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.sources_section_display) { crumbs ->
                addItem(AppSettings.KEY_SOURCES_ORDER, R.string.sort_order, breadcrumbs = crumbs, fragmentClass = ExtensionsSettingsFragment::class.java)
                addItem(AppSettings.KEY_EXPLORE_SOURCE_MODE, R.string.miyorare_display_mode, breadcrumbs = crumbs, fragmentClass = ExtensionsSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.sources_section_privacy) { crumbs ->
                addItem(AppSettings.KEY_DISABLE_NSFW, R.string.disable_nsfw, R.string.disable_nsfw_summary, crumbs, ExtensionsSettingsFragment::class.java)
                addItem(AppSettings.KEY_INCOGNITO_NSFW, R.string.incognito_for_nsfw, breadcrumbs = crumbs, fragmentClass = ExtensionsSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.incognito_nsfw_options))
            }
            group(sectionCrumbs, R.string.sources_section_updates) { crumbs ->
                addItem(AppSettings.KEY_AUTO_UPDATE_EXTENSIONS, R.string.ext_auto_update_title, R.string.ext_auto_update_summary, crumbs, ExtensionsSettingsFragment::class.java)
                addItem(AppSettings.KEY_EXTENSION_UPDATE_NOTIFICATIONS, R.string.ext_update_notifications_title, R.string.ext_update_notifications_summary, crumbs, ExtensionsSettingsFragment::class.java)
            }
            val parserCrumbs = sectionCrumbs + ctx.getString(R.string.kotatsu_parsers)
            addItem("kotatsu_parsers_auto_update", R.string.kotatsu_parsers_auto_update, R.string.kotatsu_parsers_auto_update_summary, parserCrumbs, KotatsuParsersSettingsFragment::class.java)
            addItem("kotatsu_parsers_check_updates", R.string.kotatsu_parsers_check_updates, breadcrumbs = parserCrumbs, fragmentClass = KotatsuParsersSettingsFragment::class.java)
            addItem("kotatsu_parsers_manage_sources", R.string.kotatsu_parsers_manage_sources, R.string.kotatsu_parsers_manage_sources_summary, parserCrumbs, KotatsuParsersSettingsFragment::class.java)
        }

        section(R.string.settings_chapter_updates, R.drawable.ic_feed, "tracker") { sectionCrumbs ->
            addItem(AppSettings.KEY_TRACKER_ENABLED, R.string.check_new_chapters_title, breadcrumbs = sectionCrumbs, fragmentClass = TrackerSettingsFragment::class.java)
            addItem(AppSettings.KEY_TRACKER_WIFI_ONLY, R.string.only_using_wifi, R.string.tracker_wifi_only_summary, sectionCrumbs, TrackerSettingsFragment::class.java)
            addItem(AppSettings.KEY_TRACKER_FREQUENCY, R.string.frequency_of_check, breadcrumbs = sectionCrumbs, fragmentClass = TrackerSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.tracker_frequency))
            addItem(AppSettings.KEY_TRACK_SOURCES, R.string.track_sources, breadcrumbs = sectionCrumbs, fragmentClass = TrackerSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.track_sources))
            addItem("track_categories", R.string.favourites_categories, breadcrumbs = sectionCrumbs, fragmentClass = TrackerSettingsFragment::class.java)
            addItem("notifications_settings", R.string.notifications_settings, breadcrumbs = sectionCrumbs, fragmentClass = TrackerSettingsFragment::class.java)
            addItem(AppSettings.KEY_TRACKER_NO_NSFW, R.string.disable_nsfw_notifications, R.string.disable_nsfw_notifications_summary, sectionCrumbs, TrackerSettingsFragment::class.java)
            addItem(AppSettings.KEY_TRACKER_DOWNLOAD, R.string.download_new_chapters, breadcrumbs = sectionCrumbs, fragmentClass = TrackerSettingsFragment::class.java)
            addItem(AppSettings.KEY_TRACKER_SMART_UPDATE, R.string.smart_update, R.string.smart_update_summary, sectionCrumbs, TrackerSettingsFragment::class.java)
            group(sectionCrumbs, R.string.settings_diagnostics) { crumbs ->
                addItem("tracker_debug", R.string.tracker_debug_info, R.string.tracker_debug_info_summary, crumbs, TrackerDiagnosticsSettingsFragment::class.java)
                addItem("ignore_dose_tracker", R.string.disable_battery_optimization, R.string.disable_battery_optimization_summary, crumbs, TrackerDiagnosticsSettingsFragment::class.java)
                addItem("track_warning", R.string.tracker_warning, breadcrumbs = crumbs, fragmentClass = TrackerDiagnosticsSettingsFragment::class.java)
            }
        }

        section(R.string.settings_downloads_local_files, R.drawable.ic_download, "downloads") { sectionCrumbs ->
            group(sectionCrumbs, R.string.settings_group_downloads) { crumbs ->
                addItem(AppSettings.KEY_LOCAL_STORAGE, R.string.manga_save_location, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java)
                addItem(AppSettings.KEY_SHOW_FLOATING_DOWNLOAD, R.string.floating_download_setting, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java)
                addItem(AppSettings.KEY_DOWNLOADS_FORMAT, R.string.preferred_download_format, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.download_formats))
                addItem(AppSettings.KEY_DOWNLOADS_METERED_NETWORK, R.string.download_over_cellular, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.metered_network_options))
            }
            group(sectionCrumbs, R.string.settings_group_on_device_files) { crumbs ->
                addItem(AppSettings.KEY_LOCAL_MANGA_DIRS, R.string.local_manga_directories, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.notifications) { crumbs ->
                addItem(AppSettings.KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS, R.string.private_download_notification_details, R.string.private_download_notification_details_summary, crumbs, DownloadsSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.download_performance) { crumbs ->
                addItem("downloads_performance_mode", R.string.download_performance_mode, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java)
                addItem(DownloadPerformanceSettings.KEY_PARALLEL_SOURCES, R.string.parallel_downloads, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java)
                addItem(DownloadPerformanceSettings.KEY_PARALLEL_PAGES, R.string.parallel_pages_per_download, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.pages_saving) { crumbs ->
                addItem(AppSettings.KEY_PAGES_SAVE_DIR, R.string.default_page_save_dir, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java)
                addItem(AppSettings.KEY_PAGES_SAVE_ASK, R.string.ask_for_dest_dir_every_time, breadcrumbs = crumbs, fragmentClass = DownloadsSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.settings_download_maintenance) { crumbs ->
                addItem("download_maintenance", R.string.download_maintenance_title, R.string.download_maintenance_description, crumbs, DownloadsSettingsFragment::class.java)
                addItem("ignore_dose", R.string.disable_battery_optimization, R.string.disable_battery_optimization_summary_downloads, crumbs, DownloadsSettingsFragment::class.java)
            }
        }

        section(R.string.google_drive_sync, R.drawable.ic_cloud_sync, "sync") { sectionCrumbs ->
            addItem("google_drive_sync_sign_in", R.string.sync_sign_in, R.string.sync_sign_in_summary, sectionCrumbs, SyncSettingsFragment::class.java)
            addItem("google_drive_sync_now", R.string.sync_now, breadcrumbs = sectionCrumbs, fragmentClass = SyncSettingsFragment::class.java)
            group(sectionCrumbs, R.string.options) { crumbs ->
                addItem("google_drive_sync_frequency", R.string.sync_frequency, breadcrumbs = crumbs, fragmentClass = SyncSettingsFragment::class.java)
                addItem("google_drive_sync_wifi_only", R.string.sync_wifi_only, breadcrumbs = crumbs, fragmentClass = SyncSettingsFragment::class.java)
                addItem("google_drive_sync_on_start", R.string.sync_on_start, R.string.sync_on_start_summary, crumbs, SyncSettingsFragment::class.java)
                addItem("google_drive_sync_disable_deletion", R.string.sync_disable_deletion, R.string.sync_disable_deletion_summary, crumbs, SyncSettingsFragment::class.java)
                addItem("google_drive_sync_what", R.string.sync_what, breadcrumbs = crumbs, fragmentClass = SyncSettingsFragment::class.java)
            }
            addItem("google_drive_sync_delete_data", R.string.sync_delete_data, R.string.sync_delete_data_summary, sectionCrumbs, SyncSettingsFragment::class.java)
        }

        section(R.string.settings_storage_data, R.drawable.ic_usage, "storage") { sectionCrumbs ->
            group(sectionCrumbs, R.string.storage_usage) { crumbs ->
                addItem("data_removal", R.string.data_removal, breadcrumbs = crumbs, fragmentClass = DataCleanupSettingsFragment::class.java)
                val cleanupCrumbs = crumbs + ctx.getString(R.string.data_removal)
                addItem(AppSettings.KEY_SEARCH_HISTORY_CLEAR, R.string.clear_search_history, breadcrumbs = cleanupCrumbs, fragmentClass = DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_UPDATES_FEED_CLEAR, R.string.clear_updates_feed, breadcrumbs = cleanupCrumbs, fragmentClass = DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_THUMBS_CACHE_CLEAR, R.string.clear_thumbs_cache, breadcrumbs = cleanupCrumbs, fragmentClass = DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_PAGES_CACHE_CLEAR, R.string.clear_pages_cache, breadcrumbs = cleanupCrumbs, fragmentClass = DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_HTTP_CACHE_CLEAR, R.string.clear_network_cache, breadcrumbs = cleanupCrumbs, fragmentClass = DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_CLEAR_MANGA_DATA, R.string.clear_database, R.string.clear_database_summary, cleanupCrumbs, DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_COOKIES_CLEAR, R.string.clear_cookies, R.string.clear_cookies_summary, cleanupCrumbs, DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_WEBVIEW_CLEAR, R.string.clear_browser_data, R.string.clear_browser_data_summary, cleanupCrumbs, DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_CHAPTERS_CLEAR, R.string.delete_read_chapters, R.string.delete_read_chapters_summary, cleanupCrumbs, DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_CHAPTERS_CLEAR_AUTO, R.string.delete_read_chapters_auto, R.string.runs_on_app_start, cleanupCrumbs, DataCleanupSettingsFragment::class.java)
                addItem(AppSettings.KEY_CHAPTERS_CLEAR_KEEP, R.string.delete_read_chapters_keep, R.string.delete_read_chapters_keep_immediate, cleanupCrumbs, DataCleanupSettingsFragment::class.java)
            }
        }

        section(R.string.settings_network, R.drawable.ic_web, "storage") { sectionCrumbs ->
            group(sectionCrumbs, R.string.settings_group_network) { crumbs ->
                addItem(AppSettings.KEY_PREFETCH_CONTENT, R.string.prefetch_content, breadcrumbs = crumbs, fragmentClass = NetworkSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.network_policy))
                addItem("miyorare_vpn", R.string.miyorare_vpn_name, breadcrumbs = crumbs, fragmentClass = org.koitharu.kotatsu.settings.VpnSettingsFragment::class.java)
                addItem("proxy", R.string.proxy, breadcrumbs = crumbs, fragmentClass = ProxySettingsFragment::class.java)
                val proxyCrumbs = crumbs + ctx.getString(R.string.proxy)
                addItem(AppSettings.KEY_PROXY_TYPE, R.string.type, breadcrumbs = proxyCrumbs, fragmentClass = ProxySettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.proxy_types))
                addItem(AppSettings.KEY_PROXY_ADDRESS, R.string.address, breadcrumbs = proxyCrumbs, fragmentClass = ProxySettingsFragment::class.java)
                addItem(AppSettings.KEY_PROXY_PORT, R.string.port, breadcrumbs = proxyCrumbs, fragmentClass = ProxySettingsFragment::class.java)
                addItem(AppSettings.KEY_PROXY_LOGIN, R.string.username, breadcrumbs = proxyCrumbs, fragmentClass = ProxySettingsFragment::class.java)
                addItem(AppSettings.KEY_PROXY_PASSWORD, R.string.password, breadcrumbs = proxyCrumbs, fragmentClass = ProxySettingsFragment::class.java)
                addItem("proxy_test_connection", R.string.test_connection, breadcrumbs = proxyCrumbs, fragmentClass = ProxySettingsFragment::class.java)
                addItem(AppSettings.KEY_DOH, R.string.dns_over_https, breadcrumbs = crumbs, fragmentClass = NetworkSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.doh_providers))
                addItem(DoHManager.KEY_CUSTOM_URL, R.string.settings_custom_dns_address, breadcrumbs = crumbs, fragmentClass = NetworkSettingsFragment::class.java)
                addItem(AppSettings.KEY_ADBLOCK, R.string.adblock, R.string.adblock_summary, crumbs, NetworkSettingsFragment::class.java)
                val advancedCrumbs = crumbs + ctx.getString(R.string.settings_advanced_network)
                addItem(AppSettings.KEY_MIHON_USER_AGENT, R.string.user_agent, breadcrumbs = advancedCrumbs, fragmentClass = AdvancedNetworkSettingsFragment::class.java, keywordText = listOf("webview", "browser", "mihon"))
                addItem(AppSettings.KEY_IMAGES_PROXY, R.string.images_proxy_title, breadcrumbs = advancedCrumbs, fragmentClass = AdvancedNetworkSettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.image_proxies))
                addItem(AppSettings.KEY_SSL_BYPASS, R.string.ignore_ssl_errors, R.string.ignore_ssl_errors_summary, advancedCrumbs, AdvancedNetworkSettingsFragment::class.java)
                addItem(AppSettings.KEY_OFFLINE_DISABLED, R.string.disable_connectivity_check, R.string.disable_connectivity_check_summary, advancedCrumbs, AdvancedNetworkSettingsFragment::class.java)
            }
        }

        section(R.string.backup_restore, R.drawable.ic_backup_restore, "backup") { sectionCrumbs ->
            group(sectionCrumbs, R.string.backup_restore) { crumbs ->
                addItem("create_backup", R.string.create_backup, R.string.create_backup_summary, crumbs, BackupSettingsFragment::class.java)
                addItem("restore_local_backup", R.string.restore_backup, R.string.restore_summary, crumbs, BackupSettingsFragment::class.java)
                addItem("backup_periodic_screen", R.string.periodic_backups, R.string.periodic_backups_summary, crumbs, BackupSettingsFragment::class.java)
                val periodicCrumbs = crumbs + ctx.getString(R.string.periodic_backups)
                addItem(AppSettings.KEY_BACKUP_PERIODICAL_ENABLED, R.string.periodic_backups_enable, breadcrumbs = periodicCrumbs, fragmentClass = PeriodicalBackupSettingsFragment::class.java)
                addItem(AppSettings.KEY_BACKUP_PERIODICAL_OUTPUT, R.string.backups_output_directory, breadcrumbs = periodicCrumbs, fragmentClass = PeriodicalBackupSettingsFragment::class.java)
                addItem(AppSettings.KEY_BACKUP_PERIODICAL_FREQ, R.string.backup_frequency, breadcrumbs = periodicCrumbs, fragmentClass = PeriodicalBackupSettingsFragment::class.java)
                addItem(AppSettings.KEY_BACKUP_PERIODICAL_TRIM, R.string.delete_old_backups, R.string.delete_old_backups_summary, periodicCrumbs, PeriodicalBackupSettingsFragment::class.java)
                addItem(AppSettings.KEY_BACKUP_PERIODICAL_COUNT, R.string.max_backups_count, breadcrumbs = periodicCrumbs, fragmentClass = PeriodicalBackupSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.other_apps) { crumbs ->
                addItem("restore_backup", R.string.restore_from_tachiyomi, R.string.restore_tachiyomi_summary, crumbs, BackupSettingsFragment::class.java)
                addItem("migrate_from_kotatsu", R.string.migrate_from_kotatsu, breadcrumbs = crumbs, fragmentClass = BackupSettingsFragment::class.java, keywordText = listOf("kotatsu"))
                addItem("export_to_mihon", R.string.export_to_mihon, R.string.export_to_mihon_summary, crumbs, BackupSettingsFragment::class.java, keywordText = listOf("mihon", "tachiyomi", "tachibk", "export"))
            }
        }

        section(R.string.settings_privacy_security, R.drawable.ic_lock, "private") { sectionCrumbs ->
            group(sectionCrumbs, R.string.settings_app_security) { crumbs ->
                addItem(AppSettings.KEY_PROTECT_APP, R.string.require_unlock, R.string.require_unlock_summary, crumbs, PrivacySecuritySettingsFragment::class.java)
                addItem(AppSettings.KEY_PROTECT_APP_TIMEOUT, R.string.require_unlock_after, breadcrumbs = crumbs, fragmentClass = PrivacySecuritySettingsFragment::class.java)
                addItem(AppSettings.KEY_SCREENSHOTS_POLICY, R.string.screenshots_policy, breadcrumbs = crumbs, fragmentClass = PrivacySecuritySettingsFragment::class.java, keywordArrayRes = intArrayOf(R.array.screenshots_policy))
            }
            group(sectionCrumbs, R.string.settings_private_collection) { crumbs ->
                addItem("private_favourites", R.string.private_favourites, R.string.settings_private_favourites_entry_summary, crumbs, PrivateFavouritesSettingsFragment::class.java)
            }
        }

        section(R.string.settings_insights_recommendations, R.drawable.ic_suggestion, "services") { sectionCrumbs ->
            addItem("suggestions_screen", R.string.suggestions, breadcrumbs = sectionCrumbs, fragmentClass = SuggestionsSettingsFragment::class.java)
            val suggestionCrumbs = sectionCrumbs + ctx.getString(R.string.suggestions)
            addItem(AppSettings.KEY_SUGGESTIONS, R.string.suggestions_enable, breadcrumbs = suggestionCrumbs, fragmentClass = SuggestionsSettingsFragment::class.java)
            addItem(AppSettings.KEY_EXPLORE_CONTINUE, R.string.explore_continue_setting, breadcrumbs = suggestionCrumbs, fragmentClass = SuggestionsSettingsFragment::class.java)
            addItem(AppSettings.KEY_SUGGESTIONS_WIFI_ONLY, R.string.only_using_wifi, R.string.suggestions_wifi_only_summary, suggestionCrumbs, SuggestionsSettingsFragment::class.java)
            addItem(AppSettings.KEY_SUGGESTIONS_NOTIFICATIONS, R.string.notifications_enable, R.string.suggestions_notifications_summary, suggestionCrumbs, SuggestionsSettingsFragment::class.java)
            addItem(AppSettings.KEY_SUGGESTIONS_EXCLUDE_TAGS, R.string.suggestions_excluded_genres, R.string.suggestions_excluded_genres_summary, suggestionCrumbs, SuggestionsSettingsFragment::class.java)
            addItem(AppSettings.KEY_SUGGESTIONS_EXCLUDE_NSFW, R.string.exclude_nsfw_from_suggestions, R.string.exclude_nsfw_from_suggestions_summary, suggestionCrumbs, SuggestionsSettingsFragment::class.java)
            addItem(AppSettings.KEY_SUGGESTIONS_EXCLUDE_NOVELS, R.string.exclude_novels_from_suggestions, R.string.exclude_novels_from_suggestions_summary, suggestionCrumbs, SuggestionsSettingsFragment::class.java)
            addItem(AppSettings.KEY_RELATED_MANGA, R.string.related_manga, R.string.related_manga_summary, sectionCrumbs, InsightsSettingsFragment::class.java)
            addItem(AppSettings.KEY_STATS_ENABLED, R.string.reading_stats, breadcrumbs = sectionCrumbs, fragmentClass = InsightsSettingsFragment::class.java)
            addItem(AppSettings.KEY_READER_JOURNEY_ENABLED, R.string.reader_journey_enabled, R.string.reader_journey_enabled_summary, sectionCrumbs, InsightsSettingsFragment::class.java)
            addItem(AppSettings.KEY_READER_JOURNEY_CELEBRATION, R.string.reader_journey_celebration, breadcrumbs = sectionCrumbs, fragmentClass = InsightsSettingsFragment::class.java)
            addItem(AppSettings.KEY_STATS_MATURE_MODE, R.string.stats_mature_content, R.string.stats_privacy_summary_private, sectionCrumbs, InsightsSettingsFragment::class.java)
            addItem(AppSettings.KEY_READING_TIME, R.string.reading_time_estimation, R.string.reading_time_estimation_summary, sectionCrumbs, InsightsSettingsFragment::class.java)
        }

        section(R.string.settings_connected_services, R.drawable.ic_services, "services") { sectionCrumbs ->
            group(sectionCrumbs, R.string.settings_group_tracking_accounts) { crumbs ->
                addItem(AppSettings.KEY_SCROBBLING_PROGRESS_SYNC, R.string.sync_progress_from_tracking, R.string.sync_progress_from_tracking_summary, crumbs, ConnectedServicesSettingsFragment::class.java)
                addItem("anilist", ScrobblerService.ANILIST.titleResId, breadcrumbs = crumbs, fragmentClass = ConnectedServicesSettingsFragment::class.java)
                addItem("kitsu", ScrobblerService.KITSU.titleResId, breadcrumbs = crumbs, fragmentClass = ConnectedServicesSettingsFragment::class.java)
                addItem("mal", ScrobblerService.MAL.titleResId, breadcrumbs = crumbs, fragmentClass = ConnectedServicesSettingsFragment::class.java)
                addItem("mangabaka", ScrobblerService.MANGABAKA.titleResId, breadcrumbs = crumbs, fragmentClass = ConnectedServicesSettingsFragment::class.java)
                addItem("mangaupdates", ScrobblerService.MANGAUPDATES.titleResId, breadcrumbs = crumbs, fragmentClass = ConnectedServicesSettingsFragment::class.java)
                addItem("shikimori", ScrobblerService.SHIKIMORI.titleResId, breadcrumbs = crumbs, fragmentClass = ConnectedServicesSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.settings_group_external) { crumbs ->
                addItem("discord_rpc", R.string.discord_rpc, R.string.discord_rpc_summary, crumbs, DiscordSettingsFragment::class.java)
                val discordCrumbs = crumbs + ctx.getString(R.string.discord)
                addItem(AppSettings.KEY_DISCORD_PROFILE, R.string.discord_profile, breadcrumbs = discordCrumbs, fragmentClass = DiscordSettingsFragment::class.java, keywordText = listOf("presence", "status", "detail"))
                addItem(AppSettings.KEY_DISCORD_PAUSED_UNTIL, R.string.discord_quick_pause, breadcrumbs = discordCrumbs, fragmentClass = DiscordSettingsFragment::class.java, keywordText = listOf("pause", "jeda", "hide"))
                addItem(AppSettings.KEY_DISCORD_SCHEDULE_ENABLED, R.string.discord_schedule, breadcrumbs = discordCrumbs, fragmentClass = DiscordSettingsFragment::class.java, keywordText = listOf("schedule", "hours", "jam aktif"))
                addItem("discord_skip_nsfw", R.string.disable_nsfw, R.string.rpc_skip_nsfw_summary, discordCrumbs, DiscordSettingsFragment::class.java)
            }
        }

        section(R.string.about, R.drawable.ic_info_outline, "about") { sectionCrumbs ->
            group(sectionCrumbs, R.string.about_updates_section) { crumbs ->
                addItem("app_version", R.string.check_for_updates, breadcrumbs = crumbs, fragmentClass = AboutSettingsFragment::class.java)
                addItem("whats_new", R.string.whats_new_title, breadcrumbs = crumbs, fragmentClass = AboutSettingsFragment::class.java)
                addItem("changelog", R.string.changelog, R.string.changelog_summary, crumbs, AboutSettingsFragment::class.java)
            }
            group(sectionCrumbs, R.string.about_project_community_section) { crumbs ->
                addItem("about_license", R.string.about_license_title, R.string.about_license_summary, crumbs, AboutSettingsFragment::class.java)
                addItem("about_miyorare", R.string.about_brand_name, R.string.about_miyorare_project_summary, crumbs, AboutSettingsFragment::class.java, keywordText = listOf(ctx.getString(R.string.source_code), "GitHub", "Discord"))
                addItem("about_project_credits", R.string.about_project_credits_title, breadcrumbs = crumbs, fragmentClass = AboutSettingsFragment::class.java, keywordText = listOf(ctx.getString(R.string.about_credits_title)))
                val creditCrumbs = crumbs + ctx.getString(R.string.about_project_credits_title)
                addItem("about_dropsauce", R.string.about_dropsauce_name, R.string.about_dropsauce_summary, creditCrumbs, ProjectCreditsFragment::class.java)
                addItem("about_kotatsu", R.string.about_kotatsu_name, R.string.about_kotatsu_project_summary, creditCrumbs, ProjectCreditsFragment::class.java)
                addItem("about_mihon", R.string.about_mihon_name, R.string.about_mihon_project_summary, creditCrumbs, ProjectCreditsFragment::class.java)
                addItem("about_lnreader", R.string.about_lnreader_name, R.string.about_lnreader_project_summary, creditCrumbs, ProjectCreditsFragment::class.java)
                addItem("about_tachiyomi", R.string.about_tachiyomi_name, R.string.about_tachiyomi_project_summary, creditCrumbs, ProjectCreditsFragment::class.java)
                addItem("about_tsuki_uma_gekkoushi", R.string.about_tsuki_uma_gekkoushi_name, R.string.about_tsuki_uma_gekkoushi_summary, creditCrumbs, ProjectCreditsFragment::class.java)
            }
            addItem("diagnostics", R.string.diagnostics_title, R.string.diagnostics_summary, sectionCrumbs, DiagnosticsFragment::class.java)
            group(sectionCrumbs, R.string.diagnostics_title) { crumbs ->
                addItem(AppSettings.KEY_VERBOSE_LOGGING, R.string.about_verbose_logging_title, breadcrumbs = crumbs, fragmentClass = DiagnosticsFragment::class.java, keywordText = listOf("verbose"))
                addItem("diagnostic_save", R.string.about_verbose_logging_save, breadcrumbs = crumbs, fragmentClass = DiagnosticsFragment::class.java)
                addItem("diagnostic_share", R.string.diagnostics_share, breadcrumbs = crumbs, fragmentClass = DiagnosticsFragment::class.java)
                addItem("diagnostic_delete", R.string.about_verbose_logging_delete, breadcrumbs = crumbs, fragmentClass = DiagnosticsFragment::class.java)
                addItem("developer_testing_tools", R.string.developer_testing_tools, breadcrumbs = crumbs, fragmentClass = DiagnosticsFragment::class.java)
            }
        }

        return result
    }

    private fun buildSearchText(
        title: CharSequence,
        key: String,
        summary: String,
        breadcrumbs: List<String>,
        keywords: List<String>,
    ): String = buildString {
        append(title)
        append(' ')
        append(key)
        if (summary.isNotBlank()) {
            append(' ')
            append(summary)
        }
        if (breadcrumbs.isNotEmpty()) {
            append(' ')
            append(breadcrumbs.joinToString(" "))
        }
        if (keywords.isNotEmpty()) {
            append(' ')
            append(keywords.joinToString(" "))
        }
    }
}
