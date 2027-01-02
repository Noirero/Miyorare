package org.koitharu.kotatsu.favourites.groups.tracking

import dagger.Reusable
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupTrackingEntity
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupsRepository
import org.koitharu.kotatsu.scrobbling.common.domain.ScrobblerRepositoryMap
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaType
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import javax.inject.Inject

data class LibraryGroupTracking(
	val service: ScrobblerService,
	val rateId: Long,
	val targetId: Long,
	val targetTitle: String,
	val targetUrl: String?,
	val status: String?,
	val progress: Int,
	val rating: Float,
	val comment: String?,
	val lastSyncAt: Long,
)

@Reusable
class LibraryGroupTrackingRepository @Inject constructor(
	private val db: MangaDatabase,
	private val groupsRepository: LibraryGroupsRepository,
	private val repositories: ScrobblerRepositoryMap,
	private val remote: LibraryGroupRemoteTrackingGateway,
) {

	private val dao
		get() = db.getLibraryGroupTrackingDao()

	fun observe(groupId: Long): Flow<List<LibraryGroupTracking>> = dao.observe(groupId)
		.map { rows -> rows.mapNotNull { toDomain(it, null) } }
		.distinctUntilChanged()

	suspend fun get(groupId: Long, scoreOrigin: FavouriteSpace? = null): List<LibraryGroupTracking> =
		dao.findAll(groupId).mapNotNull { toDomain(it, scoreOrigin) }

	fun availableServices(): List<ScrobblerService> = ScrobblerService.values().filter { service ->
		service != ScrobblerService.MANGAUPDATES && repositories[service].isAuthorized
	}

	suspend fun search(service: ScrobblerService, query: String): List<ScrobblerManga> {
		require(repositories[service].isAuthorized) { "Sign in to this tracking service first" }
		val normalized = query.trim()
		require(normalized.isNotEmpty()) { "Tracking search cannot be empty" }
		return repositories[service].findManga(normalized, 0, ScrobblerMangaType.MANGA)
	}

	suspend fun getMetadata(service: ScrobblerService, targetId: Long): ScrobblerMangaInfo {
		require(repositories[service].isAuthorized) { "Sign in to this tracking service first" }
		return repositories[service].getMangaInfo(targetId)
	}

	suspend fun link(
		groupId: Long,
		space: FavouriteSpace,
		service: ScrobblerService,
		target: ScrobblerManga,
		groupProgress: Int,
		scoreOrigin: FavouriteSpace? = null,
	): LibraryGroupTracking {
		requireNotNull(groupsRepository.getGroup(groupId, space)) { "Library group is no longer available" }
		require(repositories[service].isAuthorized) { "Sign in to this tracking service first" }
		val original = dao.find(groupId, service.id)
		val account = repositories[service].takeIf { space == FavouriteSpace.NORMAL && scoreOrigin == space }?.loadUser()?.id
		val stamp = maxOf(System.currentTimeMillis(), (original?.scoreUpdatedAt ?: 0L) + 1)
		var remoteRate = remote.ensureLinked(service, target.id)
		val fetchedScore = remoteRate.rating
		if (groupProgress > remoteRate.progress && canSyncWithoutScore(service)) {
			remoteRate = remote.syncProgress(service, remoteRate, groupProgress)
		}
		val confirmed = account?.takeIf { repositories[service].cachedUser?.id == it }
		val fetched = remoteRate.toEntity(
			groupId = groupId,
			service = service,
			targetTitle = target.name,
			targetUrl = target.url,
		).copy(rating = fetchedScore, scoreAccountId = confirmed, scoreUpdatedAt = if (confirmed != null) stamp else 0L)
		val entity = db.withTransaction {
			val current = dao.find(groupId, service.id)
			check(current == original) { "Tracking link changed" }
			val saved = if (confirmed == null && current?.targetId == fetched.targetId) {
				fetched.copy(rating = current.rating, scoreAccountId = current.scoreAccountId, scoreUpdatedAt = current.scoreUpdatedAt)
			} else fetched
			dao.upsert(saved)
			saved
		}
		return requireNotNull(toDomain(entity, scoreOrigin))
	}

	suspend fun refresh(
		groupId: Long,
		space: FavouriteSpace,
		service: ScrobblerService,
		scoreOrigin: FavouriteSpace? = null,
	): LibraryGroupTracking {
		requireNotNull(groupsRepository.getGroup(groupId, space)) { "Library group is no longer available" }
		val current = requireNotNull(dao.find(groupId, service.id)) { "Tracking link is no longer available" }
		val refreshed = remote.refresh(service, current.toRemote()).toEntity(
			groupId = groupId,
			service = service,
			targetTitle = current.targetTitle,
			targetUrl = current.targetUrl,
		)
		val saved = saveProgress(current, refreshed)
		return requireNotNull(toDomain(saved, scoreOrigin))
	}

	suspend fun syncProgress(
		groupId: Long,
		space: FavouriteSpace,
		progress: Int,
		scoreOrigin: FavouriteSpace? = null,
	): List<LibraryGroupTracking> {
		requireNotNull(groupsRepository.getGroup(groupId, space)) { "Library group is no longer available" }
		val normalizedProgress = progress.coerceAtLeast(0)
		val result = ArrayList<LibraryGroupTracking>()
		for (current in dao.findAll(groupId)) {
			val service = ScrobblerService.values().firstOrNull { it.id == current.service } ?: continue
			val mayShareScore = {
				scoreOrigin == FavouriteSpace.NORMAL && space == scoreOrigin && current.scoreUpdatedAt > 0 &&
					current.scoreAccountId != null && current.scoreAccountId == repositories[service].cachedUser?.id &&
					repositories[service].isAuthorized
			}
			if (!repositories[service].isAuthorized || (!canSyncWithoutScore(service) && !mayShareScore())) {
				toDomain(current, scoreOrigin)?.let(result::add)
				continue
			}
			val synced = remote.syncProgress(service, current.toRemote(), normalizedProgress, mayShareScore).toEntity(
				groupId = groupId,
				service = service,
				targetTitle = current.targetTitle,
				targetUrl = current.targetUrl,
			)
			toDomain(saveProgress(current, synced), scoreOrigin)?.let(result::add)
		}
		return result
	}

	suspend fun unlink(
		groupId: Long,
		space: FavouriteSpace,
		service: ScrobblerService,
	) {
		requireNotNull(groupsRepository.getGroup(groupId, space)) { "Library group is no longer available" }
		// Match normal manga tracking semantics: unlink locally without deleting the user's remote list entry.
		dao.delete(groupId, service.id)
	}

	private fun RemoteLibraryGroupRate.toEntity(
		groupId: Long,
		service: ScrobblerService,
		targetTitle: String,
		targetUrl: String?,
	) = LibraryGroupTrackingEntity(
		groupId = groupId,
		service = service.id,
		rateId = rateId,
		targetId = targetId,
		targetTitle = targetTitle.trim(),
		targetUrl = targetUrl?.trim()?.takeIf { it.isNotEmpty() },
		status = status?.trim()?.takeIf { it.isNotEmpty() },
		progress = progress.coerceAtLeast(0),
		rating = rating.coerceIn(0f, 1f),
		comment = comment?.trim()?.takeIf { it.isNotEmpty() },
		lastSyncAt = System.currentTimeMillis(),
	)

	private fun LibraryGroupTrackingEntity.toRemote() = RemoteLibraryGroupRate(
		rateId = rateId,
		targetId = targetId,
		status = status,
		progress = progress,
		rating = rating,
		comment = comment,
	)

	private suspend fun saveProgress(original: LibraryGroupTrackingEntity, refreshed: LibraryGroupTrackingEntity): LibraryGroupTracking =
		db.withTransaction {
			val current = requireNotNull(dao.find(original.groupId, original.service))
			check(current.targetId == original.targetId && current.rateId == original.rateId &&
				refreshed.targetId == current.targetId && refreshed.rateId == current.rateId) { "Tracking link changed" }
			refreshed.copy(
				rating = current.rating, scoreAccountId = current.scoreAccountId, scoreUpdatedAt = current.scoreUpdatedAt,
			).also { dao.upsert(it) }
		}

	private fun canSyncWithoutScore(service: ScrobblerService): Boolean = when (service) {
		ScrobblerService.ANILIST, ScrobblerService.MAL, ScrobblerService.KITSU, ScrobblerService.SHIKIMORI -> true
		ScrobblerService.MANGAUPDATES, ScrobblerService.MANGABAKA -> false
	}

	private fun toDomain(entity: LibraryGroupTrackingEntity, scoreOrigin: FavouriteSpace?): LibraryGroupTracking? {
		val service = ScrobblerService.values().firstOrNull { it.id == entity.service } ?: return null
		val canShow = scoreOrigin == FavouriteSpace.NORMAL && entity.scoreAccountId != null && entity.scoreUpdatedAt > 0 &&
			repositories[service].isAuthorized && repositories[service].cachedUser?.id == entity.scoreAccountId
		return LibraryGroupTracking(
			service = service,
			rateId = entity.rateId,
			targetId = entity.targetId,
			targetTitle = entity.targetTitle,
			targetUrl = entity.targetUrl,
			status = entity.status,
			progress = entity.progress,
			rating = entity.rating.takeIf { canShow } ?: 0f,
			comment = entity.comment,
			lastSyncAt = entity.lastSyncAt,
		)
	}
}

