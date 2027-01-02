package org.koitharu.kotatsu.settings.appearance

import android.content.Context
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.delay
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.fonts.FontPackRepository
import org.koitharu.kotatsu.core.icons.IconPackRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ColorScheme
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.isPrivateFavouritesHost
import org.koitharu.kotatsu.core.ui.readSurfaceStyles
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.isPowerSaveMode
import org.koitharu.kotatsu.parsers.util.toTitleCase
import org.koitharu.kotatsu.settings.compose.LocalSettingsHighlightScroll
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.groupItemShape
import org.koitharu.kotatsu.settings.compose.rememberBooleanPref
import org.koitharu.kotatsu.settings.compose.rememberIntPref
import org.koitharu.kotatsu.settings.compose.rememberStringPref

private val topicGroups = listOf(
    listOf(AppearanceTopic.THEME, AppearanceTopic.LIST, AppearanceTopic.DETAILS),
    listOf(AppearanceTopic.HOME, AppearanceTopic.PACKS),
    listOf(AppearanceTopic.LANGUAGE, AppearanceTopic.HAPTICS),
)

@Composable
internal fun AppearanceDirectory(
    settings: AppSettings,
    fonts: FontPackRepository,
    icons: IconPackRepository,
    expandTheme: Boolean,
    target: Int,
    openStyles: () -> Unit,
    themePanel: @Composable (Int) -> Unit,
    open: (AppearanceTopic, Int) -> Unit,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(expandTheme) }
    var themeTarget by rememberSaveable { mutableStateOf(target) }
    val styles = remember(context) { if (context.isPrivateFavouritesHost()) null else context.readSurfaceStyles() }
    val normalModern = org.koitharu.kotatsu.settings.compose.normalNavLayoutsAvailable()
    val languages = remember(context, LocalConfiguration.current) {
        listOf<(Int) -> String>(context::getString, context.lookup("id"), context.lookup("en"))
    }
    val index = remember(languages, normalModern) { appearanceIndex(languages, normalModern) }
    val results = remember(index, query) { index.matching(query) }
    val showStyles = query.isBlank() || languages.matchesTitle(R.string.surface_style_title, query)
    val modern = LocalMiyorareVisualPalette.current.isModern
    val showTheme = languages.matchesTitle(AppearanceTopic.THEME.title, query)
    fun select(topic: AppearanceTopic, control: Int) {
        focus.clearFocus()
        if (topic == AppearanceTopic.THEME) {
            themeTarget = control
            expanded = query.isNotBlank() || !expanded
            query = ""
        } else {
            open(topic, control)
        }
    }
    SettingsScaffold {
        item {
            TextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().testTag("appearance-search"),
                singleLine = true,
                label = { Text(stringResource(R.string.appearance_topic_search)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                trailingIcon = if (query.isEmpty()) null else ({
                    IconButton(onClick = { query = "" }) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear))
                    }
                }),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                shape = MaterialTheme.shapes.large,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
            )
        }
        item { Spacer(Modifier.height(12.dp)) }
        if (styles != null && showStyles) {
            item {
                DirectoryRow(
                    title = stringResource(R.string.surface_style_title),
                    summary = stringResource(if (modern) styles.main.style.label else R.string.appearance_surface_modern_only),
                    icon = R.drawable.ic_stacks,
                    shape = groupItemShape(0, 1, modern),
                    wrapSummary = true,
                    onOpen = {
                        focus.clearFocus()
                        openStyles()
                    },
                )
            }
            item { Spacer(Modifier.height(if (modern) MiyorareVisualTokens.SPACING_S_DP.dp else 2.dp)) }
        }
        item {
            when {
                query.isBlank() -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (group in topicGroups) {
                        SettingsGroup {
                            for (topic in group) {
                                item { pos ->
                                    val summary = topicSummary(topic, settings, fonts, icons)
                                    if (topic == AppearanceTopic.THEME) {
                                        ThemeDisclosure(
                                            summary, pos.shape, expanded, styles?.minimalNavigationMotion == true,
                                            onToggle = { select(topic, 0) },
                                        ) { themePanel(themeTarget) }
                                    } else {
                                        DirectoryRow(stringResource(topic.title), summary, topic.icon, pos.shape) {
                                            select(topic, 0)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                results.isEmpty() && (styles == null || !showStyles) && !showTheme -> Text(
                    stringResource(R.string.appearance_topic_empty),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(16.dp),
                )
                else -> SettingsGroup {
                    if (showTheme) item { pos ->
                        val topic = AppearanceTopic.THEME
                        DirectoryRow(stringResource(topic.title), topicSummary(topic, settings, fonts, icons), topic.icon, pos.shape) {
                            select(topic, 0)
                        }
                    }
                    for (result in results) {
                        item { pos ->
                            DirectoryRow(
                                title = stringResource(result.control),
                                summary = stringResource(result.topic.title),
                                icon = result.topic.icon,
                                shape = pos.shape,
                                onOpen = { select(result.topic, result.control) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Context.lookup(tag: String): (Int) -> String {
    val localized = createConfigurationContext(Configuration(resources.configuration).apply {
        setLocale(Locale.forLanguageTag(tag))
    })
    return localized::getString
}

@Composable
internal fun ThemeDisclosure(
    summary: String,
    shape: Shape,
    expanded: Boolean,
    reduceMotion: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val duration = if (reduceMotion || !context.isAnimationsEnabled || context.isPowerSaveMode()) 0 else 160
    val angle by animateFloatAsState(if (expanded) 90f else 0f, tween(duration), label = "themeChevron")
    val topic = AppearanceTopic.THEME
    DirectoryRow(
        stringResource(topic.title), summary, topic.icon, shape,
        angle = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -angle else angle,
        state = stringResource(if (expanded) R.string.explore_expanded else R.string.explore_collapsed),
        onOpen = onToggle,
    )
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(tween(duration), expandFrom = Alignment.Top),
        exit = shrinkVertically(tween(duration), shrinkTowards = Alignment.Top),
    ) {
        val gap = if (LocalMiyorareVisualPalette.current.isModern) MiyorareVisualTokens.SPACING_S_DP.dp else 2.dp
        Column(Modifier.padding(top = gap)) { content() }
    }
}

@Composable
private fun DirectoryRow(
    title: String,
    summary: String,
    icon: Int,
    shape: Shape,
    angle: Float = 0f,
    state: String? = null,
    wrapSummary: Boolean = state != null,
    onOpen: () -> Unit,
) {
    SettingsItem(
        title = title,
        subtitle = summary,
        subtitleMaxLines = if (wrapSummary && LocalDensity.current.fontScale >= 1.3f) Int.MAX_VALUE else 1,
        wrapLargeTitle = wrapSummary,
        icon = icon,
        clickStateDescription = state,
        shape = shape,
        onClick = onOpen,
        trailing = { Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(24.dp).rotate(angle)) },
    )
}

@Composable
private fun topicSummary(
    topic: AppearanceTopic,
    settings: AppSettings,
    fonts: FontPackRepository,
    icons: IconPackRepository,
): String {
    val resources = LocalContext.current.resources
    return when (topic) {
        AppearanceTopic.THEME -> {
            val design by rememberStringPref(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.CLASSIC.name)
            val mode by rememberStringPref(AppSettings.KEY_THEME, "-1")
            val theme = if (design == MiyorareDesignStyle.MODERN.name) {
                val preset by rememberStringPref(MiyorareAppearance.KEY_THEME_PRESET, MiyorareThemePreset.MIYORARE.name)
                MiyorareThemePreset.entries.firstOrNull { it.name == preset }?.titleResId ?: MiyorareThemePreset.MIYORARE.titleResId
            } else {
                val scheme by rememberStringPref(AppSettings.KEY_COLOR_THEME, ColorScheme.default.name)
                ColorScheme.entries.firstOrNull { it.name == scheme }?.titleResId ?: ColorScheme.default.titleResId
            }
            val index = resources.getStringArray(R.array.values_theme).indexOf(mode).coerceAtLeast(0)
            stringResource(theme) + " · " + resources.getStringArray(R.array.themes)[index]
        }
        AppearanceTopic.LIST -> {
            val stored by rememberStringPref(AppSettings.KEY_LIST_MODE, ListMode.GRID.name)
            val grid by rememberIntPref(AppSettings.KEY_GRID_SIZE, 100)
            val mode = ListMode.entries.firstOrNull { it.name == stored } ?: ListMode.GRID
            listSummary(mode, resources.getStringArray(R.array.list_modes)[mode.ordinal], grid)
        }
        AppearanceTopic.DETAILS -> {
            val choices = remember(settings) { settings.observeMangaDetailsVisualStyle() }
            val style by choices.collectAsState(settings.currentMangaDetailsVisualStyleOrNull() ?: MangaDetailsVisualStyle.CLASSIC)
            stringResource(R.string.appearance_topic_style, stringResource(style.title).substringBefore(" — "))
        }
        AppearanceTopic.HOME -> {
            val labels by rememberBooleanPref(AppSettings.KEY_NAV_LABELS, true)
            stringResource(if (labels) R.string.appearance_topic_labels_on else R.string.appearance_topic_labels_off)
        }
        AppearanceTopic.PACKS -> {
            val font by fonts.activePack.collectAsState()
            val iconsPack by icons.activePack.collectAsState()
            val fontName = font?.pack?.name ?: stringResource(R.string.appearance_topic_builtin_font)
            val iconName = iconsPack?.pack?.name ?: stringResource(R.string.appearance_topic_builtin_icons)
            "$fontName · $iconName"
        }
        AppearanceTopic.LANGUAGE -> {
            val tag by rememberStringPref(AppSettings.KEY_APP_LOCALE, "")
            if (tag.isBlank()) stringResource(R.string.follow_system) else {
                val locale = Locale.forLanguageTag(tag.substringBefore(','))
                locale.getDisplayName(locale).toTitleCase(locale)
            }
        }
        AppearanceTopic.HAPTICS -> {
            val enabled by rememberBooleanPref(AppSettings.KEY_HAPTIC_FEEDBACK, true)
            stringResource(if (enabled) R.string.appearance_topic_on else R.string.appearance_topic_off)
        }
    }
}

/** A fragment-local target also works for previews and pickers without a SettingsItem. */
@Composable
internal fun AppearanceTarget(selected: Boolean, shape: Shape, content: @Composable () -> Unit) {
    if (!selected) {
        content()
        return
    }
    val scroll = LocalSettingsHighlightScroll.current
    var highlighted by rememberSaveable { mutableStateOf(true) }
    var y by remember { mutableStateOf<Float?>(null) }
    if (highlighted && y != null) {
        LaunchedEffect(Unit) {
            scroll(checkNotNull(y))
            delay(1800)
            highlighted = false
        }
    }
    Box(
        if (highlighted) Modifier
            .onGloballyPositioned { y = it.positionInWindow().y }
            .border(2.dp, MaterialTheme.colorScheme.primary, shape)
        else Modifier,
    ) { content() }
}
