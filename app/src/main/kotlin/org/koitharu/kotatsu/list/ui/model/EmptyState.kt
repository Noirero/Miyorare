package org.koitharu.kotatsu.list.ui.model

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

data class EmptyState(
	@DrawableRes val icon: Int,
	@StringRes val textPrimary: Int,
	@StringRes val textSecondary: Int,
	val reason: Reason,
) : ListModel {

	interface Reason {
		@get:StringRes val actionStringRes: Int
	}

	private data class Label(override val actionStringRes: Int) : Reason

	constructor(
		@DrawableRes icon: Int,
		@StringRes textPrimary: Int,
		@StringRes textSecondary: Int,
		@StringRes actionStringRes: Int,
	) : this(icon, textPrimary, textSecondary, Label(actionStringRes))

	@get:StringRes val actionStringRes: Int get() = reason.actionStringRes

	override fun areItemsTheSame(other: ListModel): Boolean {
		return other is EmptyState
	}
}
