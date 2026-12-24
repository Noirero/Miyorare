package org.koitharu.kotatsu.settings.appearance

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.preference.PreferenceManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.roundToInt
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.*
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.SurfaceTokens
import org.koitharu.kotatsu.core.ui.isPrivateFavouritesHost
import org.koitharu.kotatsu.core.ui.material
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.readSurfaceStyles
import org.koitharu.kotatsu.core.ui.styledSurface
import org.koitharu.kotatsu.core.ui.surfaceTokens
import org.koitharu.kotatsu.core.ui.util.ActivityRecreationHandle
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme

@AndroidEntryPoint
class SurfaceStylesFragment : BaseComposeSettingsFragment(R.string.surface_style_title) {
	@Inject lateinit var recreation: ActivityRecreationHandle

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) =
		ComposeView(requireContext()).apply {
			id = R.id.appearance_settings_content
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				MiyorareSettingsTheme("appearance") {
					if (!context.isPrivateFavouritesHost()) {
						var initial by rememberSaveable { mutableStateOf(context.readSurfaceStyles().encode()) }
						val tokens = remember { context.miyorareViewPaletteFromPreferences()?.surfaceTokens() }
						SurfaceEditor(initial, tokens) { updated ->
							if (initial != context.readSurfaceStyles().encode()) false else {
								PreferenceManager.getDefaultSharedPreferences(context).edit()
									.putString(SurfaceStyles.KEY, updated.encode()).apply()
								initial = updated.encode()
								recreation.recreateMatching { activity ->
									(activity as? BaseActivity<*>)?.supportsSurfaceStyles() == true
								}
								true
							}
						}
					}
				}
			}
		}
}

private val SurfaceStyle.label get() = when (this) {
	SurfaceStyle.DEFAULT -> R.string.surface_style_default
	SurfaceStyle.LIQUID -> R.string.surface_style_liquid
	SurfaceStyle.CALM -> R.string.surface_style_calm
	SurfaceStyle.LUMINOUS -> R.string.surface_style_luminous
	SurfaceStyle.ACRYLIC -> R.string.surface_style_acrylic
	SurfaceStyle.SOFT -> R.string.surface_style_soft
	SurfaceStyle.RAISED -> R.string.surface_style_raised
}

private val SurfacePart?.label get() = when (this) {
	null -> R.string.surface_style_main
	SurfacePart.NAVIGATION -> R.string.surface_style_navigation
	SurfacePart.SEARCH -> R.string.surface_style_search
	SurfacePart.CATEGORIES -> R.string.surface_style_categories
	SurfacePart.PANELS -> R.string.surface_style_panels
}

private val SurfacePreset.label get() = when (this) {
	SurfacePreset.FULL -> R.string.surface_style_preset_full
	SurfacePreset.LIGHT -> R.string.surface_style_preset_light
	SurfacePreset.NAVIGATION -> R.string.surface_style_preset_navigation
	SurfacePreset.DEFAULT -> R.string.surface_style_default
}

