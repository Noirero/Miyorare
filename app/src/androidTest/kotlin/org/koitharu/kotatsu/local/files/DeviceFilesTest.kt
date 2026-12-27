package org.koitharu.kotatsu.local.files

import android.Manifest
import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.net.toUri
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.google.android.material.button.MaterialButton
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.actionText
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.DownloadedContentClassifier
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.library.SmartLocalLibrary
import org.koitharu.kotatsu.local.ui.LocalListFragment
import org.koitharu.kotatsu.search.ui.MangaListActivity
import org.koitharu.kotatsu.settings.compose.MiyorareTheme
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class DeviceFilesTest {
	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	@Inject lateinit var destinations: DownloadDestinationStore
	@Inject lateinit var storage: LocalStorageManager
	@Inject lateinit var policy: NormalFilePolicy
	@Inject lateinit var library: SmartLocalLibrary
	@Inject lateinit var index: LocalMangaIndex
	@Inject lateinit var classifier: DownloadedContentClassifier
	@Inject lateinit var db: MangaDatabase
	@Inject lateinit var manga: MangaDataRepository
	@Inject @BaseHttpClient lateinit var baseHttpClient: Provider<OkHttpClient>
	private lateinit var root: File
	private val id = UUID.randomUUID().mostSignificantBits
	private val remoteId = UUID.randomUUID().mostSignificantBits
	private val normal = FavouriteSpace.NORMAL.dbValue
	private val privateSpace = FavouriteSpace.PRIVATE.dbValue
	private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val prefs get() = PreferenceManager.getDefaultSharedPreferences(app)
	private val phone get() = root.child("phone")
	private val card get() = root.child("card")
	private var available: () -> Boolean = { true }
	private var rename: (File, File) -> Boolean = File::renameTo
	private val device by lazy {
		object : DeviceVolumes(app, storage) {
			override fun mounted() = listOf(phone, card)
			override fun permitted() = available()
			override fun rename(from: File, to: File) = this@DeviceFilesTest.rename.invoke(from, to)
		}
	}
	private fun manager() = DeviceFiles(app, storage, destinations, db, index, library, policy, device)
	private var previous: Map<String, String?> = emptyMap()

	private suspend fun DeviceFiles.perform(action: suspend FileOperations.() -> Unit) =
		operate({ _, _ -> error("Unexpected conflict") }, {}, action)

	private fun chapter(folder: File, name: String) = folder.child(name).apply {
		ZipOutputStream(outputStream()).use { zip ->
			zip.putNextEntry(ZipEntry("1.jpg"))
			zip.write(byteArrayOf(1, 2, 3))
		}
	}

	private fun title(folder: File, identity: Long = id): File {
		check(folder.mkdirs())
		val chapter = chapter(folder, "01.cbz")
		val source = MangaSource("MIHON_424242")
		val remote = SampleData.manga.copy(id = identity, source = source,
			chapters = listOf(SampleData.chapter.copy(id = 101L, source = source)))
		folder.child("index.json").writeText(MangaIndex(null).apply {
			setMangaInfo(remote)
			addChapter(IndexedValue(0, remote.chapters!!.single()), chapter.name)
		}.toString())
		return folder
	}

	private suspend fun own(folder: File) {
		val local = LocalMangaParser(folder).getManga(true)
		assertEquals(id, local.manga.id)
		index.put(local)
		db.getFavouriteDownloadIndexDao().upsert(FavouriteDownloadIndexEntity(id, normal, folder.path))
	}

	@Before fun setup() {
		hilt.inject()
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		root = File(context.cacheDir, "files-$id").canonicalFile
		check(root.mkdir())
		check(phone.mkdir() && card.mkdir())
		previous = listOf(AppSettings.KEY_LOCAL_STORAGE, DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT)
			.associateWith { prefs.getString(it, null) }
		PrivateFavouritesIsolation.withSearchVisibilityMutationSync {
			check(prefs.edit().putString(AppSettings.KEY_LOCAL_STORAGE, phone.path)
				.putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, phone.child("private").path).commit())
		}
	}

	@After fun cleanup() = runBlocking(Dispatchers.IO) {
		PrivateFavouritesIsolation.withSearchVisibilityMutationSync {
			check(prefs.edit().apply { previous.forEach { (key, value) -> putString(key, value) } }.commit())
		}
		index.delete(id)
		db.getFavouriteDownloadIndexDao().delete(normal, remoteId)
		index.delete(remoteId)
		for (space in listOf(normal, privateSpace)) db.getFavouriteDownloadIndexDao().delete(space, id)
		val dao = db.getMangaDao()
		dao.delete(listOfNotNull(dao.find(id)?.manga, dao.find(remoteId)?.manga))
		val journal = FileJournal(device.records)
		for (file in journal.entries()) {
			val change = journal.read(file).change
			if (listOfNotNull(change.source, change.target).any { it.under(root) }) check(file.delete())
		}
		root.deleteRecursively()
		Unit
	}

	@Test fun missingAndDeniedPermissionsKeepFolderPickerAvailable() {
		val all = Manifest.permission.MANAGE_EXTERNAL_STORAGE
		val legacy = Manifest.permission.WRITE_EXTERNAL_STORAGE
		assertNull(storagePermission(35, arrayOf(legacy)))
		assertNull(storagePermission(29, null))
		assertEquals(legacy, storagePermission(29, arrayOf(legacy)))
		assertEquals(all, storagePermission(30, arrayOf(all)))
		assertEquals(SecureFlagPolicy.Inherit, fileManagerDialog(false).securePolicy)
		assertEquals(SecureFlagPolicy.SecureOn, fileManagerDialog(true).securePolicy)
		val app = InstrumentationRegistry.getInstrumentation().targetContext
		val permission = mutableStateOf<String?>(null)
		val attempted = mutableStateOf(false)
		var picked = 0
		ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
			scenario.onActivity { host ->
				host.setContent {
					MiyorareTheme {
						FileAccessPrompt(permission.value, attempted.value, {
							assertEquals(all, it)
							attempted.value = true
						}, { picked++ })
					}
				}
			}
			val allow = compose.onNodeWithText(app.getString(R.string.fm_allow))
			val folder = compose.onNodeWithText(app.getString(R.string.fm_pick_folder))
			compose.onNodeWithText(app.getString(R.string.fm_permission_missing)).assertExists()
			allow.assertDoesNotExist()
			folder.performClick()
			compose.runOnIdle { permission.value = all }
			allow.performClick()
			compose.onNodeWithText(app.getString(R.string.fm_permission_denied)).assertExists()
			folder.performClick()
			compose.runOnIdle { assertEquals(2, picked) }
		}
	}

	@Test fun localTitleStaysBelowToolbarAndActionsFollowCustomRedAndEmerald() {
		val app = InstrumentationRegistry.getInstrumentation().targetContext
		// Hilt's test application skips startup. Resolve the real singleton off the UI thread
		// before MangaListActivity injects its source repository.
		baseHttpClient.get()
		runCatching { WorkManager.getInstance(app) }.getOrElse { WorkManager.initialize(app, Configuration.Builder().build()) }
		val prefs = PreferenceManager.getDefaultSharedPreferences(app)
		val before = listOf(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
			MiyorareAppearance.KEY_CUSTOM_ACCENT, MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE)
			.associateWith { prefs.getString(it, null) }
		val colors = mutableSetOf<Int>()
		try {
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				prefs.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
					.putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
					.putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#FC0000")
					.putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
					.commit()
				val intent = Intent(app, MangaListActivity::class.java).putExtra(AppRouter.KEY_SOURCE, LocalMangaSource.name)
				ActivityScenario.launch<MangaListActivity>(intent).use { scenario ->
					fun awaitPage(collection: Boolean) {
						compose.waitUntil(15_000) {
							var ready = false
							scenario.onActivity { host ->
								val local = host.supportFragmentManager.findFragmentById(R.id.container) as? LocalListFragment
								val id = if (collection) R.id.editText_search else R.id.button_open_collection
								ready = local != null && local.collectionVisible == collection &&
									local.recyclerView?.findViewById<View>(id)?.isLaidOut == true
							}
							ready
						}
					}
					awaitPage(false)
					scenario.onActivity { host ->
						val toolbar = host.viewBinding.toolbar
						val title = host.findViewById<TextView>(R.id.local_files_title)
						fun top(view: View) = IntArray(2).also { view.getLocationInWindow(it) }[1]
						assertTrue(toolbar.title.isNullOrEmpty())
						assertTrue(title.height > 0 && top(title) >= top(toolbar) + toolbar.height)
						val palette = requireNotNull(host.normalChoicePalette())
						assertEquals(palette.onSurface, title.currentTextColor)
						val files = host.findViewById<MaterialButton>(R.id.button_manage_files)
						assertEquals(palette.primary, files.backgroundTintList!!.defaultColor)
						assertEquals(palette.onPrimary, files.currentTextColor)
						colors += files.backgroundTintList!!.defaultColor
						val collection = host.findViewById<MaterialButton>(R.id.button_open_collection)
						assertEquals(palette.actionText(), collection.currentTextColor)
						assertEquals(palette.actionText(), host.findViewById<MaterialButton>(R.id.button_manage_folders).currentTextColor)
						assertTrue(collection.performClick())
					}
					awaitPage(true)
					scenario.onActivity { assertTrue(it.onSupportNavigateUp()) }
					awaitPage(false)
				}
			}
			assertEquals(2, colors.size)
		} finally {
			prefs.edit().apply { before.forEach { (key, value) -> putString(key, value) } }.commit()
		}
	}

	@Test fun moveTrashAndUndoKeepOtherSpaceAndWaitForScan() = runBlocking(Dispatchers.IO) {
		val a = title(phone.child("first"))
		val b = phone.child("second")
		val secret = phone.child("private.cbz").apply { writeText("secret") }
		val files = manager()
		own(a)
		val dao = db.getFavouriteDownloadIndexDao()
		dao.upsert(listOf(FavouriteDownloadIndexEntity(id, normal, a.path),
			FavouriteDownloadIndexEntity(id, privateSpace, secret.path)))
		suspend fun assertPath(file: File?) {
			assertEquals(file?.path, db.getLocalMangaIndexDao().findPath(id))
			assertEquals(file?.path, dao.findEntry(normal, id)?.path)
			assertEquals(secret.path, dao.findEntry(privateSpace, id)?.path)
		}
		val access = files.access()
		assertFalse(access.allows(secret))
		available = { !b.exists() }
		assertTrue(runCatching { files.perform { paste(access.item(a), b, cut = true) } }.isFailure)
		assertTrue(b.isDirectory && !a.exists())
		assertPath(a)
		available = { true }
		val restarted = manager()
		val next = restarted.access()
		assertPath(b)
		assertFalse(restarted.pending())
		restarted.perform { trash(next.item(b)) }
		assertPath(null)
		val item = restarted.trash(restarted.access()).single()
		available = { !b.exists() }
		assertTrue(runCatching { restarted.perform { restore(item.stored, b, item.owned) } }.isFailure)
		assertPath(null)
		available = { true }
		manager().access()
		assertPath(b)
		assertFalse(restarted.pending())
		assertTrue(restarted.trash(restarted.access()).isEmpty())
		assertEquals(id, index.get(id, true)!!.manga.id)
	}

	@Test fun hiddenSearchCopyReplaceAndPermissionDenial() = runBlocking(Dispatchers.IO) {
		val root = phone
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
		val files = manager()
		val first = title(phone.child("first"))
		val other = title(phone.child("second"))
		val stale = title(phone.child("stale"))
		index.put(LocalMangaParser(stale).getManga(true))
		title(phone.child("unrelated"), id + 1).child("index.json").copyTo(stale.child("index.json"), overwrite = true)
		assertNull(index.get(id, true))
		assertEquals(stale.path, db.getLocalMangaIndexDao().findPath(id))
		manga.storeManga(SampleData.manga.copy(id = remoteId, chapters = null), replaceExisting = false)
		index.registerDownloadAlias(remoteId, id, first)
		val dao = db.getFavouriteDownloadIndexDao()
		dao.upsert(FavouriteDownloadIndexEntity(remoteId, normal, first.path))
		val access = files.access()
		files.perform { trash(access.item(first)) }
		val item = files.trash(files.access()).single()
		assertTrue(item.visible(files.access()))
		assertFalse(item.visible(FileAccess(listOf(phone), privateIds = setOf(id))))
		assertFalse(item.visible(FileAccess(listOf(phone), privateIds = setOf(remoteId))))
		assertEquals(other.path, db.getLocalMangaIndexDao().findPath(id))
		assertEquals(other.path, dao.findEntry(normal, remoteId)?.path)
		assertEquals(other.path, index.fileAliases().getValue(remoteId).path)
		assertEquals(other, index.get(remoteId, true)!!.file)
	}

	@Test fun selectedParentAndCachedCollectionRespectNewPrivateRootsWithoutBroadPermission() = runBlocking(Dispatchers.IO) {
		available = { false }
		val parent = phone.child("collection").apply { mkdir() }
		val hidden = parent.child("restricted").apply { mkdir() }
		val visible = chapter(parent, "public.cbz")
		chapter(hidden, "secret.cbz")
		val uri = parent.toUri()
		try {
			library.addRoot(uri)
			val original = library.state.value.books.filter { it.rootUri == uri.toString() }
			assertTrue(original.any { it.node.uri == hidden.toUri().toString() || it.node.name == "secret.cbz" })
			PrivateFavouritesIsolation.withSearchVisibilityMutationSync {
				check(prefs.edit().putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, hidden.path).commit())
			}
			assertTrue(library.list(null).none { it.id in original.filter { it.node.name != "public.cbz" }.map { it.id } })
			assertTrue(runCatching { library.addRoot(hidden.toUri()) }.isFailure)
			library.scan(selectedRoots = setOf(uri.toString()), requireComplete = true)
			val books = library.state.value.books.filter { it.rootUri == uri.toString() }
			assertEquals(visible.toUri().toString(), books.single().node.uri)
			assertTrue(library.state.value.diagnoses.none { it.node?.name == "restricted" })
			assertFalse(manager().permitted())
		} finally {
			library.removeRoot(uri.toString())
		}
	}

	@Test fun sharedUnknownCopyAndUnreadableRootDeferOwnerAndAliasCleanup() = runBlocking(Dispatchers.IO) {
		PrivateFavouritesIsolation.withSearchVisibilityMutationSync {
			check(prefs.edit().remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT).commit())
		}
		val downloads = phone.child("downloads")
		val first = title(downloads.child("first"))
		val unknown = title(downloads.child("unknown"))
		index.put(LocalMangaParser(first).getManga(true))
		manga.storeManga(SampleData.manga.copy(id = remoteId, chapters = null), replaceExisting = false)
		index.registerDownloadAlias(remoteId, id, first)
		val owners = db.getFavouriteDownloadIndexDao()
		owners.upsert(FavouriteDownloadIndexEntity(remoteId, normal, first.path))
		val files = manager()
		val access = files.access()
		assertFalse(access.allows(unknown))
		assertTrue(runCatching { files.perform { trash(access.item(first)) } }.isFailure)
		assertFalse(first.exists())
		assertTrue(files.pending())
		assertNull(index.get(remoteId, false))
		index.getAll()
		index.update()
		assertEquals(first.path, db.getLocalMangaIndexDao().findPath(id))
		assertEquals(first.path, owners.findEntry(normal, remoteId)?.path)
		assertEquals(first.path, index.fileAliases()[remoteId]?.path)
		check(unknown.deleteRecursively())
		val offline = phone.child("offline")
		PrivateFavouritesIsolation.withSearchVisibilityMutationSync {
			check(prefs.edit().putString(AppSettings.KEY_LOCAL_STORAGE, offline.path).commit())
		}
		manager().access()
		assertEquals(first.path, owners.findEntry(normal, remoteId)?.path)
		PrivateFavouritesIsolation.withSearchVisibilityMutationSync {
			check(prefs.edit().putString(AppSettings.KEY_LOCAL_STORAGE, phone.path).commit())
		}
		manager().access()
		assertFalse(files.pending())
		assertNull(owners.findEntry(normal, remoteId))
		assertNull(db.getLocalMangaIndexDao().findPath(id))
		assertNull(index.fileAliases()[remoteId])
	}

	@Test fun lastChapterRetiresParentAndRestoreRecoversItWithoutDeletingSidecars() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val folder = title(phone.child("downloads").child("book"))
		suspend fun hasBadge() = id in classifier.getDownloadedIds(FavouriteSpace.NORMAL, listOf(id))
		val notes = folder.child("notes.txt").apply { writeText("keep") }
		val extra = chapter(folder, "02.cbz")
		own(folder)
		val owners = db.getFavouriteDownloadIndexDao()
		val first = files.access().item(extra)
		files.perform { trash(first) }
		assertEquals(folder.path, owners.findEntry(normal, id)?.path)
		assertTrue(hasBadge())
		val last = files.access().item(folder.child("01.cbz"))
		files.perform { trash(last) }
		assertNull(owners.findEntry(normal, id))
		assertNull(db.getLocalMangaIndexDao().findPath(id))
		assertFalse(hasBadge())
		assertEquals("keep", notes.readText())
		val item = files.trash(files.access()).single { it.original == last.file }
		files.perform { restore(item.stored, item.original, item.owned) }
		assertEquals(folder.path, owners.findEntry(normal, id)?.path)
		assertEquals(folder, index.get(id, true)!!.file)
		assertTrue(hasBadge())
		assertEquals(1, index.get(id, true)!!.manga.chapters!!.size)
	}

	@Test fun confirmedCleanupChecksContentsAndLeavesMovedDestinationAndOtherBackupsIntact() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val source = phone.child("item").apply { writeText("source") }
		val target = card.child("item").apply { writeText("old") }
		val item = files.access().item(source)
		files.operate({ _, _ -> Collision.REPLACE }, {}) { paste(item, target, cut = true) }
		val records = files.trash(files.access())
		val original = records.single { it.change.target == target }
		val backup = records.single { it.change.backup }
		val proof = files.inspect(original)
		assertEquals(6L, proof.bytes)
		original.stored.writeText("edited")
		assertTrue(runCatching { files.purge(original, proof) }.isFailure)
		assertEquals("edited", original.stored.readText())
		original.stored.writeText("source")
		files.purge(original, files.inspect(original))
		assertFalse(original.stored.exists())
		assertEquals("source", target.readText())
		assertEquals("old", backup.stored.readText())
		assertEquals(listOf(backup), files.trash(files.access()))
	}

	@Test fun restartAfterDirectRenameBeforeCallbackDoesNotAdoptChangedTarget() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val source = title(phone.child("before"))
		own(source)
		val target = phone.child("after")
		val item = files.access().item(source)
		rename = { from, to -> check(from.renameTo(to)); error("Interrupted after rename") }
		assertTrue(runCatching { files.perform { paste(item, target, cut = true) } }.isFailure)
		val extra = target.child("external.txt").apply { writeText("replacement") }
		manager().access()
		assertTrue(files.pending())
		assertEquals(source.path, db.getLocalMangaIndexDao().findPath(id))
		check(extra.delete())
		manager().access()
		manager().access()
		assertFalse(files.pending())
		assertEquals(target.path, db.getLocalMangaIndexDao().findPath(id))
		assertEquals(target.path, db.getFavouriteDownloadIndexDao().findEntry(normal, id)?.path)
	}

	@Test fun failedSourceRetirementKeepsBothCopiesAndReplacedItem() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val source = title(phone.child("original"))
		own(source)
		val target = card.child("existing").apply { writeText("previous") }
		val item = files.access().item(source)
		rename = { from, to -> from != source && from.renameTo(to) }
		assertTrue(runCatching {
			files.operate({ _, _ -> Collision.REPLACE }, {}) { paste(item, target, cut = true) }
		}.isFailure)
		val restarted = manager()
		val backup = restarted.trash(restarted.access()).single()
		assertTrue(backup.change.backup)
		assertEquals("previous", backup.stored.readText())
		assertEquals(id, LocalMangaParser(target).getManga(true).manga.id)
		assertEquals(source, index.get(id, true)!!.file)
		assertEquals(source.path, db.getFavouriteDownloadIndexDao().findEntry(normal, id)?.path)
		assertFalse(restarted.pending())
		restarted.purge(backup, restarted.inspect(backup))
		assertFalse(backup.stored.exists())
		assertTrue(source.isDirectory && target.isDirectory)
	}

	@Test fun roomRollbackRetainsOldAliasAndRestartCommitsNewLocation() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val source = title(phone.child("before"))
		val target = phone.child("after")
		index.put(LocalMangaParser(source).getManga(true))
		manga.storeManga(SampleData.manga.copy(id = remoteId, chapters = null), replaceExisting = false)
		index.registerDownloadAlias(remoteId, id, source)
		val owners = db.getFavouriteDownloadIndexDao()
		owners.upsert(FavouriteDownloadIndexEntity(remoteId, normal, source.path))
		val item = files.access().item(source)
		val sql = db.openHelper.writableDatabase
		sql.execSQL("CREATE TRIGGER fail_file_update BEFORE INSERT ON favourite_download_index " +
			"WHEN NEW.manga_id = $remoteId BEGIN SELECT RAISE(ABORT, 'test rollback'); END")
		try {
			assertTrue(runCatching { files.perform { paste(item, target, cut = true) } }.isFailure)
			assertTrue(target.isDirectory && files.pending())
			assertEquals(source.path, db.getLocalMangaIndexDao().findPath(id))
			assertEquals(source.path, index.fileAliases()[remoteId]?.path)
		} finally {
			sql.execSQL("DROP TRIGGER fail_file_update")
		}
		manager().access()
		assertFalse(files.pending())
		assertEquals(target.path, index.fileAliases()[remoteId]?.path)
		assertEquals(target.path, owners.findEntry(normal, remoteId)?.path)
		assertEquals(target, index.get(remoteId, true)!!.file)
	}
}
