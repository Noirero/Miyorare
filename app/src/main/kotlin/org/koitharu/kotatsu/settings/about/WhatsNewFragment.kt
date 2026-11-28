package org.koitharu.kotatsu.settings.about

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.settings.SettingsActivity
import org.koitharu.kotatsu.settings.about.changelog.ChangelogFragment
import org.koitharu.kotatsu.settings.about.whatsnew.ReleaseHighlights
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
            setContent {
                MiyorareSettingsTheme("about") {
                    val content by produceState<Pair<Boolean, ReleaseHighlights?>>(false to null) {
                        value = true to coordinator.load()
                    }
                    ReleaseHighlightsContent(
                        highlights = content.second,
                        loaded = content.first,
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
