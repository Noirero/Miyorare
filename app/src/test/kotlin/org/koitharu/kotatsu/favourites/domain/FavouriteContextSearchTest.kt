package org.koitharu.kotatsu.favourites.domain

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

class FavouriteContextSearchTest {
	@Test fun privateDetailsSearchCannotBeConsumedByNormalOrReplayed() {
		val searches = FavouriteContextSearch()
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		for (query in listOf("Private title", "Private author")) {
			val token = searches.offer(privateSpace, query)
			assertFalse(token.contains(query))
			assertNull(searches.take(normal, token))
			val next = searches.offer(privateSpace, query)
			val other = searches.offer(normal, "Normal title")
			assertEquals(query, searches.take(privateSpace, next))
			assertNull(searches.take(privateSpace, next))
			assertNull(FavouriteContextSearch().take(normal, other))
			assertEquals("Normal title", searches.take(normal, other))
		}
	}
}
