package org.koitharu.kotatsu.core.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Resources
import android.os.Build
import androidx.annotation.StyleRes
import androidx.appcompat.app.AppCompatDelegate
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R

/**
 * Persist the next platform splash independently of Android's current system night mode.
 * The regular app UI continues to use AppCompatDelegate and AppSettings.KEY_THEME.
 */
internal object SplashThemeController {

    @StyleRes
    internal fun themeForDisplayMode(mode: Int, still: Boolean = false): Int = when (mode) {
        AppCompatDelegate.MODE_NIGHT_YES ->
            if (still) R.style.Theme_Miyorare_Splash_Dark_Still else R.style.Theme_Miyorare_Splash_Dark
        AppCompatDelegate.MODE_NIGHT_NO ->
            if (still) R.style.Theme_Miyorare_Splash_Light_Still else R.style.Theme_Miyorare_Splash_Light
        else -> if (still) R.style.Theme_Miyorare_Splash_Still else Resources.ID_NULL
    }

    private var lastAppliedTheme: Int? = null

    fun sync(activity: Activity, displayMode: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        // The starting window exists before application code can read motion preferences.
        val still = BuildConfig.BUILD_TYPE != "preview" && !ValueAnimator.areAnimatorsEnabled()
        val target = themeForDisplayMode(displayMode, still)
        if (lastAppliedTheme == target) return
        activity.splashScreen.setSplashScreenTheme(target)
        lastAppliedTheme = target
    }
}
