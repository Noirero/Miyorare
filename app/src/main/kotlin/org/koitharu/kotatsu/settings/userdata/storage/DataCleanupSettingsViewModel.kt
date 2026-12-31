package org.koitharu.kotatsu.settings.userdata.storage

import android.annotation.SuppressLint
import android.webkit.WebStorage
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import coil3.ImageLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runInterruptible
import okhttp3.Cache
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.image.MiyorareImageDiskCache
import org.koitharu.kotatsu.core.image.StoredMangaCoverStore
import org.koitharu.kotatsu.core.network.cookies.MutableCookieJar
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.local.library.SmartLocalCoverCache
import org.koitharu.kotatsu.local.data.CacheDir
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.domain.DeleteReadChaptersUseCase
import org.koitharu.kotatsu.search.domain.MangaSearchRepository
import org.koitharu.kotatsu.tracker.domain.FeedAction
import org.koitharu.kotatsu.tracker.domain.TrackingRepository
import java.util.EnumMap
import javax.inject.Inject
import javax.inject.Provider
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@HiltViewModel
class DataCleanupSettingsViewModel @Inject constructor(
    private val storageManager: LocalStorageManager,
    private val httpCache: Cache,
    private val searchRepository: MangaSearchRepository,
    private val trackingRepository: TrackingRepository,
    private val cookieJar: MutableCookieJar,
    private val deleteReadChaptersUseCase: DeleteReadChaptersUseCase,
    private val mangaDataRepositoryProvider: Provider<MangaDataRepository>,
    private val coil: ImageLoader,
    private val imageDiskCache: MiyorareImageDiskCache,
    private val storedMangaCoverStore: StoredMangaCoverStore,
    private val smartLocalCoverCache: SmartLocalCoverCache,
) : BaseViewModel() {

    val onActionDone = MutableEventFlow<ReversibleAction>()
    val loadingKeys = MutableStateFlow(emptySet<String>())

    val searchHistoryCount = MutableStateFlow(-1)
    val feedItemsCount = MutableStateFlow(-1)
    val httpCacheSize = MutableStateFlow(-1L)
    val coverCacheSize = MutableStateFlow(-1L)
    val cacheSizes = EnumMap<CacheDir, MutableStateFlow<Long>>(CacheDir::class.java)

    val onChaptersCleanedUp = MutableEventFlow<Pair<Int, Long>>()

    val isBrowserDataCleanupEnabled: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)

    init {
        CacheDir.entries.forEach {
            cacheSizes[it] = MutableStateFlow(-1L)
        }
        launchJob(Dispatchers.Default) {
            searchHistoryCount.value = searchRepository.getSearchHistoryCount()
        }
        launchJob(Dispatchers.Default) {
            feedItemsCount.value = trackingRepository.getNormalLogsCount()
        }
        CacheDir.entries.forEach { cache ->
            launchJob(Dispatchers.Default) {
                checkNotNull(cacheSizes[cache]).value = storageManager.computeCacheSize(cache)
            }
        }
        launchJob(Dispatchers.IO) {
            coverCacheSize.value = coverStorageSize()
        }
        launchJob(Dispatchers.Default) {
            httpCacheSize.value = runInterruptible { httpCache.size() }
        }
    }

    fun clearCache(key: String, vararg caches: CacheDir) {
        launchJob(Dispatchers.Default) {
            try {
                loadingKeys.update { it + key }
                for (cache in caches) {
                    if (cache == CacheDir.THUMBS) {
                        // Coil owns the active journal for image_cache. Clear through the routed
                        // cache and do not delete that directory behind Coil's back.
                        coil.memoryCache?.clear()
                        imageDiskCache.clearVolatile()
                    } else {
                        storageManager.clearCache(cache)
                    }
                    checkNotNull(cacheSizes[cache]).value = storageManager.computeCacheSize(cache)
                }
            } finally {
                loadingKeys.update { it - key }
            }
        }
    }

    fun clearCoverCache() {
        launchJob(Dispatchers.IO) {
            try {
                loadingKeys.update { it + KEY_COVER_CACHE_CLEAR }
                // Memory entries can otherwise keep a just-cleared cover visible until eviction.
                coil.memoryCache?.clear()
                imageDiskCache.clearCovers()
                storedMangaCoverStore.clear()
                smartLocalCoverCache.clear()
                coverCacheSize.value = coverStorageSize()
            } finally {
                loadingKeys.update { it - KEY_COVER_CACHE_CLEAR }
            }
        }
    }

    private suspend fun coverStorageSize(): Long =
        imageDiskCache.coverSize + storedMangaCoverStore.size() + smartLocalCoverCache.size()

    fun clearHttpCache() {
        launchJob(Dispatchers.Default) {
            try {
                loadingKeys.update { it + AppSettings.KEY_HTTP_CACHE_CLEAR }
                val size = runInterruptible(Dispatchers.IO) {
                    httpCache.evictAll()
                    httpCache.size()
                }
                httpCacheSize.value = size
            } finally {
                loadingKeys.update { it - AppSettings.KEY_HTTP_CACHE_CLEAR }
            }
        }
    }

    fun clearSearchHistory() {
        launchJob(Dispatchers.Default) {
            searchRepository.clearSearchHistory()
            searchHistoryCount.value = searchRepository.getSearchHistoryCount()
            onActionDone.call(ReversibleAction(R.string.search_history_cleared, null))
        }
    }

    fun clearCookies() {
        launchJob {
            cookieJar.clear()
            onActionDone.call(ReversibleAction(R.string.cookies_cleared, null))
        }
    }

    @SuppressLint("RequiresFeature")
    fun clearBrowserData() {
        launchJob {
            try {
                loadingKeys.update { it + AppSettings.KEY_WEBVIEW_CLEAR }
                val storage = WebStorage.getInstance()
                suspendCoroutine { cont ->
                    WebStorageCompat.deleteBrowsingData(storage) {
                        cont.resume(Unit)
                    }
                }
                onActionDone.call(ReversibleAction(R.string.updates_feed_cleared, null))
            } finally {
                loadingKeys.update { it - AppSettings.KEY_WEBVIEW_CLEAR }
            }
        }
    }

    fun clearUpdatesFeed() {
        launchJob(Dispatchers.Default) {
            try {
                loadingKeys.update { it + AppSettings.KEY_UPDATES_FEED_CLEAR }
                trackingRepository.clearFeed(FeedAction.Normal, clearCounters = false)
                feedItemsCount.value = trackingRepository.getNormalLogsCount()
                onActionDone.call(ReversibleAction(R.string.updates_feed_cleared, null))
            } finally {
                loadingKeys.update { it - AppSettings.KEY_UPDATES_FEED_CLEAR }
            }
        }
    }

    fun clearMangaData() {
        launchJob(Dispatchers.Default) {
            try {
                loadingKeys.update { it + AppSettings.KEY_CLEAR_MANGA_DATA }
                trackingRepository.gcNormal()
                val repository = mangaDataRepositoryProvider.get()
                repository.cleanupLocalManga()
                repository.cleanupDatabase()
                onActionDone.call(ReversibleAction(R.string.updates_feed_cleared, null))
            } finally {
                loadingKeys.update { it - AppSettings.KEY_CLEAR_MANGA_DATA }
            }
        }
    }

    fun cleanupChapters() {
        launchJob(Dispatchers.Default) {
            try {
                loadingKeys.update { it + AppSettings.KEY_CHAPTERS_CLEAR }
                val oldSize = storageManager.computeStorageSize()
                val chaptersCount = deleteReadChaptersUseCase.invoke()
                val newSize = storageManager.computeStorageSize()
                onChaptersCleanedUp.call(chaptersCount to oldSize - newSize)
            } finally {
                loadingKeys.update { it - AppSettings.KEY_CHAPTERS_CLEAR }
            }
        }
    }

    companion object {
        const val KEY_COVER_CACHE_CLEAR = "cover_cache_clear"
    }
}
