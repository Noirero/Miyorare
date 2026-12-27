package org.koitharu.kotatsu.local.data

import org.koitharu.kotatsu.core.util.ext.withChildren
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import java.io.File
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import java.util.Locale

/** Canonical, read-only current/legacy container discovery. Used only at explicit scan boundaries. */
internal object LocalDownloadScanner {
	fun scan(roots: Collection<File>, unavailable: (File) -> Unit = {}): List<File> {
		return scanVisible(roots, { true }, unavailable)
	}

	fun scanVisible(roots: Collection<File>, visible: (File) -> Boolean, unavailable: (File) -> Unit): List<File> {
		val result = ArrayList<File>()
		for (root in roots) {
			if (!visible(root) || !root.isDirectory || !root.canRead()) {
				unavailable(root)
				continue
			}
			try {
				root.withChildren { children ->
					children.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.forEach { child ->
						if (child.isDirectory && child.name == LocalMangaOutput.DOWNLOADS_DIR_NAME) scanDownloadRoot(child, result, visible)
						else scanLegacyEntry(child, result, visible)
					}
				}
			} catch (_: java.io.IOException) { unavailable(root) }
		}
		return result.filter { file -> roots.any { root -> file.canonicalPath.startsWith(root.canonicalPath.trimEnd(File.separatorChar) + File.separator) } }.distinctBy { it.canonicalPath }
	}

	private fun scanDownloadRoot(downloads: File, result: MutableList<File>, visible: (File) -> Boolean) {
		downloads.withChildren { children ->
			children.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.forEach { child ->
				scanLegacyEntry(child, result, visible)
			}
		}
	}

	private fun scanNovelRoot(novelRoot: File, result: MutableList<File>, visible: (File) -> Boolean) {
		novelRoot.withChildren { children ->
			children.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.forEach { child ->
				if (child.isDirectory && child.isDownloadSourceDirectory(visible)) {
					child.withChildren { novels -> novels.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.forEach(result::add) }
				} else result.add(child)
			}
		}
	}

	private fun scanLegacyEntry(child: File, result: MutableList<File>, visible: (File) -> Boolean) {
		when {
			child.isDirectory && child.name == LocalMangaOutput.NOVEL_DIR_NAME -> scanNovelRoot(child, result, visible)
			child.isDirectory && child.isDownloadSourceDirectory(visible) -> child.withChildren { sourceChildren ->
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
		return withChildren { titles ->
			val sample = titles.filter(visible).filterNot { it.isHidden || it.shouldSkip() }.take(LEGACY_SOURCE_PROBE_LIMIT).toList()
			if (sample.any { it.isFile && isSupportedArtifact(it) }) return@withChildren false
			sample.any { title ->
				title.isDirectory && title.withChildren { artifacts -> artifacts.filter(visible).any { it.isFile && isSupportedArtifact(it) } }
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
