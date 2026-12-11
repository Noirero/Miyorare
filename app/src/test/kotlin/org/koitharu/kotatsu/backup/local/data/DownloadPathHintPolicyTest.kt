package org.koitharu.kotatsu.backup.local.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.backup.local.domain.BackupSection
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

class DownloadPathHintPolicyTest {

	@Test
	fun `hints outside the selected favourites sections are rejected`() {
		assertEquals(
			emptySet<FavouriteSpace>(),
			DownloadPathHintPolicy.spacesToWrite(setOf(BackupSection.HISTORY), privateFavouritesIncluded = false),
		)
		assertEquals(
			setOf(FavouriteSpace.PRIVATE),
			DownloadPathHintPolicy.spacesToWrite(setOf(BackupSection.HISTORY), privateFavouritesIncluded = true),
		)
		assertEquals(
			setOf(FavouriteSpace.NORMAL),
			DownloadPathHintPolicy.spacesToWrite(
				setOf(BackupSection.CATEGORIES, BackupSection.FAVOURITES),
				privateFavouritesIncluded = false,
			),
		)
		assertEquals(
			setOf(FavouriteSpace.NORMAL, FavouriteSpace.PRIVATE),
			DownloadPathHintPolicy.spacesToRestore(
				setOf(BackupSection.CATEGORIES, BackupSection.FAVOURITES),
				privateFavouritesRestored = true,
			),
		)
		assertEquals(
			setOf(FavouriteSpace.PRIVATE),
			DownloadPathHintPolicy.spacesToRestore(setOf(BackupSection.HISTORY), privateFavouritesRestored = true),
		)
	}

	@Test
	fun `hints are written only for exported favourites`() {
		val exported = mapOf(FavouriteSpace.NORMAL to setOf(1L), FavouriteSpace.PRIVATE to setOf(2L))
		assertTrue(
			DownloadPathHintPolicy.isHintAllowed(
				FavouriteSpace.NORMAL, setOf(FavouriteSpace.NORMAL), 1L, exported,
			),
		)
		assertFalse(
			DownloadPathHintPolicy.isHintAllowed(
				FavouriteSpace.NORMAL, setOf(FavouriteSpace.NORMAL), 2L, exported,
			),
		)
		assertFalse(
			DownloadPathHintPolicy.isHintAllowed(
				FavouriteSpace.PRIVATE, setOf(FavouriteSpace.NORMAL), 2L, exported,
			),
		)
	}
}
