package org.koitharu.kotatsu.filter.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.core.util.ext.observeChanges
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.io.File
import javax.inject.Inject

@Reusable
class SavedFiltersRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun observeAll(source: MangaSource): Flow<List<PersistableFilter>> = getPrefs(source).observeChanges()
        .onStart { emit(null) }
        .map {
            getAll(source)
        }.distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    suspend fun getAll(source: MangaSource): List<PersistableFilter> = withContext(Dispatchers.Default) {
        readFilters(getPrefs(source))
    }

    private fun readFilters(prefs: SharedPreferences): List<PersistableFilter> =
        prefs.all.mapNotNull { (key, value) ->
            if (!key.startsWith(FILTER_PREFIX) || value !is String) return@mapNotNull null
            try {
                Json.decodeFromString<PersistableFilter>(value).copy(id = key.removePrefix(FILTER_PREFIX))
            } catch (e: SerializationException) {
                e.printStackTraceDebug()
                null
            }
        }

    suspend fun save(
        source: MangaSource,
        name: String,
        filter: MangaListFilter,
        sortOrder: String?,
    ): PersistableFilter = withContext(Dispatchers.Default) {
        val persistableFilter = PersistableFilter(
            name = name,
            source = source,
            filter = filter,
            sortOrder = sortOrder,
        )
        val prefs = getPrefs(source)
        synchronized(writeLock) {
            // The dialog's list may not have observed a previous save yet.
            readFilters(prefs).firstOrNull { it.name.equals(name, ignoreCase = true) } ?: run {
                prefs.edit(commit = true) {
                    putString(FILTER_PREFIX + persistableFilter.id, Json.encodeToString(persistableFilter))
                }
                persistableFilter
            }
        }
    }

    suspend fun delete(source: MangaSource, id: String) = withContext(Dispatchers.Default) {
        val prefs = getPrefs(source)
        synchronized(writeLock) {
            prefs.edit(commit = true) { remove(FILTER_PREFIX + id) }
        }
    }

    private fun getPrefs(source: MangaSource): SharedPreferences {
        val key = source.name.replace(File.separatorChar, '$')
        return context.getSharedPreferences(key, Context.MODE_PRIVATE)
    }

    private companion object {

        const val FILTER_PREFIX = "__pf_"

        val writeLock = Any()
    }
}
