package org.koitharu.kotatsu.tracker.ui.feed

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.groupByDateBucket
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.domain.QuickFilterListener
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.QuickFilter
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.TipModel
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.tracker.domain.FeedAction
import org.koitharu.kotatsu.tracker.domain.TrackingRepository
import org.koitharu.kotatsu.tracker.domain.UpdatesListQuickFilter
import org.koitharu.kotatsu.tracker.domain.model.TrackingLogItem
import org.koitharu.kotatsu.tracker.ui.feed.model.FeedItem
import org.koitharu.kotatsu.tracker.work.TrackWorker
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

private const val PAGE_SIZE = 20

@HiltViewModel
class FeedViewModel @Inject constructor(
	private val settings: AppSettings,
	private val repository: TrackingRepository,
	private val scheduler: TrackWorker.Scheduler,
	private val mangaListMapper: MangaListMapper,
	private val quickFilter: UpdatesListQuickFilter,
	private val session: javax.inject.Provider<PrivateFavouritesSession>,
	savedStateHandle: SavedStateHandle,
) : BaseViewModel(), QuickFilterListener by quickFilter {

	// Only the main bottom tab is a Normal Feed. PrivateWorkspace passes its own explicit argument.
	val favouriteSpace = when {
		savedStateHandle.get<Boolean>(AppRouter.KEY_IS_BOTTOMTAB) == true -> FavouriteSpace.NORMAL
		savedStateHandle.get<Int>(EXTRA_FAVOURITE_SPACE) == FavouriteSpace.PRIVATE.dbValue -> FavouriteSpace.PRIVATE
		else -> error("Missing Feed destination")
	}

	init {
		quickFilter.isStateFilterEnabled = false
	}

	private val limit = MutableStateFlow(PAGE_SIZE)
	private val isReady = AtomicBoolean(false)
	private val expandedIds = MutableStateFlow<Set<Long>>(emptySet())

	val isRunning = (if (favouriteSpace == FavouriteSpace.PRIVATE) flowOf(false) else scheduler.observeIsRunning())
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Lazily, false)

	val onActionDone = MutableEventFlow<ReversibleAction>()

	val isSwipeGesturesEnabled = settings.observeAsFlow(AppSettings.KEY_FEED_SWIPE_GESTURES) {
		isFeedSwipeGesturesEnabled
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, settings.isFeedSwipeGesturesEnabled)

	@Suppress("USELESS_CAST")
	val content = combine(
		combine(limit, quickFilter.appliedOptions.combineWithSettings(), ::Pair)
			.flatMapLatest { (pageLimit, filters) ->
				repository.observeTrackingLog(pageLimit, filters, favouriteSpace).map { filters to it }
			},
		combine(
			settings.observeAsFlow(AppSettings.KEY_TIPS_CLOSED) { isTipEnabled(TIP_GESTURES) },
			isSwipeGesturesEnabled,
		) { tip, swipe -> tip && swipe },
		expandedIds,
	) { (filters, list), isTipVisible, expanded ->
		// Render the selected state from the same query snapshot as the visible notifications.
		val unreadOnly = ListFilterOption.Macro.FEED_UNREAD in filters
		val result = ArrayList<ListModel>((list.size * 1.4).toInt().coerceAtLeast(3))
		if (list.isNotEmpty() && isTipVisible) {
			result += gesturesTip
		}
		// The Feed-specific visibility control remains reachable even when optional category
		// quick filters are disabled, and when the current query returns no rows.
		val unreadChip = ChipsView.ChipModel(
			titleResId = R.string.unread,
			icon = R.drawable.ic_updated,
			isChecked = unreadOnly,
			data = ListFilterOption.Macro.FEED_UNREAD,
		)
		result += QuickFilter(listOf(unreadChip) + quickFilter.filterItem(filters)?.items.orEmpty())
		isReady.set(list.isNotEmpty())
		if (list.isEmpty()) {
			result += EmptyState(
				icon = R.drawable.ic_empty_feed,
				textPrimary = if (unreadOnly) R.string.feed_unread_empty else R.string.text_feed_holder_primary,
				textSecondary = if (unreadOnly) R.string.feed_unread_empty_hint else R.string.text_feed_holder,
				actionStringRes = 0,
			)
		} else {
			list.mapListTo(result, expanded)
		}
		result as List<ListModel>
	}.catch { e ->
		emit(listOf(e.toErrorState(canRetry = false)))
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState))

	init {
		if (favouriteSpace == FavouriteSpace.NORMAL) {
			launchJob(Dispatchers.Default) { repository.gcNormal() }
		}
	}

	internal suspend fun captureAction(): FeedAction = when (favouriteSpace) {
		FavouriteSpace.NORMAL -> FeedAction.Normal
		FavouriteSpace.PRIVATE -> repository.privateFeedAction(session.get().Access())
	}

	internal fun clearFeed(action: FeedAction, clearCounters: Boolean) {
		if (action.space != favouriteSpace) return
		launchLoadingJob(Dispatchers.Default) {
			repository.clearFeed(action, clearCounters)
			onActionDone.call(ReversibleAction(R.string.updates_feed_cleared, null))
		}
	}

	fun requestMoreItems() {
		if (isReady.compareAndSet(true, false)) {
			limit.value += PAGE_SIZE
		}
	}

	fun update() {
		if (favouriteSpace == FavouriteSpace.NORMAL) scheduler.startNow()
	}

	fun stopUpdate() {
		if (favouriteSpace != FavouriteSpace.NORMAL) return
		launchJob(Dispatchers.Default) { scheduler.stopNow() }
	}

	fun markAsRead(item: FeedItem) = markAsRead(setOf(item.id))

	fun markAsRead(ids: Set<Long>) {
		launchJob {
			val handle = repository.markLogsRead(ids, captureAction()) ?: return@launchJob
			onActionDone.call(ReversibleAction(R.string.marked_as_read, handle))
		}
	}

	fun markAsUnread(item: FeedItem) = markAsUnread(setOf(item.id))

	fun markAsUnread(ids: Set<Long>) {
		launchJob {
			val handle = repository.markLogsUnread(ids, captureAction()) ?: return@launchJob
			onActionDone.call(ReversibleAction(R.string.marked_as_unread, handle))
		}
	}

	fun remove(ids: Set<Long>) {
		launchJob {
			val handle = repository.removeLogs(ids, captureAction()) ?: return@launchJob
			onActionDone.call(ReversibleAction(R.string.feed_entry_removed, handle))
		}
	}

	fun remove(item: FeedItem) = remove(setOf(item.id))

	fun dismissGesturesTip() {
		settings.closeTip(TIP_GESTURES)
	}

	fun toggleExpanded(item: FeedItem) {
		expandedIds.update { current ->
			if (item.id in current) current - item.id else current + item.id
		}
	}

	// Collapses any expanded "N new chapters" entries back to their summary form, called when the
	// feed screen is left so the expansion never survives a return visit.
	fun collapseAll() {
		expandedIds.update { if (it.isEmpty()) it else emptySet() }
	}

	private suspend fun List<TrackingLogItem>.mapListTo(destination: MutableList<ListModel>, expandedIds: Set<Long>) {
		val feedItems = map { mangaListMapper.toFeedItem(it) }
		val bucketedItems = zip(feedItems).groupByDateBucket(instantOf = { it.first.createdAt })
		for ((date, items) in bucketedItems) {
			destination += if (date != null) {
				ListHeader(date)
			} else {
				ListHeader(R.string.unknown)
			}
			val lastIndex = items.lastIndex
			items.forEachIndexed { index, (_, feedItem) ->
				val position = when {
					items.size == 1 -> FeedItem.GroupPosition.SINGLE
					index == 0 -> FeedItem.GroupPosition.FIRST
					index == lastIndex -> FeedItem.GroupPosition.LAST
					else -> FeedItem.GroupPosition.MIDDLE
				}
				destination += feedItem.copy(groupPosition = position, isExpanded = feedItem.id in expandedIds)
			}
		}
	}

	private fun Flow<Set<ListFilterOption>>.combineWithSettings(): Flow<Set<ListFilterOption>> = combine(
		settings.observeAsFlow(AppSettings.KEY_DISABLE_NSFW) { isNsfwContentDisabled },
	) { filters, skipNsfw ->
		if (skipNsfw) {
			filters + ListFilterOption.SFW
		} else {
			filters
		}
	}

	private companion object {

		const val TIP_GESTURES = "feed_gestures"

		val gesturesTip = TipModel(
			key = TIP_GESTURES,
			title = R.string.feed_gestures_tip_title,
			text = R.string.feed_gestures_tip,
			icon = R.drawable.ic_gesture_horizontal,
			primaryButtonText = 0,
			secondaryButtonText = 0,
			isClosable = true,
		)
	}
}
