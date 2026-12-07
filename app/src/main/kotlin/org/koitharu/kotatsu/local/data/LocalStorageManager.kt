package org.koitharu.kotatsu.local.data

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import androidx.core.net.toFile
import dagger.Reusable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.Cache
import org.koitharu.kotatsu.core.LocalizedAppContext
import org.koitharu.kotatsu.core.exceptions.NonFileUriException
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.computeSize
import org.koitharu.kotatsu.core.util.ext.getStorageName
import org.koitharu.kotatsu.core.util.ext.isFileUri
import org.koitharu.kotatsu.core.util.ext.isReadable
import org.koitharu.kotatsu.core.util.ext.isWriteable
import org.koitharu.kotatsu.core.util.ext.resolveFile
import org.koitharu.kotatsu.core.util.ext.takeIfWriteable
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.parsers.util.mapToSet
import java.io.File
import javax.inject.Inject

private const val DIR_NAME = "manga"
private const val NOMEDIA = ".nomedia"
private const val CACHE_DISK_PERCENTAGE = 0.02
private const val CACHE_SIZE_MIN: Long = 10 * 1024 * 1024 // 10MB
private const val CACHE_SIZE_MAX: Long = 250 * 1024 * 1024 // 250MB

@Reusable
class LocalStorageManager @Inject constructor(
    @LocalizedAppContext private val context: Context,
    private val settings: AppSettings,
    private val downloadDestinationStore: DownloadDestinationStore,
) {

	val contentResolver: ContentResolver
		get() = context.contentResolver

	@WorkerThread
	fun createHttpCache(): Cache {
		val directory = File(context.externalCacheDir ?: context.cacheDir, "http")
		directory.mkdirs()
		val maxSize = calculateDiskCacheSize(directory)
		return Cache(directory, maxSize)
	}

	suspend fun computeCacheSize(cache: CacheDir) = withContext(Dispatchers.IO) {
		val dirs = getCacheDirs(cache.dir)
		if (cache == CacheDir.PAGES) {
			// Include leftover disposable pages from the discontinued Reader experiment.
			dirs += getCacheDirs(OBSOLETE_LOCAL_READER_PAGES)
		}
		dirs.sumOf { it.computeSize() }
	}

	suspend fun computeCacheSize() = withContext(Dispatchers.IO) {
		getCacheDirs().sumOf { it.computeSize() }
	}

	suspend fun computeStorageSize() = withContext(Dispatchers.IO) {
		getConfiguredStorageDirs().sumOf { it.computeSize() }
	}

	suspend fun computeAvailableSize() = runInterruptible(Dispatchers.IO) {
		getConfiguredStorageDirs().mapToSet { it.freeSpace }.sum()
	}

	suspend fun clearCache(cache: CacheDir) = runInterruptible(Dispatchers.IO) {
		val dirs = getCacheDirs(cache.dir)
		if (cache == CacheDir.PAGES) {
			// Clear old Reader-only extracts along with Pages Cache on upgraded installs.
			dirs += getCacheDirs(OBSOLETE_LOCAL_READER_PAGES)
		}
		dirs.forEach { it.deleteRecursively() }
	}

	suspend fun getReadableDirs(): List<File> = runInterruptible(Dispatchers.IO) {
		getConfiguredStorageDirs()
			.filter { it.isReadable() }
	}

	suspend fun getConfiguredDirs(): Set<File> = runInterruptible(Dispatchers.IO) {
		getConfiguredStorageDirs()
	}

	/** Index maintenance must distinguish registration from current accessibility. */
	internal suspend fun getIndexRoots(): LocalIndexRoots = runInterruptible(Dispatchers.IO) {
		val applicationRoots = getApplicationStorageCandidates()
		applicationRoots.forEach { if (!it.exists()) it.mkdirs() }
		val configured = downloadDestinationStore.withDestinationMutationLock {
			applicationRoots.addAll(settings.configuredMangaDirectories)
			for (space in FavouriteSpace.entries) {
				// This owner returns active and legacy paths even when their storage is offline.
				applicationRoots.addAll(downloadDestinationStore.readableRoots(space))
			}
			applicationRoots.mapTo(LinkedHashSet()) { it.absoluteFile.normalize() }
		}
		val readable = configured.filterTo(LinkedHashSet()) { it.isDirectory && it.isReadable() }
		LocalIndexRoots(configured, readable)
	}

	suspend fun getWriteableDirs(): List<File> = runInterruptible(Dispatchers.IO) {
		getConfiguredStorageDirs()
			.filter { it.isWriteable() }
	}

	suspend fun getDefaultWriteableDir(): File? = runInterruptible(Dispatchers.IO) {
		val preferredDir = settings.mangaStorageDir?.takeIfWriteable()
		preferredDir ?: getFallbackStorageDir()?.takeIfWriteable()
	}

	suspend fun getApplicationStorageDirs(): Set<File> = runInterruptible(Dispatchers.IO) {
		getAvailableStorageDirs()
	}

	suspend fun resolveUri(uri: Uri): File = runInterruptible(Dispatchers.IO) {
		if (uri.isFileUri()) {
			uri.toFile()
		} else {
			uri.resolveFile(context) ?: throw NonFileUriException(uri)
		}
	}

	suspend fun setDirIsNoMedia(dir: File) = runInterruptible(Dispatchers.IO) {
		File(dir, NOMEDIA).createNewFile()
	}

	fun takePermissions(uri: Uri) {
		val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
		runCatching {
			contentResolver.takePersistableUriPermission(uri, rwFlags)
		}.recoverCatching {
			contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
		}
	}

	fun isOnExternalStorage(file: File): Boolean {
		return !file.absolutePath.contains(context.packageName)
	}

	fun hasExternalStoragePermission(isReadOnly: Boolean): Boolean {
		return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
			Environment.isExternalStorageManager()
		} else {
			val permission = if (isReadOnly) {
				Manifest.permission.READ_EXTERNAL_STORAGE
			} else {
				Manifest.permission.WRITE_EXTERNAL_STORAGE
			}
			ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
		}
	}

	suspend fun getDirectoryDisplayName(dir: File, isFullPath: Boolean): String = runInterruptible(Dispatchers.IO) {
		val packageName = context.packageName
		if (dir.absolutePath.contains(packageName)) {
			dir.getStorageName(context)
		} else if (isFullPath) {
			dir.path
		} else {
			dir.name
		}
	}

	@WorkerThread
	private fun getConfiguredStorageDirs(): MutableSet<File> {
		val set = getAvailableStorageDirs()
		set.addAll(settings.userSpecifiedMangaDirectories)
		// Keep the legacy AppSettings destination for users who selected it before custom targets were
		// mirrored into the directory list.
		settings.mangaStorageDir?.let(set::add)
		// Destination history is intentionally retained outside AppSettings because that getter hides
		// temporarily disconnected paths. Only add roots that are readable right now so storage-size
		// calculations and scans never walk an offline SD card; once it is mounted again it rejoins
		// automatically without moving any files.
		for (space in listOf(FavouriteSpace.NORMAL, FavouriteSpace.PRIVATE)) {
			for (root in downloadDestinationStore.readableRoots(space)) {
				if (runCatching { root.isReadable() }.getOrDefault(false)) set.add(root)
			}
		}
		return set
	}

	@WorkerThread
	private fun getApplicationStorageCandidates(): MutableSet<File> {
		val result = LinkedHashSet<File>()
		result += File(context.filesDir, DIR_NAME)
		context.getExternalFilesDirs(DIR_NAME).filterNotNullTo(result)
		return result
	}

	@WorkerThread
	private fun getAvailableStorageDirs(): MutableSet<File> =
		getApplicationStorageCandidates().apply { retainAll { it.exists() || it.mkdirs() } }

	@WorkerThread
	private fun getFallbackStorageDir(): File? {
		return context.getExternalFilesDir(DIR_NAME) ?: File(context.filesDir, DIR_NAME).takeIf {
			it.exists() || it.mkdirs()
		}
	}

	@WorkerThread
	private fun getCacheDirs(subDir: String): MutableSet<File> {
		val result = LinkedHashSet<File>()
		result += File(context.cacheDir, subDir)
		context.externalCacheDirs.mapNotNullTo(result) {
			File(it ?: return@mapNotNullTo null, subDir)
		}
		return result
	}

	@WorkerThread
	private fun getCacheDirs(): MutableSet<File> {
		val result = LinkedHashSet<File>()
		result += context.cacheDir
		context.externalCacheDirs.filterNotNullTo(result)
		return result
	}

    private companion object {
        const val OBSOLETE_LOCAL_READER_PAGES = "local_reader_pages"
    }

	private fun calculateDiskCacheSize(cacheDirectory: File): Long {
		return try {
			val cacheDir = StatFs(cacheDirectory.absolutePath)
			val size = CACHE_DISK_PERCENTAGE * cacheDir.blockCountLong * cacheDir.blockSizeLong
			return size.toLong().coerceIn(CACHE_SIZE_MIN, CACHE_SIZE_MAX)
		} catch (_: Exception) {
			CACHE_SIZE_MIN
		}
	}
}
