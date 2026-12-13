package org.koitharu.kotatsu.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadDestinationWarningTest {

	@get:Rule val folder = TemporaryFolder()

	@Test
	fun equalAndNestedRootsShowWarningInEitherDirection() {
		val normal = folder.newFolder("manga")
		val nested = File(normal, "private")
		assertTrue(downloadDestinationsShareOrNest(normal, normal))
		assertTrue(downloadDestinationsShareOrNest(normal, nested))
		assertTrue(downloadDestinationsShareOrNest(nested, normal))
		assertTrue(downloadDestinationsShareOrNest(normal, File(normal, "sub/..")))
		assertFalse(nested.exists())
	}

	@Test
	fun separateRootsWithCommonPrefixDoNotWarn() {
		val normal = folder.newFolder("manga")
		val separate = File(folder.root, "manga-private")
		assertFalse(downloadDestinationsShareOrNest(normal, separate))
		assertFalse(downloadDestinationsShareOrNest(separate, normal))
		assertFalse(downloadDestinationsShareOrNest(null, normal))
		assertFalse(downloadDestinationsShareOrNest(normal, null))
	}
}
