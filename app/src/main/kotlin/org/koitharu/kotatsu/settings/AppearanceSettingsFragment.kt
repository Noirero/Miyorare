package org.koitharu.kotatsu.settings

import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.fonts.FontPackRepository
import org.koitharu.kotatsu.core.icons.IconPackRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ColorScheme
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareCustomBackgroundIntensity
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.BottomNavLayout
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareSettingsIconStyle
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.core.prefs.SearchSuggestionType
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.core.ui.MiyorareCustomBackgroundStore
import org.koitharu.kotatsu.core.ui.SplashThemeController
import org.koitharu.kotatsu.core.ui.util.ActivityRecreationHandle
import org.koitharu.kotatsu.core.ui.widgets.FloatingBottomNavigationView
import org.koitharu.kotatsu.core.util.LocaleComparator
import org.koitharu.kotatsu.core.util.ext.getLocalesConfig
import org.koitharu.kotatsu.core.util.ext.sortedWithSafe
import org.koitharu.kotatsu.core.util.ext.toList
import org.koitharu.kotatsu.core.util.ext.tryLaunch
import org.koitharu.kotatsu.favourites.domain.FavouriteHeaderScrollMode
import org.koitharu.kotatsu.favourites.domain.FavouriteListLoadingMode
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleMotion
import org.koitharu.kotatsu.parsers.util.names
import org.koitharu.kotatsu.parsers.util.toTitleCase
import org.koitharu.kotatsu.settings.appearance.AppearanceConditions
import org.koitharu.kotatsu.settings.appearance.AppearanceDirectory
import org.koitharu.kotatsu.settings.appearance.AppearanceTarget
import org.koitharu.kotatsu.settings.appearance.AppearanceTopic
import org.koitharu.kotatsu.settings.appearance.TitleOpacityPicker
import org.koitharu.kotatsu.settings.appearance.FavouritesBorderPicker
import org.koitharu.kotatsu.settings.appearance.FavouritesTitlePicker
import org.koitharu.kotatsu.settings.appearance.MangaDetailsStyleEntry
import org.koitharu.kotatsu.settings.appearance.MangaDetailsStylesFragment
import org.koitharu.kotatsu.settings.appearance.PreviewSettingsFragment
import org.koitharu.kotatsu.settings.appearance.labelRes
import org.koitharu.kotatsu.settings.compose.ActionSettingsItem
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.ColorSchemePickerRow
import org.koitharu.kotatsu.settings.compose.ConfirmDialog
import org.koitharu.kotatsu.settings.compose.ListSettingsItem
import org.koitharu.kotatsu.settings.compose.MiyorareChoiceSettingsItem
import org.koitharu.kotatsu.settings.compose.MiyorarePalettePickerRow
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import org.koitharu.kotatsu.settings.compose.MiyorareVisualThemePickerRow
import org.koitharu.kotatsu.settings.compose.MultiSelectSettingsItem
import org.koitharu.kotatsu.settings.compose.NavigationSettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.SliderSettingsItem
import org.koitharu.kotatsu.settings.compose.SwitchSettingsItem
import org.koitharu.kotatsu.settings.compose.rememberBooleanPref
import org.koitharu.kotatsu.settings.compose.explicitNavLayout
import org.koitharu.kotatsu.settings.compose.previousNavLayout
import org.koitharu.kotatsu.settings.compose.normalNavLayoutsAvailable
import org.koitharu.kotatsu.settings.compose.rememberIntPref
import org.koitharu.kotatsu.settings.compose.rememberReadingIndicatorPref
import org.koitharu.kotatsu.settings.compose.rememberStringPref
import org.koitharu.kotatsu.settings.compose.rememberStringSetPref
import org.koitharu.kotatsu.settings.fonts.FontSettingsFragment
import org.koitharu.kotatsu.settings.icons.IconSettingsFragment
import org.koitharu.kotatsu.settings.nav.NavConfigFragment
import org.koitharu.kotatsu.settings.nav.NavigationTransitionSettingsFragment
import javax.inject.Inject

@AndroidEntryPoint
class AppearanceSettingsFragment : BaseComposeSettingsFragment(R.string.settings_appearance_navigation) {

    @Inject
    lateinit var settings: AppSettings

    @Inject
    lateinit var activityRecreationHandle: ActivityRecreationHandle

    @Inject
    lateinit var fonts: FontPackRepository

    @Inject
    lateinit var icons: IconPackRepository

    private val target: Int get() = arguments?.getInt(ARG_CONTROL) ?: 0

    private val topic: AppearanceTopic?
        get() = AppearanceTopic.containing(target)
            ?: AppearanceTopic.entries.firstOrNull { it.name == arguments?.getString(ARG_TOPIC) }

    override val titleId: Int get() = topic?.takeUnless { it == AppearanceTopic.THEME }?.title ?: super.titleId

    private var isResettingAppearance = false

    private var isImportingCustomBackground = false

