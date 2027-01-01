package org.koitharu.kotatsu.settings.nav

import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.NavigationMotion
import org.koitharu.kotatsu.core.prefs.NavigationTransitionPreferences
import org.koitharu.kotatsu.core.prefs.ScreenTransition
import org.koitharu.kotatsu.core.util.ext.HapticEffect
import org.koitharu.kotatsu.core.util.ext.rememberHapticEffect
import org.koitharu.kotatsu.settings.compose.ActionSettingsItem
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.rememberBooleanPref
import org.koitharu.kotatsu.settings.compose.explicitNavLayout
import org.koitharu.kotatsu.settings.compose.previousNavLayout

class NavigationTransitionSettingsFragment : BaseComposeSettingsFragment(R.string.navigation_transition_title) {
	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				MiyorareSettingsTheme("appearance") {
					val context = LocalContext.current
					val prefs = remember(context) { NavigationTransitionPreferences(context) }
					var motion by remember(prefs) { mutableStateOf(prefs.motion) }
					var transition by remember(prefs) { mutableStateOf(prefs.transition) }
					val chosen = explicitNavLayout()
					val layout = chosen ?: previousNavLayout()
					val labels by rememberBooleanPref(AppSettings.KEY_NAV_LABELS, true)
					DisposableEffect(prefs) {
						val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
							if (key == null || key == NavigationTransitionPreferences.KEY_MOTION || key == NavigationTransitionPreferences.KEY_TRANSITION) {
								motion = prefs.motion
								transition = prefs.transition
							}
						}
						prefs.subscribe(listener)
						motion = prefs.motion
						transition = prefs.transition
						onDispose { prefs.unsubscribe(listener) }
					}
					SettingsScaffold {
						item {
							Text(stringResource(R.string.navigation_transition_preview), style = MaterialTheme.typography.titleMedium,
								modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp))
						}
						item {
							Text(stringResource(R.string.navigation_transition_preview_hint), style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
						}
						item {
							AndroidView(
								factory = { NavigationTransitionPreview(it) },
								update = { it.configure(motion, transition, layout, chosen != null || labels) },
								modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
							)
						}
						item {
							SettingsGroup {
								item { pos ->
									NavigationChoice(
										title = stringResource(R.string.navigation_motion_title),
										entries = NavigationMotion.entries,
										selected = motion,
										label = NavigationMotion::labelRes,
										onSelect = prefs::setMotion,
										shape = pos.shape,
									)
								}
								item { pos ->
									NavigationChoice(
										title = stringResource(R.string.navigation_screen_transition_title),
										entries = ScreenTransition.entries,
										selected = transition,
										label = ScreenTransition::labelRes,
										onSelect = prefs::setTransition,
										shape = pos.shape,
									)
								}
								item { pos ->
									ActionSettingsItem(
										title = stringResource(R.string.navigation_transition_reset),
										subtitle = stringResource(R.string.navigation_transition_reset_summary),
										onClick = prefs::reset,
										shape = pos.shape,
									)
								}
							}
						}
					}
				}
			}
		}
}

@Composable
private fun <T : Enum<T>> NavigationChoice(
	title: String,
	entries: List<T>,
	selected: T,
	label: (T) -> Int,
	onSelect: (T) -> Unit,
	shape: Shape,
) {
	var open by remember { mutableStateOf(false) }
	// Give every name a full line, independent of the length of the current selection.
	SettingsItem(
		title = title,
		shape = shape,
		onClick = { open = true },
		contentOverride = {
			Column(Modifier.fillMaxWidth()) {
				Text(title, style = MaterialTheme.typography.titleMedium)
				Text(stringResource(label(selected)), style = MaterialTheme.typography.bodyMedium)
			}
		},
	)
	if (!open) return
	val haptic = rememberHapticEffect()
	AlertDialog(
		onDismissRequest = { open = false },
		title = { Text(title) },
		containerColor = MaterialTheme.colorScheme.surface,
		textContentColor = MaterialTheme.colorScheme.onSurface,
		text = {
			val active = remember { BringIntoViewRequester() }
			Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
				for (entry in entries) {
					val checked = entry == selected
					Row(
						modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
							.then(if (checked) Modifier.bringIntoViewRequester(active) else Modifier)
							.selectable(selected = checked, role = Role.RadioButton) {
								haptic(HapticEffect.CONFIRM)
								onSelect(entry)
								open = false
							}
							.padding(horizontal = 8.dp, vertical = 6.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						RadioButton(
							selected = checked,
							onClick = null,
							colors = RadioButtonDefaults.colors(
								selectedColor = MaterialTheme.colorScheme.primary,
								unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
							),
						)
						Text(stringResource(label(entry)), modifier = Modifier.weight(1f).padding(start = 12.dp),
							style = MaterialTheme.typography.bodyLarge)
					}
				}
			}
			LaunchedEffect(selected) { active.bringIntoView() }
		},
		confirmButton = {
			TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) }
		},
	)
}
