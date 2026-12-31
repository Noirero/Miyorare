package org.koitharu.kotatsu.local.data

import org.koitharu.kotatsu.core.util.ext.withChildren
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.util.Locale

/** Canonical, read-only current/legacy container discovery. Used only at explicit scan boundaries. */
internal object LocalDownloadScanner {
	fun scan(roots: Collection<File>, unavailable: (File) -> Unit = {}): List<File> {
		return scanVisible(roots, { true }, unavailable)
	}

	fun scanVisible(roots: Collection<File>, visible: (File) -> Boolean, unavailable: (File) -> Unit): List<File> {
		val prefixes = ArrayList<String>()
		val result = LinkedHashMap<String, File>()
		for (root in roots) {
			val found = ArrayList<File>()
			val paths = readDirectory {
				if (!visible(root) || !root.isDirectory || !root.canRead()) return@readDirectory null
				root.scanChildren { children ->
					children.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.forEach { child ->
						if (child.isDirectory && child.name == LocalMangaOutput.DOWNLOADS_DIR_NAME) scanDownloadRoot(child, found, visible)
						else scanLegacyEntry(child, found, visible)
					}
				}
				val canonical = found.map { it.canonicalPath }
				prefixes += root.canonicalPath.trimEnd(File.separatorChar) + File.separator
				canonical
			}
			if (paths == null) {
				unavailable(root)
				continue
			}
			paths.forEachIndexed { i, path -> result.putIfAbsent(path, found[i]) }
		}
		return result.mapNotNull { (path, file) -> file.takeIf { prefixes.any { path.startsWith(it) } } }
	}

	private inline fun <T> File.scanChildren(block: (Sequence<File>) -> T): T {
		val result = withChildren(block)
		// Some filesystems report end of stream when the open directory disappears.
		if (!isDirectory) throw IOException("Directory disappeared during scan")
		return result
	}

	private inline fun <T> readDirectory(block: () -> T): T? = try {
		block()
	} catch (_: DirectoryIteratorException) {
		null
	} catch (_: IOException) {
		null
	} catch (_: SecurityException) {
		null
	}

	private fun scanDownloadRoot(downloads: File, result: MutableList<File>, visible: (File) -> Boolean) {
		downloads.scanChildren { children ->
			children.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.forEach { child ->
				scanLegacyEntry(child, result, visible)
			}
		}
	}

	private fun scanNovelRoot(novelRoot: File, result: MutableList<File>, visible: (File) -> Boolean) {
		novelRoot.scanChildren { children ->
			children.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.forEach { child ->
				if (child.isDirectory && child.isDownloadSourceDirectory(visible)) {
					child.scanChildren { novels -> novels.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.forEach(result::add) }
				} else result.add(child)
			}
		}
	}

	private fun scanLegacyEntry(child: File, result: MutableList<File>, visible: (File) -> Boolean) {
		when {
			child.isDirectory && child.name == LocalMangaOutput.NOVEL_DIR_NAME -> scanNovelRoot(child, result, visible)
			child.isDirectory && child.isDownloadSourceDirectory(visible) -> child.scanChildren { sourceChildren ->
				sourceChildren.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.forEach(result::add)
			}
			else -> result.add(child)
		}
	}

	private fun File.isDownloadSourceDirectory(visible: (File) -> Boolean): Boolean {
		// Known E-Hentai/ExHentai buckets are source containers even if early title folders
		// are empty or contain unsupported files. Do not rely on the eight-title probe.
		if (name.equals("ExHentai (OTHER)", ignoreCase = true) ||
			EhentaiSourceFamily.legacySourceDirectoryNames.any { it.equals(name, ignoreCase = true) }
		) return true
		if (File(this, LocalMangaOutput.SOURCE_DIR_MARKER).isFile) return true
		// Structural fallback keeps downloads from older Miyorare builds readable after marker renames.
		return scanChildren { titles ->
			val sample = titles.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.take(LEGACY_SOURCE_PROBE_LIMIT).toList()
			if (sample.any { it.isFile && isSupportedArtifact(it) }) return@scanChildren false
			sample.any { title ->
				title.isDirectory && title.scanChildren { artifacts -> artifacts.filter(visible).any { it.isFile && isSupportedArtifact(it) } }
			} || sample.isNotEmpty() && sample.all { it.isDirectory }
		}
	}

	fun isSupportedArtifact(file: File): Boolean = when (file.extension.lowercase(Locale.ROOT)) {
		"cbz", "zip", "epub", "pdf" -> true
		else -> false
	}


	private fun File.shouldSkip(): Boolean = isDirectory && File(this, ".notamanga").exists()
	private const val LEGACY_SOURCE_PROBE_LIMIT = 8
}
