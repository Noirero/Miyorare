package org.koitharu.kotatsu.settings.about.whatsnew

import android.content.ActivityNotFoundException
import android.content.Intent
import org.koitharu.kotatsu.core.nav.AppRouter
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import org.koitharu.kotatsu.download.ui.list.DownloadsActivity
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.stats.ui.StatsActivity
import org.koitharu.kotatsu.main.ui.MainActivity
import org.koitharu.kotatsu.settings.AppearanceSettingsFragment
import org.koitharu.kotatsu.settings.BackupSettingsFragment
import org.koitharu.kotatsu.settings.SettingsActivity
import org.koitharu.kotatsu.settings.about.WhatsNewFragment
import org.koitharu.kotatsu.settings.nav.NavConfigFragment
import org.koitharu.kotatsu.settings.nav.NavigationTransitionSettingsFragment
import org.koitharu.kotatsu.settings.sources.ExtensionsSettingsFragment

/** Explicit allowlist: no arbitrary Intent, reflection, private-space or destructive actions. */
internal object WhatsNewDestinationRouter {
    const val ACTION_OPEN = "org.noirero.miyorare.action.WHATS_NEW_DESTINATION"
    const val EXTRA_DESTINATION = "whats_new_destination"

    fun settingsFragment(destination: FeatureDestination): Fragment? = when (destination) {
        FeatureDestination.SCREEN_TRANSITIONS -> NavigationTransitionSettingsFragment()
        FeatureDestination.APPEARANCE -> AppearanceSettingsFragment()
        FeatureDestination.SOURCES_EXTENSIONS -> ExtensionsSettingsFragment()
        FeatureDestination.BACKUP_RESTORE -> BackupSettingsFragment()
        FeatureDestination.NAVIGATION_CONFIGURATION -> NavConfigFragment()
        FeatureDestination.WHATS_NEW -> WhatsNewFragment()
        else -> null
    }

    /** Availability is shared by presentation and click handling, without launching anything. */
    fun isAvailable(host: FragmentActivity, destination: FeatureDestination): Boolean {
        if (host.isFinishing || host.isDestroyed) return false
        if (host is MainActivity && !host.appProtectHelper.isUnlockedFlow.value) return false
        if (host is SettingsActivity && (host.intent.action == AppRouter.ACTION_PRIVATE_FAVOURITES_SETTINGS ||
                host.intent.action == AppRouter.ACTION_PRIVATE_EXTENSIONS_SETTINGS)) return false
        val activity = when (destination) {
            FeatureDestination.DOWNLOADS -> DownloadsActivity::class.java
            FeatureDestination.READER_JOURNEY -> StatsActivity::class.java
            FeatureDestination.DISCOVERY_HUB -> MainActivity::class.java
            else -> {
                if (settingsFragment(destination) == null) return false
                SettingsActivity::class.java
            }
        }
        return host.packageManager.resolveActivity(Intent(host, activity), 0)?.activityInfo
            ?.let { it.enabled && it.applicationInfo.enabled } == true
    }

    fun availableEntries(host: FragmentActivity, catalog: ReleaseHighlights): ReleaseHighlights =
        catalog.copy(entries = catalog.entries.map { entry ->
            entry.copy(destination = entry.destination?.takeIf { isAvailable(host, it) })
        })

    fun open(host: FragmentActivity, destination: FeatureDestination): Boolean {
        if (host.isFinishing || host.isDestroyed || host.supportFragmentManager.isStateSaved ||
            !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !isAvailable(host, destination)) return false
        return try {
            when (destination) {
                FeatureDestination.DOWNLOADS -> {
                    // Release information must not inherit a Private workspace from its host.
                    host.startActivity(Intent(host, DownloadsActivity::class.java)
                        .putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue))
                    true
                }
                FeatureDestination.READER_JOURNEY -> {
                    host.startActivity(Intent(host, StatsActivity::class.java))
                    true
                }
                FeatureDestination.DISCOVERY_HUB -> {
                    if (host is MainActivity) host.openWhatsNewDiscovery() else {
                        host.startActivity(Intent(host, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra(MainActivity.EXTRA_OPEN_WHATS_NEW_DISCOVERY, true)
                        })
                        true
                    }
                }
                else -> {
                    val fragment = settingsFragment(destination) ?: return false
                    if (host is SettingsActivity) {
                        host.openFragment(fragment.javaClass, null, isFromRoot = false)
                    } else {
                        host.startActivity(Intent(host, SettingsActivity::class.java).apply {
                            action = ACTION_OPEN
                            putExtra(EXTRA_DESTINATION, destination.name)
                        })
                    }
                    true
                }
            }
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
