package org.koitharu.kotatsu.local.data.output

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Closeable
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.prefs.DownloadFormat
import org.koitharu.kotatsu.core.util.ext.sanitizeContainerFileName
import org.koitharu.kotatsu.core.util.ext.toBoundedContainerFileName
import org.koitharu.kotatsu.core.util.ext.toFileNameSafe
import org.koitharu.kotatsu.core.util.ext.truncateToUtf8ByteBudget
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import org.koitharu.kotatsu.sources.compat.EhentaiLegacyDownloadResolver
import org.koitharu.kotatsu.sources.compat.ExhentaiChapterFileName
import org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership
import org.koitharu.kotatsu.sources.compat.ExhentaiTitlePolicy
import org.koitharu.kotatsu.sources.compat.VerifiedSourceAliases
import org.koitharu.kotatsu.tsuki.model.TsukiMangaSource
import java.io.File
import java.util.Locale

sealed class LocalMangaOutput(
	val rootFile: File,
) : Closeable {

	internal open val committedFile: File? get() = rootFile.takeIf(File::exists)

	abstract suspend fun mergeWithExisting()

	abstract suspend fun addCover(file: File, type: MimeType?)

	abstract suspend fun addPage(chapter: IndexedValue<MangaChapter>, file: File, pageNumber: Int, type: MimeType?)

	abstract suspend fun flushChapter(chapter: MangaChapter): Boolean

	open suspend fun discardChapter(chapter: MangaChapter) = Unit

	abstract suspend fun finish()

	abstract suspend fun cleanup()

	protected suspend fun replaceRootFile(temp: File) = withContext(Dispatchers.IO) {
		replaceRootFileBlocking(temp)
	}

	/**
	 * Commit a fully written replacement without deleting the previous archive first.
	 *
	 * Some external-storage providers reject rename even inside one directory. The previous helper
	 * deleted [rootFile] when creating a backup failed, which could turn a recoverable finalize error
	 * into data loss. Preserve the old root until it is safely backed up, then fall back to copy for
	 * the new temp file and restore the backup on every failed commit.
	 */
	protected fun replaceRootFileBlocking(temp: File) {
		commitRootReplacement(rootFile, temp)
	}

	companion object {

		const val ENTRY_NAME_INDEX = "index.json"
		const val SOURCE_DIR_MARKER = ".miyorare-source"
		const val DOWNLOADS_DIR_NAME = "downloads"
		const val NOVEL_DIR_NAME = "00.Novel"
		const val SUFFIX_TMP = ".tmp"
		const val MAX_CONTAINER_NAME_BYTES = org.koitharu.kotatsu.core.util.ext.MAX_CONTAINER_NAME_BYTES

		/** Filesystem limit for a single path component, in UTF-8 bytes. */
		const val MAX_FILE_NAME_BYTES = 255
		private val mutex = Mutex()

		suspend fun getOrCreate(
			root: File,
			manga: Manga,
			format: DownloadFormat,
			checkTarget: suspend (File) -> Boolean = { true },
		): LocalMangaOutput = withContext(Dispatchers.IO) {
			val targetFormat = if (format == DownloadFormat.AUTOMATIC) {
				DownloadFormat.MULTIPLE_CBZ
			} else {
				format
			}
			val isNovel = manga.source.isNovelSource
			val downloadsRoot = File(root, DOWNLOADS_DIR_NAME)
			val contentRoot = if (isNovel) File(downloadsRoot, NOVEL_DIR_NAME) else downloadsRoot
			val sourceRoot = getSourceDirectory(contentRoot, manga)

			getImpl(sourceRoot, manga, onlyIfExists = true, format = targetFormat, prepareForDownload = true, checkTarget = checkTarget)
				?: findLegacy(root, manga, targetFormat, prepareForDownload = true, checkTarget = checkTarget)
				?: run {
					if (!sourceRoot.exists()) check(checkTarget(sourceRoot))
					check(sourceRoot.exists() || sourceRoot.mkdirs()) {
						"Cannot create source directory $sourceRoot"
					}
					if (sourceRoot != contentRoot) {
						val marker = File(sourceRoot, SOURCE_DIR_MARKER)
						if (!marker.exists()) {
							check(checkTarget(marker))
							marker.createNewFile()
						}
					}
					checkNotNull(getImpl(sourceRoot, manga, onlyIfExists = false, format = targetFormat, prepareForDownload = true, checkTarget = checkTarget))
				}
		}

		internal suspend fun createExhentaiArchive(
			root: File,
			manga: Manga,
			format: DownloadFormat,
			appendGalleryId: Boolean,
			receipt: ExhentaiChapterOwnership.Receipt? = null,
		): LocalMangaOutput = withContext(Dispatchers.IO) {
			require(EhentaiSourceFamily.isOfficialSource(manga.source.name))
			require(manga.chapters?.size == 1) { "ExHentai must expose exactly one gallery chapter" }
			val galleryId = EhentaiSourceFamily.galleryId(manga.publicUrl, manga.url)?.takeIf { it > 0L }
			val single = format == DownloadFormat.SINGLE_CBZ
			val chapterName = when {
				single -> null
				appendGalleryId -> ExhentaiChapterFileName.withGalleryId(checkNotNull(galleryId) {
					"Cannot verify the ExHentai gallery ID for the requested filename"
				})
				else -> ExhentaiChapterFileName.PLAIN
			}
			val downloads = File(root, DOWNLOADS_DIR_NAME)
			val source = getSourceDirectory(downloads, manga)
			val canonicalRoot = root.canonicalFile
			check(downloads.canonicalFile.parentFile == canonicalRoot &&
				source.canonicalFile.toPath().startsWith(downloads.canonicalFile.toPath())) {
				"ExHentai download directory is outside the selected storage"
			}
			check(source.isDirectory || source.mkdirs() || source.isDirectory) { "Cannot create source directory $source" }
			if (source != downloads) File(source, SOURCE_DIR_MARKER).createNewFile()
			val reservation = ExhentaiNewArchive.reserve(
				source, manga.title.toReadableFileName(), chapterName, appendGalleryId && !single,
			)
			try {
				val archiveComment = galleryId?.let {
					if (receipt != null) ExhentaiChapterOwnership.scopedComment(it, receipt, single)
					else if (!single) ExhentaiChapterOwnership.comment(it) else null
				}
				if (single) LocalMangaZipOutput(reservation, manga, archiveComment)
				else LocalMangaDirOutput(reservation, manga, archiveComment)
			} catch (e: Exception) {
				reservation.close()
				throw e
			}
		}

		suspend fun get(
			root: File,
			manga: Manga,
			checkTarget: suspend (File) -> Boolean = { true },
		): LocalMangaOutput? = withContext(Dispatchers.IO) {
			val isNovel = manga.source.isNovelSource
			val downloadsRoot = File(root, DOWNLOADS_DIR_NAME)
			val contentRoot = if (isNovel) File(downloadsRoot, NOVEL_DIR_NAME) else downloadsRoot
			val sourceRoot = getSourceDirectory(contentRoot, manga)
			getImpl(
				sourceRoot,
				manga,
				onlyIfExists = true,
				format = DownloadFormat.AUTOMATIC,
				prepareForDownload = false,
				checkTarget = checkTarget,
			) ?: findLegacy(root, manga, DownloadFormat.AUTOMATIC, prepareForDownload = false, checkTarget = checkTarget)
		}

		/** Bounded title candidates. Suffixed paths are recovery-only, never legacy identity. */
		internal fun exhentaiReadCandidates(
			root: File,
			manga: Manga,
			recoverSuffixes: Boolean = false,
			preferFullTitle: Boolean = false,
			scanIndex: MaintenanceDirectoryIndex? = null,
		): List<File> {
			val rootPath = root.canonicalFile.toPath()
			val downloads = File(root, DOWNLOADS_DIR_NAME)
			val source = getSourceDirectory(downloads, manga)
			val names = setOf(
				manga.title.toReadableFileName(), manga.title.toLegacyReadableFileName(),
				ExhentaiTitlePolicy.legacyFolderTitle(manga.title).toReadableFileName(),
				ExhentaiTitlePolicy.legacyFolderTitle(manga.title).toLegacyReadableFileName(),
			)
			val parents = linkedSetOf(source).apply {
				// Details/Reader may have the persisted source key but no live Tsuki directory metadata.
				// A pre-receipt archive then has no verified index hint to recover its physical path.
				if (EhentaiSourceFamily.isOfficialSource(manga.source.name)) {
					add(File(downloads, externalSourceDirectoryName("ExHentai", "other").toReadableFileName()))
				}
				addAll(legacySourceDirectories(root, manga))
			}
			val safeParents = parents.filter { it.canonicalFile.toPath().startsWith(rootPath) }
			val candidates = if (preferFullTitle && !recoverSuffixes) {
				names.flatMap { name -> safeParents.flatMap { parent -> listOf(File(parent, name), File(parent, "$name.cbz")) } }
			} else safeParents.flatMap { parent ->
				if (recoverSuffixes && scanIndex != null) {
					scanIndex.numberedCopies(parent, names, ExhentaiNewArchive.MAX_CANDIDATES)
				} else if (recoverSuffixes) {
					parent.listFiles { child ->
						val stem = child.name.removeSuffix(".cbz")
						val base = stem.substringBeforeLast('_', "")
						val suffix = stem.substringAfterLast('_').toIntOrNull()
						base in names && suffix != null && suffix in 1 until ExhentaiNewArchive.MAX_CANDIDATES &&
							stem == "${base}_$suffix"
					}.orEmpty().toList()
				} else names.flatMap { name -> listOf(File(parent, name), File(parent, "$name.cbz")) }
			}
			// Legacy candidates keep their full pre-bound name, which can exceed the
		// 255-byte filesystem component limit for very long titles. Such a name
		// cannot exist on disk, and canonicalizing it throws "File name too long"
		// on Android instead of simply missing. Only existing candidates (whose
		// components necessarily fit) may be canonicalized.
			return candidates.filter { it.exists() }.filter { file ->
				val canonical = file.canonicalFile
				canonical.parentFile == file.parentFile?.canonicalFile && canonical.toPath() != rootPath &&
					canonical.toPath().startsWith(rootPath)
			}.distinctBy { it.canonicalFile }
		}

		/** A pre-upgrade name is a read candidate, never a write/delete target or ownership proof. */
		internal suspend fun findLegacyExhentaiTitle(root: File, manga: Manga): LocalMangaOutput? {
			if (!EhentaiSourceFamily.isOfficialSource(manga.source.name)) return null
			val legacyTitle = ExhentaiTitlePolicy.legacyFolderTitle(manga.title)
			if (legacyTitle.toReadableFileName() == manga.title.toReadableFileName()) return null
			return withContext(Dispatchers.IO) {
				val rootPath = root.canonicalFile.toPath()
				val sourceRoot = getSourceDirectory(File(root, DOWNLOADS_DIR_NAME), manga)
				val candidates = linkedSetOf(sourceRoot).apply { addAll(legacySourceDirectories(root, manga)) }
				for (candidate in candidates) {
					val candidatePath = candidate.canonicalFile.toPath()
					if (!candidatePath.startsWith(rootPath)) continue
					val output = getImpl(
						candidate, manga, onlyIfExists = true, format = DownloadFormat.AUTOMATIC,
						prepareForDownload = false, lookupTitle = legacyTitle, recoverReplacement = false,
					) ?: continue
					if (output.rootFile.canonicalFile.toPath().parent == candidatePath) return@withContext output
					output.close()
				}
				null
			}
		}

		private suspend fun findLegacy(
			root: File,
			manga: Manga,
			format: DownloadFormat,
			prepareForDownload: Boolean,
			checkTarget: suspend (File) -> Boolean = { true },
		): LocalMangaOutput? {
			val candidates = legacySourceDirectories(root, manga)

			for (candidate in candidates) {
				getImpl(
					candidate,
					manga,
					onlyIfExists = true,
					format = format,
					prepareForDownload = prepareForDownload,
					checkTarget = checkTarget,
				)?.let { return it }
			}
			return null
		}

		private fun legacySourceDirectories(root: File, manga: Manga): Set<File> {
			val isNovel = manga.source.isNovelSource
			val downloadsRoot = File(root, DOWNLOADS_DIR_NAME)
			val contentRoot = if (isNovel) File(downloadsRoot, NOVEL_DIR_NAME) else downloadsRoot
			val legacyContentRoot = if (isNovel) File(root, NOVEL_DIR_NAME) else root
			val candidates = LinkedHashSet<File>()

			// v0.9.500091-style source folder beneath the current downloads root, without a
			// language suffix. Existing files stay where they are and remain writable.
			candidates += getLegacySourceDirectories(contentRoot, manga)
			getPreviousLanguageSourceDirectory(contentRoot, manga)?.let(candidates::add)

			// Layouts used before the dedicated `downloads` root was introduced. Try both the
			// language-aware name and the original source-only name.
			candidates += getSourceDirectory(legacyContentRoot, manga)
			candidates += getLegacySourceDirectories(legacyContentRoot, manga)
			getPreviousLanguageSourceDirectory(legacyContentRoot, manga)?.let(candidates::add)
			candidates += legacyContentRoot
			if (legacyContentRoot != root) candidates += root

			return candidates
		}

		/** Candidate paths only, never identity proof. No output is opened, recovered, or modified. */
		internal fun chapterDirectories(root: File, manga: Manga, owner: File?): Set<File> {
			val current = getSourceDirectory(File(root, DOWNLOADS_DIR_NAME), manga)
			val names = setOf(manga.title.toReadableFileName(), manga.title.toLegacyReadableFileName())
			val parents = linkedSetOf(current).apply { addAll(legacySourceDirectories(root, manga)) }
			// A cold source can lack the display name used to create its source directory.
			if (owner != null && owner.toPath().startsWith(root.toPath()) &&
				names.any { owner.name == it || owner.name == "${it}_1" }) owner.parentFile?.let(parents::add)
			return buildSet {
				for (parent in parents) {
					for (name in names) {
						add(File(parent, name))
						add(File(parent, "${name}_1"))
					}
				}
			}
		}

		internal fun maintenanceCandidates(root: File, manga: Manga, index: MaintenanceDirectoryIndex): List<File> {
			val downloads = File(root, DOWNLOADS_DIR_NAME)
			val current = getSourceDirectory(if (manga.source.isNovelSource) File(downloads, NOVEL_DIR_NAME) else downloads, manga)
			val parents = linkedSetOf(current).apply { addAll(legacySourceDirectories(root, manga)) }
			val bases = setOf(manga.title.toReadableFileName(), manga.title.toLegacyReadableFileName(), manga.title.toFileNameSafe())
			return parents.flatMap { index.find(it, bases) }.distinctBy { it.canonicalPath }
		}

		/** Shallow discovery only. Keep the active destination and the legacy language buckets. */
		internal fun presenceCandidates(root: File, manga: Manga, index: MaintenanceDirectoryIndex): List<File> {
			if (!EhentaiSourceFamily.supportsTitleMatchedDownloads(manga.source.name)) {
				return maintenanceCandidates(root, manga, index)
			}
			val titles = EhentaiLegacyDownloadResolver.titleKeys(manga.title)
			val sources = EhentaiSourceFamily.legacySourceDirectoryNames + "ExHentai (OTHER)"
			val downloads = File(root, DOWNLOADS_DIR_NAME)
			val parents = linkedSetOf(getSourceDirectory(downloads, manga), downloads)
			for (folder in listOf(downloads, root)) {
				parents.addAll(index.sourceDirectories(folder, sources))
			}
			return parents.flatMap { index.find(it, titles, EhentaiLegacyDownloadResolver::normalizedTitle) }.distinct()
		}

		/**
		 * Container paths a new or resumed download for [manga] may occupy under [root],
		 * including suffixed copies in the current source directory. This is only a
		 * protection hint for maintenance: paths are not opened, created, or treated
		 * as identity proof, and a container that does not exist yet is included so
		 * staging beside a first download can be recognised as active.
		 */
		internal fun expectedDownloadContainerPaths(root: File, manga: Manga): List<File> {
			val downloads = File(root, DOWNLOADS_DIR_NAME)
			val current = getSourceDirectory(if (manga.source.isNovelSource) File(downloads, NOVEL_DIR_NAME) else downloads, manga)
			val parents = linkedSetOf(current).apply { addAll(legacySourceDirectories(root, manga)) }
			val bases = setOf(manga.title.toReadableFileName(), manga.title.toLegacyReadableFileName(), manga.title.toFileNameSafe())
			return parents.flatMapIndexed { parentIndex, parent ->
				val maxSuffix = if (parentIndex == 0) 127 else 0
				bases.flatMap { base ->
					(0..maxSuffix).flatMap { suffix ->
						val name = if (suffix == 0) base else base + "_" + suffix
						// Names over the 255-byte component limit cannot exist and
						// canonicalizing them throws on Android; the bounded base
						// variants always fit and keep first-download protection.
						listOf(name, "$name.cbz", "$name.epub")
							.filter { it.toByteArray(Charsets.UTF_8).size <= MAX_FILE_NAME_BYTES }
							.map { File(parent, it) }
					}
				}
			}.distinctBy { it.canonicalPath }
		}

		/**
		 * Returns a readable source directory, e.g. `Doujindesu (ID)` or `BatCave (EN)`.
		 * Mihon/Keiyoushi and Tsuki/Usagi both use this layout for new downloads. Verified aliases use
		 * one canonical display name only after their provider identity has matched the explicit alias
		 * registry; display names are never used as identity evidence. Legacy Tsuki downloads written
		 * directly under `downloads/` remain discoverable through [findLegacy].
		 */
		fun getSourceDirectory(root: File, manga: Manga): File {
			val source = manga.source.unwrap()
			val (displayName, language) = when (source) {
				is MihonMangaSource -> {
					val alias = VerifiedSourceAliases.findByCatalogueId(source.sourceId)
					(alias?.canonicalDisplayName ?: source.displayName) to (alias?.language ?: source.language)
				}
				is TsukiMangaSource -> {
					val alias = VerifiedSourceAliases.findByStoredName(source.name)
					(alias?.canonicalDisplayName ?: source.displayName) to (alias?.language ?: source.language)
				}
				else -> return root
			}
			return File(root, externalSourceDirectoryName(displayName, language).toReadableFileName())
		}

		internal fun stableSourceLanguageCode(language: String): String = language
			.trim()
			.replace('_', '-')
			.uppercase(Locale.ROOT)
			.ifEmpty { "OTHER" }

		internal fun externalSourceDirectoryName(displayName: String, language: String): String {
			return "${mihonSourceBaseName(displayName, language)} (${stableSourceLanguageCode(language)})"
		}

		internal fun mihonSourceDirectoryName(displayName: String, language: String): String =
			externalSourceDirectoryName(displayName, language)

		internal fun mihonSourceBaseName(displayName: String, language: String): String {
			val rawLanguage = language.trim()
			if (rawLanguage.isEmpty()) return displayName.trim()
			val escaped = rawLanguage.split('-', '_').joinToString("[-_]") { Regex.escape(it) }
			val suffix = Regex("(?:[_\\s]+$escaped|\\s*\\($escaped\\))[_\\s]*$", RegexOption.IGNORE_CASE)
			return displayName.replace(suffix, "").trim(' ', '_').ifEmpty { displayName.trim() }
		}

		private fun getLegacySourceDirectories(root: File, manga: Manga): List<File> {
			val source = manga.source.unwrap() as? MihonMangaSource ?: return listOf(root)
			val rawName = source.displayName.toLegacyReadableFileName()
			val baseName = mihonSourceBaseName(source.displayName, source.language).toLegacyReadableFileName()
			return linkedSetOf(rawName, baseName).map { File(root, it) }
		}

		private fun getPreviousLanguageSourceDirectory(root: File, manga: Manga): File? {
			val source = manga.source.unwrap() as? MihonMangaSource ?: return null
			val language = source.language.trim().uppercase(Locale.ROOT)
			val displayName = source.displayName
				.replace(Regex("[_\\s]+${Regex.escape(language)}[_\\s]*$", RegexOption.IGNORE_CASE), "")
				.trim(' ', '_')
			val name = if (language.isNotEmpty()) "$displayName ($language)" else displayName
			return File(root, name.toLegacyReadableFileName())
		}

		private suspend fun getImpl(
			root: File,
			manga: Manga,
			onlyIfExists: Boolean,
			format: DownloadFormat,
			prepareForDownload: Boolean,
			lookupTitle: String = manga.title,
			recoverReplacement: Boolean = true,
			checkTarget: suspend (File) -> Boolean = { true },
		): LocalMangaOutput? {
			mutex.withLock {
				// New downloads use the bounded, non-hidden name. Containers written before the
				// bound existed keep their full (possibly dot-prefixed) name and stay readable:
				// they are looked up, never created. Same-title folders are still shared.
				val baseNames = linkedSetOf(lookupTitle.toReadableFileName(), lookupTitle.toLegacyReadableFileName())
				for (baseName in baseNames) {
					getImplForBaseName(root, manga, baseName, onlyIfExists = true, format, prepareForDownload, recoverReplacement, checkTarget)
						?.let { return it }
				}
				if (onlyIfExists) return null
				return getImplForBaseName(
					root, manga, baseNames.first(), onlyIfExists = false, format, prepareForDownload, recoverReplacement, checkTarget,
				)
			}
		}

		private suspend fun getImplForBaseName(
			root: File,
			manga: Manga,
			baseName: String,
			onlyIfExists: Boolean,
			format: DownloadFormat,
			prepareForDownload: Boolean,
			recoverReplacement: Boolean,
			checkTarget: suspend (File) -> Boolean,
		): LocalMangaOutput? {
			var i = 0
			val isNovel = manga.source.isNovelSource
			while (true) {
				val fileName = if (i == 0) baseName else baseName + "_$i"
				val dir = File(root, fileName)
				val zip = File(root, "$fileName.cbz")
				val epub = File(root, "$fileName.epub")
				i++
				// Skip the whole occupied name before opening, adopting or recovering any sibling.
				if (dir.isDirectory && !checkTarget(dir)) continue
				if (isNovel && epub.isFile && !checkTarget(epub)) continue
				val hasZip = zip.isFile || File(zip.path + ".bak" + SUFFIX_TMP).exists()
				if (hasZip && !checkTarget(zip)) continue
				if (!onlyIfExists) {
					if (!dir.isDirectory && (isNovel || format == DownloadFormat.MULTIPLE_CBZ)) check(checkTarget(dir))
					if (!hasZip && format == DownloadFormat.SINGLE_CBZ) check(checkTarget(zip))
				}
				if (recoverReplacement) recoverInterruptedRootReplacement(zip)
				if (isNovel) {
					return when {
						dir.isDirectory -> {
							if (canWriteTo(dir, manga) || canAdoptDirectory(dir)) {
								LocalNovelDirOutput(dir, manga)
							} else {
								continue
							}
						}

						epub.isFile -> if (canWriteTo(epub, manga)) {
							LocalNovelEpubOutput(epub, manga)
						} else {
							continue
						}

						onlyIfExists -> null
						else -> LocalNovelDirOutput(dir, manga)
					}
				}
				return when {
					dir.isDirectory -> {
						if (canWriteTo(dir, manga) || canAdoptDirectory(dir)) {
							LocalMangaDirOutput(dir, manga, prepareForDownload)
						} else {
							continue
						}
					}

					zip.isFile -> if (canWriteTo(zip, manga)) {
						LocalMangaZipOutput(zip, manga)
					} else {
						continue
					}

					!onlyIfExists -> when (format) {
						DownloadFormat.AUTOMATIC -> null
						DownloadFormat.SINGLE_CBZ -> LocalMangaZipOutput(zip, manga)
						DownloadFormat.MULTIPLE_CBZ -> LocalMangaDirOutput(dir, manga, prepareForDownload)
					}

					else -> null
				}
			}
		}

		internal fun String.toReadableFileName(): String = toBoundedContainerFileName()

		/** Pre-bound name form, used only to find containers written by older versions. */
		internal fun String.toLegacyReadableFileName(): String =
			sanitizeContainerFileName(stripLeadingDots = false)

		internal fun truncateToByteBudget(name: String, maxBytes: Int = MAX_CONTAINER_NAME_BYTES): String =
			name.truncateToUtf8ByteBudget(maxBytes)

		private fun canAdoptDirectory(dir: File): Boolean {
			return !File(dir, ENTRY_NAME_INDEX).exists()
		}

		private suspend fun canWriteTo(file: File, manga: Manga): Boolean {
			val info = runCatchingCancellable {
				LocalMangaParser(file).getMangaInfo()
			}.onFailure {
				it.printStackTraceDebug()
			}.getOrNull() ?: return false
			return info.id == manga.id
		}
	}
}

