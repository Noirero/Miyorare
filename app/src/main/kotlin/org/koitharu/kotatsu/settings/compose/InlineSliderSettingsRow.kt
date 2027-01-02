package org.koitharu.kotatsu.settings.compose

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette
import org.koitharu.kotatsu.core.ui.miyorareIconSurface
import org.koitharu.kotatsu.core.ui.miyorareSurface
import org.koitharu.kotatsu.core.util.ext.HapticEffect
import org.koitharu.kotatsu.core.util.ext.rememberHapticEffect


/**
 * A settings row that hosts a Slider directly inline (no dialog). The slider sits below
 * the title/value line. Modern follows the shared Miyorare settings surface and icon geometry,
 * while Classic keeps the legacy row styling.
 */
@Composable
internal fun InlineSliderSettingsRow(
    title: String,
    value: Int,
    valueFrom: Int,
    valueTo: Int,
    stepSize: Int,
    unitSuffix: String,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    valueLabel: ((Int) -> String)? = null,
    @DrawableRes icon: Int? = null,
    iconColors: CategoryIconColors? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    enabled: Boolean = true,
) {
    val visualPalette = LocalMiyorareVisualPalette.current
    val modern = visualPalette.isModern
    var current by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val steps = if (stepSize > 0) ((valueTo - valueFrom) / stepSize - 1).coerceAtLeast(0) else 0
    val labelLines = if (valueLabel != null && LocalDensity.current.fontScale >= 1.3f) Int.MAX_VALUE else 2
    val haptic = rememberHapticEffect()
    var lastStep by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val surfaceModifier = if (modern) {
        modifier.miyorareSurface(visualPalette, shape)
    } else {
        modifier
    }

    Surface(
        modifier = surfaceModifier,
        shape = shape,
        color = if (modern) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .heightIn(min = if (modern) 64.dp else 72.dp)
                .padding(
                    horizontal = if (modern) 14.dp else 12.dp,
                    vertical = 10.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    SettingsIconForInline(icon, iconColors, enabled)
                    Spacer(Modifier.width(if (modern) 12.dp else 14.dp))
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = textColor(enabled),
                    modifier = Modifier.weight(1f),
                    maxLines = labelLines,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = valueLabel?.invoke(current.roundToInt()) ?: "${current.roundToInt()}$unitSuffix",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f),
                    modifier = Modifier.widthIn(max = 120.dp),
                    maxLines = labelLines,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                )
            }
            Slider(
                value = current,
                onValueChange = {
                    current = it
                    val snapped = it.roundToInt().toFloat()
                    if (snapped != lastStep) {
                        lastStep = snapped
                        haptic(HapticEffect.TICK)
                    }
                },
                onValueChangeFinished = {
                    haptic(HapticEffect.GESTURE_END)
                    onValueChange(current.roundToInt())
                },
                valueRange = valueFrom.toFloat()..valueTo.toFloat(),
                steps = steps,
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = if (icon != null) {
                            if (modern) 52.dp else 58.dp
                        } else {
                            0.dp
                        },
                    ),
            )
        }
    }
}

@Composable
private fun textColor(enabled: Boolean): Color {
    val base = MaterialTheme.colorScheme.onSurface
    return if (enabled) base else base.copy(alpha = 0.56f)
}

@Composable
private fun SettingsIconForInline(
    @DrawableRes iconRes: Int,
    colors: CategoryIconColors?,
    enabled: Boolean,
) {
    val visualPalette = LocalMiyorareVisualPalette.current
    val modern = visualPalette.isModern
    // Explicit colors win; otherwise inherit the screen's category.
    val effectiveColors = colors ?: LocalSettingsCategoryColors.current
    if (modern) {
        val alpha = if (enabled) 1f else 0.5f
        val shape = RoundedCornerShape(13.dp)
        if (effectiveColors != null) {
            // Same category treatment as SettingsIconModern.
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(shape)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                effectiveColors.container.copy(alpha = alpha),
                                effectiveColors.container.copy(alpha = alpha * 0.8f),
                            ),
                        ),
                    )
                    .border(1.dp, effectiveColors.onContainer.copy(alpha = 0.10f * alpha), shape),
                contentAlignment = Alignment.Center,
            ) {
                PackAwareSettingsIcon(
                    iconRes = iconRes,
                    modifier = Modifier.size(21.dp),
                    colorFilter = ColorFilter.tint(effectiveColors.onContainer.copy(alpha = alpha)),
                )
            }
            return
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .miyorareIconSurface(
                    palette = visualPalette,
                    shape = shape,
                    alpha = alpha,
                ),
            contentAlignment = Alignment.Center,
        ) {
            PackAwareSettingsIcon(
                iconRes = iconRes,
                modifier = Modifier.size(21.dp),
                colorFilter = ColorFilter.tint(visualPalette.primary.copy(alpha = alpha)),
            )
        }
        return
    }

    if (effectiveColors != null) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(
                    color = effectiveColors.container.copy(alpha = if (enabled) 1f else 0.4f),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            PackAwareSettingsIcon(
                iconRes = iconRes,
                modifier = Modifier.size(22.dp),
                colorFilter = ColorFilter.tint(
                    effectiveColors.onContainer.copy(alpha = if (enabled) 1f else 0.58f),
                ),
            )
        }
    } else {
        Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            PackAwareSettingsIcon(
                iconRes = iconRes,
                modifier = Modifier.size(24.dp),
                colorFilter = ColorFilter.tint(
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(
                        alpha = if (enabled) 1f else 0.5f,
                    ),
                ),
            )
        }
    }
}
