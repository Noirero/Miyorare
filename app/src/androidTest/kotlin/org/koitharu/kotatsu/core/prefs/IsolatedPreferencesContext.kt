package org.koitharu.kotatsu.core.prefs

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import java.io.Closeable
import java.io.File
import java.util.UUID

/** Keep each named store separate: AppSettings clears obsolete credentials on construction. */
internal class IsolatedPreferencesContext(base: Context) : ContextWrapper(base), Closeable {
	private val prefix = "test_${UUID.randomUUID()}_"
	private val files = mutableMapOf<SharedPreferences, String>()
	private val isolatedDir = File(base.cacheDir, prefix)

	override fun getNoBackupFilesDir(): File = isolatedDir.apply { mkdirs() }

	override fun deleteSharedPreferences(name: String): Boolean = baseContext.deleteSharedPreferences(prefix + name)

	val defaultPreferences: SharedPreferences
		get() = PreferenceManager.getDefaultSharedPreferences(this)

	override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
		val file = prefix + name
		return super.getSharedPreferences(file, mode).also { files[it] = file }
	}

	fun fileFor(prefs: SharedPreferences) = File(dataDir, "shared_prefs/${files.getValue(prefs)}.xml")

	override fun close() {
		for ((prefs, file) in files) {
			// Wait for outstanding apply() writes before deleting the test file.
			check(prefs.edit().clear().commit())
			baseContext.deleteSharedPreferences(file)
		}
		check(isolatedDir.deleteRecursively())
	}
}
