package org.koitharu.kotatsu.download.domain.maintenance

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException

class MaintenanceLocationsTest {
	@get:Rule val temp = TemporaryFolder()

	@Test fun failedLocationsAreReportedOnceAndNotReusedForMatching() = runBlocking {
		val old = File(temp.root, "Android/data/other.app/files/manga")
		val denied = object : File(temp.root, "denied") {
			override fun isDirectory(): Boolean = throw SecurityException()
		}
		val broken = object : File(temp.root, "broken") {
			override fun getCanonicalPath(): String = throw IOException()
		}
		val interrupted = object : File(temp.root, "interrupted") {
			override fun isDirectory(): Boolean = throw CancellationException("operation only")
		}
		val sd = temp.newFolder("sd")
		val second = temp.newFolder("other")
		val chapter = File(sd, "downloads/Book/Chapter.cbz").apply { parentFile!!.mkdirs(); createNewFile() }
		val archive = File(second, "Other.cbz").apply { createNewFile() }
		val reported = ArrayList<File>()
		val locations = MaintenanceLocations(reported::add)
		val found = locations.discover(listOf(old, denied, broken, interrupted, sd, old, File(sd, "."), second))
		assertEquals(setOf(chapter.parentFile, archive), found.values.toSet())
		assertEquals(2, found.size)
		assertEquals(listOf(sd, second), locations.roots.toList())
		assertEquals(setOf(old, denied, broken, interrupted), locations.unavailable)
		assertEquals(listOf(old, denied, broken, interrupted), reported)
		assertNull(locations.read(sd) { throw DirectoryIteratorException(IOException()) })
		assertTrue(sd in locations.unavailable)
		assertEquals(archive.length(), locations.read(second) { archive.length() })
	}

	@Test fun cancellationOfTheCallerStopsTheScan() = runBlocking {
		val locations = MaintenanceLocations()
		var continued = false
		val job = launch {
			locations.read(temp.root) {
				cancel()
				throw CancellationException()
			}
			continued = true
		}
		job.join()
		assertTrue(job.isCancelled)
		assertFalse(continued)
		assertTrue(locations.unavailable.isEmpty())
	}
}
