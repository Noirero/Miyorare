package org.koitharu.kotatsu.local.data.input

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import okhttp3.internal.platform.PlatformRegistry
import org.koitharu.kotatsu.local.library.LocalCoverRecipe
import org.koitharu.kotatsu.local.library.LocalCoverThumbnail
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Semaphore
import kotlin.math.roundToInt

/**
 * Renders local PDF pages into the app cache without modifying the source PDF.
 * Cache identity includes file path, size and modified time so replaced PDFs get fresh pages.
 */
object LocalPdfCache {

	private const val CACHE_DIR_NAME = "local_pdf_pages"
	private const val SOURCE_FILE_NAME = ".source"
    private const val DOCUMENT_SOURCE_PREFIX = "document\n"
	private const val COVER_FILE_NAME = "cover.png"
	private const val COVER_MAX_RENDER_DIMENSION = 768
	private const val PDF_RENDER_CONCURRENCY = 2
	private const val RENDER_LOCK_STRIPES = 32
	private const val PDF_CACHE_BUDGET_BYTES = 64L * 1024 * 1024
	private val pruneLock = Any()
	// Rendering every page at 4x/4096px made long local PDFs spend tens of seconds in PNG deflate,
	// increased GC pressure and could contribute to foreground ANRs while the library UI was active.
	// 2560px is still comfortably above typical phone display resolution while cutting bitmap area,
	// memory use and PNG compression work substantially.
	private const val PDF_RENDER_SCALE = 2.5f
	private const val MAX_RENDER_DIMENSION = 2560
	private val coverRenderingSuppressed = ThreadLocal<Boolean>()
	private val renderPermits = Semaphore(PDF_RENDER_CONCURRENCY, true)
	private val renderLocks = Array(RENDER_LOCK_STRIPES) { Any() }

	/**
	 * Local index scans only need metadata. Keep an already rendered cover if one exists, but do not
	 * open [PdfRenderer] or create a new bitmap while a broad filesystem scan is in progress.
	 */
	suspend fun <T> withoutCoverRendering(block: suspend () -> T): T =
		withContext(coverRenderingSuppressed.asContextElement(true)) { block() }

	/** Read the native page tree once, without rasterizing pages or creating cache entries. */
	internal fun validateDocument(file: File) = withRenderPermit {
		openRenderer(file) { if (it.pageCount <= 0) throw IOException("PDF has no readable pages") }
	}

	internal fun previewPage(file: File, page: Int) = withRenderPermit {
		openRenderer(file) { it.render(page, 1440) to it.pageCount }
	}

	fun renderCover(pdf: File): File? = runCatching {
		val outputDir = cacheDirFor(pdf)
		val coverFile = File(outputDir, COVER_FILE_NAME)
		coverFile.takeIf { it.isUsableCacheFile() }?.let {
			return@runCatching it
		}
		// The first page can be rendered concurrently by the Reader. Check it under the same target
		// lock used by materializePage so a copy/rename fallback can never be observed half-written.
		getCachedFirstPage(outputDir)?.let {
			return@runCatching it
		}
		if (coverRenderingSuppressed.get() == true) {
			return@runCatching null
		}
		withTargetLock(coverFile) {
			coverFile.takeIf { it.isUsableCacheFile() }?.let {
				return@withTargetLock it
			}
			getCachedFirstPage(outputDir)?.let {
				return@withTargetLock it
			}
			withRenderPermit {
				openRenderer(pdf) { renderer ->
					if (renderer.pageCount <= 0) {
						return@openRenderer null
					}
					renderPage(
						renderer = renderer,
						pageIndex = 0,
						outputDir = outputDir,
						outputFileName = COVER_FILE_NAME,
						maxRenderDimension = COVER_MAX_RENDER_DIMENSION,
					)
				}
			}
		}
	}.getOrNull()

