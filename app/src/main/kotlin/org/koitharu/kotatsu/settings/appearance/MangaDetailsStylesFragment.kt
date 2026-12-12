package org.koitharu.kotatsu.settings.appearance

import android.os.Bundle
import androidx.annotation.DrawableRes
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.dp
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.DetailsUiMode
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.details.ui.DetailsMaterialRole
import org.koitharu.kotatsu.details.ui.DetailsArtworkForeground
import org.koitharu.kotatsu.details.ui.artworkScrim
import org.koitharu.kotatsu.details.ui.artworkSaturation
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
	val centered = detailsLayoutIsCentered()
	val sampleDescription = stringResource(R.string.manga_details_style_sample_description)
	Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
		Surface(
			onClick = onOpen,
			modifier = Modifier.fillMaxWidth(),
			shape = MaterialTheme.shapes.large,
			color = MaterialTheme.colorScheme.surfaceContainer,
		) {
			Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
				StyleThumbnail(applied, Modifier.width(62.dp), centered)
				Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
					Text(stringResource(R.string.manga_details_styles), style = MaterialTheme.typography.titleMedium)
					Text(stringResource(applied.title), style = MaterialTheme.typography.bodyMedium)
					Text(stringResource(R.string.manga_details_styles_browse), style = MaterialTheme.typography.labelMedium,
						color = MaterialTheme.colorScheme.primary)
				}
			}
		}
		Surface(
			modifier = Modifier.fillMaxWidth(),
			shape = MaterialTheme.shapes.large,
			color = MaterialTheme.colorScheme.surface,
			contentColor = MaterialTheme.colorScheme.onSurface,
		) {
			Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				Text(stringResource(R.string.manga_details_style_current_preview), style = MaterialTheme.typography.titleSmall)
				MangaDetailsMaterialTheme(applied) {
					MangaDetailsVisualSample(
						centered = centered,
						modifier = Modifier.clearAndSetSemantics { contentDescription = sampleDescription },
						summaryOnly = true,
					)
				}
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
internal fun StyleGallery(applied: MangaDetailsVisualStyle, centered: Boolean, onPreview: (MangaDetailsVisualStyle) -> Unit) {
	val appliedLabel = stringResource(R.string.manga_details_style_applied)
	Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
		// Settings can be transparent over a wallpaper. Give the instruction a semantic
		// foreground/background pair instead of relying on the host's onBackground.
		Surface(
			modifier = Modifier.fillMaxWidth(),
			shape = MaterialTheme.shapes.medium,
			color = MaterialTheme.colorScheme.surface,
			contentColor = MaterialTheme.colorScheme.onSurface,
		) {
			Text(
				stringResource(R.string.manga_details_styles_instruction),
				modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
				style = MaterialTheme.typography.bodyMedium,
			)
		}
		BoxWithConstraints {
			val columns = if (maxWidth >= 330.dp && LocalDensity.current.fontScale < 1.25f) 2 else 1
			val cardWidth = if (columns == 2) (maxWidth - 12.dp) / 2 else maxWidth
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
						modifier = Modifier.width(cardWidth).semantics {
							if (isApplied) stateDescription = appliedLabel
						},
						shape = MaterialTheme.shapes.large,
						color = if (isApplied) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
					) {
						val styleTitle = stringResource(style.title)
						val styleName = styleTitle.substringBefore(" — ")
						val description = styleTitle.substringAfter(" — ", "")
							.ifEmpty { stringResource(R.string.manga_details_style_classic_description) }
						Box(Modifier.heightIn(min = 92.dp).padding(9.dp)) {
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.spacedBy(8.dp),
								verticalAlignment = Alignment.CenterVertically,
							) {
								StyleThumbnail(style, Modifier.width(50.dp), centered)
								Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
									Text(styleName, style = MaterialTheme.typography.titleSmall)
									Text(description, style = MaterialTheme.typography.bodySmall,
										color = MaterialTheme.colorScheme.onSurfaceVariant)
								}
							}
							if (isApplied) {
								Surface(
									modifier = Modifier.align(Alignment.TopStart).size(17.dp),
									shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer,
								) {
									Icon(painterResource(R.drawable.ic_check), null, Modifier.padding(2.dp),
										tint = MaterialTheme.colorScheme.onPrimaryContainer)
								}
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
		Surface(
			modifier = Modifier.fillMaxWidth(),
			shape = MaterialTheme.shapes.medium,
			color = MaterialTheme.colorScheme.surface,
			contentColor = MaterialTheme.colorScheme.onSurface,
		) {
			Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
				Text(stringResource(style.title), style = MaterialTheme.typography.headlineSmall)
				Text(sampleDescription, style = MaterialTheme.typography.bodySmall)
			}
		}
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
		// Scale the representative hero rather than the entire Details page. Keep the cover,
		// action and metadata surfaces recognizable at card size.
		Layout(
			modifier = modifier.aspectRatio(0.69f).clip(RoundedCornerShape(5.dp)).clearAndSetSemantics {}
				.background(MaterialTheme.colorScheme.background),
			content = { MangaDetailsVisualSample(centered = centered, summaryOnly = true) },
		) { children, bounds ->
			val sample = children.single().measure(Constraints.fixedWidth(264.dp.roundToPx()))
			val scale = minOf(bounds.maxWidth.toFloat() / sample.width, bounds.maxHeight.toFloat() / sample.height)
			layout(bounds.maxWidth, bounds.maxHeight) {
				sample.placeWithLayer(
					((bounds.maxWidth - sample.width * scale) / 2).toInt(),
					((bounds.maxHeight - sample.height * scale) / 2).toInt(),
				) {
					transformOrigin = TransformOrigin(0f, 0f)
					scaleX = scale
					scaleY = scale
				}
			}
		}
	}
}

