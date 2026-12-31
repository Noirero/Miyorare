package org.koitharu.kotatsu.core.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.core.content.res.use
import androidx.core.view.doOnDetach
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.isNightMode
import com.google.android.material.R as materialR

class SplashThemeResourcesTest {

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
    @Test fun launchChecksThePageOnlyAfterTheLastFlowerFrameAndReleasesOnce() {
        if (BuildConfig.BUILD_TYPE != "debug" || !ValueAnimator.areAnimatorsEnabled()) return
        val gate = MekarHandoff()
        val checked = CountDownLatch(1)
        val detached = CountDownLatch(1)
        var ready = false
        var removals = 0
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setTheme(R.style.Theme_Kotatsu)
                activity.installMekarSplash(gate)
                val decor = activity.window.decorView as ViewGroup
                val overlay = decor.getChildAt(decor.childCount - 1) as ViewGroup
                overlay.doOnDetach { removals++; detached.countDown() }
                gate.bind {
                    assertTrue(overlay.getChildAt(0) is ImageView)
                    assertEquals(1f, overlay.alpha, 0f)
                    checked.countDown()
                    ready
                }
            }
            assertTrue(checked.await(10, TimeUnit.SECONDS))
            scenario.onActivity {
                assertEquals(0, removals)
                ready = true
                it.window.decorView.invalidate()
            }
            assertTrue(detached.await(10, TimeUnit.SECONDS))
            scenario.onActivity {
                assertFalse(gate.waiting)
                assertEquals(1, removals)
            }
        }
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
    @Test fun pauseAndRecreationDiscardLaunchChecks() {
        if (BuildConfig.BUILD_TYPE != "debug") return
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            for (recreate in listOf(false, true)) {
                val gate = MekarHandoff()
                var removals = 0
                scenario.onActivity { activity ->
                    activity.setTheme(R.style.Theme_Kotatsu)
                    activity.installMekarSplash(gate)
                    val decor = activity.window.decorView as ViewGroup
                    decor.getChildAt(decor.childCount - 1).doOnDetach { removals++ }
                    gate.bind { false }
                }
                if (recreate) scenario.recreate() else {
                    scenario.moveToState(Lifecycle.State.STARTED)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                }
                scenario.onActivity {
                    assertFalse(gate.waiting)
                    assertEquals(1, removals)
                }
            }
        }
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
    @Test fun nativeSurfaceSurvivesContentInstallationAndDismissesItself() {
        // The Compose test manifest provides this host in Debug.
        if (BuildConfig.BUILD_TYPE != "debug") return
        val detached = CountDownLatch(1)
        val installed = CountDownLatch(1)
        val settled = CountDownLatch(1)
        lateinit var flower: MekarSurface
        lateinit var content: View
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                // The test host uses a fixed platform light theme, even on night devices.
                activity.setTheme(R.style.Theme_Kotatsu)
                val decor = activity.window.decorView as ViewGroup
                activity.installMekarSplash()
                val overlay = decor.getChildAt(decor.childCount - 1) as ViewGroup
                val attr = if (activity.resources.isNightMode) {
                    android.R.attr.colorBackground
                } else {
                    materialR.attr.colorSurfaceInverse
                }
                val color = activity.getThemeColor(attr, activity.getColor(R.color.miyorare_splash_background))
                assertTrue(Color.luminance(color) < .1f)
                assertEquals(color, (overlay.background as ColorDrawable).color)
                flower = overlay.getChildAt(0) as MekarSurface
                overlay.doOnDetach { detached.countDown() }
                content = View(activity).apply { id = R.id.app_background }
                overlay.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                    override fun onChildViewAdded(parent: View, child: View) {
                        if (child !is ImageView) return
                        val frame = (child.drawable as BitmapDrawable).bitmap
                        assertEquals(flower.width, frame.width)
                        assertEquals(color, frame.getPixel(0, 0))
                        assertEquals(1f, overlay.alpha, 0f)
                        child.doOnPreDraw {
                            assertEquals(flower.left, child.left)
                            assertEquals(flower.top, child.top)
                            settled.countDown()
                        }
                    }
                    override fun onChildViewRemoved(parent: View, child: View) = Unit
                })
                decor.doOnPreDraw {
                    decor.post {
                        activity.setContentView(content)
                        installed.countDown()
                    }
                }
            }
            assertTrue("Content was never installed", installed.await(10, TimeUnit.SECONDS))
            if (ValueAnimator.areAnimatorsEnabled()) {
                assertTrue("Missing final frame", settled.await(15, TimeUnit.SECONDS))
                scenario.onActivity { content.setBackgroundColor(Color.BLACK) }
            }
            assertTrue("Splash blocked the activity", detached.await(15, TimeUnit.SECONDS))
            scenario.onActivity {
                assertTrue(content.isShown)
                if (ValueAnimator.areAnimatorsEnabled()) assertTrue("No native frame", flower.hasFrame)
            }
        }
    }

    @Test fun exitClearsTheCenterBeforeRevealingThePageEvenWithAnimatorsDisabled() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val splash = app.getColor(R.color.miyorare_splash_background)
        val pageColor = app.getColor(if (app.resources.isNightMode) R.color.kotatsu_inverseSurface else R.color.kotatsu_background)
        val page = FrameLayout(app).apply { setBackgroundColor(pageColor) }
        val overlay = FrameLayout(app).apply { setBackgroundColor(splash) }
        page.addView(overlay)
        val still = ImageView(app).apply {
            setImageBitmap(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
                eraseColor(splash)
                setPixel(4, 4, app.getColor(R.color.kotatsu_primary))
            })
        }
        overlay.addView(still, FrameLayout.LayoutParams(8, 8, Gravity.CENTER))
        val size = View.MeasureSpec.makeMeasureSpec(16, View.MeasureSpec.EXACTLY)
        page.measure(size, size)
        page.layout(0, 0, 16, 16)
        val frame = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        val channels = listOf<(Int) -> Int>(Color::red, Color::green, Color::blue)
        for (step in 0..100) {
            MekarExit.applyFrame(step / 100f, overlay, still)
            page.draw(canvas)
            // Compositing the same background twice can round a channel by one level.
            val outside = frame.getPixel(0, 0)
            val edge = frame.getPixel(4, 4)
            for (channel in channels) {
                assertEquals("Bitmap edge at $step", channel(outside).toDouble(), channel(edge).toDouble(), 1.0)
            }
            if (step == 0) assertNotEquals(frame.getPixel(0, 0), frame.getPixel(8, 8))
            if (overlay.alpha < 1f) {
                assertEquals("Logo over page at $step", 0f, still.alpha, 0f)
                assertEquals(frame.getPixel(0, 0), frame.getPixel(8, 8))
            } else {
                assertEquals("Flash before reveal at $step", splash, outside)
            }
        }
        assertEquals(0f, overlay.alpha, 0f)
        assertEquals(pageColor, frame.getPixel(0, 0))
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
                assertTrue(times.zipWithNext().all { (before, after) -> after >= before })
            } else {
                assertTrue(times.isEmpty())
            }
        } finally {
            playback.stop()
        }
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
    @Test fun platformSplashResolvesTheCorrectArtworkForThisBuild() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val icon = requireNotNull(app.getDrawable(R.drawable.miyorare_splash_icon))
        val preview = BuildConfig.BUILD_TYPE == "preview"
        if (preview) assertTrue(icon is LayerDrawable)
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

    @Test fun dayAndNightStartAtTheFirstNativeSampleOrUseTheStaticLogo() {
        if (BuildConfig.BUILD_TYPE == "preview") return
        val app = ApplicationProvider.getApplicationContext<Context>()
        for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            })
            val color = context.getColor(R.color.miyorare_splash_background)
            assertEquals(255, Color.alpha(color))
            assertTrue(Color.luminance(color) < .1f)
            val expected = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
            expected.eraseColor(color)
            fun render(id: Int): Bitmap = expected.copy(Bitmap.Config.ARGB_8888, true).also {
                val drawable = requireNotNull(context.getDrawable(id))
                drawable.setBounds(0, 0, it.width, it.height)
                drawable.draw(Canvas(it))
            }
            val legacy = render(R.drawable.miyorare_splash_window)
            assertEquals(color, legacy.getPixel(0, 0))
            assertTrue(!expected.sameAs(legacy))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                assertTrue(expected.sameAs(render(R.drawable.miyorare_splash_icon)))
                assertTrue(legacy.sameAs(render(R.drawable.miyorare_splash_still)))
            }
        }
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
    @Test fun startingWindowAndPlatformSplashAgreeAcrossSystemAndAppModes() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val preview = BuildConfig.BUILD_TYPE == "preview"
        for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            })
            val background = context.getColor(R.color.miyorare_splash_background)
            fun checkStyle(style: Int, still: Boolean, color: Int) {
                ContextThemeWrapper(context, style).obtainStyledAttributes(intArrayOf(
                    android.R.attr.windowBackground,
                    android.R.attr.windowSplashScreenBackground,
                    android.R.attr.windowSplashScreenAnimatedIcon,
                    android.R.attr.windowSplashScreenAnimationDuration,
                )).use { attrs ->
                    assertEquals(color, attrs.getColor(0, Color.TRANSPARENT))
                    assertEquals(color, attrs.getColor(1, Color.TRANSPARENT))
                    val icon = if (still) R.drawable.miyorare_splash_still else R.drawable.miyorare_splash_icon
                    assertEquals(icon, attrs.getResourceId(2, 0))
                    assertEquals(if (still) 0 else if (preview) 450 else 954, attrs.getInt(3, -1))
                }
            }
            checkStyle(R.style.Theme_Miyorare_Splash, false, background)
            checkStyle(R.style.Theme_Miyorare_Splash_Light, false, if (preview) Color.rgb(255, 248, 252) else background)
            checkStyle(R.style.Theme_Miyorare_Splash_Dark, false, if (preview) Color.rgb(9, 6, 14) else background)
            if (!preview) {
                checkStyle(R.style.Theme_Miyorare_Splash_Still, true, background)
                checkStyle(R.style.Theme_Miyorare_Splash_Light_Still, true, background)
                checkStyle(R.style.Theme_Miyorare_Splash_Dark_Still, true, background)
            }
        }
    }
}
