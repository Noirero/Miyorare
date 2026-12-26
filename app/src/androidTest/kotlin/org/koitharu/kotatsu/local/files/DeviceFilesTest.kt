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
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.actionText
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.local.data.index.FileReference
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.local.ui.LocalListFragment
import org.koitharu.kotatsu.search.ui.MangaListActivity
import org.koitharu.kotatsu.settings.compose.MiyorareTheme
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class DeviceFilesTest {
	@get:Rule(order = 0) val hilt = HiltAndroidRule(this)
	@get:Rule(order = 1) val compose = createEmptyComposeRule()
	@Inject lateinit var files: DeviceFiles
	@Inject lateinit var index: LocalMangaIndex
	@Inject lateinit var db: MangaDatabase
	@Inject lateinit var manga: MangaDataRepository
	@Inject @BaseHttpClient lateinit var baseHttpClient: Provider<OkHttpClient>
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
