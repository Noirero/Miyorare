package org.koitharu.kotatsu.remotelist.ui

import android.graphics.Rect
import android.view.View
import org.koitharu.kotatsu.list.ui.model.ListModel
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.MangaListModel

/**
 * One instance per Normal discovery view. The listing generation identifies the query, filters and
 * sort within that source, including A -> B -> A. Never retain cards or use an old ID for actions.
 */
internal class CatalogViewport(
    private val list: RecyclerView,
    private val group: (ListModel) -> Group? = { null },
) : RecyclerView.OnScrollListener() {
    class Group(val key: Pair<String, Int>, val titles: List<MangaListModel>)
    private data class Key(val group: Pair<String, Int>?, val id: Long)
    private class Target(val key: Key, val row: Int, val column: Int = -1)
    private var openedGroup: Pair<String, Int>? = null
    private var horizontalOffset = 0
    private var horizontalRequested = false
    private var watched: RecyclerView? = null
    private class Anchor(val generation: Long, val offset: Int, val candidates: List<Key>)

    private var openedId: Long? = null
    private var pending: Anchor? = null
    private var restoring = false
    private val bounds = Rect()

    init {
        list.addOnScrollListener(this)
    }

    fun opening(id: Long, groupKey: Pair<String, Int>? = null) {
        openedGroup = groupKey
        openedId = id
    }

    private fun targets(rows: List<ListModel>) = buildList {
        rows.forEachIndexed { row, item ->
            if (item is MangaListModel) add(Target(Key(null, item.id), row))
            else group(item)?.let { section ->
                section.titles.forEachIndexed { column, title ->
                    add(Target(Key(section.key, title.id), row, column))
                }
            }
        }
    }

    private fun nested(view: View) = view.findViewById<RecyclerView>(org.koitharu.kotatsu.R.id.recyclerView)

    fun capture(rows: DiscoveryVisibilityList) {
        capture(rows, rows.listingGeneration ?: return)
    }

    fun capture(rows: List<ListModel>, generation: Long) {
        restoring = false
        horizontalRequested = false
        if (pending != null) return
        val layout = list.layoutManager as? LinearLayoutManager ?: return
        val first = layout.findFirstVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION) return
        val visible = first..layout.findLastVisibleItemPosition()
        val titles = targets(rows)
        fun visibleTitle(target: Target): Boolean {
            if (target.row !in visible) return false
            if (target.column < 0) return true
            val child = layout.findViewByPosition(target.row) ?: return false
            val inner = nested(child)?.layoutManager as? LinearLayoutManager ?: return false
            return target.column in inner.findFirstVisibleItemPosition()..inner.findLastVisibleItemPosition()
        }
        val opened = titles.indexOfFirst { it.key.id == openedId && it.key.group == openedGroup && visibleTitle(it) }
        val position = if (opened >= 0) opened else titles.indexOfFirst(::visibleTitle)
        val target = titles.getOrNull(position) ?: return
        val child = layout.findViewByPosition(target.row) ?: return
        layout.getDecoratedBoundsWithMargins(child, bounds)
        val offset = bounds.top - list.paddingTop
        horizontalOffset = 0
        if (target.column >= 0) {
            val inner = nested(child) ?: return
            val manager = inner.layoutManager ?: return
            manager.getDecoratedBoundsWithMargins(manager.findViewByPosition(target.column) ?: return, bounds)
            horizontalOffset = if (inner.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                inner.width - inner.paddingRight - bounds.right
            } else bounds.left - inner.paddingLeft
            watch(inner)
        }
        val keys = buildList {
            add(target.key)
            for (distance in 1..maxOf(position, titles.lastIndex - position)) {
                titles.getOrNull(position + distance)?.let { add(it.key) }
                titles.getOrNull(position - distance)?.let { add(it.key) }
            }
        }
        pending = Anchor(generation, offset, keys)
    }

    private fun watch(inner: RecyclerView?) {
        if (inner === watched) return
        watched?.removeOnScrollListener(this)
        watched = inner
        inner?.addOnScrollListener(this)
    }

    fun beforeDraw(rows: DiscoveryVisibilityList): Boolean =
        beforeDraw(rows, rows.listingGeneration, false) { rows.isCurrent }

    fun beforeDraw(rows: List<ListModel>, generation: Long?, loading: Boolean, valid: () -> Boolean): Boolean {
        val anchor = pending ?: return true
        if (!valid()) return false
        if (anchor.generation != generation) {
            cancel()
            return true
        }
        if (list.isLayoutSuppressed || list.width == 0 || list.height == 0) return true
        if (list.hasPendingAdapterUpdates() || list.isLayoutRequested) return false
        val layout = list.layoutManager as? LinearLayoutManager ?: return true
        val positions = targets(rows).associateBy { it.key }
        val target = anchor.candidates.firstNotNullOfOrNull { positions[it] }
        if (target == null || (loading && target.key != anchor.candidates.first())) {
            if (!loading) cancel()
            return true
        }
        if (!valid()) return false
        if (!restoring) {
            restoring = true
            layout.scrollToPositionWithOffset(target.row, anchor.offset)
            return false
        }
        if (target.column >= 0 && !horizontalRequested) {
            val inner = layout.findViewByPosition(target.row)?.let(::nested)
            val manager = inner?.layoutManager as? LinearLayoutManager
            if (inner != null && manager != null) {
                watch(inner)
                horizontalRequested = true
                manager.scrollToPositionWithOffset(target.column, horizontalOffset)
                return false
            }
        }
        cancel()
        return true
    }

    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
        if (newState == RecyclerView.SCROLL_STATE_DRAGGING) cancel()
    }

    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
        // RecyclerView also reports (0, 0) on layout changes, including an empty adapter.
        if (dx != 0 || dy != 0) cancel()
    }

    fun cancel() {
        watch(null)
        openedGroup = null
        openedId = null
        pending = null
        restoring = false
    }

    fun detach() {
        cancel()
        list.removeOnScrollListener(this)
    }
}
