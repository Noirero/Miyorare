package org.koitharu.kotatsu.core.os

import org.junit.Assert.assertEquals
import org.junit.Test

class DynamicShortcutPublicationTest {
	@Test fun oldIconsCannotRepopulateAnEmptyLauncherEvenAfterReenabling() {
		var enabled = true
		val publication = DynamicShortcutPublication { enabled }
		val pending = publication.generation
		var launcher = ""
		publication.publish(pending) { launcher = "first" }
		assertEquals("first", launcher)
		enabled = false
		publication.publish(pending) { error("disabled before preference callback") }
		publication.clear { launcher = "" }
		publication.publish(pending) { launcher = "late" }
		assertEquals("", launcher)
		enabled = true
		publication.publish(pending) { launcher = "stale" }
		assertEquals("", launcher)
		publication.publish(publication.generation) { launcher = "new" }
		assertEquals("new", launcher)
	}
}
