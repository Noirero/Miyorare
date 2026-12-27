package org.koitharu.kotatsu.reader.domain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.view.LayoutInflater
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.decoder.DecoderFactory
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.databinding.ItemPageBinding
import org.koitharu.kotatsu.reader.ui.pager.PageRender
import org.koitharu.kotatsu.reader.ui.pager.setPageImage
import org.koitharu.kotatsu.reader.ui.pager.vm.PageState
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class ReaderTileFailureRegressionTest {
    @Test fun ssivBaseTileFailureConvertsOnceThenOffersRetry() = runBlocking(Dispatchers.Main) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val themed = ContextThemeWrapper(context, R.style.Theme_Kotatsu)
        val image = ItemPageBinding.inflate(LayoutInflater.from(themed)).ssiv
        val uri = Uri.parse("android.resource://${context.packageName}/${R.drawable.ic_error_large}")
        val source = ImageSource.uri(uri).region(Rect(0, 0, 64, 64))
        val failure = IOException("fixture")
        val state = MutableStateFlow<PageState>(PageState.Empty)
        var conversions = 0
        val render = PageRender(this, state, { error("Unexpected success") }) { request, input, error ->
            assertSame(request, state.value)
            assertEquals(uri, input)
            assertSame(failure, error)
            conversions++
        }
        image.regionDecoderFactory = object : DecoderFactory<ImageRegionDecoder> {
            override val bitmapConfig = Bitmap.Config.ARGB_8888
            override fun make() = object : ImageRegionDecoder {
                override fun init(context: Context, uri: Uri) = Point(64, 64)
                override fun init(context: Context, source: ImageSource) = Point(64, 64)
                override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap = throw failure
                override val isReady = true
                override fun recycle() = Unit
            }
        }
        val canvas = Canvas(Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        image.layout(0, 0, 64, 64)
        image.addOnImageEventListener(render)
        render.setActive(true)
        try {
            for (converted in listOf(false, true)) {
                val page = PageState.Loaded(source, converted)
                state.value = page
                render.start(page)
                image.setPageImage(source, page)
                withTimeout(10_000) {
                    while (state.value === page) {
                        image.draw(canvas)
                        delay(16)
                    }
                }
                assertEquals(1, conversions)
                if (converted) assertSame(failure, (state.value as PageState.Error).error)
                else assertTrue(state.value is PageState.Converting)
            }
        } finally {
            render.clear()
            image.recycle()
        }
    }
}
