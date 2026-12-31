package org.koitharu.kotatsu.backup.local.data

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import java.io.File
import java.io.IOException
import java.nio.file.Files

private val names = listOf(LIVE, NORMAL_COPY)
private val suffixes = PARTS + "-shm"

internal fun isRestorePart(name: String) = names.any { base -> suffixes.any { name == base + it } }

/**
 * The transport supplies neither a reliable format discriminator nor the old owner's credentials.
 * Keep the input (including sidecars) in credential-protected, backup-excluded app storage, even
 * after recovery. Only the disposable working directory can be removed by this code.
 */
internal class RestoreQuarantine private constructor(private val dir: File) {
	enum class State { INCOMPLETE, HELD, AVAILABLE, NORMAL_ONLY, RECOVERED }

	private val received = dir.resolve("received")
	private val installed = dir.resolve("installed")
	private val recovered = dir.resolve("recovered")
	private var failed = false

	fun state() = when {
		recovered.isFile -> State.RECOVERED
		!received.isFile -> State.INCOMPLETE
		!installed.isFile -> State.HELD
		dir.resolve("normal-only").isFile -> State.NORMAL_ONLY
		else -> State.AVAILABLE
	}

	fun receive(name: String, data: ParcelFileDescriptor, size: Long) {
		require(isRestorePart(name))
		val part = dir.resolve(name)
		// Consume duplicate entries too, but never replace a previously received part.
		val output = try {
			check(size >= 0 && part.createNewFile())
			Os.chmod(part.path, 384) // 0600
			part.outputStream()
		} catch (_: Exception) {
			failed = true
			null
		}
		try {
			output.use {
				ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(data.fileDescriptor)).use { input ->
					var remaining = size
					val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
					while (remaining > 0) {
						val count = input.read(bytes, 0, minOf(remaining, bytes.size.toLong()).toInt())
						if (count <= 0) {
							failed = true
							break
						}
						try {
							output?.write(bytes, 0, count)
						} catch (_: IOException) {
							failed = true
						}
						remaining -= count
					}
					output?.fd?.sync()
				}
			}
		} catch (_: IOException) {
			failed = true
		}
	}

	private fun source(): File {
		val base = names.single { base -> suffixes.any { dir.resolve(base + it).exists() } }
		return dir.resolve(base).also { check(it.isFile && it.length() > 0) }
	}

	fun finish(context: Context, target: File) {
		if (failed) return
		try {
			val source = source()
			check(received.createNewFile())
			workingCopy(context) { work ->
				val copies = DatabaseCopies(context)
				val checked = work.resolve("checked")
				val version = copies.copyAndValidate(source, checked)
				val normal = work.resolve("normal")
				var hasRecovery = false
				copies.projectNormal(checked, normal) { db ->
					checkProjection(db, version)
					hasRecovery = db.query(
						"""SELECT 1 FROM original.favourite_categories WHERE space = 1 AND deleted_at = 0
							UNION ALL SELECT 1 FROM original.reader_journey_chapters WHERE space = 2
							UNION ALL SELECT 1 FROM original.reader_journey_profile WHERE carried_xp > 0 LIMIT 1""",
					).use { it.moveToFirst() }
				}
				target.parentFile?.mkdirs()
				check(suffixes.none { File(target.path + it).exists() })
				// Android app domains can rename their files but may not create hard links.
				// Use the default no-replace move on the same app filesystem.
				Files.move(normal.toPath(), target.toPath())
				if (!hasRecovery) dir.resolve("normal-only").createNewFile()
				installed.createNewFile()
			}
		} catch (_: Exception) {
			// A failed Android restore callback can cause framework cleanup of the entire app.
			// Keep the batch and expose only generic status in Private settings.
		}
	}

	/** Never attach a transport database to the user's live connection. */
	suspend fun recover(
		context: Context,
		destination: MangaDatabase,
		security: PrivateFavouritesSecurityStore,
		unlocked: () -> Boolean,
	): Boolean {
		// A queued request must not inherit a new grant, even if the same method is selected again.
		val revision = security.revision
		fun authorized() = security.protection != PrivateFavouritesProtection.NONE &&
			security.permitsLegacyExport(unlocked) && security.revision == revision
		return recoveryLock.withLock { recoverAuthorized(context, destination, ::authorized) }
	}

	private suspend fun recoverAuthorized(
		context: Context,
		destination: MangaDatabase,
		authorized: () -> Boolean,
	): Boolean =
		try {
			check(authorized() && state() in listOf(State.HELD, State.AVAILABLE))
			workingCopy(context) { work ->
				val copies = DatabaseCopies(context)
				val checked = work.resolve("checked")
				copies.copyAndValidate(source(), checked)
				val db = copies.openCopy(checked)
				try {
					destination.recoverPrivateRows(db, dir.name, authorized)
				} finally {
					db.close()
				}
			}
			recovered.createNewFile()
		} catch (cancel: CancellationException) {
			throw cancel
		} catch (_: Exception) {
			false
		}

	private inline fun workingCopy(context: Context, block: (File) -> Unit) {
		val work = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "restore-work-").toFile()
		try {
			block(work)
		} finally {
			work.deleteRecursively()
		}
	}

	companion object {
		private val recoveryLock = Mutex()
		private fun root(context: Context) = context.noBackupFilesDir.resolve("android-restore")

		fun start(context: Context): RestoreQuarantine {
			val root = root(context)
			check(root.mkdirs() || root.isDirectory)
			Os.chmod(root.path, 448) // 0700
			return RestoreQuarantine(Files.createTempDirectory(root.toPath(), "batch-").toFile())
		}

		fun list(context: Context) = root(context).listFiles().orEmpty()
			.filter { it.isDirectory && it.name.startsWith("batch-") }
			.sortedBy { it.name }
			.map { RestoreQuarantine(it) }
	}
}

// Run while the validated scratch copy is attached. Fail closed on ambiguous ownership even if
// the current export projection happens to include a shared title or an old unscoped history row.
private fun checkProjection(db: SupportSQLiteDatabase, version: Int) {
	if (version in 40..50) {
		db.query("SELECT 1 FROM main.history LIMIT 1").use { check(!it.moveToFirst()) }
	}
	db.query(
		"""SELECT manga_id FROM (
			SELECT manga_id FROM original.private_favourites
			UNION SELECT manga_id FROM original.history WHERE space != 0
			UNION SELECT manga_id FROM original.chapter_progress WHERE space != 0
			UNION SELECT manga_id FROM original.reader_journey_chapters WHERE space = 1
		) INTERSECT SELECT manga_id FROM (
			SELECT manga_id FROM main.manga UNION SELECT manga_id FROM main.reader_journey_chapters
		) LIMIT 1""",
	).use { check(!it.moveToFirst()) }
}