    private val customBackgroundPicker = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) importCustomBackground(uri)
    }

    private val customBackgroundFilePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) importCustomBackground(uri)
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener listener@ { _, key ->
        if (isResettingAppearance && key in APPEARANCE_RESET_KEYS) return@listener
        when (key) {
            AppSettings.KEY_THEME -> {
                SplashThemeController.sync(requireActivity(), settings.theme)
                AppCompatDelegate.setDefaultNightMode(settings.theme)
            }
            AppSettings.KEY_COLOR_THEME,
            AppSettings.KEY_THEME_AMOLED,
            AppSettings.KEY_UI_SCALE,
            MiyorareAppearance.KEY_DESIGN_STYLE,
            MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE,
            MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY,
            MiyorareAppearance.KEY_SETTINGS_ICON_STYLE,
            MiyorareAppearance.KEY_THEME_PRESET,
            MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
            MiyorareAppearance.KEY_CUSTOM_ACCENT,
            MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC,
            MiyorareAppearance.KEY_CUSTOM_BACKGROUND_INTENSITY,
            VisualEffectPreferences.KEY_LEVEL -> activityRecreationHandle.recreateAll()
            AppSettings.KEY_APP_LOCALE -> AppCompatDelegate.setApplicationLocales(settings.appLocales)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        id = R.id.appearance_settings_content
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            MiyorareSettingsTheme("appearance") {
                when (val destinationTopic = topic) {
                    null, AppearanceTopic.THEME -> AppearanceDirectory(
                        settings, fonts, icons,
                        expandTheme = destinationTopic == AppearanceTopic.THEME,
                        target = target,
                        openStyles = { open(org.koitharu.kotatsu.settings.appearance.SurfaceStylesFragment::class.java) },
                        themePanel = { control ->
                            ThemePanel(control, ::pickCustomBackground, ::removeCustomBackground, ::resetAppearance)
                        },
                    ) { destination, control ->
                        val args = Bundle().apply {
                            putString(ARG_TOPIC, destination.name)
                            putInt(ARG_CONTROL, control)
                        }
                        (activity as? SettingsActivity)?.openFragment(AppearanceSettingsFragment::class.java, args, false)
                    }
                    AppearanceTopic.LIST -> MangaListPage(target)
                    AppearanceTopic.DETAILS -> DetailsPage(target, settings, ::open)
                    AppearanceTopic.HOME -> HomePage(target, ::open)
                    AppearanceTopic.PACKS -> PacksPage(target, ::open)
                    AppearanceTopic.LANGUAGE -> LanguagePage(target)
                    AppearanceTopic.HAPTICS -> HapticsPage(target)
                }
            }
        }
    }

    private fun open(destination: Class<out Fragment>) {
        (activity as? SettingsActivity)?.openFragment(destination, null, isFromRoot = false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settings.subscribe(prefListener)
    }

    override fun onDestroyView() {
        settings.unsubscribe(prefListener)
        super.onDestroyView()
    }

    private fun pickCustomBackground() {
        val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        if (!customBackgroundPicker.tryLaunch(request)) {
            customBackgroundFilePicker.tryLaunch(arrayOf("image/*"))
        }
    }

    private fun importCustomBackground(uri: Uri) {
        if (isImportingCustomBackground) return
        val appContext = requireContext().applicationContext
        isImportingCustomBackground = true
        Toast.makeText(appContext, R.string.miyorare_custom_background_processing, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    MiyorareCustomBackgroundStore.importBackground(appContext, uri)
                }
            } finally {
                isImportingCustomBackground = false
            }
            if (!isAdded) return@launch
            if (result.isSuccess) {
                Toast.makeText(appContext, R.string.miyorare_custom_background_applied, Toast.LENGTH_SHORT).show()
                activityRecreationHandle.recreateAll()
            } else {
                Toast.makeText(appContext, R.string.miyorare_custom_background_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun removeCustomBackground() {
        MiyorareCustomBackgroundStore.clear(requireContext())
        activityRecreationHandle.recreateAll()
    }

    private fun resetAppearance() {
        val previousTheme = settings.theme
        isResettingAppearance = true
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
            .apply()
        settings.resetMiyorareAppearance()
        val resetTheme = settings.theme
        // Reset suppresses the preference listener, so clear the persisted override here.
        SplashThemeController.sync(requireActivity(), resetTheme)
        if (previousTheme != resetTheme) {
            AppCompatDelegate.setDefaultNightMode(resetTheme)
        } else {
            activityRecreationHandle.recreateAll()
        }
        view?.post { isResettingAppearance = false }
    }

    companion object {
        internal const val ARG_CONTROL = "appearance_control"
        private const val ARG_TOPIC = "appearance_topic"

        private val APPEARANCE_RESET_KEYS = setOf(
            AppSettings.KEY_THEME,
            AppSettings.KEY_COLOR_THEME,
            AppSettings.KEY_THEME_AMOLED,
            MiyorareAppearance.KEY_DESIGN_STYLE,
            MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE,
            MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY,
            MiyorareAppearance.KEY_SETTINGS_ICON_STYLE,
            MiyorareAppearance.KEY_THEME_PRESET,
            MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
            MiyorareAppearance.KEY_CUSTOM_ACCENT,
            MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC,
            MiyorareAppearance.KEY_CUSTOM_BACKGROUND_INTENSITY,
            VisualEffectPreferences.KEY_LEVEL,
        )
    }
}

@Composable
private fun TopicRows(
    topic: AppearanceTopic,
    target: Int,
    conditions: AppearanceConditions? = null,
    content: @Composable (Int, Shape) -> Unit,
) {
    SettingsScaffold {
        item { TopicContent(topic, target, conditions, content) }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun TopicContent(
    topic: AppearanceTopic,
    target: Int,
    conditions: AppearanceConditions?,
    content: @Composable (Int, Shape) -> Unit,
) {
    val hint = conditions?.hintFor(target)
    Column {
        if (hint != null) {
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(stringResource(hint, stringResource(target)), modifier = Modifier.padding(16.dp))
            }
            Spacer(Modifier.height(8.dp))
        }
        // Keep the Classic picker and reset action separate.
        val groups = mutableListOf<MutableList<Int>>()
        for (control in topic.controls) {
            if (conditions?.hintFor(control) != null) continue
            if (groups.isEmpty() || control == R.string.color_theme || control == R.string.miyorare_reset_appearance ||
                control == R.string.collapse_long_description
            ) {
                groups.add(mutableListOf())
            }
            val rows = groups.last()
            rows.add(control)
            if (control == R.string.navigation_bar_background) rows.add(R.string.navigation_bar_background_preview)
            if (control == R.string.miyorare_custom_background_choose &&
                conditions?.hasImage == true && conditions.hasPreview
            ) {
                rows.add(R.string.miyorare_custom_background_preview)
            }
        }
        for ((index, group) in groups.withIndex()) {
            if (index > 0) Spacer(Modifier.height(8.dp))
            SettingsGroup {
                for (control in group) {
                    item { pos ->
                        key(control) {
                            AppearanceTarget(control == target, pos.shape) {
                                content(control, pos.shape)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ThemePanel(
    target: Int,
    onPickCustomBackground: () -> Unit,
    onRemoveCustomBackground: () -> Unit,
    onResetAppearance: () -> Unit,
) {
    val ctx = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val largeFont = LocalDensity.current.fontScale >= 1.3f

    val themeEntries = remember { ctx.resources.getStringArray(R.array.themes).toList() }
    val themeValues = remember { ctx.resources.getStringArray(R.array.values_theme).toList() }
    val visualEffectEntries = remember { VisualEffectLevel.entries.map { ctx.getString(it.titleResId) } }
    val visualEffectValues = remember { VisualEffectLevel.entries.map { it.name } }
    val designStyleEntries = remember { MiyorareDesignStyle.entries.map { ctx.getString(it.titleResId) } }
    val designStyleValues = remember { MiyorareDesignStyle.entries.map { it.name } }
    val iconStyleEntries = remember { MiyorareSettingsIconStyle.entries.map { ctx.getString(it.titleResId) } }
    val iconStyleValues = remember { MiyorareSettingsIconStyle.entries.map { it.name } }
    val customBackgroundIntensityEntries = remember {
        MiyorareCustomBackgroundIntensity.entries.map { ctx.getString(it.titleResId) }
    }
    val customBackgroundIntensityValues = remember {
        MiyorareCustomBackgroundIntensity.entries.map { it.name }
    }
    var colorScheme by rememberStringPref(AppSettings.KEY_COLOR_THEME, ColorScheme.default.name)
    var theme by rememberStringPref(AppSettings.KEY_THEME, "-1")
    var amoled by rememberBooleanPref(AppSettings.KEY_THEME_AMOLED, false)
    var visualEffects by rememberStringPref(VisualEffectPreferences.KEY_LEVEL, VisualEffectLevel.BALANCED.name)
    var designStyle by rememberStringPref(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.CLASSIC.name)
    var iconStyle by rememberStringPref(MiyorareAppearance.KEY_SETTINGS_ICON_STYLE, MiyorareSettingsIconStyle.FOLLOW_THEME.name)
    var modernTheme by rememberStringPref(MiyorareAppearance.KEY_THEME_PRESET, MiyorareThemePreset.MIYORARE.name)
    var modernPaletteSource by rememberStringPref(
        MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
        MiyorareModernPaletteSource.MATCH_THEME.name,
    )
    var customAccent by rememberStringPref(MiyorareAppearance.KEY_CUSTOM_ACCENT, MiyorareAppearance.DEFAULT_CUSTOM_ACCENT)
    var customBackgroundColorSync by rememberBooleanPref(
        MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC,
        true,
    )
    var customBackgroundIntensity by rememberStringPref(
        MiyorareAppearance.KEY_CUSTOM_BACKGROUND_INTENSITY,
        MiyorareCustomBackgroundIntensity.BALANCED.name,
    )
    val customBackgroundPrimary by rememberStringPref(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_PRIMARY, "")
    val customBackgroundSecondary by rememberStringPref(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_SECONDARY, "")
    val customBackgroundTertiary by rememberStringPref(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_TERTIARY, "")
    val customBackgroundRevision by rememberIntPref(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_REVISION, 0)
    val hasCustomBackground = remember(customBackgroundRevision) {
        MiyorareCustomBackgroundStore.hasBackground(ctx)
    }
    val customBackgroundPreviewPath = remember(customBackgroundRevision) {
        MiyorareCustomBackgroundStore.previewPathOrNull(ctx)
    }
    val activeDark = when (theme.toIntOrNull()) {
        AppCompatDelegate.MODE_NIGHT_YES -> true
        AppCompatDelegate.MODE_NIGHT_NO -> false
        else -> systemDark
    }
    val selectedModernPreset = MiyorareThemePreset.entries.firstOrNull { it.name == modernTheme }
        ?: MiyorareThemePreset.MIYORARE
    val selectedEffectLevel = VisualEffectLevel.entries.firstOrNull { it.name == visualEffects }
        ?: VisualEffectLevel.BALANCED
    val customAdaptivePalette = remember(
        hasCustomBackground,
        customBackgroundColorSync,
        customBackgroundPrimary,
        customBackgroundSecondary,
        customBackgroundTertiary,
        customBackgroundIntensity,
    ) {
        if (hasCustomBackground && customBackgroundColorSync) {
            val intensity = MiyorareCustomBackgroundIntensity.entries.firstOrNull {
                it.name == customBackgroundIntensity
            } ?: MiyorareCustomBackgroundIntensity.BALANCED
            MiyorareAppearance.resolveAdaptivePalette(
                primary = customBackgroundPrimary,
                secondary = customBackgroundSecondary,
                tertiary = customBackgroundTertiary,
                intensity = intensity,
            )
        } else {
            null
        }
    }
    var showResetDialog by remember { mutableStateOf(false) }
    var uiScale by rememberIntPref(AppSettings.KEY_UI_SCALE, 100)
    val conditions = AppearanceConditions(
        modern = designStyle == MiyorareDesignStyle.MODERN.name,
        custom = modernTheme == MiyorareThemePreset.CUSTOM.name,
        hasImage = hasCustomBackground,
        hasPreview = customBackgroundPreviewPath != null,
        syncColors = customBackgroundColorSync,
    )

    TopicContent(AppearanceTopic.THEME, target, conditions) { control, shape ->
        when (control) {
            R.string.miyorare_design_style -> MiyorareChoiceSettingsItem(
                title = stringResource(control),
                entries = designStyleEntries,
                entryValues = designStyleValues,
                selectedValue = designStyle,
                onValueChange = { designStyle = it },
                icon = R.drawable.ic_appearance,
                shape = shape,
            )
            R.string.miyorare_settings_icon_style -> ListSettingsItem(
                title = stringResource(control),
                entries = iconStyleEntries,
                entryValues = iconStyleValues,
                selectedValue = iconStyle,
                showValueBelow = largeFont,
                onValueChange = { iconStyle = it },
                icon = R.drawable.ic_appearance,
                shape = shape,
            )
            R.string.miyorare_settings_icon_custom -> ActionSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.miyorare_settings_icon_custom_summary),
                icon = R.drawable.ic_appearance,
                shape = shape,
                onClick = { Toast.makeText(ctx, R.string.miyorare_settings_icon_soon, Toast.LENGTH_SHORT).show() },
            )
            R.string.miyorare_display_mode -> MiyorareChoiceSettingsItem(
                title = stringResource(control),
                entries = themeEntries,
                entryValues = themeValues,
                selectedValue = theme,
                onValueChange = {
                    theme = it
                    @Suppress("WrongConstant")
                    val mode = it.toIntOrNull() ?: AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                    AppCompatDelegate.setDefaultNightMode(mode)
                },
                icon = R.drawable.ic_appearance,
                shape = shape,
            )
            R.string.miyorare_modern_visual_theme -> MiyorareVisualThemePickerRow(
                selectedValue = modernTheme,
                onValueChange = { modernTheme = it },
                customAccent = customAccent,
                adaptivePalette = customAdaptivePalette,
                darkTheme = activeDark,
                amoled = amoled,
                effectLevel = selectedEffectLevel,
                shape = shape,
            )
            R.string.miyorare_colour_palette -> MiyorarePalettePickerRow(
                selectedValue = modernPaletteSource,
                onValueChange = { modernPaletteSource = it },
                visualPreset = selectedModernPreset,
                customAccent = customAccent,
                adaptivePalette = customAdaptivePalette,
                darkTheme = activeDark,
                amoled = amoled,
                effectLevel = selectedEffectLevel,
                shape = shape,
            )
            R.string.miyorare_custom_background_choose -> ActionSettingsItem(
                title = stringResource(control),
                subtitle = if (hasCustomBackground) {
                    stringResource(R.string.miyorare_custom_background_selected)
                } else {
                    stringResource(R.string.miyorare_custom_background_choose_summary)
                },
                icon = R.drawable.ic_images,
                shape = shape,
                onClick = onPickCustomBackground,
            )
            R.string.miyorare_custom_background_preview -> customBackgroundPreviewPath?.let { path ->
                CustomBackgroundPreview(path, customBackgroundRevision, shape)
            }
            R.string.miyorare_custom_background_use_colors -> SwitchSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.miyorare_custom_background_use_colors_summary),
                checked = customBackgroundColorSync,
                onCheckedChange = { customBackgroundColorSync = it },
                icon = R.drawable.ic_palette,
                shape = shape,
            )
            R.string.miyorare_custom_background_intensity -> ListSettingsItem(
                title = stringResource(control),
                entries = customBackgroundIntensityEntries,
                entryValues = customBackgroundIntensityValues,
                selectedValue = customBackgroundIntensity,
                showValueBelow = largeFont,
                onValueChange = { customBackgroundIntensity = it },
                icon = R.drawable.ic_appearance,
                shape = shape,
            )
            R.string.miyorare_custom_accent -> CustomAccentSettingsItem(
                value = customAccent,
                onValueChange = { customAccent = it },
                shape = shape,
            )
            R.string.miyorare_custom_background_remove -> ActionSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.miyorare_custom_background_remove_summary),
                icon = R.drawable.ic_delete_all,
                shape = shape,
                onClick = onRemoveCustomBackground,
            )
            R.string.black_dark_theme -> SwitchSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.black_dark_theme_summary),
                checked = amoled,
                onCheckedChange = { amoled = it },
                icon = R.drawable.ic_eye_off,
                enabled = activeDark,
                shape = shape,
            )
            R.string.visual_effects -> MiyorareChoiceSettingsItem(
                title = stringResource(control),
                entries = visualEffectEntries,
                entryValues = visualEffectValues,
                selectedValue = visualEffects,
                onValueChange = { visualEffects = it },
                icon = R.drawable.ic_appearance,
                shape = shape,
            )
            R.string.ui_scale -> SliderSettingsItem(
                title = stringResource(control),
                value = uiScale,
                valueFrom = 80,
                valueTo = 120,
                stepSize = 10,
                valueLabel = { value ->
                    when {
                        value <= 80 -> ctx.getString(R.string.ui_scale_smallest)
                        value < 100 -> ctx.getString(R.string.ui_scale_smaller)
                        value == 100 -> ctx.getString(R.string.ui_scale_default)
                        value < 120 -> ctx.getString(R.string.ui_scale_larger)
                        else -> ctx.getString(R.string.ui_scale_largest)
                    }
                },
                onValueChange = { uiScale = it },
                icon = R.drawable.ic_zoom_in,
                shape = shape,
            )
            R.string.color_theme -> ColorSchemePickerRow(
                title = stringResource(control),
                selectedValue = colorScheme,
                onValueChange = { colorScheme = it },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            )
            R.string.miyorare_reset_appearance -> ActionSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.miyorare_reset_appearance_summary),
                onClick = { showResetDialog = true },
                icon = R.drawable.ic_refresh,
                shape = shape,
            )
        }
    }
    if (showResetDialog) {
        ConfirmDialog(
            title = stringResource(R.string.miyorare_reset_appearance),
            message = stringResource(R.string.miyorare_reset_appearance_confirm),
            confirmLabel = stringResource(R.string.reset),
            dismissLabel = stringResource(android.R.string.cancel),
            onConfirm = onResetAppearance,
            onDismiss = { showResetDialog = false },
        )
    }
}

@Composable
private fun MangaListPage(target: Int) {
    val ctx = LocalContext.current
    var showOpacityPicker by rememberSaveable { mutableStateOf(false) }
    val opacity by rememberIntPref(MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY, MiyorareAppearance.DEFAULT_TITLE_OPACITY)
    var showBorderPicker by rememberSaveable { mutableStateOf(false) }
    val listModeEntries = remember { ctx.resources.getStringArray(R.array.list_modes).toList() }
    val listModeValues = remember { ListMode.entries.names().toList() }
    val badgeEntries = remember { ctx.resources.getStringArray(R.array.list_badges).toList() }
    val badgeValues = remember { ctx.resources.getStringArray(R.array.values_list_badges).toList() }
    val readingIndicatorEntries = remember { ctx.resources.getStringArray(R.array.reading_indicator_modes).toList() }
    val readingIndicatorValues = remember { ctx.resources.getStringArray(R.array.values_reading_indicator_modes).toList() }
    val favouriteScrollEntries = remember { FavouriteHeaderScrollMode.entries.map { ctx.getString(it.titleResId) } }
    val favouriteScrollValues = remember { FavouriteHeaderScrollMode.entries.map { it.name } }
    val favouriteLoadingEntries = remember { FavouriteListLoadingMode.entries.map { ctx.getString(it.titleResId) } }
    val favouriteLoadingValues = remember { FavouriteListLoadingMode.entries.map { it.name } }
    val favouritesBorderStyle by rememberStringPref(
        MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE,
        MiyorareFavouritesCardBorderStyle.DEFAULT.name,
    )
    var listMode by rememberStringPref(AppSettings.KEY_LIST_MODE, ListMode.GRID.name)
    var gridSize by rememberIntPref(AppSettings.KEY_GRID_SIZE, 100)
    var quickFilter by rememberBooleanPref(AppSettings.KEY_QUICK_FILTER, true)
    var readingIndicator by rememberReadingIndicatorPref(AppSettings.KEY_PROGRESS_INDICATORS)
    var mangaListBadges by rememberStringSetPref(AppSettings.KEY_MANGA_LIST_BADGES, emptySet())
    var showTitlePicker by rememberSaveable { mutableStateOf(false) }
    val titleMotionId by rememberStringPref(FavouriteTitleMotion.KEY, FavouriteTitleMotion.default.id)
    val titleMotion = FavouriteTitleMotion.resolve(titleMotionId)
    var favouriteScrollMode by rememberStringPref(
        FavouriteHeaderScrollMode.KEY_PREFERENCE,
        FavouriteHeaderScrollMode.SCROLL_AWAY.name,
    )
    var favouriteLoadingMode by rememberStringPref(
        AppSettings.KEY_FAVOURITES_LIST_LOADING_MODE,
        FavouriteListLoadingMode.PAGED.name,
    )
    var titleTapToRead by rememberBooleanPref(AppSettings.KEY_TITLE_TAP_TO_READ, false)
    var checkDuplicates by rememberBooleanPref(AppSettings.KEY_CHECK_DUPLICATES, true)
    val design by rememberStringPref(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.CLASSIC.name)
    val conditions = AppearanceConditions(modern = design == MiyorareDesignStyle.MODERN.name)

    TopicRows(AppearanceTopic.LIST, target, conditions) { control, shape ->
        when (control) {
            R.string.list_mode -> ListSettingsItem(
                title = stringResource(control),
                entries = listModeEntries,
                entryValues = listModeValues,
                selectedValue = listMode,
                onValueChange = { listMode = it },
                icon = R.drawable.ic_list,
                shape = shape,
            )
            R.string.grid_size -> SliderSettingsItem(
                title = stringResource(control),
                value = gridSize,
                valueFrom = 50,
                valueTo = 150,
                stepSize = 5,
                unitSuffix = "%",
                onValueChange = { gridSize = it },
                icon = R.drawable.ic_grid,
                shape = shape,
            )
            R.string.show_quick_filters -> SwitchSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.show_quick_filters_summary),
                checked = quickFilter,
                onCheckedChange = { quickFilter = it },
                icon = R.drawable.ic_filter_menu,
                shape = shape,
            )
            R.string.show_reading_indicators -> ListSettingsItem(
                title = stringResource(control),
                entries = readingIndicatorEntries,
                entryValues = readingIndicatorValues,
                selectedValue = readingIndicator,
                onValueChange = { readingIndicator = it },
                icon = R.drawable.ic_history,
                shape = shape,
            )
            R.string.badges_in_lists -> MultiSelectSettingsItem(
                title = stringResource(control),
                entries = badgeEntries,
                entryValues = badgeValues,
                selectedValues = mangaListBadges,
                onValuesChange = { mangaListBadges = it },
                icon = R.drawable.ic_tag,
                shape = shape,
            )
            R.string.favourites_title_animation -> NavigationSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(titleMotion.labelRes),
                onClick = { showTitlePicker = true },
                icon = R.drawable.ic_heart_outline,
                shape = shape,
            )
            R.string.miyorare_favourites_border_style -> ActionSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(MiyorareFavouritesCardBorderStyle.resolve(favouritesBorderStyle).titleResId),
                onClick = { showBorderPicker = true },
                icon = R.drawable.ic_grid,
                shape = shape,
            )
            R.string.favourites_title_opacity -> ActionSettingsItem(
                title = stringResource(control),
                subtitle = "${MiyorareAppearance.titleOpacity(opacity)}% · ${stringResource(R.string.favourites_title_opacity_hint)}",
                onClick = { showOpacityPicker = true },
                icon = R.drawable.ic_grid,
                shape = shape,
            )
            R.string.favourites_scroll_mode -> ListSettingsItem(
                title = stringResource(control),
                entries = favouriteScrollEntries,
                entryValues = favouriteScrollValues,
                selectedValue = favouriteScrollMode,
                onValueChange = { favouriteScrollMode = it },
                icon = R.drawable.ic_list,
                shape = shape,
            )
            R.string.favourites_loading_mode -> ListSettingsItem(
                title = stringResource(control),
                entries = favouriteLoadingEntries,
                entryValues = favouriteLoadingValues,
                selectedValue = favouriteLoadingMode,
                onValueChange = { favouriteLoadingMode = it },
                icon = R.drawable.ic_list,
                shape = shape,
            )
            R.string.title_tap_to_read -> SwitchSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.title_tap_to_read_summary),
                checked = titleTapToRead,
                onCheckedChange = { titleTapToRead = it },
                icon = R.drawable.ic_read,
                shape = shape,
            )
            R.string.duplicates_check -> SwitchSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.duplicates_check_summary),
                checked = checkDuplicates,
                onCheckedChange = { checkDuplicates = it },
                icon = R.drawable.ic_duplicate,
                shape = shape,
            )
        }
    }
    if (showOpacityPicker) {
        TitleOpacityPicker(
            preferences = PreferenceManager.getDefaultSharedPreferences(ctx),
            style = MiyorareFavouritesCardBorderStyle.resolve(favouritesBorderStyle),
            onDismiss = { showOpacityPicker = false },
        )
    }
    if (showBorderPicker) {
        FavouritesBorderPicker(
            preferences = PreferenceManager.getDefaultSharedPreferences(ctx),
            onDismiss = { showBorderPicker = false },
        )
    }
    if (showTitlePicker) {
        FavouritesTitlePicker(
            preferences = PreferenceManager.getDefaultSharedPreferences(ctx),
            onDismiss = { showTitlePicker = false },
        )
    }
}

