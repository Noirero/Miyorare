package org.koitharu.kotatsu.favourites.ui.container

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.list.ui.model.ListModel

// Identity distinguishes two visits to the same shelf and two successive Hide actions.
internal class LocalShortcut(val type: FavouriteContentType, val visible: Boolean = true)

internal fun MutableStateFlow<LocalShortcut?>.hideShortcut(selected: StateFlow<FavouriteContentType>): (() -> Unit)? {
	val type = selected.value
	val visit = value?.takeIf { it.visible && it.type == type } ?: return null
	val hidden = LocalShortcut(type, visible = false)
	if (!compareAndSet(visit, hidden)) return null
	// The snackbar can outlive a Manga/Novel switch within the same visit.
	return { if (selected.value == type) compareAndSet(hidden, visit) }
}

internal data class FavouriteTabs(
	val type: FavouriteContentType,
	val setId: Long,
	val items: List<FavouriteTabModel>,
)

// Counts can still be arriving. Only the selected destination matters for the launch frame.
internal fun FavouriteTabs.matchesLaunchPage(
	latest: FavouriteTabs?,
	activeSetId: Long?,
	activeType: FavouriteContentType,
	position: Int,
	pending: PendingCategoryRestore?,
): Boolean {
	if (setId != activeSetId || type != activeType || latest?.setId != setId || latest.type != type) return false
	if (pending != null) {
		if (!pending.targetCommitted || pending.type != type || (pending.setId != null && pending.setId != setId)) return false
		if (latest.items.any { it.id == pending.categoryId }) return false
	}
	if (items.isEmpty()) return latest.items.isEmpty()
	val category = items.getOrNull(position) ?: return false
	return latest.items.getOrNull(position)?.id == category.id
}

/**
 * A category restore waiting for its target Set's tabs to commit.
 *
 * The restore is bound to the Set it is heading to and to a snapshot of the remembered
 * category taken when the switch was requested. A tab list from any other Set (for
 * example a late count emission from the Set being left) must neither complete the
 * restore nor overwrite the remembered category with its fallback page. [setId] is
 * null only before the first Set selection is known, when the first committed tab
 * list is the restore target by construction.
 *
 * [targetCommitted] records that the target Set's tabs have committed without the
 * snapshot category (it belongs to another Set, or was deleted), so the pager is
 * showing a fallback page while the snapshot is preserved for a later return.
 */
internal data class PendingCategoryRestore(
	val type: FavouriteContentType,
	val setId: Long?,
	val categoryId: Long,
	val targetCommitted: Boolean = false,
)

internal sealed interface CategoryRestoreDecision {

	/** No restore is pending: clamp the pager and remember the current category. */
	data object RememberCurrent : CategoryRestoreDecision

	/** The committed tabs are not the restore target: keep the pending restore and the memory untouched. */
	data object KeepPending : CategoryRestoreDecision

	/** The target Set committed without the snapshot category: keep it pending on the fallback page. */
	data class KeepPendingOnFallback(val pending: PendingCategoryRestore) : CategoryRestoreDecision

	/** The target Set committed with the snapshot category at [index]: restore it and clear the pending state. */
	data class Restore(val index: Int) : CategoryRestoreDecision
}

internal fun resolveCategoryRestore(
	pending: PendingCategoryRestore?,
	tabs: FavouriteTabs,
): CategoryRestoreDecision {
	if (pending == null) return CategoryRestoreDecision.RememberCurrent
	if (pending.type != tabs.type) return CategoryRestoreDecision.KeepPending
	if (pending.setId != null && pending.setId != tabs.setId) return CategoryRestoreDecision.KeepPending
	val index = tabs.items.indexOfFirst { it.id == pending.categoryId }
	return if (index >= 0) {
		CategoryRestoreDecision.Restore(index)
	} else {
		CategoryRestoreDecision.KeepPendingOnFallback(pending.copy(targetCommitted = true))
	}
}

/**
 * Follow an active-Set change that happened after this restore was bound.
 *
 * A combined content-type and Set change can bind the restore to the previous
 * Set: the type observer runs before the asynchronous active-Set selection
 * propagates. When the active Set then changes, the restore must follow it,
 * or the target Set's tabs are rejected as another Set's list forever and the
 * pager stays on the fallback page with the memory intact. Retargeting only
 * on an actual active-Set change keeps a restore already bound to its target
 * (for example by the Set menu) rejecting late tab lists from the Set being
 * left. The target has not committed yet under its new identity, so the
 * fallback marker resets.
 */
internal fun PendingCategoryRestore.retargetedTo(setId: Long): PendingCategoryRestore =
	if (this.setId == setId) this else copy(setId = setId, targetCommitted = false)

/**
 * Whether a page selection is the user choosing a category while a restore is
 * retained on a fallback page. Such a choice cancels the pending restore and is
 * remembered normally. Programmatic selections (restore, clamp, removed-category
 * fallback) never cancel, and selections before the target Set has committed are
 * still part of the switch itself.
 */
internal fun PendingCategoryRestore?.isCancelledByPageSelection(programmatic: Boolean): Boolean =
	!programmatic && this?.targetCommitted == true

data class FavouriteTabModel(
	val id: Long,
	val title: String?,
	val count: Int,
) : ListModel {

	override fun areItemsTheSame(other: ListModel): Boolean {
		return other is FavouriteTabModel && other.id == id
	}
}
