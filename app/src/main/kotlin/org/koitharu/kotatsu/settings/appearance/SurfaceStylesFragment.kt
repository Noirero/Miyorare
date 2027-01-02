package org.koitharu.kotatsu.settings.appearance

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.preference.PreferenceManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.*
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.SurfaceTokens
import org.koitharu.kotatsu.core.ui.isPrivateFavouritesHost
import org.koitharu.kotatsu.core.ui.luma
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.readSurfaceStyles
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

internal val SurfaceStyle.label get() = when (this) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SurfaceEditor(initial: String, tokens: SurfaceTokens?, apply: (SurfaceStyles) -> Boolean) {
	if (tokens == null) {
		Text(stringResource(R.string.surface_style_classic), Modifier.padding(24.dp))
		return
	}
	var encoded by rememberSaveable { mutableStateOf(initial) }
	val draft = remember(encoded) { SurfaceStyles.parse(encoded) ?: SurfaceStyles() }
	var target by rememberSaveable { mutableStateOf<SurfacePart?>(null) }
	val part = target
	val choice = draft.resolve(part)
	var copying by rememberSaveable { mutableStateOf(false) }
	var conflict by rememberSaveable { mutableStateOf(false) }
	val locked = part != null && part in draft.locked
	val canApply = encoded != initial && !conflict
	val requester = remember { BringIntoViewRequester() }
	val scope = rememberCoroutineScope()
	val dark = luma(tokens.surface) < luma(tokens.content)
	val ink = Color(if (dark) tokens.content else tokens.surface)
	val base = Color(if (dark) tokens.surface else tokens.content)
	val accent = Color(tokens.accent)
	val onAccent = Color(tokens.onAccent)
	val panel = lerp(base, accent, .18f)
	val card = RoundedCornerShape(20.dp)
	val pill = RoundedCornerShape(26.dp)
	fun update(next: SurfaceStyles) { encoded = next.encode() }
	fun Modifier.plate(selected: Boolean = false) = clip(card)
		.background(Brush.linearGradient(listOf(
			lerp(panel, ink, if (selected) .15f else .08f).copy(alpha = .73f),
			panel.copy(alpha = .64f),
		)))
		.border(if (selected) 1.5.dp else 1.dp, if (selected) accent else ink.copy(alpha = .27f), card)

	CompositionLocalProvider(LocalContentColor provides ink) {
		Box(
			Modifier.fillMaxSize().background(base.copy(alpha = .55f)).imePadding().navigationBarsPadding(),
			contentAlignment = Alignment.TopCenter,
		) {
			Column(
				Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
					.padding(horizontal = 14.dp, vertical = 10.dp),
				verticalArrangement = Arrangement.spacedBy(9.dp),
			) {
				Heading(R.string.surface_style_preview)
				SurfacePreview(draft, tokens)
				Column(Modifier.bringIntoViewRequester(requester), verticalArrangement = Arrangement.spacedBy(7.dp)) {
					Heading(R.string.surface_style_choose)
					Text(stringResource(part.label), style = MaterialTheme.typography.labelLarge)
					ChoiceGrid {
						for (style in SurfaceStyle.entries.filter { it != SurfaceStyle.DEFAULT } + SurfaceStyle.DEFAULT) {
							val active = choice.style == style
							val label = stringResource(style.label)
							Row(
								Modifier.width(it).heightIn(min = 48.dp)
									.then(if (active) Modifier.clip(pill).background(accent) else Modifier.plate())
									.testTag("style-" + style.name)
									.selectable(active, enabled = !locked, role = Role.RadioButton) {
										update(draft.choose(part, choice.copy(style = style)))
									}.padding(horizontal = 10.dp, vertical = 7.dp),
								verticalAlignment = Alignment.CenterVertically,
								horizontalArrangement = Arrangement.spacedBy(6.dp),
							) {
								CompositionLocalProvider(LocalContentColor provides if (active) onAccent else ink) {
									FinishMark(style)
									Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
									if (active) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp))
								}
							}
						}
					}
				}
				if (locked) Text(stringResource(R.string.surface_style_locked), style = MaterialTheme.typography.bodySmall)
				Heading(R.string.surface_style_custom)
				Column(Modifier.fillMaxWidth().plate().selectableGroup().padding(5.dp)) {
					for (section in listOf(null) + SurfacePart.entries) {
						val current = draft.resolve(section)
						val pinned = section in draft.locked
						val name = stringResource(section.label)
						val active = section == part
						val info = stringResource(current.style.label) +
							if (current.style == SurfaceStyle.DEFAULT) "" else " · " + current.strength + "%"
						val selectedColor = if (active) accent.copy(alpha = .21f) else Color.Transparent
						BoxWithConstraints(Modifier.fillMaxWidth().clip(card).background(selectedColor)) {
							val stack = maxWidth.value / LocalDensity.current.fontScale < 275f
							@Composable fun Select(modifier: Modifier) {
								Row(
									modifier.heightIn(min = 54.dp).testTag("section-" + (section?.name ?: "MAIN"))
										.selectable(active, role = Role.RadioButton) {
											target = section
											scope.launch { requester.bringIntoView() }
										}.padding(horizontal = 9.dp, vertical = 6.dp),
									verticalAlignment = Alignment.CenterVertically,
									horizontalArrangement = Arrangement.spacedBy(9.dp),
								) {
									Icon(painterResource(section.icon), null, Modifier.size(19.dp))
									Column(Modifier.weight(1f)) {
										Text(name, style = MaterialTheme.typography.labelLarge)
										Text(info, style = MaterialTheme.typography.bodySmall)
										if (section != null && section !in draft.overrides) {
											Text(stringResource(R.string.surface_style_follow), style = MaterialTheme.typography.labelSmall)
										}
									}
									if (active) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp))
								}
							}
							@Composable fun Actions() {
								Row {
									IconButton(
										onClick = { target = section; copying = true },
										enabled = SurfacePart.entries.any { it != section && it !in draft.locked },
										modifier = Modifier.testTag("copy-" + (section?.name ?: "MAIN")),
									) {
										Icon(painterResource(R.drawable.ic_content_copy),
											stringResource(R.string.surface_style_copy_from, name), Modifier.size(19.dp))
									}
									if (section != null) {
										IconToggleButton(
											checked = pinned, onCheckedChange = { update(draft.lock(section, it)) },
											modifier = Modifier.testTag("lock-" + section.name),
											colors = IconButtonDefaults.iconToggleButtonColors(
												contentColor = ink.copy(alpha = .68f), checkedContentColor = onAccent,
												checkedContainerColor = accent,
											),
										) {
											Icon(painterResource(R.drawable.ic_lock),
												stringResource(R.string.surface_style_pin, name), Modifier.size(18.dp))
										}
									}
									IconButton(
										onClick = { update(if (section == null) draft.choose(null, SurfaceChoice()) else draft.follow(section)) },
										modifier = Modifier.testTag("reset-" + (section?.name ?: "MAIN")),
									) {
										Icon(painterResource(R.drawable.ic_refresh),
											stringResource(R.string.surface_style_reset_named, name), Modifier.size(19.dp))
									}
								}
							}
							if (stack) Column { Select(Modifier.fillMaxWidth()); Actions() }
							else Row(verticalAlignment = Alignment.CenterVertically) {
								Select(Modifier.weight(1f))
								Actions()
							}
						}
					}
				}
				if (part != null && part in draft.overrides) {
					TextButton(onClick = { update(draft.follow(part)) }, enabled = !locked,
						colors = ButtonDefaults.textButtonColors(contentColor = ink)) {
						Text(stringResource(R.string.surface_style_follow))
					}
				}
				if (choice.style == SurfaceStyle.DEFAULT) {
					Text(stringResource(R.string.surface_style_existing), Modifier.plate().padding(14.dp))
				} else {
					Column(Modifier.fillMaxWidth().plate().padding(horizontal = 14.dp, vertical = 9.dp)) {
						val effect = stringResource(R.string.surface_style_effect)
						Row(verticalAlignment = Alignment.CenterVertically) {
							Text(effect, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
							Text(choice.strength.toString() + "%", Modifier.clip(pill).background(accent)
								.padding(horizontal = 10.dp, vertical = 3.dp), color = onAccent)
						}
						Text(stringResource(part.label), style = MaterialTheme.typography.bodySmall)
						Slider(
							value = choice.strength.toFloat(), valueRange = 0f..100f, enabled = !locked,
							onValueChange = { update(draft.choose(part, choice.copy(strength = it.roundToInt()))) },
							modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
								contentDescription = effect
								stateDescription = choice.strength.toString() + "%"
							},
							thumb = {
								Box(Modifier.size(22.dp).clip(pill).background(ink).border(4.dp, accent, pill))
							},
							track = {
								Box(Modifier.fillMaxWidth().height(6.dp).clip(pill).background(ink.copy(alpha = .24f))) {
									Box(Modifier.fillMaxWidth(choice.strength / 100f).fillMaxHeight()
										.background(Brush.horizontalGradient(listOf(accent, lerp(accent, ink, .5f)))))
								}
							},
						)
						Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
							for (label in listOf(R.string.surface_style_low, R.string.surface_style_mid, R.string.surface_style_high)) {
								Text(stringResource(label), style = MaterialTheme.typography.labelSmall)
							}
						}
					}
				}
				Heading(R.string.surface_style_presets)
				ChoiceGrid {
					for (preset in SurfacePreset.entries) {
						val active = draft == draft.preset(preset)
						Row(Modifier.width(it).heightIn(min = 50.dp).plate(active)
							.testTag("preset-" + preset.name).clickable(role = Role.Button) {
								update(draft.preset(preset)); target = null
							}.padding(horizontal = 10.dp, vertical = 7.dp),
							verticalAlignment = Alignment.CenterVertically,
							horizontalArrangement = Arrangement.spacedBy(8.dp)) {
							Icon(painterResource(preset.icon), null, Modifier.size(19.dp))
							Text(stringResource(preset.label), style = MaterialTheme.typography.labelLarge)
						}
					}
				}
				Column(Modifier.fillMaxWidth().plate().padding(horizontal = 12.dp, vertical = 4.dp)) {
					Toggle(R.string.surface_style_economy, draft.economy, R.string.surface_style_economy_detail, accent, onAccent) {
						update(draft.copy(economy = it))
					}
					HorizontalDivider(color = ink.copy(alpha = .19f))
					Toggle(R.string.surface_style_motion, draft.reduceMotion, R.string.surface_style_motion_detail, accent, onAccent) {
						update(draft.copy(reduceMotion = it))
					}
				}
				if (draft.mixed) Notice(R.string.surface_style_mixed)
				if (!draft.economy && SurfacePart.entries.any { draft.resolve(it).strength > 75 }) Notice(R.string.surface_style_heavy)
				if (conflict) Notice(R.string.surface_style_changed)
				Button(
					onClick = { conflict = !apply(draft) }, enabled = canApply,
					modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
					colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = onAccent,
						disabledContainerColor = panel, disabledContentColor = ink),
					border = androidx.compose.foundation.BorderStroke(1.dp, if (canApply) ink else accent),
				) {
					Icon(painterResource(R.drawable.ic_check), null, Modifier.size(21.dp))
					Spacer(Modifier.width(9.dp))
					Text(stringResource(R.string.surface_style_apply), style = MaterialTheme.typography.titleMedium)
				}
				if (!canApply && !conflict) Text(stringResource(R.string.surface_style_saved),
					Modifier.align(Alignment.CenterHorizontally), style = MaterialTheme.typography.labelMedium)
				TextButton(onClick = { update(SurfaceStyles()); target = null }, modifier = Modifier.align(Alignment.CenterHorizontally),
					colors = ButtonDefaults.textButtonColors(contentColor = ink)) { Text(stringResource(R.string.surface_style_reset)) }
			}
		}
	}

	if (copying) AlertDialog(
		onDismissRequest = { copying = false },
		containerColor = panel, titleContentColor = ink, textContentColor = ink,
		title = { Text(stringResource(R.string.surface_style_copy)) },
		text = {
			Column(Modifier.verticalScroll(rememberScrollState())) {
				for (destination in SurfacePart.entries) if (destination != part) {
					val enabled = destination !in draft.locked
					TextButton(
						onClick = { update(draft.choose(destination, choice)); copying = false },
						enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("to-" + destination.name),
						colors = ButtonDefaults.textButtonColors(contentColor = ink, disabledContentColor = ink.copy(alpha = .6f)),
					) {
						if (!enabled) Icon(painterResource(R.drawable.ic_lock), stringResource(R.string.surface_style_lock))
						Text(stringResource(destination.label))
					}
				}
			}
		},
		confirmButton = {
			TextButton(onClick = { copying = false }, colors = ButtonDefaults.textButtonColors(contentColor = ink)) {
				Text(stringResource(R.string.surface_style_close))
			}
		},
	)
}

