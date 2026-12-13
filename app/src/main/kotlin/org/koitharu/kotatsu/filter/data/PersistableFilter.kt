package org.koitharu.kotatsu.filter.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonIgnoreUnknownKeys
import org.koitharu.kotatsu.core.model.MangaSourceSerializer
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.util.Base64

@Serializable
@JsonIgnoreUnknownKeys
data class PersistableFilter(
    @SerialName("name")
    val name: String,
    @Serializable(with = MangaSourceSerializer::class)
    @SerialName("source")
    val source: MangaSource,
    @Serializable(with = MangaListFilterSerializer::class)
    @SerialName("filter")
    val filter: MangaListFilter,
    @SerialName("sort_order")
    val sortOrder: String? = null,
    // Keep the actual preferences key on read, including legacy signed integer IDs.
    @Transient
    val id: String = "name:" + Base64.getUrlEncoder().encodeToString(name.toByteArray()),
) {
    companion object {

        const val MAX_TITLE_LENGTH = 18
    }
}
