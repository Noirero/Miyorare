package org.koitharu.kotatsu.list.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.SurfaceStyles
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences

/** One main-thread listener for the application preferences, including while holders are pooled.
 * Only the revision is shared. Each overlay owns its drawables and resolves its own resources. */
internal object CoverOverlayAppearance : SharedPreferences.OnSharedPreferenceChangeListener {
	private var observing = false
	var revision = 0L
		private set

	fun observe(context: Context) {
		if (observing) return
		PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
			.registerOnSharedPreferenceChangeListener(this)
		observing = true
	}

	override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
		when (key) {
			null, SurfaceStyles.KEY, VisualEffectPreferences.KEY_LEVEL,
			AppSettings.KEY_THEME, AppSettings.KEY_COLOR_THEME, AppSettings.KEY_THEME_AMOLED,
			MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
			MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareAppearance.KEY_PRIVATE_FAVOURITES_THEME,
			MiyorareAppearance.KEY_CUSTOM_ACCENT, MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC,
			MiyorareAppearance.KEY_CUSTOM_BACKGROUND_INTENSITY, MiyorareAppearance.KEY_CUSTOM_BACKGROUND_PRIMARY,
			MiyorareAppearance.KEY_CUSTOM_BACKGROUND_SECONDARY, MiyorareAppearance.KEY_CUSTOM_BACKGROUND_TERTIARY,
			MiyorareAppearance.KEY_CUSTOM_BACKGROUND_REVISION, MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE,
			MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY -> revision++
		}
	}
}
