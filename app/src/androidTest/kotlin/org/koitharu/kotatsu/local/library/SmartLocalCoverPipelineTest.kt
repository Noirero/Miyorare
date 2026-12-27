package org.koitharu.kotatsu.local.library

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.text.style.StyleSpan
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.asDrawable
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.intercept.Interceptor
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.ScaleDrawable
import coil3.toBitmap
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.components.ActivityComponent
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.internal.platform.PlatformRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.local.data.input.LocalPdfCache
import org.koitharu.kotatsu.local.data.LocalStorageCache
import org.koitharu.kotatsu.local.data.PageCache
import org.koitharu.kotatsu.local.data.LocalRoutingMangaRepository
import org.koitharu.kotatsu.core.image.BitmapDecoderCompat
import org.koitharu.kotatsu.core.image.MiyorareImageDiskCache
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.util.ext.mangaExtra
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.toZipUri
import org.koitharu.kotatsu.core.util.ext.stableMangaCoverKey
import org.koitharu.kotatsu.local.library.LocalTreeScanner.Node
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.reader.domain.PageLoader
import org.koitharu.kotatsu.reader.ui.pdfResultLabel
import org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity

/** Executes real ImageRequests, domain owners, SAF copies, PdfRenderer, and encoded thumbnails. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class SmartLocalCoverPipelineTest {
    @get:Rule var hilt = HiltAndroidRule(this)
    @Inject lateinit var repository: MangaDataRepository
    @Inject lateinit var database: MangaDatabase
    @Inject lateinit var filePolicy: org.koitharu.kotatsu.local.files.NormalFilePolicy
    @Inject @PageCache lateinit var pageStorage: LocalStorageCache
    @Inject lateinit var localRouting: LocalRoutingMangaRepository
    private lateinit var context: FixtureContext
    private lateinit var library: SmartLocalLibrary
    private lateinit var reader: CountingReader
    private lateinit var cache: SmartLocalCoverCache
    private var loader: ImageLoader? = null
    private var beforePresentation: (suspend () -> Unit)? = null
    private var previousPdfContext: Context? = null
    private val counts = Counts()
    private val readerPageDirectories = HashSet<File>()
    private val resolver get() = context.contentResolver
    private val provider = Uri.parse("content://org.noirero.miyorare.test.cover-fixtures")
    private val rootUri = DocumentsContract.buildTreeDocumentUri(provider.authority, "root").toString()

    @Before fun setUp() {
        hilt.inject()
        context = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        previousPdfContext = PlatformRegistry.applicationContext
        PlatformRegistry.applicationContext = context
        fixtureGrant(false)
        call("fixture-reset")
        context.getSharedPreferences("smart_local_library", Context.MODE_PRIVATE).edit().putString("roots",
            JSONArray().put(JSONObject().put("uri", rootUri).put("name", "Fixture")).toString()).commit()
        owners()
    }

    @After fun tearDown() {
        loader?.shutdown()
        call("fixture-reset")
        context.getSharedPreferences("smart_local_library", Context.MODE_PRIVATE).edit().clear().commit()
        readerPageDirectories.forEach { it.deleteRecursively() }
        context.storage.deleteRecursively()
        PlatformRegistry.applicationContext = previousPdfContext
        fixtureGrant(true)
    }

    @Test fun coldPdfRecreateOwnersWarmHitNeverExtractsMaterializesOrRendersAgain() = runBlocking {
        put("book.pdf", pdf(Color.RED), padding = 1024 * 1024)
        library.scan()
        val manga = library.state.value.books.single().toManga(false)
        val cold = request(manga)
        assertEquals(1, counts.extract)
        assertEquals(0, counts.materialize)
        assertEquals(1, counts.render)
        assertTrue(cache.size() > 0L)
        assertTrue(contentFiles().isEmpty())
        assertEquals(1, metrics().getInt("opens"))
        assertClosedDescriptors()
        assertEquals(1, counts.descriptors.size)

        // All relevant owners are recreated from the same persisted index/files. No in-memory
        // cache, cached PDF render, or previous reader object survives this lifecycle boundary.
        loader!!.shutdown(); loader = null
        owners(); call("fixture-metrics-reset")
        val warm = request(manga)
        assertEquals(cold.image.toBitmap().getPixel(10, 10), warm.image.toBitmap().getPixel(10, 10))
        assertEquals(1, counts.extract)
        assertEquals(0, counts.materialize)
        assertEquals(1, counts.render)
        assertEquals(0, metrics().getInt("opens"))
        assertEquals(0, metrics().getInt("queries"))
        assertTrue(contentFiles().isEmpty())
    }

    @Test fun nonSeekableAndRejectedDescriptorsUseTemporaryFallbackThenWarmReuse() = runBlocking {
        put("pipe.pdf", pdf(Color.RED)); descriptorMode("pipe.pdf", "pipe")
        put("rejected.pdf", pdf(Color.BLUE)); descriptorMode("rejected.pdf", "reject-once")
        library.scan(); call("fixture-metrics-reset")
        val books = library.state.value.books
        val cold = books.associate { it.id to library.cover(it.id)!! }
        assertEquals(2, counts.materialize)
        assertEquals(3, counts.render) // Pipe rejected by PdfRenderer; both copies render.
        assertEquals(4, metrics().getInt("opens"))
        assertEquals(1, counts.descriptors.size)
        assertClosedDescriptors()
        assertTrue(contentFiles().isEmpty())
        owners(); call("fixture-metrics-reset")
        books.forEach { assertArrayEquals(cold.getValue(it.id), library.cover(it.id)) }
        assertEquals(2, counts.extract)
        assertEquals(2, counts.materialize)
        assertEquals(3, counts.render)
        assertEquals(0, metrics().getInt("opens"))
        assertEquals(0, metrics().getInt("queries"))
    }

    @Test fun directRendererFailureClosesDescriptorBeforeSuccessfulFallback() = runBlocking {
        put("book.pdf", pdf(Color.GREEN)); library.scan()
        reader.directGate = { throw IOException("Controlled direct-access failure") }
        val bytes = library.cover(library.state.value.books.single().id)!!
        assertJpeg(bytes)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!
        try {
            // The grid recipe deliberately uses lossy JPEG for this opaque PDF; retain a
            // strict channel bound while testing fallback content rather than PNG identity.
            val pixel = bitmap.getPixel(10, 10)
            assertEquals(255, Color.alpha(pixel))
            assertTrue(Color.green(pixel) >= 253 && Color.red(pixel) <= 2 && Color.blue(pixel) <= 2)
        } finally { bitmap.recycle() }
        assertEquals(1, counts.materialize)
        assertEquals(2, counts.render)
        assertClosedDescriptors()
        assertTrue(contentFiles().isEmpty())
    }

    @Test fun cancelledDirectGenerationClosesDescriptorWithoutFallbackOrPublication() = runBlocking {
        put("book.pdf", pdf(Color.RED)); library.scan()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        reader.directGate = {
            started.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS)) { "Fixture gate was not released" }
        }
        val id = library.state.value.books.single().id
        val job = async { library.cover(id) }
        try {
            kotlinx.coroutines.withTimeout(10_000) { started.await() }
            job.cancel()
        } finally { release.countDown(); job.join(); reader.directGate = null }
        assertTrue(job.isCancelled)
        assertClosedDescriptors()
        assertEquals(0, counts.materialize)
        assertEquals(0L, cache.size())
        assertTrue(contentFiles().isEmpty())
        assertNotNull(library.cover(id)) // Cancellation also released source/flight permits.
    }

    @Test fun cancelledFallbackReleasesItsTemporaryCopyAndDescriptor() = runBlocking {
        put("book.pdf", pdf(Color.RED)); descriptorMode("book.pdf", "pipe"); library.scan()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        reader.materializedGate = {
            started.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS)) { "Fixture gate was not released" }
        }
        val job = async { library.cover(library.state.value.books.single().id) }
        try {
            kotlinx.coroutines.withTimeout(10_000) { started.await() }
            assertEquals(1, contentFiles().size)
            job.cancel()
        } finally { release.countDown(); job.join(); reader.materializedGate = null }
        assertTrue(job.isCancelled)
        assertClosedDescriptors()
        assertEquals(1, counts.materialize)
        assertTrue(contentFiles().isEmpty())
        assertEquals(0L, cache.size())
    }

    @Test fun coldMixedGridAndSameKeyRequestsProgressWhileTwoPdfsAreBlocked() = runBlocking {
        repeat(3) { put("heavy$it.pdf", pdf(Color.RED)) }
        for (extension in listOf("cbz", "zip", "epub")) put("book.$extension", archive(png(Color.BLUE)))
        put("Images/001.png", png(Color.GREEN))
        put("Sidecar/book.pdf", pdf(Color.RED)); put("Sidecar/cover.png", png(Color.GREEN))
        library.scan()
        val books = library.state.value.books
        val heavyBooks = books.filter { it.node.name.startsWith("heavy") }
        val entered = java.util.concurrent.atomic.AtomicInteger()
        val twoStarted = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        reader.directGate = {
            if (entered.incrementAndGet() == 2) twoStarted.complete(Unit)
            check(release.await(15, TimeUnit.SECONDS)) { "Fixture gate was not released" }
        }
        val heavy = heavyBooks.take(2).map { async { library.cover(it.id) } }
        val queued = ArrayList<kotlinx.coroutines.Deferred<ByteArray?>>()
        try {
            kotlinx.coroutines.withTimeout(10_000) { twoStarted.await() }
            queued += async { library.cover(heavyBooks.last().id) }
            repeat(8) { queued += async { library.cover(heavyBooks.first().id) } }
            val light = books.filterNot { it in heavyBooks }.map { async { library.cover(it.id) } }
            // A watchdog prevents hangs; completion is proven before the heavy gate is released.
            kotlinx.coroutines.withTimeout(10_000) { light.awaitAll().forEach { assertNotNull(it) } }
            assertEquals(2, entered.get())
            assertTrue(heavy.none { it.isCompleted })
            assertEquals(0, counts.materialize)
        } finally { release.countDown(); (heavy + queued).awaitAll(); reader.directGate = null }
        assertEquals(3, entered.get()) // Concurrent requests for heavy0 reused its single generation.
        assertEquals(3, counts.render)
        assertClosedDescriptors()
        assertTrue(contentFiles().isEmpty())
        owners(); call("fixture-metrics-reset")
        books.forEach { assertNotNull(library.cover(it.id)) }
        assertEquals(0, metrics().getInt("opens"))
        assertEquals(0, metrics().getInt("queries"))
    }

    @Test fun refreshChangesOnlyRelatedSourceAndBypassesStaleCoilMemoryAndDerivedDisk() = runBlocking {
        put("first.pdf", pdf(Color.RED)); put("second.pdf", pdf(Color.BLUE))
        library.scan()
        val mangas = library.state.value.books.associate { it.node.name to it.toManga(false) }
        val first = mangas.getValue("first.pdf")
        val second = mangas.getValue("second.pdf")
        val old = request(first); request(second)
        assertEquals(2, counts.extract)
        put("first.pdf", pdf(Color.GREEN))
        library.scan()
        val updated = library.state.value.books.single { it.node.name == "first.pdf" }.toManga(false)
        assertNotEquals(first.coverUrl, updated.coverUrl) // Existing adapter cells receive a changed model.
        assertEquals(first.id, updated.id)
        assertEquals(first.url, updated.url)
        assertEquals(first.publicUrl, updated.publicUrl)
        val fresh = request(first) // Even a caller holding the old transport URL must use the new version.
        assertNotEquals(old.memoryCacheKey, fresh.memoryCacheKey)
        assertNotEquals(old.image.toBitmap().getPixel(10, 10), fresh.image.toBitmap().getPixel(10, 10))
        request(second)
        assertEquals(3, counts.extract)
        assertEquals(0, counts.materialize)
        assertEquals(3, counts.render)
        loader!!.memoryCache!!.clear()
        request(first); request(second)
        assertEquals(3, counts.extract)
    }

    @Test fun coverReleaseAndThumbnailClearPreserveRealReaderBackingAndLazyPages() = runBlocking {
        put("reader.pdf", pdf(Color.RED))
        descriptorMode("reader.pdf", "pipe")
        library.scan()
        val book = library.state.value.books.single()
        val chapter = book.chapters.single()
        val original = book.toManga(false, true).chapters!!.single()
        val documents = LocalDocuments(context)
        val root = documents.root(rootUri)
        val pages = reader.pages(root, chapter, original)
        readerPageDirectories += File(Uri.parse(pages.first().url).path!!).parentFile!!
        val backing = contentFiles().single()
        descriptorMode("reader.pdf", "pipe")
        request(book.toManga(false))
        assertTrue(backing.exists())
        cache.clear()
        assertTrue(backing.exists())
        // Opening another cover releases/deletes only its own temporary copy.
        put("other.pdf", pdf(Color.BLUE)); descriptorMode("other.pdf", "pipe"); library.scan()
        request(library.state.value.books.single { it.node.name == "other.pdf" }.toManga(false))
        assertTrue(backing.exists())
        val page = File(Uri.parse(pages.single().url).path!!)
        // LocalPdfCache's pre-existing Reader page API remains responsible for lazy pages.
        assertTrue(org.koitharu.kotatsu.local.data.input.LocalPdfCache.materializePage(page).length() > 0)
        assertEquals(3, counts.materialize)
        assertClosedDescriptors()
    }

    @Test fun readerPdfLeaseReleasePreservesLazyPageSource() = runBlocking {
        put("leased.pdf", pdf(Color.GREEN))
        descriptorMode("leased.pdf", "pipe")
        library.scan()
        val book = library.state.value.books.single()
        val documents = LocalDocuments(context)
        val root = documents.root(rootUri)
        val token = Any()
        val pages = withContext(ReaderBackingLeaseContext(token)) {
            reader.pages(root, book.chapters.single(), book.toManga(false, true).chapters!!.single())
        }
        val backing = contentFiles().single()
        readerPageDirectories += File(Uri.parse(pages.single().url).path!!).parentFile!!
        assertTrue(backing.exists())
        reader.releaseReaderLease(token)
        assertTrue("Released backing must survive in-flight lazy rendering", backing.exists())
        val target = File(Uri.parse(pages.single().url).path!!)
        assertTrue(org.koitharu.kotatsu.local.data.input.LocalPdfCache.materializePage(target).length() > 0)
        assertClosedDescriptors()
    }

    @Test fun twoArchiveOwnersReleaseIndependentlyWithoutInvalidatingZipPages() = runBlocking {
        put("leased.cbz", archive(png(Color.BLUE)))
        descriptorMode("leased.cbz", "pipe")
        library.scan()
        val book = library.state.value.books.single()
        val documents = LocalDocuments(context)
        val root = documents.root(rootUri)
        val chapter = book.chapters.single()
        val original = book.toManga(false, true).chapters!!.single()
        val first = Any()
        val second = Any()
        val firstPages = withContext(ReaderBackingLeaseContext(first)) { reader.pages(root, chapter, original) }
        val secondPages = withContext(ReaderBackingLeaseContext(second)) { reader.pages(root, chapter, original) }
        assertEquals(firstPages.map { it.url }, secondPages.map { it.url })
        val backing = contentFiles().single()
        reader.releaseReaderLease(first)
        assertTrue(backing.exists())
        java.util.zip.ZipFile(backing).use { zip ->
            assertTrue(zip.entries().asSequence().any { !it.isDirectory && it.name.endsWith(".png") })
        }
        reader.releaseReaderLease(second)
        assertTrue("Recently released archive remains available for pending page loads", backing.exists())
        assertClosedDescriptors()
    }

    @Test fun seekableOnDeviceReaderIsIsolatedFromGalleryCache() = runBlocking {
        val image = png(Color.GREEN)
        put("Images/001.png", image)
        library.scan()
        val book = library.state.value.books.single()
        val root = LocalDocuments(context).root(rootUri)
        val page = reader.pages(root, book.chapters.single(),
            book.toManga(false, true).chapters!!.single()).single()
        assertEquals("content", Uri.parse(page.url).scheme)

        ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
            lateinit var entryPoint: OnDeviceReaderPageLoaderTestEntryPoint
            scenario.onActivity { activity ->
                entryPoint = EntryPointAccessors.fromActivity(
                    activity, OnDeviceReaderPageLoaderTestEntryPoint::class.java)
            }
            val pageLoader = withContext(kotlinx.coroutines.Dispatchers.IO) {
                entryPoint.pageLoader()
            }
            val readerUri = pageLoader.loadPage(page, force = false)
            assertEquals("Reader alone must use the original SAF URI", page.url, readerUri.toString())
            assertNull("Reader must not create duplicate page-cache copies", pageStorage[page.url])

            resolver.openInputStream(readerUri)!!.use { input ->
                val decoder = BitmapDecoderCompat.createRegionDecoder(input)
                assertNotNull("Reader must retain region-decode compatibility", decoder)
                try {
                    val tile = decoder!!.decodeRegion(Rect(0, 0, 1, 1), BitmapFactory.Options())
                    assertNotNull(tile)
                    tile!!.recycle()
                } finally {
                    decoder!!.recycle()
                }
            }

            // The shared repository contract is also used by Gallery, downloads, and
            // Reader-mode detection. It must still provide a cached file as on main.
            val galleryUrl = localRouting.getPageUrl(page)
            assertEquals("file", Uri.parse(galleryUrl).scheme)
            assertArrayEquals(image, File(Uri.parse(galleryUrl).path!!).readBytes())
            assertNotNull("Gallery retains the default shared cache path", pageStorage[page.url])
            assertEquals(galleryUrl, localRouting.getPageUrl(page))

            // A new Reader request must still bypass an existing Gallery cache copy.
            val revisitedPage = page.copy(id = UUID.randomUUID().mostSignificantBits)
            val revisited = pageLoader.loadPage(revisitedPage, force = false)
            assertEquals(page.url, revisited.toString())
        }
        assertTrue(contentFiles().isEmpty())
        assertClosedDescriptors()
    }

    @Test fun nonSeekableOnDeviceReaderUsesDefaultSharedCacheFallback() = runBlocking {
        val image = png(Color.BLUE)
        put("Streaming/001.png", image)
        descriptorMode("Streaming/001.png", "pipe")
        library.scan()
        val book = library.state.value.books.single()
        val root = LocalDocuments(context).root(rootUri)
        val page = reader.pages(root, book.chapters.single(),
            book.toManga(false, true).chapters!!.single()).single()
        ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
            lateinit var entryPoint: OnDeviceReaderPageLoaderTestEntryPoint
            scenario.onActivity { activity ->
                entryPoint = EntryPointAccessors.fromActivity(
                    activity, OnDeviceReaderPageLoaderTestEntryPoint::class.java)
            }
            val pageLoader = withContext(kotlinx.coroutines.Dispatchers.IO) {
                entryPoint.pageLoader()
            }
            val readerUri = pageLoader.loadPage(page, force = false)
            assertEquals("file", readerUri.scheme)
            assertArrayEquals(image, File(readerUri.path!!).readBytes())
            assertNotNull("Pipe-backed images use the original shared PageCache",
                pageStorage[page.url])
            assertEquals(readerUri.toString(), localRouting.getPageUrl(page))
        }
        assertTrue(contentFiles().isEmpty())
        assertClosedDescriptors()
    }

    @Test fun downloadedCbzReusesSharedCacheButRejectsOldBytesAfterReplacement() = runBlocking {
        val image = png(Color.YELLOW)
        val downloaded = File(context.storage, "download-${UUID.randomUUID()}.cbz")
        downloaded.writeBytes(archive(image, "001.png"))
        val page = MangaPage(
            id = UUID.randomUUID().mostSignificantBits,
            url = downloaded.toZipUri("001.png").toString(),
            preview = null,
            source = LocalMangaSource,
        )
        assertEquals(page.url, localRouting.getPageUrl(page))
        ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
            lateinit var entryPoint: OnDeviceReaderPageLoaderTestEntryPoint
            scenario.onActivity { activity ->
                entryPoint = EntryPointAccessors.fromActivity(
                    activity, OnDeviceReaderPageLoaderTestEntryPoint::class.java)
            }
            // Hilt's network client is intentionally created off the Android UI thread.
            val pageLoader = withContext(kotlinx.coroutines.Dispatchers.IO) {
                entryPoint.pageLoader()
            }
            val first = pageLoader.loadPage(page, force = false)
            assertEquals("file", first.scheme)
            assertArrayEquals(image, File(first.path!!).readBytes())
            val originalKey = java.util.zip.ZipFile(downloaded).use { zip ->
                org.koitharu.kotatsu.reader.domain.cbzPageCacheKey(page.url, zip.getEntry("001.png"))
            }
            assertEquals("Downloaded pages must use the shared page storage",
                File(first.path!!), pageStorage[originalKey])
            assertEquals(first, pageLoader.loadPage(page, force = false))

            // Both the page URL and page ID remain unchanged; keep old cache entries populated.
            val replacement = png(Color.BLUE)
            downloaded.writeBytes(archive(replacement, "001.png"))
            val updated = pageLoader.loadPage(page, force = false)
            assertNotEquals(first, updated)
            assertArrayEquals(replacement, File(updated.path!!).readBytes())
            assertArrayEquals(image, File(first.path!!).readBytes())
            val replacementKey = java.util.zip.ZipFile(downloaded).use { zip ->
                org.koitharu.kotatsu.reader.domain.cbzPageCacheKey(page.url, zip.getEntry("001.png"))
            }
            assertEquals(File(updated.path!!), pageStorage[replacementKey])
            assertEquals(updated, pageLoader.loadPage(page, force = false))
        }
    }

    @Test fun singlePdfImportPreservesBytesAndSurvivesProviderAndIndexRecreation() = runBlocking {
        val name = "one.pdf"
        val bytes = pdf(Color.GREEN)
        put(name, bytes)
        val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(rootUri), name)
        library.importPdf(uri)
        val imported = library.state.value.books.single { it.rootUri != rootUri }
        val copy = File(Uri.parse(imported.node.uri).path!!)
        assertArrayEquals(bytes, copy.readBytes())
        put(name, pdf(Color.RED))
        assertTrue(runCatching { library.importPdf(uri) }.exceptionOrNull() is IOException)
        assertArrayEquals(bytes, copy.readBytes())
        put("damaged.pdf", byteArrayOf(1, 2, 3))
        val damaged = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(rootUri), "damaged.pdf")
        assertTrue(runCatching { library.importPdf(damaged) }.isFailure)
        assertEquals(listOf(name), copy.parentFile!!.list()!!.toList())
        call("fixture-reset")
        owners()
        val reopened = library.book(imported.id)!!
        val pages = library.pages(reopened.toManga(false, true).chapters!!.single())
        val page = File(Uri.parse(pages.single().url).path!!)
        readerPageDirectories += page.parentFile!!
        assertFalse(page.exists())
        assertTrue(org.koitharu.kotatsu.local.data.input.LocalPdfCache.materializePage(page).length() > 0)
    }

    @Test fun internalPdfLinksStayOnTheCurrentDocumentAndUseOriginalPageIndices() = runBlocking {
        if (android.os.Build.VERSION.SDK_INT < 35) return@runBlocking
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Count 2 /Kids [3 0 R 4 0 R] /MediaBox [0 0 300 300] >>",
            "<< /Type /Page /Parent 2 0 R /Resources << >> /Annots [5 0 R 6 0 R] >>",
            "<< /Type /Page /Parent 2 0 R /Resources << >> >>",
            // Exercise the explicit GoTo action and coordinates exposed by PdfRenderer.
            "<< /Type /Annot /Subtype /Link /Rect [10 10 100 40] /A << /S /GoTo /D [4 0 R /XYZ 10 280 1] >> >>",
            "<< /Type /Annot /Subtype /Link /Rect [10 50 100 80] /A << /S /URI /URI (https://example.invalid/) >> >>",
        )
        val pdf = buildString {
            append("%PDF-1.4\n")
            val offsets = objects.mapIndexed { index, body ->
                val offset = length
                append("${index + 1} 0 obj\n$body\nendobj\n")
                offset
            }
            val xref = length
            append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
            for (offset in offsets) append(offset.toString().padStart(10, '0') + " 00000 n \n")
            append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        }
        put("links.pdf", pdf.toByteArray(Charsets.US_ASCII))
        library.scan()
        val chapter = library.state.value.books.single().chapters.single()
        assertEquals(listOf(1), library.pdfDestinations(chapter.url, 0))
        assertTrue(library.pdfDestinations(chapter.url, 1).isEmpty())
        assertTrue(library.pdfDestinations(chapter.url, 2).isEmpty())
    }

    @Test fun pdfPreviewHighlightsOnlyMatchesInTheSnippet() {
        val heading = "Buku · 3"
        val snippet = "📖 BuKu dan buku."
        val label = pdfResultLabel(heading, snippet, "buku")
        assertEquals("$heading\n$snippet", label.toString())
        val spans = label.getSpans(0, label.length, StyleSpan::class.java).sortedBy(label::getSpanStart)
        assertEquals(listOf(heading.length + 4, heading.length + 13), spans.map(label::getSpanStart))
        assertTrue(spans.all { it.style == Typeface.BOLD && label.getSpanEnd(it) - label.getSpanStart(it) == 4 })
    }

    @Test fun pdfSearchTraversesTextAndHybridChaptersWithoutChangingShelf() = runBlocking {
        if (android.os.Build.VERSION.SDK_INT < 35) return@runBlocking
        val root = File(context.noBackupFilesDir, "Search")
        val directory = File(root, "Book").apply { mkdirs() }
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        ZipInputStream(assets.open("pdf/native-reader-fixtures.zip")).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val index = listOf("novel.pdf", "scan.pdf", "hybrid.pdf").indexOf(entry.name)
                if (index >= 0) File(directory, "chapter-$index.pdf").writeBytes(zip.readBytes())
            }
        }
        library.addRoot(Uri.fromFile(root))
        val book = library.state.value.books.single { it.node.name == "Book" }
        assertEquals(3, book.chapters.size)
        val search = library.pdfSearch(book.id)
        val result = search.read("visitor", PdfCursor())
        assertEquals(14, result.matches.size)
        assertEquals(setOf(book.chapters.first().id, book.chapters.last().id),
            result.matches.map { it.chapterId }.toSet())
        assertEquals((0..6).toList(), result.matches.take(7).map { it.page })
        assertTrue(result.matches.all { it.snippet.contains("visitor") })
        assertTrue(search.read("no-such-word", PdfCursor()).matches.isEmpty())
        assertEquals(book, library.book(book.id))
        val hit = result.matches.first()
        search.validate(hit)
        assertTrue(File(directory, "chapter-0.pdf").delete())
        assertTrue(runCatching { search.validate(hit) }.isFailure)
    }

    @Test fun nativePdfCorpusOpensFromFolderAndOwnedCopyWithoutEagerRendering() = runBlocking {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        ZipInputStream(assets.open("pdf/native-reader-fixtures.zip")).use { zip ->
            while (true) {
                val name = zip.nextEntry?.name ?: break
                val bytes = zip.readBytes()
                putChunked(name, bytes)
                val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(rootUri), name)
                if (name in setOf("encrypted.pdf", "damaged.pdf")) {
                    val error = runCatching { library.importPdf(uri) }.exceptionOrNull()
                    assertTrue("$name should fail with a readable error: $error", error is IOException && !error.message.isNullOrBlank())
                    val message = if (name == "encrypted.pdf") R.string.pdf_error_protected else R.string.pdf_error_damaged
                    assertEquals(context.getString(message), requireNotNull(error).getDisplayMessage(context.resources))
                    assertFalse(File(context.noBackupFilesDir, "Imported PDFs/$name").exists())
                    continue
                }
                val expectedPages = when (name) {
                    "long.pdf" -> 2001
                    "mixed.pdf" -> 9
                    else -> 7
                }
                library.scan(selectedRoots = setOf(rootUri))
                val start = android.os.SystemClock.elapsedRealtime()
                library.importPdf(uri)
                val importMs = android.os.SystemClock.elapsedRealtime() - start
                val books = library.state.value.books.filter { it.node.name == name }
                assertEquals(2, books.size)
                val copy = books.single { it.rootUri != rootUri }
                val folderBook = books.single { it.rootUri == rootUri }
                org.junit.Assert.assertNull(folderBook.chapters.single().pdfKind)
                if (android.os.Build.VERSION.SDK_INT >= 35) {
                    val expected = when (name) {
                        "novel.pdf" -> PdfKind.TEXT
                        "hybrid.pdf", "mixed.pdf" -> PdfKind.HYBRID
                        "scan.pdf" -> PdfKind.IMAGE
                        else -> null
                    }
                    val url = folderBook.chapters.single().url
                    val kind = library.inspectPdf(url).second
                    if (expected != null) assertEquals(name, expected, kind)
                    assertEquals(name, kind, copy.chapters.single().pdfKind)
                    if (kind == PdfKind.TEXT && name == "novel.pdf") {
                        assertTrue(library.pdfText(url, 0).orEmpty().contains("visitor"))
                        library.setPdfOptions(folderBook.id, LocalContentType.MANGA, PdfMode.ORIGINAL)
                        val saved = library.inspectPdf(url).first
                        assertEquals(LocalContentType.MANGA, saved.shelf)
                        assertFalse(saved.useText(kind))
                        val current = requireNotNull(library.book(folderBook.id))
                        val restored = current.toJson().toLocalBook()
                        assertEquals(saved, restored.pdfReading)
                        assertEquals(kind, restored.chapters.single().pdfKind)
                        assertEquals(current.id, restored.id)
                        assertEquals(folderBook.id, current.id)
                    }
                }
                assertArrayEquals(bytes, File(Uri.parse(copy.node.uri).path!!).readBytes())
                for (book in books) {
                    val chapter = book.toManga(false, true).chapters!!.single()
                    val opened = android.os.SystemClock.elapsedRealtime()
                    val pages = library.pages(chapter)
                    assertEquals(expectedPages, pages.size)
                    val openMs = android.os.SystemClock.elapsedRealtime() - opened
                    val targets = pages.map { File(Uri.parse(it.url).path!!) }
                    val directory = targets.first().parentFile!!
                    readerPageDirectories += directory
                    fun rendered() = directory.listFiles().orEmpty().filter { it.name.startsWith("page_") && it.isFile }
                    assertTrue(rendered().isEmpty())
                    val elapsed = mutableListOf<Long>()
                    for (index in listOf(0, 1, targets.lastIndex, 0)) {
                        val begin = android.os.SystemClock.elapsedRealtime()
                        assertTrue(LocalPdfCache.materializePage(targets[index]).length() > 0)
                        elapsed += android.os.SystemClock.elapsedRealtime() - begin
                    }
                    assertEquals(3, rendered().size)
                    val warm = android.os.SystemClock.elapsedRealtime()
                    assertEquals(pages.first().url, library.pages(chapter).first().url)
                    val warmMs = android.os.SystemClock.elapsedRealtime() - warm
                    if (name == "long.pdf") android.util.Log.i("OnDeviceCacheProbe",
                        "REPORT pdf-original-pages " + JSONObject().put("pageCount", expectedPages)
                            .put("ownedCopy", book.id == copy.id).put("sourceBytes", bytes.size)
                            .put("importMs", importMs).put("openMs", openMs).put("warmOpenMs", warmMs)
                            .put("pageTurnAndSeekMs", JSONArray(elapsed)).put("renderedPages", rendered().size)
                            .put("renderedBytes", rendered().sumOf { it.length() })
                            .put("processPssKiB", android.os.Debug.getPss()))
                }
            }
        }
    }

    @Test fun seekableSafPdfOpensReaderWithoutCopyingDocument() = runBlocking {
        put("direct.pdf", pdf(Color.GREEN))
        library.scan()
        val book = library.state.value.books.single()
        val root = LocalDocuments(context).root(rootUri)
        val pages = reader.pages(root, book.chapters.single(), book.toManga(false, true).chapters!!.single())
        assertEquals(1, pages.size)
        assertTrue("Seekable PDF should not materialize a full backing copy", contentFiles().isEmpty())
        assertEquals(0, counts.materialize)
        val target = File(Uri.parse(pages.single().url).path!!)
        readerPageDirectories += target.parentFile!!
        assertTrue(org.koitharu.kotatsu.local.data.input.LocalPdfCache.materializePage(target).length() > 0)
        assertTrue(contentFiles().isEmpty())
        assertClosedDescriptors()
    }

    @Test fun rasterPdfRepresentativeMeasuresPageRetentionAndFallbackBacking() = runBlocking {
        // Real PDF image payloads (not flat-color pages). Generate once and send in bounded
        // chunks to the existing SAF fixture provider, avoiding Binder transaction limits.
        val name = "raster-reader.pdf"
        val raster = rasterPdf(18)
        putChunked(name, raster)
        library.scan()
        val book = library.state.value.books.single()
        val root = LocalDocuments(context).root(rootUri)

        suspend fun scenario(direct: Boolean) {
            if (!direct) descriptorMode(name, "pipe")
            val token = Any()
            val pages = withContext(ReaderBackingLeaseContext(token)) {
                reader.pages(root, book.chapters.single(), book.toManga(false, true).chapters!!.single())
            }
            assertEquals(18, pages.size)
            val pageDir = File(Uri.parse(pages.first().url).path!!).parentFile!!
            readerPageDirectories += pageDir
            val sizes = ArrayList<Long>()
            val stages = JSONArray()
            var cacheHits = 0
            var cacheMisses = 0
            var cumulativeBytes = 0L
            val byteBudget = 64L * 1024 * 1024

            fun pageFiles() = pageDir.listFiles().orEmpty().filter {
                it.isFile && it.name.startsWith("page_") && it.name.endsWith(".png")
            }
            fun globalPageFiles() = File(context.cacheDir, "local_pdf_pages")
                .listFiles().orEmpty().filter { it.isDirectory }.flatMap { dir ->
                    dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("page_") && it.name.endsWith(".png") }
                }
            fun measure(phase: String) {
                val retained = pageFiles()
                val globalRetained = globalPageFiles()
                val backing = contentFiles().filter { it.isFile }
                stages.put(JSONObject()
                    .put("phase", phase)
                    .put("renderedPageCount", retained.size)
                    .put("renderedPageBytes", retained.sumOf { it.length() })
                    .put("globalRenderedPageBytes", globalRetained.sumOf { it.length() })
                    .put("globalRenderedPageCount", globalRetained.size)
                    .put("backingFileCount", backing.size)
                    .put("backingBytes", backing.sumOf { it.length() })
                    .put("combinedBytes", retained.sumOf { it.length() } + backing.sumOf { it.length() })
                    .put("cumulativePageBytes", cumulativeBytes)
                    .put("cacheHits", cacheHits).put("cacheMisses", cacheMisses))
            }
            fun render(index: Int) {
                val marker = File(Uri.parse(pages[index].url).path!!)
                val warm = marker.isFile && marker.length() > 0L
                val output = org.koitharu.kotatsu.local.data.input.LocalPdfCache.materializePage(marker)
                assertTrue("Current raster page must survive pruning: $index", output.isFile && output.length() > 0L)
                val totalRetained = globalPageFiles().sumOf { it.length() }
                assertTrue("PDF rendered-page budget exceeded after page $index: $totalRetained",
                    totalRetained <= maxOf(byteBudget, output.length()))
                if (warm) cacheHits++ else {
                    cacheMisses++
                    sizes += output.length()
                    cumulativeBytes += output.length()
                }
            }

            measure("before_pages")
            if (direct) assertTrue("Direct descriptor must avoid backing copy", contentFiles().isEmpty())
            else assertTrue("Pipe fallback must materialize backing", contentFiles().any { it.isFile })
            render(0)
            measure("first_page")
            for (i in 1..3) render(i)
            measure("four_pages")
            for (i in 4..9) render(i)
            measure("ten_pages")
            assertFalse("Oldest large page must be evicted when byte budget is full",
                File(Uri.parse(pages.first().url).path!!).isFile)
            // The immediate previous page fits in the LRU working set and must not be re-rendered.
            val hitsBeforeBack = cacheHits
            render(8)
            assertEquals("Immediate backwards navigation must hit the cache", hitsBeforeBack + 1, cacheHits)
            measure("back_to_recent_page")
            if (direct) {
                for (i in 10..16) render(i)
                measure("seventeen_pages")
                assertFalse("Oldest large page must not survive seventeen rendered pages",
                    File(Uri.parse(pages.first().url).path!!).isFile)
                val hitsBeforeRecent = cacheHits
                render(15)
                assertEquals("Recent page should survive the bounded LRU", hitsBeforeRecent + 1, cacheHits)
                measure("back_to_recent_after_seventeen")
                reader.releaseReaderLease(token)
                measure("after_reader_release")
                // The budget is already bounded: time passing must not require another render
                // to bring the cache below 64 MiB.
                kotlinx.coroutines.delay(125_000L)
                measure("after_grace_before_new_render")
                assertTrue(globalPageFiles().sumOf { it.length() } <= byteBudget)
                render(17)
                measure("after_grace_and_new_page")
            } else {
                render(9)
                measure("back_to_cached_page")
                reader.releaseReaderLease(token)
                measure("after_reader_release")
            }
            val sorted = sizes.sorted()
            val p50 = if (sorted.isEmpty()) 0L else sorted[(sorted.size - 1) / 2]
            val p95 = if (sorted.isEmpty()) 0L else sorted[(((sorted.size - 1) * 95) / 100)]
            android.util.Log.i("OnDeviceCacheProbe", "REPORT " +
                (if (direct) "pdf-reader-raster-direct" else "pdf-reader-raster-fallback") + " " +
                JSONObject().put("dataset", "SYNTHETIC_18_PAGE_RASTER_PDF")
                    .put("sourcePdfBytes", raster.size)
                    .put("renderedSamples", sizes.size).put("pageP50Bytes", p50)
                    .put("pageP95Bytes", p95)
                    .put("averagePageBytes", if (sizes.isEmpty()) 0L else sizes.sum() / sizes.size)
                    .put("totalRenderedBytes", cumulativeBytes)
                    .put("cacheHits", cacheHits).put("cacheMisses", cacheMisses)
                    .put("effectiveBudgetBytes", byteBudget)
                    .put("stages", stages))
            assertClosedDescriptors()
        }

        scenario(direct = true)
        scenario(direct = false)
    }

    private fun rasterPdf(pageCount: Int): ByteArray {
        val width = 640
        val height = 960
        val random = java.util.Random(20261102L)
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) {
                row[x] = Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256))
            }
            image.setPixels(row, 0, width, 0, y, width, 1)
        }
        val pdf = PdfDocument()
        try {
            repeat(pageCount) { index ->
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
                page.canvas.drawBitmap(image, 0f, 0f, null)
                page.canvas.drawText("Synthetic textured page ${index + 1}", 10f, 40f, android.graphics.Paint().apply {
                    color = Color.WHITE
                    textSize = 22f
                })
                pdf.finishPage(page)
            }
            return ByteArrayOutputStream().also { pdf.writeTo(it) }.toByteArray()
        } finally {
            pdf.close()
            image.recycle()
        }
    }

    @Test fun galleryChapterThumbnailRevisitUsesExistingDerivedDiskOwner() {
        runBlocking {
            put("gallery.pdf", pdf(Color.GREEN))
            library.scan()
            val book = library.state.value.books.single()
            val chapter = book.toManga(false, true).chapters!!.single()
            val pageRoot = File(context.cacheDir, "local_pdf_pages")
            val first = library.chapterGalleryThumbnail(chapter)
            assertNotNull(first)
            val initialRenders = counts.render
            assertTrue("First chapter thumbnail should require one PDF render", initialRenders > 0)
            repeat(8) { assertArrayEquals(first, library.chapterGalleryThumbnail(chapter)) }
            assertEquals("Warm gallery thumbnails must not regenerate the PDF", initialRenders, counts.render)
            val galleryFiles = File(context.cacheDir, "smart-local-chapter-gallery").listFiles().orEmpty().filter { it.isFile }
            assertTrue("Gallery thumbnail belongs to its existing disk owner", galleryFiles.any { it.name.endsWith(".thumb") })
            assertTrue("Chapter previews must not create Reader PDF page artifacts",
                pageRoot.listFiles().orEmpty().flatMap { it.listFiles().orEmpty().asList() }.none { it.name.startsWith("page_") })
            android.util.Log.i("OnDeviceCacheProbe", "REPORT gallery-disk-owner " + JSONObject().put("dataset", "SYNTHETIC_ONE_CHAPTER_PDF")
                .put("requests", 9).put("renderCalls", counts.render)
                .put("galleryDiskBytes", galleryFiles.sumOf { it.length() })
                .put("readerPageBytes", 0))
        }
    }

    @Test fun pdfReaderDirectCacheStagesReportSeparateDiskCosts() = runBlocking {
        measureReaderPdfCacheStages(seekable = true)
    }

    @Test fun pdfReaderFallbackCacheStagesReportSeparateDiskCosts() = runBlocking {
        measureReaderPdfCacheStages(seekable = false)
    }

    /**
     * Synthetic multi-page PDF measurements. This deliberately does not change renderer,
     * eviction, grace period, backing ownership, or PDF cover behavior.
     */
    private suspend fun measureReaderPdfCacheStages(seekable: Boolean) {
        val name = if (seekable) "measurement-direct.pdf" else "measurement-fallback.pdf"
        put(name, multiPagePdf(12))
        if (!seekable) descriptorMode(name, "pipe")
        library.scan()
        val book = library.state.value.books.single()
        val root = LocalDocuments(context).root(rootUri)
        val token = Any()
        val observations = JSONArray()

        fun measure(phase: String) {
            val pdfRoot = File(context.cacheDir, "local_pdf_pages")
            val rendered = pdfRoot.listFiles().orEmpty().filter { it.isDirectory }.flatMap { dir ->
                dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("page_") && it.name.endsWith(".png") }
            }
            val backing = contentFiles().filter { it.isFile }
            observations.put(JSONObject()
                .put("phase", phase)
                .put("renderedPageCount", rendered.size)
                .put("renderedPageBytes", rendered.sumOf { it.length() })
                .put("averageRenderedPageBytes", if (rendered.isEmpty()) 0L else rendered.sumOf { it.length() } / rendered.size)
                .put("backingFileCount", backing.size)
                .put("backingBytes", backing.sumOf { it.length() })
                .put("combinedBytes", rendered.sumOf { it.length() } + backing.sumOf { it.length() }))
        }
        measure("before_open")
        val pages = withContext(ReaderBackingLeaseContext(token)) {
            reader.pages(root, book.chapters.single(), book.toManga(false, true).chapters!!.single())
        }
        assertEquals(12, pages.size)
        readerPageDirectories += File(Uri.parse(pages.first().url).path!!).parentFile!!
        measure("after_open")
        if (seekable) assertTrue("Seekable PDF must not create a backing copy", contentFiles().isEmpty())
        else assertTrue("Pipe PDF must own an app backing copy", contentFiles().any { it.isFile })

        fun render(index: Int) {
            val target = File(Uri.parse(pages[index].url).path!!)
            assertTrue("Failed PDF page $index", org.koitharu.kotatsu.local.data.input.LocalPdfCache.materializePage(target).length() > 0L)
        }
        render(0)
        measure("first_page")
        for (index in 1..3) render(index)
        measure("several_pages")
        for (index in 8..10) render(index)
        measure("jump_forward")
        render(1)
        measure("back_previous")
        reader.releaseReaderLease(token)
        measure("after_close_release")
        // The fallback backing cleanup is scheduled after 60 seconds and is budgeted;
        // waiting past grace distinguishes transient retention from long-lived storage.
        if (!seekable) {
            kotlinx.coroutines.delay(65_000L)
            measure("after_cleanup_grace")
        }
        android.util.Log.i("OnDeviceCacheProbe",
            "REPORT " + (if (seekable) "pdf-reader-direct" else "pdf-reader-fallback") + " " + JSONObject().put("dataset", "SYNTHETIC_12_PAGE_PDF")
                .put("cleanupAfterGraceMeasured", !seekable)
                .put("storageStages", observations))
        assertClosedDescriptors()
    }

    private fun multiPagePdf(pageCount: Int): ByteArray {
        val document = PdfDocument()
        try {
            repeat(pageCount) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(300, 450, index + 1).create())
                page.canvas.drawColor(if (index % 2 == 0) Color.BLUE else Color.GREEN)
                page.canvas.drawText("Test page $index", 24f, 48f, android.graphics.Paint().apply {
                    color = Color.WHITE
                    textSize = 22f
                })
                document.finishPage(page)
            }
            return ByteArrayOutputStream().also { document.writeTo(it) }.toByteArray()
        } finally { document.close() }
    }

    @Test fun seekableSafArchiveIndexesReaderWithoutCopyingDocument() = runBlocking {
        val image = png(Color.BLUE)
        val unrelated = ByteArray(256 * 1024).also { java.util.Random(17).nextBytes(it) }
        put("direct.cbz", archiveEntries("unrelated.bin" to unrelated, "Images/001.png" to image))
        library.scan()
        val book = library.state.value.books.single()
        val root = LocalDocuments(context).root(rootUri)
        val original = book.toManga(false, true).chapters!!.single()
        val pages = reader.pages(root, book.chapters.single(), original)
        assertEquals(1, pages.size)
        assertEquals(SmartLocalArchivePageUri.SCHEME, Uri.parse(pages.single().url).scheme)
        assertTrue(contentFiles().isEmpty())
        val (document, entry) = SmartLocalArchivePageUri.parse(Uri.parse(pages.single().url))
        resolver.openFileDescriptor(document, "r")!!.use { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor.fileDescriptor)).use { stream ->
                val bytes = IndexedArchiveCoverReader(stream.channel) {}.readReaderPage(entry)
                assertArrayEquals(image, bytes)
            }
        }
        assertTrue(contentFiles().isEmpty())
        assertClosedDescriptors()
    }

    @Test fun replacingSeekableArchiveChangesCacheIdentityAndRejectsPendingOldPage() = runBlocking {
        val imageA = png(Color.BLUE)
        val imageB = png(Color.RED)
        put("replace.cbz", archive(imageA, "001.png"))
        library.scan()
        val book = library.state.value.books.single()
        val root = LocalDocuments(context).root(rootUri)
        val original = book.toManga(false, true).chapters!!.single()
        val oldPage = reader.pages(root, book.chapters.single(), original).single()
        val oldUri = Uri.parse(oldPage.url)
        val oldFile = SmartLocalArchivePageMaterializer.materialize(context, oldUri, oldPage.url, pageStorage)
        assertArrayEquals(imageA, oldFile.readBytes())
        put("replace.cbz", archive(imageB, "001.png"))
        val freshPage = reader.pages(root, book.chapters.single(), original).single()
        assertNotEquals("Different archive contents must not share a page cache key", oldPage.url, freshPage.url)
        assertNotEquals(SmartLocalArchivePageUri.version(oldUri),
            SmartLocalArchivePageUri.version(Uri.parse(freshPage.url)))
        val freshFile = SmartLocalArchivePageMaterializer.materialize(
            context, Uri.parse(freshPage.url), freshPage.url, pageStorage)
        assertArrayEquals(imageB, freshFile.readBytes())
        assertTrue(runCatching {
            SmartLocalArchivePageMaterializer.materialize(context, oldUri, oldPage.url, pageStorage)
        }.exceptionOrNull() is IOException)
        assertTrue(contentFiles().isEmpty())
        assertClosedDescriptors()
    }

    @Test fun changingPdfSourceRejectsStaleRenderedPageAndNewReaderGetsFreshIdentity() = runBlocking {
        put("replace.pdf", pdf(Color.RED))
        library.scan()
        val book = library.state.value.books.single()
        val root = LocalDocuments(context).root(rootUri)
        val original = book.toManga(false, true).chapters!!.single()
        val previousPage = reader.pages(root, book.chapters.single(), original).single()
        val previous = File(Uri.parse(previousPage.url).path!!)
        readerPageDirectories += previous.parentFile!!
        assertTrue(org.koitharu.kotatsu.local.data.input.LocalPdfCache.materializePage(previous).isFile)
        put("replace.pdf", pdf(Color.BLUE))
        assertTrue("Cached PDF page must check source version even when bitmap exists",
            runCatching {
                org.koitharu.kotatsu.local.data.input.LocalPdfCache.materializePage(previous)
            }.exceptionOrNull() is IOException)
        val fresh = reader.pages(root, book.chapters.single(), original).single()
        assertNotEquals(previousPage.url, fresh.url)
        val freshFile = File(Uri.parse(fresh.url).path!!)
        readerPageDirectories += freshFile.parentFile!!
        assertTrue(org.koitharu.kotatsu.local.data.input.LocalPdfCache.materializePage(freshFile).isFile)
        assertTrue(contentFiles().isEmpty())
        assertClosedDescriptors()
    }

    @Test fun readerColdWarmAndPipeFallbackReportMeasuredStorageTimeAndHeap() = runBlocking {
        val image = png(Color.GREEN)
        val unrelated = ByteArray(256 * 1024).also { java.util.Random(23).nextBytes(it) }
        val archive = archiveEntries("unrelated.bin" to unrelated, "001.png" to image)
        put("seekable.cbz", archive)
        put("stream.cbz", archive)
        descriptorMode("stream.cbz", "pipe")
        library.scan()
        val root = LocalDocuments(context).root(rootUri)
        val books = library.state.value.books.associateBy { it.node.name }
        val directBook = requireNotNull(books["seekable.cbz"])
        val pipeBook = requireNotNull(books["stream.cbz"])
        val directOriginal = directBook.toManga(false, true).chapters!!.single()
        val pipeOriginal = pipeBook.toManga(false, true).chapters!!.single()
        val before = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        val directStart = System.nanoTime()
        val direct = reader.pages(root, directBook.chapters.single(), directOriginal).single()
        val first = SmartLocalArchivePageMaterializer.materialize(
            context, Uri.parse(direct.url), direct.url, pageStorage)
        assertArrayEquals(image, first.readBytes())
        val directMs = (System.nanoTime() - directStart) / 1_000_000
        val directBacking = contentFiles().sumOf { it.length() }
        assertEquals("Direct seekable Reader must not duplicate the whole archive", 0L, directBacking)
        val warmStart = System.nanoTime()
        val warm = reader.pages(root, directBook.chapters.single(), directOriginal).single()
        assertEquals(direct.url, warm.url)
        val warmMs = (System.nanoTime() - warmStart) / 1_000_000
        val token = Any()
        val pipeStart = System.nanoTime()
        val pipe = withContext(ReaderBackingLeaseContext(token)) {
            reader.pages(root, pipeBook.chapters.single(), pipeOriginal).single()
        }
        val pipeMs = (System.nanoTime() - pipeStart) / 1_000_000
        val fallbackBacking = contentFiles().sumOf { it.length() }
        assertTrue("Non-seekable fallback must retain a usable source", fallbackBacking >= archive.size)
        assertEquals(org.koitharu.kotatsu.core.util.ext.URI_SCHEME_ZIP, Uri.parse(pipe.url).scheme)
        reader.releaseReaderLease(token)
        val after = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        println("READER_PERF_SAMPLE sourceBytes=${archive.size} directBackingBytes=$directBacking " +
            "fallbackBackingBytes=$fallbackBacking directColdMs=$directMs warmOpenMs=$warmMs " +
            "pipeColdMs=$pipeMs javaHeapBeforeBytes=$before javaHeapAfterBytes=$after")
        assertClosedDescriptors()
    }

    @Test fun concurrentSeekablePageRequestsRemainBoundedAndReturnCorrectImages() = runBlocking {
        val expected = (0 until 4).associate { index ->
            "${index + 1}.png" to png(listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)[index])
        }
        put("parallel.cbz", archiveEntries(*expected.toList().toTypedArray()))
        library.scan()
        val book = library.state.value.books.single()
        val root = LocalDocuments(context).root(rootUri)
        val pages = reader.pages(root, book.chapters.single(),
            book.toManga(false, true).chapters!!.single())
        assertEquals(4, pages.size)
        val outputs = (0 until 12).map { index ->
            async(kotlinx.coroutines.Dispatchers.IO) {
                val page = pages[index % pages.size]
                val uri = Uri.parse(page.url)
                val (_, entry) = SmartLocalArchivePageUri.parse(uri)
                val stored = SmartLocalArchivePageMaterializer.materialize(
                    context, uri, page.url, pageStorage)
                entry to stored.readBytes()
            }
        }.awaitAll()
        outputs.forEach { (entry, bytes) -> assertArrayEquals(expected[entry], bytes) }
        assertTrue("Concurrent direct pages must not create whole-archive backing", contentFiles().isEmpty())
        assertClosedDescriptors()
    }

    @Test fun failedPdfRenderStillReleasesTemporaryMaterialization() = runBlocking {
        put("broken.pdf", byteArrayOf(1, 2, 3))
        library.scan()
        assertNull(library.cover(library.state.value.books.single().id))
        assertEquals(1, counts.materialize)
        assertEquals(2, counts.render)
        assertClosedDescriptors()
        assertTrue(contentFiles().isEmpty())
        assertEquals(0L, cache.size())
    }

    @Test fun manyPdfCoversDoNotRetainFullSourcesAndWarmOpenDoesNoSafWork() = runBlocking {
        repeat(12) { put("$it.pdf", pdf(Color.RED), padding = 1024 * 1024) }
        library.scan()
        val mangas = library.state.value.books.map { it.toManga(false) }
        for (manga in mangas) request(manga)
        assertEquals(12, counts.extract)
        assertTrue(contentFiles().isEmpty())
        assertTrue(cache.size() < 1024 * 1024)
        loader!!.shutdown(); loader = null; owners(); call("fixture-metrics-reset")
        for (manga in mangas) request(manga)
        assertEquals(12, counts.extract)
        assertEquals(0, metrics().getInt("queries"))
        assertEquals(0, metrics().getInt("opens"))
    }

    @Test fun archiveSidecarAndDirectCoversKeepBoundedExtractionAndRestartReuse() = runBlocking {
        val image = png(Color.BLUE)
        for (extension in listOf("cbz", "zip", "epub")) put("book.$extension", archive(image))
        put("Images/001.png", image)
        put("Sidecar/book.pdf", pdf(Color.RED))
        put("Sidecar/cover.png", png(Color.GREEN))
        library.scan()
        assertEquals(5, library.state.value.books.size)
        val mangas = library.state.value.books.map { it.toManga(false) }
        mangas.forEach { request(it) }
        assertEquals(5, counts.extract)
        assertEquals(0, counts.materialize)
        assertEquals(0, counts.render) // Explicit sidecar wins over the PDF.
        assertTrue(contentFiles().isEmpty())
        loader!!.shutdown(); loader = null; owners(); call("fixture-metrics-reset")
        mangas.forEach { request(it) }
        assertEquals(5, counts.extract)
        assertEquals(0, metrics().getInt("opens"))
        val sidecar = library.state.value.books.single { it.node.name == "Sidecar" }.toManga(false)
        val old = request(sidecar)
        put("Sidecar/cover.png", png(Color.YELLOW)); library.scan()
        val changed = request(sidecar)
        assertNotEquals(old.memoryCacheKey, changed.memoryCacheKey)
        assertNotEquals(old.image.toBitmap().getPixel(10, 10), changed.image.toBitmap().getPixel(10, 10))
        assertEquals(6, counts.extract)
        assertEquals(0, counts.materialize)
    }

    @Test fun indexed350TitlesResolvePresentationVersionsWithoutPerBindSafQueries() = runBlocking {
        val source = pdf(Color.RED)
        repeat(350) { put("title-$it.pdf", source) }
        library.scan()
        val ids = library.state.value.books.map { it.id }
        assertEquals(350, ids.size)
        owners(); library.initialize(); call("fixture-metrics-reset")
        repeat(3) { for (id in ids) assertNotNull(library.coverFingerprint(id)) }
        assertEquals(0, counts.extract)
        assertEquals(0, metrics().getInt("queries"))
        assertEquals(0, metrics().getInt("opens"))
    }

    @Test fun userCoverOverrideKeepsIndependentPresentationIdentityAndSkipsSourceGeneration() = runBlocking {
        put("book.pdf", pdf(Color.RED)); library.scan()
        val manga = library.state.value.books.single().toManga(false)
        request(manga)
        val customCover = File(context.filesDir, "user-cover.png").apply { writeBytes(png(Color.GREEN)) }
        val url = Uri.fromFile(customCover).toString()
        val first = request(manga, url)
        assertNull(first.request.diskCacheKey)
        assertEquals(1, counts.extract)
        put("book.pdf", pdf(Color.BLUE)); library.scan()
        val warm = request(manga, url)
        assertEquals(first.memoryCacheKey, warm.memoryCacheKey)
        assertEquals(first.image.toBitmap().getPixel(10, 10), warm.image.toBitmap().getPixel(10, 10))
        assertEquals(1, counts.extract)
        assertEquals(0, counts.materialize)
        assertEquals(1, counts.render)
    }

    @Test fun refreshRacingCoilMemoryHitRetriesBeforeReturningSupersededCover() = runBlocking {
        put("book.pdf", pdf(Color.RED)); library.scan()
        val manga = library.state.value.books.single().toManga(false)
        val old = request(manga)
        beforePresentation = {
            beforePresentation = null
            put("book.pdf", pdf(Color.BLUE)); library.scan()
        }
        val fresh = request(manga)
        assertNotEquals(old.memoryCacheKey, fresh.memoryCacheKey)
        assertNotEquals(old.image.toBitmap().getPixel(10, 10), fresh.image.toBitmap().getPixel(10, 10))
        assertEquals(2, counts.extract)
        assertEquals(0, counts.materialize)
        assertEquals(2, counts.render)
    }

    @Test fun thumbnailEncodingBoundsDimensionsAndKeepsValidImage() {
        val encoded = LocalCoverThumbnail.encode(png(Color.BLUE, 2048, 1024))!!
        val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)!!
        try { assertEquals(512, decoded.width); assertEquals(256, decoded.height) }
        finally { decoded.recycle() }
    }

    @Test fun boundedGifAndWebpStayAnimatedAndReuseEncodedPayloadAfterOwnerRecreation() = runBlocking {
        val originals = listOf("gif", "webp").associateWith { asset("animated.$it") }
        originals.forEach { (format, bytes) -> put("$format/001.$format", bytes) }
        library.scan()
        val mangas = library.state.value.books.map { it.toManga(false) }
        assertEquals(2, mangas.size)
        for (manga in mangas) {
            assertArrayEquals(originals.getValue(manga.title), library.cover(manga.id))
            assertAnimated(request(manga))
        }
        assertEquals(2, counts.extract)
        assertEquals(0, counts.materialize)
        assertTrue(cache.size() in 1..SmartLocalCoverCache.MAX_BYTES)
        assertEquals(2, derivedFiles().size)
        loader!!.shutdown(); loader = null; owners(); call("fixture-metrics-reset")
        for (manga in mangas) {
            assertAnimated(request(manga))
            assertArrayEquals(originals.getValue(manga.title), library.cover(manga.id))
        }
        assertEquals(2, counts.extract)
        assertEquals(0, metrics().getInt("opens"))
        assertEquals(0, metrics().getInt("queries"))
    }

    @Test fun animatedArchiveAndSidecarCoversPreserveOriginalFramesAndRestartReuse() = runBlocking {
        val gif = asset("animated.gif")
        val webp = asset("animated.webp")
        for (extension in listOf("cbz", "zip", "epub")) put("book.$extension", archive(gif, "cover.gif"))
        put("Sidecar/book.pdf", pdf(Color.RED)); put("Sidecar/cover.webp", webp)
        library.scan()
        val books = library.state.value.books
        assertEquals(4, books.size)
        for (book in books) {
            assertArrayEquals(if (book.node.name == "Sidecar") webp else gif, library.cover(book.id))
            assertAnimated(request(book.toManga(false)))
        }
        assertEquals(4, counts.extract)
        assertEquals(0, counts.materialize)
        assertEquals(0, counts.render)
        loader!!.shutdown(); loader = null; owners(); call("fixture-metrics-reset")
        books.forEach { assertAnimated(request(it.toManga(false))) }
        assertEquals(4, counts.extract)
        assertEquals(0, metrics().getInt("opens"))
        assertEquals(0, metrics().getInt("queries"))
    }

    @Test fun oversizedGifAndWebpRemainAnimatedPassthroughAndNeverEnterDerivedStorage() = runBlocking {
        for (format in listOf("gif", "webp")) putOversizedAnimation("$format/001.$format", format)
        library.scan()
        val mangas = library.state.value.books.map { it.toManga(false) }
        assertEquals(2, mangas.size)
        var extractions = 0
        for (manga in mangas) {
            val source = library.state.value.books.single { it.id == manga.id }.coverPlan.candidates.first()
            val sourceDocumentId = DocumentsContract.getDocumentId(Uri.parse(source.uri))
            val payload = library.cover(manga.id)!!
            assertTrue(payload.size > SmartLocalCoverCache.MAX_THUMBNAIL_BYTES)
            assertTrue(payload.size <= BoundedArchiveCoverReader.MAX_CANDIDATE_BYTES)
            assertEquals(true, LocalCoverThumbnail.animation(payload))
            assertAnimated(request(manga))
            assertEquals(0L, cache.size())
            assertTrue(derivedFiles().isEmpty())
            loader!!.shutdown(); loader = null; owners(); call("fixture-metrics-reset")
            assertAnimated(request(manga))
            extractions += 3
            assertEquals(extractions, counts.extract)
            assertEquals(0L, cache.size())
            assertTrue("Oversized source ${source.key} created derived files: ${derivedFiles()}", derivedFiles().isEmpty())
            val operations = metrics()
            assertEquals(1, operations.getInt("opens"))
            assertEquals(listOf(sourceDocumentId), operations.getStringArrayList("opened-documents"))
            // Passthrough must extract again, including LocalDocuments.root()'s authorized-root
            // lookup. It is not a persistent warm hit: forbid candidate metadata/child scans,
            // and identify the only allowed query instead of conflating queries with storage.
            assertEquals(listOf("root"), operations.getStringArrayList("queried-documents"))
            assertEquals(0, operations.getStringArrayList("queried-children")!!.size)
            assertEquals(operations.getStringArrayList("queried-documents")!!.size, operations.getInt("queries"))
        }
        assertEquals(0, counts.materialize)
        assertEquals(0, counts.render)
    }

    @Test fun animationAboveThumbnailDimensionsUsesUnmodifiedPassthrough() = runBlocking {
        val original = asset("wide.gif")
        assertTrue(original.size < SmartLocalCoverCache.MAX_THUMBNAIL_BYTES)
        put("Wide/001.gif", original); library.scan()
        val manga = library.state.value.books.single().toManga(false)
        assertArrayEquals(original, library.cover(manga.id))
        assertAnimated(request(manga))
        assertEquals(0L, cache.size())
        loader!!.shutdown(); loader = null; owners()
        assertAnimated(request(manga))
        assertEquals(3, counts.extract)
        assertEquals(0L, cache.size())
    }

    @Test fun singleFrameGifAndStaticWebpUsePersistentStaticThumbnails() = runBlocking {
        for (format in listOf("gif", "webp")) {
            val source = asset("static.$format")
            assertEquals(false, LocalCoverThumbnail.animation(source))
            put("$format/001.$format", source)
        }
        library.scan()
        val mangas = library.state.value.books.map { it.toManga(false) }
        assertEquals(2, mangas.size)
        for (manga in mangas) {
            val derived = library.cover(manga.id)!!
            val source = BitmapFactory.decodeByteArray(asset("static.${manga.title}"), 0, asset("static.${manga.title}").size)!!
            val pixels = IntArray(source.width * source.height)
            source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
            source.recycle()
            if (pixels.any { (it ushr 24) != 255 }) assertPng(derived) else assertJpeg(derived)
            assertFalse(request(manga).image.asDrawable(context.resources) is Animatable)
        }
        assertEquals(2, counts.extract)
        assertEquals(2, derivedFiles().size)
        loader!!.shutdown(); loader = null; owners(); call("fixture-metrics-reset")
        mangas.forEach { assertFalse(request(it).image.asDrawable(context.resources) is Animatable) }
        assertEquals(2, counts.extract)
        assertEquals(0, metrics().getInt("opens"))
        assertEquals(0, metrics().getInt("queries"))
    }

    @Test fun refreshedAnimationCanBecomeStaticWithoutReusingOldEncodedOrMemoryCover() = runBlocking {
        put("Title/001.gif", asset("animated.gif")); library.scan()
        val manga = library.state.value.books.single().toManga(false)
        val animated = request(manga)
        assertAnimated(animated)
        put("Title/001.gif", asset("static.gif")); library.scan()
        val static = request(manga)
        assertFalse(static.image.asDrawable(context.resources) is Animatable)
        assertNotEquals(animated.memoryCacheKey, static.memoryCacheKey)
        assertEquals(2, counts.extract)
    }

    @Test fun opaqueAndTransparentRecipePreservesContentAndBoundsWithoutFlatteningAlpha() {
        val opaque = LocalCoverThumbnail.encode(png(Color.BLUE, 2048, 1024))!!
        assertJpeg(opaque)
        val decoded = BitmapFactory.decodeByteArray(opaque, 0, opaque.size)!!
        try {
            assertEquals(512, decoded.width); assertEquals(256, decoded.height)
            assertTrue(Color.blue(decoded.getPixel(100, 100)) > 245)
            assertTrue(Color.red(decoded.getPixel(100, 100)) < 10)
        } finally { decoded.recycle() }
        val alpha = LocalCoverThumbnail.encode(png(0x6600ff00, 2048, 1024))!!
        assertPng(alpha)
        val transparent = BitmapFactory.decodeByteArray(alpha, 0, alpha.size)!!
        try { assertEquals(0x66, Color.alpha(transparent.getPixel(100, 100))) }
        finally { transparent.recycle() }
    }

    @Test fun clearBypassesCoilMemoryAndKeepsRemotePresentationReaderAndIndexDomains() = runBlocking {
        put("book.pdf", pdf(Color.RED)); library.scan()
        val manga = library.state.value.books.single().toManga(false)
        val cold = request(manga)
        request(manga)
        assertEquals(1, counts.extract)
        val memory = loader!!.memoryCache!!
        val beforeEntries = memory.keys.toSet()
        val index = library.state.value
        val outside = File(context.cacheDir, "unrelated-cache/keep").apply { parentFile!!.mkdirs(); writeText("keep") }
        library.clearCoverCache()
        assertEquals(beforeEntries, memory.keys.toSet()) // No global memory clear.
        assertSame(index, library.state.value)
        assertEquals("keep", outside.readText())
        assertEquals(0, cache.stats().entries)
        val fresh = request(manga)
        assertNotEquals(cold.memoryCacheKey, fresh.memoryCacheKey)
        assertEquals(2, counts.extract)
        request(manga)
        assertEquals(2, counts.extract)
        assertEquals(1L, cache.diagnostics.snapshot().count(SmartLocalCoverDiagnostics.Reason.CLEAR))
    }

    @Test fun pdfStageMeasurementsIdentifyDirectWarmAndPresentationMemoryWork() = runBlocking {
        put("book.pdf", pdf(Color.RED)); library.scan()
        val manga = library.state.value.books.single().toManga(false)
        request(manga); request(manga)
        val snapshot = cache.diagnostics.snapshot()
        for (reason in listOf(SmartLocalCoverDiagnostics.Reason.SOURCE_OPEN, SmartLocalCoverDiagnostics.Reason.PDF_DESCRIPTOR_OPEN,
            SmartLocalCoverDiagnostics.Reason.PDF_RENDERER_OPEN, SmartLocalCoverDiagnostics.Reason.PDF_RENDER,
            SmartLocalCoverDiagnostics.Reason.ENCODE, SmartLocalCoverDiagnostics.Reason.GENERATED, SmartLocalCoverDiagnostics.Reason.PUBLISHED)) {
            assertEquals("Missing or duplicate $reason", 1L, snapshot.count(reason))
        }
        assertEquals(1L, snapshot.count(SmartLocalCoverDiagnostics.Reason.PRESENTATION_MEMORY_HIT))
        loader!!.memoryCache!!.clear(); call("fixture-metrics-reset"); request(manga)
        assertEquals(1L, cache.diagnostics.snapshot().count(SmartLocalCoverDiagnostics.Reason.CACHE_HIT))
        assertEquals(0, metrics().getInt("opens"))
        assertEquals(0, metrics().getInt("queries"))
        val stages = JSONObject()
        snapshot.recent.filter { it.elapsedNanos > 0 }.forEach { stages.put(it.reason.name, it.elapsedNanos) }
        writeSurvey("pdf", JSONObject().put("dataset", "SYNTHETIC_ONE_PAGE_SEEKABLE_PDF").put("recipe", LocalCoverRecipe.IDENTITY)
            .put("stagesNanos", stages).put("materializations", counts.materialize)
            .put("warmSourceOpens", metrics().getInt("opens")))
    }

    @Test fun recipeSurveyMeasuresLegacyAndNewBytesAndEncodingWithoutDeviceClaims() {
        val oldSizes = ArrayList<Int>(); val newSizes = ArrayList<Int>()
        val oldDecodeNanos = ArrayList<Long>(); val newDecodeNanos = ArrayList<Long>()
        var oldNanos = 0L; var newNanos = 0L
        fun measureStoredDecode(bytes: ByteArray, edge: Int): Long {
            val started = System.nanoTime()
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!
            val elapsed = System.nanoTime() - started
            try { assertEquals(edge, maxOf(decoded.width, decoded.height)) } finally { decoded.recycle() }
            return elapsed
        }
        repeat(12) { seed ->
            val bitmap = texturedBitmap(1024, 1536, seed)
            val input = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            val old = Bitmap.createScaledBitmap(bitmap, 512, 768, true)
            bitmap.recycle()
            try {
                var started = System.nanoTime()
                val oldBytes = ByteArrayOutputStream().also { old.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                oldNanos += System.nanoTime() - started
                started = System.nanoTime()
                val newBytes = LocalCoverThumbnail.encode(input)!!
                newNanos += System.nanoTime() - started
                oldSizes += oldBytes.size; newSizes += newBytes.size
                oldDecodeNanos += measureStoredDecode(oldBytes, 768)
                newDecodeNanos += measureStoredDecode(newBytes, LocalCoverRecipe.STATIC_MAX_EDGE)
                assertJpeg(newBytes)
            } finally { old.recycle() }
        }
        oldSizes.sort(); newSizes.sort()
        assertTrue("Representation bytes did not fall", newSizes[6] < oldSizes[6] / 2)
        writeSurvey("recipe", JSONObject().put("dataset", "SYNTHETIC_12_TEXTURED_IMAGES").put("legacyRecipe", "768PNG100")
            .put("recipe", LocalCoverRecipe.IDENTITY).put("samples", 12).put("legacyMedianBytes", oldSizes[6]).put("medianBytes", newSizes[6])
            .put("legacyP95Bytes", oldSizes.last()).put("p95Bytes", newSizes.last()).put("legacyEncodeNanos", oldNanos)
            .put("legacyMedianStoredDecodeNanos", oldDecodeNanos.sorted()[6]).put("medianStoredDecodeNanos", newDecodeNanos.sorted()[6])
            .put("legacyP95StoredDecodeNanos", oldDecodeNanos.max()).put("p95StoredDecodeNanos", newDecodeNanos.max())
            .put("decodeResizeEncodeNanos", newNanos))
        android.util.Log.i("SmartLocalCoverSurvey", "SYNTHETIC recipe=768PNG->512JPEG82 n=12 median=${oldSizes[6]}->${newSizes[6]} p95=${oldSizes.last()}->${newSizes.last()} oldEncodeNs=$oldNanos newDecodeResizeEncodeNs=$newNanos")
    }

    @Test fun mixed350TitleColdRevisitRestartAndUnchangedRefreshNeverThrash(): Unit = runBlocking {
        val bitmap = texturedBitmap(256, 384, 17)
        val image = try { ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        finally { bitmap.recycle() }
        val pdf = pdf(Color.BLUE); val archive = archive(image)
        repeat(350) { index ->
            when (index % 3) {
                0 -> put("pdf-$index.pdf", pdf)
                1 -> put("archive-$index.cbz", archive)
                else -> put("image-$index/001.png", image)
            }
        }
        library.scan(); call("fixture-metrics-reset")
        val books = library.state.value.books
        assertEquals(350, books.size)
        val start = System.nanoTime()
        val requestNanos = ArrayList<Long>()
        val boundaryReports = JSONArray()
        var firstCompletedNanos = 0L
        var completed = 0
        for (titles in listOf(35, 100, 350)) {
            books.subList(completed, titles).chunked(6).forEach { chunk -> chunk.map { book -> async {
                val requested = System.nanoTime()
                assertNotNull(library.cover(book.id))
                requestNanos += System.nanoTime() - requested
                if (firstCompletedNanos == 0L) firstCompletedNanos = System.nanoTime() - start
            } }.awaitAll() }
            completed = titles
            val boundary = cache.report()
            assertEquals(titles, boundary.storage.entries)
            assertEquals(0L, boundary.diagnostics.count(SmartLocalCoverDiagnostics.Reason.EVICT_BYTES))
            assertEquals(0L, boundary.diagnostics.count(SmartLocalCoverDiagnostics.Reason.EVICT_ENTRY_COUNT))
            boundaryReports.put(JSONObject().put("titles", titles).put("completionNanos", System.nanoTime() - start)
                .put("bytes", boundary.storage.bytes).put("p95EntryBytes", boundary.storage.p95EntryBytes))
        }
        val coldNanos = System.nanoTime() - start
        val report = cache.report()
        assertEquals(350, report.storage.entries)
        assertEquals(350, counts.extract)
        assertEquals(0L, report.diagnostics.count(SmartLocalCoverDiagnostics.Reason.EVICT_BYTES))
        assertEquals(0L, report.diagnostics.count(SmartLocalCoverDiagnostics.Reason.EVICT_ENTRY_COUNT))
        assertTrue(contentFiles().isEmpty())
        call("fixture-metrics-reset")
        repeat(3) { books.forEach { assertNotNull(library.cover(it.id)) } }
        assertEquals(0, metrics().getInt("opens")); assertEquals(0, metrics().getInt("queries"))
        assertEquals(350, counts.extract)
        owners(); call("fixture-metrics-reset")
        books.forEach { assertNotNull(library.cover(it.id)) }
        assertEquals(0, metrics().getInt("opens")); assertEquals(0, metrics().getInt("queries"))
        library.scan(); call("fixture-metrics-reset")
        library.state.value.books.forEach { assertNotNull(library.cover(it.id)) }
        assertEquals(350, counts.extract)
        assertEquals(0, metrics().getInt("opens")); assertEquals(0, metrics().getInt("queries"))
        writeSurvey("mixed350", JSONObject().put("dataset", "SYNTHETIC_MIXED_350").put("recipe", LocalCoverRecipe.IDENTITY)
            .put("coldNanos", coldNanos).put("entries", report.storage.entries).put("bytes", report.storage.bytes)
            .put("boundaries", boundaryReports).put("firstCompletedCoverNanos", firstCompletedNanos)
            .put("medianRequestNanos", requestNanos.sorted()[requestNanos.size / 2])
            .put("p95RequestNanos", requestNanos.sorted()[(requestNanos.size * 95 + 99) / 100 - 1])
            .put("medianEntryBytes", report.storage.medianEntryBytes).put("p90EntryBytes", report.storage.p90EntryBytes)
            .put("p95EntryBytes", report.storage.p95EntryBytes).put("projected100Bytes", report.storage.projectedP95Bytes(100))
            .put("projected350Bytes", report.storage.projectedP95Bytes(350)).put("projected1000Bytes", report.storage.projectedP95Bytes(1000))
            .put("generationCount", report.diagnostics.count(SmartLocalCoverDiagnostics.Reason.GENERATED))
            .put("byteEvictions", report.diagnostics.count(SmartLocalCoverDiagnostics.Reason.EVICT_BYTES))
            .put("countEvictions", report.diagnostics.count(SmartLocalCoverDiagnostics.Reason.EVICT_ENTRY_COUNT))
            .put("revisitRestartRefreshSourceOpens", metrics().getInt("opens")))
        android.util.Log.i("SmartLocalCoverSurvey", "SYNTHETIC mixed350 coldNs=$coldNanos bytes=${report.storage.bytes} median=${report.storage.medianEntryBytes} p90=${report.storage.p90EntryBytes} p95=${report.storage.p95EntryBytes} projected100=${report.storage.projectedP95Bytes(100)} projected350=${report.storage.projectedP95Bytes(350)} projected1000=${report.storage.projectedP95Bytes(1000)}")
    }

    @Test fun folderOwnershipRejectsAnAccessibleSiblingOutsideTheSelectedTree() {
        put("selected/inside.pdf", pdf(Color.RED))
        put("outside.pdf", pdf(Color.BLUE))
        fixtureGrant(false, "selected")
        try {
            val documents = LocalDocuments(context)
            val outer = documents.root(rootUri)
            val selected = documents.root(DocumentsContract.buildTreeDocumentUri(provider.authority, "selected").toString())
            val outside = documents.children(outer, outer).single { it.name == "outside.pdf" }
            val inside = documents.children(selected, selected).single()

            assertTrue(documents.exists(outer, outside))
            assertTrue(documents.exists(selected, inside))
            assertFalse(documents.exists(selected, outside))
        } finally {
            fixtureGrant(true, "selected")
        }
    }

    @Test fun revokedProviderPermissionFailsColdWithoutPublicationOrReaderArtifacts() = runBlocking {
        put("book.pdf", pdf(Color.RED)); library.scan()
        val book = library.state.value.books.single()
        assertNotNull(library.cover(book.id))
        cache.clear()
        fixtureGrant(true)
        try {
            assertTrue(runCatching { library.cover(book.id) }.isFailure)
            assertEquals(0, cache.stats().entries)
            assertTrue(contentFiles().isEmpty())
            assertClosedDescriptors()
        } finally { fixtureGrant(false) }
    }

    @Test fun exifRotationIsAppliedBeforeTheStableGridRecipe() {
        val input = Bitmap.createBitmap(160, 320, Bitmap.Config.ARGB_8888)
        val file = File(context.cacheDir, "rotation.jpg")
        try {
            input.eraseColor(Color.BLUE)
            file.outputStream().use { input.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            android.media.ExifInterface(file.absolutePath).apply {
                setAttribute(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val encoded = LocalCoverThumbnail.encode(file.readBytes())!!
            assertJpeg(encoded)
            val rotated = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)!!
            try { assertEquals(320, rotated.width); assertEquals(160, rotated.height) }
            finally { rotated.recycle() }
        } finally { input.recycle(); file.delete() }
    }

    @Test fun seekableArchiveSelectsLateCoverWithoutTraversingLargePayloadOrMaterializing(): Unit = runBlocking {
        val entries = buildList {
            add("unrelated.bin" to ByteArray(4 * 1024 * 1024))
            add("001.png" to png(Color.RED))
            repeat(100) { add("note-$it.txt" to byteArrayOf(0)) }
            add("cover.png" to png(Color.BLUE))
        }
        put("late.cbz", archiveEntries(*entries.toTypedArray())); library.scan(); call("fixture-metrics-reset")
        val book = library.state.value.books.single()
        val cold = library.cover(book.id)!!
        assertBlue(cold)
        val event = cache.diagnostics.snapshot().recent.single { it.reason == SmartLocalCoverDiagnostics.Reason.ARCHIVE_INDEXED }
        assertTrue("Unrelated payload traversed", event.sourceBytes < 100_000)
        assertEquals(1, metrics().getInt("opens")); assertEquals(0, counts.materialize)
        assertEquals(0L, cache.diagnostics.snapshot().count(SmartLocalCoverDiagnostics.Reason.ARCHIVE_STREAMING))
        assertClosedDescriptors(); assertTrue(contentFiles().isEmpty())
        owners(); call("fixture-metrics-reset")
        assertArrayEquals(cold, library.cover(book.id))
        assertEquals(0, metrics().getInt("opens")); assertEquals(0, metrics().getInt("queries"))
        writeSurvey("archives", JSONObject().put("dataset", "SYNTHETIC_LATE_COVER_ZIP").put("recipe", LocalCoverRecipe.IDENTITY)
            .put("sourceBytesRead", event.sourceBytes).put("skippedUncompressedBytes", 4 * 1024 * 1024)
            .put("indexedNanos", event.elapsedNanos).put("warmSourceOpens", metrics().getInt("opens")))
    }

    @Test fun pipeAndRejectedArchiveDescriptorsRetainBoundedStreamingAndPersistentWarmReuse(): Unit = runBlocking {
        put("pipe.cbz", archive(png(Color.BLUE))); descriptorMode("pipe.cbz", "pipe")
        put("rejected.zip", archive(png(Color.GREEN))); descriptorMode("rejected.zip", "reject-once")
        library.scan(); call("fixture-metrics-reset")
        val books = library.state.value.books
        val cold = books.associate { it.id to library.cover(it.id)!! }
        assertEquals(4, metrics().getInt("opens"))
        assertEquals(2L, cache.diagnostics.snapshot().count(SmartLocalCoverDiagnostics.Reason.ARCHIVE_STREAMING))
        assertEquals(2L, cache.diagnostics.snapshot().count(SmartLocalCoverDiagnostics.Reason.ARCHIVE_FALLBACK))
        assertEquals(0, counts.materialize); assertClosedDescriptors(); assertTrue(contentFiles().isEmpty())
        owners(); call("fixture-metrics-reset")
        books.forEach { assertArrayEquals(cold.getValue(it.id), library.cover(it.id)) }
        assertEquals(0, metrics().getInt("opens")); assertEquals(0, metrics().getInt("queries"))
    }

    @Test fun epubContainerAndOpfSelectDeclaredArtAndBrokenMetadataFallsBackWithinBounds(): Unit = runBlocking {
        val container = """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray()
        val opf = """<package><metadata><meta name="cover" content="art"/></metadata><manifest><item id="art" href="Images/art.png" media-type="image/png"/></manifest></package>""".toByteArray()
        fun epub(cover: ByteArray, containerBytes: ByteArray = container) = archiveEntries(
            "001.png" to png(Color.RED), "META-INF/container.xml" to containerBytes, "OEBPS/content.opf" to opf,
            *List(100) { "note-$it.txt" to byteArrayOf(0) }.toTypedArray(), "OEBPS/Images/art.png" to cover)
        put("declared.epub", epub(png(Color.BLUE)))
        put("broken.epub", epub(byteArrayOf(1, 2, 3)))
        put("escape.epub", epub(png(Color.BLUE), """<container><rootfile full-path="../../other.opf"/></container>""".toByteArray()))
        library.scan()
        val books = library.state.value.books
        val cold = books.associate { it.id to library.cover(it.id)!! }
        assertBlue(cold.getValue(books.single { it.node.name == "declared.epub" }.id))
        for (name in listOf("broken.epub", "escape.epub")) {
            val bytes = cold.getValue(books.single { it.node.name == name }.id)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!
            try { assertTrue(Color.red(bitmap.getPixel(10, 10)) > 250 && Color.blue(bitmap.getPixel(10, 10)) < 5) }
            finally { bitmap.recycle() }
        }
        assertEquals(3L, cache.diagnostics.snapshot().count(SmartLocalCoverDiagnostics.Reason.ARCHIVE_INDEXED))
        assertEquals(0, counts.materialize); assertClosedDescriptors(); assertTrue(contentFiles().isEmpty())
        owners(); call("fixture-metrics-reset")
        books.forEach { assertArrayEquals(cold.getValue(it.id), library.cover(it.id)) }
        assertEquals(0, metrics().getInt("opens")); assertEquals(0, metrics().getInt("queries"))
    }

    @Test fun corruptPdfZipAndBrokenImageNeverPublishPoisonedThumbnails(): Unit = runBlocking {
        put("bad.pdf", byteArrayOf(1, 2, 3)); put("bad.zip", byteArrayOf(1, 2, 3)); put("Images/001.png", byteArrayOf(1, 2, 3))
        library.scan()
        val books = library.state.value.books
        assertEquals(3, books.size)
        books.forEach { assertNull(library.cover(it.id)) }
        assertEquals(0, cache.stats().entries)
        assertTrue(derivedFiles().isEmpty()); assertTrue(contentFiles().isEmpty()); assertClosedDescriptors()
        assertEquals(3L, cache.diagnostics.snapshot().count(SmartLocalCoverDiagnostics.Reason.GENERATION_FAILED))
    }

    @Test fun cancelledIndexedArchiveClosesDescriptorWithoutStreamFallbackOrPublication(): Unit = runBlocking {
        put("book.cbz", archive(png(Color.BLUE))); library.scan()
        val started = CompletableDeferred<Unit>(); val release = CountDownLatch(1)
        reader.archiveGate = { started.complete(Unit); check(release.await(10, TimeUnit.SECONDS)) }
        val job = async { library.cover(library.state.value.books.single().id) }
        try { kotlinx.coroutines.withTimeout(10_000) { started.await() }; job.cancel() }
        finally { release.countDown(); job.join(); reader.archiveGate = null }
        assertTrue(job.isCancelled); assertClosedDescriptors()
        assertEquals(0L, cache.diagnostics.snapshot().count(SmartLocalCoverDiagnostics.Reason.ARCHIVE_STREAMING))
        assertEquals(1L, cache.diagnostics.snapshot().count(SmartLocalCoverDiagnostics.Reason.CANCELLED))
        assertEquals(0, counts.materialize); assertTrue(contentFiles().isEmpty()); assertTrue(derivedFiles().isEmpty())
    }

    @Test fun imageLaneCompletesWhileTwoArchiveDescriptorsAreBlocked(): Unit = runBlocking {
        repeat(3) { put("heavy-$it.cbz", archive(png(Color.BLUE))) }; put("Images/001.png", png(Color.GREEN))
        library.scan()
        val books = library.state.value.books
        val heavyBooks = books.filter { it.node.name.startsWith("heavy") }
        val entered = java.util.concurrent.atomic.AtomicInteger(); val twoStarted = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        reader.archiveGate = { if (entered.incrementAndGet() == 2) twoStarted.complete(Unit); check(release.await(15, TimeUnit.SECONDS)) }
        val heavy = heavyBooks.take(2).map { async { library.cover(it.id) } }
        val queued = ArrayList<kotlinx.coroutines.Deferred<ByteArray?>>()
        try {
            kotlinx.coroutines.withTimeout(10_000) { twoStarted.await() }
            queued += async { library.cover(heavyBooks.last().id) }
            repeat(8) { queued += async { library.cover(heavyBooks.first().id) } }
            kotlinx.coroutines.withTimeout(10_000) { assertNotNull(library.cover(books.single { it !in heavyBooks }.id)) }
            assertEquals(2, entered.get()); assertTrue(heavy.none { it.isCompleted })
        } finally { release.countDown(); (heavy + queued).awaitAll(); reader.archiveGate = null }
        assertEquals(3, entered.get()); assertEquals(0, counts.materialize); assertClosedDescriptors()
    }

    private fun assertBlue(bytes: ByteArray) {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!
        try { val pixel = bitmap.getPixel(10, 10); assertTrue(Color.blue(pixel) > 250 && Color.red(pixel) < 5) }
        finally { bitmap.recycle() }
    }

    @Test fun pdfHeavyAndArchiveHeavy100TitleCollectionsRemainWarmAndBounded(): Unit = runBlocking {
        val surveys = JSONArray()
        for (extension in listOf("pdf", "cbz")) {
            cache.clear(); call("fixture-reset")
            val heavy = if (extension == "pdf") pdf(Color.BLUE) else archive(png(Color.BLUE))
            repeat(100) { index ->
                if (index < 80) put("heavy-$index.$extension", heavy) else put("Images-$index/001.png", png(Color.GREEN))
            }
            library.scan(); call("fixture-metrics-reset")
            val books = library.state.value.books
            assertEquals(100, books.size)
            val start = System.nanoTime()
            books.chunked(6).forEach { chunk -> chunk.map { book -> async { assertNotNull(library.cover(book.id)) } }.awaitAll() }
            val elapsed = System.nanoTime() - start
            val report = cache.report()
            assertEquals(100, report.storage.entries)
            assertTrue(report.storage.bytes <= report.storage.maxBytes)
            assertEquals(0L, report.diagnostics.count(SmartLocalCoverDiagnostics.Reason.EVICT_BYTES))
            assertEquals(0L, report.diagnostics.count(SmartLocalCoverDiagnostics.Reason.EVICT_ENTRY_COUNT))
            assertEquals(100, metrics().getInt("opens"))
            assertEquals(0, counts.materialize); assertTrue(contentFiles().isEmpty()); assertClosedDescriptors()
            owners(); call("fixture-metrics-reset")
            books.forEach { assertNotNull(library.cover(it.id)) }
            assertEquals(0, metrics().getInt("opens")); assertEquals(0, metrics().getInt("queries"))
            surveys.put(JSONObject().put("heavyFormat", extension).put("heavyTitles", 80).put("imageTitles", 20)
                .put("coldNanos", elapsed).put("entries", report.storage.entries).put("bytes", report.storage.bytes)
                .put("p95EntryBytes", report.storage.p95EntryBytes).put("warmSourceOpens", metrics().getInt("opens")))
        }
        writeSurvey("format-heavy", JSONObject().put("dataset", "SYNTHETIC_TWO_100_TITLE_FORMAT_HEAVY_COLLECTIONS")
            .put("recipe", LocalCoverRecipe.IDENTITY).put("collections", surveys))
    }

    // Captured by the CI runner while tests execute: AGP can uninstall the app afterward.
    // Contains synthetic fixture numbers only, not user source paths.
    private fun writeSurvey(name: String, report: JSONObject) {
        report.put("fixture", "synthetic")
        android.util.Log.i("SmartLocalCoverReport", "REPORT $name $report")
    }

    private fun assertJpeg(bytes: ByteArray) = assertArrayEquals(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()), bytes.copyOf(3))
    private fun assertPng(bytes: ByteArray) = assertArrayEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47), bytes.copyOf(4))
    private fun texturedBitmap(width: Int, height: Int, seed: Int): Bitmap {
        val random = java.util.Random(seed.toLong())
        val pixels = IntArray(width * height) { index ->
            val noise = random.nextInt(31)
            Color.rgb(((index % width) * 255 / width + noise).coerceAtMost(255),
                ((index / width) * 255 / height + noise).coerceAtMost(255), (seed * 17 + noise) and 255)
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun asset(name: String) = InstrumentationRegistry.getInstrumentation().context.assets
        .open("smart-local-covers/$name").use { it.readBytes() }

    private fun assertAnimated(result: SuccessResult) {
        val drawable = result.image.asDrawable(context.resources)
        assertTrue("Cover was flattened: ${result.image}", drawable is Animatable)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            val native = (drawable as? ScaleDrawable)?.child ?: drawable
            assertTrue("Expected Android's multi-frame drawable: $native", native is AnimatedImageDrawable)
        }
    }

    private fun derivedFiles() = File(context.filesDir, "smart-local-covers").listFiles().orEmpty().toList()

    private fun putOversizedAnimation(name: String, format: String) {
        val original = asset("animated.$format")
        val block: ByteArray
        val repeats: Int
        val prefix: ByteArray
        val suffix: ByteArray
        if (format == "gif") {
            // Insert a valid Comment Extension before the trailer; preserve both image frames.
            prefix = original.copyOf(original.size - 1) + byteArrayOf(0x21, 0xfe.toByte())
            block = byteArrayOf(255.toByte()) + ByteArray(255) { 'x'.code.toByte() }
            repeats = SmartLocalCoverCache.MAX_THUMBNAIL_BYTES / block.size + 1
            suffix = byteArrayOf(0, 0x3b)
        } else {
            // Append a valid even-sized unknown RIFF chunk and update the container length.
            block = ByteArray(8192) { 'x'.code.toByte() }
            repeats = SmartLocalCoverCache.MAX_THUMBNAIL_BYTES / block.size
            prefix = original + "JUNK".toByteArray() + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(block.size * repeats).array()
            ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN).putInt(4, prefix.size + block.size * repeats - 8)
            suffix = byteArrayOf()
        }
        call("fixture-put", name, Bundle().apply {
            putByteArray("bytes", prefix); putByteArray("repeat-block", block)
            putInt("repeat-count", repeats); putByteArray("suffix", suffix)
        })
    }

    private fun owners() {
        val documents = LocalDocuments(context)
        val diagnostics = SmartLocalCoverDiagnostics()
        reader = CountingReader(context, documents, counts, diagnostics)
        cache = SmartLocalCoverCache(context, diagnostics)
        library = SmartLocalLibrary(context, documents, reader, repository, database, cache, filePolicy)
    }

    private suspend fun request(manga: Manga, coverUrl: String? = manga.coverUrl): SuccessResult {
        val imageLoader = loader ?: ImageLoader.Builder(context).diskCache { MiyorareImageDiskCache(context) }
            .components {
                if (android.os.Build.VERSION.SDK_INT >= 28) add(AnimatedImageDecoder.Factory())
                else add(GifDecoder.Factory())
                add(LocalCoverFetcher.Factory(Provider { library }))
                add(LocalCoverVersionInterceptor(Provider { library }))
                add(Interceptor { chain -> beforePresentation?.invoke(); chain.proceed() })
            }.build().also { loader = it }
        val result = imageLoader.execute(ImageRequest.Builder(context).data(coverUrl).mangaExtra(manga)
            .stableMangaCoverKey(manga, coverUrl).size(128, 192).allowHardware(false).build())
        assertTrue("ImageRequest failed: $result", result is SuccessResult)
        return result as SuccessResult
    }

    private fun descriptorMode(name: String, mode: String) = call("fixture-descriptor-mode", name,
        Bundle().apply { putString("mode", mode) })
    private fun assertClosedDescriptors() {
        counts.descriptors.forEach { descriptor ->
            assertFalse("Source descriptor leaked", runCatching { descriptor.fileDescriptor.valid() }.getOrDefault(false))
        }
    }
    private fun contentFiles() = File(context.cacheDir, "smart-local-content").listFiles().orEmpty().toList()
    private fun metrics() = call("fixture-counts")!!
    private fun call(method: String, arg: String? = null, bundle: Bundle? = null) = resolver.call(Uri.parse(rootUri), method, arg, bundle)
    private fun fixtureGrant(revoke: Boolean, documentId: String = "root") {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val component = "${instrumentation.context.packageName}/${CoverFixtureGrantActivity::class.java.name}"
        val uri = DocumentsContract.buildTreeDocumentUri(provider.authority, documentId)
        fun hasReadGrant() = context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

        // On Oreo the grant activity finishes without drawing, so am start -W can wait
        // indefinitely after the grant has already changed. Wait for the grant itself.
        val oreo = Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1
        if (oreo && hasReadGrant() == !revoke) return
        val waitForWindow = if (oreo) "" else " -W"
        val command = "am start$waitForWindow -n $component --es recipient ${context.packageName} " +
            "--es documentId $documentId --ez revoke $revoke"
        val output = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
        check(!output.contains("Error:")) { output }
        if (oreo) {
            val deadline = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(15)
            while (hasReadGrant() == revoke) {
                check(SystemClock.uptimeMillis() < deadline) { "Fixture grant did not change (revoke=$revoke): $output" }
                SystemClock.sleep(30)
            }
        }
    }
    private fun putChunked(name: String, bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + 256 * 1024, bytes.size)
            call("fixture-put-chunk", name, Bundle().apply {
                putByteArray("bytes", bytes.copyOfRange(offset, end))
                putBoolean("first", offset == 0)
                putBoolean("last", end == bytes.size)
            })
            offset = end
        }
    }

    private fun put(name: String, bytes: ByteArray, padding: Int = 0) = call("fixture-put", name,
        Bundle().apply { putByteArray("bytes", bytes); putInt("padding", padding) })
    private fun pdf(color: Int): ByteArray {
        val pdf = PdfDocument()
        try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(300, 450, 1).create())
            page.canvas.drawColor(color); pdf.finishPage(page)
            return ByteArrayOutputStream().also { pdf.writeTo(it) }.toByteArray()
        } finally { pdf.close() }
    }
    private fun png(color: Int, width: Int = 100, height: Int = 150): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally { bitmap.recycle() }
    }
    private fun archive(image: ByteArray, name: String = "cover.png"): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip -> zip.putNextEntry(ZipEntry(name)); zip.write(image); zip.closeEntry() }
    }.toByteArray()

    private fun archiveEntries(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip -> entries.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content); zip.closeEntry() } }
    }.toByteArray()

    private class Counts {
        private val extractions = java.util.concurrent.atomic.AtomicInteger()
        private val materializations = java.util.concurrent.atomic.AtomicInteger()
        private val renders = java.util.concurrent.atomic.AtomicInteger()
        val extract get() = extractions.get()
        val materialize get() = materializations.get()
        val render get() = renders.get()
        fun extracted() { extractions.incrementAndGet() }
        fun materialized() { materializations.incrementAndGet() }
        fun rendered() { renders.incrementAndGet() }
        val descriptors = java.util.Collections.synchronizedList(ArrayList<ParcelFileDescriptor>())
    }
    private class CountingReader(context: Context, documents: LocalDocuments, val counts: Counts, diagnostics: SmartLocalCoverDiagnostics) : LocalContentReader(context, documents, diagnostics) {
        var directGate: (() -> Unit)? = null
        var materializedGate: (() -> Unit)? = null
        var archiveGate: (() -> Unit)? = null
        internal override suspend fun cover(plan: LocalCoverPlan, publish: suspend (GeneratedLocalCover) -> ByteArray): ByteArray? {
            counts.extracted(); return super.cover(plan, publish)
        }
        override suspend fun materialize(root: Node, node: Node): File {
            counts.materialized(); return super.materialize(root, node)
        }
        override fun renderPdfCover(file: File): ByteArray? { counts.rendered(); materializedGate?.invoke(); return super.renderPdfCover(file) }
        override fun renderPdfCover(descriptor: ParcelFileDescriptor): ByteArray? {
            counts.descriptors.add(descriptor); counts.rendered(); directGate?.invoke()
            return super.renderPdfCover(descriptor)
        }
        override fun readIndexedArchiveCover(descriptor: ParcelFileDescriptor, epub: Boolean, checkActive: () -> Unit): Pair<ByteArray?, Long> {
            counts.descriptors.add(descriptor); archiveGate?.invoke()
            return super.readIndexedArchiveCover(descriptor, epub, checkActive)
        }
    }
    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val storage = File(base.cacheDir, "derived-cover-test-${UUID.randomUUID()}").apply { mkdirs() }
        private val suffix = storage.name
        override fun getNoBackupFilesDir() = File(storage, "no-backup").apply { mkdirs() }
        override fun getFilesDir() = File(storage, "files").apply { mkdirs() }
        override fun getCacheDir() = File(storage, "cache").apply { mkdirs() }
        override fun getExternalCacheDir() = cacheDir
        override fun getExternalFilesDir(type: String?) = File(filesDir, type ?: "external").apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = super.getSharedPreferences("$name-$suffix", mode)
    }
}


@EntryPoint
@InstallIn(ActivityComponent::class)
internal interface OnDeviceReaderPageLoaderTestEntryPoint {
    fun pageLoader(): PageLoader
}
