package org.koitharu.kotatsu.settings.sources.catalog

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import org.koitharu.kotatsu.mihon.model.MihonApkProvenance
import org.koitharu.kotatsu.mihon.model.MihonExtensionInfo
import org.koitharu.kotatsu.mihon.model.MihonLoadResult
import org.koitharu.kotatsu.mihon.model.MihonMangaSource

/** Ephemeral row/sheet context. Never becomes a stored source identity or preference key. */
@Parcelize
data class CatalogInstalledContext(
	val packageName: String,
	val mode: ExtensionInstallMode,
	val ownerId: String?,
	val media: ExtensionStoreContentType,
	val versionCode: Long,
	val artifact: List<String>?,
) : Parcelable {
	internal fun matches(local: MihonExtensionInfo): Boolean =
		artifact != null && packageName == local.pkgName && versionCode == local.versionCode &&
			(mode == ExtensionInstallMode.SYSTEM) == local.isShared && artifact == local.apkProvenance?.catalogKey()

	internal fun matches(loaded: MihonLoadResult.Success): Boolean =
		artifact != null && packageName == loaded.pkgName && versionCode == loaded.versionCode &&
			(mode == ExtensionInstallMode.SYSTEM) == loaded.isShared && artifact == loaded.apkProvenance?.catalogKey()
}

internal fun MihonExtensionInfo.catalogContext(
	mode: ExtensionInstallMode,
	ownerId: String?,
	media: ExtensionStoreContentType,
) = CatalogInstalledContext(pkgName, mode, ownerId, media, versionCode, apkProvenance?.catalogKey())

private fun MihonApkProvenance.catalogKey(): List<String> = listOf(
	path, device.toString(), inode.toString(), size.toString(), modifiedSeconds.toString(),
	changedSeconds.toString(), modifiedNanos?.toString().orEmpty(), changedNanos?.toString().orEmpty(),
)

/** Build once per runtime snapshot, not once per package/source row. */
internal class CatalogRuntimeIndex(
	val generation: List<MihonLoadResult.Success>,
	wrappers: List<MihonMangaSource>,
) {
	private val packages = generation.groupBy { it.pkgName }
	private val idCounts = generation.flatMap { it.sources }.groupingBy { it.id }.eachCount()
	private val byId = wrappers.associateBy { it.sourceId }

	/** Null means not proven. An empty list means a validated package with no catalogue sources. */
	fun resolve(context: CatalogInstalledContext): List<MihonMangaSource>? {
		val loaded = packages[context.packageName]?.singleOrNull() ?: return null
		if (!context.matches(loaded)) return null
		return loaded.catalogueSources.map { raw ->
			if (idCounts[raw.id] != 1) return null
			val wrapper = byId[raw.id] ?: return null
			if (wrapper.pkgName != context.packageName || wrapper.catalogueSource !== raw) return null
			wrapper
		}
	}
}

internal data class CatalogInstalledRow(
	val source: MihonMangaSource,
	val individualEnabled: Boolean,
	val languageEnabled: Boolean,
	val packageHidden: Boolean,
) {
	val canOpen: Boolean get() = individualEnabled && languageEnabled && !packageHidden
	fun target() = CatalogSourceTarget(source.sourceId, source.language, canOpen, canConfigure = true)
}

internal sealed interface CatalogInstalledState {
	data object Loading : CatalogInstalledState
	data object Unavailable : CatalogInstalledState
	data object Stale : CatalogInstalledState
	data class Ready(
		val context: CatalogInstalledContext,
		val title: String,
		val version: String,
		val provider: String?,
		val rows: List<CatalogInstalledRow>,
		val generation: List<MihonLoadResult.Success>,
		val disabledIds: Set<String>,
		val hidden: Boolean,
		val nsfwDisabled: Boolean,
	) : CatalogInstalledState
}

internal data class CatalogInstallNotice(
	val context: CatalogInstalledContext? = null,
	val pluginSourceName: String? = null,
	val canOpen: Boolean = false,
)

/** The visible/search-filtered list is never an authorization for a package-wide mutation. */
internal fun catalogMutationIds(expectedIds: Set<Long>, currentIds: Collection<Long>, selectedId: Long?): Set<Long>? {
	val ids = currentIds.toSet()
	if (ids.isEmpty() || ids.size != currentIds.size || ids != expectedIds) return null
	return if (selectedId == null) ids else if (selectedId in ids) setOf(selectedId) else null
}
