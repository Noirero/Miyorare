package org.koitharu.kotatsu.download.ui.list.chapters

/**
 * State of an expanded download card's chapter list. Unlike the previous nullable list,
 * a metadata load failure is an explicit state: the expanded area must show that the
 * chapters could not be loaded instead of staying silently empty forever.
 */
sealed interface DownloadChaptersState {

	object Loading : DownloadChaptersState

	data class Loaded(val chapters: List<DownloadChapter>) : DownloadChaptersState

	object Failed : DownloadChaptersState
}
