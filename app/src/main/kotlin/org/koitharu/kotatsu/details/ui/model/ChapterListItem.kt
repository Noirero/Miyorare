package org.koitharu.kotatsu.details.ui.model

import android.content.res.Resources
import android.text.format.DateUtils
import org.jsoup.internal.StringUtil.StringJoiner
import org.koitharu.kotatsu.core.model.getLocalizedTitle
import org.koitharu.kotatsu.details.ui.pager.ChapterTitleMode
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.parsers.model.MangaChapter
import kotlin.experimental.and
import org.koitharu.kotatsu.details.data.ChapterPersonalKey
import org.koitharu.kotatsu.details.data.ChapterPersonalMetadata
import org.koitharu.kotatsu.details.ui.gridNumberLabel

data class ChapterListItem(
	val chapter: MangaChapter,
	val flags: Byte,
	val titleMode: ChapterTitleMode = ChapterTitleMode.SOURCE,
	val personalKey: ChapterPersonalKey = ChapterPersonalKey.of(chapter),
	val personalMetadata: ChapterPersonalMetadata = ChapterPersonalMetadata(),
	val lastReadPage: Int? = null,
	val lastReadTotalPages: Int? = null,
	val isSwipeBookmarked: Boolean = false,
	val ratingsAllowed: Boolean = false,
	val notesAllowed: Boolean = true,
) : ListModel {

	private var cachedTitle: String? = null

	var description: String? = null
		private set
		get() {
			if (field != null) return field
			field = buildDescription()
			return field
		}

	var uploadDate: CharSequence? = null
		private set
		get() {
			if (field != null) return field
			if (chapter.uploadDate == 0L) return null
			field = DateUtils.getRelativeTimeSpanString(
				chapter.uploadDate,
				System.currentTimeMillis(),
				DateUtils.DAY_IN_MILLIS,
			)
			return field
		}

	val canDownload: Boolean
		get() = chapter.source != org.koitharu.kotatsu.core.model.LocalMangaSource

	val isDownloading: Boolean
		get() = hasFlag(FLAG_DOWNLOADING)

	val isCurrent: Boolean
		get() = hasFlag(FLAG_CURRENT)

	val isUnread: Boolean
		get() = hasFlag(FLAG_UNREAD)

	val isDownloaded: Boolean
		get() = hasFlag(FLAG_DOWNLOADED)

	val isBookmarked: Boolean
		get() = hasFlag(FLAG_BOOKMARKED)

	val isNew: Boolean
		get() = hasFlag(FLAG_NEW)

	val isGrid: Boolean
		get() = hasFlag(FLAG_GRID)

	operator fun contains(query: String): Boolean = with(chapter) {
		title?.contains(query, ignoreCase = true) == true
			|| numberString()?.contains(query) == true
			|| volumeString()?.contains(query) == true
	}

	fun getGridTitle(resources: Resources): String = chapter.gridNumberLabel() ?: if (chapter.number.isFinite()) {
		chapter.getLocalizedTitle(resources)
	} else {
		chapter.title?.takeIf { it.isNotBlank() } ?: resources.getString(org.koitharu.kotatsu.R.string.unnamed_chapter)
	}

	fun getTitle(resources: Resources): String {
		cachedTitle?.let {
			return it
		}
		return when (titleMode) {
			ChapterTitleMode.SOURCE -> chapter.getLocalizedTitle(resources)
			ChapterTitleMode.NUMBER -> chapter.numberString()
				?.let { resources.getString(org.koitharu.kotatsu.R.string.chapter_number, it) }
				?: chapter.getLocalizedTitle(resources)
		}.also {
			cachedTitle = it
		}
	}

	fun withTitleMode(value: ChapterTitleMode): ChapterListItem {
		return if (titleMode == value) this else copy(titleMode = value)
	}

	fun withDownloading(value: Boolean): ChapterListItem {
		val updatedFlags = if (value) {
			(flags.toInt() or FLAG_DOWNLOADING.toInt()).toByte()
		} else {
			(flags.toInt() and FLAG_DOWNLOADING.toInt().inv()).toByte()
		}
		return if (updatedFlags == flags) this else copy(flags = updatedFlags)
	}


	fun getDescription(resources: Resources): String {
		val page = lastReadPage?.takeIf { it >= 0 } ?: return description.orEmpty()
		val total = lastReadTotalPages?.takeIf { it > 0 }
		val label = if (total != null) {
			resources.getString(org.koitharu.kotatsu.R.string.chapter_last_read_page_total, page + 1, total)
		} else {
			resources.getString(org.koitharu.kotatsu.R.string.chapter_last_read_page, page + 1)
		}
		return listOfNotNull(description?.takeIf { it.isNotBlank() }, label).joinToString(" • ")
	}

	private fun buildDescription(): String {
		val joiner = StringJoiner(" • ")
		if (titleMode == ChapterTitleMode.SOURCE) {
			chapter.numberString()?.let {
				joiner.add("#").append(it)
			}
		}
		uploadDate?.let { date ->
			joiner.add(date.toString())
		}
		chapter.scanlator?.let { scanlator ->
			if (scanlator.isNotBlank()) {
				joiner.add(scanlator)
			}
		}
		return joiner.complete()
	}

	private fun hasFlag(flag: Byte): Boolean {
		return (flags and flag) == flag
	}

	override fun areItemsTheSame(other: ListModel): Boolean {
		return other is ChapterListItem && chapter.id == other.chapter.id
	}

	override fun getChangePayload(previousState: ListModel): Any? {
		if (previousState !is ChapterListItem) {
			return super.getChangePayload(previousState)
		}
		return if (chapter == previousState.chapter && personalMetadata == previousState.personalMetadata && lastReadPage == previousState.lastReadPage && lastReadTotalPages == previousState.lastReadTotalPages && isSwipeBookmarked == previousState.isSwipeBookmarked && ratingsAllowed == previousState.ratingsAllowed && notesAllowed == previousState.notesAllowed && flags != previousState.flags) {
			flags
		} else {
			super.getChangePayload(previousState)
		}
	}

	companion object {

		const val FLAG_DOWNLOADING: Byte = 1
		const val FLAG_UNREAD: Byte = 2
		const val FLAG_CURRENT: Byte = 4
		const val FLAG_NEW: Byte = 8
		const val FLAG_BOOKMARKED: Byte = 16
		const val FLAG_DOWNLOADED: Byte = 32
		const val FLAG_GRID: Byte = 64
	}
}
