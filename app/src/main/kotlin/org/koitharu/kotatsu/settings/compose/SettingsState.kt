package org.koitharu.kotatsu.settings.compose

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.BottomNavLayout
import org.koitharu.kotatsu.core.prefs.readNormalNavLayout
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.util.ext.findActivity
import org.koitharu.kotatsu.search.domain.SearchResultCache

/**
 * Compose state bound to a SharedPreferences key — the same prefs file `AppSettings` reads
 * from (`PreferenceManager.getDefaultSharedPreferences`). Re-renders on external changes
 * (e.g. legacy preference fragments writing the same key).
 *
 * Use these inside a settings screen so toggles/dialogs feel instantly responsive while
 * staying source-of-truth-consistent with the rest of the app.
 */

@Composable
internal fun normalNavLayoutsAvailable() =
	(LocalContext.current.findActivity() as? BaseActivity<*>)?.supportsSurfaceStyles() == true

@Composable
internal fun rememberNormalNavChoice(): MutableState<String?> = rememberPrefValue(
	key = AppSettings.KEY_NORMAL_NAV_LAYOUT,
	read = { it.readNormalNavLayout() },
	write = { prefs, value -> prefs.edit { putString(AppSettings.KEY_NORMAL_NAV_LAYOUT, value) } },
)

@Composable
internal fun explicitNavLayout(): BottomNavLayout? =
	if (normalNavLayoutsAvailable()) BottomNavLayout.explicit(rememberNormalNavChoice().value) else null

@Composable
internal fun previousNavLayout(): BottomNavLayout =
	BottomNavLayout.resolve(false, null, rememberBooleanPref(AppSettings.KEY_NAV_LEGACY, false).value)

@Composable
fun rememberBooleanPref(key: String, defaultValue: Boolean): MutableState<Boolean> =
	rememberPrefValue(
		key = key,
		read = { prefs ->
			try {
				prefs.getBoolean(key, defaultValue)
			} catch (_: ClassCastException) {
				// Some older builds stored preferences that are now toggles as integers
				// (for example auto_update_extensions=2). SharedPreferences throws instead
				// of coercing the value, so migrate the legacy representation in place.
				val migratedValue = when (val legacyValue = prefs.all[key]) {
					is Number -> legacyValue.toInt() != 0
					is String -> when (legacyValue.trim().lowercase()) {
						"true", "1", "yes", "on" -> true
						"false", "0", "no", "off" -> false
						else -> defaultValue
					}
					else -> defaultValue
				}
				writeBooleanPreference(prefs, key, migratedValue)
				migratedValue
			}
		},
		write = { prefs, value -> writeBooleanPreference(prefs, key, value) },
	)

private fun writeBooleanPreference(prefs: SharedPreferences, key: String, value: Boolean) {
	val write = { prefs.edit { putBoolean(key, value) } }
	if (key == AppSettings.KEY_DISABLE_NSFW) SearchResultCache.mutatePolicy(write) else write()
}

@Composable
fun rememberIntPref(key: String, defaultValue: Int): MutableState<Int> = rememberPrefValue(
	key = key,
	read = { prefs -> prefs.getInt(key, defaultValue) },
	write = { prefs, value -> prefs.edit { putInt(key, value) } },
)

@Composable
fun rememberDetailsBackdropBlurPref(key: String, defaultValue: Int): MutableState<Int> = rememberPrefValue(
	key = key,
	read = { prefs ->
		val raw = prefs.getInt(key, defaultValue)
		when {
			raw <= 0 -> 0
			raw == 1 -> 1
			else -> 2
		}
	},
	write = { prefs, value -> prefs.edit { putInt(key, value) } },
)

@Composable
fun rememberStringPref(key: String, defaultValue: String): MutableState<String> =
	rememberPrefValue(
		key = key,
		read = { prefs -> prefs.getString(key, defaultValue) ?: defaultValue },
		write = { prefs, value -> prefs.edit { putString(key, value) } },
	)

@Composable
fun rememberStringSetPref(
	key: String,
	defaultValue: Set<String>,
): MutableState<Set<String>> = rememberPrefValue(
	key = key,
	read = { prefs -> prefs.getStringSet(key, defaultValue) ?: defaultValue },
	write = { prefs, value -> prefs.edit { putStringSet(key, value) } },
)

@Composable
fun rememberReadingIndicatorPref(key: String): MutableState<String> =
	rememberPrefValue(
		key = key,
		read = { prefs ->
			val value = try {
				prefs.getString(key, null)
			} catch (e: ClassCastException) {
				null
			}
			if (value == null) {
				val legacyEnabled = try {
					prefs.getBoolean(key, true)
				} catch (e: ClassCastException) {
					true
				}
				if (legacyEnabled) ProgressIndicatorMode.PERCENT_READ.name else ProgressIndicatorMode.NONE.name
			} else {
				value
			}
		},
		write = { prefs, value -> prefs.edit { putString(key, value) } },
	)

/**
 * Generic underlying primitive used by the typed helpers above. Hooks an
 * OnSharedPreferenceChangeListener that updates the Compose state whenever the key
 * changes externally.
 */
@Composable
private fun <T> rememberPrefValue(
	key: String,
	read: (SharedPreferences) -> T,
	write: (SharedPreferences, T) -> Unit,
): MutableState<T> {
	val context = LocalContext.current
	val prefs = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
	val state = remember(prefs, key) { mutableStateOf(read(prefs)) }

	DisposableEffect(prefs, key) {
		val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, changedKey ->
			if (changedKey == key) {
				state.value = read(sp)
			}
		}
		prefs.registerOnSharedPreferenceChangeListener(listener)
		onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
	}

	return remember(state, prefs) {
		object : MutableState<T> {
			override var value: T
				get() = state.value
				set(newValue) {
					if (state.value != newValue) {
						state.value = newValue
						write(prefs, newValue)
					}
				}

			override fun component1(): T = value
			override fun component2(): (T) -> Unit = { value = it }
		}
	}
}
