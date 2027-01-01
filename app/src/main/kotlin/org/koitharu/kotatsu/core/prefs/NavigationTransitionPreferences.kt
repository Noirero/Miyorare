package org.koitharu.kotatsu.core.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.R

internal enum class NavigationMotion(val storedValue: String, @StringRes val labelRes: Int) {
	CLASSIC_GLIDE("classic_glide", R.string.navigation_motion_classic),
	ELASTIC_GLIDE("elastic_glide", R.string.navigation_motion_elastic),
	FLUID_LENS("fluid_lens", R.string.navigation_motion_fluid),
	REFRACT_GLASS("refract_glass", R.string.navigation_motion_refract);

	companion object {
		fun parse(value: Any?): NavigationMotion =
			entries.firstOrNull { it.storedValue == value } ?: CLASSIC_GLIDE
	}
}

internal enum class ScreenTransition(val storedValue: String, @StringRes val labelRes: Int) {
	DIRECTIONAL_SLIDE("directional_slide", R.string.navigation_transition_directional),
	FLIP_3D("flip_3d", R.string.navigation_transition_flip_3d),
	CUBE_3D("cube_3d", R.string.navigation_transition_cube_3d),
	CROSSFADE("crossfade", R.string.navigation_transition_crossfade),
	ZOOM("zoom", R.string.navigation_transition_zoom),
	CARD_STACK("card_stack", R.string.navigation_transition_card_stack),
	VERTICAL_SLIDE("vertical_slide", R.string.navigation_transition_vertical_slide),
	CURTAIN_REVEAL("curtain_reveal", R.string.navigation_transition_curtain_reveal);

	companion object {
		fun parse(value: Any?): ScreenTransition =
			entries.firstOrNull { it.storedValue == value } ?: DIRECTIONAL_SLIDE
	}
}

/** The settings screen and main navigation use the same two independent preferences. */
internal class NavigationTransitionPreferences(context: Context) {
	private val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

	val motion: NavigationMotion
		get() = NavigationMotion.parse(read(KEY_MOTION))

	val transition: ScreenTransition
		get() = ScreenTransition.parse(read(KEY_TRANSITION))

	fun setMotion(value: NavigationMotion) {
		prefs.edit().putString(KEY_MOTION, value.storedValue).apply()
	}

	fun setTransition(value: ScreenTransition) {
		prefs.edit().putString(KEY_TRANSITION, value.storedValue).apply()
	}

	fun reset() {
		prefs.edit().remove(KEY_MOTION).remove(KEY_TRANSITION).apply()
	}

	fun subscribe(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
		prefs.registerOnSharedPreferenceChangeListener(listener)

	fun unsubscribe(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
		prefs.unregisterOnSharedPreferenceChangeListener(listener)

	private fun read(key: String): String? = try {
		prefs.getString(key, null)
	} catch (_: ClassCastException) {
		null
	}

	companion object {
		const val KEY_MOTION = "navigation_motion"
		const val KEY_TRANSITION = "screen_transition"
	}
}
