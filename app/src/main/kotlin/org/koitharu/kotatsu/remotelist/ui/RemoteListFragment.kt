package org.koitharu.kotatsu.remotelist.ui

import android.os.Bundle
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.appcompat.view.ActionMode
import androidx.core.view.MenuProvider
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import org.koitharu.kotatsu.core.ui.list.fastscroll.FastScroller
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.browser.BrowserActivity
import org.koitharu.kotatsu.core.model.NovelSourceCapability
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.supportsNovelCapability
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.ui.util.MenuInvalidator
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.getCauseUrl
import org.koitharu.kotatsu.core.util.ext.isHttpUrl
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.withArgs
import org.koitharu.kotatsu.databinding.FragmentListBinding
import org.koitharu.kotatsu.filter.ui.FilterCoordinator
import org.koitharu.kotatsu.list.ui.MangaListFragment
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.lnreader.model.LnMangaSource
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.tsuki.model.TsukiMangaSource
import org.koitharu.kotatsu.tsuki.model.TsukiPluginProvider
import org.koitharu.kotatsu.tsuki.runtime.TsukiPluginRuntime
import javax.inject.Inject
import javax.inject.Provider

@AndroidEntryPoint
class RemoteListFragment : MangaListFragment(), FilterCoordinator.Owner {

    @Inject
    lateinit var tsukiRuntimeProvider: Provider<TsukiPluginRuntime>

    override val viewModel by viewModels<RemoteListViewModel>()
    override val guardsDiscoveryVisibility: Boolean get() = viewModel.discoveryEnabled
    internal val hideLibraryEnabled: Boolean get() = viewModel.hideLibraryEnabled

    override val filterCoordinator: FilterCoordinator
        get() = viewModel.filterCoordinator

    private var miyorareSourceWebViewUrl: String? = null

    private val canUseSourceFilters: Boolean
        get() = !viewModel.source.isNovelSource ||
            viewModel.source.supportsNovelCapability(NovelSourceCapability.FILTERS)

    /**
     * Prefer the extension-defined browser/home URL. Some extensions intentionally use a different
     * API/backend baseUrl for catalogue calls, and opening that endpoint in a WebView can render an
     * empty/black page. Older extensions inherit getHomeUrl() = baseUrl, so this remains compatible.
     */
    private val sourceWebViewUrl: String?
        get() = when (val source = viewModel.source.unwrap()) {
            is MihonMangaSource -> (source.catalogueSource as? HttpSource)?.let { httpSource ->
                runCatching { httpSource.getHomeUrl().trim() }
                    .getOrNull()
                    ?.takeIf { it.isHttpUrl() }
                    ?: httpSource.baseUrl.trim().takeIf { it.isHttpUrl() }
            }
            is LnMangaSource -> source.plugin.site.trim().takeIf { it.isHttpUrl() }
            is TsukiMangaSource -> miyorareSourceWebViewUrl
                .takeIf { source.plugin.provider == TsukiPluginProvider.MIYORARE }
            else -> null
        }

    private var viewport: CatalogViewport? = null

    internal override fun beforeDiscoveryClear(rows: DiscoveryVisibilityList) {
        viewport?.capture(rows)
    }

    internal override fun beforeDiscoveryDraw(rows: DiscoveryVisibilityList): Boolean =
        viewport?.beforeDraw(rows) ?: true

    override fun onFastScrollStart(fastScroller: FastScroller) {
        viewport?.cancel()
        super.onFastScrollStart(fastScroller)
    }

    override fun onDestroyView() {
        viewport?.detach()
        viewport = null
        super.onDestroyView()
    }

    override fun onViewBindingCreated(binding: FragmentListBinding, savedInstanceState: Bundle?) {
        super.onViewBindingCreated(binding, savedInstanceState)
        if (guardsDiscoveryVisibility) viewport = CatalogViewport(binding.recyclerView)
        addMenuProvider(RemoteListMenuProvider())
        addMenuProvider(MangaSearchMenuProvider(filterCoordinator, viewModel, activity))
        viewModel.isRandomLoading.observe(viewLifecycleOwner, MenuInvalidator(requireActivity()))
        viewModel.hideLibrary.observe(viewLifecycleOwner, MenuInvalidator(requireActivity()))
        viewModel.onOpenManga.observeEvent(viewLifecycleOwner) {
            pauseSourcePackListWorkForDetails()
            router.openDetails(it)
        }
        viewModel.onBrokenSortFallback.observeEvent(viewLifecycleOwner) { showBrokenSortWarning() }
        filterCoordinator.observe().distinctUntilChangedBy { it.listFilter.isEmpty() }
            .drop(1)
            .observe(viewLifecycleOwner) {
                activity?.invalidateMenu()
            }
        resolveMiyorareSourceWebViewUrl()
    }