@Composable
internal fun MangaDetailsVisualSample(centered: Boolean, modifier: Modifier = Modifier, summaryOnly: Boolean = false) {
	val material = LocalMangaDetailsMaterial.current
	val scheme = MaterialTheme.colorScheme
	Box(modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(scheme.background)) {
		// Like the live Details backdrop, the illustrative artwork belongs to the upper
		// viewport. Do not stretch it through every chapter or flatten the material finish.
		Box(Modifier.matchParentSize()) {
			Box(Modifier.fillMaxWidth().height(if (centered) 420.dp else 320.dp)) {
				SampleArtwork(Modifier.matchParentSize(), material?.artworkSaturation ?: 1f)
				Box(Modifier.matchParentSize().background(
					material?.artworkScrim() ?: Brush.verticalGradient(
						0f to scheme.background.copy(alpha = 0.76f), 0.50f to scheme.background,
					),
				))
			}
		}
		Box(Modifier.matchParentSize().detailsMaterialDecoration(material, hero = true))
		DetailsArtworkForeground {
			Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
				Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
					SampleIcons(R.drawable.ic_arrow_back)
					SampleIcons(R.drawable.ic_download, R.drawable.ic_share, R.drawable.ic_more_vert)
				}
				if (centered) {
					SampleCover(Modifier.size(77.dp, 105.dp).align(Alignment.CenterHorizontally))
					SampleTitle(true)
					SampleMetadata(centered = true)
				} else {
					Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
						SampleCover(Modifier.size(84.dp, 116.dp))
						Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
							SampleTitle(false)
							SampleMetadata()
						}
					}
				}
				Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
					DetailsMaterialSurface(Modifier.weight(1f), MaterialTheme.shapes.medium,
						color = scheme.surfaceContainerHigh, role = DetailsMaterialRole.CONTROL) {
						SampleIconText(R.drawable.ic_heart_outline, stringResource(R.string.manga_details_style_sample_favourite))
					}
					Surface(
						modifier = Modifier.weight(1f),
						shape = material?.shape(MaterialTheme.shapes.medium) ?: MaterialTheme.shapes.medium,
						color = scheme.primary, contentColor = scheme.onPrimary,
					) {
						Box(Modifier.detailsMaterialDecoration(material, role = DetailsMaterialRole.CONTROL)) {
							SampleIconText(R.drawable.ic_play, stringResource(R.string.read))
						}
					}
				}
				DetailsMaterialSurface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium,
					color = scheme.surfaceContainerHigh, role = DetailsMaterialRole.METADATA) {
					SampleIconText(R.drawable.ic_book_page, stringResource(R.string.manga_details_style_sample_stats))
				}
				if (!summaryOnly) {
					SamplePanel(stringResource(R.string.description), stringResource(R.string.manga_details_style_sample_story))
					SamplePanel(stringResource(R.string.genres), stringResource(R.string.manga_details_style_sample_genres))
					Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
						Text(stringResource(R.string.chapters), style = MaterialTheme.typography.titleSmall)
						Text(stringResource(R.string.manage), style = MaterialTheme.typography.labelMedium)
					}
					SampleIcons(R.drawable.ic_filter_funnel, R.drawable.ic_sort, R.drawable.ic_book_page, R.drawable.ic_more_vert)
					DetailsMaterialSurface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium,
						color = scheme.surfaceContainerHigh, role = DetailsMaterialRole.RANGE) {
						SampleIconText(R.drawable.ic_expand_more, stringResource(R.string.manga_details_style_sample_range))
					}
					for (chapter in 1..2) {
						DetailsMaterialSurface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium,
							color = scheme.surfaceContainerHigh, role = DetailsMaterialRole.CHAPTER) {
							Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(7.dp),
								verticalAlignment = Alignment.CenterVertically) {
								Text(stringResource(R.string.manga_details_style_sample_chapter, chapter),
									Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
								Icon(painterResource(R.drawable.ic_download), null, Modifier.size(14.dp))
							}
						}
					}
				}
			}
		}
	}
}

