package org.koitharu.kotatsu.favourites.ui.list

import android.content.Context
import android.content.DialogInterface
import android.widget.CheckedTextView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.choiceTints
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.TransferCategory
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

internal fun transferChooser(
	context: Context,
	source: FavouriteSpace,
	categories: List<TransferCategory>,
	onConfirm: (Set<Long>) -> Unit,
): AlertDialog {
	val toPrivate = source == FavouriteSpace.NORMAL
	val palette = context.miyorareViewPaletteFromPreferences(privateFavourites = !toPrivate)
	val text = palette?.onSurface ?: context.getThemeColor(materialR.attr.colorOnSurface)
	val accent = palette?.primary ?: context.getThemeColor(appcompatR.attr.colorPrimary)
	val indicator = choiceTints(accent, palette?.onSurfaceVariant ?: context.getThemeColor(materialR.attr.colorOnSurfaceVariant), text)
	val labels = categories.map { context.getString(R.string.transfer_category_label, it.setTitle, it.title) }
	val selected = BooleanArray(categories.size)
	val dialog = MaterialAlertDialogBuilder(context)
		.setTitle(if (toPrivate) R.string.private_transfer_choose_category_title else R.string.normal_transfer_choose_category_title)
		.setMultiChoiceItems(labels.toTypedArray(), selected) { _, which, checked -> selected[which] = checked }
		.setNegativeButton(android.R.string.cancel, null)
		.setPositiveButton(android.R.string.ok) { _, _ ->
			val ids = categories.mapIndexedNotNullTo(LinkedHashSet()) { index, category -> category.id.takeIf { selected[index] } }
			if (ids.isEmpty()) {
				val message = if (toPrivate) R.string.private_transfer_select_category else R.string.normal_transfer_select_category
				Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
			} else onConfirm(ids)
		}.create()
	dialog.setOnShowListener {
		dialog.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(accent)
		dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setTextColor(accent)
		dialog.findViewById<TextView>(appcompatR.id.alertTitle)?.setTextColor(text)
		val list = dialog.listView
		list.setBackgroundColor(palette?.surfaceContainer ?: context.getThemeColor(materialR.attr.colorSurfaceContainer))
		fun styleRows() {
			for (row in list.children.filterIsInstance<CheckedTextView>()) {
				row.setTextColor(text)
				if (row.maxLines == 1) row.setSingleLine(false)
				if (row.checkMarkDrawable != null) row.checkMarkTintList = indicator else row.compoundDrawableTintList = indicator
			}
		}
		styleRows()
		list.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> styleRows() }
	}
	return dialog
}
