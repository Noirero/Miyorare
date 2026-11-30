package org.koitharu.kotatsu.settings.about.whatsnew

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette

private val coverShape = RoundedCornerShape(14.dp)
private val entryShape = RoundedCornerShape(12.dp)
private val actionShape = RoundedCornerShape(10.dp)

@Composable
internal fun rememberDossierColors(): DossierColors {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < .5f
    val amoled = dark && scheme.background == Color.Black
    return remember(dark, amoled) { DossierColors.resolve(dark, amoled) }
}

@Composable
internal fun dossierIntensity(): Float {
    val palette = LocalMiyorareVisualPalette.current
    return if (!palette.isModern) .25f else when (palette.effectLevel) {
        VisualEffectLevel.LIGHT -> .25f
        VisualEffectLevel.BALANCED -> .6f
        VisualEffectLevel.FULL -> 1f
    }
}

/** The host retains ownership of every lifecycle and acknowledgement decision. */
@Composable
internal fun WhatsNewDossier(
    highlights: ReleaseHighlights,
    onDestination: (FeatureDestination) -> Unit,
    onClose: () -> Unit,
) {
    val colors = rememberDossierColors()
    val intensity = dossierIntensity()
    val views = remember(highlights) { dossierTabs(highlights.popupEntries) }
    if (views.isEmpty()) return
    var selected by remember(highlights.contentId, views) { mutableStateOf(views.first().tab) }
    val current = views.first { it.tab == selected }
    val scroll = rememberScrollState()
    LaunchedEffect(current.tab) { scroll.scrollTo(0) }
    val language = LocalConfiguration.current.locales[0].language
    val fontScale = LocalDensity.current.fontScale
    val screenHeight = (LocalConfiguration.current.screenHeightDp - 48).coerceAtLeast(120).dp

    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = screenHeight)) {
            val compact = maxWidth < 360.dp || fontScale >= 1.3f
            // One bounded vertical scroll owner, including controls in very short windows.
            Column(Modifier.verticalScroll(scroll).padding(bottom = 6.dp)) {
                DossierTabs(views, current.tab, colors, compact) { selected = it }
                DossierFrame(colors, intensity, compact) {
                    DossierHeader(highlights.version, colors, compact, onClose)
                    Text(highlights.summary.forLanguage(language), color = colors.secondary,
                        style = MaterialTheme.typography.bodyMedium)
                    current.entries.forEach { entry ->
                        DossierEntryCard(entry, colors, language, compact, onDestination)
                    }
                    DossierFooter(colors, compact, onDestination, onClose)
                    if (highlights.fixture) {
                        Text(stringResource(R.string.whats_new_fixture_notice), color = colors.secondary,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun DossierTabs(
    views: List<DossierTabContent>,
    selected: DossierTab,
    colors: DossierColors,
    compact: Boolean,
    onSelect: (DossierTab) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Row(
            Modifier.clip(DossierTabShape).background(colors.inactive)
                .border(1.dp, colors.metal, DossierTabShape).heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_folder_file), null, tint = colors.inactiveText, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Column {
                Text("Miyorare", color = colors.inactiveText, style = MaterialTheme.typography.labelMedium)
                if (!compact) Text(stringResource(R.string.whats_new_dossier_identity), color = colors.inactiveText,
                    style = MaterialTheme.typography.labelSmall)
            }
        }
        views.forEach { view ->
            val active = selected == view.tab
            val label = stringResource(when (view.tab) {
                DossierTab.HIGHLIGHTS -> R.string.whats_new_dossier_highlights
                DossierTab.DETAILS -> R.string.whats_new_dossier_details
                DossierTab.MORE -> R.string.whats_new_dossier_more
            })
            Box(
                Modifier.testTag("whats_new_tab_" + view.tab.name.lowercase())
                    .clip(DossierTabShape).background(if (active) colors.selected else colors.inactive)
                    .border(if (active) 2.dp else 1.dp, if (active) colors.cyan else colors.metal, DossierTabShape)
                    .then(if (views.size > 1) Modifier.selectable(active, role = Role.Tab) { onSelect(view.tab) } else Modifier)
                    .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (active) Icon(painterResource(R.drawable.ic_check), null, tint = colors.selectedText, modifier = Modifier.size(14.dp))
                    Text(label, color = if (active) colors.selectedText else colors.inactiveText,
                        style = MaterialTheme.typography.labelMedium, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
internal fun DossierFrame(
    colors: DossierColors,
    intensity: Float,
    compact: Boolean,
    content: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxWidth().padding(bottom = 5.dp, end = 4.dp)) {
        // Two offset rear sheets within the measured frame.
        Box(Modifier.matchParentSize().padding(start = 5.dp, top = 5.dp)
            .background(colors.rear, coverShape).border(1.dp, colors.metal, coverShape))
        Box(Modifier.matchParentSize().padding(start = 2.dp, top = 2.dp, end = 2.dp, bottom = 2.dp)
            .background(colors.rear, coverShape).border(1.dp, colors.seam, coverShape))
        Box(Modifier.fillMaxWidth().padding(end = 5.dp, bottom = 5.dp)
            .clip(coverShape).background(colors.cover)
            .border(1.dp, colors.metal, coverShape).dossierCoverArt(colors, intensity)) {
            DossierBinding(colors, Modifier.align(Alignment.TopStart).padding(top = 90.dp)
                .width(if (compact) 20.dp else 27.dp).height(158.dp))
            Column(
                Modifier.fillMaxWidth().padding(start = if (compact) 25.dp else 32.dp, end = 13.dp,
                    top = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { content() }
        }
    }
}

@Composable
internal fun DossierHeader(
    version: String?,
    colors: DossierColors,
    compact: Boolean,
    onClose: (() -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.whats_new_title), color = colors.text,
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Box(Modifier.width(76.dp).height(2.dp).background(colors.accent))
            if (version != null) {
                val label = if (onClose != null) "v$version" else stringResource(R.string.whats_new_version_label, version)
                Text(label, color = colors.accent, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.rotate(-4f).border(1.dp, colors.accent, RoundedCornerShape(3.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp))
            }
        }
        if (!compact) DossierSeal(colors, Modifier.padding(top = 10.dp))
        if (onClose != null) {
            IconButton(onClick = onClose, modifier = Modifier.testTag("whats_new_dossier_x").size(48.dp)) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.whats_new_dossier_close), tint = colors.text)
            }
        }
    }
    if (compact) DossierSeal(colors)
}

@Composable
internal fun DossierEntryCard(
    entry: ReleaseEntry,
    colors: DossierColors,
    language: String,
    compact: Boolean,
    onDestination: (FeatureDestination) -> Unit,
    archive: Boolean = false,
) {
    val destination = entry.destination
    val badge = stringResource(when (entry.category) {
        ReleaseCategory.NEW -> R.string.whats_new_badge_new
        ReleaseCategory.IMPROVED -> R.string.whats_new_badge_improved
        ReleaseCategory.FIXED -> R.string.whats_new_fixed_label
    })
    Row(
        Modifier.fillMaxWidth().testTag("whats_new_entry_" + entry.id)
            .clip(entryShape).background(colors.card)
            .border(1.dp, if (destination != null) colors.controlOutline else colors.seam, entryShape)
            .then(if (destination != null) Modifier.clickable(role = Role.Button,
                onClickLabel = stringResource(R.string.whats_new_open_feature)) { onDestination(destination) } else Modifier)
            .heightIn(min = 48.dp).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
    ) {
        val artSize = if (compact) 40.dp else 56.dp
        if (archive && entry.category == ReleaseCategory.FIXED && destination == null) {
            Icon(painterResource(R.drawable.ic_settings), null, tint = colors.accent, modifier = Modifier.size(artSize))
        } else {
            DossierFeatureArt(destination, colors, Modifier.size(artSize))
        }
        Box(Modifier.size(width = 1.dp, height = 40.dp).background(colors.seam))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(entry.title.forLanguage(language), color = colors.text,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (!archive) {
                Text(badge, color = colors.accent, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.border(1.dp, colors.accent, RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp))
            }
            Text(entry.description.forLanguage(language), color = colors.secondary,
                style = MaterialTheme.typography.bodyMedium)
            if (archive && destination != null) {
                Text(stringResource(R.string.whats_new_open_feature), color = colors.accent,
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        if (destination != null) {
            Icon(painterResource(R.drawable.ic_arrow_forward), null, tint = colors.text, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun DossierFooter(colors: DossierColors, compact: Boolean, onDestination: (FeatureDestination) -> Unit, onClose: () -> Unit) {
    val all = stringResource(R.string.whats_new_view_all)
    val close = stringResource(R.string.whats_new_continue)
    val textStyle = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val required = with(density) {
            measurer.measure(all, style = textStyle).size.width.toDp() +
                measurer.measure(close, style = textStyle).size.width.toDp() + 54.dp * 2 + 8.dp
        }
        if (!compact && maxWidth >= required) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val allWidth = with(density) { measurer.measure(all, style = textStyle).size.width.toDp() + 54.dp }
                val closeWidth = with(density) { measurer.measure(close, style = textStyle).size.width.toDp() + 54.dp }
                DossierViewAll(colors, all, Modifier.weight(allWidth.value)) { onDestination(FeatureDestination.WHATS_NEW) }
                DossierContinue(colors, close, Modifier.weight(closeWidth.value), onClose)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DossierViewAll(colors, all, Modifier.fillMaxWidth()) { onDestination(FeatureDestination.WHATS_NEW) }
                DossierContinue(colors, close, Modifier.fillMaxWidth(), onClose)
            }
        }
    }
}

@Composable
private fun DossierViewAll(colors: DossierColors, label: String, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), shape = actionShape,
        border = BorderStroke(1.dp, colors.controlOutline),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.text)) {
        Icon(painterResource(R.drawable.ic_eye_check), null, tint = colors.text, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = colors.text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun DossierContinue(colors: DossierColors, label: String, modifier: Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier.heightIn(min = 48.dp).testTag("whats_new_close"),
        shape = actionShape,
        border = BorderStroke(1.dp, if (colors.cover.luminance() >= .5f) colors.ctaText else colors.cta),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = colors.cta, contentColor = colors.ctaText)) {
        Icon(painterResource(R.drawable.ic_book_page), null, tint = colors.ctaText, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = colors.ctaText, style = MaterialTheme.typography.labelLarge)
    }
}