@Composable
internal fun SurfaceEditor(initial: String, tokens: SurfaceTokens?, apply: (SurfaceStyles) -> Boolean) {
	val host = LocalView.current
	if (tokens == null) {
		Text(stringResource(R.string.surface_style_classic), Modifier.padding(24.dp))
		return
	}
	var encoded by rememberSaveable { mutableStateOf(initial) }
	val draft = remember(encoded) { SurfaceStyles.parse(encoded) ?: SurfaceStyles() }
	var target by rememberSaveable { mutableStateOf<SurfacePart?>(null) }
	val part = target
	val choice = draft.resolve(part)
	var picker by rememberSaveable { mutableStateOf<Int?>(null) }
	var conflict by rememberSaveable { mutableStateOf(false) }
	val colors = MaterialTheme.colorScheme
	fun update(next: SurfaceStyles) { encoded = next.encode() }
	val locked = part != null && part in draft.locked
	val follows = part != null && part !in draft.overrides

	Box(Modifier.fillMaxSize().imePadding().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
		Column(
			Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
			verticalArrangement = Arrangement.spacedBy(12.dp),
		) {
			Text(stringResource(R.string.surface_style_preview), style = MaterialTheme.typography.titleMedium)
			// Synthetic controls only. No categories, titles, covers, or library queries in previews.
			Column(
				Modifier.fillMaxWidth().background(
					Brush.linearGradient(listOf(colors.primaryContainer, colors.tertiaryContainer, colors.secondary)),
					RoundedCornerShape(24.dp),
				).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
			) {
				for (section in listOf(SurfacePart.SEARCH, SurfacePart.CATEGORIES, SurfacePart.PANELS, SurfacePart.NAVIGATION)) {
					val resolved = draft.resolve(section)
					val preview = draft.material(section, tokens, true, false,
						android.os.Build.VERSION.SDK_INT >= 31, solid = section == SurfacePart.PANELS)
					Crossfade(preview, animationSpec = tween(if (draft.reduceMotion) 0 else 150), label = "surface") { finish ->
						val label = stringResource(section.label)
						val caption = stringResource(resolved.style.label)
						val shape = RoundedCornerShape(18.dp)
						Row(
							Modifier.fillMaxWidth().heightIn(min = 48.dp)
								.then(if (finish == null) Modifier.background(colors.surfaceContainer, shape)
									else Modifier.styledSurface(finish, 18.dp, host, preview = true))
								.selectable(part == section, role = Role.RadioButton) { target = section }
								.padding(horizontal = 12.dp, vertical = 8.dp),
							verticalAlignment = Alignment.CenterVertically,
						) {
							Text(label, Modifier.weight(1f), color = finish?.let { Color(it.ink) } ?: colors.onSurface)
							Text(resolved.style.symbol,
								Modifier.background(finish?.let { Color(it.selection) } ?: colors.primary, shape)
									.padding(horizontal = 12.dp, vertical = 6.dp)
									.semantics { contentDescription = caption },
								color = finish?.let { Color(it.selectedInk) } ?: colors.onPrimary)
						}
					}
				}
			}
			Action(R.string.surface_style_custom, stringResource(part.label)) { picker = R.string.surface_style_custom }
			val currentStyle = choice.style.symbol + "  " + stringResource(choice.style.label)
			Action(R.string.surface_style_choose,
				if (follows) stringResource(R.string.surface_style_follow) + " · " + currentStyle else currentStyle, !locked) {
				picker = R.string.surface_style_choose
			}
			if (part != null) {
				Toggle(R.string.surface_style_lock, locked) { update(draft.lock(part, it)) }
				TextButton(enabled = !locked && part in draft.overrides, onClick = { update(draft.follow(part)) }) {
					Text(stringResource(R.string.surface_style_follow))
				}
			}
			if (choice.style == SurfaceStyle.DEFAULT) {
				Text(stringResource(R.string.surface_style_existing))
			} else {
				val effect = stringResource(R.string.surface_style_effect)
				Text("$effect · ${choice.strength}%")
				Slider(
					value = choice.strength.toFloat(), valueRange = 0f..100f, enabled = !locked,
					onValueChange = { update(draft.choose(part, choice.copy(strength = it.roundToInt()))) },
					modifier = Modifier.semantics {
						contentDescription = effect
						stateDescription = "${choice.strength}%"
					},
				)
			}
			Action(R.string.surface_style_presets) { picker = R.string.surface_style_presets }
			Action(R.string.surface_style_copy, enabled = SurfacePart.entries.any { it != part && it !in draft.locked }) {
				picker = R.string.surface_style_copy
			}
			Toggle(R.string.surface_style_economy, draft.economy, R.string.surface_style_economy_detail) {
				update(draft.copy(economy = it))
			}
			Toggle(R.string.surface_style_motion, draft.reduceMotion, R.string.surface_style_motion_detail) {
				update(draft.copy(reduceMotion = it))
			}
			if (draft.mixed) Text(stringResource(R.string.surface_style_mixed))
			if (!draft.economy && SurfacePart.entries.any { draft.resolve(it).strength > 75 }) {
				Text(stringResource(R.string.surface_style_heavy))
			}
			if (conflict) Text(stringResource(R.string.surface_style_changed), color = colors.error)
			Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = initial != encoded && !conflict,
				onClick = { conflict = !apply(draft) }) { Text(stringResource(R.string.surface_style_apply)) }
			if (part != null) TextButton(onClick = { update(draft.follow(part)) }) {
				Text(stringResource(R.string.surface_style_reset_part))
			}
			TextButton(onClick = { update(SurfaceStyles()); target = null }) {
				Text(stringResource(R.string.surface_style_reset))
			}
		}
	}

	picker?.let { title ->
		AlertDialog(
			onDismissRequest = { picker = null },
			title = { Text(stringResource(title), style = MaterialTheme.typography.titleMedium) },
			text = {
				Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
					when (title) {
						R.string.surface_style_choose -> for (style in SurfaceStyle.entries) {
							Option(style.symbol + "  " + stringResource(style.label), style == choice.style) {
								update(draft.choose(part, choice.copy(style = style)))
								picker = null
							}
						}
						R.string.surface_style_custom -> for (section in listOf(null) + SurfacePart.entries) {
							Option(stringResource(section.label), section == part) { target = section; picker = null }
						}
						R.string.surface_style_presets -> for (preset in SurfacePreset.entries) {
							Action(preset.label) { update(draft.preset(preset)); target = null; picker = null }
						}
						R.string.surface_style_copy -> for (section in SurfacePart.entries) {
							if (section != part) Action(section.label, enabled = section !in draft.locked) {
								update(draft.choose(section, choice))
								picker = null
							}
						}
					}
				}
			},
			confirmButton = { TextButton(onClick = { picker = null }) { Text(stringResource(R.string.surface_style_close)) } },
		)
	}
}

@Composable
private fun Option(label: String, checked: Boolean, onSelect: () -> Unit) {
	Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(checked, role = Role.RadioButton, onClick = onSelect),
		verticalAlignment = Alignment.CenterVertically) {
		RadioButton(checked, onClick = null)
		Text(label, Modifier.padding(start = 12.dp))
	}
}

@Composable
private fun Action(title: Int, summary: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
	OutlinedButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) {
		Column(Modifier.fillMaxWidth()) {
			Text(stringResource(title))
			if (summary != null) Text(summary, style = MaterialTheme.typography.bodyLarge)
		}
	}
}

@Composable
private fun Toggle(title: Int, checked: Boolean, detail: Int? = null, change: (Boolean) -> Unit) {
	Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = change),
		verticalAlignment = Alignment.CenterVertically) {
		Column(Modifier.weight(1f).padding(end = 12.dp)) {
			Text(stringResource(title))
			if (detail != null) Text(stringResource(detail), style = MaterialTheme.typography.bodySmall)
		}
		Switch(checked, onCheckedChange = null)
	}
}
