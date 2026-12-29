package org.koitharu.kotatsu.core.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.ContextThemeWrapper
import androidx.core.content.res.use
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R

/** Validates real Android resource resolution, including the inherited existing splash icon. */
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
class SplashThemeResourcesTest {

    @Test fun appCanvasDrawsDistinctOpenFoldedAndBloomingFrames() {
        if (BuildConfig.BUILD_TYPE == "preview") return
        val app = ApplicationProvider.getApplicationContext<Context>()
        val images = requireNotNull(decodeMekarPetals(app.resources))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val flower = MekarView(app)
            flower.layout(0, 0, 500, 900)
            val bitmap = Bitmap.createBitmap(500, 900, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val pixels = IntArray(500 * 900)
            fun visiblePixels(ms: Int): Int {
                bitmap.eraseColor(Color.TRANSPARENT)
                flower.elapsed = ms
                flower.draw(canvas)
                bitmap.getPixels(pixels, 0, 500, 0, 0, 500, 900)
                return pixels.count { Color.alpha(it) >= 128 }
            }
            // A draw before decoding finishes must not discard the later animation.
            assertEquals(0, visiblePixels(0))
            flower.petals = images
            val open = visiblePixels(0)
            val folded = visiblePixels(220)
            val bloom = visiblePixels(690)
            assertTrue(folded > 0 && open > folded * 3 && bloom > folded * 3)
        }
    }

    @Test fun platformSplashResolvesTheCorrectArtworkForThisBuild() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val icon = requireNotNull(app.getDrawable(R.drawable.miyorare_splash_icon))
        val preview = BuildConfig.BUILD_TYPE == "preview"
        assertTrue(if (preview) icon is LayerDrawable else icon is InsetDrawable)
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
