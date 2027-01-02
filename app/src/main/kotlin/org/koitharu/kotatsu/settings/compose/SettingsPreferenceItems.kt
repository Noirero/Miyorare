package org.koitharu.kotatsu.settings.compose

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette
import org.koitharu.kotatsu.main.ui.nav.rememberAnyDrawablePainter

/**
 * Typed settings rows that wrap the generic [SettingsItem]. Each item owns its own dialog
 * visibility state — callers just provide the current value and a setter, no boilerplate.
 */

/** Single-choice list (replaces ListPreference). */
@Composable
fun ListSettingsItem(
	title: String,
	entries: List<String>,
	entryValues: List<String>,
	selectedValue: String?,
	onValueChange: (String) -> Unit,
	modifier: Modifier = Modifier,
	@DrawableRes icon: Int? = null,
	iconColors: CategoryIconColors? = null,
	shape: Shape = MaterialTheme.shapes.medium,
	enabled: Boolean = true,
	showValueBelow: Boolean = false,
) {
	var showDialog by remember { mutableStateOf(false) }
	val modern = LocalMiyorareVisualPalette.current.isModern
	val optionCount = minOf(entries.size, entryValues.size)
	val safeEntries = entries.take(optionCount)
	val safeEntryValues = entryValues.take(optionCount)
	val selectedIndex = safeEntryValues.indexOf(selectedValue).takeIf { it >= 0 } ?: 0
	val displayValue = safeEntries.getOrNull(selectedIndex)
	val hasOptions = safeEntries.isNotEmpty()
	val itemEnabled = enabled && hasOptions
	val useTrailingValue = modern && !showValueBelow && !displayValue.isNullOrBlank() && displayValue.length <= 10

	SettingsItem(
		title = title,
		modifier = modifier,
		subtitle = if (useTrailingValue) null else displayValue,
		icon = icon,
		iconColors = iconColors,
		shape = shape,
		enabled = itemEnabled,
		onClick = if (hasOptions) {
			{ showDialog = true }
		} else null,
		trailing = if (useTrailingValue) {
			{ ModernSelectedValue(displayValue.orEmpty()) }
		} else null,
	)

	if (showDialog && hasOptions) {
		ChoiceDialog(
			title = title,
			entries = safeEntries,
			selectedIndex = selectedIndex,
			onSelect = { idx -> safeEntryValues.getOrNull(idx)?.let(onValueChange) },
			onDismiss = { showDialog = false },
		)
	}
}

/** Multi-choice list (replaces MultiSelectListPreference). */
@Composable
fun MultiSelectSettingsItem(
	title: String,
	entries: List<String>,
	entryValues: List<String>,
	selectedValues: Set<String>,
	onValuesChange: (Set<String>) -> Unit,
	modifier: Modifier = Modifier,
	@DrawableRes icon: Int? = null,
	iconColors: CategoryIconColors? = null,
	shape: Shape = MaterialTheme.shapes.medium,
	enabled: Boolean = true,
	emptySummary: String? = null,
) {
	var showDialog by remember { mutableStateOf(false) }
	val optionCount = minOf(entries.size, entryValues.size)
	val safeEntries = entries.take(optionCount)
	val safeEntryValues = entryValues.take(optionCount)
	val selectedIndices = safeEntryValues
		.mapIndexedNotNull { i, v -> if (v in selectedValues) i else null }
		.toSet()
	val summary = selectedIndices.joinToString { safeEntries[it] }.ifEmpty { emptySummary }
	val hasOptions = safeEntries.isNotEmpty()
	val itemEnabled = enabled && hasOptions

	SettingsItem(
		title = title,
		modifier = modifier,
		subtitle = summary,
		icon = icon,
		iconColors = iconColors,
		shape = shape,
		enabled = itemEnabled,
		onClick = if (hasOptions) {
			{ showDialog = true }
		} else null,
	)

	if (showDialog && hasOptions) {
		MultiChoiceDialog(
			title = title,
			entries = safeEntries,
			selectedIndices = selectedIndices,
			onConfirm = { indices ->
				onValuesChange(indices.mapNotNull { safeEntryValues.getOrNull(it) }.toSet())
			},
			onDismiss = { showDialog = false },
		)
	}
}

/** Free-text input (replaces EditTextPreference). */
@Composable
fun EditTextSettingsItem(
	title: String,
	value: String,
	hint: String? = null,
	onValueChange: (String) -> Unit,
	modifier: Modifier = Modifier,
	@DrawableRes icon: Int? = null,
	iconColors: CategoryIconColors? = null,
	shape: Shape = MaterialTheme.shapes.medium,
	enabled: Boolean = true,
	mask: ((String) -> String)? = null,
	isValueValid: ((String) -> Boolean)? = null,
	invalidMessage: String? = null,
) {
	var showDialog by remember { mutableStateOf(false) }
	val displayValue = remember(value, mask) { mask?.invoke(value) ?: value }

	SettingsItem(
		title = title,
		modifier = modifier,
		subtitle = displayValue.ifBlank { hint },
		icon = icon,
		iconColors = iconColors,
		shape = shape,
		enabled = enabled,
		onClick = { showDialog = true },
	)

	if (showDialog) {
		TextInputDialog(
			title = title,
			initialValue = value,
			hint = hint,
			onConfirm = onValueChange,
			isValueValid = isValueValid,
			invalidMessage = invalidMessage,
			onDismiss = { showDialog = false },
		)
	}
}

