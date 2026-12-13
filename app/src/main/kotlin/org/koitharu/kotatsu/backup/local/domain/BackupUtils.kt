package org.koitharu.kotatsu.backup.local.domain

import android.content.Context
import androidx.annotation.CheckResult
import org.koitharu.kotatsu.R
import java.io.File
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BackupUtils {

	private const val DIR_BACKUPS = "backups"
	const val MIME_TYPE = "application/zip"
	const val FILE_EXTENSION = ".bk.zip"

	private val dateTimeFormat
		get() = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT)

	@CheckResult
	fun createTempFile(context: Context): File {
		val dir = getAppBackupDir(context)
		dir.mkdirs()
		return File(dir, generateFileName(context))
	}

	fun getAppBackupDir(context: Context): File = context.run {
		getExternalFilesDir(DIR_BACKUPS) ?: File(filesDir, DIR_BACKUPS)
	}

	fun parseBackupDateTime(fileName: String): Date? = try {
		val token = fileName.substringAfterLast('_').removeSuffix(FILE_EXTENSION)
		if (fileName.endsWith(FILE_EXTENSION) && token.matches(Regex("[0-9]{8}-[0-9]{4}"))) {
			dateTimeFormat.apply { isLenient = false }.parse(token)
		} else null
	} catch (_: ParseException) {
		null
	}

	internal fun filePrefix(context: Context) = context.getString(R.string.app_name).replace(' ', '_').lowercase(Locale.ROOT) + "_"

	fun generateFileName(context: Context): String = buildString {
		append(filePrefix(context))
		append(dateTimeFormat.format(Date()))
		append(FILE_EXTENSION)
	}
}