internal interface RootFileCommitOps {
	fun exists(file: File): Boolean
	fun isFile(file: File): Boolean
	fun length(file: File): Long
	fun delete(file: File): Boolean
	fun rename(source: File, target: File): Boolean
	fun copy(source: File, target: File)
}

internal object RealRootFileCommitOps : RootFileCommitOps {
	override fun exists(file: File): Boolean = file.exists()
	override fun isFile(file: File): Boolean = file.isFile
	override fun length(file: File): Long = file.length()
	override fun delete(file: File): Boolean = file.delete()
	override fun rename(source: File, target: File): Boolean = source.renameTo(target)
	override fun copy(source: File, target: File) {
		source.copyTo(target, overwrite = true)
	}
}

/**
 * Commit a replacement while preserving either the previous root or an orphaned backup until the
 * replacement is fully verified. An existing backup may be the only durable copy after process death,
 * so it must never be deleted merely because a retry has started.
 */
internal fun commitRootReplacement(
	rootFile: File,
	temp: File,
	ops: RootFileCommitOps = RealRootFileCommitOps,
) {
	check(ops.exists(temp)) { "Replacement file does not exist: $temp" }
	val backup = File(rootFile.path + ".bak" + LocalMangaOutput.SUFFIX_TMP)
	val hadRoot = ops.exists(rootFile)
	var hasBackup = ops.exists(backup)

	if (hadRoot) {
		// Root is authoritative whenever both files exist. A leftover backup can only be stale
		// (for example backup cleanup failed after a prior successful commit). Never use that stale
		// copy as rollback for a new rewrite.
		if (hasBackup) {
			check(ops.delete(backup) || !ops.exists(backup)) {
				"Cannot clear stale backup $backup before replacing $rootFile"
			}
			hasBackup = false
		}
		hasBackup = ops.rename(rootFile, backup)
		if (!hasBackup) {
			error("Cannot back up existing file $rootFile")
		}
	}

	var committed = false
	try {
		if (!ops.rename(temp, rootFile)) {
			ops.copy(temp, rootFile)
			check(ops.isFile(rootFile) && ops.length(rootFile) == ops.length(temp)) {
				"Replacement copy was incomplete: $rootFile"
			}
			check(ops.delete(temp) || !ops.exists(temp)) { "Cannot remove replacement temp file $temp" }
		}
		check(ops.exists(rootFile)) { "Replacement file was not committed: $rootFile" }
		committed = true
	} finally {
		if (committed) {
			if (hasBackup) {
				ops.delete(backup)
			}
		} else {
			ops.delete(rootFile)
			if (hasBackup && ops.exists(backup)) {
				if (!ops.rename(backup, rootFile)) {
					ops.copy(backup, rootFile)
					check(ops.isFile(rootFile) && ops.length(rootFile) == ops.length(backup)) {
						"Backup restore copy was incomplete: $rootFile"
					}
					ops.delete(backup)
				}
				check(ops.exists(rootFile)) { "Cannot restore backup $backup to $rootFile" }
			}
		}
	}
}

