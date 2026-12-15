package org.koitharu.kotatsu.details.data

import androidx.core.net.toUri
import org.koitharu.kotatsu.core.model.getLocale
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.withMergedBranches
import org.koitharu.kotatsu.core.model.withOverride
import org.koitharu.kotatsu.core.ui.model.MangaOverride
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.local.library.LOCAL_LIBRARY_SCHEME
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.util.ifNullOrEmpty
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import org.koitharu.kotatsu.reader.data.filterChapters
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import org.koitharu.kotatsu.sources.compat.ExhentaiTitlePolicy
import java.util.Locale

data class MangaDetails(
    private val manga: Manga,
    private val localManga: LocalManga?,
    private val override: MangaOverride?,
    val description: CharSequence?,
    val isLoaded: Boolean,
    /** True when this snapshot is the downloaded/local fallback because the source failed to load. */
    val isSourceLoadFailed: Boolean = false,
    /** Room details-snapshot timestamp (millis) this state was built from; 0 when unknown/local. */
    val snapshotUpdatedAt: Long = 0L,
) {

    constructor(manga: Manga) : this(
        manga = manga,
        localManga = null,
        override = null,
        description = null,
        isLoaded = false,
    )

    val id: Long
        get() = manga.id

    val sourceManga: Manga
        get() = manga

    internal val isOfficialExhentai: Boolean get() = EhentaiSourceFamily.isOfficialSource(manga.source.name)

    internal fun displayTitle(full: Boolean): String =
        override?.title?.takeIf { it.isNotEmpty() }
            ?: if (isOfficialExhentai && !full) ExhentaiTitlePolicy.compactTitle(manga.title) else manga.title

    val artist: String?
        get() = override?.artist?.trim()?.takeIf { it.isNotEmpty() }

    val displayDescription: CharSequence?
        get() = override?.description?.takeIf { it.isNotBlank() } ?: description ?: manga.description

    val allChapters: List<MangaChapter> by lazy { mergeChapters() }

    val chapters: Map<String?, List<MangaChapter>> by lazy {
        allChapters.groupBy { it.branch }
    }

    val isLocal
        get() = manga.isLocal

    val local: LocalManga?
        get() = localManga ?: if (manga.isLocal && manga.url.toUri().scheme != LOCAL_LIBRARY_SCHEME) LocalManga(manga) else null

    val coverUrl: String?
        get() = override?.coverUrl
            .ifNullOrEmpty { manga.coverUrl }
            .ifNullOrEmpty { localManga?.manga?.coverUrl }
            ?.nullIfEmpty()

    val backdropUrl: String?
        get() = override?.coverUrl
            .ifNullOrEmpty { manga.largeCoverUrl }
            .ifNullOrEmpty { manga.coverUrl }
            .ifNullOrEmpty { localManga?.manga?.coverUrl }
            ?.nullIfEmpty()

    val isRestricted: Boolean
        get() = manga.state == MangaState.RESTRICTED

    private val mergedManga by lazy {
        val base = if (localManga == null) {
            manga.withOverride(override)
        } else {
            manga.copy(
                title = override?.title.ifNullOrEmpty { manga.title },
                coverUrl = override?.coverUrl.ifNullOrEmpty { manga.coverUrl },
                largeCoverUrl = override?.coverUrl.ifNullOrEmpty { manga.largeCoverUrl },
                contentRating = override?.contentRating ?: manga.contentRating,
                chapters = allChapters,
            )
        }
        base.copy(
            authors = override?.author.toAuthorsOrNull() ?: base.authors,
            description = override?.description?.takeIf { it.isNotBlank() } ?: base.description,
        )
    }

    fun toManga() = mergedManga

    internal fun screenSnapshot(): MangaDetails =
        if (isLocal || localManga == null) this else copy(localManga = null)

    fun withOverride(override: MangaOverride?) = copy(override = override)

    fun withMergedBranches() = copy(
        manga = manga.withMergedBranches(),
        localManga = localManga?.let { it.copy(manga = it.manga.withMergedBranches()) },
    )

	fun coverUrl(preferLarge: Boolean = false): String? =
		override?.coverUrl
			.ifNullOrEmpty { if (preferLarge) manga.largeCoverUrl else null }
			.ifNullOrEmpty { manga.coverUrl }
			.ifNullOrEmpty { localManga?.manga?.coverUrl }
			?.nullIfEmpty()

    fun getLocale(): Locale? {
        findAppropriateLocale(chapters.keys.singleOrNull())?.let { return it }
        return manga.source.getLocale()
    }

    fun filterChapters(branch: String?) = copy(
        manga = manga.filterChapters(branch),
        localManga = localManga?.run { copy(manga = manga.filterChapters(branch)) },
    )

    private fun mergeChapters(): List<MangaChapter> {
        val chapters = manga.chapters
        val localChapters = local?.manga?.chapters.orEmpty()
        if (chapters.isNullOrEmpty()) return localChapters
        val localMap = if (localChapters.isNotEmpty()) {
            localChapters.associateByTo(LinkedHashMap(localChapters.size)) { it.id }
        } else null
        val result = ArrayList<MangaChapter>(chapters.size)
        val version = local?.exhentaiContentVersion
        for (chapter in chapters) {
            // A new byte version of the standard chapter replaces its visible row; the old
            // personal records remain under their original ID. A renamed chapter has a different
            // logical ID and still appears as a separate row beside the original online chapter.
            val localId = if (version?.logicalChapterId == chapter.id) version.chapterId else chapter.id
            val local = localMap?.remove(localId)
            result += local ?: chapter
        }
        if (!localMap.isNullOrEmpty()) result.addAll(localMap.values)
        return result
    }

    private fun findAppropriateLocale(name: String?): Locale? {
        if (name.isNullOrEmpty()) return null
        return Locale.getAvailableLocales().find { lc ->
            name.contains(lc.getDisplayName(lc), ignoreCase = true) ||
                name.contains(lc.getDisplayName(Locale.ENGLISH), ignoreCase = true) ||
                name.contains(lc.getDisplayLanguage(lc), ignoreCase = true) ||
                name.contains(lc.getDisplayLanguage(Locale.ENGLISH), ignoreCase = true)
        }
    }

    private fun String?.toAuthorsOrNull(): Set<String>? {
        val values = this
            ?.split(',', '\n')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()
        return values.takeIf { it.isNotEmpty() }
    }
}
