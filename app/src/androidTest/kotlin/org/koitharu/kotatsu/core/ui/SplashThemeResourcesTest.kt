package org.koitharu.kotatsu.core.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.core.content.res.use
import androidx.core.view.doOnDetach
import androidx.core.view.doOnPreDraw
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R

/** Validates real Android resource resolution, including the inherited existing splash icon. */
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
class SplashThemeResourcesTest {

    @Test fun nativeSurfaceSurvivesContentInstallationAndDismissesItself() {
        // The Compose test manifest provides this host in Debug.
        if (BuildConfig.BUILD_TYPE != "debug") return
        val detached = CountDownLatch(1)
        val installed = CountDownLatch(1)
        lateinit var flower: MekarSurface
        lateinit var content: View
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val decor = activity.window.decorView as ViewGroup
                activity.installMekarSplash()
                val overlay = decor.getChildAt(decor.childCount - 1) as ViewGroup
                flower = overlay.getChildAt(0) as MekarSurface
                overlay.doOnDetach { detached.countDown() }
                content = View(activity)
                decor.doOnPreDraw {
                    decor.post {
                        activity.setContentView(content)
                        installed.countDown()
                    }
                }
            }
            assertTrue("Content was never installed", installed.await(10, TimeUnit.SECONDS))
            assertTrue("Splash blocked the activity", detached.await(15, TimeUnit.SECONDS))
            scenario.onActivity {
                assertTrue(content.isShown)
                if (ValueAnimator.areAnimatorsEnabled()) assertTrue("No native frame", flower.hasFrame)
            }
        }
    }

    @Test fun canvasStartsEmptyAndSettlesOnTheFullyOpenFlower() {
        if (BuildConfig.BUILD_TYPE == "preview") return
        val app = ApplicationProvider.getApplicationContext<Context>()
        val flower = MekarRenderer(requireNotNull(decodeMekarPetals(app.resources)))
        val bitmap = Bitmap.createBitmap(560, 560, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pixels = IntArray(560 * 560)
        fun coverage(ms: Int): Int {
            bitmap.eraseColor(Color.TRANSPARENT)
            flower.draw(canvas, 1f, ms)
            bitmap.getPixels(pixels, 0, 560, 0, 0, 560, 560)
            return pixels.sumOf { Color.alpha(it) }
        }
        val open = coverage(954)
        assertTrue(open > 0)
        assertEquals(0, coverage(0))
        // Integrated alpha relative to the final frame, from Mekar Studio.
        assertEquals(.026f, coverage(108).toFloat() / open, .01f)
        assertEquals(.223f, coverage(270).toFloat() / open, .01f)
        assertEquals(.587f, coverage(414).toFloat() / open, .01f)
        assertEquals(1.039f, coverage(594).toFloat() / open, .01f)
    }

    @Test fun playbackUsesItsOwnLooperAndHonoursDisabledAnimators() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val enabled = ValueAnimator.areAnimatorsEnabled()
        val playback = MekarPlayback(app.resources)
        val done = CountDownLatch(1)
        val times = mutableListOf<Int>()
        var usedMain = false
        try {
            playback.start({ _, ms ->
                usedMain = usedMain || Looper.myLooper() == Looper.getMainLooper()
                times.add(ms)
                true
            }) {
                usedMain = usedMain || Looper.myLooper() == Looper.getMainLooper()
                done.countDown()
            }
            assertTrue(done.await(15, TimeUnit.SECONDS))
            assertTrue(!usedMain)
            if (enabled) {
                val duration = app.resources.getInteger(R.integer.launcher_bloom_duration)
                assertEquals(0, times.first())
                assertTrue(times.any { it in 1 until duration })
                assertEquals(duration, times.last())
            } else {
                assertTrue(times.isEmpty())
            }
        } finally {
            playback.stop()
        }
    }

    @Test fun platformSplashResolvesTheCorrectArtworkForThisBuild() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val icon = requireNotNull(app.getDrawable(R.drawable.miyorare_splash_icon))
        val preview = BuildConfig.BUILD_TYPE == "preview"
        assertTrue(icon is LayerDrawable)
        assertEquals(if (preview) 450 else 954, app.resources.getInteger(R.integer.launcher_bloom_duration))
        if (!preview) {
            val petals = requireNotNull(decodeMekarPetals(app.resources))
            assertEquals(10, petals.size)
            val left = petals.indices.minOf { MekarBloom.x[it] }
            val right = petals.indices.maxOf { MekarBloom.x[it] + petals[it].width }
            assertEquals(320f, (right - left) * MekarBloom.scaleForWindow(1000, 2000), .01f)
            petals.forEachIndexed { i, bitmap ->
                assertTrue(MekarBloom.x[i] + bitmap.width <= 512)
                assertTrue(MekarBloom.y[i] + bitmap.height <= 512)
            }
        }
    }

    @Test fun budBridgesTheSystemIconAndTheFirstPetalsWithoutAnEmptyFrame() {
        if (BuildConfig.BUILD_TYPE == "preview") return
        val app = ApplicationProvider.getApplicationContext<Context>()
        val icon = requireNotNull(app.getDrawable(R.drawable.miyorare_splash_icon))
        val waiting = requireNotNull(app.getDrawable(R.drawable.miyorare_splash_waiting))
        val background = app.getColor(R.color.miyorare_splash_background)
        val backdrop = MekarBackdrop(app)
        val flower = MekarRenderer(requireNotNull(decodeMekarPetals(app.resources)))
        val expected = Bitmap.createBitmap(560, 560, Bitmap.Config.ARGB_8888)
        val actual = Bitmap.createBitmap(560, 560, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(actual)
        val pixels = IntArray(560 * 560)
        expected.eraseColor(background)
        icon.setBounds(0, 0, 560, 560)
        icon.draw(Canvas(expected))
        waiting.setBounds(0, 0, 560, 560)
        waiting.draw(canvas)
        assertTrue(expected.sameAs(actual))
        for (ms in 0..225 step 15) {
            backdrop.draw(canvas, ms)
            flower.draw(canvas, 1f, ms)
            if (ms == 0) assertTrue(expected.sameAs(actual))
            actual.getPixels(pixels, 0, 560, 0, 0, 560, 560)
            assertTrue("Empty startup frame at $ms ms", pixels.count { it != background } > 100)
        }
        expected.eraseColor(background)
        flower.draw(Canvas(expected), 1f, 225)
        assertTrue(expected.sameAs(actual))
    }

    @Test fun fixedLightAndDarkStylesPreserveTheExistingSplashIcon() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        for ((style, color) in listOf(
            R.style.Theme_Miyorare_Splash_Light to Color.rgb(0xFF, 0xF8, 0xFC),
            R.style.Theme_Miyorare_Splash_Dark to Color.rgb(0x09, 0x06, 0x0E),
        )) {
            val themed = ContextThemeWrapper(app, style)
            themed.obtainStyledAttributes(intArrayOf(
                android.R.attr.windowSplashScreenBackground,
                android.R.attr.windowSplashScreenAnimatedIcon,
            )).use { attrs ->
                assertEquals(color, attrs.getColor(0, Color.TRANSPARENT))
                assertEquals(R.drawable.miyorare_splash_icon, attrs.getResourceId(1, 0))
            }
        }
    }
}