	/** Transient cover derivation for Smart Local. Persistence belongs to SmartLocalCoverCache. */
	fun renderCoverThumbnail(pdf: File, onStage: (String, Long) -> Unit = { _, _ -> }): ByteArray? = withRenderPermit {
		val started = System.nanoTime()
		ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
			onStage("PDF_DESCRIPTOR_OPEN", System.nanoTime() - started)
			renderThumbnailDescriptor(descriptor, onStage)
		}
	}

	/** Cover-only source access. PdfRenderer validates seekability and owns a usable descriptor;
	 * the caller also scopes it so constructor failures cannot leak the original descriptor.
	 * Uses the same app-wide render limit, dimensions and encoder as the materialized fallback.
	 */
	fun renderCoverThumbnail(descriptor: ParcelFileDescriptor, onStage: (String, Long) -> Unit = { _, _ -> }): ByteArray? = withRenderPermit {
		renderThumbnailDescriptor(descriptor, onStage)
	}

	private fun renderThumbnailDescriptor(descriptor: ParcelFileDescriptor, onStage: (String, Long) -> Unit): ByteArray? {
		val started = System.nanoTime()
		return withDocument(descriptor) { renderer ->
			onStage("PDF_RENDERER_OPEN", System.nanoTime() - started)
			if (renderer.pageCount <= 0) return@withDocument null
			val renderStarted = System.nanoTime()
			val bitmap = renderer.render(0, LocalCoverRecipe.STATIC_MAX_EDGE)
			onStage("PDF_RENDER", System.nanoTime() - renderStarted)
			try {
				// The white render background is opaque even though ARGB is required by PdfRenderer.
				bitmap.setHasAlpha(false)
				val encodeStarted = System.nanoTime()
				LocalCoverThumbnail.encodeBitmap(bitmap).also { onStage("ENCODE", System.nanoTime() - encodeStarted) }
			} finally { bitmap.recycle() }
		}
	}

	/**
	 * Return stable cache targets for all pages without rendering them eagerly. The tiny source marker
	 * lets [materializePage] render only the page requested by the reader.
	 */
	fun renderPages(pdf: File): List<File> {
		val pageCount = openRenderer(pdf) { renderer ->
			if (renderer.pageCount <= 0) {
				throw IOException("PDF has no pages: $pdf")
			}
			renderer.pageCount
		}
		val outputDir = cacheDirFor(pdf)
		ensureOutputDir(outputDir)
		val sourceMarker = File(outputDir, SOURCE_FILE_NAME)
		withTargetLock(sourceMarker) {
			if (!sourceMarker.isFile || sourceMarker.readText() != pdf.absolutePath) {
				sourceMarker.writeText(pdf.absolutePath)
			}
		}
		return List(pageCount) { index -> File(outputDir, pageFileName(index)) }
	}

    /**
     * A seekable SAF PDF needs only a descriptor for page enumeration. Persist a small internal
     * source marker; future page requests reopen the document via its existing tree grant.
     * An unsupported descriptor must fall back before this method is called.
     */
    fun renderPagesFromDocument(
        descriptor: ParcelFileDescriptor,
        documentUri: String,
        identity: String,
        expectedSize: Long,
        expectedModified: Long,
    ): List<File> {
        val pageCount = withDocument(descriptor) { renderer ->
            if (renderer.pageCount <= 0) throw IOException("PDF has no pages")
            renderer.pageCount
        }
        val document = Uri.parse(documentUri)
        validateDocumentSource(document, expectedSize, expectedModified)
        val key = digestKey("saf-pdf\u0000$identity")
        val outputDir = File(pdfCacheRoot(), key)
        ensureOutputDir(outputDir)
        val marker = "$DOCUMENT_SOURCE_PREFIX$key\n$documentUri\n$expectedSize\n$expectedModified"
        val sourceMarker = File(outputDir, SOURCE_FILE_NAME)
        withTargetLock(sourceMarker) {
            if (!sourceMarker.isFile || sourceMarker.readText() != marker) {
                sourceMarker.writeText(marker)
            }
        }
        return List(pageCount) { index -> File(outputDir, pageFileName(index)) }
    }

	fun isPdfPage(file: File): Boolean {
		return file.name.startsWith("page_") &&
			file.name.endsWith(".png") &&
			file.parentFile?.parentFile?.name == CACHE_DIR_NAME
	}

	/** Render one lazy PDF page target produced by [renderPages]. */
	fun materializePage(file: File): File {
		if (!isPdfPage(file)) {
			throw IOException("Not a local PDF cache page: $file")
		}
		val outputDir = file.parentFile ?: throw IOException("PDF cache page has no parent: $file")
		val pageIndex = file.name
			.removePrefix("page_")
			.removeSuffix(".png")
			.toIntOrNull()
			?.minus(1)
			?: throw IOException("Invalid PDF cache page name: ${file.name}")
		return withTargetLock(file) {
			val sourceMarker = File(outputDir, SOURCE_FILE_NAME)
			if (!sourceMarker.isFile) {
				throw IOException("PDF cache source is missing: $file")
			}
            val source = sourceMarker.readText()
            if (source.startsWith(DOCUMENT_SOURCE_PREFIX)) {
                val parts = source.removePrefix(DOCUMENT_SOURCE_PREFIX).split('\n', limit = 4)
                if (parts.size != 4 || parts[0] != outputDir.name) {
                    throw IOException("PDF document cache identity mismatch")
                }
                val uri = Uri.parse(parts[1])
                if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                    throw IOException("Invalid PDF document source")
                }
                val expectedSize = parts[2].toLongOrNull()
                    ?: throw IOException("Invalid PDF size marker")
                val expectedModified = parts[3].toLongOrNull()
                    ?: throw IOException("Invalid PDF modified marker")
                // Validate even a warm cached page: a replaced document must never display stale
                // content under the previous Reader identity.
                validateDocumentSource(uri, expectedSize, expectedModified)
                if (file.isUsableCacheFile()) {
                    file.setLastModified(System.currentTimeMillis())
                    return@withTargetLock file
                }
                withRenderPermit {
                    openRenderer(uri) { renderer ->
                        if (pageIndex !in 0 until renderer.pageCount) {
                            throw IOException("PDF document page is out of range")
                        }
                        renderPage(renderer, pageIndex, outputDir).also {
                            try {
                                validateDocumentSource(uri, expectedSize, expectedModified)
                            } catch (error: Throwable) {
                                it.delete()
                                throw error
                            }
                        }
                    }
                }
            } else {
                val pdf = File(source)
                validateSourceIdentity(pdf, outputDir)
                if (file.isUsableCacheFile()) {
                    file.setLastModified(System.currentTimeMillis())
                    return@withTargetLock file
                }
                withRenderPermit {
                    openRenderer(pdf) { renderer ->
                        validateSourceIdentity(pdf, outputDir)
                        if (pageIndex !in 0 until renderer.pageCount) {
                            throw IOException("PDF page is out of range: $pageIndex for $pdf")
                        }
                        val result = renderPage(renderer, pageIndex, outputDir)
                        validateSourceIdentity(pdf, outputDir)
                        result
                    }
                }
            }
		}
	}

	internal interface PageDocument {
		val pageCount: Int
		fun render(index: Int, maxEdge: Int): Bitmap
	}

	private fun <T> withDocument(descriptor: ParcelFileDescriptor, block: (PageDocument) -> T): T {
		if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.O_MR1) {
			return OreoPdfService.read(checkNotNull(PlatformRegistry.applicationContext), descriptor, block)
		}
		return ParcelFileDescriptor.dup(descriptor.fileDescriptor).use { owned ->
			val renderer = try {
				PdfRenderer(owned)
			} catch (e: SecurityException) {
				throw IOException("This PDF uses password protection or unsupported security", e)
			} catch (e: IOException) {
				throw IOException("This PDF is damaged or cannot be opened", e)
			}
			renderer.use {
				block(object : PageDocument {
					override val pageCount get() = renderer.pageCount
					override fun render(index: Int, maxEdge: Int) = renderNativePage(renderer, index, maxEdge)
				})
			}
		}
	}

	private fun <T> openRenderer(pdf: File, block: (PageDocument) -> T): T {
		if (!pdf.isFile || !pdf.canRead()) {
			throw IOException("Cannot read PDF: $pdf")
		}
		return ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
			withDocument(descriptor, block)
		}
	}

    /**
     * SAF document revisions are verified against the version captured when Reader opened.
     * Providers without comparable metadata retain the legacy copied-backing path. A source
     * changing in-place while a page renders is never published as the previous revision.
     */
    private fun validateDocumentSource(uri: Uri, expectedSize: Long, expectedModified: Long) {
        if (expectedSize <= 0L || expectedModified <= 0L) {
            throw IOException("PDF provider cannot verify document revision")
        }
        val context = checkNotNull(PlatformRegistry.applicationContext) {
            "Application context is not initialized"
        }
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val current = context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0) || cursor.isNull(1)) null
            else cursor.getLong(0) to cursor.getLong(1)
        } ?: throw IOException("PDF document revision is unavailable")
        if (current.first != expectedSize || current.second != expectedModified) {
            throw IOException("PDF document changed while Reader was open")
        }
    }

    private fun <T> openRenderer(uri: Uri, block: (PageDocument) -> T): T {
        val context = checkNotNull(PlatformRegistry.applicationContext) {
            "Application context is not initialized"
        }
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Cannot reopen PDF document")
        return descriptor.use {
            withDocument(it, block)
        }
    }

	private inline fun <T> withRenderPermit(block: () -> T): T {
		renderPermits.acquire()
		return try {
			block()
		} finally {
			renderPermits.release()
		}
	}

	private inline fun <T> withTargetLock(target: File, block: () -> T): T =
		synchronized(renderLocks[target.absolutePath.hashCode().and(Int.MAX_VALUE) % renderLocks.size]) {
			block()
		}

	private fun getCachedFirstPage(outputDir: File): File? {
		val firstPage = File(outputDir, pageFileName(0))
		return withTargetLock(firstPage) {
			firstPage.takeIf { it.isUsableCacheFile() }
		}
	}

	private fun renderPage(
		renderer: PageDocument,
		pageIndex: Int,
		outputDir: File,
		outputFileName: String = pageFileName(pageIndex),
		maxRenderDimension: Int = MAX_RENDER_DIMENSION,
	): File {
		val outputFile = File(outputDir, outputFileName)
		if (outputFile.isUsableCacheFile()) {
			return outputFile
		}
		ensureOutputDir(outputDir)

		val tempFile = File(outputDir, outputFile.name + ".tmp")
		val bitmap = renderer.render(pageIndex, maxRenderDimension)
		try {
			tempFile.outputStream().buffered().use { output ->
				if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
					throw IOException("Cannot encode rendered PDF page $pageIndex")
				}
			}
		} finally { bitmap.recycle() }

		if (outputFile.exists() && !outputFile.delete()) {
			tempFile.delete()
			throw IOException("Cannot replace PDF cache page: $outputFile")
		}
		if (!tempFile.renameTo(outputFile)) {
			tempFile.copyTo(outputFile, overwrite = true)
			tempFile.delete()
		}
		pruneRenderedPages(outputFile)
		return outputFile
	}

	/** Enforce the rendered-page byte budget after each render; keep the current page.
	 * Recently accessed pages survive in LRU order while they fit, regardless of age.
	 * Only a single current page larger than the budget may require an overshoot.
	 */
	private fun pruneRenderedPages(current: File) = synchronized(pruneLock) {
		val root = current.parentFile?.parentFile ?: return@synchronized
		if (root.name != CACHE_DIR_NAME) return@synchronized
		val pages = root.listFiles().orEmpty().flatMap { dir ->
			if (!dir.isDirectory) emptyList() else dir.listFiles().orEmpty().filter { file ->
				file.isFile && file.name.startsWith("page_") && file.name.endsWith(".png")
			}
		}
		var bytes = pages.sumOf { it.length() }
		if (bytes <= PDF_CACHE_BUDGET_BYTES) return@synchronized
		for (page in pages.sortedBy { it.lastModified() }) {
			if (bytes <= PDF_CACHE_BUDGET_BYTES) break
			if (page == current) continue
			val size = page.length()
			if (page.delete()) bytes -= size
		}
	}

	internal fun renderNativePage(renderer: PdfRenderer, pageIndex: Int, maxRenderDimension: Int): Bitmap =
		renderer.openPage(pageIndex).use { page ->
			val maxPageSize = maxOf(page.width, page.height).coerceAtLeast(1)
			val scale = minOf(PDF_RENDER_SCALE, maxRenderDimension / maxPageSize.toFloat())
			val matrix = Matrix().apply { setScale(scale, scale) }
			val width = (page.width * scale).roundToInt().coerceAtLeast(1)
			val height = (page.height * scale).roundToInt().coerceAtLeast(1)
			val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
			try {
				bitmap.eraseColor(Color.WHITE)
				page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
				bitmap
			} catch (error: Throwable) { bitmap.recycle(); throw error }
		}

	private fun validateSourceIdentity(pdf: File, outputDir: File) {
		val expectedDir = cacheDirFor(pdf)
		val expectedPath = runCatching { expectedDir.canonicalPath }.getOrDefault(expectedDir.absolutePath)
		val actualPath = runCatching { outputDir.canonicalPath }.getOrDefault(outputDir.absolutePath)
		if (actualPath != expectedPath) {
			throw IOException("PDF source changed while page cache was active: $pdf")
		}
	}

	private fun ensureOutputDir(outputDir: File) {
		if (!outputDir.exists() && !outputDir.mkdirs()) {
			throw IOException("Cannot create PDF cache directory: $outputDir")
		}
	}

	private fun pageFileName(pageIndex: Int): String =
		"page_${(pageIndex + 1).toString().padStart(5, '0')}.png"

	private fun File.isUsableCacheFile(): Boolean = isFile && length() > 0L

	private fun cacheDirFor(pdf: File): File = File(pdfCacheRoot(), cacheKey(pdf))

    private fun pdfCacheRoot(): File {
        val context = checkNotNull(PlatformRegistry.applicationContext) {
            "Application context is not initialized"
        }
        return File(context.cacheDir, CACHE_DIR_NAME)
    }

	private fun cacheKey(pdf: File): String {
		val path = runCatching { pdf.canonicalPath }.getOrDefault(pdf.absolutePath)
		val identity = "$path\u0000${pdf.length()}\u0000${pdf.lastModified()}"
		return digestKey(identity)
    }

    private fun digestKey(identity: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
		return buildString(digest.size * 2) {
			for (byte in digest) {
				append(((byte.toInt() ushr 4) and 0xF).toString(16))
				append((byte.toInt() and 0xF).toString(16))
			}
		}
	}
}

