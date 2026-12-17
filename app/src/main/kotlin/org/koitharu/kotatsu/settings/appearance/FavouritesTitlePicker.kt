package org.koitharu.kotatsu.settings.appearance

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.view.Gravity
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.ColorUtils
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.FavouritesTitleView
import org.koitharu.kotatsu.core.ui.MiyorareFavouritesVisualSpec
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.neonGlass
import org.koitharu.kotatsu.core.ui.titleMotionEnabled
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleMotion

internal val FavouriteTitleMotion.labelRes: Int
	get() = when (this) {
		FavouriteTitleMotion.SHINE_HEART -> R.string.favourites_title_shine
		FavouriteTitleMotion.SHINE_GLITCH -> R.string.favourites_title_glitch
		FavouriteTitleMotion.HEART_TRACE -> R.string.favourites_title_trace
		FavouriteTitleMotion.UNDERLINE -> R.string.favourites_title_underline
		FavouriteTitleMotion.CURTAIN -> R.string.favourites_title_curtain
		FavouriteTitleMotion.WAVE -> R.string.favourites_title_wave
		FavouriteTitleMotion.RIPPLE -> R.string.favourites_title_ripple
		FavouriteTitleMotion.PAGE_TURN -> R.string.favourites_title_page_turn
		FavouriteTitleMotion.INK -> R.string.favourites_title_ink
		FavouriteTitleMotion.RIBBON -> R.string.favourites_title_ribbon
		FavouriteTitleMotion.OFF -> R.string.favourites_title_off
	}

