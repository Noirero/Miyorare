package org.koitharu.kotatsu.local.files

import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.local.data.index.FileReference
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.domain.model.LocalManga
import java.io.File
import java.util.UUID
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class DeviceFilesTest {
	@get:Rule val hilt = HiltAndroidRule(this)
	@Inject lateinit var files: DeviceFiles
	@Inject lateinit var index: LocalMangaIndex
	@Inject lateinit var db: MangaDatabase
	@Inject lateinit var manga: MangaDataRepository
	private lateinit var root: File
	private val id = UUID.randomUUID().mostSignificantBits
	private val remoteId = UUID.randomUUID().mostSignificantBits
	private val normal = FavouriteSpace.NORMAL.dbValue
	private val privateSpace = FavouriteSpace.PRIVATE.dbValue

	@Before fun setup() {
		hilt.inject()
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		root = File(context.cacheDir, "files-$id").canonicalFile
		check(root.mkdir())
	}

	@After fun cleanup() = runBlocking(Dispatchers.IO) {
		index.delete(id)
		db.getFavouriteDownloadIndexDao().delete(normal, remoteId)
		index.delete(remoteId)
		for (space in listOf(normal, privateSpace)) db.getFavouriteDownloadIndexDao().delete(space, id)
		val dao = db.getMangaDao()
		dao.delete(listOfNotNull(dao.find(id)?.manga, dao.find(remoteId)?.manga))
		root.deleteRecursively()
		Unit
	}

	@Test fun moveTrashAndUndoKeepOtherSpaceAndWaitForScan() = runBlocking(Dispatchers.IO) {
		val a = root.child("first.txt").apply { writeText("data") }
		val b = root.child("second.txt")
		val secret = root.child("private.cbz").apply { writeText("secret") }
		val access = FileAccess(listOf(root), setOf(secret))
		val url = a.toUri().toString()
		index.put(LocalManga(SampleData.manga.copy(id = id, url = url, publicUrl = url, source = LocalMangaSource), a))
		val dao = db.getFavouriteDownloadIndexDao()
		dao.upsert(listOf(FavouriteDownloadIndexEntity(id, normal, a.path),
			FavouriteDownloadIndexEntity(id, privateSpace, secret.path)))
		fun refs(file: File) = listOf(FileReference(FileReference.Kind.LOCAL, id, file.path),
			FileReference(FileReference.Kind.NORMAL, id, file.path))
		suspend fun assertPath(file: File?) {
			assertEquals(file?.path, db.getLocalMangaIndexDao().findPath(id))
			assertEquals(file?.path, dao.findEntry(normal, id)?.path)
			assertEquals(secret.path, dao.findEntry(privateSpace, id)?.path)
		}
		assertTrue(runCatching { files.reconcile(Change(a, b), refs(a), access) }.isFailure)
		assertPath(a)
		var stored: File? = null
		val ops = FileOperations(access, { error("Unexpected collision") }, after = {
			stored = it.trashed
			files.reconcile(it, refs(it.source ?: b), access)
		})
		ops.paste(access.item(a), b, cut = true)
		assertPath(b)
		ops.trash(access.item(b))
		assertPath(null)
		ops.restore(requireNotNull(stored), b)
		assertPath(b)
		assertEquals("data", b.readText())
	}

	@Test fun hiddenSearchCopyReplaceAndPermissionDenial() = runBlocking(Dispatchers.IO) {
		val secret = root.child(".private").apply { writeText("secret") }
		val access = FileAccess(listOf(root), setOf(secret))
		repeat(1000) { root.child("$it.txt").createNewFile() }
		assertEquals(1000, access.list(root, hidden = true).size)
		assertTrue(access.list(root, "private", hidden = true).isEmpty())
		val source = root.child("1.txt").apply { writeText("test") }
		val dest = root.child("2.txt")
		val ops = FileOperations(access, { Collision.REPLACE })
		ops.paste(access.item(source), dest, false)
		assertEquals("test", dest.readText())
		assertTrue(runCatching { ops.paste(access.item(source), secret, false) }.isFailure)
		assertTrue(runCatching { FileAccess(listOf(root)) { false }.list(root) }.isFailure)
		assertEquals("secret", secret.readText())
	}

	@Test fun deletingAliasedCopyRetainsNormalOwnerAndHidesNewlyPrivateTrash() = runBlocking(Dispatchers.IO) {
		val first = root.child("first.txt").apply { writeText("same") }
		val other = root.child("second.txt").apply { writeText("same") }
		val access = FileAccess(listOf(root))
		val url = other.toUri().toString()
		val local = SampleData.manga.copy(id = id, url = url, publicUrl = url, source = LocalMangaSource)
		index.put(LocalManga(local, other))
		manga.storeManga(SampleData.manga.copy(id = remoteId, chapters = null), replaceExisting = false)
		index.registerDownloadAlias(remoteId, id, first)
		val dao = db.getFavouriteDownloadIndexDao()
		dao.upsert(FavouriteDownloadIndexEntity(remoteId, normal, first.path))
		val refs = listOf(
			FileReference(FileReference.Kind.NORMAL, remoteId, first.path),
			FileReference(FileReference.Kind.ALIAS, remoteId, first.path, index.fileAliases().getValue(remoteId)),
		)
		val ops = FileOperations(access, { error("Unexpected collision") }, after = { change ->
			files.reconcile(change, refs, access)
			val item = TrashItem(first, requireNotNull(change.trashed), refs)
			assertTrue(item.visible(access))
			assertFalse(item.visible(FileAccess(listOf(root), privateIds = setOf(id))))
			assertFalse(item.visible(FileAccess(listOf(root), privateIds = setOf(remoteId))))
		})
		ops.trash(access.item(first))
		assertEquals(other.path, db.getLocalMangaIndexDao().findPath(id))
		assertEquals(other.path, dao.findEntry(normal, remoteId)?.path)
		assertEquals(other.path, index.fileAliases().getValue(remoteId).path)
	}
}
