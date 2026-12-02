package org.koitharu.kotatsu.backup

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.backup.model.MihonBackup
import org.koitharu.kotatsu.backup.model.MihonBackupCategory
import org.koitharu.kotatsu.backup.model.MihonBackupManga
import org.koitharu.kotatsu.backup.model.MihonBackupSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class MihonBackupWireTest {

	@Test
	fun `streamed top level fields remain Mihon protobuf compatible`() = runTest {
		val output = ByteArrayOutputStream()
		MihonBackupWire.writeMessage(
			output,
			MihonBackupWire.FIELD_MANGA,
			serializer<MihonBackupManga>(),
			MihonBackupManga(source = 123L, url = "/manga/1", title = "One"),
		)
		MihonBackupWire.writeMessage(
			output,
			MihonBackupWire.FIELD_CATEGORY,
			serializer<MihonBackupCategory>(),
			MihonBackupCategory(name = "Library", order = 0L, id = 7L),
		)
		MihonBackupWire.writeMessage(
			output,
			MihonBackupWire.FIELD_SOURCE,
			serializer<MihonBackupSource>(),
			MihonBackupSource(name = "Fixture", sourceId = 123L),
		)

		val decoded = ProtoBuf.decodeFromByteArray(MihonBackup.serializer(), output.toByteArray())
		assertEquals("One", decoded.backupManga.single().title)
		assertEquals("Library", decoded.backupCategories.single().name)
		assertEquals(123L, decoded.backupSources.single().sourceId)
	}

	@Test
	fun `scalar skips are counted once and length-delimited fields reach the consumer`() = runTest {
		val bytes = byteArrayOf(80, 1, 81, 0, 0, 0, 0, 0, 0, 0, 0, 82, 1, 42, 85, 0, 0, 0, 0, 10, 0)
		var scalarSkips = 0
		val fields = mutableListOf<Int>()
		MihonBackupWire.forEachMessage(bytes.inputStream(), onSkippedScalar = { scalarSkips++ }) { field, _ -> fields += field }
		assertEquals(3, scalarSkips)
		assertEquals(listOf(10, 1), fields)
	}

	@Test
	fun `truncated scalar is not reported as a successful skip`() = runTest {
		var scalarSkips = 0
		val error = runCatching {
			MihonBackupWire.forEachMessage(byteArrayOf(81, 0).inputStream(), onSkippedScalar = { scalarSkips++ }) { _, _ -> }
		}.exceptionOrNull()
		assertTrue(error is java.io.EOFException)
		assertEquals(0, scalarSkips)
	}

	@Test
	fun `malformed unknown fields still fail before a report can succeed`() = runTest {
		val malformed = listOf(
			byteArrayOf(80, 0x80.toByte()), // truncated varint
			byteArrayOf(82, 4, 1), // truncated length-delimited field
			byteArrayOf(83), // unsupported wire type
			byteArrayOf(82, 0x81.toByte(), 0x80.toByte(), 0x80.toByte(), 0x10), // 32 MiB + 1
		)
		for (bytes in malformed) {
			val error = runCatching {
				MihonBackupWire.forEachMessage(bytes.inputStream()) { _, _ -> error("Malformed field was delivered") }
			}.exceptionOrNull()
			assertTrue(error is java.io.IOException)
		}
	}

	@Test
	fun `wire walker processes fifty thousand manga messages incrementally`() = runTest {
		val output = ByteArrayOutputStream()
		repeat(50_000) { index ->
			MihonBackupWire.writeMessage(
				output,
				MihonBackupWire.FIELD_MANGA,
				serializer<MihonBackupManga>(),
				MihonBackupManga(
					source = 123L,
					url = "/manga/$index",
					title = "Manga $index",
				),
			)
		}

		var count = 0
		var lastTitle = ""
		MihonBackupWire.forEachMessage(ByteArrayInputStream(output.toByteArray())) { field, payload ->
			assertEquals(MihonBackupWire.FIELD_MANGA, field)
			val manga = MihonBackupWire.decodeMessage(payload, serializer<MihonBackupManga>())
			lastTitle = manga.title
			count++
		}

		assertEquals(50_000, count)
		assertEquals("Manga 49999", lastTitle)
		assertTrue(output.size() > 0)
	}
}
