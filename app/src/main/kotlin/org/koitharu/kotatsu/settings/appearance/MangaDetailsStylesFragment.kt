package org.koitharu.kotatsu.settings.appearance

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.DetailsUiMode
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.details.ui.DetailsMaterialRole
import org.koitharu.kotatsu.details.ui.DetailsMaterialSurface
import org.koitharu.kotatsu.details.ui.LocalMangaDetailsMaterial
import org.koitharu.kotatsu.details.ui.MangaDetailsMaterialTheme
import org.koitharu.kotatsu.details.ui.detailsMaterialDecoration
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import org.koitharu.kotatsu.settings.compose.MiyorareThemePreview
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.rememberStringPref
import javax.inject.Inject

@AndroidEntryPoint
class MangaDetailsStylesFragment : BaseComposeSettingsFragment(R.string.manga_details_styles) {

	@Inject lateinit var settings: AppSettings

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View = ComposeView(requireContext()).apply {
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		setContent {
			MiyorareSettingsTheme("appearance") {
				MangaDetailsStylesScreen(settings)
			}
		}
	}
}

@Composable
internal fun MangaDetailsStyleEntry(settings: AppSettings, onOpen: () -> Unit) {
	val choices = remember(settings) { settings.observeMangaDetailsVisualStyle() }
	val applied by choices.collectAsState(MangaDetailsVisualStyle.CLASSIC)
	Surface(
		onClick = onOpen,
		modifier = Modifier.fillMaxWidth(),
		shape = MaterialTheme.shapes.large,
		color = MaterialTheme.colorScheme.surfaceContainer,
	) {
		Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
			StyleThumbnail(applied, Modifier.width(92.dp), detailsLayoutIsCentered())
			Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
				Text(stringResource(R.string.manga_details_styles), style = MaterialTheme.typography.titleMedium)
				Text(stringResource(applied.title), style = MaterialTheme.typography.bodyMedium)
				Text(stringResource(R.string.manga_details_styles_browse), style = MaterialTheme.typography.labelMedium,
					color = MaterialTheme.colorScheme.primary)
			}
		}
	}
}

@Composable
private fun MangaDetailsStylesScreen(settings: AppSettings) {
	val choices = remember(settings) { settings.observeMangaDetailsVisualStyle() }
	val applied by choices.collectAsState(MangaDetailsVisualStyle.CLASSIC)
	val centered = detailsLayoutIsCentered()
	var draftId by rememberSaveable { mutableStateOf<String?>(null) }
	var previewDark by rememberSaveable { mutableStateOf<Boolean?>(null) }
	var saving by remember { mutableStateOf(false) }
	var saveFailed by remember { mutableStateOf(false) }
	val scope = rememberCoroutineScope()
	val hostDark = androidx.compose.foundation.isSystemInDarkTheme()

	fun closePreview() {
		if (saving) return
		draftId = null
		previewDark = null
		saveFailed = false
	}

	BackHandler(enabled = draftId != null) { closePreview() }
	val draft = draftId?.let { MangaDetailsVisualStyle.fromStoredValue(it) }
	SettingsScaffold {
		if (draft == null) {
			item {
				StyleGallery(applied, centered) { selected ->
					draftId = selected.id
					previewDark = null
					saveFailed = false
				}
			}
		} else {
			item {
				val dark = previewDark ?: hostDark
				StylePreview(
					style = draft,
					dark = dark,
					centered = centered,
					saving = saving,
					saveFailed = saveFailed,
					onModeChange = { previewDark = it },
					onBack = ::closePreview,
					onApply = {
						if (!saving) {
							saving = true
							scope.launch {
								try {
									saveFailed = !settings.saveMangaDetailsVisualStyle(draft)
								} finally {
									saving = false
								}
								if (!saveFailed) closePreview()
							}
						}
					},
				)
			}
		}
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StyleGallery(applied: MangaDetailsVisualStyle, centered: Boolean, onPreview: (MangaDetailsVisualStyle) -> Unit) {
	val appliedLabel = stringResource(R.string.manga_details_style_applied)
	Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
		Text(stringResource(R.string.manga_details_styles_instruction), style = MaterialTheme.typography.bodyMedium)
		BoxWithConstraints {
			val columns = if (maxWidth >= 360.dp && LocalDensity.current.fontScale < 1.35f) 2 else 1
			FlowRow(
				modifier = Modifier.fillMaxWidth(),
				maxItemsInEachRow = columns,
				horizontalArrangement = Arrangement.spacedBy(12.dp),
				verticalArrangement = Arrangement.spacedBy(12.dp),
			) {
				for (style in MangaDetailsVisualStyle.entries) {
					val isApplied = style == applied
					Surface(
						onClick = { onPreview(style) },
						modifier = Modifier.weight(1f).semantics {
							if (isApplied) stateDescription = appliedLabel
						},
						shape = MaterialTheme.shapes.large,
						color = if (isApplied) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
					) {
						Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
							StyleThumbnail(style, Modifier.fillMaxWidth(), centered)
							Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
								Text(stringResource(style.title), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
								if (isApplied) Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(20.dp))
							}
						}
					}
				}
			}
		}
	}
}