@Composable
private fun DetailsPage(target: Int, appSettings: AppSettings, open: (Class<out Fragment>) -> Unit) {
    val ctx = LocalContext.current
    val detailsTabEntries = remember { ctx.resources.getStringArray(R.array.details_tabs).toList() }
    val detailsTabValues = remember { ctx.resources.getStringArray(R.array.details_tabs_values).toList() }
    var descriptionCollapse by rememberBooleanPref(AppSettings.KEY_COLLAPSE_DESCRIPTION, true)
    var pagesTab by rememberBooleanPref(AppSettings.KEY_PAGES_TAB, true)
    var detailsTab by rememberStringPref(AppSettings.KEY_DETAILS_TAB, "-1")

    TopicRows(AppearanceTopic.DETAILS, target) { control, shape ->
        when (control) {
            R.string.manga_details_styles -> MangaDetailsStyleEntry(appSettings) { open(MangaDetailsStylesFragment::class.java) }
            R.string.collapse_long_description -> SwitchSettingsItem(
                title = stringResource(control),
                checked = descriptionCollapse,
                onCheckedChange = { descriptionCollapse = it },
                icon = R.drawable.ic_expand,
                shape = shape,
            )
            R.string.show_pages_thumbs -> SwitchSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.show_pages_thumbs_summary),
                checked = pagesTab,
                onCheckedChange = { pagesTab = it },
                icon = R.drawable.ic_images,
                shape = shape,
            )
            R.string.default_tab -> ListSettingsItem(
                title = stringResource(control),
                entries = detailsTabEntries,
                entryValues = detailsTabValues,
                selectedValue = detailsTab,
                onValueChange = { detailsTab = it },
                icon = R.drawable.ic_list_group,
                shape = shape,
                enabled = pagesTab,
            )
            R.string.details_appearance -> NavigationSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.details_appearance_summary),
                icon = R.drawable.ic_list_detailed,
                shape = shape,
                onClick = { open(PreviewSettingsFragment::class.java) },
            )
        }
    }
}

