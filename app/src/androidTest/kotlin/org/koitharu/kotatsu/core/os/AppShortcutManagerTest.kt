package org.koitharu.kotatsu.core.os

import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.os.Build
import androidx.core.content.getSystemService
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.history.data.HistoryRepository
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class AppShortcutManagerTest {

	@get:Rule
	var hiltRule = HiltAndroidRule(this)

	@Inject
	lateinit var historyRepository: HistoryRepository

	@Inject
	lateinit var appShortcutManager: AppShortcutManager

	@Inject
	lateinit var database: MangaDatabase

	@Before
	fun setUp() {
		hiltRule.inject()
		database.clearAllTables()
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
			val context = InstrumentationRegistry.getInstrumentation().targetContext
			context.getSystemService<ShortcutManager>()?.removeAllDynamicShortcuts()
		}
	}

	@Test
	fun testUpdateShortcuts() = runTest {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
			return@runTest
		}
		awaitUpdate()
		assertTrue(getShortcuts().isEmpty())
		val book = SampleData.mangaDetails
		val hidden = HistoryEntity(book.id, 1, 2, SampleData.chapter.id, 99, 0f, .8f, 0, 10, 1)
		database.getMangaDao().upsert(book.toEntity())
		database.getHistoryDao().insert(hidden)
		awaitUpdate()
		assertTrue(getShortcuts().isEmpty())
		historyRepository.addOrUpdate(
			manga = SampleData.mangaDetails,
			chapterId = SampleData.chapter.id,
			page = 4,
			scroll = 2,
			percent = 0.3f,
			force = false,
			space = FavouriteSpace.NORMAL,
		)
		awaitUpdate()

		val shortcuts = getShortcuts()
		assertEquals(1, shortcuts.size)
		database.getHistoryDao().delete(book.id, 0)
		awaitUpdate()
		assertTrue(getShortcuts().isEmpty())
		assertEquals(hidden, database.getHistoryDao().find(book.id, 1))
	}

	private fun getShortcuts(): List<ShortcutInfo> {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val manager = checkNotNull(context.getSystemService<ShortcutManager>())
		return manager.dynamicShortcuts
	}

	private suspend fun awaitUpdate() {
		appShortcutManager.onInvalidated(emptySet())
		appShortcutManager.await()
	}
}
