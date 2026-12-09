package org.koitharu.kotatsu.settings.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens

/**
 * Per-position corner radius. Classic keeps its connected-card geometry. Modern intentionally uses
 * independent rounded cards, matching the Miyorare reference language and avoiding one oversized
 * flat settings slab when a group contains many rows.
 */
fun groupItemShape(index: Int, total: Int, modern: Boolean = false): Shape {
	if (modern) {
		return RoundedCornerShape(MiyorareVisualTokens.RADIUS_CARD_DP.dp)
	}
	val outer = 24.dp
	val inner = 4.dp
	return when {
		total <= 1 -> RoundedCornerShape(outer)
		index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
		index == total - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
		else -> RoundedCornerShape(inner)
	}
}

data class GroupItemPosition(val index: Int, val total: Int, val modern: Boolean = false) {
	val shape: Shape get() = groupItemShape(index, total, modern)
}

class SettingsGroupScope {
	internal val items = mutableListOf<@Composable (GroupItemPosition) -> Unit>()
	fun item(content: @Composable (GroupItemPosition) -> Unit) {
		items += content
	}
}

/**
 * Visual container for a stack of settings rows. Modern separates cards with the shared compact
 * spacing token so borders and gradients read as deliberate surfaces; Classic preserves its
 * original connected 2dp seam.
 *
 * Root settings may provide a lightweight icon and accent color for Modern section headings.
 * Classic deliberately ignores those optional decorations so its visual language remains unchanged.
 */
@Composable
fun SettingsGroup(
	modifier: Modifier = Modifier,
	title: String? = null,
	titleIcon: Int? = null,
	titleColor: Color? = null,
	titleAction: (@Composable () -> Unit)? = null,
	// Opt-in connected rows for compact management screens. Default Modern cards are unchanged.
	connectedModernRows: Boolean = false,
	headingDecoration: Boolean = false,
	content: SettingsGroupScope.() -> Unit,
) {
	val palette = LocalMiyorareVisualPalette.current
	val modern = palette.isModern
	val scope = SettingsGroupScope()
	scope.content()
	Column(modifier = modifier) {
		if (title != null) {
			val resolvedTitleColor = titleColor ?: MaterialTheme.colorScheme.primary.copy(alpha = 0.92f)
			if (modern && (titleIcon != null || headingDecoration)) {
				Row(
					modifier = Modifier.padding(
						start = 12.dp,
						end = 12.dp,
						top = MiyorareVisualTokens.SPACING_L_DP.dp,
						bottom = MiyorareVisualTokens.SPACING_S_DP.dp,
					),
					verticalAlignment = Alignment.CenterVertically,
				) {
					if (titleIcon != null) {
						Icon(
							painter = painterResource(titleIcon),
							contentDescription = null,
							tint = resolvedTitleColor,
							modifier = Modifier.size(18.dp),
						)
						Spacer(Modifier.width(8.dp))
					}
					Text(
						text = title,
						style = MaterialTheme.typography.labelLarge,
						fontWeight = FontWeight.SemiBold,
						color = resolvedTitleColor,
						modifier = Modifier.weight(1f, fill = !headingDecoration),
					)
					if (headingDecoration) {
						Spacer(Modifier.width(10.dp))
						Box(Modifier.width(44.dp).height(1.dp).background(resolvedTitleColor.copy(alpha = 0.40f)))
					}
					titleAction?.invoke()
				}
			} else if (titleAction != null) {
				Row(
					modifier = Modifier.padding(
						start = 12.dp,
						end = 4.dp,
						top = if (modern) MiyorareVisualTokens.SPACING_L_DP.dp else 12.dp,
						bottom = MiyorareVisualTokens.SPACING_S_DP.dp,
					),
					verticalAlignment = Alignment.CenterVertically,
				) {
					Text(
						text = if (modern) title else title.uppercase(),
						style = MaterialTheme.typography.labelMedium,
						fontWeight = FontWeight.SemiBold,
						color = if (modern) {
							resolvedTitleColor
						} else {
							MaterialTheme.colorScheme.primary
						},
						modifier = Modifier.weight(1f),
					)
					titleAction()
				}
			} else {
				Text(
					text = if (modern) title else title.uppercase(),
					style = MaterialTheme.typography.labelMedium,
					fontWeight = FontWeight.SemiBold,
					color = if (modern) {
						resolvedTitleColor
					} else {
						MaterialTheme.colorScheme.primary
					},
					modifier = Modifier.padding(
						start = 12.dp,
						top = if (modern) MiyorareVisualTokens.SPACING_L_DP.dp else 12.dp,
						bottom = MiyorareVisualTokens.SPACING_S_DP.dp,
					),
				)
			}
		}
		val total = scope.items.size
		scope.items.forEachIndexed { i, render ->
			render(GroupItemPosition(index = i, total = total, modern = modern && !connectedModernRows))
			if (i < total - 1) {
				Spacer(
					Modifier.height(
						if (modern && !connectedModernRows) MiyorareVisualTokens.SPACING_S_DP.dp else 2.dp,
					),
				)
			}
		}
	}
}