@Composable
private fun HomePage(target: Int, open: (Class<out Fragment>) -> Unit) {
    val ctx = LocalContext.current
    val searchSuggestionEntries = remember { SearchSuggestionType.entries.map { ctx.getString(it.titleResId) } }
    val searchSuggestionValues = remember { SearchSuggestionType.entries.names().toList() }
    var searchSuggestions by rememberStringSetPref(AppSettings.KEY_SEARCH_SUGGESTION_TYPES, emptySet())
    var mainFab by rememberBooleanPref(AppSettings.KEY_MAIN_FAB, true)
    var continuePosition by rememberStringPref(AppSettings.KEY_NAV_CONTINUE_POSITION, "RIGHT")
    var navLabels by rememberBooleanPref(AppSettings.KEY_NAV_LABELS, true)
    var solidNavBackground by rememberBooleanPref(AppSettings.KEY_NAV_SOLID_BACKGROUND, false)
    val chosen = explicitNavLayout()
    val navLayout = chosen ?: previousNavLayout()

    TopicRows(AppearanceTopic.HOME, target) { control, shape ->
        when (control) {
            R.string.search_suggestions -> MultiSelectSettingsItem(
                title = stringResource(control),
                entries = searchSuggestionEntries,
                entryValues = searchSuggestionValues,
                selectedValues = searchSuggestions,
                onValuesChange = { searchSuggestions = it },
                icon = R.drawable.ic_suggestion,
                shape = shape,
            )
            R.string.main_screen_sections -> NavigationSettingsItem(
                title = stringResource(control),
                icon = R.drawable.ic_drawer_menu,
                shape = shape,
                onClick = { open(NavConfigFragment::class.java) },
            )
            R.string.navigation_transition_title -> NavigationSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.navigation_transition_summary),
                icon = R.drawable.ic_drawer_menu,
                shape = shape,
                onClick = { open(NavigationTransitionSettingsFragment::class.java) },
            )
            R.string.main_screen_fab -> SwitchSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.main_screen_fab_summary),
                checked = mainFab,
                onCheckedChange = { mainFab = it },
                icon = R.drawable.ic_read,
                shape = shape,
            )
            R.string.main_continue_button_position -> ListSettingsItem(
                title = stringResource(control),
                entries = listOf(
                    stringResource(R.string.main_continue_button_right),
                    stringResource(R.string.main_continue_button_left),
                ),
                entryValues = listOf("RIGHT", "LEFT"),
                selectedValue = continuePosition,
                onValueChange = { continuePosition = it },
                icon = R.drawable.ic_read,
                shape = shape,
            )
            R.string.navigation_bar_background -> ListSettingsItem(
                title = stringResource(control),
                entries = listOf(
                    stringResource(R.string.navigation_bar_background_transparent),
                    stringResource(R.string.navigation_bar_background_solid),
                ),
                entryValues = listOf("false", "true"),
                selectedValue = solidNavBackground.toString(),
                onValueChange = { solidNavBackground = it == "true" },
                icon = R.drawable.ic_appearance,
                shape = shape,
            )
            R.string.navigation_bar_background_preview -> NavigationBackgroundPreview(
                solidNavBackground, navLayout, chosen != null || navLabels, shape,
            )
            R.string.show_labels_in_navbar -> SwitchSettingsItem(
                title = stringResource(control),
                checked = chosen != null || navLabels,
                enabled = chosen == null,
                subtitle = if (chosen != null) stringResource(chosen.title) else null,
                onCheckedChange = { navLabels = it },
                icon = R.drawable.ic_title,
                shape = shape,
            )
            R.string.settings_feed -> NavigationSettingsItem(
                title = stringResource(control),
                icon = R.drawable.ic_feed,
                shape = shape,
                onClick = { open(FeedAppearanceSettingsFragment::class.java) },
            )
            R.string.settings_advanced -> NavigationSettingsItem(
                title = stringResource(control),
                subtitle = if (normalNavLayoutsAvailable()) stringResource(R.string.nav_layout_advanced_summary)
                    else stringResource(R.string.settings_advanced_appearance_summary),
                icon = R.drawable.ic_script,
                shape = shape,
                onClick = { open(AppearanceAdvancedSettingsFragment::class.java) },
            )
        }
    }
}

