package org.koitharu.kotatsu.core.nav

import org.koitharu.kotatsu.alternatives.domain.MIGRATION_SESSION
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.annotation.CheckResult
import androidx.annotation.UiContext
import androidx.core.app.ShareCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.findFragment
import androidx.lifecycle.LifecycleOwner
import dagger.hilt.android.EntryPointAccessors
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.alternatives.ui.AlternativesActivity
import org.koitharu.kotatsu.bookmarks.ui.AllBookmarksActivity
import org.koitharu.kotatsu.browser.BrowserActivity
import org.koitharu.kotatsu.browser.cloudflare.CloudFlareActivity
import org.koitharu.kotatsu.core.exceptions.CloudFlareProtectedException
import org.koitharu.kotatsu.core.image.CoilMemoryCacheKey
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isBroken
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.util.ShareHelper
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.model.parcelable.ParcelableMangaListFilter
import org.koitharu.kotatsu.core.model.parcelable.ParcelableMangaPage
import org.koitharu.kotatsu.core.network.CommonHeaders
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ReaderMode
import org.koitharu.kotatsu.core.prefs.TriStateOption
import org.koitharu.kotatsu.core.ui.dialog.BigButtonsAlertDialog
import org.koitharu.kotatsu.core.ui.dialog.DialogAction
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.dialog.showActionChoiceDialog
import org.koitharu.kotatsu.core.util.ext.connectivityManager
import org.koitharu.kotatsu.core.util.ext.copyToClipboard
import org.koitharu.kotatsu.core.util.ext.findActivity
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toFileOrNull
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.core.util.ext.withArgs
import org.koitharu.kotatsu.details.ui.DetailsExpressiveActivity
import org.koitharu.kotatsu.details.ui.pager.ChaptersPagesSheet
import org.koitharu.kotatsu.details.ui.related.RelatedMangaActivity
import org.koitharu.kotatsu.details.ui.scrobbling.ScrobblingInfoSheet
import org.koitharu.kotatsu.download.ui.dialog.DownloadDialogFragment
import org.koitharu.kotatsu.download.ui.list.DownloadsActivity
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.favourites.ui.categories.FavouriteCategoriesActivity
import org.koitharu.kotatsu.favourites.ui.categories.edit.FavouritesCategoryEditActivity
import org.koitharu.kotatsu.favourites.ui.categories.select.FavoriteDialog
import org.koitharu.kotatsu.favourites.ui.duplicates.DuplicatesSheet
import org.koitharu.kotatsu.filter.ui.FilterCoordinator
import org.koitharu.kotatsu.filter.ui.mihon.MihonFilterSheetFragment
import org.koitharu.kotatsu.filter.ui.mihon.MihonSortSheet
import org.koitharu.kotatsu.filter.ui.sheet.FilterSheetFragment
import org.koitharu.kotatsu.filter.ui.tags.TagsCatalogSheet
import org.koitharu.kotatsu.image.ui.ImageActivity
import org.koitharu.kotatsu.list.ui.config.ListConfigBottomSheet
import org.koitharu.kotatsu.list.ui.config.ListConfigSection
import org.koitharu.kotatsu.list.ui.sort.ListSortSheet
import org.koitharu.kotatsu.local.ui.ImportDialogFragment
import org.koitharu.kotatsu.local.ui.info.LocalInfoDialog
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.ellipsize
import org.koitharu.kotatsu.parsers.util.isNullOrEmpty
import org.koitharu.kotatsu.parsers.util.mapToArray
import org.koitharu.kotatsu.reader.ui.colorfilter.ColorFilterConfigActivity
import org.koitharu.kotatsu.reader.ui.config.ReaderConfigSheet
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.ui.config.ScrobblerConfigActivity
import org.koitharu.kotatsu.scrobbling.common.ui.selector.ScrobblingSelectorSheet
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.explore.ui.SourceOverviewActivity
import org.koitharu.kotatsu.search.ui.MangaListActivity
import org.koitharu.kotatsu.search.ui.multi.SearchActivity
import org.koitharu.kotatsu.settings.SettingsActivity
import org.koitharu.kotatsu.settings.about.AppUpdateActivity
import org.koitharu.kotatsu.settings.override.OverrideConfigActivity
import org.koitharu.kotatsu.settings.reader.ReaderTapGridConfigActivity
import org.koitharu.kotatsu.settings.sources.auth.SourceAuthActivity
import org.koitharu.kotatsu.settings.sources.catalog.SourcesCatalogActivity
import org.koitharu.kotatsu.settings.sources.catalog.stores.ExtensionStoresActivity
import org.koitharu.kotatsu.settings.storage.MangaDirectorySelectDialog
import org.koitharu.kotatsu.settings.storage.directories.MangaDirectoriesActivity
import org.koitharu.kotatsu.settings.tracker.categories.TrackerCategoriesConfigSheet
import org.koitharu.kotatsu.stats.ui.StatsActivity
import org.koitharu.kotatsu.stats.ui.sheet.MangaStatsSheet
import org.koitharu.kotatsu.suggestions.ui.SuggestionsActivity
import org.koitharu.kotatsu.tracker.ui.debug.TrackerDebugActivity
import org.koitharu.kotatsu.tracker.ui.updates.UpdatesActivity
import java.io.File