@Composable
private fun SampleTitle(centered: Boolean) {
	Column(Modifier.fillMaxWidth(), horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
		Text(stringResource(R.string.manga_details_style_sample_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
		Text(stringResource(R.string.manga_details_style_sample_author), style = MaterialTheme.typography.labelMedium)
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SampleMetadata(centered: Boolean = false) {
	FlowRow(
		Modifier.fillMaxWidth(),
		horizontalArrangement = Arrangement.spacedBy(5.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
		verticalArrangement = Arrangement.spacedBy(5.dp),
	) {
		SamplePanel(stringResource(R.string.details_source), "…", role = DetailsMaterialRole.METADATA)
		SamplePanel(stringResource(R.string.status), stringResource(R.string.manga_details_style_sample_status), role = DetailsMaterialRole.METADATA)
	}
}

@Composable
private fun SamplePanel(title: String, text: String, role: DetailsMaterialRole = DetailsMaterialRole.PANEL) {
	DetailsMaterialSurface(
		modifier = if (role == DetailsMaterialRole.METADATA) Modifier else Modifier.fillMaxWidth(),
		shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh, role = role,
	) {
		Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
			Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
			Text(text, style = MaterialTheme.typography.bodySmall)
		}
	}
}

@Composable
private fun SampleIcons(@DrawableRes vararg icons: Int) {
	DetailsMaterialSurface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh,
		role = DetailsMaterialRole.CONTROL) {
		Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
			for (icon in icons) Icon(painterResource(icon), null, Modifier.size(14.dp))
		}
	}
}

@Composable
private fun SampleIconText(@DrawableRes icon: Int, text: String) {
	Row(Modifier.fillMaxWidth().padding(7.dp), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
		verticalAlignment = Alignment.CenterVertically) {
		Icon(painterResource(icon), null, Modifier.size(14.dp))
		Text(text, style = MaterialTheme.typography.labelMedium)
	}
}

@Composable
private fun SampleCover(modifier: Modifier) {
	DetailsMaterialSurface(modifier, RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant,
		role = DetailsMaterialRole.COVER) {
		SampleArtwork(Modifier.fillMaxSize())
	}
}

/** App-owned illustrative landscape. No loader or production action participates in rendering. */
@Composable
internal fun SampleArtwork(modifier: Modifier, saturation: Float = 1f) {
	Canvas(modifier) {
		val w = size.width
		val h = size.height
		fun shade(color: Color): Color {
			val gray = color.red * 0.213f + color.green * 0.715f + color.blue * 0.072f
			return lerp(Color(gray, gray, gray, alpha = color.alpha), color, saturation)
		}
		drawRect(Brush.verticalGradient(
			0f to shade(Color(0xFF243353)),
			0.46f to shade(Color(0xFF8C588B)),
			0.78f to shade(Color(0xFFF2AD85)),
			1f to shade(Color(0xFFEBB08A)),
		))
		val unit = w.coerceAtMost(h)
		val moon = Offset(w * 0.67f, h * 0.27f)
		drawCircle(shade(Color(0x30FFE1AF)), radius = unit * 0.25f, center = moon)
		drawCircle(shade(Color(0xFFFFE1AF)), radius = unit * 0.17f, center = moon)
		for (star in listOf(Offset(0.18f, 0.15f), Offset(0.34f, 0.24f), Offset(0.88f, 0.12f), Offset(0.08f, 0.36f))) {
			drawCircle(shade(Color(0xFFFFE7C7)), radius = unit * 0.009f, center = Offset(w * star.x, h * star.y))
		}
		drawPath(Path().apply {
			moveTo(0f, h * 0.66f)
			lineTo(w * 0.27f, h * 0.42f)
			lineTo(w * 0.49f, h * 0.64f)
			lineTo(w * 0.74f, h * 0.49f)
			lineTo(w, h * 0.70f)
			lineTo(w, h)
			lineTo(0f, h)
			close()
		}, shade(Color(0xFF605578)))
		drawPath(Path().apply {
			moveTo(0f, h * 0.76f)
			quadraticBezierTo(w * 0.28f, h * 0.58f, w * 0.54f, h * 0.76f)
			quadraticBezierTo(w * 0.77f, h * 0.60f, w, h * 0.78f)
			lineTo(w, h)
			lineTo(0f, h)
			close()
		}, shade(Color(0xFF393D61)))
		val observatory = shade(Color(0xFF222B4B))
		drawRect(observatory, Offset(w * 0.46f, h * 0.65f), Size(w * 0.34f, h * 0.22f))
		drawOval(observatory, Offset(w * 0.43f, h * 0.54f), Size(w * 0.40f, h * 0.22f))
		drawRect(shade(Color(0xFF514565)), Offset(w * 0.43f, h * 0.68f), Size(w * 0.40f, h * 0.025f))
		for (x in listOf(0.51f, 0.63f, 0.75f)) {
			drawRect(shade(Color(0xFFFFD39B)), Offset(w * x, h * 0.75f), Size(w * 0.035f, h * 0.065f))
		}
		drawPath(Path().apply {
			moveTo(w * 0.63f, h * 0.87f)
			lineTo(w * 0.69f, h * 0.87f)
			lineTo(w * 0.88f, h)
			lineTo(w * 0.35f, h)
			close()
		}, shade(Color(0xFF736284)))
	}
}