private val SurfacePart?.icon get() = when (this) {
	null -> R.drawable.ic_palette
	SurfacePart.NAVIGATION -> R.drawable.ic_explore_normal
	SurfacePart.SEARCH -> R.drawable.ic_search
	SurfacePart.CATEGORIES -> R.drawable.ic_grid
	SurfacePart.PANELS -> R.drawable.ic_tune
}

private val SurfacePreset.icon get() = when (this) {
	SurfacePreset.FULL -> R.drawable.ic_sparkles
	SurfacePreset.LIGHT -> R.drawable.ic_appearance
	SurfacePreset.NAVIGATION -> R.drawable.ic_explore_normal
	SurfacePreset.DEFAULT -> R.drawable.ic_palette
}

@Composable
private fun Heading(id: Int) {
	Text(stringResource(id), Modifier.padding(top = 5.dp).semantics { heading() },
		style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

@Composable
private fun Notice(id: Int) {
	Text(stringResource(id), Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ChoiceGrid(content: @Composable FlowRowScope.(androidx.compose.ui.unit.Dp) -> Unit) {
	BoxWithConstraints(Modifier.fillMaxWidth()) {
		val count = (maxWidth.value / (151f * LocalDensity.current.fontScale)).toInt().coerceIn(1, 3)
		val width = (maxWidth - 6.dp * (count - 1)) / count - .5.dp
		FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp),
			verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = count) {
			content(width)
		}
	}
}

@Composable
private fun Toggle(title: Int, checked: Boolean, detail: Int, accent: Color, onAccent: Color, change: (Boolean) -> Unit) {
	Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Switch, onValueChange = change)
		.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
		Column(Modifier.weight(1f).padding(end = 12.dp)) {
			Text(stringResource(title), fontWeight = FontWeight.SemiBold)
			Text(stringResource(detail), style = MaterialTheme.typography.bodySmall)
		}
		Switch(checked, onCheckedChange = null, colors = SwitchDefaults.colors(
			checkedTrackColor = accent, checkedThumbColor = onAccent,
			uncheckedThumbColor = LocalContentColor.current, uncheckedTrackColor = Color.Transparent,
			uncheckedBorderColor = LocalContentColor.current,
		))
	}
}
