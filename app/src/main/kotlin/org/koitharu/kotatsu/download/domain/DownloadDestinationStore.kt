package org.koitharu.kotatsu.download.domain

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores the user-selected download root for each favourites space.
 *
 * A configured value is always a parent/root directory. [LocalMangaOutput] owns the physical
 * `downloads/...` layout below it, so callers must never append `downloads` themselves.
 *
 * NORMAL keeps using the legacy [AppSettings.KEY_LOCAL_STORAGE] preference for backward
 * compatibility, but reads its raw path here instead of [AppSettings.mangaStorageDir]. The latter
 * intentionally hides temporarily unavailable/unreadable folders, which is useful for generic
 * storage selection but unsafe for a strict download destination: an unmounted SD card must not
 * silently turn the configured Normal root into another fallback directory.
 *
 * When NORMAL has never been configured, [effectiveRoot] resolves the same app-owned fallback used
 * by LocalStorageManager. This keeps even a fresh install on an explicit root, so a later Private
 * custom directory can never be selected accidentally by a legacy `destination = null` lookup.
 *
 * PRIVATE has an independent optional root; until the user chooses one it follows NORMAL so
 * existing installations keep working without moving any files. Previous roots are retained per
 * space for read-only discovery after a destination change; new writes always use [effectiveRoot].
 */
