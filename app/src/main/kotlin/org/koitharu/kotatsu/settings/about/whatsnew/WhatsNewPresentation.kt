package org.koitharu.kotatsu.settings.about.whatsnew

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R

/** Full archive: one scroll owner, all entries in catalog category order, no acknowledgement. */
@Composable
internal fun ReleaseHighlightsContent(
    highlights: ReleaseHighlights?,
    loaded: Boolean,
    viewportPadding: PaddingValues,
    onDestination: (FeatureDestination) -> Unit,
    onChangelog: () -> Unit,
    historyVersions: List<String> = emptyList(),
    selectedVersion: String? = null,
    onSelectVersion: (String) -> Unit = {},
    nonstable: Boolean = false,
    onOlderReleases: (() -> Unit)? = null,
) {
    val colors = rememberDossierColors()
    val intensity = dossierIntensity()
    val language = LocalConfiguration.current.locales[0].language
    val fontScale = LocalDensity.current.fontScale
    Box(
        Modifier.fillMaxSize().background(colors.cover)
            .nestedScroll(rememberNestedScrollInteropConnection()).padding(viewportPadding),
        contentAlignment = Alignment.TopCenter,
    ) {
        BoxWithConstraints(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            val compact = maxWidth < 360.dp || fontScale >= 1.3f
            Column(
                Modifier.fillMaxSize().testTag("whats_new_archive")
                    .verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 12.dp),
            ) {
                ArchiveIdentity(colors)
                DossierFrame(colors, intensity, compact) {
                    DossierHeader(highlights?.version ?: selectedVersion, colors, compact)
                    if (nonstable) {
                        Text(stringResource(R.string.whats_new_nonstable_notice), color = colors.text,
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                    if (historyVersions.size > 1) {
                        var expanded by remember { mutableStateOf(false) }
                        Box(Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = { expanded = true },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("whats_new_history_picker")) {
                                Text(stringResource(R.string.whats_new_history_version, selectedVersion.orEmpty()))
                            }
                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                historyVersions.forEach { version ->
                                    DropdownMenuItem(text = { Text(version) }, onClick = {
                                        expanded = false
                                        onSelectVersion(version)
                                    }, modifier = Modifier.testTag("whats_new_history_" + version))
                                }
                            }
                        }
                    }
                    when {
                        !loaded -> CircularProgressIndicator(color = colors.accent)
                        highlights == null -> Text(
                            stringResource(R.string.whats_new_no_content), color = colors.text,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        else -> {
                            if (highlights.fixture) {
                                Text(stringResource(R.string.whats_new_fixture_notice), color = colors.text,
                                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.testTag("whats_new_archive_fixture"))
                            }
                            Text(highlights.summary.forLanguage(language), color = colors.secondary,
                                style = MaterialTheme.typography.bodyMedium)
                            for (category in ReleaseCategory.entries) {
                                val entries = highlights.entries.filter { it.category == category }
                                if (entries.isEmpty()) continue
                                ArchiveSection(category, colors)
                                entries.forEach { entry ->
                                    DossierEntryCard(entry, colors, language, compact, onDestination, archive = true)
                                }
                            }
                        }
                    }
                    if (onOlderReleases != null) {
                        OutlinedButton(onClick = onOlderReleases,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("whats_new_older_releases")) {
                            Text(stringResource(R.string.whats_new_older_releases))
                        }
                    }
                    OutlinedButton(
                        onClick = onChangelog,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("whats_new_archive_changelog"),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, colors.controlOutline),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
                    ) {
                        Icon(painterResource(R.drawable.ic_book_page), null, modifier = Modifier.size(20.dp))
                        Text(stringResource(R.string.changelog), modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                        Icon(painterResource(R.drawable.ic_arrow_forward), null, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveIdentity(colors: DossierColors) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.matchParentSize().padding(start = 22.dp, end = 14.dp, top = 12.dp)
            .background(colors.rear, DossierTabShape).border(1.dp, colors.metal, DossierTabShape))
        Row(
            Modifier.widthIn(max = 280.dp).fillMaxWidth(.85f).clip(DossierTabShape)
                .background(colors.inactive).border(1.dp, colors.accent, DossierTabShape)
                .heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_folder_file), null, tint = colors.inactiveText, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text("Miyorare", color = colors.inactiveText, style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.whats_new_dossier_identity), color = colors.inactiveText,
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ArchiveSection(category: ReleaseCategory, colors: DossierColors) {
    val label = stringResource(when (category) {
        ReleaseCategory.NEW -> R.string.whats_new_badge_new
        ReleaseCategory.IMPROVED -> R.string.whats_new_badge_improved
        ReleaseCategory.FIXED -> R.string.whats_new_fixed_label
    })
    Row(
        Modifier.fillMaxWidth().testTag("whats_new_archive_section_" + category.name.lowercase()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, color = colors.accent, style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f, fill = false).semantics { heading() }
                .border(1.dp, colors.accent, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
        Box(Modifier.weight(.35f).height(1.dp).background(colors.accent))
    }
}

@Composable
internal fun WhatsNewPopup(
    highlights: ReleaseHighlights,
    onDestination: (FeatureDestination) -> Unit,
    onClose: () -> Unit,
) {
    WhatsNewDossier(highlights, onDestination, onClose)
}
