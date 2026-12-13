package org.koitharu.kotatsu.remotelist.ui

import android.graphics.Rect
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.MangaListModel

/**
 * One instance per Normal source view. The listing generation identifies the query, filters and
 * sort within that source, including A -> B -> A. Never retain cards or use an old ID for actions.
 */
internal class CatalogViewport(private val list: RecyclerView) : RecyclerView.OnScrollListener() {
    private class Anchor(val generation: Long, val offset: Int, val candidates: LongArray)

    private var openedId: Long? = null
    private var pending: Anchor? = null
    private var restoring = false
    private val bounds = Rect()

    init {
        list.addOnScrollListener(this)
    }

    fun opening(id: Long) {
        openedId = id
    }

    fun capture(rows: DiscoveryVisibilityList) {
        // A second clear can arrive between the commit and the layout that applies our offset.
        restoring = false
        if (pending != null) return
        val generation = rows.listingGeneration ?: return
        val layout = list.layoutManager as? LinearLayoutManager ?: return
        val first = layout.findFirstVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION) return
        val last = layout.findLastVisibleItemPosition()
        val visible = first..last
        val position = openedId?.let { id ->
            visible.firstOrNull { (rows.getOrNull(it) as? MangaListModel)?.id == id }
        } ?: visible.firstOrNull { rows.getOrNull(it) is MangaListModel } ?: return
        val child = layout.findViewByPosition(position) ?: return
        layout.getDecoratedBoundsWithMargins(child, bounds)
        val offset = bounds.top - list.paddingTop
        // Keep only opaque IDs in order of distance, preferring the next title on ties.
        val ids = LongArray(rows.size)
        var count = 0
        fun remember(index: Int) {
            val row = rows.getOrNull(index) as? MangaListModel ?: return
            ids[count++] = row.id
        }
        remember(position)
        for (distance in 1..maxOf(position, rows.lastIndex - position)) {
            remember(position + distance)
            remember(position - distance)
        }
        pending = Anchor(generation, offset, ids.copyOf(count))
    }

    /** Called after adapter commit and layout, inside the existing visibility pre-draw guard. */
    fun beforeDraw(rows: DiscoveryVisibilityList): Boolean {
        val anchor = pending ?: return true
        if (!rows.isCurrent) return false
        if (anchor.generation != rows.listingGeneration) {
            cancel()
            return true
        }
        if (list.isLayoutSuppressed || list.width == 0 || list.height == 0) return true
        if (list.hasPendingAdapterUpdates() || list.isLayoutRequested) return false
        if (restoring) {
            cancel()
            return true
        }
        val layout = list.layoutManager as? LinearLayoutManager ?: return true
        val positions = HashMap<Long, Int>()
        rows.forEachIndexed { index, row ->
            if (row is MangaListModel) positions[row.id] = index
        }
        val id = anchor.candidates.firstOrNull { it in positions }
        if (id == null) {
            cancel()
            return true
        }
        if (!rows.isCurrent) return false
        restoring = true
        layout.scrollToPositionWithOffset(positions.getValue(id), anchor.offset)
        return false // Do not draw a frame at the top before the requested layout.
    }

    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
        if (newState == RecyclerView.SCROLL_STATE_DRAGGING) cancel()
    }

    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
        // RecyclerView also reports (0, 0) on layout changes, including an empty adapter.
        if (dx != 0 || dy != 0) cancel()
    }

    fun cancel() {
        openedId = null
        pending = null
        restoring = false
    }

    fun detach() {
        cancel()
        list.removeOnScrollListener(this)
    }
}
