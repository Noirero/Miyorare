package org.koitharu.kotatsu.list.ui.adapter

import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.EmptyState

interface ListStateHolderListener {

	fun onRetryClick(error: Throwable)

	fun onSecondaryErrorActionClick(error: Throwable) = Unit

	fun onEmptyActionClick()

	fun onEmptyActionClick(item: EmptyState) = onEmptyActionClick()

	fun onFooterButtonClick() = Unit

	fun onFooterButtonClick(item: ButtonFooter) = onFooterButtonClick()
}
