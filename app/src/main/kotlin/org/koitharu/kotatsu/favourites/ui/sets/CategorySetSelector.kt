package org.koitharu.kotatsu.favourites.ui.sets

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.CheckedTextView
import android.widget.TextView
import androidx.appcompat.widget.ListPopupWindow
import androidx.core.graphics.ColorUtils
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.fragment.app.FragmentManager
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.MiyorareViewPalette
import org.koitharu.kotatsu.core.ui.favouritesControlFill
import org.koitharu.kotatsu.core.ui.favouritesControlForeground
import org.koitharu.kotatsu.core.ui.neonGlass
import org.koitharu.kotatsu.core.ui.normalFavouritesSelectedFill
import org.koitharu.kotatsu.core.ui.normalFavouritesControlAccent
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.favourites.data.*
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import kotlin.math.roundToInt

@Composable
fun CategorySetSelector(
	sets: List<FavouriteCategorySetEntity>, active: FavouriteCategorySetEntity?, enabled: Boolean = true,
	onSelect: (FavouriteCategorySetEntity) -> Unit, onManage: (Boolean) -> Unit,
) {
	var expanded by remember { mutableStateOf(false) }
	Box {
		TextButton(onClick = { expanded = true }, enabled = enabled && active != null) {
			Text(stringResource(R.string.category_set_selector, active?.title.orEmpty()))
		}
		DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
			for (set in sets) DropdownMenuItem(
				text = { Text(set.title) },
				modifier = Modifier.semantics { selected = set.setId == active?.setId },
				onClick = { expanded = false; onSelect(set) },
				leadingIcon = if (set.setId == active?.setId) ({ Text("✓") }) else null,
			)
			DropdownMenuItem(text = { Text(stringResource(R.string.category_set_create)) }, onClick = { expanded = false; onManage(true) })
			DropdownMenuItem(text = { Text(stringResource(R.string.category_set_manage)) }, onClick = { expanded = false; onManage(false) })
		}
	}
}

fun showCategorySetMenu(
	anchor: View, manager: FragmentManager, sets: List<FavouriteCategorySetEntity>, activeId: Long?,
	space: FavouriteSpace, onSelect: (FavouriteCategorySetEntity) -> Unit,
) {
	if (!anchor.isEnabled) return
	val palette = anchor.context.miyorareViewPaletteFromPreferences(space == FavouriteSpace.PRIVATE)
	if (palette != null) {
		showModernCategorySetMenu(anchor, sets, activeId, palette, space == FavouriteSpace.PRIVATE, onSelect) { create ->
			showCategorySets(manager, space, create)
		}
		return
	}
	PopupMenu(anchor.context, anchor).apply {
		sets.forEachIndexed { index, set -> menu.add(0, index + 1, index, set.title).apply { isCheckable = true; isChecked = set.setId == activeId } }
		menu.add(1, -1, sets.size, R.string.category_set_create)
		menu.add(1, -2, sets.size + 1, R.string.category_set_manage)
		setOnMenuItemClickListener { item ->
			if (item.itemId > 0) onSelect(sets[item.itemId - 1])
			else showCategorySets(manager, space, item.itemId == -1)
			true
		}
		show()
	}
}

