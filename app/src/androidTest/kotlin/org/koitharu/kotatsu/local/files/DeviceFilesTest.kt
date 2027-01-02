package org.koitharu.kotatsu.local.files

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.json.JSONArray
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
import org.koitharu.kotatsu.details.data.ChapterProgressEntity
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.domain.DownloadedContentClassifier
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.index.FileReference
import org.koitharu.kotatsu.local.data.index.FileReferenceChange
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.index.LocalMangaIndexEntity
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.library.SmartLocalLibrary
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.local.ui.LocalListFragment
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.search.ui.MangaListActivity
import org.koitharu.kotatsu.settings.compose.MiyorareTheme
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
	@Inject lateinit var mangaLock: MangaLock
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
	private var media = "card-1"
	private var primaryMounted = true
	private var rename: (File, File) -> Boolean = File::renameTo
	private var exchangeFiles: (File, File) -> Unit = TextExchange::exchange
	private val device by lazy {
		object : DeviceVolumes(app, storage) {
			override fun mounted() = if (primaryMounted) listOf(phone, card) else listOf(card)
			override fun primary() = phone
			override fun identity(root: File) = if (root == phone) "primary" else media
			override fun permitted() = available()
			override fun rename(from: File, to: File) = this@DeviceFilesTest.rename.invoke(from, to)
			override fun exchange(from: File, to: File) = exchangeFiles(from, to)
		}
	}
	private fun manager() = DeviceFiles(app, storage, destinations, db, index, library, policy, device, mangaLock)
	private var previous: Map<String, String?> = emptyMap()

	private suspend fun DeviceFiles.perform(action: suspend FileOperations.() -> Unit) =
		operate({ _, _ -> error("Unexpected conflict") }, {}, action = action)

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
			check(previous.all { (key, value) -> prefs.getString(key, null) == value })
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
				ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
					scenario.onActivity { host ->
						host.setContent {
							MiyorareTheme {
								val scheme = androidx.compose.material3.MaterialTheme.colorScheme
								assertEquals(scheme.primaryContainer, scheme.fileSurface(true))
								assertEquals(scheme.onPrimaryContainer, scheme.fileInk(true))
								assertEquals(scheme.onSurface, scheme.fileInk(false))
								androidx.compose.material3.Text("palette-${preset.name}")
							}
						}
					}
					compose.onNodeWithText("palette-${preset.name}").assertExists()
				}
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
			check(prefs.edit().apply { before.forEach { (key, value) -> putString(key, value) } }.commit())
			check(before.all { (key, value) -> prefs.getString(key, null) == value })
		}
	}

	@Test fun touchPreviewCopyConflictAndReopenThroughManager() {
		val files = manager()
		val source = phone.child("notes.txt").apply { writeText("Preview from storage") }
		val copy = phone.child("notes (1).txt")
		val saved = files.places.getString(RECENT, null)
		fun await(text: String) {
			compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
		}
		fun tap(text: String) {
			await(text)
			compose.onNodeWithText(text).performTouchInput { click() }
		}
		try {
			ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
				val show = mutableStateOf(true)
				scenario.onActivity { host ->
					host.setContent {
						MiyorareTheme {
							if (show.value) FileManager(files, true, { error("Unexpected picker") }) { show.value = false }
						}
					}
				}
				tap(app.getString(R.string.fm_internal))
				tap(source.name)
				await(source.readText())
				compose.onNode(hasText(app.getString(R.string.fm_close)) and
					hasAnyAncestor(hasAnyDescendant(hasText(source.readText())))).performClick()
				compose.onNodeWithText(source.name).performTouchInput { longClick() }
				tap(app.getString(R.string.fm_copy))
				tap(app.getString(R.string.fm_paste, 1))
				await(app.getString(R.string.fm_incoming, source.path))
				compose.onNodeWithText(app.getString(R.string.fm_exists, source.path)).assertExists()
				compose.onNodeWithText(app.getString(R.string.fm_both)).performClick()
				compose.waitUntil(15_000) { files.report.value != null && files.progress.value == null }
				assertEquals(listOf(Outcome.DONE), files.report.value?.results)
				compose.runOnIdle { show.value = false }
				compose.waitForIdle()
				compose.runOnIdle { show.value = true }
				await(requireNotNull(files.report.value).message(app))
				assertEquals(source.readText(), copy.readText())
				assertNull(files.clipboard.value)
				assertFalse(manager().pending())
			}
		} finally {
			files.places.edit().putString(RECENT, saved).commit()
		}
	}

	@Test fun placesAnalysisAndEditorRenderWithCustomRedAndEmerald() {
		val files = manager()
		val folder = phone.child("Documents").apply { mkdir() }
		val source = folder.child("plan.txt").apply { writeText("Original") }
		val previousRecent = files.places.getString(RECENT, null)
		val appearance = listOf(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
			MiyorareAppearance.KEY_CUSTOM_ACCENT, MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE)
			.associateWith { prefs.getString(it, null) }
		fun await(text: String) {
			compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
		}
		fun tap(text: String) {
			await(text)
			compose.onNodeWithText(text).performClick()
		}
		fun checkColor(text: String, expected: Color) {
			// Draw the control's own dialog root synchronously. Window PixelCopy can time out
			// during IME changes before the palette assertion gets any pixels.
			val node = compose.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode()
			val bitmap = compose.runOnIdle {
				val bounds = node.boundsInRoot
				val view = (node.root as ViewRootForTest).view
				check(view.isAttachedToWindow && !bounds.isEmpty)
				Bitmap.createBitmap(bounds.width.toInt(), bounds.height.toInt(), Bitmap.Config.ARGB_8888).also {
					val canvas = Canvas(it)
					canvas.translate(-bounds.left, -bounds.top)
					view.draw(canvas)
				}
			}
			val pixels = bitmap.asImageBitmap().toPixelMap()
			val matching = (0 until pixels.height).sumOf { y ->
				(0 until pixels.width).count { x ->
					val pixel = pixels[x, y]
					kotlin.math.abs(pixel.red - expected.red) < 0.04f &&
						kotlin.math.abs(pixel.green - expected.green) < 0.04f &&
						kotlin.math.abs(pixel.blue - expected.blue) < 0.04f
				}
			}
			assertTrue("Palette for $text", matching >= 10)
		}
		fun closeWith(text: String) {
			compose.onNode(hasText(app.getString(R.string.fm_close)) and
				hasAnyAncestor(hasAnyDescendant(hasText(text)))).performClick()
		}
		val accents = mutableSetOf<Color>()
		try {
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				check(prefs.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
					.putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
					.putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#FC0000")
					.putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
					.commit())
				ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
					var primary = Color.Unspecified
					var container = Color.Unspecified
					lateinit var editor: FileEditorState
					val resumed = mutableStateOf(true)
					scenario.onActivity { host ->
						host.setContent {
							MiyorareTheme {
								primary = androidx.compose.material3.MaterialTheme.colorScheme.primary
								container = androidx.compose.material3.MaterialTheme.colorScheme.primaryContainer
								editor = rememberFileEditor()
								FileManager(files, resumed.value, {}, editor) {}
							}
						}
					}
					val documents = app.getString(R.string.fm_documents)
					await(documents)
					compose.onNodeWithText(app.getString(R.string.fm_refresh)).assertIsDisplayed()
					assertEquals(0.8, Capacity(100, 20).used, 0.0001)
					accents.add(primary)
					checkColor(documents, container)
					tap(documents)
					tap(app.getString(R.string.fm_analyze))
					val largest = app.getString(R.string.fm_largest)
					await(largest)
					compose.onNodeWithText(app.getString(R.string.fm_rescan)).assertExists()
					compose.onNodeWithText(app.getString(R.string.fm_scan_time)).assertExists()
					checkColor(largest, primary)
					closeWith(largest)
					tap(source.name)
					tap(app.getString(R.string.fm_edit_text))
					val original = source.readText()
					try {
						await("UTF-8")
					} finally {
						// Report only state flags, including on timeout. A dialog has its own window.
						val state = compose.runOnUiThread {
							val request = editor.request
							val document = request?.document
							"requested=" + (request != null) + " loaded=" + (document != null) +
								" utf8=" + (document?.charset == Charsets.UTF_8) +
								" error=" + (request != null && request.error != 0)
						}
						val dialogs = compose.onAllNodes(isDialog(), useUnmergedTree = true).fetchSemanticsNodes()
						val focus = compose.runOnUiThread {
							dialogs.map { (it.root as ViewRootForTest).view.hasWindowFocus() }
						}
						val merged = compose.onAllNodesWithText("UTF-8").fetchSemanticsNodes().size
						val raw = compose.onAllNodesWithText("UTF-8", useUnmergedTree = true).fetchSemanticsNodes().size
						val visible = raw == 1 && compose.onNodeWithText("UTF-8", useUnmergedTree = true).isDisplayed()
						android.util.Log.i("EditorFixture", "$preset $state merged=$merged raw=$raw visible=$visible focus=$focus")
					}
					compose.runOnIdle { check(editor.request?.document?.charset == Charsets.UTF_8) }
					compose.onNode(hasText(folder.name) and hasAnyAncestor(hasAnyDescendant(hasText("UTF-8"))))
						.assertIsDisplayed()
					val changed = "Draft ${preset.name}"
					compose.onNodeWithText(original).performTextReplacement(changed)
					compose.waitForIdle()
					checkColor(app.getString(R.string.fm_save), primary)
					closeWith(changed)
					tap(app.getString(R.string.fm_keep_editing))
					assertEquals(original, source.readText())
					compose.runOnIdle { resumed.value = false }
					compose.onNodeWithText(changed).assertDoesNotExist()
					compose.runOnIdle { resumed.value = true }
					await(changed)
					if (preset == MiyorareThemePreset.CUSTOM) {
						closeWith(changed)
						tap(app.getString(R.string.fm_discard))
						assertEquals(original, source.readText())
					} else {
						tap(app.getString(R.string.fm_save))
						await(app.getString(R.string.fm_saved_backup))
						assertEquals(changed, source.readText())
					}
				}
			}
			assertEquals(2, accents.size)
		} finally {
			val restored = files.places.edit().putString(RECENT, previousRecent).commit()
			check(prefs.edit().apply { appearance.forEach { (key, value) -> putString(key, value) } }.commit())
			check(appearance.all { (key, value) -> prefs.getString(key, null) == value })
			check(restored && files.places.getString(RECENT, null) == previousRecent)
		}
	}

	@Test fun lastInstantExternalReplacementIsRecoverableAndARejectedExchangeCleansItsOwnStage() =
		runBlocking(Dispatchers.IO) {
			val files = manager()
			val source = phone.child("note🌱.txt").apply { writeText("original") }
			val doc = files.openText(files.access().item(source))
			exchangeFiles = { _, _ -> throw ExchangeUnavailable() }
			assertTrue(runCatching { files.saveText(doc, "mine") }.exceptionOrNull() is ExchangeUnavailable)
			assertEquals("original", source.readText())
			assertFalse(files.pending())
			assertTrue(phone.child(BIN).list()!!.none { it != ".nomedia" })
			exchangeFiles = { stage, target ->
				val replacement = phone.child("replacement").apply { writeText("external") }
				check(replacement.renameTo(target))
				TextExchange.exchange(stage, target)
			}
			assertEquals(TextSave.CONFLICT_BACKUP, files.saveText(doc, "mine"))
			assertEquals("mine", source.readText())
			val backup = files.trash(files.access()) { fail() }.single { it.original == source }
			assertEquals("external", backup.stored.readText())
			assertEquals(backup.proof, files.inspect(backup))
			files.operate({ _, _ -> Collision.KEEP_BOTH }, {}) { restore(backup.stored, source, false) }
			assertEquals("external", phone.child("note🌱 (1).txt").readText())
			assertEquals("mine", source.readText())
		}

	@Test fun unreadableJournalAndInterruptedStagesFailClosed() = runBlocking(Dispatchers.IO) {
		val source = phone.child("note.txt").apply { writeText("original") }
		assertNull(FileJournal(source).protectsText(source))
		val files = manager()
		val access = files.access()
		val doc = files.openText(access.item(source))
		val journal = FileJournal(device.records)
		val stage = access.trashPath(source)
		val bytes = doc.encode("draft")
		val reservation = FileRecord(Change(source, null, stage, backup = true), emptyList(), textProof(bytes),
			editVolume = access.volumeId(source), stageKey = UNBOUND_STAGE)
		journal.prepare(reservation)
		manager().access()
		assertFalse(files.pending())
		journal.prepare(reservation)
		stage.writeNewText(bytes)
		manager().access()
		assertTrue(files.pending())
		assertArrayEquals(bytes, stage.readBytes())
		val record = reservation.copy(stageKey = requireNotNull(access.stat(stage).identity))
		val entry = journal.prepare(record)
		val valid = entry.readBytes()
		try {
			entry.writeText("{")
			val readOnly = files.openText(access.item(source))
			assertTrue(readOnly.journalUnavailable)
			assertFalse(readOnly.writable)
			assertTrue(runCatching { files.saveText(doc, "unsafe") }.isFailure)
		} finally {
			entry.writeBytes(valid)
		}
		assertFalse(files.openText(access.item(source)).writable)
		assertTrue(runCatching { files.saveText(doc, "other") }.isFailure)
		stage.writeText("unrelated")
		manager().access()
		assertEquals("unrelated", stage.readText())
		assertTrue(files.pending())
		stage.writeBytes(bytes)
		primaryMounted = false
		manager().access()
		assertTrue(stage.exists())
		primaryMounted = true
		manager().access()
		assertFalse(stage.exists())
		assertFalse(files.pending())
		assertEquals("original", source.readText())
	}

	@Test fun indirectIndexPathsAreResolvedAgainOnOpenAndSave() = runBlocking(Dispatchers.IO) {
		own(title(phone.child("owner")))
		val a = phone.child("a").apply { mkdir() }
		val b = phone.child("b").apply { mkdir() }
		val link = root.child("indirect")
		val note = b.child("note.txt").apply { writeText("original") }
		android.system.Os.symlink(a.path, link.path)
		db.getLocalMangaIndexDao().upsert(LocalMangaIndexEntity(id, link.path))
		val files = manager()
		val item = files.access().item(note)
		val doc = files.openText(item)
		assertTrue(doc.writable)
		java.nio.file.Files.delete(link.toPath())
		assertTrue(a.isDirectory)
		android.system.Os.symlink(b.path, link.path)
		assertFalse(files.openText(item).writable)
		assertTrue(runCatching { files.saveText(doc, "changed") }.isFailure)
		assertEquals("original", note.readText())
	}

	@Test fun savedTextAndTrashKeepTheOriginalEncodingAndLineBreaks() = runBlocking(Dispatchers.IO) {
		val files = manager()
		for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
			val before = "\uFEFF猫\r\n"
			val source = phone.child("${charset.name()}.txt").apply { writeBytes(before.toByteArray(charset)) }
			val doc = files.openText(files.access().item(source))
			assertEquals(TextSave.SAVED, files.saveText(doc, doc.text + "🌱"))
			assertArrayEquals((before + "🌱").toByteArray(charset), source.readBytes())
			val backup = files.trash(files.access()) { fail() }.single { it.original == source }
			assertArrayEquals(before.toByteArray(charset), backup.stored.readBytes())
		}
	}

	@Test fun journalRecoversAfterExchangeWithoutDeletingTheDisplacedFile() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val source = card.child("note.txt").apply { writeText("external") }
		val access = files.access()
		val stage = access.trashPath(source)
		val bytes = "saved".toByteArray()
		stage.writeNewText(bytes)
		FileJournal(device.records).prepare(FileRecord(Change(source, null, stage, backup = true),
			emptyList(), textProof(bytes), editVolume = access.volumeId(source), stageKey = access.stat(stage).identity))
		TextExchange.exchange(stage, source)
		media = "card-2"
		manager().access()
		assertTrue(files.pending())
		media = "card-1"
		val fresh = manager()
		val backup = fresh.trash(fresh.access()) { fail() }.single { it.original == source }
		assertEquals("saved", source.readText())
		assertEquals("external", backup.stored.readText())
		assertFalse(fresh.pending())
	}

	@Test fun staleDraftCanBeReadAndCopiedOnlyWhileItsOriginIsAllowed() {
		val files = manager()
		val source = phone.child("note.txt").apply { writeText("original") }
		val item = runBlocking(Dispatchers.IO) { files.access().item(source) }
		val resumed = mutableStateOf(true)
		val editor = FileEditorState(kotlinx.coroutines.CoroutineScope(Dispatchers.Main)).apply { open(item) }
		fun await(text: String) = compose.waitUntil(15_000) {
			compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
		}
		ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
			scenario.onActivity { host ->
				host.setContent { MiyorareTheme { FileManager(files, resumed.value, {}, editor) {} } }
			}
			await("original")
			compose.onNodeWithText("original").performTextReplacement("draft")
			compose.runOnIdle { resumed.value = false }
			compose.onNodeWithText("draft").assertDoesNotExist()
			source.writeText("changed outside")
			compose.runOnIdle { resumed.value = true }
			await(app.getString(R.string.fm_recover_draft))
			compose.onNodeWithText("draft").assertIsDisplayed()
			compose.onNodeWithText(app.getString(R.string.fm_save)).assertDoesNotExist()
			val copy = phone.child("copy.txt")
			val doc = requireNotNull(editor.request?.document)
			runBlocking(Dispatchers.IO) {
				assertEquals(TextSave.COPY, files.saveText(doc, "draft", copy))
				assertTrue(runCatching { files.saveText(doc, "duplicate", copy) }.isFailure)
				own(title(phone.child("owner")))
				PrivateFavouritesIsolation.withSearchVisibilityMutation {
					db.getFavouriteDownloadIndexDao().upsert(FavouriteDownloadIndexEntity(id, privateSpace, source.path))
				}
				assertFalse(files.canRecover(doc))
				assertTrue(runCatching { files.saveText(doc, "secret", phone.child("leak")) }.isFailure)
			}
			await(app.getString(R.string.fm_preview_error))
			compose.onNodeWithText("draft").assertDoesNotExist()
			assertFalse(phone.child("leak").exists())
			assertEquals("draft", copy.readText())
			assertEquals("changed outside", source.readText())
		}
	}

	class EditorOwner : ViewModel() {
		internal val editor = FileEditorState(viewModelScope)
	}

	@Test fun recreationDuringPublicationKeepsOneSaveAndDeliversItsResult() {
		for (after in listOf(false, true)) {
			val files = manager()
			val source = phone.child("rotate-$after.txt").apply { writeText("before") }
			val document = runBlocking(Dispatchers.IO) { files.openText(files.access().item(source)) }
			val atBoundary = CountDownLatch(1)
			val resume = CountDownLatch(1)
			exchangeFiles = { stage, target ->
				if (after) TextExchange.exchange(stage, target)
				atBoundary.countDown()
				check(resume.await(30, TimeUnit.SECONDS))
				if (!after) TextExchange.exchange(stage, target)
			}
			ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
				lateinit var editor: FileEditorState
				scenario.onActivity { host ->
					editor = ViewModelProvider(host)[EditorOwner::class.java].editor
					editor.open(document.item)
					val request = requireNotNull(editor.request)
					request.document = document
					request.text = "after"
					editor.save(files, request)
				}
				try {
					assertTrue(atBoundary.await(15, TimeUnit.SECONDS))
					scenario.recreate()
					scenario.onActivity { host ->
						assertSame(editor, ViewModelProvider(host)[EditorOwner::class.java].editor)
						assertTrue(editor.request?.saving == true)
					}
				} finally {
					resume.countDown()
				}
				compose.waitUntil(15_000) { editor.result != null }
				assertEquals(TextSave.SAVED, editor.result)
				assertNull(editor.request)
				assertEquals("after", source.readText())
			}
		}
	}

	@Test fun textMetadataRefreshesTheContainingCollectionAndRechecksNewOwners() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val dir = phone.child("collection").apply { mkdir() }
		val book = dir.child("volume").apply { mkdir() }
		chapter(book, "chapter.cbz")
		val metadata = book.child("ComicInfo.xml").apply { writeText("<ComicInfo><Title>First</Title></ComicInfo>") }
		val uri = dir.toUri()
		try {
			library.addRoot(uri)
			val doc = files.openText(files.access().item(metadata))
			assertEquals(TextSave.SAVED, files.saveText(doc, "<ComicInfo><Title>Second</Title></ComicInfo>"))
			assertEquals("Second", library.state.value.books.single { it.rootUri == uri.toString() }.title)
			val next = files.openText(files.access().item(metadata))
			assertTrue(next.writable)
			val indexed = title(phone.child("indexed"))
			own(indexed)
			db.getFavouriteDownloadIndexDao().upsert(FavouriteDownloadIndexEntity(id, normal, book.path))
			assertTrue(runCatching { files.saveText(next, "third") }.isFailure)
			assertTrue(metadata.readText().contains("Second"))
			assertFalse(files.openText(files.access().item(indexed.child("index.json"))).writable)
		} finally {
			library.removeRoot(uri.toString())
			removeBooks(book)
		}
		Unit
	}

	@Test fun toolsExcludePrivateLocationsAndLeaveDownloadOwnershipUntouched() = runBlocking(Dispatchers.IO) {
		val secret = phone.child("Pictures").apply { mkdir() }
		val privateFile = secret.child("hidden.txt").apply { writeText("secret") }
		val folder = title(phone.child("indexed"))
		own(folder)
		val note = folder.child("metadata.txt").apply { writeText("read only") }
		val owners = db.getFavouriteDownloadIndexDao()
		val original = owners.findEntry(normal, id)
		val files = manager()
		val draft = files.openText(files.access().item(privateFile))
		PrivateFavouritesIsolation.withSearchVisibilityMutation {
			owners.upsert(FavouriteDownloadIndexEntity(id, privateSpace, secret.path))
		}
		val access = files.access()
		assertNull(access.places().shortcuts[Shortcut.PICTURES])
		assertFalse(phone.child("Download").exists())
		val summary = access.analyze(phone, true)
		assertEquals(1L, summary.folders)
		assertEquals(3L, summary.files)
		assertFalse(summary.largest.any { it.file.under(secret) })
		assertTrue(runCatching { files.saveText(draft, "changed") }.isFailure)
		assertEquals("secret", privateFile.readText())
		val protected = files.openText(access.item(note))
		assertFalse(protected.writable)
		assertTrue(runCatching { files.saveText(protected, "changed") }.isFailure)
		assertEquals("read only", note.readText())
		assertEquals(original, owners.findEntry(normal, id))
		assertEquals(secret.path, owners.findEntry(privateSpace, id)?.path)
		assertFalse(files.pending())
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

	@Test fun partialCutAndCancellationRetainOnlyRetryableClipboardItems() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val access = files.access()
		val items = listOf("a", "b", "c", "d").map { name ->
			access.item(phone.child(name).apply { writeText(name) })
		}
		val clip = Clipboard(items, true)
		files.clipboard.value = clip
		val out = phone.child("out")
		files.runBatch(listOf(FileTask(null) { create(out, true) }), null) { _, _, _ -> error("collision") }
		assertEquals(clip, files.clipboard.value)
		out.child("b").writeText("old")
		items[2].file.writeText("changed")
		fun tasks(c: Clipboard) = c.items.map { item ->
			FileTask(item.file) { paste(item, out.child(item.file.name), c.cut) }
		}
		files.runBatch(tasks(clip), clip) { from, to, _ ->
			assertEquals(items[1].file, from)
			assertEquals(out.child("b"), to)
			Collision.SKIP
		}
		assertEquals(listOf(Outcome.DONE, Outcome.SKIPPED, Outcome.FAILED, Outcome.NOT_STARTED), files.report.value?.results)
		val remaining = requireNotNull(files.clipboard.value)
		assertEquals(items.drop(1), remaining.items)
		assertEquals("a", out.child("a").readText())
		assertEquals("old", out.child("b").readText())
		assertFalse(files.pending())
		val cancelled = runCatching {
			files.runBatch(tasks(remaining), remaining) { _, _, _ -> throw CancellationException("stop") }
		}
		assertTrue(cancelled.exceptionOrNull() is CancellationException)
		assertEquals(remaining, files.clipboard.value)
		assertNull(files.progress.value)
		assertEquals(List(3) { Outcome.NOT_STARTED }, files.report.value?.results)
	}

	@Test fun publishedCutWithFailedRetirementIsNotRepeated() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val source = phone.child("move.txt").apply { writeText("bytes") }
		val target = card.child("move.txt")
		val clip = Clipboard(listOf(files.access().item(source)), true)
		files.clipboard.value = clip
		rename = { from, to ->
			if (from == source) {
				assertTrue(files.progress.value?.finishing == true)
				false
			} else from.renameTo(to)
		}
		files.runBatch(listOf(FileTask(source) { paste(clip.items.single(), target, true) }), clip) { _, _, _ -> error("collision") }
		assertEquals(listOf(Outcome.PENDING), files.report.value?.results)
		assertNull(files.clipboard.value)
		manager().access()
		assertEquals("bytes", target.readText())
		assertEquals("bytes", source.readText())
		assertFalse(files.pending())
	}

	@Test fun damagedTrashRecordDoesNotBlockRestoreWithConfirmedParentCreation() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val parent = phone.child("old").apply { mkdir() }
		val source = parent.child("first.txt").apply { writeText("saved") }
		val access = files.access()
		val selected = access.item(source)
		val summary = selectionSummary(app, listOf(access.item(parent)))
		assertTrue(summary.contains(parent.path) && summary.contains(app.getString(R.string.fm_whole_folder)))
		files.perform { trash(selected) }
		check(parent.delete())
		val damaged = File(device.records, UUID.randomUUID().toString()).apply { writeText("{") }
		try {
			val restarted = manager()
			var errors = 0
			val item = restarted.trash(restarted.access()) { errors++ }.single()
			assertEquals(1, errors)
			assertTrue(item.recordedAt > 0)
			assertEquals("Missing restore folder", runCatching {
				restarted.perform { restore(item.stored, source) }
			}.exceptionOrNull()?.message)
			assertFalse(parent.exists())
			restarted.perform { restore(item.stored, source, recreate = true) }
			assertEquals("saved", source.readText())
			assertEquals("{", damaged.readText())
			assertTrue(restarted.trash(restarted.access()).isEmpty())
		} finally { damaged.delete() }
		Unit
	}

	@Test fun privateOwnerAddedBetweenRenameAndWriteBlocksNormalIndexUpdate() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val source = title(phone.child("before"))
		own(source)
		val target = phone.child("after")
		val owners = db.getFavouriteDownloadIndexDao()
		val selected = files.access().item(source)
		rename = { from, to ->
			check(from.renameTo(to))
			runBlocking(Dispatchers.IO) { owners.upsert(FavouriteDownloadIndexEntity(id, privateSpace, to.path)) }
			true
		}
		val result = runCatching { files.perform { paste(selected, target, true) } }
		assertTrue(result.exceptionOrNull() is IllegalStateException)
		assertEquals(source.path, owners.findEntry(normal, id)?.path)
		assertEquals(target.path, owners.findEntry(privateSpace, id)?.path)
		assertEquals(source.path, db.getLocalMangaIndexDao().findPath(id))
		assertFalse(files.access().allows(target))
		assertTrue(files.pending())
	}

	@Test fun publicationWaitsForWorkerLockAndRejectsNewPrivateOwnerInsideTransaction() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val source = title(phone.child("before"))
		own(source)
		val target = phone.child("after")
		val selected = files.access().item(source)
		val owner = SampleData.manga.copy(id = id)
		val operation = mangaLock.withLock(owner) {
			val move = async { files.perform { paste(selected, target, true) } }
			kotlinx.coroutines.withTimeout(10_000) { while (!files.pending()) kotlinx.coroutines.delay(10) }
			assertTrue(source.exists() && !target.exists())
			move
		}
		operation.await()
		assertEquals(target.path, db.getLocalMangaIndexDao().findPath(id))
		val owners = db.getFavouriteDownloadIndexDao()
		owners.upsert(FavouriteDownloadIndexEntity(id, privateSpace, target.path))
		val ref = FileReference(FileReference.Kind.NORMAL, id, target.path)
		val conflict = runCatching {
			index.applyFileChanges(listOf(FileReferenceChange(ref, target.path, target.path, id))) {}
		}.exceptionOrNull()
		assertEquals("Conflicting download ownership", conflict?.message)
	}

	@Test fun partialBatchScansTheAffectedCollectionOnce() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val destination = phone.child("collection").apply { mkdir() }
		val uri = destination.toUri()
		try {
			library.addRoot(uri)
			val scans = java.util.concurrent.atomic.AtomicInteger()
			val observer = launch(start = CoroutineStart.UNDISPATCHED) { library.changes.collect { scans.incrementAndGet() } }
			try {
				val access = files.access()
				val items = (1..3).map { access.item(chapter(phone, "$it.cbz")) }
				check(items.last().file.delete())
				files.runBatch(items.map { item -> FileTask(item.file) {
					paste(item, destination.child(item.file.name), false)
				} }, null) { _, _, _ -> error("collision") }
				kotlinx.coroutines.withTimeout(5_000) { while (scans.get() == 0) kotlinx.coroutines.delay(10) }
				assertEquals(1, scans.get())
				assertEquals(2, library.state.value.books.count { it.rootUri == uri.toString() })
				assertEquals(listOf(Outcome.DONE, Outcome.DONE, Outcome.FAILED), files.report.value?.results)
				assertFalse(files.pending())
			} finally { observer.cancel() }
		} finally { library.removeRoot(uri.toString()) }
		Unit
	}

	@Test fun missingPrimaryAndChangedVolumeOrPermissionInvalidatePublication() = runBlocking(Dispatchers.IO) {
		primaryMounted = false
		val files = manager()
		val access = files.access()
		assertNull(access.primary)
		assertEquals(listOf(card), access.volumes)
		val source = card.child("from").apply { writeText("source") }
		val target = card.child("to").apply { writeText("old") }
		val selected = access.item(source)
		for (revoke in listOf(false, true)) {
			val result = runCatching {
				files.operate({ _, _ ->
					if (revoke) available = { false } else media = "card-2"
					Collision.REPLACE
				}, {}) { paste(selected, target, true) }
			}
			assertEquals("Storage changed", result.exceptionOrNull()?.message)
			assertEquals("source", source.readText())
			assertEquals("old", target.readText())
		}
	}

	@Test fun multibyteTextAndLongArchiveNamesReportActualTruncation() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val access = files.access()
		val text = phone.child("preview.txt").apply { writeText("本".repeat(40_000)) }
		assertFalse(readPreview(access.item(text), 0).limited)
		text.writeText("本".repeat(65_535) + "\uD83D\uDE00")
		val truncated = readPreview(access.item(text), 0)
		assertTrue(truncated.limited)
		assertEquals(65_535, truncated.text.length)
		val archive = phone.child("long.zip")
		ZipOutputStream(archive.outputStream()).use { it.putNextEntry(ZipEntry("x".repeat(257))) }
		val listing = readPreview(access.item(archive), 0)
		assertTrue(listing.limited && listing.text.endsWith("…"))
	}

	@Test fun movingFolderUpdatesDescendantBookmarksAndRecentsAndTrashRetiresThem() = runBlocking(Dispatchers.IO) {
		val files = manager()
		val from = phone.child("from").apply { mkdir() }
		val nested = from.child("sub").apply { mkdir() }
		val to = phone.child("to")
		val saved = files.places.getStringSet(STARS, emptySet())
		val recent = files.places.getString(RECENT, null)
		try {
			check(files.places.edit().putStringSet(STARS, setOf(nested.path))
				.putString(RECENT, JSONArray(listOf(from.path, nested.path)).toString()).commit())
			val selected = files.access().item(from)
			files.perform { paste(selected, to, true) }
			assertEquals(setOf(to.child("sub").path), files.places.getStringSet(STARS, null))
			assertEquals(to.path, JSONArray(files.places.getString(RECENT, null)).getString(0))
			val renamed = files.access().item(to)
			files.perform { trash(renamed) }
			assertTrue(files.places.getStringSet(STARS, null).orEmpty().isEmpty())
			assertEquals("[]", files.places.getString(RECENT, null))
		} finally { files.places.edit().putStringSet(STARS, saved).putString(RECENT, recent).commit() }
		Unit
	}

	private suspend fun category(space: Int) = db.getFavouriteCategoriesDao().insert(
		FavouriteCategoryEntity(0, 100L, 0, "Files $id", ListSortOrder.NEWEST.name, false, false, true, 0L, space),
	)

	@Test fun verifiedRenameReplaysAfterRestartAndMovesNormalReadingState() = runBlocking(Dispatchers.IO) {
		val dir = phone.child("library").apply { mkdir() }
		val source = chapter(dir, "before.cbz")
		val target = dir.child("after.cbz")
		val category = category(normal)
		val uri = dir.toUri()
		try {
			library.addRoot(uri)
			val old = library.state.value.books.single { it.rootUri == uri.toString() }
			val chapter = old.chapters.single()
			val history = HistoryEntity(old.id, 100, 200, chapter.id, 7, 0.5f, 0.7f, 0, 1, normal)
			val favourite = FavouriteEntity(old.id, category, 3, true, 100, 0)
			val progress = ChapterProgressEntity(old.id, LocalMangaSource.name, chapter.url, normal, 7, 0, 10)
			db.getHistoryDao().insert(history)
			db.getFavouritesDao().insert(favourite)
			db.getChapterProgressDao().upsert(progress)
			val files = manager()
			val item = files.access().item(source)
			rename = { from, to -> check(from.renameTo(to)); error("interrupted after move") }
			assertEquals("interrupted after move", runCatching {
				files.perform { paste(item, target, true) }
			}.exceptionOrNull()?.message)
			assertEquals(history, db.getHistoryDao().find(old.id, 0))
			val restarted = manager()
			restarted.access()
			assertFalse(restarted.pending())
			val moved = library.state.value.books.single { it.rootUri == uri.toString() }
			assertEquals(target.path.longHashCode(), moved.id)
			val newChapter = moved.chapters.single()
			assertNotEquals(chapter.id, newChapter.id)
			assertEquals(history.copy(mangaId = moved.id, chapterId = newChapter.id), db.getHistoryDao().find(moved.id, 0))
			assertNull(db.getHistoryDao().find(old.id, 0))
			assertEquals(listOf(favourite.copy(mangaId = moved.id)), db.getFavouritesDao().findAllRaw(moved.id))
			assertTrue(db.getFavouritesDao().findAllRaw(old.id).isEmpty())
			assertEquals(listOf(progress.copy(mangaId = moved.id, url = newChapter.url)),
				db.getChapterProgressDao().findAll(listOf(moved.id), normal))
			assertTrue(db.getChapterProgressDao().findAll(listOf(old.id), normal).isEmpty())
		} finally {
			library.removeRoot(uri.toString())
			db.getFavouriteCategoriesDao().delete(category)
			removeBooks(source, target)
		}
	}

	private suspend fun removeBooks(vararg files: File) {
		val dao = db.getMangaDao()
		dao.delete(files.mapNotNull { dao.find(it.path.longHashCode())?.manga })
	}

	@Test fun movingIndexedPdfKeepsRemoteAliasAndRemapsLocalResumeChapter() = runBlocking(Dispatchers.IO) {
		val source = phone.child("downloads").apply { mkdir() }.child("paper.pdf")
		val target = phone.child("renamed.pdf")
		val pdf = android.graphics.pdf.PdfDocument()
		try {
			val page = pdf.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(200, 200, 1).create())
			pdf.finishPage(page)
			source.outputStream().use { pdf.writeTo(it) }
		} finally { pdf.close() }
		val old = LocalMangaParser(source).getManga(true)
		val before = old.manga.id
		val after = target.path.longHashCode()
		try {
			index.put(old)
			manga.storeManga(SampleData.manga.copy(id = remoteId, chapters = null), replaceExisting = false)
			index.registerDownloadAlias(remoteId, before, source)
			val owners = db.getFavouriteDownloadIndexDao()
			owners.upsert(FavouriteDownloadIndexEntity(remoteId, normal, source.path))
			val history = HistoryEntity(before, 10, 20, old.manga.chapters!!.single().id, 0, 0.5f, 0.5f, 0, 1, space = 0)
			db.getHistoryDao().insert(history)
			val files = manager()
			val item = files.access().item(source)
			files.perform { paste(item, target, true, allowLeavingDownloads = true) }
			manager().access()
			assertFalse(files.pending())
			val moved = requireNotNull(index.get(after, true))
			assertEquals(target, moved.file)
			assertEquals(after, index.fileAliases().getValue(remoteId).localMangaId)
			assertEquals(target.path, owners.findEntry(normal, remoteId)?.path)
			assertNull(db.getHistoryDao().find(before, 0))
			assertEquals(history.copy(mangaId = after, chapterId = moved.manga.chapters!!.single().id),
				db.getHistoryDao().find(after, 0))
		} finally {
			index.delete(before)
			index.delete(after)
			removeBooks(source, target)
		}
	}

	@Test fun unmatchedChapterLeavesHistoryAndFavouriteTogetherAtSource() = runBlocking(Dispatchers.IO) {
		val dir = phone.child("collection").apply { mkdir() }
		val source = chapter(dir, "one.cbz")
		val target = dir.child("two.cbz")
		val uri = dir.toUri()
		val category = category(normal)
		try {
			library.addRoot(uri)
			val book = library.state.value.books.single { it.rootUri == uri.toString() }
			val history = HistoryEntity(book.id, 10, 20, book.chapters.single().id + 1, 1, 0f, 0.2f, 0, 1, space = 0)
			val favourite = FavouriteEntity(book.id, category, 4, false, 10, 0)
			db.getHistoryDao().insert(history)
			db.getFavouritesDao().insert(favourite)
			val files = manager()
			val item = files.access().item(source)
			files.perform { paste(item, target, true) }
			assertFalse(source.exists())
			assertTrue(target.exists())
			assertEquals(history, db.getHistoryDao().find(book.id, 0))
			assertEquals(listOf(favourite), db.getFavouritesDao().findAllRaw(book.id))
			assertNull(db.getHistoryDao().find(target.path.longHashCode(), 0))
			assertTrue(db.getFavouritesDao().findAllRaw(target.path.longHashCode()).isEmpty())
		} finally {
			library.removeRoot(uri.toString())
			db.getFavouriteCategoriesDao().delete(category)
			removeBooks(source, target)
		}
	}

	@Test fun privateBookDisappearsFromNormalBeforeMoveAndNeverSeedsTarget() = runBlocking(Dispatchers.IO) {
		val dir = phone.child("library").apply { mkdir() }
		val source = chapter(dir, "secret.cbz")
		val target = dir.child("new.cbz")
		val uri = dir.toUri()
		val category = category(privateSpace)
		try {
			library.addRoot(uri)
			val old = library.state.value.books.single { it.rootUri == uri.toString() }
			val files = manager()
			val selected = files.access().item(source)
			val member = PrivateFavouriteEntity(old.id, category, 0, false, 1, 0)
			val history = HistoryEntity(old.id, 10, 20, old.chapters.single().id, 3, 0f, 0.3f, 0, 1, privateSpace)
			PrivateFavouritesIsolation.withSearchVisibilityMutation {
				db.getPrivateFavouritesDao().insert(member)
				db.getHistoryDao().insert(history)
			}
			val access = files.access()
			assertFalse(access.allows(source))
			assertTrue(access.list(dir, "secret").isEmpty())
			assertTrue(runCatching { files.perform { paste(selected, target, true) } }.exceptionOrNull() is IllegalStateException)
			assertTrue(source.exists() && !target.exists() && !files.pending())
			assertEquals(history, db.getHistoryDao().find(old.id, privateSpace))
			assertEquals(listOf(member), db.getPrivateFavouritesDao().findAllRaw(old.id))
			assertTrue(db.getFavouritesDao().findAllRaw(target.path.longHashCode()).isEmpty())
			assertNull(db.getHistoryDao().find(target.path.longHashCode(), privateSpace))
		} finally {
			library.removeRoot(uri.toString())
			db.getFavouriteCategoriesDao().delete(category)
			removeBooks(source, target)
		}
	}

	@Test fun cancellingDownloadWarningLeavesEntireCutUntouched() {
		val files = manager()
		val downloads = phone.child("downloads").apply { mkdir() }
		val book = chapter(downloads, "managed.cbz")
		val other = chapter(card, "ordinary.cbz")
		val clip = runBlocking(Dispatchers.IO) { Clipboard(listOf(other, book).map(files.access()::item), true) }
		files.clipboard.value = clip
		val saved = files.places.getString(RECENT, null)
		try {
			ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
				scenario.onActivity { host ->
					host.setContent { MiyorareTheme { FileManager(files, true, {}) {} } }
				}
				fun tap(text: String) {
					compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
					compose.onNodeWithText(text).performTouchInput { click() }
				}
				tap(app.getString(R.string.fm_internal))
				tap(app.getString(R.string.fm_paste, 2))
				val message = app.getString(R.string.fm_leave_downloads_detail, phone.path)
				compose.onNodeWithText(message).assertExists()
				compose.onNode(hasText(app.getString(R.string.fm_cancel)) and
					hasAnyAncestor(hasAnyDescendant(hasText(message)))).performClick()
				compose.onNodeWithText(message).assertDoesNotExist()
				assertTrue(book.exists() && other.exists())
				assertFalse(phone.child(book.name).exists() || phone.child(other.name).exists())
				assertEquals(clip, files.clipboard.value)
				assertNull(files.report.value)
				assertFalse(files.pending())
			}
		} finally { files.places.edit().putString(RECENT, saved).commit() }
	}
}