@Composable
private fun StylePreview(
	style: MangaDetailsVisualStyle,
	dark: Boolean,
	centered: Boolean,
	saving: Boolean,
	saveFailed: Boolean,
	onModeChange: (Boolean) -> Unit,
	onBack: () -> Unit,
	onApply: () -> Unit,
) {
	val sampleDescription = stringResource(R.string.manga_details_style_sample_description)
	Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
		TextButton(onClick = onBack, enabled = !saving) { Text(stringResource(R.string.back)) }
		Text(stringResource(style.title), style = MaterialTheme.typography.headlineSmall)
		Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
			FilterChip(selected = dark, onClick = { onModeChange(true) }, enabled = !saving,
				label = { Text(stringResource(R.string.manga_details_style_dark)) })
			FilterChip(selected = !dark, onClick = { onModeChange(false) }, enabled = !saving,
				label = { Text(stringResource(R.string.manga_details_style_light)) })
		}
		MiyorareThemePreview(dark) {
			MangaDetailsMaterialTheme(style) {
				MangaDetailsVisualSample(centered, Modifier.clearAndSetSemantics { contentDescription = sampleDescription })
			}
		}
		if (saveFailed) {
			Text(
				stringResource(R.string.manga_details_style_save_error),
				modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
				color = MaterialTheme.colorScheme.error,
			)
		}
		Button(onClick = onApply, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp), enabled = !saving) {
			Text(stringResource(if (saving) R.string.manga_details_style_saving else R.string.manga_details_style_use))
		}
	}
}

@Composable
private fun detailsLayoutIsCentered(): Boolean {
	val layout by rememberStringPref(AppSettings.KEY_DETAILS_UI, DetailsUiMode.COMPACT.name)
	return layout == DetailsUiMode.EXPRESSIVE.name
}

@Composable
private fun StyleThumbnail(style: MangaDetailsVisualStyle, modifier: Modifier, centered: Boolean) {
	MangaDetailsMaterialTheme(style) {
		val material = LocalMangaDetailsMaterial.current
		val scheme = MaterialTheme.colorScheme
		Column(
			modifier.aspectRatio(1.85f).clip(MaterialTheme.shapes.medium).clearAndSetSemantics {}
				.background(scheme.background).detailsMaterialDecoration(material, hero = true).padding(4.dp),
			verticalArrangement = Arrangement.spacedBy(2.dp),
		) {
			if (centered) {
				Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
					verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
					SampleCover(Modifier.size(width = 12.dp, height = 15.dp))
					SampleLine(Modifier.fillMaxWidth(0.52f))
				}
			} else {
				Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
					SampleCover(Modifier.size(width = 16.dp, height = 20.dp))
					Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
						SampleLine(Modifier.fillMaxWidth(0.8f))
						SampleLine(Modifier.fillMaxWidth(0.55f))
					}
				}
			}
			Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(scheme.primary))
			repeat(2) {
				DetailsMaterialSurface(
					modifier = Modifier.fillMaxWidth().height(4.dp), shape = MaterialTheme.shapes.small,
					color = scheme.surfaceContainerHigh, role = DetailsMaterialRole.CHAPTER,
				) {}
			}
		}
	}
}