@Composable
private fun PacksPage(target: Int, open: (Class<out Fragment>) -> Unit) {
    TopicRows(AppearanceTopic.PACKS, target) { control, shape ->
        when (control) {
            R.string.font_title -> NavigationSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.font_settings_summary),
                icon = R.drawable.ic_font,
                shape = shape,
                onClick = { open(FontSettingsFragment::class.java) },
            )
            R.string.icon_title -> NavigationSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.icon_settings_summary),
                icon = R.drawable.ic_palette,
                shape = shape,
                onClick = { open(IconSettingsFragment::class.java) },
            )
        }
    }
}

@Composable
private fun LanguagePage(target: Int) {
    val ctx = LocalContext.current
    val locales = remember { ctx.getLocalesConfig().toList().sortedWithSafe(LocaleComparator()) }
    val localeEntries = remember(locales) {
        listOf(ctx.getString(R.string.follow_system)) + locales.map { it.getDisplayName(it).toTitleCase(it) }
    }
    val localeValues = remember(locales) { listOf("") + locales.map { it.toLanguageTag() } }
    var locale by rememberStringPref(AppSettings.KEY_APP_LOCALE, "")

    TopicRows(AppearanceTopic.LANGUAGE, target) { control, shape ->
        when (control) {
            R.string.language -> ListSettingsItem(
                title = stringResource(control),
                entries = localeEntries,
                entryValues = localeValues,
                selectedValue = locale,
                onValueChange = { locale = it },
                icon = R.drawable.ic_language,
                shape = shape,
            )
        }
    }
}

