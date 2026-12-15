package org.koitharu.kotatsu.filter.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaListFilter

class SavedFiltersRepositoryTest {
    @Test
    fun collidingNamesSurviveReopeningAndIndependentDeletionWithNewAndLegacyKeys() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = MangaSource("filter_test_${System.nanoTime()}")
        val prefs = context.getSharedPreferences(source.name, Context.MODE_PRIVATE)
        val first = MangaListFilter.EMPTY.copy(author = "First")
        val second = MangaListFilter.EMPTY.copy(author = "Second")
        try {
            for (legacy in listOf(false, true)) {
                val writer = SavedFiltersRepository(context)
                if (legacy) {
                    val json = Json.encodeToString(PersistableFilter("Aa", source, first))
                    assertTrue(prefs.edit().putString("__pf_2112", json).commit())
                } else {
                    writer.save(source, "Aa", first, null)
                }
                writer.save(source, "BB", second, "UPDATED")
                writer.save(source, "aa", second, null)
                val reader = SavedFiltersRepository(context)
                val saved = reader.getAll(source).associateBy { it.name }
                assertEquals(setOf("Aa", "BB"), saved.keys)
                assertEquals(first, saved.getValue("Aa").filter)
                assertEquals(second, saved.getValue("BB").filter)
                assertEquals("UPDATED", saved.getValue("BB").sortOrder)
                reader.delete(source, saved.getValue("BB").id)
                assertEquals("Aa", reader.getAll(source).single().name)
                reader.delete(source, saved.getValue("Aa").id)
                assertTrue(prefs.all.isEmpty())
            }
        } finally {
            context.deleteSharedPreferences(source.name)
        }
    }
}
