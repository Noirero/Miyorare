package org.koitharu.kotatsu.favourites.ui

import android.app.Instrumentation
import android.content.SharedPreferences
import android.util.AtomicFile
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.ConfigurationCompat
import androidx.preference.PreferenceManager
import org.junit.runners.model.MultipleFailureException
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.favourites.domain.FavouriteDisplayPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteNavigationPreferences
import org.koitharu.kotatsu.restoreDefaultNightMode
import org.koitharu.kotatsu.settings.about.whatsnew.ReleaseIdentity
import org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewEligibility
import org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewStateStore
import java.io.File

/** Captured before injection. A recovery run can inherit both an upgrade and saved UI choices. */
internal class CategoryUiFixture(private val instrumentation: Instrumentation) {
	private val context = instrumentation.targetContext
	private val configuration get() = context.resources.configuration
	private val uiMode = configuration.uiMode
	private val locales = ConfigurationCompat.getLocales(configuration)
	private val night = AppCompatDelegate.getDefaultNightMode()
	private val applicationLocales = AppCompatDelegate.getApplicationLocales()
	private val undo = mutableListOf<() -> Unit>()

	init {
		val keys = setOf(
			AppSettings.KEY_THEME, AppSettings.KEY_APP_LOCALE, AppSettings.KEY_NAV_MAIN,
			AppSettings.KEY_ONBOARDING_COMPLETED, AppSettings.KEY_ONBOARDING_INSTALL_ID,
			AppSettings.KEY_ALL_FAVOURITES_VISIBLE, AppSettings.KEY_FAVORITES_ORDER,
			AppSettings.KEY_LIST_MODE, AppSettings.KEY_LIST_MODE_FAVORITES,
			MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
			MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareAppearance.KEY_CUSTOM_ACCENT,
			MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC,
		)
		capture(PreferenceManager.getDefaultSharedPreferences(context)) {
			it in keys || it.startsWith("favourites_") || it.startsWith(AppSettings.KEY_FAVORITES_PINNED)
		}
		for (name in listOf("favourite_content_types", "normal_favourite_category_memory", "favourite_set_navigation")) {
			capture(context.getSharedPreferences(name, 0)) { true }
		}
		captureFile("onboarding_install_id")
		captureFile("favourites_private_shelf_filter")
		captureFile(FavouriteDisplayPreferences.PRIVATE_MENU_SET_FILE)
		captureFile(FavouriteDisplayPreferences.PRIVATE_DISPLAY_FILE)
		captureFile(FavouriteNavigationPreferences.PRIVATE_FILE)
	}

	fun acknowledgeRelease(store: WhatsNewStateStore) = synchronized(store) {
		captureFile("whats-new-state.json", store)
		val current = ReleaseIdentity(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
		check(store.write(current))
		val stored = checkNotNull(store.read())
		check(!WhatsNewEligibility.shouldShow(current, stored, upgraded = true))
		check(!WhatsNewEligibility.shouldShow(current, stored, upgraded = false))
	}

	private fun captureFile(name: String, lock: Any = this) {
		val file = AtomicFile(File(context.noBackupFilesDir, name))
		fun read(): ByteArray? = try {
			file.readFully()
		} catch (e: java.io.FileNotFoundException) {
			if (file.baseFile.exists()) throw e
			null
		}
		val before = read()
		undo.add {
			synchronized(lock) {
				if (!before.contentEquals(read())) {
					if (before == null) file.delete() else {
						val stream = file.startWrite()
						try {
							stream.write(before)
							file.finishWrite(stream)
						} catch (failure: Throwable) {
							file.failWrite(stream)
							throw failure
						}
					}
				}
				check(before.contentEquals(read()))
			}
		}
	}

	private fun capture(prefs: SharedPreferences, include: (String) -> Boolean) {
		fun snapshot() = prefs.all.filterKeys(include)
		val before = snapshot()
		undo.add {
			val now = snapshot()
			val edit = prefs.edit()
			for (key in before.keys + now.keys) {
				if (before[key] == now[key]) continue
				when (val v = before[key]) {
					null -> edit.remove(key)
					is Boolean -> edit.putBoolean(key, v)
					is Int -> edit.putInt(key, v)
					is Long -> edit.putLong(key, v)
					is Float -> edit.putFloat(key, v)
					is String -> edit.putString(key, v)
					is Set<*> -> edit.putStringSet(key, v.map { it as String }.toSet())
					else -> error("Unsupported preference type")
				}
			}
			check(edit.commit() && before == snapshot())
		}
	}

	fun restore() {
		undo.add {
			if (AppCompatDelegate.getDefaultNightMode() != night) instrumentation.restoreDefaultNightMode(night)
			if (AppCompatDelegate.getApplicationLocales() != applicationLocales) {
				instrumentation.runOnMainSync { AppCompatDelegate.setApplicationLocales(applicationLocales) }
			}
			instrumentation.waitForIdleSync()
			check(AppCompatDelegate.getDefaultNightMode() == night)
			check(AppCompatDelegate.getApplicationLocales() == applicationLocales)
			check(configuration.uiMode == uiMode && ConfigurationCompat.getLocales(configuration) == locales)
		}
		// Restore the other settings even when one readback failed. Never print their contents.
		MultipleFailureException.assertEmpty(undo.mapNotNull { runCatching(it).exceptionOrNull() })
	}
}