@Composable
internal fun FavouritesTitlePicker(
	preferences: SharedPreferences,
	onDismiss: () -> Unit,
) {
	val saved = remember(preferences) {
		FavouriteTitleMotion.resolve(preferences.getString(FavouriteTitleMotion.KEY, null))
	}
	var draft by rememberSaveable { mutableStateOf(saved) }
	var repeatEnabled by rememberSaveable {
		mutableStateOf(preferences.getBoolean(FavouriteTitleMotion.REPEAT_KEY, false))
	}
	var sample by remember { mutableStateOf<TitleSample?>(null) }
	val context = LocalContext.current
	var enabled by remember { mutableStateOf(context.titleMotionEnabled()) }
	LaunchedEffect(context) {
		val scale = coroutineContext[MotionDurationScale]
		snapshotFlow { scale?.scaleFactor ?: 1f }.collect {
			enabled = it > 0f && context.titleMotionEnabled()
			if (!enabled) sample?.title?.stopMotion()
		}
	}

	fun preview(option: FavouriteTitleMotion) {
		draft = option
		sample?.apply {
			title.motion = option
			if (option.canPlay(enabled)) title.play(this) else title.stopMotion()
		}
	}

	Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
		val colors = MaterialTheme.colorScheme
		val styles = MaterialTheme.typography
		val shape = MaterialTheme.shapes.medium
		Surface(
			Modifier.padding(12.dp).widthIn(max = 480.dp).fillMaxWidth(),
			shape = MaterialTheme.shapes.extraLarge,
			tonalElevation = 6.dp,
		) {
			BoxWithConstraints {
				val compact = maxHeight < 480.dp
				val showTitle = maxHeight >= 360.dp
				val gap = if (compact) 4.dp else 12.dp
				Column(Modifier.padding(horizontal = 16.dp, vertical = gap), Arrangement.spacedBy(gap)) {
					if (showTitle) {
						Text(stringResource(R.string.favourites_title_animation), style = styles.titleLarge)
					}
					Surface(shape = shape, color = colors.surfaceContainerHigh) {
						Column(Modifier.padding(horizontal = 10.dp, vertical = gap)) {
							Row(verticalAlignment = Alignment.CenterVertically) {
								Column(Modifier.weight(1f)) {
									if (!compact) Text(stringResource(R.string.favourites_title_preview), style = styles.labelLarge)
									Text(stringResource(draft.labelRes), style = styles.bodySmall)
								}
								OutlinedButton(onClick = { preview(draft) }, enabled = draft.canPlay(enabled)) {
									Icon(painterResource(R.drawable.ic_refresh), null, Modifier.size(18.dp))
									Text(stringResource(R.string.favourites_title_replay), Modifier.padding(start = 4.dp))
								}
							}
							val accent = colors.primary.toArgb()
							AndroidView(
								factory = { TitleSample(it, accent).also { view -> sample = view } },
								update = { it.title.motion = draft },
								modifier = Modifier.fillMaxWidth().clip(shape).heightIn(min = if (compact) 48.dp else 68.dp),
							)
						}
					}
					if (!compact) Text(stringResource(R.string.favourites_title_choose), style = styles.titleSmall)
					LazyColumn(
						Modifier.weight(1f, fill = false).clip(shape).selectableGroup(),
						state = rememberLazyListState(initialFirstVisibleItemIndex = saved.ordinal),
					) {
						items(FavouriteTitleMotion.entries, key = { it.id }) { option ->
							val selected = draft == option
							Row(
								Modifier.fillMaxWidth()
									.background(if (selected) colors.secondaryContainer else colors.surfaceContainer)
									.selectable(selected, role = Role.RadioButton) { preview(option) }
									.heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 6.dp),
								horizontalArrangement = Arrangement.spacedBy(8.dp),
								verticalAlignment = Alignment.CenterVertically,
							) {
								Text(
									stringResource(option.labelRes), Modifier.weight(1f),
									color = if (selected) colors.onSecondaryContainer else colors.onSurface,
									style = styles.bodyMedium,
								)
								if (option == saved || option == FavouriteTitleMotion.default) {
									val badge = if (option == saved) R.string.favourites_title_applied else R.string.favourites_title_default
									Surface(shape = shape, color = colors.primaryContainer) {
										Text(stringResource(badge), Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = styles.labelSmall)
									}
								}
								RadioButton(selected, onClick = null)
							}
						}
					}
					Row(
						Modifier.fillMaxWidth()
							.toggleable(repeatEnabled, role = Role.Switch) { repeatEnabled = it }
							.heightIn(min = 48.dp).padding(horizontal = 12.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						Text(stringResource(R.string.favourites_title_repeat), Modifier.weight(1f))
						Switch(checked = repeatEnabled, onCheckedChange = null)
					}
					Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
						OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
							Text(stringResource(android.R.string.cancel))
						}
						Button(
							onClick = {
								preferences.edit()
									.putString(FavouriteTitleMotion.KEY, draft.id)
									.putBoolean(FavouriteTitleMotion.REPEAT_KEY, repeatEnabled)
									.apply()
								onDismiss()
							},
							modifier = Modifier.weight(1.5f),
						) {
							Text(stringResource(R.string.favourites_title_apply))
						}
					}
				}
			}
		}
	}
}

private class TitleSample(context: Context, accent: Int) : FrameLayout(context) {
	val title = FavouritesTitleView(context)

	init {
		val glass = context.miyorareViewPaletteFromPreferences()?.neonGlass()
		val density = resources.displayMetrics.density
		val inset = (12 * density).toInt()
		setPadding(inset, 0, inset, 0)
		val backdrop = glass?.surfaceStrong ?: ColorUtils.blendARGB(android.graphics.Color.BLACK, accent, 0.35f)
		setBackgroundColor(ColorUtils.setAlphaComponent(backdrop, 255))
		title.apply {
			setText(R.string.favourites)
			setTextColor(android.graphics.Color.WHITE)
			textSize = MiyorareFavouritesVisualSpec.TITLE_TEXT_SP
			letterSpacing = -0.014f
			includeFontPadding = false
			setTypeface(typeface, Typeface.BOLD)
			setShadowLayer(4.2f * density, 0f, 0f, glass?.selectedGlow ?: accent)
			bindFavouritesHeart(glass?.selectedBorder ?: android.graphics.Color.WHITE)
		}
		addView(title, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.START))
	}
}