private fun showModernCategorySetMenu(
	anchor: View,
	sets: List<FavouriteCategorySetEntity>,
	activeId: Long?,
	palette: MiyorareViewPalette,
	privateFavourites: Boolean,
	onSelect: (FavouriteCategorySetEntity) -> Unit,
	onManage: (Boolean) -> Unit,
) {
	val context = anchor.context
	val inflater = LayoutInflater.from(context)
	fun dp(value: Int) = (value * anchor.resources.displayMetrics.density).roundToInt()
	val fill = palette.favouritesControlFill(privateFavourites, popup = true)
	val glass = if (privateFavourites) null else palette.neonGlass()
	// Selected rows draw over the popup fill, so use an opaque tonal surface to avoid double blending.
	val selectedFill = if (!privateFavourites) palette.normalFavouritesSelectedFill() else ColorUtils.setAlphaComponent(
		ColorUtils.blendARGB(palette.surfaceContainerHigh, palette.primary, 0.30f), 255,
	)
	val divider = sets.size
	val popup = ListPopupWindow(context).apply {
		anchorView = anchor
		isModal = true
		setDropDownGravity(Gravity.START)
		inputMethodMode = ListPopupWindow.INPUT_METHOD_NOT_NEEDED
		setContentWidth(minOf(dp(if (privateFavourites) 280 else 188), anchor.rootView.width - dp(32)).coerceAtLeast(anchor.width))
		setBackgroundDrawable(GradientDrawable().apply {
			setColor(fill)
			cornerRadius = dp(if (privateFavourites) 16 else 20).toFloat()
			setStroke(dp(1), glass?.border ?: palette.outline)
		})
		setAdapter(object : BaseAdapter() {
			override fun getCount() = sets.size + 3
			override fun getItem(position: Int) = sets.getOrNull(position)
			override fun getItemId(position: Int) = position.toLong()
			override fun areAllItemsEnabled() = false
			override fun isEnabled(position: Int) = position != divider
			override fun getViewTypeCount() = 3
			override fun getItemViewType(position: Int) = when {
				position < divider -> 0
				position == divider -> 1
				else -> 2
			}

			override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
				if (position == divider) return (convertView ?: View(context)).apply {
					layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (privateFavourites) 1 else 7))
					background = if (glass == null) {
						GradientDrawable().apply { setColor(palette.outline) }
					} else InsetDrawable(
						GradientDrawable().apply { setColor(glass.border) },
						dp(14), dp(3), dp(14), dp(3),
					)
					importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
				}
				val set = getItem(position)
				val active = set != null && set.setId == activeId
				val rowFill = if (active) selectedFill else fill
				val foreground = favouritesControlForeground(rowFill)
				val layout = if (set != null) android.R.layout.simple_list_item_multiple_choice
					else android.R.layout.simple_list_item_1
				return ((convertView ?: inflater.inflate(layout, parent, false)) as TextView).apply {
					minimumHeight = dp(if (privateFavourites) 48 else 36)
					if (!privateFavourites) {
						minHeight = dp(36)
						layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
						textSize = 16f
					}
					val horizontal = dp(if (privateFavourites) 16 else 14)
					val vertical = dp(if (privateFavourites) 8 else 4)
					setPaddingRelative(horizontal, vertical, horizontal, vertical)
					text = set?.title ?: context.getText(
						if (position == divider + 1) R.string.category_set_create else R.string.category_set_manage,
					)
					setTextColor(foreground)
					if (this is CheckedTextView) {
						isChecked = active
						checkMarkTintList = ColorStateList.valueOf(if (!privateFavourites && active) palette.normalFavouritesControlAccent() else foreground)
					}
					val rowBackground = GradientDrawable().apply {
						setColor(if (active) selectedFill else Color.TRANSPARENT)
						cornerRadius = dp(12).toFloat()
					}
					background = RippleDrawable(
						ColorStateList.valueOf(ColorUtils.setAlphaComponent(foreground, 36)),
						if (privateFavourites) rowBackground else InsetDrawable(rowBackground, dp(4), dp(1), dp(4), dp(1)),
						null,
					)
					if (!privateFavourites) setPaddingRelative(horizontal, vertical, horizontal, vertical)
				}
			}
		})
	}
	popup.setOnItemClickListener { _, _, position, _ ->
		popup.dismiss()
		if (position < divider) onSelect(sets[position])
		else if (position > divider) onManage(position == divider + 1)
	}
	val anchorListener = object : View.OnAttachStateChangeListener {
		override fun onViewAttachedToWindow(view: View) = Unit
		override fun onViewDetachedFromWindow(view: View) = popup.dismiss()
	}
	popup.setOnDismissListener { anchor.removeOnAttachStateChangeListener(anchorListener) }
	anchor.addOnAttachStateChangeListener(anchorListener)
	popup.show()
	popup.listView?.divider = null
}

fun showCategorySets(
	manager: FragmentManager,
	space: FavouriteSpace,
	create: Boolean = false,
	contentType: FavouriteContentType? = null,
) {
	if (manager.findFragmentByTag("category_sets") != null) return
	CategorySetsDialog().apply {
		arguments = Bundle().apply {
			putInt(EXTRA_FAVOURITE_SPACE, space.dbValue)
			putBoolean("create", create)
			contentType?.let { putString(EXTRA_FAVOURITE_CONTENT_TYPE, it.name) }
		}
	}.show(manager, "category_sets")
}