@Composable
private fun SampleLine(modifier: Modifier) {
	Box(modifier.height(3.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onSurfaceVariant))
}

@Composable
internal fun MangaDetailsVisualSample(centered: Boolean, modifier: Modifier = Modifier) {
	val material = LocalMangaDetailsMaterial.current
	val scheme = MaterialTheme.colorScheme
	Column(
		modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(scheme.background)
			.detailsMaterialDecoration(material, hero = true).padding(14.dp),
		verticalArrangement = Arrangement.spacedBy(10.dp),
	) {
		if (centered) {
			SampleCover(Modifier.size(width = 78.dp, height = 110.dp).align(Alignment.CenterHorizontally))
			Text(stringResource(R.string.manga_details_style_sample_title), style = MaterialTheme.typography.titleMedium,
				modifier = Modifier.align(Alignment.CenterHorizontally))
		} else {
			Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
				SampleCover(Modifier.size(width = 67.dp, height = 94.dp))
				Text(stringResource(R.string.manga_details_style_sample_title), style = MaterialTheme.typography.titleMedium,
					modifier = Modifier.weight(1f))
			}
		}
		Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
			SamplePanel(stringResource(R.string.details_source), "…", Modifier.weight(1f))
			SamplePanel(stringResource(R.string.status), stringResource(R.string.manga_details_style_sample_status), Modifier.weight(1f))
		}
		Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
			DetailsMaterialSurface(
				modifier = Modifier.weight(1f), role = DetailsMaterialRole.CONTROL,
				shape = MaterialTheme.shapes.medium, color = scheme.surfaceContainerHigh,
			) {
				Box(Modifier.fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) {
					Text(stringResource(R.string.manga_details_style_sample_favourite), style = MaterialTheme.typography.labelLarge)
				}
			}
			Surface(
				modifier = Modifier.weight(1f),
				shape = material?.shape(MaterialTheme.shapes.medium) ?: MaterialTheme.shapes.medium,
				color = scheme.primary, contentColor = scheme.onPrimary,
			) {
				Box(Modifier.fillMaxWidth().detailsMaterialDecoration(material).padding(10.dp), contentAlignment = Alignment.Center) {
					Text(stringResource(R.string.read), style = MaterialTheme.typography.labelLarge)
				}
			}
		}
		SamplePanel(stringResource(R.string.description), stringResource(R.string.manga_details_style_sample_story))
		SamplePanel(stringResource(R.string.genres), stringResource(R.string.manga_details_style_sample_genres))
		Text(stringResource(R.string.chapters), style = MaterialTheme.typography.titleSmall)
		for (chapter in 1..2) {
			DetailsMaterialSurface(
				modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
				color = scheme.surfaceContainerHigh, role = DetailsMaterialRole.CHAPTER,
			) {
				Text(stringResource(R.string.manga_details_style_sample_chapter, chapter), Modifier.padding(10.dp),
					style = MaterialTheme.typography.bodyMedium)
			}
		}
	}
}

@Composable
private fun SamplePanel(title: String, text: String, modifier: Modifier = Modifier) {
	DetailsMaterialSurface(
		modifier = modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
		color = MaterialTheme.colorScheme.surfaceContainerHigh,
	) {
		Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
			Text(title, style = MaterialTheme.typography.titleSmall)
			Text(text, style = MaterialTheme.typography.bodySmall)
		}
	}
}

/** App-owned geometric artwork with no image loader, request or reader action. */
@Composable
private fun SampleCover(modifier: Modifier) {
	Canvas(modifier.clip(RoundedCornerShape(6.dp))) {
		drawRect(Brush.linearGradient(listOf(Color(0xFF28365D), Color(0xFF9D5276), Color(0xFFF3B382))))
		drawCircle(Color(0xFFFFDFB0), radius = size.width * 0.23f, center = Offset(size.width * 0.66f, size.height * 0.30f))
		drawLine(Color(0xFF21334C), Offset.Zero.copy(y = size.height), Offset(size.width, size.height * 0.55f), size.width * 0.38f)
	}
}
