package org.koitharu.kotatsu.download.domain

import java.io.File

/** A parent destination cannot claim a more specific destination, even with a stale owner row. */
internal class DownloadSpaceBoundary(
	private val roots: List<String>,
	private val other: List<String>,
	private val aliases: Map<String, String> = emptyMap(),
	active: String? = null,
	otherActive: String? = null,
) {
	// Download lookup and output use the selected destinations, as in v1.4.33.
	// A former destination alone cannot make the current one shared.
	private val distinctActive = active?.takeIf { otherActive != null && it != otherActive }
	private fun String.containsPath(path: String) = path == this || path.startsWith(trimEnd('/') + "/")

	fun allows(path: String, owned: Boolean = false): Boolean {
		val root = roots.filter { it.containsPath(path) }.maxByOrNull { it.length } ?: return false
		return exclusions(root, owned).none { it.containsPath(path) }
	}

	/** SQL predicates apply these exclusions separately to each allowed root. */
	fun exclusions(root: String, owned: Boolean): List<String> =
		other.filter { root.containsPath(it) && (it != root || (!owned && root != distinctActive)) }

	fun outsideBoth(path: String) = roots.none { it.containsPath(path) } && other.none { it.containsPath(path) }

	/** Only configured root aliases (e.g. /sdcard) may change spelling during resolution. */
	fun allowsFile(file: File, owned: Boolean = false, allowUnmanaged: Boolean = false): Boolean = runCatching {
		if (!file.exists() || !file.canRead()) return false
		allowsTarget(file, owned, allowUnmanaged)
	}.getOrDefault(false)

	/** Treat a recoverable archive as occupied even if its final name is temporarily absent. */
	fun canPrepareTarget(file: File, owned: Boolean): Boolean {
		val occupied = file.exists() || file.name.endsWith(".cbz") && File(file.path + ".bak.tmp").exists()
		return allowsTarget(file, owned = owned || !occupied)
	}

	/** Validate the final path before the output factory creates a missing directory or archive. */
	fun allowsTarget(file: File, owned: Boolean, allowUnmanaged: Boolean = false): Boolean = runCatching {
		val path = file.absoluteFile.normalize().path
		val alias = aliases.keys.filter { it.containsPath(path) }.maxByOrNull { it.length }
		val expected = if (alias == null) path else aliases.getValue(alias) + path.removePrefix(alias)
		val canonical = file.canonicalPath
		canonical == expected && (allows(canonical, owned) || allowUnmanaged && outsideBoth(canonical))
	}.getOrDefault(false)

	companion object {
		fun physical(
			roots: List<File>, other: List<File>, appCache: File? = null,
			active: Pair<File?, File?>? = null,
		): DownloadSpaceBoundary? = runCatching {
			// Android may expose its own cache via /data/user/0 or /data/data. This only
			// resolves the platform prefix; it grants no ownership to anything below it.
			val paths = (roots + other + listOfNotNull(appCache)).associateWith { it.canonicalPath }
			DownloadSpaceBoundary(roots.map(paths::getValue), other.map(paths::getValue),
				paths.mapKeys { it.key.absoluteFile.normalize().path },
				active?.first?.let(paths::getValue), active?.second?.let(paths::getValue))
		}.getOrNull()
	}
}