    override fun onItemClick(item: MangaListModel, view: View) {
        if (!isDiscoveryRowCurrent(item)) return
        pauseSourcePackListWorkForDetails()
        viewport?.opening(item.id)
        super.onItemClick(item, view)
    }

    private fun pauseSourcePackListWorkForDetails() {
        val source = viewModel.source.unwrap() as? TsukiMangaSource ?: return
        if (source.plugin.provider == TsukiPluginProvider.MIYORARE) {
            viewModel.pauseListWorkForDetailsHandoff()
        }
    }

    override val recheckPendingPage = true

    override fun onScrolledToEnd() {
        if (!isResumed || !isDiscoveryActionCurrent()) return
        val scrolling = viewBinding?.recyclerView?.scrollState?.let { it != RecyclerView.SCROLL_STATE_IDLE } == true
        viewModel.loadNextPage(userDriven = scrolling)
    }

    override fun onListHeaderClick(item: ListHeader, view: View) {
        if (item.payload == RemoteListViewModel.SHOW_LIBRARY && isDiscoveryActionCurrent() &&
            viewModel.content.value.any { it == item }) viewModel.setHideLibrary(false)
    }

    override fun onCreateActionMode(
        controller: ListSelectionController,
        menuInflater: MenuInflater,
        menu: Menu
    ): Boolean {
        menuInflater.inflate(R.menu.mode_remote, menu)
        return super.onCreateActionMode(controller, menuInflater, menu)
    }

    override fun onActionItemClicked(
        controller: ListSelectionController,
        mode: ActionMode?,
        item: MenuItem,
    ): Boolean {
        if (!isDiscoveryActionCurrent()) return false
        if (item.itemId == R.id.action_favourite) {
            val itemsSnapshot = selectedItems
            if (itemsSnapshot.isEmpty()) return false
            router.showFavoriteDialog(itemsSnapshot)
            return true
        }
        return super.onActionItemClicked(controller, mode, item)
    }

    override fun onFilterClick(view: View?) {
        if (canUseSourceFilters) router.showFilterSheet()
    }

    override fun onEmptyActionClick() {
        if (filterCoordinator.isFilterApplied) {
            filterCoordinator.reset()
        } else {
            openInBrowser(sourceWebViewUrl, authenticationMode = true, sourceHomeMode = true)
        }
    }

    override fun onFooterButtonClick(item: ButtonFooter) {
        if (!isDiscoveryActionCurrent() || item !in viewModel.content.value) return
        if (item.textResId == R.string.discovery_load_more) {
            viewModel.loadNextPage(manual = true)
            return
        }
        if (item.textResId != R.string.global_search) return
        val filter = filterCoordinator.snapshot().listFilter
        when {
            !filter.query.isNullOrEmpty() -> router.openSearch(filter.query.orEmpty(), SearchKind.SIMPLE)
            !filter.author.isNullOrEmpty() -> router.openSearch(filter.author.orEmpty(), SearchKind.AUTHOR)
            filter.tags.size == 1 -> router.openSearch(filter.tags.singleOrNull()?.title.orEmpty(), SearchKind.TAG)
        }
    }

    override fun onSecondaryErrorActionClick(error: Throwable) {
        val causeUrl = error.getCauseUrl()
        openInBrowser(
            url = causeUrl ?: sourceWebViewUrl,
            authenticationMode = true,
            sourceHomeMode = causeUrl == null,
        )
    }

