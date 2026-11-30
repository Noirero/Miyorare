package org.koitharu.kotatsu.settings.about

import android.graphics.Rect
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.settings.SettingsActivity
import org.koitharu.kotatsu.settings.about.changelog.ChangelogFragment
import org.koitharu.kotatsu.settings.about.whatsnew.ReleaseHighlights
import org.koitharu.kotatsu.settings.about.whatsnew.ReleaseHistoryEntry
import org.koitharu.kotatsu.settings.about.whatsnew.ReleaseHighlightsContent
import org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewCoordinator
import org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewDestinationRouter
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import javax.inject.Inject

@AndroidEntryPoint
class WhatsNewFragment : BaseComposeSettingsFragment(R.string.whats_new_title) {
    @Inject lateinit var coordinator: WhatsNewCoordinator
    private var navigationInFlight = false

    override fun onResume() {
        super.onResume()
        navigationInFlight = false
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            val archiveHost = this
            setContent {
                MiyorareSettingsTheme("about") {
                    val history by produceState<List<ReleaseHistoryEntry>>(emptyList()) {
                        value = coordinator.loadHistory()
                    }
                    var selectedVersion by rememberSaveable { mutableStateOf<String?>(null) }
                    val content by key(selectedVersion) {
                        produceState<Pair<Boolean, ReleaseHighlights?>>(false to null) {
                            val version = selectedVersion
                            value = true to if (version == null) coordinator.load() else coordinator.loadHistorical(version)
                        }
                    }
                    val host = activity as? SettingsActivity
                    ReleaseHighlightsContent(
                        highlights = content.second?.let { if (host == null) it else WhatsNewDestinationRouter.availableEntries(host, it) },
                        loaded = content.first,
                        historyVersions = history.map { it.version },
                        selectedVersion = selectedVersion ?: BuildConfig.VERSION_NAME,
                        onSelectVersion = { selectedVersion = it },
                        nonstable = BuildConfig.BUILD_TYPE != "release",
                        onOlderReleases = if (history.isNotEmpty() || BuildConfig.BUILD_TYPE == "release") {
                            {
                                if (!navigationInFlight && host != null && !host.supportFragmentManager.isStateSaved) {
                                    navigationInFlight = host.router.openExternalBrowser("https://github.com/Noirero/Miyorare/releases")
                                }
                            }
                        } else null,
                        viewportPadding = rememberArchiveViewportPadding(archiveHost),
                        onDestination = { destination ->
                            val host = activity as? SettingsActivity
                            if (!navigationInFlight && host != null) {
                                navigationInFlight = WhatsNewDestinationRouter.open(host, destination)
                            }
                        },
                        onChangelog = {
                            val host = activity as? SettingsActivity
                            if (!navigationInFlight && host != null && !host.supportFragmentManager.isStateSaved) {
                                navigationInFlight = true
                                host.openFragment(ChangelogFragment::class.java, null, isFromRoot = false)
                            }
                        },
                    )
                }
            }
        }
}

/** CoordinatorLayout measures scrolling content for the collapsed app bar, even while expanded.
 * Bound this archive's scroll viewport to the actual visible window instead of that larger child.
 * Read the outer ComposeView (not its padded content) so the calculation cannot feed back on itself.
 */
@Composable
private fun rememberArchiveViewportPadding(host: View): PaddingValues {
    var occlusion by remember(host) { mutableStateOf(0 to 0) }
    DisposableEffect(host) {
        val visible = Rect()
        val window = Rect()
        val location = IntArray(2)
        val rootLocation = IntArray(2)

        fun update() {
            if (!host.isAttachedToWindow || host.height == 0 || !host.getLocalVisibleRect(visible)) return
            host.getLocationOnScreen(location)
            host.getWindowVisibleDisplayFrame(window)
            // Intersect, rather than add insets: the visible frame can already exclude system bars.
            val root = host.rootView
            val insets = ViewCompat.getRootWindowInsets(host)?.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            if (insets != null) {
                root.getLocationOnScreen(rootLocation)
                window.top = maxOf(window.top, rootLocation[1] + insets.top)
                window.bottom = minOf(window.bottom, rootLocation[1] + root.height - insets.bottom)
            }
            val top = maxOf(0, visible.top, window.top - location[1]).coerceAtMost(host.height)
            val bottom = minOf(host.height, visible.bottom, window.bottom - location[1]).coerceAtLeast(top)
            val next = top to (host.height - bottom)
            if (occlusion != next) occlusion = next
        }

        // AppBar offsets can change without a child layout; observe the final screen geometry.
        // Only changes to the measured occlusion cause Compose to remeasure.
        val listener = ViewTreeObserver.OnPreDrawListener {
            update()
            true
        }
        var observer: ViewTreeObserver? = null
        fun detach() {
            observer?.let { if (it.isAlive) it.removeOnPreDrawListener(listener) }
            observer = null
        }
        fun attach() {
            detach()
            observer = host.viewTreeObserver.also { it.addOnPreDrawListener(listener) }
            update()
        }
        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = attach()
            override fun onViewDetachedFromWindow(v: View) = detach()
        }
        host.addOnAttachStateChangeListener(attachListener)
        if (host.isAttachedToWindow) attach()
        onDispose {
            host.removeOnAttachStateChangeListener(attachListener)
            detach()
        }
    }
    return with(LocalDensity.current) {
        PaddingValues(top = occlusion.first.toDp(), bottom = occlusion.second.toDp())
    }
}