@Composable
private fun HapticsPage(target: Int) {
    var hapticFeedback by rememberBooleanPref(AppSettings.KEY_HAPTIC_FEEDBACK, true)

    TopicRows(AppearanceTopic.HAPTICS, target) { control, shape ->
        when (control) {
            R.string.haptic_feedback -> SwitchSettingsItem(
                title = stringResource(control),
                subtitle = stringResource(R.string.haptic_feedback_summary),
                checked = hapticFeedback,
                onCheckedChange = { hapticFeedback = it },
                icon = R.drawable.ic_haptic,
                shape = shape,
            )
        }
    }
}

/** Uses the real navbar renderer on a local sample backdrop, without app navigation or data. */
@Composable
private fun NavigationBackgroundPreview(solid: Boolean, layout: BottomNavLayout, labels: Boolean, shape: Shape) {
    val colors = MaterialTheme.colorScheme
    Column {
        Text(
            text = stringResource(R.string.navigation_bar_background_preview),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
        )
        NavigationSample(layout, solid, labels, Modifier.fillMaxWidth().clip(shape).background(
            Brush.horizontalGradient(listOf(colors.primary, colors.surface, colors.secondary)),
        ))
    }
}

@Composable
internal fun NavigationSample(layout: BottomNavLayout, solid: Boolean, labels: Boolean, modifier: Modifier) {
    val normal = normalNavLayoutsAvailable()
    AndroidView(
        factory = { context ->
            FloatingBottomNavigationView(context).apply {
                reservePreviewHeight()
                val items = listOf(NavItem.FAVORITES, NavItem.DISCOVERY_HUB, NavItem.EXPLORE)
                for (item in items) {
                    menu.add(Menu.NONE, item.id, Menu.NONE, item.title).setIcon(item.icon)
                }
                setComposeItems(items)
                selectedItemId = items.first().id
                if (normal) setComposeBadge(NavItem.EXPLORE.id, -1)
                setOnItemSelectedListener { false }
                setOnItemReselectedListener { }
                setOnItemLongClickListener { }
            }
        },
        update = { bar ->
            bar.setNavLayout(layout)
            bar.setComposeLabeled(labels)
            bar.solidBackground = solid
        },
        modifier = modifier,
    )
}

@Composable
private fun CustomBackgroundPreview(
    path: String,
    revision: Int,
    shape: Shape,
) {
    val bitmap = remember(path, revision) {
        BitmapFactory.decodeFile(path)?.asImageBitmap()
    }
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = stringResource(R.string.miyorare_custom_background_preview),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(164.dp),
            )
        }
    }
}
