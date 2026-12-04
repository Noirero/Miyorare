package org.koitharu.kotatsu.settings

import java.io.File

/** UI advice only. Never use this result to infer ownership or authorize file operations. */
internal fun downloadDestinationsShareOrNest(normal: File?, privateRoot: File?): Boolean {
	if (normal == null || privateRoot == null) return false
	val normalPath = normal.warningPath()
	val privatePath = privateRoot.warningPath()
	return normalPath.isAtOrBelow(privatePath) || privatePath.isAtOrBelow(normalPath)
}

private fun File.warningPath(): String =
	runCatching { canonicalPath }.getOrElse { absoluteFile.normalize().path }

private fun String.isAtOrBelow(root: String): Boolean =
	this == root || startsWith(root.trimEnd(File.separatorChar) + File.separator)