class AppRouter private constructor(
    private val activity: FragmentActivity?,
    private val fragment: Fragment?,
) {

    constructor(activity: FragmentActivity) : this(activity, null)

    constructor(fragment: Fragment) : this(null, fragment)

    private val settings: AppSettings by lazy {
        EntryPointAccessors.fromApplication<AppRouterEntryPoint>(checkNotNull(contextOrNull())).settings
    }

    /** Activities **/

    fun openList(
        source: MangaSource,
        filter: MangaListFilter?,
        sortOrder: SortOrder?,
        diagnosticTest: Boolean = false,
    ) = openSourceCatalog(source, filter, sortOrder, diagnosticTest = diagnosticTest)

    fun openSourceOverview(source: MangaSource) =
        openSourceCatalog(source, null, null, overview = true)

    fun openSourceShelf(source: MangaSource, sortOrder: SortOrder) =
        openSourceCatalog(source, null, sortOrder, transientSort = true)

    fun openSourceFilters(source: MangaSource) =
        openSourceCatalog(source, null, null, showFilters = true)

    /** Only Global Search's Show all route supplies an explicit catalog visibility state. */
    fun openRemoteSearchResults(
        source: MangaSource,
        query: String,
        filter: MangaListFilter?,
        sortOrder: SortOrder?,
        hideLibrary: Boolean,
    ) = openSourceCatalog(source, filter ?: MangaListFilter(query = query),
        if (filter == null) null else sortOrder, hideLibrary = hideLibrary)

    private fun openSourceCatalog(
        source: MangaSource,
        filter: MangaListFilter?,
        sortOrder: SortOrder?,
        overview: Boolean = false,
        transientSort: Boolean = false,
        showFilters: Boolean = false,
        diagnosticTest: Boolean = false,
        hideLibrary: Boolean? = null,
    ) {
        val context = contextOrNull() ?: return
        // The extension is not installed, so the list could only ever show an
        // UnsupportedSourceException — offer the extensions catalog instead of opening it.
        if (source.unwrap() is MissingMangaSource) {
            showActionChoiceDialog(
                context = context,
                icon = R.drawable.ic_manga_source,
                title = source.getTitle(context),
                message = context.getString(R.string.source_not_installed),
                actions = listOf(
                    DialogAction(context.getString(R.string.extensions)) {
                        openSourcesCatalog(isExternalOnly = true)
                    },
                ),
                dismissLabel = context.getString(R.string.close),
            )
            return
        }
        val intent = listIntent(context, source, filter, sortOrder, resolveFavouriteSpace(), diagnosticTest)
        if (hideLibrary != null && source.unwrap() != org.koitharu.kotatsu.core.model.LocalMangaSource) {
            intent.putExtra(KEY_CATALOG_HIDE_LIBRARY, hideLibrary)
        }
        if (overview && source.unwrap() != org.koitharu.kotatsu.core.model.LocalMangaSource) {
            intent.setClass(context, SourceOverviewActivity::class.java)
        }
        if (transientSort) intent.putExtra(SourceOverviewActivity.EXTRA_TRANSIENT_SORT, true)
        if (showFilters) intent.putExtra(SourceOverviewActivity.EXTRA_SHOW_FILTERS, true)
        startActivity(intent)
    }

    fun openList(tag: MangaTag) = openList(tag.source, MangaListFilter(tags = setOf(tag)), null)

    fun openSearch(
        query: String,
        kind: SearchKind = SearchKind.SIMPLE,
        novelScope: Boolean? = null,
    ) {
        startActivity(
            Intent(contextOrNull() ?: return, SearchActivity::class.java)
                .putExtra(KEY_QUERY, query)
                .putExtra(KEY_KIND, kind)
                .apply { novelScope?.let { putExtra(KEY_CATALOG_NOVEL_SCOPE, it) } },
        )
    }

    internal fun openLocalSearchResults(query: String, kind: SearchKind, novelScope: Boolean, filter: MangaListFilter, order: SortOrder?) {
        startActivity(localSearchResultsIntent(contextOrNull() ?: return, query, kind, novelScope, filter, order))
    }

    fun openSearch(source: MangaSource, query: String) = openList(source, MangaListFilter(query = query), null)

    fun openDetails(manga: Manga, ratingSpace: FavouriteSpace? = null) {
        val context = contextOrNull() ?: return
        val intent = RatingRoute.attach(detailsIntent(context, manga, resolveFavouriteSpace()), ratingSpace)
        startActivity(intent)
    }

    fun openDetails(mangaId: Long, ratingSpace: FavouriteSpace? = null) {
        startActivity(RatingRoute.attach(detailsIntent(contextOrNull() ?: return, mangaId, resolveFavouriteSpace()), ratingSpace))
    }

    fun openDetails(link: Uri) {
        val context = contextOrNull() ?: return
        startActivity(
            Intent(context, detailsActivityClassInstance())
                .setData(link),
        )
    }

    fun openReader(manga: Manga, anchor: View? = null, ratingSpace: FavouriteSpace? = null) {
        openReader(
            ReaderIntent.Builder(contextOrNull() ?: return)
                .manga(manga)
                .ratingSpace(ratingSpace)
                .build(),
            anchor,
        )
    }

    fun openReader(intent: ReaderIntent, anchor: View? = null) {
        val activityIntent = intent.intent
        if (!activityIntent.hasExtra(EXTRA_FAVOURITE_SPACE)) {
            activityIntent.putExtra(EXTRA_FAVOURITE_SPACE, resolveFavouriteSpace().dbValue)
        }
        if (settings.isReaderMultiTaskEnabled && activityIntent.data != null) {
            activityIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        }
        startActivity(activityIntent, anchor?.let { view -> scaleUpActivityOptionsOf(view) })
    }

    private fun migrationSession() =
        EntryPointAccessors.fromApplication<AppRouterEntryPoint>(checkNotNull(contextOrNull())).privateSession.migrationSession

    fun openAlternatives(manga: Manga, space: FavouriteSpace? = null) {
        startActivity(
            Intent(contextOrNull() ?: return, AlternativesActivity::class.java)
                .putExtra(KEY_MANGA, ParcelableManga(manga))
                .apply {
                    if (space != null) putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue)
                    if (space == FavouriteSpace.PRIVATE) putExtra(MIGRATION_SESSION, migrationSession())
                },
        )
    }

    fun openRelated(manga: Manga) {
        startActivity(
            Intent(contextOrNull(), RelatedMangaActivity::class.java)
                .putExtra(KEY_MANGA, ParcelableManga(manga)),
        )
    }

    fun openImage(
        url: String,
        source: MangaSource?,
        anchor: View? = null,
        preview: CoilMemoryCacheKey? = null,
        manga: Manga? = null,
    ) {
        startActivity(
            Intent(contextOrNull(), ImageActivity::class.java)
                .setData(url.toUri())
                .putExtra(KEY_SOURCE, source?.name)
                .putExtra(KEY_PREVIEW, preview)
                .apply {
                    if (manga != null) {
                        putExtra(KEY_MANGA, ParcelableManga(manga, withDescription = false))
                    }
                },
            anchor?.let { scaleUpActivityOptionsOf(it) },
        )
    }

    fun openBookmarks() {
        startActivity(Intent(contextOrNull() ?: return, AllBookmarksActivity::class.java)
            .putExtra(EXTRA_FAVOURITE_SPACE, resolveFavouriteSpace().dbValue))
    }

    fun openAppUpdate(autoDownload: Boolean = false) {
        val context = contextOrNull() ?: return
        startActivity(
            Intent(context, AppUpdateActivity::class.java)
                .putExtra(KEY_AUTO_DOWNLOAD, autoDownload),
        )
    }

    fun openSuggestions() {
        startActivity(suggestionsIntent(contextOrNull() ?: return))
    }

    fun openSourcesCatalog(
        isExternalOnly: Boolean = false,
        autoMigrate: Boolean = false,
    ) {
        val context = contextOrNull() ?: return
        startActivity(
            Intent(context, SourcesCatalogActivity::class.java).apply {
                putExtra(KEY_SOURCE_CATALOG_EXTERNAL_ONLY, isExternalOnly)
                if (autoMigrate) putExtra(KEY_SOURCE_CATALOG_AUTO_MIGRATE, true)
            },
        )
    }

    fun openExtensionStores() = startActivity(ExtensionStoresActivity::class.java)

    fun openDownloads() {
        startActivity(
            Intent(contextOrNull() ?: return, DownloadsActivity::class.java)
                .putExtra(EXTRA_FAVOURITE_SPACE, resolveFavouriteSpace().dbValue),
        )
    }

    fun openDirectoriesSettings() = startActivity(MangaDirectoriesActivity::class.java)

    fun openBrowser(url: String, source: MangaSource?, title: String?) {
        startActivity(browserIntent(contextOrNull() ?: return, url, source, title))
    }

    fun openBrowser(manga: Manga) = openBrowser(
        url = manga.publicUrl,
        source = manga.source,
        title = manga.title,
    )

    fun openColorFilterConfig(manga: Manga, page: MangaPage) {
        startActivity(
            Intent(contextOrNull(), ColorFilterConfigActivity::class.java)
                .putExtra(KEY_MANGA, ParcelableManga(manga))
                .putExtra(KEY_PAGES, ParcelableMangaPage(page)),
        )
    }



    fun openFavorites() = startActivity(FavouritesActivity::class.java)

    fun openFavorites(category: FavouriteCategory) {
        startActivity(
            Intent(contextOrNull() ?: return, FavouritesActivity::class.java)
                .putExtra(KEY_ID, category.id)
                .putExtra(KEY_TITLE, category.title),
        )
    }

    fun openFavoriteCategories(space: FavouriteSpace = FavouriteSpace.NORMAL) {
        startActivity(
            Intent(contextOrNull() ?: return, FavouriteCategoriesActivity::class.java)
                .putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue),
        )
    }

    fun openFavoriteCategoryEdit(
        categoryId: Long,
        space: FavouriteSpace = FavouriteSpace.NORMAL,
    ) {
        startActivity(
            Intent(contextOrNull() ?: return, FavouritesCategoryEditActivity::class.java)
                .putExtra(KEY_ID, categoryId)
                .putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue),
        )
    }

    fun openFavoriteCategoryCreate(
        space: FavouriteSpace = FavouriteSpace.NORMAL,
        setId: Long? = null,
        contentType: org.koitharu.kotatsu.favourites.domain.FavouriteContentType? = null,
    ) {
        startActivity(
            Intent(contextOrNull() ?: return, FavouritesCategoryEditActivity::class.java)
                .putExtra(KEY_ID, FavouritesCategoryEditActivity.NO_ID)
                .putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue)
                .apply {
                    setId?.let { putExtra(org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SET_ID, it) }
                    contentType?.let { putExtra(org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_CONTENT_TYPE, it.name) }
                },
        )
    }

    fun openMangaUpdates() {
        startActivity(mangaUpdatesIntent(contextOrNull() ?: return))
    }

    fun openTrackerDebug() {
        startActivity(trackerDebugIntent(contextOrNull() ?: return))
    }

    fun openMangaOverrideConfig(manga: Manga) {
        val intent = overrideEditIntent(contextOrNull() ?: return, manga)
        startActivity(intent)
    }

    fun openSettings() = startActivity(SettingsActivity::class.java)

    fun openPrivateExtensionsSettings() {
        startActivity(privateExtensionsSettingsIntent(contextOrNull() ?: return))
    }

    fun openReaderSettings() {
        startActivity(readerSettingsIntent(contextOrNull() ?: return))
    }

    fun openProxySettings() {
        startActivity(proxySettingsIntent(contextOrNull() ?: return))
    }

    fun openDownloadsSetting() {
        startActivity(downloadsSettingsIntent(contextOrNull() ?: return))
    }

    fun openExtensionsSettings() {
        startActivity(extensionsSettingsIntent(contextOrNull() ?: return))
    }

    fun openSourceSettings(source: MangaSource, scrollToLanguage: Boolean = false) {
        startActivity(sourceSettingsIntent(contextOrNull() ?: return, source).apply {
            if (scrollToLanguage) putExtra(KEY_SCROLL_TO_LANGUAGE, true)
        })
    }

    fun openSuggestionsSettings() {
        startActivity(suggestionsSettingsIntent(contextOrNull() ?: return))
    }



    fun openReaderTapGridSettings() = startActivity(ReaderTapGridConfigActivity::class.java)

    fun openScrobblerSettings(scrobbler: ScrobblerService, ratingSpace: FavouriteSpace? = null) {
        startActivity(
            RatingRoute.attach(Intent(contextOrNull() ?: return, ScrobblerConfigActivity::class.java)
                .putExtra(KEY_ID, scrobbler.id), ratingSpace),
        )
    }



    fun openStatistic() = startActivity(StatsActivity::class.java)

    @CheckResult
    fun openExternalBrowser(url: String, chooserTitle: CharSequence? = null): Boolean {
        val context = contextOrNull() ?: return false
        val intent = Intent(Intent.ACTION_VIEW, url.toUriOrNull() ?: return false)
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val packageManager = context.packageManager
        val defaultPackage = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
            ?.takeUnless { it == context.packageName }
        val browserPackage = defaultPackage ?: packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .firstOrNull { it.activityInfo.packageName != context.packageName }
            ?.activityInfo?.packageName
            ?: return false
        intent.setPackage(browserPackage)
        return startActivitySafe(
            if (!chooserTitle.isNullOrEmpty()) {
                Intent.createChooser(intent, chooserTitle)
            } else {
                intent
            },
        )
    }

    /** Dialogs **/

    fun showDownloadDialog(manga: Manga, snackbarHost: View?) = showDownloadDialog(setOf(manga), snackbarHost)

    fun showDownloadDialog(manga: Collection<Manga>, snackbarHost: View?) {
        if (manga.isEmpty()) {
            return
        }
        val fm = getFragmentManager() ?: return
        if (snackbarHost != null) {
            getLifecycleOwner()?.let { lifecycleOwner ->
                DownloadDialogFragment.registerCallback(fm, lifecycleOwner, snackbarHost)
            }
        } else {
            DownloadDialogFragment.unregisterCallback(fm)
        }
        val favouriteSpace = resolveFavouriteSpace()
        DownloadDialogFragment().withArgs(2) {
            putParcelableArray(KEY_MANGA, manga.mapToArray { ParcelableManga(it, withDescription = false) })
            putInt(EXTRA_FAVOURITE_SPACE, favouriteSpace.dbValue)
        }.showDistinct()
    }

    fun showLocalInfoDialog(manga: Manga) {
        val favouriteSpace = resolveFavouriteSpace()
        LocalInfoDialog().withArgs(2) {
            putParcelable(KEY_MANGA, ParcelableManga(manga))
            putInt(EXTRA_FAVOURITE_SPACE, favouriteSpace.dbValue)
        }.showDistinct()
    }

    fun showDirectorySelectDialog(initialSpace: FavouriteSpace = FavouriteSpace.NORMAL) {
        MangaDirectorySelectDialog().withArgs(1) {
            putInt(EXTRA_FAVOURITE_SPACE, initialSpace.dbValue)
        }.showDistinct()
    }

    fun showFavoriteDialog(manga: Manga, accentColor: Int? = null) = showFavoriteDialog(setOf(manga), accentColor)

    /**
     * Entry point for favouriting anything: screens the manga for library duplicates first, then hands
     * whatever is left over to [showFavoriteCategoriesDialog]. The sheet stays invisible and gets out
     * of the way immediately when nothing clashes, which is the usual case.
     */
    fun showFavoriteDialog(manga: Collection<Manga>, accentColor: Int? = null) {
        if (manga.isEmpty()) {
            return
        }
        val favouriteSpace = explicitFavouriteSpace()
        DuplicatesSheet().withArgs(3) {
            if (favouriteSpace == FavouriteSpace.PRIVATE) putString(MIGRATION_SESSION, migrationSession())
            putParcelableArrayList(
                KEY_MANGA_LIST,
                manga.mapTo(ArrayList(manga.size)) { ParcelableManga(it, withDescription = false) },
            )
            if (favouriteSpace != null) putInt(EXTRA_FAVOURITE_SPACE, favouriteSpace.dbValue)
            if (accentColor != null) {
                putInt(KEY_ACCENT_COLOR, accentColor)
            }
        }.showDistinct()
    }

    /** The category picker itself, after duplicates have been dealt with. */
    fun showFavoriteCategoriesDialog(manga: Collection<Manga>, accentColor: Int? = null) {
        if (manga.isEmpty()) {
            return
        }
        val favouriteSpace = resolveFavouriteSpace()
        FavoriteDialog().withArgs(2) {
            putParcelableArrayList(
                KEY_MANGA_LIST,
                manga.mapTo(ArrayList(manga.size)) { ParcelableManga(it, withDescription = false) },
            )
            putInt(EXTRA_FAVOURITE_SPACE, favouriteSpace.dbValue)
            if (accentColor != null) {
                putInt(KEY_ACCENT_COLOR, accentColor)
            }
        }.showDistinct()
    }

    fun showTagDialog(tag: MangaTag) {
        val context = contextOrNull() ?: return
        showActionChoiceDialog(
            context = context,
            icon = R.drawable.ic_tag,
            title = tag.title,
            actions = listOf(
                DialogAction(context.getString(R.string.search_on_s, tag.source.getTitle(context))) { openList(tag) },
                DialogAction(context.getString(R.string.search_everywhere)) {
                    openSearch(tag.title, SearchKind.TAG, novelScope = tag.source.isNovelSource)
                },
            ),
            dismissLabel = context.getString(R.string.close),
        )
    }

    fun showAuthorDialog(author: String, source: MangaSource) {
        val context = contextOrNull() ?: return
        showActionChoiceDialog(
            context = context,
            icon = R.drawable.ic_user,
            title = author,
            actions = listOf(
                DialogAction(context.getString(R.string.search_on_s, source.getTitle(context))) {
                    openList(source, MangaListFilter(author = author), null)
                },
                DialogAction(context.getString(R.string.search_everywhere)) {
                    openSearch(author, SearchKind.AUTHOR, novelScope = source.isNovelSource)
                },
            ),
            dismissLabel = context.getString(R.string.close),
        )
    }

    fun showShareDialog(manga: Manga) {
        if (manga.isBroken) {
            return
        }
        if (manga.isLocal) {
            manga.url.toUri().toFileOrNull()?.let {
                shareFile(it)
            }
            return
        }
        val context = contextOrNull() ?: return
        ShareHelper(context).shareMangaLink(manga)
    }

    fun showErrorDialog(error: Throwable, url: String? = null) {
        val context = contextOrNull() ?: return
        context.copyToClipboard(context.getString(R.string.error), error.stackTraceToString())
    }

    fun showImportDialog() {
        ImportDialogFragment().showDistinct()
    }

    fun showFilterSheet(): Boolean {
        val coordinator = currentFilterCoordinator() ?: return false
        return if (coordinator.isDynamicFilter) {
            // Mihon sources render their own dynamic FilterList; the local library keeps the structured sheet.
            MihonFilterSheetFragment().showDistinct()
        } else {
            FilterSheetFragment().showDistinct()
        }
    }

    /** Opens the compact sort picker for the current list (the source's own sort, or the built-in orders). */
    fun showSortSheet(): Boolean {
        currentFilterCoordinator() ?: return false
        return MihonSortSheet().showDistinct()
    }

    fun showTagsCatalogSheet(excludeMode: Boolean) {
        if (!isFilterSupported()) {
            return
        }
        TagsCatalogSheet().withArgs(1) {
            putBoolean(KEY_EXCLUDE, excludeMode)
        }.showDistinct()
    }

    fun showListConfigSheet(section: ListConfigSection) {
        ListConfigBottomSheet().withArgs(1) {
            putParcelable(KEY_LIST_SECTION, section)
        }.showDistinct()
    }

    fun showListSortSheet(section: ListConfigSection) {
        ListSortSheet().withArgs(1) {
            putParcelable(KEY_LIST_SECTION, section)
        }.showDistinct()
    }

    fun showStatisticSheet(manga: Manga) {
        MangaStatsSheet().withArgs(1) {
            putParcelable(KEY_MANGA, ParcelableManga(manga))
        }.showDistinct()
    }

    fun showReaderConfigSheet(mode: ReaderMode) {
        ReaderConfigSheet().withArgs(1) {
            putInt(KEY_READER_MODE, mode.id)
        }.showDistinct()
    }



    fun showChapterPagesSheet() {
        ChaptersPagesSheet().showDistinct()
    }

    fun showChapterPagesSheet(defaultTab: Int) {
        ChaptersPagesSheet().withArgs(1) {
            putInt(KEY_TAB, defaultTab)
        }.showDistinct()
    }

    fun showScrobblingSelectorSheet(manga: Manga, scrobblerService: ScrobblerService?, ratingSpace: FavouriteSpace? = null) {
        ScrobblingSelectorSheet().withArgs(2) {
            putParcelable(KEY_MANGA, ParcelableManga(manga))
            if (ratingSpace != null) RatingRoute.setProof(this, ratingSpace)
            if (scrobblerService != null) {
                putInt(KEY_ID, scrobblerService.id)
            }
        }.show()
    }

    fun showScrobblingInfoSheet(index: Int) {
        ScrobblingInfoSheet().withArgs(1) {
            putInt(KEY_INDEX, index)
        }.showDistinct()
    }

    fun showTrackerCategoriesConfigSheet() {
        TrackerCategoriesConfigSheet().showDistinct()
    }

    fun askForDownloadOverMeteredNetwork(isRetry: Boolean = false, onConfirmed: (allow: Boolean) -> Unit) {
        val context = contextOrNull() ?: return
        meteredDownloadPrompt(
            context, settings, isRetry, { context.connectivityManager.isActiveNetworkMetered }, onConfirmed,
        )?.create()?.show()
    }

    /** Public utils **/

    fun isFilterSupported(): Boolean = currentFilterCoordinator() != null

    private fun currentFilterCoordinator(): FilterCoordinator? = when {
        fragment != null -> FilterCoordinator.find(fragment)
        activity is FilterCoordinator.Owner -> (activity as FilterCoordinator.Owner).filterCoordinator
        else -> null
    }

    fun isChapterPagesSheetShown(): Boolean {
        val sheet = getFragmentManager()?.findFragmentByTag(fragmentTag<ChaptersPagesSheet>()) as? ChaptersPagesSheet
        return sheet?.dialog?.isShowing == true
    }



    /** Private utils **/

    private fun resolveFavouriteSpace(): FavouriteSpace = explicitFavouriteSpace() ?: FavouriteSpace.NORMAL

    private fun explicitFavouriteSpace(): FavouriteSpace? {
        var owner = fragment
        while (owner != null) {
            val args = owner.arguments
            if (args != null && args.containsKey(EXTRA_FAVOURITE_SPACE)) {
                return FavouriteSpace.entries.singleOrNull { it.dbValue == args.getInt(EXTRA_FAVOURITE_SPACE, -1) }
            }
            owner = owner.parentFragment
        }
        val raw = (activity ?: fragment?.activity)?.intent?.getIntExtra(EXTRA_FAVOURITE_SPACE, -1)
        return FavouriteSpace.entries.singleOrNull { it.dbValue == raw }
    }

    private fun startActivity(intent: Intent, options: Bundle? = null) {
        if (PerformanceDiagnostics.enabled && intent.component?.packageName == contextOrNull()?.packageName) {
            val trace = PerformanceDiagnostics.navigation(
                fragment?.javaClass?.simpleName ?: activity?.javaClass?.simpleName ?: "unknown",
                intent.component?.shortClassName?.substringAfterLast('.') ?: "Activity",
            )
            if (trace != null) intent.putExtra(PerformanceDiagnostics.TRACE_EXTRA, trace.id)
        }
        fragment?.also {
            if (it.host != null) {
                it.startActivity(intent, options)
            }
        } ?: activity?.startActivity(intent, options)
    }

    private fun startActivitySafe(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    private fun startActivity(activityClass: Class<out Activity>) {
        startActivity(Intent(contextOrNull() ?: return, activityClass))
    }

    private fun getFragmentManager(): FragmentManager? = runCatching {
        fragment?.childFragmentManager ?: activity?.supportFragmentManager
    }.onFailure { exception ->
        exception.printStackTraceDebug()
    }.getOrNull()

    private fun shareLink(link: String, title: String) {
        val context = contextOrNull() ?: return
        ShareCompat.IntentBuilder(context)
            .setText(link)
            .setType(TYPE_TEXT)
            .setChooserTitle(context.getString(R.string.share_s, title.ellipsize(12)))
            .startChooser()
    }

    private fun shareFile(file: File) { // TODO directory sharing support
        val context = contextOrNull() ?: return
        val intentBuilder = ShareCompat.IntentBuilder(context)
            .setType(TYPE_CBZ)
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.files", file)
        intentBuilder.addStream(uri)
        intentBuilder.setChooserTitle(context.getString(R.string.share_s, file.name))
        intentBuilder.startChooser()
    }

    @UiContext
    private fun contextOrNull(): Context? = activity ?: fragment?.context

    private fun getLifecycleOwner(): LifecycleOwner? = activity ?: fragment?.viewLifecycleOwner

    private fun DialogFragment.showDistinct(): Boolean {
        val fm = this@AppRouter.getFragmentManager() ?: return false
        val tag = javaClass.fragmentTag()
        val existing = fm.findFragmentByTag(tag) as? DialogFragment?
        if (existing != null && existing.isVisible && existing.arguments == this.arguments) {
            return false
        }
        show(fm, tag)
        return true
    }

    private fun DialogFragment.show() {
        show(
            this@AppRouter.getFragmentManager() ?: return,
            javaClass.fragmentTag(),
        )
    }

    private fun Fragment.findFragmentByTagRecursive(fragmentTag: String): Fragment? {
        childFragmentManager.findFragmentByTag(fragmentTag)?.let {
            return it
        }
        val parent = parentFragment
        return if (parent != null) {
            parent.findFragmentByTagRecursive(fragmentTag)
        } else {
            parentFragmentManager.findFragmentByTag(fragmentTag)
        }
    }

	// Both details UI modes are rendered by the same Compose activity; the chosen style is read
	// from settings at render time.
	private fun detailsActivityClassInstance() = DetailsExpressiveActivity::class.java

    companion object {
        const val KEY_CATALOG_NOVEL_SCOPE = "catalog_novel_scope"


        internal const val KEY_NORMAL_LOCAL_SEARCH = "normal_local_search"

        internal fun localSearchResultsIntent(context: Context, query: String, kind: SearchKind, novelScope: Boolean,
            filter: MangaListFilter, order: SortOrder?): Intent = Intent(context, SearchActivity::class.java)
            .putExtra(KEY_NORMAL_LOCAL_SEARCH, true)
            .putExtra(KEY_QUERY, query)
            .putExtra(KEY_KIND, kind)
            .putExtra(KEY_CATALOG_NOVEL_SCOPE, novelScope)
            .putExtra(KEY_FILTER, ParcelableMangaListFilter(filter))
            .putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue)
            .apply { order?.let { putExtra(KEY_SORT_ORDER, it) } }


        fun from(view: View): AppRouter? = runCatching {
            AppRouter(view.findFragment())
        }.getOrElse {
            (view.context.findActivity() as? FragmentActivity)?.let(::AppRouter)
        }

		private fun detailsActivityClass(context: Context) = DetailsExpressiveActivity::class.java

        fun detailsIntent(
            context: Context,
            manga: Manga,
            favouriteSpace: FavouriteSpace = FavouriteSpace.NORMAL,
        ) = Intent(context, detailsActivityClass(context))
            .putExtra(KEY_MANGA, ParcelableManga(manga))
            .putExtra(EXTRA_FAVOURITE_SPACE, favouriteSpace.dbValue)
            .setData(shortMangaUrl(manga.id))

        fun detailsIntent(
            context: Context,
            mangaId: Long,
            favouriteSpace: FavouriteSpace = FavouriteSpace.NORMAL,
        ) = Intent(context, detailsActivityClass(context))
            .putExtra(KEY_ID, mangaId)
            .putExtra(EXTRA_FAVOURITE_SPACE, favouriteSpace.dbValue)
            .setData(shortMangaUrl(mangaId))

        fun listIntent(
            context: Context,
            source: MangaSource,
            filter: MangaListFilter?,
            sortOrder: SortOrder?,
            favouriteSpace: FavouriteSpace = FavouriteSpace.NORMAL,
            diagnosticTest: Boolean = false,
        ): Intent = Intent(context, MangaListActivity::class.java)
            .setAction(ACTION_MANGA_EXPLORE)
            .putExtra(KEY_SOURCE, source.name)
            .putExtra(EXTRA_FAVOURITE_SPACE, favouriteSpace.dbValue)
            .apply {
                if (!filter.isNullOrEmpty()) {
                    putExtra(KEY_FILTER, ParcelableMangaListFilter(filter))
                }
                if (sortOrder != null) {
                    putExtra(KEY_SORT_ORDER, sortOrder)
                }
                if (diagnosticTest) {
                    putExtra(KEY_DIAGNOSTIC_TEST, true)
                }
            }

        fun cloudFlareResolveIntent(context: Context, exception: CloudFlareProtectedException, hidden: Boolean = false): Intent {
            val challengeUrl = getChallengeUrl(
                exception.url,
                preservePage = exception.source.name.startsWith("LN_"),
            )
            return Intent(context, CloudFlareActivity::class.java).apply {
                data = challengeUrl.toUri()
                putExtra(KEY_SOURCE, exception.source.name)
                putExtra(CloudFlareActivity.EXTRA_HIDDEN, hidden)
                putExtra(CloudFlareActivity.EXTRA_ORIGINAL_URL, exception.url)
                exception.headers[CommonHeaders.USER_AGENT]?.let {
                    putExtra(KEY_USER_AGENT, it)
                }
            }
        }

        private fun getChallengeUrl(url: String, preservePage: Boolean): String {
            val httpUrl = url.toHttpUrlOrNull() ?: return url
            val host = httpUrl.host.lowercase()
            val path = httpUrl.encodedPath
            val ext = path.substringAfterLast('.', "").lowercase()
            val isAsset = ext in setOf("jpg", "jpeg", "png", "webp", "gif", "svg") ||
                    host.startsWith("imagenes.") || host.startsWith("images.") || host.startsWith("cdn.") || host.startsWith("img.") || host.startsWith("static.")
            // Some novel sites protect list/detail paths while leaving the homepage open.
            if (preservePage && !isAsset) {
                return httpUrl.toString()
            }
            if (isAsset) {
                val rootDomain = getRootDomain(host)
                if (rootDomain.isNotBlank()) {
                    return "https://$rootDomain/"
                }
            }
            return httpUrl.newBuilder()
                .encodedPath("/")
                .query(null)
                .fragment(null)
                .build()
                .toString()
        }

        private fun getRootDomain(host: String): String {
            val parts = host.split('.')
            if (parts.size <= 2) return host
            val last = parts.last()
            val secondLast = parts[parts.size - 2]
            val isDoubleTld = secondLast in setOf("com", "co", "org", "net", "edu", "gov") && last.length == 2
            return if (isDoubleTld && parts.size >= 3) {
                parts.takeLast(3).joinToString(".")
            } else {
                parts.takeLast(2).joinToString(".")
            }
        }

        fun browserIntent(
            context: Context,
            url: String,
            source: MangaSource?,
            title: String?
        ): Intent = Intent(context, BrowserActivity::class.java)
            .setData(url.toUri())
            .putExtra(KEY_TITLE, title)
            .putExtra(KEY_SOURCE, source?.name)

        fun suggestionsIntent(context: Context) = Intent(context, SuggestionsActivity::class.java)

        fun homeIntent(context: Context) = Intent(context, MainActivity::class.java)

        fun mangaUpdatesIntent(context: Context) = Intent(context, UpdatesActivity::class.java)

        fun trackerDebugIntent(context: Context) = Intent(context, TrackerDebugActivity::class.java)

        fun privateExtensionsSettingsIntent(context: Context) =
            Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_PRIVATE_EXTENSIONS_SETTINGS)

        fun appFontSettingsIntent(context: Context) =
            Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_APP_FONT_SETTINGS)

        fun readerSettingsIntent(context: Context) =
            Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_READER)

        fun suggestionsSettingsIntent(context: Context) =
            Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_SUGGESTIONS)

        fun trackerSettingsIntent(context: Context) =
            Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_TRACKER)

        fun syncSettingsIntent(context: Context) =
            Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_SYNC)

        fun proxySettingsIntent(context: Context) =
            Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_PROXY)

        fun downloadsSettingsIntent(context: Context) =
            Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_MANAGE_DOWNLOADS)

        fun extensionsSettingsIntent(context: Context) =
            Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_SOURCES)

        fun sourceSettingsIntent(context: Context, source: MangaSource): Intent = when (source) {
            is MangaSourceInfo -> sourceSettingsIntent(context, source.mangaSource)
            else -> Intent(context, SettingsActivity::class.java)
                .setAction(ACTION_SOURCE)
                .putExtra(KEY_SOURCE, source.name)
        }

        fun sourceAuthIntent(context: Context, source: MangaSource): Intent {
            return Intent(context, SourceAuthActivity::class.java)
                .putExtra(KEY_SOURCE, source.name)
        }

        fun overrideEditIntent(context: Context, manga: Manga): Intent =
            Intent(context, OverrideConfigActivity::class.java)
                .putExtra(KEY_MANGA, ParcelableManga(manga, withDescription = false))

        fun isShareSupported(manga: Manga): Boolean = when {
            manga.isBroken -> false
            manga.isLocal -> manga.url.toUri().toFileOrNull() != null
            else -> true
        }

        fun shortMangaUrl(mangaId: Long): Uri = Uri.Builder()
            .scheme("kotatsu")
            .path("manga")
            .appendQueryParameter("id", mangaId.toString())
            .build()

        const val KEY_DATA = "data"
        const val KEY_ENTRIES = "entries"
        const val KEY_ERROR = "error"
        const val KEY_EXCLUDE = "exclude"
        const val KEY_FILE = "file"
        const val KEY_FILTER = "filter"
        const val KEY_ID = "id"
        const val KEY_INDEX = "index"
        const val KEY_ACCENT_COLOR = "accent_color"
        const val KEY_IS_BOTTOMTAB = "is_btab"
        const val KEY_KIND = "kind"
        const val KEY_LIST_SECTION = "list_section"
        const val KEY_MANGA = "manga"
        const val KEY_MANGA_LIST = "manga_list"
        const val KEY_PAGES = "pages"
        const val KEY_PREVIEW = "preview"
        const val KEY_QUERY = "query"
        const val KEY_READER_MODE = "reader_mode"
        const val KEY_SORT_ORDER = "sort_order"
        const val KEY_SOURCE_CATALOG_EXTERNAL_ONLY = "source_catalog_external_only"
        const val KEY_SOURCE_CATALOG_AUTO_MIGRATE = "source_catalog_auto_migrate"
        const val KEY_SOURCE = "source"
        const val KEY_DIAGNOSTIC_TEST = "diagnostic_test"
        const val KEY_CATALOG_HIDE_LIBRARY = "catalog_hide_library"
        const val KEY_SCROLL_TO_LANGUAGE = "scroll_to_language"
        const val KEY_AUTO_DOWNLOAD = "auto_download"
        const val KEY_TAB = "tab"
        const val KEY_TITLE = "title"
        const val KEY_URL = "url"
        const val KEY_USER_AGENT = "user_agent"
        const val KEY_SUCCESS_COOKIE_URL = "success_cookie_url"
        const val KEY_SUCCESS_COOKIE_NAME = "success_cookie_name"

        const val ACTION_PRIVATE_EXTENSIONS_SETTINGS = "${BuildConfig.APPLICATION_ID}.action.MANAGE_PRIVATE_EXTENSIONS"
        const val ACTION_APP_FONT_SETTINGS = "${BuildConfig.APPLICATION_ID}.action.APP_FONT_SETTINGS"
        const val ACTION_MANAGE_DOWNLOADS = "${BuildConfig.APPLICATION_ID}.action.MANAGE_DOWNLOADS"
        const val ACTION_MANGA_EXPLORE = "${BuildConfig.APPLICATION_ID}.action.EXPLORE_MANGA"
        const val ACTION_PROXY = "${BuildConfig.APPLICATION_ID}.action.MANAGE_PROXY"
        const val ACTION_READER = "${BuildConfig.APPLICATION_ID}.action.MANAGE_READER_SETTINGS"
        const val ACTION_SOURCE = "${BuildConfig.APPLICATION_ID}.action.MANAGE_SOURCE_SETTINGS"
        const val ACTION_MIGRATION_REVIEW = "${BuildConfig.APPLICATION_ID}.action.MIGRATION_REVIEW"
        const val ACTION_MIGRATION = "${BuildConfig.APPLICATION_ID}.action.MIGRATION"
        const val ACTION_SOURCES = "${BuildConfig.APPLICATION_ID}.action.MANAGE_SOURCES"
        const val ACTION_MANAGE_DISCORD = "${BuildConfig.APPLICATION_ID}.action.MANAGE_DISCORD"
        const val ACTION_SUGGESTIONS = "${BuildConfig.APPLICATION_ID}.action.MANAGE_SUGGESTIONS"
        const val ACTION_TRACKER = "${BuildConfig.APPLICATION_ID}.action.MANAGE_TRACKER"
        const val ACTION_SYNC = "${BuildConfig.APPLICATION_ID}.action.MANAGE_SYNC"

        private const val TYPE_TEXT = "text/plain"
        private const val TYPE_CBZ = "application/x-cbz"

        private fun Class<out Fragment>.fragmentTag() = name // TODO

        private inline fun <reified F : Fragment> fragmentTag() = F::class.java.fragmentTag()
    }
}

