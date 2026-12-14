package org.koitharu.kotatsu.remotelist.ui

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.FutureTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.lnreader.model.LnMangaSource
import org.koitharu.kotatsu.lnreader.model.LnPlugin
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel

class CatalogViewportTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun retainedTitleAndNearestAllowedNeighborKeepTheirOffset() = onMain {
        for (columns in listOf(1, 3)) {
            val fixture = Fixture(columns)
            val old = rows()
            fixture.open(old)
            fixture.viewport.capture(old)
            fixture.show(0)
            fixture.show(1)
            fixture.viewport.capture(old)
            val current = rows(hidden = setOf(2L, 3L))
            fixture.restore(current, 61L)
            fixture.viewport.capture(current)
            fixture.show(0)
            fixture.restore(rows(hidden = setOf(2L, 3L, 61L)), 62L)
            fixture.viewport.detach()
        }
    }

    @Test
    fun novelCatalogRestoresTheTitleAndFallsBackWhenHidden() = onMain {
        val novel = LnMangaSource(
            LnPlugin(
                id = "viewport", name = "Novel", site = "https://example.invalid", lang = "en",
                version = "1", iconUrl = "", imageRequestInit = null, filters = "{}",
                pluginSettings = null, hasParsePage = true, hasResolveUrl = false,
            ),
        )
        assertTrue(novel.isNovelSource)
        for (columns in listOf(1, 3)) {
            val fixture = Fixture(columns)
            val original = rows(source = novel)
            fixture.open(original)
            fixture.viewport.capture(original)
            fixture.show(0)
            val refreshed = rows(hidden = setOf(1L, 2L), source = novel)
            fixture.restore(refreshed, 61L)
            fixture.viewport.capture(refreshed)
            fixture.show(0)
            fixture.restore(rows(hidden = setOf(1L, 2L, 61L), source = novel), 62L)
            fixture.viewport.detach()
        }
    }

    @Test
    fun staleProjectionCannotRestoreAndNewSessionOrDragCancels() = onMain {
        val fixture = Fixture(1)
        val old = rows()
        fixture.open(old)
        fixture.viewport.capture(old)
        fixture.show(0)
        PrivateFavouritesIsolation.withSearchVisibilityMutationSync {
            assertFalse(fixture.viewport.beforeDraw(old))
            assertFalse(fixture.viewport.beforeDraw(rows()))
        }
        assertFalse(fixture.viewport.beforeDraw(old))
        assertEquals(0, fixture.layout.childCount)
        fixture.restore(rows(), 61L)
        fixture.viewport.capture(old)
        fixture.show(0)
        fixture.show(old.size)
        assertTrue(fixture.viewport.beforeDraw(rows(generation = 2L)))
        assertEquals(0, fixture.layout.findFirstVisibleItemPosition())
        fixture.open(old)
        fixture.viewport.capture(old)
        fixture.show(0)
        fixture.viewport.onScrollStateChanged(fixture.list, RecyclerView.SCROLL_STATE_DRAGGING)
        fixture.show(old.size)
        assertTrue(fixture.viewport.beforeDraw(old))
        assertEquals(0, fixture.layout.findFirstVisibleItemPosition())
        fixture.viewport.detach()
    }

    @Test
    fun flatSearchWaitsForTheOriginalTitleDuringPartialPublication() = onMain {
        val fixture = Fixture(1)
        val original = rows()
        fixture.open(original)
        fixture.viewport.capture(original, 42L)
        fixture.show(0)
        val partial = rows(hidden = setOf(61L))
        fixture.show(partial.size)
        assertTrue(fixture.viewport.beforeDraw(partial, 42L, true) { true })
        fixture.show(original.size)
        assertFalse(fixture.viewport.beforeDraw(original, 42L, false) { true })
        fixture.measureAndLayout()
        assertTrue(fixture.viewport.beforeDraw(original, 42L, false) { true })
        fixture.assertOffset(61)
        fixture.viewport.detach()
    }

    @Test
    fun groupedSearchRestoresBothAxesAndPrefersTheOriginalSource() = onMain {
        val titles = rows().filterIsInstance<MangaCompactListModel>().take(20)
        val groups = (0..30).map { ListHeader(it.toString()) }
        val fixture = Fixture(1, nested = true)
        val viewport = CatalogViewport(fixture.list) { row ->
            CatalogViewport.Group("source" to groups.indexOf(row), titles)
        }
        fixture.show(groups.size)
        fixture.layout.scrollToPositionWithOffset(16, -24)
        fixture.measureAndLayout()
        fun inner(row: Int) = (fixture.layout.findViewByPosition(row) as RecyclerView)
            .layoutManager as LinearLayoutManager
        inner(16).scrollToPositionWithOffset(9, -17)
        fixture.measureAndLayout()
        viewport.opening(10L, "source" to 16)
        viewport.capture(groups, 7L)
        fixture.show(0)
        val remaining = groups.drop(2)
        fixture.show(remaining.size)
        repeat(2) {
            assertFalse(viewport.beforeDraw(remaining, 7L, false) { true })
            fixture.measureAndLayout()
        }
        assertTrue(viewport.beforeDraw(remaining, 7L, false) { true })
        fixture.assertOffset(14)
        assertEquals(-17, checkNotNull(inner(14).findViewByPosition(9)).left)
        viewport.detach()
        fixture.viewport.detach()
    }

    private fun onMain(block: () -> Unit) {
        val task = FutureTask<Unit> { block() }
        instrumentation.runOnMainSync(task)
        task.get()
    }

    private fun rows(
        hidden: Set<Long> = emptySet(),
        generation: Long = 1L,
        source: MangaSource = SampleData.manga.source,
    ) = DiscoveryVisibilityList(
        PrivateFavouritesIsolation.searchRevision.value,
        listOf(ListHeader("Catalog")) + (1L..120L).filterNot { it in hidden }.map {
            MangaCompactListModel(SampleData.manga.copy(id = it, source = source), null, "", 0)
        },
        generation,
    )

    private inner class Fixture(columns: Int, nested: Boolean = false) {
        val list = RecyclerView(instrumentation.targetContext)
        val layout = if (columns == 1) LinearLayoutManager(list.context) else GridLayoutManager(list.context, columns)
        val viewport = CatalogViewport(list)
        private var count = 0

        init {
            list.itemAnimator = null
            list.layoutManager = layout
            list.setPadding(0, 12, 0, 8)
            list.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = count
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val view = if (!nested) View(parent.context) else RecyclerView(parent.context).apply {
                        id = org.koitharu.kotatsu.R.id.recyclerView
                        layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                            override fun getItemCount() = 20
                            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                                val card = View(parent.context)
                                card.layoutParams = RecyclerView.LayoutParams(100, 100)
                                return object : RecyclerView.ViewHolder(card) {}
                            }
                            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
                        }
                    }
                    view.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 100)
                    return object : RecyclerView.ViewHolder(view) {}
                }

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
            }
        }

        fun open(rows: DiscoveryVisibilityList) {
            show(rows.size)
            layout.scrollToPositionWithOffset(61, -24)
            measureAndLayout()
            viewport.opening(61L)
            assertOffset(61)
        }

        fun show(size: Int) {
            val previous = count
            count = size
            if (previous > 0) list.adapter!!.notifyItemRangeRemoved(0, previous)
            if (size > 0) list.adapter!!.notifyItemRangeInserted(0, size)
            measureAndLayout()
        }

        fun restore(rows: DiscoveryVisibilityList, id: Long) {
            show(rows.size)
            assertFalse(viewport.beforeDraw(rows))
            measureAndLayout()
            assertTrue(viewport.beforeDraw(rows))
            assertOffset(rows.indexOfFirst { (it as? MangaCompactListModel)?.id == id })
        }

        fun assertOffset(position: Int) {
            val child = checkNotNull(layout.findViewByPosition(position))
            assertEquals(-24, layout.getDecoratedTop(child) - list.paddingTop)
        }

        fun measureAndLayout() {
            val size = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
            list.measure(size, size)
            list.layout(0, 0, 600, 600)
        }
    }
}
