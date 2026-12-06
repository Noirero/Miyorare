package org.koitharu.kotatsu.search.ui.multi

/** Presentation facts from the active, policy-filtered remote plan, not a grant of visibility. */
internal enum class GlobalSearchRemoteAvailability {
	UNKNOWN, LOCAL_ONLY, NO_ELIGIBLE_SOURCES, FILTERED_OUT, SELECTED, FAILED,
}

internal data class GlobalSearchRemotePlanState(
	val availability: GlobalSearchRemoteAvailability,
	val selectedCount: Int = 0,
) {
	fun allRemoteFailed(loading: Boolean, failedCount: Int): Boolean =
		!loading && availability == GlobalSearchRemoteAvailability.SELECTED &&
			selectedCount > 0 && failedCount == selectedCount

	companion object {
		fun fromSources(eligibleCount: Int, selectedCount: Int): GlobalSearchRemotePlanState =
			GlobalSearchRemotePlanState(
				when {
					eligibleCount == 0 -> GlobalSearchRemoteAvailability.NO_ELIGIBLE_SOURCES
					selectedCount == 0 -> GlobalSearchRemoteAvailability.FILTERED_OUT
					else -> GlobalSearchRemoteAvailability.SELECTED
				},
				selectedCount,
			)
	}
}
