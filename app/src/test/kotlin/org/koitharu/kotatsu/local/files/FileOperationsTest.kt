package org.koitharu.kotatsu.local.files

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FileOperationsTest {
	@get:Rule val temp = TemporaryFolder()
	private val root get() = temp.root.canonicalFile
	private val access get() = FileAccess(listOf(root))
	private fun folder(name: String) = root.child(name).apply { check(mkdir()) }
	private fun text(name: String) = root.child(name).apply { writeText(name) }

	@Test fun copyMoveRenameTrashAndUndo() = runBlocking {
		val changes = mutableListOf<Change>()
		val ops = FileOperations(access, { error("Unexpected collision") }, after = { changes.add(it) })
		val a = text("first")
		val b = folder("out").child("second")
		val c = root.child("third")
		ops.paste(access.item(a), b, false)
		assertEquals(a.readText(), b.readText())
		ops.paste(access.item(b), c, true)
		assertFalse(b.exists())
		assertEquals(a.readText(), c.readText())
		ops.trash(access.item(c))
		assertFalse(c.exists())
		val stored = requireNotNull(changes.last().trashed)
		assertEquals(a.readText(), stored.readText())
		ops.restore(stored, c)
		assertEquals(a.readText(), c.readText())
		assertFalse(stored.exists())
	}

	@Test fun allConflictChoicesAndFailedPreparationKeepOldBytes() = runBlocking {
		val a = text("a")
		val b = text("b")
		val original = access.item(a)
		for (choice in listOf(Collision.SKIP, Collision.KEEP_BOTH)) {
			FileOperations(access, { choice }).paste(original, b, false)
			assertEquals("b", b.readText())
		}
		assertEquals("a", root.child("b (1)").readText())
		val interrupted = FileOperations(access, { Collision.REPLACE }, progress = { throw CancellationException() })
		assertTrue(runCatching { interrupted.paste(original, b, false) }.exceptionOrNull() is CancellationException)
		assertEquals("b", b.readText())
		assertFalse(root.list()!!.any { it.startsWith(TEMP) })
		val changed = mutableListOf<Change>()
		FileOperations(access, { Collision.REPLACE }, after = { changed.add(it) }).paste(original, b, false)
		assertEquals("a", b.readText())
		assertEquals("b", requireNotNull(changed.first().trashed).readText())
		assertTrue(runCatching { interrupted.paste(original, a, true) }.isFailure)
		assertEquals("a", a.readText())
	}

	@Test fun zipRoundTripAndTraversalRejection() = runBlocking {
		val dir = folder("images")
		dir.child("1.jpg").writeText("page")
		val zip = root.child("safe.zip")
		val out = root.child("extract")
		val ops = FileOperations(access, { error("Unexpected collision") })
		ops.compress(listOf(access.item(dir)), zip)
		ops.extract(access.item(zip), out)
		assertEquals("page", out.child("images").child("1.jpg").readText())
		val bad = root.child("bad.zip")
		ZipOutputStream(bad.outputStream()).use { it.putNextEntry(ZipEntry("../escaped")) }
		assertTrue(runCatching { ops.extract(access.item(bad), root.child("unsafe")) }.isFailure)
		assertFalse(root.child("unsafe").exists())
		assertFalse(root.child("escaped").exists())
	}

	@Test fun cutBetweenVolumeRootsPublishesVerifiedTreeAndRetainsRecoveryCopy() = runBlocking {
		val phone = folder("phone")
		val card = folder("card")
		val source = phone.child("album").apply { mkdir() }
		source.child("page.png").writeText("original")
		val target = card.child("album")
		val volumes = FileAccess(listOf(phone, card))
		var change: Change? = null
		val ops = FileOperations(volumes, { error("Unexpected collision") }, after = { change = it })
		ops.paste(volumes.item(source), target, true)
		assertFalse(source.exists())
		assertEquals("original", target.child("page.png").readText())
		assertEquals("original", requireNotNull(change?.trashed).child("page.png").readText())
	}

	@Test fun directoryTransferCannotCreateRestrictedPathsOrRecurseIntoItself() = runBlocking {
		val source = folder("innocent")
		source.child("data").mkdir()
		val ops = FileOperations(access, { Collision.REPLACE })
		val item = access.item(source)
		assertTrue(runCatching { ops.paste(item, source.child("nested"), false) }.isFailure)
		assertTrue(runCatching { ops.paste(item, root.child("Android"), true) }.isFailure)
		assertTrue(source.child("data").isDirectory)
	}

	@Test fun normalCannotDiscoverOrTransferProtectedTreesEvenWithHiddenFiles() = runBlocking {
		val downloads = folder("downloads")
		val allowed = downloads.child("allowed").apply { writeText("test") }
		downloads.child("unknown").writeText("test")
		val parent = folder("public")
		val privateDir = parent.child("private").apply { mkdir() }
		val secret = privateDir.child(".secret").apply { writeText("secret") }
		val link = root.child("shortcut")
		Files.createSymbolicLink(link.toPath(), secret.toPath())
		val normal = FileAccess(listOf(root), setOf(privateDir), setOf(downloads), setOf(allowed))
		assertTrue(normal.list(root, "secret", hidden = true).isEmpty())
		assertEquals(listOf(allowed), normal.list(downloads).map { it.file })
		assertFalse(normal.allows(link))
		assertFalse(normal.allows(parent, writing = true))
		assertFalse(normal.allows(File(root, "Android/data/other")))
		assertFalse(normal.allows(File(root, "android/OBB")))
		val ops = FileOperations(normal, { error("Unexpected collision") })
		assertTrue(runCatching { ops.paste(normal.item(parent), root.child("copy"), false) }.isFailure)
		assertTrue(runCatching { ops.compress(listOf(normal.item(parent)), root.child("bad.zip")) }.isFailure)
		assertFalse(root.child("copy").exists())
		assertTrue(secret.exists())
	}

	@Test fun revokedPermissionAndStaleSelectionFailClosed() = runBlocking {
		var allowed = true
		val file = text("a")
		val guarded = FileAccess(listOf(root)) { allowed }
		val item = guarded.item(file)
		allowed = false
		assertTrue(runCatching { guarded.list(root) }.isFailure)
		assertTrue(runCatching { guarded.verify(item) }.isFailure)
		allowed = true
		file.writeText("replacement")
		assertTrue(runCatching { FileOperations(guarded, { Collision.SKIP }).trash(item) }.isFailure)
		assertEquals("replacement", file.readText())
	}

	@Test fun privatePathIdentityAndVisibilityChangeBlockPendingReplacement() = runBlocking {
		val privateFolder = folder("newly-private")
		privateFolder.child("protected.txt").writeText("protected")
		var current = true
		val guarded = FileAccess(listOf(root), privateIds = setOf(42L),
			pathId = { if (it == privateFolder.path) 42L else null }, current = { current })
		assertTrue(guarded.list(root, "protected", hidden = true).isEmpty())
		val source = text("source")
		val target = text("target")
		val ops = FileOperations(guarded, { current = false; Collision.REPLACE })
		assertTrue(runCatching { ops.paste(guarded.item(source), target, true) }.isFailure)
		assertEquals("source", source.readText())
		assertEquals("target", target.readText())
	}

	@Test fun largeDirectorySearchAndFilter() = runBlocking {
		repeat(2000) { text("photo-$it.jpg") }
		text(".hidden.jpg")
		text("photo.txt")
		assertEquals(2000, access.list(root, "photo", FileKind.IMAGE).size)
		assertEquals(2002, access.list(root, hidden = true).size)
		var calls = 0
		val cancelling = FileAccess(listOf(root)) {
			if (++calls > 10) throw CancellationException()
			true
		}
		assertTrue(runCatching { cancelling.list(root, "photo") }.exceptionOrNull() is CancellationException)
	}

	@Test fun sameNameSearchAndZipKeepBothRelativeParents() = runBlocking {
		val a = folder("A").child("01.txt").apply { writeText("one") }
		val b = folder("B").child("01.txt").apply { writeText("two") }
		val rows = access.list(root, "01.txt")
		assertEquals(listOf("A", "B"), rows.map { it.file.relativeParent(root) })
		val zip = root.child("both.zip")
		val out = root.child("out")
		val ops = FileOperations(access, { error("collision") })
		ops.compress(rows, zip)
		ops.extract(access.item(zip), out)
		assertEquals(a.readText(), File(out, "A/01.txt").readText())
		assertEquals(b.readText(), File(out, "B/01.txt").readText())
	}

	@Test fun writerAndReaderShareCountDepthExpansionAndDuplicateLimits() {
		val budget = ArchiveBudget(Long.MAX_VALUE)
		repeat(50_000) { budget.add("$it", 0) }
		fun problem(block: () -> Unit) = (runCatching(block).exceptionOrNull() as ArchiveFailure).problem
		assertEquals(ArchiveProblem.LIMIT, problem { budget.add("extra", 0) })
		val nested = ArchiveBudget(Long.MAX_VALUE)
		nested.add("a/".repeat(99) + "b", 8L * 1024 * 1024 * 1024)
		assertEquals(ArchiveProblem.LIMIT, problem { nested.add("a/".repeat(100) + "b", 0) })
		assertEquals(ArchiveProblem.LIMIT, problem { nested.add("extra", 1) })
		assertEquals(ArchiveProblem.SPACE, problem { ArchiveBudget(9).add("a", 10) })
		val duplicate = ArchiveBudget(1)
		duplicate.add("Title/a", 0)
		assertEquals(ArchiveProblem.DUPLICATE, problem { duplicate.add("title/A", 0) })
	}

	@Test fun rejectedZipNeverPublishesAndReportsTheReason() = runBlocking {
		val item = access.item(text("a"))
		val target = root.child("out.zip")
		val ops = FileOperations(access, { error("collision") })
		val duplicate = runCatching { ops.compress(listOf(item, item), target) }.exceptionOrNull()
		assertEquals(ArchiveProblem.DUPLICATE, (duplicate as ArchiveFailure).problem)
		assertFalse(target.exists())
		val bad = access.item(text("broken.zip"))
		val damaged = runCatching { ops.extract(bad, target) }.exceptionOrNull()
		assertEquals(ArchiveProblem.DAMAGED, (damaged as ArchiveFailure).problem)
		assertFalse(target.exists())
	}

	@Test fun backAndBookmarkRelocationUsePathBoundariesWithoutLoadedRows() {
		val source = root.child("A")
		val target = root.child("B")
		assertEquals(source, source.child("nested").navigationParent(root))
		assertNull(root.navigationParent(root))
		assertNull(source.navigationParent(target))
		assertEquals(target.child("nested"), source.child("nested").relocated(source, target))
		assertNull(source.child("nested").relocated(source, null))
		assertEquals(root.child("AB"), root.child("AB").relocated(source, null))
	}

	@Test fun reorderingALoadedSearchDoesNotTraverseAgain() = runBlocking {
		text("small")
		text("large").writeText("a much longer file")
		val rows = access.list(root)
		text("new")
		assertEquals(listOf("large", "small"), rows.sortedWith(FileOrder.SIZE.comparator()).map { it.file.name })
		assertEquals(3, access.list(root).size)
	}

	@Test fun storageChangeAfterPreparationStopsThePhysicalCommit() = runBlocking {
		val source = text("a")
		val target = root.child("b")
		var mounted = true
		val guarded = FileAccess(listOf(root), storageCurrent = { mounted })
		val ops = FileOperations(guarded, { error("collision") }, before = { mounted = false })
		val error = runCatching { ops.paste(guarded.item(source), target, true) }.exceptionOrNull()
		assertEquals("Storage changed", error?.message)
		assertTrue(source.exists() && !target.exists())
	}

	@Test fun chapterMappingRequiresUniqueLocationsAndIgnoresOrderAndTitles() {
		val a = MoveChapter(1, "old/a", "A/01.cbz")
		val b = MoveChapter(2, "old/b", "B/01.cbz")
		val c = MoveChapter(3, "new/c", "B/01.cbz")
		val d = MoveChapter(4, "new/d", "A/01.cbz")
		val before = listOf(a, b)
		assertEquals(mapOf(1L to d, 2L to c), matchChapters(before, listOf(c, d)))
		assertNull(matchChapters(before, listOf(c)))
		assertNull(matchChapters(before, listOf(c, d.copy(key = c.key))))
		assertNull(matchChapters(before, listOf(c, d.copy(id = c.id))))
		assertNull(matchChapters(before, listOf(c, d.copy(url = c.url))))
		assertNull(matchChapters(before, listOf(c, d.copy(key = "C/01.cbz"))))
	}

	@Test fun leavingDownloadsRequiresConsentBeforeCollisionOrJournal() = runBlocking {
		val managed = folder("downloads")
		val source = managed.child("book.cbz").apply { writeText("book") }
		val out = text("outside")
		val access = FileAccess(listOf(root), downloads = setOf(managed))
		val ops = FileOperations(access, { error("unexpected conflict") }, before = { error("unexpected journal") })
		assertTrue(access.leavesDownloads(managed, root.child("renamed")))
		assertFalse(access.leavesDownloads(source, managed.child("renamed.cbz")))
		assertEquals("Move requires confirmation", runCatching {
			ops.paste(access.item(source), out, true)
		}.exceptionOrNull()?.message)
		assertEquals("book", source.readText())
		assertEquals("outside", out.readText())
		val copy = root.child("copy")
		val move = root.child("moved")
		val allowed = FileOperations(access, { error("unexpected conflict") })
		assertTrue(allowed.paste(access.item(source), copy, false))
		assertTrue(allowed.paste(access.item(source), move, true, allowLeavingDownloads = true))
		assertFalse(source.exists())
		assertEquals("book", move.readText())
		assertEquals("book", copy.readText())
	}

	@Test fun analysisCountsOnlyVisibleFilesAndNeverAssumesMatchingContents() = runBlocking {
		val first = folder("a").child("notes.txt").apply { writeText("abc") }
		val other = folder("b").child("notes.txt").apply { writeText("xyz") }
		val largest = text("large.jpg")
		val secret = folder("private")
		secret.child("notes.txt").writeText("xyz")
		folder(BIN).child("notes.txt").writeText("abc")
		text(TEMP + "unfinished")
		text(".hidden")
		Files.createSymbolicLink(root.child("link").toPath(), secret.toPath())
		val normal = FileAccess(listOf(root), denied = setOf(secret))
		val result = normal.analyze(root, false)
		assertFalse(result.partial)
		assertEquals(2L, result.folders)
		assertEquals(3L, result.files)
		assertEquals(6L + largest.length(), result.bytes)
		assertEquals(mapOf(FileKind.DOCUMENT to 6L, FileKind.IMAGE to largest.length()), result.byKind)
		assertEquals(largest, result.largest.first().file)
		assertEquals(setOf(first, other), result.possibleCopies.single().toList().toSet())
		assertEquals(4L, normal.analyze(root, true).files)
		assertEquals("xyz", other.readText())
	}

	@Test fun analysisLimitsExamplesReportsPartialAndStopsOnCancellation() = runBlocking {
		var dir = root
		repeat(65) { dir = dir.child("d").apply { mkdir() } }
		dir.child("too-deep").writeText("nested")
		repeat(9) { folder("copy$it").child("same").writeText("1") }
		val result = access.analyze(root, false)
		assertTrue(result.partial && result.limitedCopies)
		assertEquals(9L, result.files)
		assertEquals(5, result.largest.size)
		assertEquals(5, result.possibleCopies.size)
		assertTrue(runCatching { access.analyze(root.child("missing"), false) }.exceptionOrNull() is java.io.IOException)
		val job = kotlinx.coroutines.Job()
		var checks = 0
		val interrupt = FileAccess(listOf(root), current = {
			if (++checks == 10) job.cancel()
			true
		})
		assertTrue(runCatching {
			kotlinx.coroutines.withContext(job) { interrupt.analyze(root, false) }
		}.exceptionOrNull() is CancellationException)
		assertTrue(checks < 20)
	}

	@Test fun analysisDistinguishesEmptyUnavailableAndChangingRoots() = runBlocking {
		assertEquals(0L, access.analyze(root, false).files)
		assertFalse(access.analyze(root, false).partial)
		val entry = text("note")
		assertTrue(runCatching { access.analyze(entry, false) }.exceptionOrNull() is java.io.IOException)
		val changed = FileAccess(listOf(root), privateIds = setOf(1L), pathId = {
			if (it == entry.path) check(root.setLastModified(10000L))
			null
		})
		assertTrue(changed.analyze(root, false).partial)
		assertFalse(changed.analyze(root, false).partial)
	}

	@Test fun previewReadsLargeUtf16AndStopsAtWholeCharacters() {
		val file = text("large.txt")
		for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE, Charsets.UTF_8)) {
			val text = "猫".repeat(40000)
			file.writeBytes(("\uFEFF" + text).toByteArray(charset))
			assertEquals(text to false, file.readTextPreview())
			val prefix = "A".repeat(TEXT_LIMIT - 1)
			file.writeBytes(("\uFEFF" + prefix + "🌱!").toByteArray(charset))
			assertEquals(prefix to true, file.readTextPreview())
		}
	}

	@Test fun textCopiesPreserveEncodingBomAndLineBreaks() {
		val file = root.child("story.txt")
		for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
			val input = "cerita\r\n猫\n"
			val output = "$input🌱"
			file.writeBytes(("\uFEFF" + input).toByteArray(charset))
			val doc = access.openText(access.item(file))
			assertEquals(charset, doc.charset)
			assertEquals(input, doc.text)
			val copy = root.child(charset.name())
			copy.writeNewText(doc.encode(output))
			assertEquals(copy.length(), doc.encodedSize(output).toLong())
			assertArrayEquals(("\uFEFF" + output).toByteArray(charset), copy.readBytes())
			assertThrows(java.nio.file.FileAlreadyExistsException::class.java) { copy.writeNewText(doc.encode("other")) }
			assertArrayEquals(("\uFEFF" + output).toByteArray(charset), copy.readBytes())
		}
		file.writeText("")
		assertArrayEquals("new".toByteArray(), access.openText(access.item(file)).encode("new"))
	}

	@Test fun editorRejectsBinaryBadEncodingAndOversizeWithoutTruncation() {
		val file = text("example.txt")
		for (bytes in listOf(byteArrayOf(65, 0, 66), byteArrayOf(0xc3.toByte()), byteArrayOf(-1, -2, 42))) {
			file.writeBytes(bytes)
			assertThrows(UnsupportedText::class.java) { access.openText(access.item(file)) }
		}
		file.writeText("a".repeat(TEXT_LIMIT + 1))
		assertThrows(TextTooLarge::class.java) { access.openText(access.item(file)) }
		file.writeText("a".repeat(TEXT_LIMIT))
		val doc = access.openText(access.item(file))
		assertEquals(65538, doc.encodedSize("猫".repeat(21846)))
		assertThrows(TextTooLarge::class.java) { doc.encode("猫".repeat(TEXT_LIMIT / 2)) }
		assertThrows(UnsupportedText::class.java) { doc.encode("\u0000") }
		assertEquals(doc.text, file.readText())
	}

	@Test fun failedPublicationAndConcurrentEditKeepTheOriginal() {
		val file = text("a.txt")
		val doc = access.openText(access.item(file))
		val bytes = doc.encode("edited")
		val stage = access.trashPath(file)
		stage.writeNewText(bytes)
		val staged = access.stat(stage)
		assertThrows(java.io.IOException::class.java) {
			doc.publish(access, staged, bytes) { _, _ ->
				throw java.io.IOException("Cannot replace")
			}
		}
		assertEquals("a.txt", file.readText())
		file.writeText("b.txt")
		check(file.setLastModified(doc.item.modified))
		assertEquals(doc.item, access.item(file))
		assertThrows(IllegalStateException::class.java) { doc.publish(access, staged, bytes) { _, _ -> fail() } }
		assertEquals("b.txt", file.readText())
		assertEquals("edited", stage.readText())
	}

	@Test fun textPublicationRechecksPrivateScopeManagedPathsAndStorage() {
		val file = text("data.txt")
		val item = access.item(file)
		val denied = FileAccess(listOf(root), denied = setOf(file))
		val managed = FileAccess(listOf(root), downloads = setOf(root))
		val doc = access.openText(item)
		assertFalse(managed.openText(item).writable)
		assertFalse(access.openText(item, protected = true).writable)
		assertThrows(IllegalStateException::class.java) { denied.openText(item) }
		for (policy in listOf(denied, managed, FileAccess(listOf(root), storageCurrent = { false }))) {
			assertThrows(IllegalStateException::class.java) { doc.verifySource(policy) }
		}
		Files.move(file.toPath(), root.child("real").toPath())
		Files.createSymbolicLink(file.toPath(), root.child("real").toPath())
		assertThrows(IllegalStateException::class.java) { doc.verifySource(access) }
		assertEquals("data.txt", file.readText())
	}

	@Test fun resumingAnEditRequiresTheSameVolumeAndBytes() {
		val file = text("note")
		var mounted = true
		val original = FileAccess(listOf(root), storageCurrent = { mounted })
		val draft = original.openText(original.item(file))
		draft.verifyReopen(access.openText(access.item(file)))
		mounted = false
		assertThrows(IllegalStateException::class.java) { draft.verifyReopen(access.openText(access.item(file))) }
		mounted = true
		file.writeText("edit")
		check(file.setLastModified(draft.item.modified))
		assertThrows(IllegalStateException::class.java) { draft.verifyReopen(access.openText(access.item(file))) }
	}
}
