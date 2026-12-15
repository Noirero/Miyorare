package org.koitharu.kotatsu.local.library

import android.content.ContentResolver
import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.core.net.toFile
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.util.ext.toZipUri
import org.koitharu.kotatsu.local.data.input.EpubParser
import org.koitharu.kotatsu.local.data.input.LocalPdfCache
import org.koitharu.kotatsu.local.library.LocalTreeScanner.Node
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import org.koitharu.kotatsu.local.library.SmartLocalCoverDiagnostics.Event
import org.koitharu.kotatsu.local.library.SmartLocalCoverDiagnostics.Reason

/** Reuses archive/PDF/EPUB backends. Seekable copies are lazy cache artifacts, never user imports. */
@Singleton
open class LocalContentReader @Inject constructor(
    @ApplicationContext private val context: Context, private val documents: LocalDocuments,
    private val diagnostics: SmartLocalCoverDiagnostics = SmartLocalCoverDiagnostics(),
) {
    private val pdfMeasurement = ThreadLocal<CoverMeasurement?>()
    private val cacheMutex = Mutex()
    private val coverWork = LocalCoverWorkScheduler()
    // Returned archive URIs remain in Reader state. Pin them for this process so cache
    // maintenance cannot invalidate a still-open/previous chapter. Temporary cover users acquire
    // their own reference and release it as soon as extraction finishes.
    private val activeFiles = MaterializedCachePins()
    // Each Reader load attempt owns at most one pin per backing. Access under cacheMutex.
    private val readerLeases = ReaderBackingLeaseOwners()
    private val recentlyReleased = HashMap<String, Long>()
    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cleanupJob: Job? = null // Read/write while holding cacheMutex.
    private val metadataCache = android.util.LruCache<String, LocalMetadata>(32)
    private val cacheDir get() = File(context.cacheDir, "smart-local-content").also { it.mkdirs() }

    init {
        // A killed process has no live Reader owners. Reclaim old, unpinned backing on first
        // use instead of carrying the previous process's large SAF copies indefinitely.
        maintenanceScope.launch {
            cacheMutex.withLock { trimMaterializedCacheLocked(RETAINED_BACKING_BUDGET_BYTES) }
        }
    }

    open suspend fun materialize(root: Node, node: Node): File = withContext(Dispatchers.IO) {
        check(documents.contains(root, node)) { "Content outside selected root" }
        val uri = node.uri.toUri()
        if (uri.scheme == ContentResolver.SCHEME_FILE) return@withContext uri.toFile()
        cacheMutex.withLock {
            val key = MessageDigest.getInstance("SHA-256").digest("${node.key}:${node.modified}:${node.size}".toByteArray())
                .joinToString("") { "%02x".format(it) }
            val target = File(cacheDir, "$key.${LocalTreeScanner.extension(node.name)}")
            if (!target.isFile) {
                val temporary = File.createTempFile("content-", ".partial", cacheDir)
                try {
                    documents.input(node).also { pdfMeasurement.get()?.let { sourceOpened(it.plan, it.index) } }.use { input -> temporary.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                    } }
                    if (node.size > 0 && temporary.length() != node.size) throw IOException("Incomplete document: ${node.name}")
                    check(temporary.renameTo(target)) { "Cannot prepare local content" }
                } finally { temporary.delete() }
            }
            // Reader page cache identity includes backing-file mtime. Touch only an unpinned
            // artifact; reopening it for a cover must not invalidate an active Reader marker.
            if (!activeFiles.isPinned(target.name)) target.setLastModified(System.currentTimeMillis())
            activeFiles.acquire(target.name)
            recentlyReleased.remove(target.name)
            trimMaterializedCacheLocked()
            target
        }
    }

    private suspend fun releaseMaterialized(file: File) {
        if (file.parentFile != cacheDir) return
        cacheMutex.withLock {
            activeFiles.release(file.name)
            // A cover-only copy is temporary. A concurrent/retained Reader reference wins.
            if (!activeFiles.isPinned(file.name) && file.name !in recentlyReleased) file.delete()
            trimMaterializedCacheLocked()
        }
    }

    /**
     * Release an unpublished attempt or a chapter/preview removed from Reader state.
     * A different owner referencing the same backing retains its own pin.
     */
    suspend fun releaseReaderLease(token: Any) = withContext(Dispatchers.IO) {
        cacheMutex.withLock {
            val names = readerLeases.release(token)
            for (name in names) {
                activeFiles.release(name)
                // Give in-flight image requests time to finish even after the chapter snapshot
                // is removed. This does not mutate the backing mtime used by PDF cache identity.
                if (!activeFiles.isPinned(name)) recentlyReleased[name] = System.currentTimeMillis()
            }
            trimMaterializedCacheLocked()
            if (names.isNotEmpty()) scheduleRetainedCleanupLocked()
        }
    }

    private fun scheduleRetainedCleanupLocked() {
        cleanupJob?.cancel()
        cleanupJob = maintenanceScope.launch {
            delay(RELEASE_GRACE_MS)
            cacheMutex.withLock { trimMaterializedCacheLocked(RETAINED_BACKING_BUDGET_BYTES) }
        }
    }

    private suspend fun retainReaderLease(token: Any, file: File) {
        if (file.parentFile != cacheDir) return
        cacheMutex.withLock {
            if (!readerLeases.retain(token, file.name)) {
                // materialize() acquired again for the same owner; preserve the original pin.
                activeFiles.release(file.name)
            }
        }
    }

    private fun trimMaterializedCacheLocked(targetBytes: Long = MATERIALIZED_CACHE_MAX_BYTES) {
        val now = System.currentTimeMillis()
        recentlyReleased.entries.removeAll { now - it.value >= RELEASE_GRACE_MS }
        // Crash leftovers are never published backing URLs. Ignore recent partials that may
        // belong to another in-flight materialization, and remove only stale partial files.
        val staleBefore = System.currentTimeMillis() - STALE_PARTIAL_AGE_MS
        cacheDir.listFiles().orEmpty().filter {
            it.name.endsWith(".partial") && it.lastModified() < staleBefore
        }.forEach { it.delete() }
        var total = cacheDir.listFiles().orEmpty().sumOf { it.length() }
        for (old in cacheDir.listFiles().orEmpty().sortedBy { it.lastModified() }) {
            if (total <= targetBytes) break
            if (activeFiles.isPinned(old.name) || old.name in recentlyReleased) continue
            val size = old.length()
            if (old.delete()) total -= size
        }
    }

    suspend fun pages(root: Node, chapter: LocalChapter, original: MangaChapter): List<MangaPage> = withContext(Dispatchers.IO) {
        check(documents.exists(root, chapter.node)) { "Local chapter is unavailable" }
        if (chapter.node.directory) {
            chapter.pages.map { page ->
                check(documents.exists(root, page)) { "Local page is unavailable: ${page.name}" }
                MangaPage(id = page.key.longHashCode(), url = page.uri, preview = null, source = LocalMangaSource)
            }
        } else if (LocalTreeScanner.extension(chapter.node.name) == "epub") {
            listOf(MangaPage(id = chapter.id, url = chapter.url, preview = null, source = LocalMangaSource))
        } else {
            val extension = LocalTreeScanner.extension(chapter.node.name)
            // A seekable PDF descriptor is sufficient to enumerate pages. Page bitmaps are
            // rendered lazily by reopening that authorized document, not by copying its bytes.
            if (extension == "pdf" &&
                chapter.node.uri.toUri().scheme == ContentResolver.SCHEME_CONTENT) {
                val direct = try {
                    // Refresh metadata when opening Reader. Library scan snapshots may be stale.
                    val current = documents.stat(root, chapter.node)
                    documents.withReadDescriptor(root, current, { descriptor ->
                        LocalPdfCache.renderPagesFromDocument(
                            descriptor, current.uri,
                            "${current.key}:${current.size}:${current.modified}",
                            current.size, current.modified,
                        )
                    })
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
                if (!direct.isNullOrEmpty()) {
                    return@withContext direct.mapIndexed { index, file ->
                        MangaPage(id = "${original.id}:$index".longHashCode(), url = file.toUri().toString(),
                            preview = null, source = LocalMangaSource)
                    }
                }
            }
            // SAF providers with a seekable descriptor can expose indexed archive pages without
            // copying the whole file into app storage. Incompatible formats/providers use the
            // existing materialized backing path, including its Reader lease.
            if ((extension == "cbz" || extension == "zip") &&
                chapter.node.uri.toUri().scheme == ContentResolver.SCHEME_CONTENT) {
                val coroutine = currentCoroutineContext()
                val direct = try {
                    documents.withReadDescriptor(root, chapter.node, { descriptor ->
                        ParcelFileDescriptor.AutoCloseInputStream(
                            ParcelFileDescriptor.dup(descriptor.fileDescriptor)
                        ).use { input ->
                            val archive = IndexedArchiveCoverReader(input.channel) { coroutine.ensureActive() }
                            archive.readerPageNames(::isArchiveImage)
                                ?.sortedWith(LocalTreeScanner.NATURAL)
                                ?.map { SmartLocalArchivePageUri.create(chapter.node.uri, it, archive.archiveVersion) }
                        }
                    })
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
                if (!direct.isNullOrEmpty()) {
                    return@withContext direct.mapIndexed { index, url ->
                        MangaPage(id = "${original.id}:$index".longHashCode(), url = url,
                            preview = null, source = LocalMangaSource)
                    }
                }
            }
            val file = materialize(root, chapter.node)
            try {
                val urls = if (extension == "pdf") {
                    LocalPdfCache.renderPages(file).map { it.toUri().toString() }
                } else ZipFile(file).use { zip ->
                    zip.entries().asSequence().filter { !it.isDirectory && LocalTreeScanner.isImage(it.name) && safeEntry(it.name) }
                        .sortedWith(compareBy(LocalTreeScanner.NATURAL) { it.name })
                        .map { file.toZipUri(it.name).toString() }.toList()
                }
                check(urls.isNotEmpty()) { "No readable pages in ${chapter.node.name}" }
                val pages = urls.mapIndexed { i, url -> MangaPage(id = "${original.id}:$i".longHashCode(), url = url,
                    preview = null, source = LocalMangaSource) }
                val lease = currentCoroutineContext()[ReaderBackingLeaseContext]
                if (lease != null) retainReaderLease(lease.token, file)
                pages
            } catch (error: Throwable) {
                // No page URLs were published: release the backing even on cancellation.
                withContext(NonCancellable) { releaseMaterialized(file) }
                throw error
            }
        }
    }

    private suspend fun indexedArchiveMetadata(root: Node, node: Node): LocalMetadata? {
        if (node.uri.toUri().scheme != ContentResolver.SCHEME_CONTENT) return null
        val coroutine = currentCoroutineContext()
        return try {
            documents.withReadDescriptor(root, node, { descriptor ->
                ParcelFileDescriptor.AutoCloseInputStream(
                    ParcelFileDescriptor.dup(descriptor.fileDescriptor)
                ).use { input ->
                    val archive = IndexedArchiveCoverReader(input.channel) { coroutine.ensureActive() }
                    val metadata = archive.readerMetadata()
                    if (metadata == null) LocalMetadata()
                    else metadata.second.inputStream().use { source ->
                        if (metadata.first.equals("index.json", true)) LocalMetadata.readJson(source)
                        else LocalMetadata.readXml(source)
                    }
                }
            })
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            null // Unsupported provider/archive: preserve the existing seekable-copy fallback.
        }
    }

    /** Enrich only when a title is opened. Scanning thousands of archives never copies/opens each book. */
    internal suspend fun metadata(root: Node, chapter: LocalChapter): LocalMetadata = withContext(Dispatchers.IO) {
        val key = "${chapter.node.key}:${chapter.node.modified}:${chapter.node.size}"
        metadataCache.get(key)?.let { return@withContext it }
        val ext = LocalTreeScanner.extension(chapter.node.name)
        val metadata = when (ext) {
            "epub", "cbz", "zip" -> {
                val indexed = if (ext != "epub") indexedArchiveMetadata(root, chapter.node) else null
                if (indexed != null) indexed else {
                val file = materialize(root, chapter.node)
                try {
                    when (ext) {
                        "epub" -> EpubParser.parse(file).let { LocalMetadata(it.title, it.authors, it.description) }
                        else -> ZipFile(file).use { zip ->
                            val entry = zip.entries().asSequence().firstOrNull { !it.isDirectory && it.name.equals("index.json", true) }
                                ?: zip.entries().asSequence().firstOrNull { !it.isDirectory && it.name.equals("ComicInfo.xml", true) }
                            entry?.let { zip.getInputStream(it).use { input ->
                                if (it.name.equals("index.json", true)) LocalMetadata.readJson(input) else LocalMetadata.readXml(input)
                            } } ?: LocalMetadata()
                        }
                    }
                } finally {
                    withContext(NonCancellable) { releaseMaterialized(file) }
                }
                }
            }
            else -> LocalMetadata()
        }
        metadataCache.put(key, metadata)
        metadata
    }

    suspend fun epubHtml(root: Node, chapter: LocalChapter): String = withContext(Dispatchers.IO) {
        val file = materialize(root, chapter.node)
        try {
            val book = EpubParser.parse(file)
            check(book.spine.isNotEmpty()) { "EPUB has no readable content" }
            ZipFile(file).use { zip ->
                buildString {
                    append("<html><body>")
                    for (item in book.spine.filter { chapter.epubSection == null || it.href == chapter.epubSection }) {
                        currentCoroutineContext().ensureActive()
                        val entry = zip.getEntry(item.href) ?: throw IOException("Missing EPUB section: ${item.href}")
                        val html = zip.getInputStream(entry).use { it.readBytesLimited(16 * 1024 * 1024).toString(Charsets.UTF_8) }
                        val doc = Jsoup.parse(html)
                        doc.select("script, iframe, object").remove()
                        for (image in doc.select("img[src]")) {
                            val path = EpubParser.resolveHref(item.href.substringBeforeLast('/', ""), image.attr("src"))
                            if (safeEntry(path)) image.attr("src", "local-epub:$path") else image.remove()
                        }
                        val entries = book.toc.filter { it.href == item.href }
                        if (entries.isEmpty()) {
                            doc.body().prependChild(org.jsoup.nodes.Element("miyorare-section").attr("data-title", item.title))
                        } else for (section in entries.asReversed()) {
                            val marker = org.jsoup.nodes.Element("miyorare-section").attr("data-title", section.title)
                            val target = section.fragment?.let { fragment ->
                                val id = runCatching { java.net.URLDecoder.decode(fragment.replace("+", "%2B"), "UTF-8") }.getOrDefault(fragment)
                                doc.getElementById(id)
                            }
                            if (target != null) target.before(marker) else doc.body().prependChild(marker)
                        }
                        append(doc.body().html())
                        check(length <= 32 * 1024 * 1024) { "EPUB volume is too large" }
                    }
                    append("</body></html>")
                }
            }
        } finally { withContext(NonCancellable) { releaseMaterialized(file) } }
    }

    suspend fun epubImage(root: Node, chapter: LocalChapter, source: String): ByteArray? = withContext(Dispatchers.IO) {
        if (!source.startsWith("local-epub:")) return@withContext null
        val path = source.removePrefix("local-epub:")
        if (!safeEntry(path) || !LocalTreeScanner.isImage(path)) return@withContext null
        val file = materialize(root, chapter.node)
        try {
            ZipFile(file).use { zip ->
                zip.getEntry(path)?.let { entry -> zip.getInputStream(entry).use { it.readBytesLimited(32 * 1024 * 1024) } }
            }
        } finally { withContext(NonCancellable) { releaseMaterialized(file) } }
    }

    internal open suspend fun cover(
        plan: LocalCoverPlan, publish: suspend (GeneratedLocalCover) -> ByteArray,
    ): ByteArray? = withContext(Dispatchers.IO) {
        var selectedRoot: Node? = null
        for ((index, node) in plan.candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val extension = LocalTreeScanner.extension(node.name)
            val result = coverWork.source(extension) {
                // Resolve the authorized root only on a miss and inside the source limit.
                val root = selectedRoot ?: documents.root(plan.rootUri).also { selectedRoot = it }
                val generated = runCatchingCancellable {
                    // PDF descriptor/materialization entry points enforce containment themselves.
                    if (extension != "pdf") check(documents.contains(root, node)) { "Content outside selected root" }
                    val source = when (extension) {
                        "pdf" -> withContext(pdfMeasurement.asContextElement(CoverMeasurement(plan, index))) { pdfCover(root, node) }
                        "cbz", "zip", "epub" -> archiveCover(root, node, plan, index, extension == "epub")
                        else -> {
                            val coroutine = currentCoroutineContext()
                            documents.input(node).also { sourceOpened(plan, index) }.use {
                                it.readBytesLimited(BoundedArchiveCoverReader.MAX_CANDIDATE_BYTES) { coroutine.ensureActive() }
                            }
                        }
                    }
                    source?.let {
                        if (extension == "pdf") GeneratedLocalCover(it, index)
                        else coverWork.bitmap {
                            val started = System.nanoTime()
                            LocalCoverThumbnail.prepare(it, index).also { prepared ->
                                diagnostics.record(measurement(plan, index, Reason.IMAGE_PREPARE, System.nanoTime() - started,
                                    prepared?.bytes?.size?.toLong() ?: 0))
                            }
                        }
                    }
                }.getOrNull()
                // Retain source admission through publication; do not accumulate unbounded
                // completed images waiting for the cache file mutex. Publication errors propagate.
                generated?.let { publish(it) }
            }
            if (result != null) return@withContext result
        }
        null
    }

    internal suspend fun <T> withPdf(root: Node, node: Node, read: (ParcelFileDescriptor) -> T): T {
        val direct = try {
            documents.withReadDescriptor(root, node, { descriptor -> Result.success(read(descriptor)) })
        } catch (_: IllegalArgumentException) {
            null // A pipe cannot be used as a seekable PDF descriptor.
        }
        if (direct != null) return direct.getOrThrow()
        currentCoroutineContext().ensureActive()
        val file = materialize(root, node)
        try {
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use(read)
        } finally {
            withContext(NonCancellable) { releaseMaterialized(file) }
        }
    }

    private suspend fun pdfCover(root: Node, node: Node): ByteArray? {
        val direct = try {
            documents.withReadDescriptor(root, node, ::renderPdfCover, onOpened = { elapsed ->
                pdfStage("PDF_DESCRIPTOR_OPEN", elapsed)
                pdfMeasurement.get()?.let { sourceOpened(it.plan, it.index) }
            })
        } catch (_: IOException) { null
        } catch (_: IllegalArgumentException) { null
        } catch (_: UnsupportedOperationException) { null
        } catch (_: SecurityException) { null }
        currentCoroutineContext().ensureActive()
        if (direct != null) return direct
        val file = materialize(root, node)
        try { return renderPdfCover(file) }
        finally { withContext(NonCancellable) { releaseMaterialized(file) } }
    }

    private suspend fun archiveCover(root: Node, node: Node, plan: LocalCoverPlan, index: Int, epub: Boolean): ByteArray? {
        val coroutine = currentCoroutineContext()
        val started = System.nanoTime()
        // A non-null pair means the bounded index was valid, even when no usable cover exists.
        // Do not reopen/traverse a valid archive merely because its selection window is empty.
        val direct = try {
            documents.withReadDescriptor(root, node, { descriptor ->
                readIndexedArchiveCover(descriptor, epub) { coroutine.ensureActive() }
            }, onOpened = { sourceOpened(plan, index) })
        } catch (_: IOException) { null
        } catch (_: IllegalArgumentException) { null
        } catch (_: UnsupportedOperationException) { null
        } catch (_: SecurityException) { null }
        coroutine.ensureActive()
        if (direct != null) {
            diagnostics.record(measurement(plan, index, Reason.ARCHIVE_INDEXED, System.nanoTime() - started,
                direct.first?.size?.toLong() ?: 0).copy(sourceBytes = direct.second))
            return direct.first
        }
        diagnostics.record(measurement(plan, index, Reason.ARCHIVE_FALLBACK).copy(sourceOpened = false))
        val streamStarted = System.nanoTime()
        var sourceBytes = 0L
        return documents.input(node).also { sourceOpened(plan, index) }.use { source ->
            val counted = object : FilterInputStream(source) {
                override fun read(): Int = source.read().also { if (it >= 0) sourceBytes++ }
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                    source.read(bytes, offset, length).also { if (it > 0) sourceBytes += it }
            }
            try {
                BoundedArchiveCoverReader.read(counted, ::isArchiveImage, ::isPreferredArchiveCover, ::isValidCover,
                    checkActive = { coroutine.ensureActive() })
            } finally {
                diagnostics.record(measurement(plan, index, Reason.ARCHIVE_STREAMING, System.nanoTime() - streamStarted)
                    .copy(sourceBytes = sourceBytes))
            }
        }
    }

    // A duplicate is owned by this callback's input/channel; the authorized original stays in
    // LocalDocuments' use scope. No provider path, proc-fd alias or whole-source copy is used.
    protected open fun readIndexedArchiveCover(descriptor: ParcelFileDescriptor, epub: Boolean, checkActive: () -> Unit): Pair<ByteArray?, Long> =
        ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor.fileDescriptor)).use { input ->
            val archive = IndexedArchiveCoverReader(input.channel, checkActive)
            val opf = if (epub) archive.metadata("META-INF/container.xml")?.let(EpubCoverPath::opf) else null
            val explicitCover = opf?.let { path -> archive.metadata(path)?.let { EpubCoverPath.cover(path, it) } }
            archive.readCover(::isArchiveImage, ::isPreferredArchiveCover, ::isValidCover, explicitCover) to archive.bytesRead
        }

    private fun isArchiveImage(path: String) = safeEntry(path) && LocalTreeScanner.isImage(path)
    private fun isPreferredArchiveCover(path: String): Boolean {
        val name = path.substringAfterLast('/')
        return LocalTreeScanner.isSidecar(name) || name.contains("cover", ignoreCase = true)
    }
    private fun isValidCover(candidate: ByteArray): Boolean {
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(candidate, 0, candidate.size, options)
        return options.outWidth > 0 && options.outHeight > 0
    }

    // Kept separate from materialization so lifecycle tests can count real renderer calls.
    protected open fun renderPdfCover(file: File): ByteArray? = LocalPdfCache.renderCoverThumbnail(file, ::pdfStage)
    protected open fun renderPdfCover(descriptor: ParcelFileDescriptor): ByteArray? = LocalPdfCache.renderCoverThumbnail(descriptor, ::pdfStage)

    private data class CoverMeasurement(val plan: LocalCoverPlan, val index: Int)

    private fun sourceOpened(plan: LocalCoverPlan, index: Int) = diagnostics.record(measurement(plan, index, Reason.SOURCE_OPEN))

    private fun pdfStage(stage: String, elapsed: Long) {
        val current = pdfMeasurement.get() ?: return
        diagnostics.record(measurement(current.plan, current.index, Reason.valueOf(stage), elapsed))
    }

    private fun measurement(plan: LocalCoverPlan, index: Int, reason: Reason, elapsed: Long = 0, bytes: Long = 0): Event {
        val node = plan.candidates[index]
        val kind = when (LocalTreeScanner.extension(node.name)) {
            "pdf" -> "PDF"
            "epub" -> "EPUB"
            "cbz", "zip" -> "ARCHIVE"
            else -> if (LocalTreeScanner.isSidecar(node.name)) "SIDECAR" else "IMAGE"
        }
        return Event(reason, plan.diagnosticKey, kind, index,
            entryBytes = bytes, elapsedNanos = elapsed, sourceOpened = true)
    }

    private fun safeEntry(path: String) = path.isNotBlank() && !path.startsWith('/') && '\\' !in path &&
        path.split('/').none { it == ".." } && ':' !in path

    private companion object {
        const val MATERIALIZED_CACHE_MAX_BYTES = 512L * 1024 * 1024
        const val RETAINED_BACKING_BUDGET_BYTES = 96L * 1024 * 1024
        const val STALE_PARTIAL_AGE_MS = 60L * 60 * 1000
        const val RELEASE_GRACE_MS = 60L * 1000
    }
}

