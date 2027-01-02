package org.koitharu.kotatsu.favourites.vault

import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory unlock state. Process death always returns protected Private to locked. Backgrounding
 * locks it only after a 30 second grace period (owner decision, 2026-12-09): a brief trip to another
 * app (authenticator, chat reply) does not force a full re-auth, while a longer absence still locks.
 * The interval is measured with the monotonic clock so wall-clock changes cannot extend or shorten it.
 */
@Singleton
class PrivateFavouritesSession @Inject constructor(
	private val security: PrivateFavouritesSecurityStore,
) : DefaultLifecycleObserver {
	private val mutableUnlocked = MutableStateFlow(security.protection == PrivateFavouritesProtection.NONE)
	val isUnlocked = mutableUnlocked.asStateFlow()
	private val generation = MutableStateFlow(0L)
	private val ratingGeneration = MutableStateFlow(0L)
	@Volatile private var foregroundForRating = false
	// Saved migration intents cannot resume across a lock or process death.
	@Volatile internal var migrationSession = java.util.UUID.randomUUID().toString()
		private set

	/** Unlock and first setup start while locked. Never accept a result from an older challenge. */
	internal inner class Challenge {
		private val openedAt = generation.value
		private val revision = security.revision
		private val initiallyUnlocked = isUnlocked.value

		fun isCurrent() = generation.value == openedAt && initiallyUnlocked == isUnlocked.value &&
			revision == security.revision &&
			isFreshUnlock(true, backgroundedAtElapsedRealtime, SystemClock.elapsedRealtime())
	}

	/** A later unlock must never resume a dialog or transfer from an earlier session. */
	internal inner class Access {
		private val openedAt = generation.value
		private val ratingOpenedAt = ratingGeneration.value
		private val granted = isUnlocked.value

		fun isValid() = granted &&
			isFreshUnlock(isUnlocked.value, backgroundedAtElapsedRealtime, SystemClock.elapsedRealtime()) &&
			generation.value == openedAt

		suspend fun awaitRevocation() {
			if (isValid()) generation.first { it != openedAt }
		}

		fun isValidForRating() = isValid() && foregroundForRating && ratingGeneration.value == ratingOpenedAt

		suspend fun awaitRatingRevocation() {
			if (isValidForRating()) ratingGeneration.first { it != ratingOpenedAt }
		}
	}

	@Volatile
	private var backgroundedAtElapsedRealtime: Long? = null

	init {
		ProcessLifecycleOwner.get().lifecycle.addObserver(this)
	}

	fun unlock() {
		mutableUnlocked.value = true
	}

	fun lock() {
		mutableUnlocked.value = false
		migrationSession = java.util.UUID.randomUUID().toString()
		generation.value++
		ratingGeneration.value++
	}

	internal fun canExportLegacyJourney() = security.permitsLegacyExport {
		isFreshUnlock(isUnlocked.value, backgroundedAtElapsedRealtime, SystemClock.elapsedRealtime())
	}

	override fun onStart(owner: LifecycleOwner) {
		foregroundForRating = true
		if (security.protection == PrivateFavouritesProtection.NONE) {
			unlock()
			return
		}
		val backgroundedAt = backgroundedAtElapsedRealtime
		if (!isFreshUnlock(true, backgroundedAt, SystemClock.elapsedRealtime())) {
			lock()
		}
		backgroundedAtElapsedRealtime = null
	}

	override fun onStop(owner: LifecycleOwner) {
		foregroundForRating = false
		ratingGeneration.value++
		if (security.protection == PrivateFavouritesProtection.NONE) {
			unlock()
		} else {
			// Do not lock yet: onStart decides once the background duration is known, so a return
			// within the grace period keeps the session unlocked.
			backgroundedAtElapsedRealtime = SystemClock.elapsedRealtime()
		}
	}

	internal companion object {
		private const val BACKGROUND_GRACE_MS = 30_000L

		fun isFreshUnlock(unlocked: Boolean, background: Long?, now: Long): Boolean =
			unlocked && (background == null || now - background in 0L..BACKGROUND_GRACE_MS)
	}
}