/**
 * Integer slider rendered inline in the row.
 */
@Composable
fun SliderSettingsItem(
	title: String,
	value: Int,
	valueFrom: Int,
	valueTo: Int,
	stepSize: Int,
	onValueChange: (Int) -> Unit,
	modifier: Modifier = Modifier,
	unitSuffix: String = "",
	valueLabel: ((Int) -> String)? = null,
	@DrawableRes icon: Int? = null,
	iconColors: CategoryIconColors? = null,
	shape: Shape = androidx.compose.material3.MaterialTheme.shapes.medium,
	enabled: Boolean = true,
) {
	InlineSliderSettingsRow(
		title = title,
		value = value,
		valueFrom = valueFrom,
		valueTo = valueTo,
		stepSize = stepSize,
		unitSuffix = unitSuffix,
		valueLabel = valueLabel,
		onValueChange = onValueChange,
		modifier = modifier,
		icon = icon,
		iconColors = iconColors,
		shape = shape,
		enabled = enabled,
	)
}

/** A row that navigates to a sub-screen (replaces a PreferenceScreen entry). */
@Composable
fun NavigationSettingsItem(
	title: String,
	onClick: () -> Unit,
	modifier: Modifier = Modifier,
	subtitle: String? = null,
	@DrawableRes icon: Int? = null,
	iconColors: CategoryIconColors? = null,
	shape: Shape = MaterialTheme.shapes.medium,
	enabled: Boolean = true,
) {
	val modern = LocalMiyorareVisualPalette.current.isModern
	SettingsItem(
		title = title,
		modifier = modifier,
		subtitle = subtitle,
		icon = icon,
		iconColors = iconColors,
		shape = shape,
		enabled = enabled,
		onClick = onClick,
		trailing = if (modern) {
			{ SettingsNavigationIndicator() }
		} else null,
	)
}

/** A plain clickable row (replaces an action-only Preference). Same as NavigationSettingsItem in
 * behavior; kept separate so screens can be more explicit about intent. */
@Composable
fun ActionSettingsItem(
	title: String,
	onClick: () -> Unit,
	modifier: Modifier = Modifier,
	subtitle: String? = null,
	@DrawableRes icon: Int? = null,
	iconColors: CategoryIconColors? = null,
	tintIcon: Boolean = true,
	shape: Shape = MaterialTheme.shapes.medium,
	enabled: Boolean = true,
	accentColor: androidx.compose.ui.graphics.Color? = null,
) {
	SettingsItem(
		title = title,
		modifier = modifier,
		subtitle = subtitle,
		icon = icon,
		iconColors = iconColors,
		tintIcon = tintIcon,
		shape = shape,
		enabled = enabled,
		accentColor = accentColor,
		onClick = onClick,
	)
}

/** A read-only info row — no click, just title/subtitle/icon. */
@Composable
fun InfoSettingsItem(
	title: String,
	modifier: Modifier = Modifier,
	subtitle: String? = null,
	@DrawableRes icon: Int? = null,
	iconColors: CategoryIconColors? = null,
	shape: Shape = MaterialTheme.shapes.medium,
) {
	SettingsItem(
		title = title,
		modifier = modifier,
		subtitle = subtitle,
		icon = icon,
		iconColors = iconColors,
		shape = shape,
		enabled = true,
		onClick = null,
	)
}

/** Modern-only navigation affordance. Classic intentionally renders no extra trailing icon. */
@Composable
fun SettingsNavigationIndicator() {
	val palette = LocalMiyorareVisualPalette.current
	if (!palette.isModern) return
	Image(
		painter = rememberAnyDrawablePainter(R.drawable.ic_arrow_forward),
		contentDescription = null,
		modifier = Modifier.size(20.dp),
		colorFilter = ColorFilter.tint(palette.primary.copy(alpha = 0.82f)),
	)
}

@Composable
private fun ModernSelectedValue(value: String) {
	Surface(
		shape = RoundedCornerShape(12.dp),
		color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
		contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
	) {
		Text(
			text = value,
			style = MaterialTheme.typography.labelMedium,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier
				.widthIn(max = 120.dp)
				.padding(horizontal = 10.dp, vertical = 6.dp),
		)
	}
}

/** Plain informational text that sits outside grouped option blocks. */
@Composable
fun PlainInfoSettingsItem(
	text: String,
	modifier: Modifier = Modifier,
	@DrawableRes icon: Int,
) = PlainInfoSettingsItem(AnnotatedString(text), modifier, icon)

@Composable
fun PlainInfoSettingsItem(
	text: AnnotatedString,
	modifier: Modifier = Modifier,
	@DrawableRes icon: Int,
) {
	Row(
		modifier = modifier
			.fillMaxWidth()
			.padding(horizontal = 24.dp, vertical = 8.dp),
		verticalAlignment = Alignment.Top,
	) {
		Image(
			painter = rememberAnyDrawablePainter(icon),
			contentDescription = null,
			modifier = Modifier
				.padding(top = 1.dp)
				.size(18.dp),
			colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant),
		)
		Spacer(Modifier.width(12.dp))
		Text(
			text = text,
			style = MaterialTheme.typography.bodySmall,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
			modifier = Modifier.weight(1f),
		)
	}
}