/** Confirm immediately when policy permits a decision; dismissing a prompt never enqueues work. */
internal fun meteredDownloadPrompt(
    context: Context,
    settings: AppSettings,
    isRetry: Boolean,
    isMetered: () -> Boolean,
    onConfirmed: (Boolean) -> Unit,
): BigButtonsAlertDialog.Builder? {
    when (settings.allowDownloadOnMeteredNetwork) {
        TriStateOption.ENABLED -> onConfirmed(true)
        TriStateOption.DISABLED -> onConfirmed(false)
        TriStateOption.ASK -> {
            if (isMetered()) {
                return BigButtonsAlertDialog.Builder(context, tintNegativeButton = isRetry)
                    .setIcon(R.drawable.ic_network_cellular)
                    .setTitle(R.string.download_cellular_confirm)
                    .setPositiveButton(R.string.allow_always) { _, _ ->
                        settings.allowDownloadOnMeteredNetwork = TriStateOption.ENABLED
                        onConfirmed(true)
                    }
                    .setNeutralButton(R.string.allow_once) { _, _ -> onConfirmed(true) }
                    .setNegativeButton(R.string.dont_allow) { _, _ ->
                        settings.allowDownloadOnMeteredNetwork = TriStateOption.DISABLED
                        onConfirmed(false)
                    }
            }
            // An unmetered retry has no fresh consent to switch to a metered network.
            onConfirmed(!isRetry)
        }
    }
    return null
}
