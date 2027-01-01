package org.koitharu.kotatsu.local.data.input

import android.net.Uri
import androidx.core.net.toFile
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import okio.openZip
import org.jetbrains.annotations.Blocking
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.util.AlphanumComparator
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.URI_SCHEME_ZIP
import org.koitharu.kotatsu.core.util.ext.isDirectory
import org.koitharu.kotatsu.core.util.ext.isFileUri
import org.koitharu.kotatsu.core.util.ext.isImage
import org.koitharu.kotatsu.core.util.ext.isRegularFile
import org.koitharu.kotatsu.core.util.ext.isZipUri
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toFileNameSafe
import org.koitharu.kotatsu.core.util.ext.toListSorted
import org.koitharu.kotatsu.core.util.ext.toZipUri
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.hasEpubExtension
import org.koitharu.kotatsu.local.data.hasMangaContent
import org.koitharu.kotatsu.local.data.hasPdfExtension
import org.koitharu.kotatsu.local.data.hasZipExtension
import org.koitharu.kotatsu.core.model.asLocalEpubCollection
import org.koitharu.kotatsu.local.data.isEpubFile
import org.koitharu.kotatsu.local.data.isPdfFile
import org.koitharu.kotatsu.local.data.isZipArchive
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput.Companion.ENTRY_NAME_INDEX
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.parsers.util.toTitleCase
import java.io.File
import java.util.zip.ZipFile

/**
 * Manga root {dir or zip file}
 * |--- index.json (optional)
 * |--- Page 1.png
 * |--- Page 2.png
 * |---Chapter 1/(dir or zip/pdf, optional)
 * |------Page 1.1.png
 * :
 * L--- Page x.png
 */
