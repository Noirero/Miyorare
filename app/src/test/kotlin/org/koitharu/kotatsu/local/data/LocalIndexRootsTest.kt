package org.koitharu.kotatsu.local.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LocalIndexRootsTest {
	private val normal = File("/fixture/normal")
	private val nested = File(normal, "private")
	private val protectedPath = File(nested, "downloads/title")
	private val sibling = File(normal, "private-other/title")
	private val offline = LocalIndexRoots(setOf(normal, nested), setOf(normal))
	private val online = LocalIndexRoots(setOf(normal, nested), setOf(normal, nested))

	@Test fun readableAncestorDoesNotAuthorizeUnavailableNestedRoot() {
		assertEquals(nested, offline.rootFor(protectedPath))
		assertFalse(offline.isReadablePath(protectedPath))
		assertTrue(offline.isReadablePath(sibling))
		assertNull(offline.rootFor(File("/fixture/normal-other/title")))
	}

	@Test fun availableNestedRootRemainsReadableUnderUnavailableAncestor() {
		val roots = LocalIndexRoots(setOf(normal, nested), setOf(nested))
		assertTrue(roots.isReadablePath(protectedPath))
		assertFalse(roots.isReadablePath(sibling))
	}

	@Test fun rebuildPreservesUnavailableAndFailedScanRootsAcrossTransitions() {
		assertEquals(setOf(nested), online.preservationRoots(offline, emptySet()))
		assertEquals(setOf(nested), offline.preservationRoots(online, emptySet()))
		assertEquals(setOf(nested), online.preservationRoots(online, setOf(nested)))
		assertTrue(online.preservationRoots(online, emptySet()).isEmpty())
	}

	@Test fun forgottenRootsAreNotPreservedAndNewRegistrationsWereNotScanned() {
		val forgotten = LocalIndexRoots(setOf(normal), setOf(normal))
		assertTrue(forgotten.preservationRoots(offline, setOf(nested)).isEmpty())
		assertEquals(setOf(nested), online.preservationRoots(forgotten, emptySet()))
	}
}