    private fun openInBrowser(
        url: String?,
        authenticationMode: Boolean = false,
        sourceHomeMode: Boolean = false,
    ) {
        if (url?.isHttpUrl() == true) {
            val title = viewModel.source.getTitle(requireContext())
            if (authenticationMode) {
                val intent = AppRouter.browserIntent(
                    context = requireContext(),
                    url = url,
                    source = viewModel.source,
                    title = title,
                ).putExtra(BrowserActivity.EXTRA_UNFILTERED_AUTH_WEBVIEW, true)
                if (sourceHomeMode) {
                    intent.putExtra(BrowserActivity.EXTRA_SOURCE_HOME_WEBVIEW, true)
                }
                startActivity(intent)
            } else {
                router.openBrowser(
                    url = url,
                    source = viewModel.source,
                    title = title,
                )
            }
        } else {
            Snackbar.make(requireViewBinding().recyclerView, R.string.operation_not_supported, Snackbar.LENGTH_SHORT)
                .show()
        }
    }

    private fun resolveMiyorareSourceWebViewUrl() {
        val source = viewModel.source.unwrap() as? TsukiMangaSource ?: return
        if (source.plugin.provider != TsukiPluginProvider.MIYORARE) return
        viewLifecycleOwner.lifecycleScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                runCatching {
                    tsukiRuntimeProvider.get().getHandle(source).parser.domain.trim()
                }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { domain ->
                        when {
                            domain.startsWith("http://", ignoreCase = true) ||
                                domain.startsWith("https://", ignoreCase = true) -> domain
                            else -> "https://$domain"
                        }.trimEnd('/')
                    }
                    ?.takeIf { it.isHttpUrl() }
            }
            if (resolved != miyorareSourceWebViewUrl) {
                miyorareSourceWebViewUrl = resolved
                activity?.invalidateMenu()
            }
        }
    }

    private fun showBrokenSortWarning() {
        Snackbar.make(
            viewBinding?.recyclerView ?: return,
            R.string.source_sort_broken_warning,
            Snackbar.LENGTH_LONG,
        ).show()
    }

    private inner class RemoteListMenuProvider : MenuProvider {

        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            menuInflater.inflate(R.menu.opt_list_remote, menu)
            if (menu.findItem(R.id.action_browser) == null) {
                menu.add(Menu.NONE, R.id.action_browser, 45, R.string.open_in_browser)
                    .setIcon(R.drawable.ic_open_external)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            }
        }

        override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
            R.id.action_catalog_hide_library -> {
                viewModel.setHideLibrary(!viewModel.hideLibraryEnabled)
                true
            }

            R.id.action_browser -> {
                openInBrowser(sourceWebViewUrl, authenticationMode = true, sourceHomeMode = true)
                true
            }

            R.id.action_source_settings -> {
                router.openSourceSettings(viewModel.source)
                true
            }

            R.id.action_random -> {
                viewModel.openRandom()
                true
            }

            R.id.action_filter -> {
                onFilterClick(null)
                true
            }

            R.id.action_filter_reset -> {
                filterCoordinator.reset()
                true
            }

            else -> false
        }

        override fun onPrepareMenu(menu: Menu) {
            super.onPrepareMenu(menu)
            menu.findItem(R.id.action_catalog_hide_library)?.apply {
                isVisible = viewModel.discoveryEnabled
                isChecked = viewModel.hideLibraryEnabled
            }
            menu.findItem(R.id.action_random)?.isEnabled = !viewModel.isRandomLoading.value
            menu.findItem(R.id.action_filter)?.isVisible = canUseSourceFilters
            menu.findItem(R.id.action_browser)?.isVisible = sourceWebViewUrl != null
            menu.findItem(R.id.action_filter_reset)?.isVisible = filterCoordinator.isFilterApplied
        }
    }

    companion object {

        const val ARG_SOURCE = "provider"
        const val ARG_DIAGNOSTIC = "diagnostic_test"
        const val ARG_DISCOVERY_CATALOG = "discovery_catalog"
        const val ARG_HIDE_LIBRARY = "catalog_hide_library"

        fun newInstance(
            source: MangaSource,
            diagnosticTest: Boolean = false,
            initialHideLibrary: Boolean = false,
            discoveryCatalog: Boolean = true,
            space: Int = FavouriteSpace.NORMAL.dbValue,
        ) = RemoteListFragment().withArgs(5) {
            putInt(EXTRA_FAVOURITE_SPACE, space)
            putString(ARG_SOURCE, source.name)
            if (diagnosticTest) putBoolean(ARG_DIAGNOSTIC, true)
            putBoolean(ARG_DISCOVERY_CATALOG, discoveryCatalog)
            putBoolean(ARG_HIDE_LIBRARY, initialHideLibrary)
        }
    }
}
