package org.koitharu.kotatsu.suggestions.ui

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transform

/** A skipped source emits nothing. A failed fetch emits null. An empty page is a success. */
internal suspend fun <T> Flow<List<T>?>.collectSuggestionPages(limit: Int): List<T>? {
	var failed = false
	var succeeded = false
	val items = transform<List<T>?, T> { page ->
		if (page == null) {
			failed = true
		} else {
			succeeded = true
			for (item in page) emit(item)
		}
	}.take(limit).toList()
	return if (failed && !succeeded) null else items
}