@Singleton
class DownloadDestinationStore @Inject constructor(
	@ApplicationContext private val context: Context,
	private val settings: AppSettings,
) {

	private val prefs = PreferenceManager.getDefaultSharedPreferences(context)

	fun configuredRoot(space: FavouriteSpace): File? = when (space) {
		// Preserve the selected path even while an SD card is temporarily unavailable. The legacy
		// AppSettings getter filters such paths out, but the raw preference remains authoritative.
		FavouriteSpace.NORMAL -> prefs.getString(AppSettings.KEY_LOCAL_STORAGE, null)?.let(::File)
		// Keep the selected path even while an SD card is temporarily unavailable. A Private task
		// must fail/retry rather than silently spill into the Normal destination.
		FavouriteSpace.PRIVATE -> prefs.getString(KEY_PRIVATE_DOWNLOAD_ROOT, null)?.let(::File)
	}

	/** PRIVATE follows NORMAL only while no dedicated Private root has ever been chosen. */
	fun effectiveRoot(space: FavouriteSpace): File? = when (space) {
		FavouriteSpace.NORMAL -> configuredRoot(space) ?: defaultNormalRoot()
		FavouriteSpace.PRIVATE -> configuredRoot(space) ?: effectiveRoot(FavouriteSpace.NORMAL)
	}

	/**
	 * Roots that may contain downloads belonging to [space], ordered with the active destination
	 * first. Legacy roots are read-only candidates and are never selected for a new download task.
	 */
	fun readableRoots(space: FavouriteSpace): List<File> {
		val roots = LinkedHashSet<File>()
		effectiveRoot(space)?.let(roots::add)
		readLegacyRoots(space).forEach(roots::add)
		// While Private follows Normal it also inherits Normal's previous roots, matching the period
		// where both spaces intentionally shared one destination.
		if (space == FavouriteSpace.PRIVATE && !privateUsesOwnRoot()) {
			readLegacyRoots(FavouriteSpace.NORMAL).forEach(roots::add)
		}
		return roots.toList()
	}

	/**
	 * Local folders owned by the currently active favourites destination.
	 *
	 * Legacy download roots are intentionally excluded here: changing a destination must also
	 * change the virtual Lokal shelf instead of merging old and new destinations. Both `local`
	 * and `lokal` are accepted case-insensitively.
	 */
	/**
	 * ExHentai Main/Gekko Details and their local-availability views use only the selected
	 * destination. Legacy roots remain registered for storage management, not for downloaded
	 * status after the user changes the destination.
	 */
	fun activeExhentaiRoots(space: FavouriteSpace): List<File> =
		listOfNotNull(effectiveRoot(space))

	/**
	 * Two spaces share a file only when their effective destinations are identical.
	 * With nested destinations, the most specific active destination owns its subtree.
	 * This is read visibility, not evidence of file ownership or permission to delete.
	 */
	fun isVisibleInActiveExhentaiDestination(space: FavouriteSpace, file: File): Boolean {
		val active = effectiveRoot(space)?.canonicalOrAbsolute() ?: return false
		val target = file.canonicalOrAbsolute()
		if (!target.isAtOrBelow(active)) return false
		val otherSpace = if (space == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
		val other = effectiveRoot(otherSpace)?.canonicalOrAbsolute() ?: return true
		return other == active || !other.isAtOrBelow(active) || !target.isAtOrBelow(other)
	}

	/**
	 * Index-only projection for Favorites cards and counters. Do NOT resolve canonicalPath
	 * here: it can access an unmounted SD card during an interactive list refresh.
	 * Actual Reader/Delete authorization uses isVisibleInActiveExhentaiDestination().
	 */
	fun isVisibleInActiveExhentaiIndex(space: FavouriteSpace, file: File): Boolean {
		val active = effectiveRoot(space)?.absoluteFile?.normalize()?.path ?: return false
		val target = file.absoluteFile.normalize().path
		if (!target.isAtOrBelow(active)) return false
		val otherSpace = if (space == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
		val other = effectiveRoot(otherSpace)?.absoluteFile?.normalize()?.path ?: return true
		return other == active || !other.isAtOrBelow(active) || !target.isAtOrBelow(other)
	}

	private fun String.isAtOrBelow(root: String): Boolean {
		val cleanRoot = root.trimEnd(File.separatorChar)
		return this == cleanRoot || startsWith(cleanRoot + File.separator)
	}

	fun localRoots(space: FavouriteSpace): List<File> {
		val destination = effectiveRoot(space) ?: return emptyList()
		if (!destination.isDirectory || !destination.canRead()) return emptyList()
		return destination.listFiles()
			?.filter { child -> child.isDirectory && child.name.isLocalFolderName() }
			.orEmpty()
	}

	/** Only non-suspending operations may run under this shared root-publication lock. */
	internal fun <T> withDestinationMutationLock(block: () -> T): T =
		synchronized(settings.downloadDestinationMutationLock, block)

	// Consume before the first possible Private write, including partial and interrupted downloads.
	// A missing marker (upgrade, previous use or unknown history) always keeps the old boundary.
	internal fun invalidateUnusedFallback() {
		withDestinationMutationLock { Files.deleteIfExists(unusedFallback(context).toPath()) }
	}

	/** Bind first setup to an explicit local selection; restored paths alone cannot establish it. */
	private fun recordNormalSelection(root: File?) {
		val marker = unusedFallback(context)
		if (!Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) return
		runCatching {
			// Never recreate a marker consumed by a Private operation.
			val selection = root?.let { it.canonicalPath + '\u0000' }.orEmpty()
			Files.write(marker.toPath(), selection.toByteArray(), StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)
		}.onFailure { invalidateUnusedFallback() }
	}

	private fun consumeUnusedFallback(previous: File?, next: File?): Boolean {
		val marker = unusedFallback(context)
		// The terminator prevents a truncated write matching a parent path.
		val matches = next != null && previous != null && !privateUsesOwnRoot() &&
			readLegacyRoots(FavouriteSpace.PRIVATE).isEmpty() &&
			Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
			runCatching { previous.isDirectory && marker.readText() == previous.canonicalPath + '\u0000' }.getOrDefault(false)
		return Files.deleteIfExists(marker.toPath()) && matches
	}

	fun setRoot(space: FavouriteSpace, root: File?) {
		// Validate/create the new target first. If this fails, neither the active preference nor the
		// legacy-root history is changed.
		if (root != null) {
			val downloads = File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME)
			check(downloads.isDirectory || downloads.mkdirs()) { "Cannot create downloads directory under $root" }
		}

		PrivateFavouritesIsolation.withSearchVisibilityMutationSync {
			withDestinationMutationLock {
				val previousEffective = effectiveRoot(space)
				val unusedDefault = space == FavouriteSpace.PRIVATE && consumeUnusedFallback(previousEffective, root)
				if (!unusedDefault && previousEffective != null && !previousEffective.samePathAs(root)) {
					rememberLegacyRoot(space, previousEffective)
				}
				if (root != null) {
					// Keep custom roots in Local Storage's configured/readable set so downloads remain indexed
					// after restart and legacy lookup can still find files without a special scanner.
					settings.userSpecifiedMangaDirectories += root
					forgetLegacyRoot(space, root)
				}
				when (space) {
					FavouriteSpace.NORMAL -> {
						recordNormalSelection(root)
						settings.mangaStorageDir = root
					}
					FavouriteSpace.PRIVATE -> prefs.edit {
						if (root == null) remove(KEY_PRIVATE_DOWNLOAD_ROOT) else putString(KEY_PRIVATE_DOWNLOAD_ROOT, root.path)
					}
				}
			}
		}
	}

	/** Explicit removal from Manage folders means this path should no longer be used even as legacy. */
	fun forgetRoot(root: File) = PrivateFavouritesIsolation.withSearchVisibilityMutationSync {
		forgetLegacyRoot(FavouriteSpace.NORMAL, root)
		forgetLegacyRoot(FavouriteSpace.PRIVATE, root)
	}

	fun privateUsesOwnRoot(): Boolean = prefs.contains(KEY_PRIVATE_DOWNLOAD_ROOT)

	// A second copy is a local read grant, never a portable preference or a write target.
	internal fun originalCopyGrant(id: Long) = File(context.noBackupFilesDir, "normal_original_$id")

	private fun other(space: FavouriteSpace) =
		if (space == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL

	/** Index projections use stored paths only. Opening or changing a file requires a physical check. */
	internal fun indexBoundary(space: FavouriteSpace, forDownloads: Boolean = false) = withDestinationMutationLock {
		fun path(file: File) = file.absoluteFile.normalize().path
		DownloadSpaceBoundary(
			readableRoots(space).map(::path),
			readableRoots(other(space)).map(::path),
			active = if (forDownloads) effectiveRoot(space)?.let(::path) else null,
			otherActive = if (forDownloads) effectiveRoot(other(space))?.let(::path) else null,
		)
	}

	internal fun physicalBoundary(space: FavouriteSpace, forDownloads: Boolean = false): DownloadSpaceBoundary? {
		val (own, foreign, active) = withDestinationMutationLock {
			Triple(readableRoots(space), readableRoots(other(space)),
				if (forDownloads) effectiveRoot(space) to effectiveRoot(other(space)) else null)
		}
		return DownloadSpaceBoundary.physical(own, foreign, context.cacheDir, active)
	}


	fun rootsOverlap(): Boolean {
		// Private following Normal is intentional and is explained separately in the UI. Warn only
		// when the user explicitly configured Private to the very same effective Normal directory.
		if (!privateUsesOwnRoot()) return false
		val normal = effectiveRoot(FavouriteSpace.NORMAL)?.canonicalOrAbsolute() ?: return false
		val privateRoot = configuredRoot(FavouriteSpace.PRIVATE)?.canonicalOrAbsolute() ?: return false
		return normal == privateRoot
	}

	private fun defaultNormalRoot(): File? {
		val external = context.getExternalFilesDir(DEFAULT_STORAGE_DIR_NAME)
		if (external != null && (external.isDirectory || external.mkdirs())) return external
		val internal = File(context.filesDir, DEFAULT_STORAGE_DIR_NAME)
		return internal.takeIf { it.isDirectory || it.mkdirs() }
	}

	private fun readLegacyRoots(space: FavouriteSpace): List<File> =
		prefs.getStringSet(legacyKey(space), emptySet()).orEmpty().map(::File)

	private fun rememberLegacyRoot(space: FavouriteSpace, root: File) {
		val key = legacyKey(space)
		val paths = prefs.getStringSet(key, emptySet()).orEmpty().toMutableSet()
		if (paths.add(root.path)) prefs.edit { putStringSet(key, paths) }
	}

	private fun forgetLegacyRoot(space: FavouriteSpace, root: File) {
		val key = legacyKey(space)
		val paths = prefs.getStringSet(key, emptySet()).orEmpty()
		val updated = paths.filterNotTo(LinkedHashSet()) { File(it).samePathAs(root) }
		if (updated.size != paths.size) prefs.edit { putStringSet(key, updated) }
	}

	private fun legacyKey(space: FavouriteSpace): String = when (space) {
		FavouriteSpace.NORMAL -> KEY_NORMAL_LEGACY_DOWNLOAD_ROOTS
		FavouriteSpace.PRIVATE -> KEY_PRIVATE_LEGACY_DOWNLOAD_ROOTS
	}


	private fun String.isLocalFolderName(): Boolean =
		equals("local", ignoreCase = true) || equals("lokal", ignoreCase = true)

	private fun File.samePathAs(other: File?): Boolean =
		other != null && canonicalOrAbsolute() == other.canonicalOrAbsolute()

	private fun File.canonicalOrAbsolute(): String = runCatching { canonicalPath }.getOrDefault(absolutePath)

	companion object {
		private fun unusedFallback(context: Context) = File(context.noBackupFilesDir, "unused_private_download_fallback")

		internal fun initializeUnusedFallback(context: Context) {
			// Only the fresh-install path can establish non-use. Settings backups cannot assert it.
			runCatching { unusedFallback(context).createNewFile() }
		}

		const val KEY_PRIVATE_DOWNLOAD_ROOT = "private_download_root"
		private const val KEY_NORMAL_LEGACY_DOWNLOAD_ROOTS = "normal_download_legacy_roots"
		private const val KEY_PRIVATE_LEGACY_DOWNLOAD_ROOTS = "private_download_legacy_roots"
		private const val DEFAULT_STORAGE_DIR_NAME = "manga"
	}
}
