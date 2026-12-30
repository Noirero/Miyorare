package org.koitharu.kotatsu.core.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.ContextThemeWrapper
import androidx.core.content.res.use
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R

@SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
class SplashThemeResourcesTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun platformOwnsOneBloomAndKeepsTheOpenFlower() {
        val icon = requireNotNull(app.getDrawable(R.drawable.miyorare_splash_icon))
        val duration = app.resources.getInteger(R.integer.launcher_bloom_duration)
        if (BuildConfig.BUILD_TYPE == "preview") {
            assertTrue(icon is LayerDrawable)
            assertEquals(450, duration)
            return
        }
        require(icon is AnimationDrawable)
        assertTrue(icon.isOneShot)
        assertEquals(954, duration)
        val size = app.resources.getDimensionPixelSize(R.dimen.miyorare_splash_size)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pixels = IntArray(size * size)
        val coverage = mutableMapOf<Int, Int>()
        var elapsed = 0
        for (i in 0 until icon.numberOfFrames) {
            val frame = icon.getFrame(i)
            bitmap.eraseColor(Color.TRANSPARENT)
            frame.setBounds(0, 0, size, size)
            frame.draw(canvas)
            bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
            val area = pixels.sumOf { Color.alpha(it) }
            assertTrue("Empty frame at $elapsed ms", area > 0)
            coverage[elapsed] = area
            elapsed += icon.getDuration(i)
        }
        assertEquals(duration, elapsed)
        val open = coverage.getValue(duration).toFloat()
        assertTrue(coverage.getValue(0) / open < .10f)
        // Integrated alpha at reference times in the ten-petal motion, after the bud fades.
        assertEquals(.23f, coverage.getValue(272) / open, .025f)
        assertEquals(.59f, coverage.getValue(416) / open, .025f)
        assertEquals(1.04f, coverage.getValue(592) / open, .025f)
        val still = requireNotNull(app.getDrawable(R.drawable.miyorare_splash_still))
        val expected = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        still.setBounds(0, 0, size, size)
        still.draw(Canvas(expected))
        assertTrue(expected.sameAs(bitmap))
    }

    @Test fun platformThemesPreserveColorsAndMotionChoice() {
        for ((style, color, icon) in listOf(
            Triple(R.style.Theme_Miyorare_Splash, app.getColor(R.color.miyorare_splash_background), R.drawable.miyorare_splash_icon),
            Triple(R.style.Theme_Miyorare_Splash_Light, 0xFFFFF8FC.toInt(), R.drawable.miyorare_splash_icon),
            Triple(R.style.Theme_Miyorare_Splash_Dark, 0xFF09060E.toInt(), R.drawable.miyorare_splash_icon),
            Triple(R.style.Theme_Miyorare_Splash_Still, app.getColor(R.color.miyorare_splash_background), R.drawable.miyorare_splash_still),
            Triple(R.style.Theme_Miyorare_Splash_Light_Still, 0xFFFFF8FC.toInt(), R.drawable.miyorare_splash_still),
            Triple(R.style.Theme_Miyorare_Splash_Dark_Still, 0xFF09060E.toInt(), R.drawable.miyorare_splash_still),
        )) {
            ContextThemeWrapper(app, style).obtainStyledAttributes(intArrayOf(
                android.R.attr.windowSplashScreenBackground,
                android.R.attr.windowSplashScreenAnimatedIcon,
                android.R.attr.windowSplashScreenAnimationDuration,
            )).use { attrs ->
                assertEquals(color, attrs.getColor(0, Color.TRANSPARENT))
                assertEquals(icon, attrs.getResourceId(1, 0))
                val duration = if (icon == R.drawable.miyorare_splash_still) 0
                    else app.resources.getInteger(R.integer.launcher_bloom_duration)
                assertEquals(duration, attrs.getInt(2, -1))
            }
        }
    }
}
