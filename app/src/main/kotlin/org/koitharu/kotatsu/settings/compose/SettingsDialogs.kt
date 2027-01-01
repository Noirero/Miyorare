package org.koitharu.kotatsu.settings.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.ui.graphics.Color
import org.koitharu.kotatsu.core.prefs.SurfacePart
import org.koitharu.kotatsu.core.ui.rememberSurface
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.core.util.ext.HapticEffect
import org.koitharu.kotatsu.core.util.ext.rememberHapticEffect

/**
 * Material 3 single-choice picker dialog (replaces ListPreference's built-in dialog).
 */
@Composable
fun ChoiceDialog(
	title: String,
	entries: List<String>,
	selectedIndex: Int,
	onSelect: (Int) -> Unit,
	onDismiss: () -> Unit,
) {
	val haptic = rememberHapticEffect()
	val select: (Int) -> Unit = { index ->
		haptic(HapticEffect.CONFIRM)
		onSelect(index)
		onDismiss()
	}
	AlertDialog(
		containerColor = settingsDialogColor(),
		onDismissRequest = onDismiss,
		title = { Text(title) },
		text = {
			Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
				entries.forEachIndexed { index, entry ->
					Row(
						modifier = Modifier
							.fillMaxWidth()
							.heightIn(min = 48.dp)
							.clip(RoundedCornerShape(12.dp))
							.clickable { select(index) }
							.padding(horizontal = 8.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						RadioButton(
							selected = index == selectedIndex,
							onClick = { select(index) },
						)
						Spacer(Modifier.size(8.dp))
						Text(
							text = entry,
							style = MaterialTheme.typography.bodyLarge,
							modifier = Modifier.fillMaxWidth(),
						)
					}
				}
			}
		},
		confirmButton = {
			TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
		},
	)
}

/**
 * Material 3 multi-choice picker dialog (replaces MultiSelectListPreference's dialog).
 */
@Composable
fun MultiChoiceDialog(
	title: String,
	entries: List<String>,
	selectedIndices: Set<Int>,
	onConfirm: (Set<Int>) -> Unit,
	onDismiss: () -> Unit,
) {
	var current by remember { mutableStateOf(selectedIndices) }
	val haptic = rememberHapticEffect()
	val toggle: (Int, Boolean) -> Unit = { index, checked ->
		haptic(if (checked) HapticEffect.TOGGLE_OFF else HapticEffect.TOGGLE_ON)
		current = if (checked) current - index else current + index
	}
	AlertDialog(
		containerColor = settingsDialogColor(),
		onDismissRequest = onDismiss,
		title = { Text(title) },
		text = {
			Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
				entries.forEachIndexed { index, entry ->
					val checked = index in current
					Row(
						modifier = Modifier
							.fillMaxWidth()
							.heightIn(min = 48.dp)
							.clip(RoundedCornerShape(12.dp))
							.clickable { toggle(index, checked) }
							.padding(horizontal = 8.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						Checkbox(
							checked = checked,
							onCheckedChange = { toggle(index, checked) },
						)
						Spacer(Modifier.size(8.dp))
						Text(
							text = entry,
							style = MaterialTheme.typography.bodyLarge,
							modifier = Modifier.fillMaxWidth(),
						)
					}
				}
			}
		},
		confirmButton = {
			TextButton(onClick = {
				haptic(HapticEffect.CONFIRM)
				onConfirm(current)
				onDismiss()
			}) { Text(stringResource(android.R.string.ok)) }
		},
		dismissButton = {
			TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
		},
	)
}

/**
 * Text input dialog (replaces EditTextPreference's dialog).
 */
@Composable
fun TextInputDialog(
	title: String,
	initialValue: String,
	hint: String? = null,
	onConfirm: (String) -> Unit,
	isValueValid: ((String) -> Boolean)? = null,
	invalidMessage: String? = null,
	onDismiss: () -> Unit,
) {
	var value by remember { mutableStateOf(initialValue) }
	val isValid = isValueValid?.invoke(value) != false
	AlertDialog(
		containerColor = settingsDialogColor(),
		onDismissRequest = onDismiss,
		title = { Text(title) },
		text = {
			OutlinedTextField(
				value = value,
				onValueChange = { value = it },
				placeholder = if (hint != null) {
					{ Text(hint) }
				} else null,
				singleLine = true,
				isError = !isValid,
				supportingText = if (!isValid && invalidMessage != null) {
					{ Text(invalidMessage) }
				} else null,
				modifier = Modifier.fillMaxWidth(),
			)
		},
		confirmButton = {
			TextButton(
				enabled = isValid,
				onClick = {
					onConfirm(value)
					onDismiss()
				},
			) { Text(stringResource(android.R.string.ok)) }
		},
		dismissButton = {
			TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
		},
	)
}

/**
 * Generic info / confirm dialog with a single OK button. Useful for "are you sure"-style
 * prompts launched from a Preference's onClick.
 */
@Composable
fun ConfirmDialog(
	title: String,
	message: String,
	confirmLabel: String = "",
	dismissLabel: String? = "",
	onConfirm: () -> Unit,
	onDismiss: () -> Unit,
) {
	val resolvedConfirmLabel = confirmLabel.ifEmpty { stringResource(android.R.string.ok) }
	val resolvedDismissLabel = dismissLabel?.let { label ->
		label.ifEmpty { stringResource(android.R.string.cancel) }
	}
	AlertDialog(
		containerColor = settingsDialogColor(),
		onDismissRequest = onDismiss,
		title = { Text(title) },
		text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
		confirmButton = {
			TextButton(onClick = {
				onConfirm()
				onDismiss()
			}) { Text(resolvedConfirmLabel) }
		},
		dismissButton = if (resolvedDismissLabel != null) {
			{ TextButton(onClick = onDismiss) { Text(resolvedDismissLabel) } }
		} else null,
	)
}

@Composable
private fun settingsDialogColor() = rememberSurface(SurfacePart.PANELS, solid = true)
	?.let { Color(it.solid) } ?: AlertDialogDefaults.containerColor
