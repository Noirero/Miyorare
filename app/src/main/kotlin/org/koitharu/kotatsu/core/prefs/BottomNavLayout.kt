package org.koitharu.kotatsu.core.prefs

import android.content.SharedPreferences
import androidx.annotation.StringRes
import org.koitharu.kotatsu.R

internal enum class BottomNavLayout(@StringRes val title: Int) {
	LEGACY(R.string.nav_layout_legacy),
	SIDE(R.string.nav_layout_side),
	BELOW(R.string.nav_layout_below);

	companion object {
		fun explicit(stored: String?) = entries.firstOrNull { it.name == stored }

		// Leave the shared boolean intact for Classic, Private and older builds.
		fun resolve(normalModern: Boolean, stored: String?, legacy: Boolean): BottomNavLayout {
			if (normalModern) explicit(stored)?.let { return it }
			return if (legacy) LEGACY else SIDE
		}
	}
}

internal fun SharedPreferences.readNormalNavLayout(): String? = try {
	getString(AppSettings.KEY_NORMAL_NAV_LAYOUT, null)
} catch (_: ClassCastException) {
	null
}
