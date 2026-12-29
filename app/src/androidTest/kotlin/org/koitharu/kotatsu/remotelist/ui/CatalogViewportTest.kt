package org.koitharu.kotatsu.remotelist.ui

import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.FutureTask
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.parser.EmptyMangaRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.ui.list.PaginationScrollListener
import org.koitharu.kotatsu.list.ui.adapter.MangaListAdapter
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.ErrorFooter
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.lnreader.model.LnMangaSource
import org.koitharu.kotatsu.lnreader.model.LnPlugin
import org.koitharu.kotatsu.parsers.InternalParsersApi
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.search.ui.MangaListActivity
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel

@HiltAndroidTest
class CatalogViewportTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @Inject lateinit var repositories: MangaRepository.Factory
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun pendingTailIsCheckedOnceAfterLayoutWithoutAnotherGesture() = onMain {
        for (columns in listOf(1, 3)) {
            val fixture = Fixture(columns)
            fixture.show(2)
            var requests = 0
            val listener = PaginationScrollListener(4, object : PaginationScrollListener.Callback {
                override val recheckPendingPage = true
                override fun onScrolledToEnd() { requests++ }
            })
            fixture.list.adapter!!.notifyDataSetChanged()
            repeat(8) { listener.onScrolled(fixture.list, 0, 20) }
            assertEquals(0, requests)
            fixture.measureAndLayout()
            repeat(2) { fixture.list.viewTreeObserver.dispatchOnPreDraw() }
            assertEquals(1, requests)
        }
    }

    @Test
    fun scrollingRetriesTheSameRawOffsetThenStopsAtTheEmptyPage(): Unit = runBlocking {
        hilt.inject()
        val offsets = CopyOnWriteArrayList<Int>()
        withCatalog({ offset, _, _ ->
            offsets.add(offset)
            when (offset) {
                0 -> (1..59).toList() + 59
                60 -> {
                    if (offsets.size == 2) withTimeout(10) { awaitCancellation() }
                    (61..120).toList()
                }
                else -> emptyList()
            }
        }) { scenario ->
            val list = scenario.catalog()
            list.awaitRows { cards() == 59 && footer() is LoadingFooter }
            list.scrollToEnd()
            list.awaitRows { cards() == 59 && footer() is ErrorFooter }
            list.scrollToEnd()
            list.awaitRows { findViewHolderForAdapterPosition(adapter!!.itemCount - 1) != null }
            assertEquals(listOf(0, 60), offsets.toList())
            onMain { assertTrue(list.findViewHolderForAdapterPosition(list.adapter!!.itemCount - 1)!!.itemView.performClick()) }
            list.awaitRows { cards() == 119 }
            assertEquals(listOf(0, 60, 60), offsets.toList())
            scenario.recreate()
            val restored = scenario.catalog()
            restored.awaitRows { cards() == 119 }
            restored.scrollToEnd()
            restored.awaitRows { cards() == 119 && footer() is MangaListModel }
            assertEquals(listOf(0, 60, 60, 120), offsets.toList())
            onMain { restored.scrollToPosition(0) }
            restored.awaitRows { findViewHolderForAdapterPosition(0) != null }
            scenario.onActivity { it.catalogModel().onRefresh() }
            restored.awaitRows { cards() == 59 && footer() is LoadingFooter }
            restored.scrollToEnd()
            restored.awaitRows { cards() == 119 }
            assertEquals(listOf(0, 60, 60, 120, 0, 60), offsets.toList())
        }
    }

    @Test
    fun shortCatalogCancelsOldAppendWhenFilterAndSortChange(): Unit = runBlocking {
        hilt.inject()
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val offsets = CopyOnWriteArrayList<Int>()
        withCatalog({ offset, order, query ->
            offsets.add(offset)
            when {
                query.isNullOrEmpty() && offset == 0 -> listOf(1)
                query.isNullOrEmpty() -> try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
                order == SortOrder.UPDATED && offset == 0 -> listOf(2)
                else -> emptyList()
            }
        }) { scenario ->
            val list = scenario.catalog()
            withTimeout(20_000) { started.await() }
            scenario.onActivity {
                val filters = it.catalogModel().filterCoordinator
                filters.setSessionSortOrder(SortOrder.UPDATED)
                filters.set(MangaListFilter(query = "alternate"))
            }
            withTimeout(20_000) { cancelled.await() }
            list.awaitRows {
                (adapter as MangaListAdapter).items.filterIsInstance<MangaListModel>().singleOrNull()?.id == 2L &&
                    footer() == ButtonFooter(R.string.global_search)
            }
            assertEquals(listOf(0, 1, 0, 1), offsets.toList())
        }
    }

    @Test
    fun returningFromDetailsResumesTheTailAndChangingSourceRetiresIt(): Unit = runBlocking {
        hilt.inject()
        val requests = CopyOnWriteArrayList<Int>()
        val started = List(2) { CompletableDeferred<Unit>() }
        val cancelled = List(2) { CompletableDeferred<Unit>() }
        withSource({ offset, _, _ -> if (offset == 0) listOf(20) else emptyList() }) { second ->
            withCatalog({ offset, _, _ ->
                requests.add(offset)
                if (offset == 0) listOf(10) else {
                    val attempt = requests.size - 2
                    started[attempt].complete(Unit)
                    try { awaitCancellation() } finally { cancelled[attempt].complete(Unit) }
                }
            }) { scenario ->
                withTimeout(20_000) { started[0].await() }
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.onActivity { it.catalogModel().pauseListWorkForDetailsHandoff() }
                withTimeout(20_000) { cancelled[0].await() }
                scenario.moveToState(Lifecycle.State.RESUMED)
                withTimeout(20_000) { started[1].await() }
                scenario.onActivity {
                    MangaListActivity::class.java.getDeclaredMethod("reloadList", MangaSource::class.java)
                        .apply { isAccessible = true }.invoke(it, second)
                    it.supportFragmentManager.executePendingTransactions()
                }
                withTimeout(20_000) { cancelled[1].await() }
                scenario.catalog().awaitRows { cards() == 1 && (footer() as? MangaListModel)?.id == 20L }
                assertEquals(listOf(0, 1, 1), requests.toList())
            }
        }
    }

    private fun MangaListActivity.catalogModel() = ViewModelProvider(
        checkNotNull(supportFragmentManager.findFragmentById(R.id.container)),
    )[RemoteListViewModel::class.java]

    private fun ActivityScenario<MangaListActivity>.catalog(): RecyclerView {
        lateinit var list: RecyclerView
        onActivity { activity ->
            list = checkNotNull(activity.supportFragmentManager.findFragmentById(R.id.container))
                .requireView().findViewById(R.id.recyclerView)
        }
        return list
    }

    private fun RecyclerView.cards() = (adapter as MangaListAdapter).items.count { it is MangaListModel }
    private fun RecyclerView.footer() = (adapter as MangaListAdapter).items.lastOrNull()
    private fun RecyclerView.scrollToEnd() = onMain {
        repeat(4) { scrollToPosition(adapter!!.itemCount - 1) }
    }

    private suspend fun RecyclerView.awaitRows(ready: RecyclerView.() -> Boolean) = withTimeout(20_000) {
        while (!withContext(Dispatchers.Main) { !isLayoutRequested && !hasPendingAdapterUpdates() && ready() }) delay(16)
    }

    private suspend fun withCatalog(
        page: suspend (Int, SortOrder?, String?) -> List<Int>,
        test: suspend (ActivityScenario<MangaListActivity>) -> Unit,
    ) = withSource(page) { source ->
        val intent = AppRouter.listIntent(instrumentation.targetContext, source, null, null)
        ActivityScenario.launch<MangaListActivity>(intent).use { test(it) }
    }

    @OptIn(InternalParsersApi::class)
    private suspend fun withSource(
        page: suspend (Int, SortOrder?, String?) -> List<Int>,
        test: suspend (MangaSource) -> Unit,
    ) {
        val source = MissingMangaSource("CATALOG_${System.nanoTime()}")
        val usage = instrumentation.targetContext.getSharedPreferences("source_usage", 0)
        check(!usage.contains(source.name))
        val repo = object : EmptyMangaRepository(source) {
            override suspend fun getFilterOptions() = MangaListFilterOptions()
            override suspend fun getList(offset: Int, order: SortOrder?, filter: MangaListFilter?) =
                page(offset, order, filter?.query).map {
                    SampleData.manga.copy(id = it.toLong(), source = source, title = "Title $it", url = "/$it",
                        contentRating = null, tags = emptySet(), coverUrl = null, largeCoverUrl = null)
                }
        }
        @Suppress("UNCHECKED_CAST")
        val cache = MangaRepository.Factory::class.java.getDeclaredField("cache")
            .apply { isAccessible = true }.get(repositories) as MutableMap<MangaSource, WeakReference<MangaRepository>>
        val before = cache.put(source, WeakReference<MangaRepository>(repo))
        try {
            test(source)
        } finally {
            val installed = cache[source]?.get()
            if (before == null) cache.remove(source) else cache[source] = before
            check(usage.edit().remove(source.name).commit() && !usage.contains(source.name))
            check(cache[source] === before)
            check(installed === repo)
        }
    }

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