/**
 * Recover the narrow crash window after the old root was moved to the durable backup but before the
 * replacement was committed. This runs on normal Local lookup so an upgrade/restart does not require
 * opening the Local shelf or redownloading content before the archive becomes visible again.
 */
internal fun recoverInterruptedRootReplacement(
	rootFile: File,
	ops: RootFileCommitOps = RealRootFileCommitOps,
): Boolean {
	if (ops.exists(rootFile)) return false
	val backup = File(rootFile.path + ".bak" + LocalMangaOutput.SUFFIX_TMP)
	if (!ops.exists(backup)) return false

	if (!ops.rename(backup, rootFile)) {
		try {
			ops.copy(backup, rootFile)
			check(ops.isFile(rootFile) && ops.length(rootFile) == ops.length(backup)) {
				"Interrupted replacement recovery copy was incomplete: $rootFile"
			}
			check(ops.delete(backup) || !ops.exists(backup)) {
				"Cannot remove recovered backup $backup"
			}
		} catch (error: Throwable) {
			// A failed recovery copy must not leave a partial root that masks the only good backup on
			// the next startup. Preserve the backup and make the root absent again.
			ops.delete(rootFile)
			throw error
		}
	}
	check(ops.exists(rootFile)) { "Cannot recover interrupted replacement $backup to $rootFile" }
	return true
}