class LocalMangaParser(
	private val uri: Uri,
	private val ignoreDirectoryIndex: Boolean = false,
	private val ignoreArchiveIndex: Boolean = false,
	// Import reads staged bytes but derives identity, metadata and cover URLs from the final path.
	private val stagedArchive: File? = null,
) {

	constructor(
		file: File,
		ignoreDirectoryIndex: Boolean = false,
		ignoreArchiveIndex: Boolean = false,
	) : this(file.toUri(), ignoreDirectoryIndex, ignoreArchiveIndex)

	private val rootFile: File = File(uri.schemeSpecificPart)

	suspend fun getManga(withDetails: Boolean): LocalManga = runInterruptible(Dispatchers.IO) {
		if (rootFile.isPdfFile) {
			return@runInterruptible getPdfManga(rootFile, withDetails)
		}
		val epubFiles = when {
			rootFile.isEpubFile -> listOf(rootFile)
			rootFile.isDirectory -> rootFile.listFiles { f: File -> f.isEpubFile }
				?.sortedWith(compareBy(AlphanumComparator()) { it.name })
				.orEmpty()

			else -> emptyList()
		}
		if (epubFiles.isNotEmpty()) {
			if (rootFile.isDirectory) {
				val collection = getIndexedEpubCollectionManga(epubFiles, withDetails)
					?: getEpubManga(epubFiles, withDetails)
				return@runInterruptible collection.copy(
					manga = collection.manga.asLocalEpubCollection(),
					isEpubCollection = true,
				)
			}
			return@runInterruptible getEpubManga(epubFiles, withDetails)
		}
		val input = if (stagedArchive == null) uri.resolveFsAndPath() else {
			FsAndPath(FileSystem.SYSTEM.openZip(stagedArchive.toOkioPath()), Path.DIRECTORY_SEPARATOR.toPath(), true)
		}
		input.use { (fileSystem, rootPath) ->
			// Details' read-only legacy CBZ lookup must never adopt another gallery's index identity.
			val index = if (ignoreArchiveIndex || (ignoreDirectoryIndex && rootFile.isDirectory)) {
				null
			} else MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
			val mangaInfo = index?.getMangaInfo()
			if (mangaInfo != null) {
				val coverEntry: Path? = index.getCoverEntry()?.let { rootPath / it }?.takeIf {
					fileSystem.exists(it)
				}
				mangaInfo.copy(
					source = LocalMangaSource,
					url = rootFile.toUri().toString(),
					coverUrl = coverEntry?.let {
						uri.child(it, resolve = true).toString()
					} ?: fileSystem.findFirstImageUri(rootPath)?.toString(),
					largeCoverUrl = null,
					chapters = if (withDetails) {
						mangaInfo.chapters?.mapNotNull { c ->
							val path = index.getChapterFileName(c.id)?.toPath()
							if (path != null && !fileSystem.exists(rootPath / path)) {
								null
							} else {
								c.copy(
									url = path?.let {
										uri.child(it, resolve = false).toString()
									} ?: uri.toString(),
									source = LocalMangaSource,
								)
							}
						}
					} else {
						null
					},
				)
			} else {
				val nameMetadata = rootFile.localNameMetadata()
				val title = nameMetadata?.title ?: rootFile.name.fileNameToTitle()
				val imageCover = fileSystem.findFirstImageUri(rootPath)?.toString()
				val pdfCover = if (imageCover == null) {
					rootFile.findFirstPdf()?.let { LocalPdfCache.renderCover(it)?.toUri()?.toString() }
				} else {
					null
				}
				Manga(
					id = rootFile.absolutePath.longHashCode(),
					title = title,
					url = rootFile.toUri().toString(),
					publicUrl = rootFile.toUri().toString(),
					source = LocalMangaSource,
					coverUrl = imageCover ?: pdfCover,
					chapters = if (withDetails) {
						val chapters = fileSystem.listRecursively(rootPath)
							.mapNotNullTo(HashSet()) { path ->
								when {
									!fileSystem.isRegularFile(path) -> null
									path.isImage() -> if (ignoreDirectoryIndex && path.parent == rootPath &&
										path.name.lowercase() in setOf("cover.jpg", "cover.jpeg", "cover.png", "cover.webp", "cover.gif")) null else path.parent
									hasZipExtension(path.name) || hasPdfExtension(path.name) -> path
									else -> null
								}
							}.sortedWith(compareBy(AlphanumComparator()) { x -> x.toString() })
						chapters.mapIndexed { i, p ->
							val s = if (p.root == rootPath.root) {
								p.relativeTo(rootPath).toString()
							} else {
								p
							}.toString().removePrefix(Path.DIRECTORY_SEPARATOR)
							MangaChapter(
								id = "$i$s".longHashCode(),
								title = p.userFriendlyName(),
								number = 0f,
								volume = 0,
								source = LocalMangaSource,
								uploadDate = 0L,
								url = uri.child(p.relativeTo(rootPath), resolve = false).toString(),
								scanlator = null,
								branch = null,
							)
						}
					} else {
						null
					},
					altTitles = emptySet(),
					rating = -1f,
					contentRating = null,
					tags = emptySet(),
					state = null,
					authors = nameMetadata?.authors.orEmpty(),
					largeCoverUrl = null,
					description = null,
				)
			}.let { LocalManga(it, rootFile) }
		}
	}

	@Blocking
	private fun getPdfManga(file: File, withDetails: Boolean): LocalManga {
		val fileUri = file.toUri().toString()
		val nameMetadata = file.localNameMetadata()
		return LocalManga(
			Manga(
				id = file.absolutePath.longHashCode(),
				title = nameMetadata?.title ?: file.name.fileNameToTitle(),
				url = fileUri,
				publicUrl = fileUri,
				source = LocalMangaSource,
				coverUrl = LocalPdfCache.renderCover(file)?.toUri()?.toString(),
				chapters = if (withDetails) {
					listOf(
						MangaChapter(
							id = fileUri.longHashCode(),
							title = file.name.fileNameToTitle(),
							number = 1f,
							volume = 0,
							url = fileUri,
							scanlator = null,
							uploadDate = 0L,
							branch = null,
							source = LocalMangaSource,
						),
					)
				} else {
					null
				},
				altTitles = emptySet(),
				rating = -1f,
				contentRating = null,
				tags = emptySet(),
				state = null,
				authors = nameMetadata?.authors.orEmpty(),
				largeCoverUrl = null,
				description = null,
			),
			file,
		)
	}

	/**
	 * A novel downloaded by the app writes the same `index.json` a cbz download does. Reading it back
	 * keeps the remote manga id and the original chapter ids, which is what links the download to the
	 * source's chapter list, reading history and bookmarks. An imported book has no index and falls
	 * through to the spine-derived path below.
	 */
	/**
	 * Miyorare's downloaded novel directory stores one EPUB per chapter. Each EPUB already contains a
	 * tiny index.json with the original manga/chapter identity, so parsing container.xml + OPF + NCX
	 * for every chapter is unnecessary. Imported/legacy EPUB collections have no such index and fall
	 * through to the existing full EPUB parser unchanged.
	 */
	@Blocking
	private fun getIndexedEpubCollectionManga(epubFiles: List<File>, withDetails: Boolean): LocalManga? {
		if (epubFiles.isEmpty()) return null
		if (!withDetails) {
			// Index rebuild/list discovery only needs stable manga metadata. Opening every chapter EPUB
			// turns a 1,000-chapter novel into 1,000 ZIP reads before the item can even be indexed.
			// Detailed opens still validate every EPUB below before exposing chapter URLs.
			val info = readIndexedEpubSnapshot(epubFiles.first(), withDetails = false)?.info ?: return null
			val rootUri = rootFile.toUri().toString()
			return LocalManga(
				manga = info.copy(
					url = rootUri,
					publicUrl = rootUri,
					source = LocalMangaSource,
					largeCoverUrl = null,
					chapters = null,
				),
				file = rootFile,
			)
		}
		var baseInfo: Manga? = null
		val chapters = if (withDetails) LinkedHashMap<Long, MangaChapter>() else null
		for (file in epubFiles) {
			val snapshot = readIndexedEpubSnapshot(file, withDetails) ?: return null
			val currentBase = baseInfo
			if (currentBase == null) {
				baseInfo = snapshot.info
			} else if (currentBase.id != snapshot.info.id) {
				return null
			}
			if (withDetails) {
				for (chapter in snapshot.chapters) {
					chapters?.putIfAbsent(chapter.id, chapter)
				}
			}
		}
		val info = baseInfo ?: return null
		if (withDetails && chapters.isNullOrEmpty()) return null
		val rootUri = rootFile.toUri().toString()
		return LocalManga(
			manga = info.copy(
				url = rootUri,
				publicUrl = rootUri,
				source = LocalMangaSource,
				largeCoverUrl = null,
				chapters = if (withDetails) chapters?.values?.toList() else null,
			),
			file = rootFile,
		)
	}

	@Blocking
	private fun readIndexedEpubSnapshot(file: File, withDetails: Boolean): IndexedEpubSnapshot? = runCatching {
		ZipFile(file).use { zip ->
			val entry = zip.getEntry(ENTRY_NAME_INDEX) ?: return@runCatching null
			val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
			val index = MangaIndex(text)
			val info = index.getMangaInfo() ?: return@runCatching null
			val localChapters = if (withDetails) {
				info.chapters.orEmpty().mapNotNull { chapter ->
					val contentEntry = index.getChapterFileName(chapter.id) ?: return@mapNotNull null
					if (zip.getEntry(contentEntry) == null) return@mapNotNull null
					chapter.copy(
						url = file.toZipUri(contentEntry).toString(),
						source = LocalMangaSource,
					)
				}
			} else {
				emptyList()
			}
			IndexedEpubSnapshot(info, localChapters)
		}
	}.onFailure { it.printStackTraceDebug() }.getOrNull()

	private data class IndexedEpubSnapshot(
		val info: Manga,
		val chapters: List<MangaChapter>,
	)

	@Blocking
	private fun getIndexedEpubManga(file: File, withDetails: Boolean): LocalManga? {
		val (index, entryNames) = uri.resolveFsAndPath().use { (fileSystem, rootPath) ->
			val index = MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX) ?: return null
			index to fileSystem.listRecursively(rootPath).mapTo(HashSet()) { it.toString() }
		}
		val info = index.getMangaInfo() ?: return null
		return LocalManga(
			info.copy(
				source = LocalMangaSource,
				url = file.toUri().toString(),
				publicUrl = file.toUri().toString(),
				coverUrl = index.getCoverEntry()?.let { file.toZipUri(it).toString() },
				largeCoverUrl = null,
				chapters = if (withDetails) {
					info.chapters?.mapNotNull { chapter ->
						// A chapter the index advertises but the archive does not hold is not downloaded,
						// whatever the index says. Reporting it as local made it open blank forever, with
						// no way back to the source; dropping it here just falls back to the network.
						index.getChapterFileName(chapter.id)
							?.takeIf { it.toRootedPath().toString() in entryNames }
							?.let { entry ->
								chapter.copy(url = file.toZipUri(entry).toString(), source = LocalMangaSource)
							}
					}
				} else {
					null
				},
			),
			file,
		)
	}

	@Blocking
	private fun getEpubManga(epubFiles: List<File>, withDetails: Boolean): LocalManga {
		if (epubFiles.size == 1 && !rootFile.isDirectory) {
			getIndexedEpubManga(epubFiles.single(), withDetails)?.let { return it }
		}
		val isCollection = epubFiles.size > 1 || rootFile.isDirectory
		val books = epubFiles.map { it to EpubParser.parse(it) }
		val (firstFile, firstBook) = books.first()
		val nameMetadata = rootFile.localNameMetadata()
		val chapters = if (withDetails) {
			val result = ArrayList<MangaChapter>()
			var number = 0f
			books.forEachIndexed { bookIndex, (file, book) ->
				val volume = if (isCollection) bookIndex + 1 else 0
				for (item in book.spine) {
					val url = file.toZipUri(item.href).toString()
					result.add(
						MangaChapter(
							id = url.longHashCode(),
							title = item.title,
							number = ++number,
							volume = volume,
							url = url,
							scanlator = null,
							uploadDate = 0L,
							branch = null,
							source = LocalMangaSource,
						),
					)
				}
			}
			result
		} else {
			null
		}
		return LocalManga(
			Manga(
				id = rootFile.absolutePath.longHashCode(),
				title = if (isCollection) {
					nameMetadata?.title ?: rootFile.name.fileNameToTitle()
				} else {
					firstBook.title?.takeIf { it.isNotBlank() }
						?: nameMetadata?.title
						?: rootFile.name.fileNameToTitle()
				},
				url = rootFile.toUri().toString(),
				publicUrl = rootFile.toUri().toString(),
				source = LocalMangaSource,
				coverUrl = books.firstNotNullOfOrNull { (file, book) ->
					book.coverHref?.let { file.toZipUri(it).toString() }
				},
				chapters = chapters,
				altTitles = emptySet(),
				rating = -1f,
				contentRating = null,
				tags = emptySet(),
				state = null,
				authors = firstBook.authors.ifEmpty { nameMetadata?.authors.orEmpty() },
				largeCoverUrl = null,
				description = firstBook.description,
			),
			rootFile,
		)
	}

	suspend fun getMangaInfo(): Manga? = runInterruptible(Dispatchers.IO) {
		uri.resolveFsAndPath().use { (fileSystem, rootPath) ->
			val index = MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
			index?.getMangaInfo()
		}
	}

	suspend fun getPages(chapter: MangaChapter): List<MangaPage> = runInterruptible(Dispatchers.IO) {
		if (hasEpubExtension(chapter.url.substringBefore('#'))) {
			// EPUB chapters are rendered as a whole by the text reader - a single synthetic page
			return@runInterruptible listOf(
				MangaPage(
					id = chapter.url.longHashCode(),
					url = chapter.url,
					preview = null,
					source = LocalMangaSource,
				),
			)
		}
		chapter.url.toUri().localPdfFileOrNull()?.let { pdf ->
			return@runInterruptible LocalPdfCache.renderPages(pdf).mapIndexed { index, pageFile ->
				MangaPage(
					id = "${chapter.id}:$index".longHashCode(),
					url = pageFile.toUri().toString(),
					preview = null,
					source = LocalMangaSource,
				)
			}
		}
		val chapterUri = chapter.url.toUri().resolve()
		getFlatSidecarFreeCbzPages(chapterUri)?.let { return@runInterruptible it }
		chapterUri.resolveFsAndPath().use { (fileSystem, rootPath) ->
			val index = MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
			val entries = fileSystem.listRecursively(rootPath)
				.filter { fileSystem.isRegularFile(it) }
			if (index != null) {
				val pattern = index.getChapterNamesPattern(chapter)
				entries.filter { x -> x.name.substringBefore('.').matches(pattern) }
			} else {
				entries.filter { x -> x.isImage() && x.parent == rootPath }
			}.toListSorted(compareBy(AlphanumComparator()) { x -> x.toString() })
				.map { x ->
					val entryUri = chapterUri.child(x, resolve = true).toString()
					MangaPage(
						id = entryUri.longHashCode(),
						url = entryUri,
						preview = null,
						source = LocalMangaSource,
					)
				}
		}
	}

	/**
	 * Current Miyorare chapter downloads are flat, sidecar-free CBZ files (1.webp, 2.webp, ...).
	 * Avoid mounting them as an Okio filesystem and walking recursively before Reader can start.
	 * Any indexed, nested or otherwise non-flat archive deliberately falls back to the legacy parser.
	 */
	@Blocking
	private fun getFlatSidecarFreeCbzPages(chapterUri: Uri): List<MangaPage>? {
		if (!chapterUri.isFileUri()) return null
		val file = runCatching { chapterUri.toFile() }.getOrNull() ?: return null
		if (!file.isFile || !file.isZipArchive) return null
		return ZipFile(file).use { zip ->
			// Only a Details ExHentai title match may ignore a foreign archive index.
			if (zip.getEntry(ENTRY_NAME_INDEX) != null &&
				chapterUri.fragment != EXHENTAI_TITLE_READ_FRAGMENT
			) return@use null
			val entries = zip.entries().asSequence()
				.filter { entry ->
					!entry.isDirectory &&
					'/' !in entry.name &&
					MimeTypes.getMimeTypeFromExtension(entry.name)?.isImage == true
				}
				.sortedWith(compareBy(AlphanumComparator()) { it.name })
				.toList()
			if (entries.isEmpty()) return@use null
			entries.map { entry ->
				val entryUri = chapterUri.buildUpon()
					.scheme(URI_SCHEME_ZIP)
					.fragment(entry.name)
					.build()
				MangaPage(
					id = entryUri.toString().longHashCode(),
					url = entryUri.toString(),
					preview = null,
					source = LocalMangaSource,
				)
			}
		}
	}

	private fun Uri.child(path: Path, resolve: Boolean): Uri {
		val file = fileFromPath()
		val builder = buildUpon()
		val isZip = isZipUri() || file.isZipArchive || (stagedArchive != null && this == uri)
		if (isZip) {
			builder.scheme(URI_SCHEME_ZIP)
		}
		if (isZip || !resolve) {
			builder.fragment(path.toString().removePrefix(Path.DIRECTORY_SEPARATOR))
		} else {
			builder.appendEncodedPath(path.relativeTo(file.toOkioPath()).toString())
		}
		return builder.build()
	}

	private fun Uri.localPdfFileOrNull(): File? {
		if (!isFileUri()) {
			return null
		}
		val base = File(requireNotNull(path) { "Uri path is null: $this" })
		val relativePath = fragment
		val file = if (!relativePath.isNullOrBlank() && base.isDirectory) {
			File(base, relativePath)
		} else {
			base
		}
		return file.takeIf { it.isFile && hasPdfExtension(it.name) }
	}

	private fun FileSystem.findFirstImageUri(
		rootPath: Path,
		nestedArchiveDepth: Int = 0,
	): Uri? = runCatchingCancellable {
		val rootEntries = list(rootPath)
			.sortedWith(compareBy(AlphanumComparator()) { x -> x.name })

		// Preserve the old preference for an image directly in the manga root before looking deeper.
		for (file in rootEntries) {
			if (isRegularFile(file) && file.isImage()) {
				return@runCatchingCancellable uri.child(file, resolve = true)
			}
		}

		// Directory discovery used to recurse one Kotlin frame per folder. A deeply nested tree (or a
		// filesystem-provider loop) could exhaust the native worker stack. Keep the same depth-first,
		// alphanumeric traversal with an explicit stack instead.
		val pending = ArrayDeque<Path>()
		for (i in rootEntries.indices.reversed()) {
			pending.addLast(rootEntries[i])
		}
		while (pending.isNotEmpty()) {
			val file = pending.removeLast()
			when {
				isRegularFile(file) -> {
					if (file.isImage()) {
						return@runCatchingCancellable uri.child(file, resolve = true)
					}
					if (file.isZip() && nestedArchiveDepth < MAX_NESTED_COVER_ARCHIVE_DEPTH) {
						openZip(file).use { zipFs ->
							zipFs.findFirstImageUri(
								Path.DIRECTORY_SEPARATOR.toPath(),
								nestedArchiveDepth + 1,
							)?.let { subUri ->
								val subPath = subUri.path.orEmpty().removePrefix(uri.path.orEmpty())
									.replace(REGEX_PARENT_PATH_PREFIX, "")
								return@runCatchingCancellable uri.child(file, resolve = true)
									.child(subPath.toPath(), resolve = false)
							}
						}
					}
				}
				isDirectory(file) -> {
					val children = list(file)
						.sortedWith(compareBy(AlphanumComparator()) { x -> x.name })
					for (i in children.indices.reversed()) {
						pending.addLast(children[i])
					}
				}
			}
		}
		null
	}.onFailure { e ->
		e.printStackTraceDebug()
	}.getOrNull()

	private fun File.findFirstPdf(depth: Int = 3): File? {
		if (!isDirectory || depth < 0) {
			return null
		}
		val children = listFiles()
			?.filterNot { it.isHidden }
			?.sortedWith(compareBy(AlphanumComparator()) { it.name })
			.orEmpty()
		children.firstOrNull { it.isFile && hasPdfExtension(it.name) }?.let { return it }
		if (depth == 0) {
			return null
		}
		for (child in children) {
			if (child.isDirectory) {
				child.findFirstPdf(depth - 1)?.let { return it }
			}
		}
		return null
	}

	private fun Path.userFriendlyName(): String = name.substringBeforeLast('.')
		.replace('_', ' ')
		.toTitleCase()

	private fun File.localNameMetadata(): LocalNameMetadata? {
		val displayName = if (isDirectory) name else name.substringBeforeLast('.', name)
		if (!displayName.startsWith('[')) {
			return null
		}
		val closingBracket = displayName.indexOf(']')
		if (closingBracket <= 1) {
			return null
		}
		val title = displayName.substring(closingBracket + 1).trim()
		if (title.isEmpty()) {
			return null
		}
		val authors = displayName.substring(1, closingBracket)
			.split(',')
			.map { it.trim() }
			.filterTo(LinkedHashSet()) { it.isNotEmpty() }
		if (authors.isEmpty()) {
			return null
		}
		return LocalNameMetadata(title = title, authors = authors)
	}

	private data class LocalNameMetadata(
		val title: String,
		val authors: Set<String>,
	)

	private class FsAndPath(
		val fileSystem: FileSystem,
		val path: Path,
		private val isCloseable: Boolean,
	) : AutoCloseable {

		override fun close() {
			if (isCloseable) {
				fileSystem.close()
			}
		}

		operator fun component1() = fileSystem

		operator fun component2() = path
	}

	companion object {

		internal const val EXHENTAI_TITLE_READ_FRAGMENT = "miyorare-exhentai-title-read"
		private const val MAX_NESTED_COVER_ARCHIVE_DEPTH = 8
		private val REGEX_PARENT_PATH_PREFIX = Regex("^(/\\.\\.)+")

		@Blocking
		fun getOrNull(file: File, ignoreArchiveIndex: Boolean = false, incomplete: () -> Unit = {}): LocalMangaParser? {
			if (!file.canRead()) {
				incomplete()
				return null
			}
			if (file.isZipArchive || file.isPdfFile || file.isEpubFile ||
				(file.isDirectory && file.hasMangaContent(incomplete = incomplete))) {
				return LocalMangaParser(file, ignoreArchiveIndex = ignoreArchiveIndex)
			}
			return null
		}

		suspend fun find(roots: Iterable<File>, manga: Manga): LocalMangaParser? = channelFlow {
			val fileName = manga.title.toFileNameSafe()
			for (root in roots) {
				launch {
					val parser = getOrNull(File(root, fileName)) ?: getOrNull(File(root, "$fileName.cbz"))
					val info = runCatchingCancellable { parser?.getMangaInfo() }.getOrNull()
					if (info?.id == manga.id) {
						send(parser)
					}
				}
			}
		}.flowOn(Dispatchers.Default).firstOrNull()

		private fun Path.isImage(): Boolean = MimeTypes.getMimeTypeFromExtension(name)?.isImage == true

		private fun Path.isZip(): Boolean = hasZipExtension(name)

		private fun Uri.resolve(): Uri = if (isFileUri()) {
			val file = toFile()
			if (file.isZipArchive) {
				this
			} else if (file.isDirectory) {
				file.resolve(fragment.orEmpty()).toUri()
			} else {
				this
			}
		} else {
			this
		}

		private fun Uri.fileFromPath(): File = File(requireNotNull(path) { "Uri path is null: $this" })

		@Blocking
		private fun Uri.resolveFsAndPath(): FsAndPath {
			val resolved = resolve()
			return when {
				resolved.isZipUri() -> FsAndPath(
					FileSystem.SYSTEM.openZip(resolved.schemeSpecificPart.toPath()),
					resolved.fragment.orEmpty().toRootedPath(),
					isCloseable = true,
				)

				isFileUri() -> {
					val file = toFile()
					// An epub IS a zip. Without this, reading index.json out of a downloaded novel
					// resolved against the real filesystem and always came back empty, so every
					// download landed in a fresh "Title_N.epub" instead of merging.
					if (file.isZipArchive || file.isEpubFile) {
						FsAndPath(
							FileSystem.SYSTEM.openZip(schemeSpecificPart.toPath()),
							fragment.orEmpty().toRootedPath(),
							isCloseable = true,
						)
					} else {
						FsAndPath(FileSystem.SYSTEM, file.toOkioPath(), isCloseable = false)
					}
				}

				else -> throw IllegalArgumentException("Unsupported uri $resolved")
			}
		}

		private fun String.toRootedPath(): Path = if (startsWith(Path.DIRECTORY_SEPARATOR)) {
			this
		} else {
			Path.DIRECTORY_SEPARATOR + this
		}.toPath()

		private fun String.fileNameToTitle() = substringBeforeLast('.')
			.replace('_', ' ')
			.replaceFirstChar { it.uppercase() }
	}
}
