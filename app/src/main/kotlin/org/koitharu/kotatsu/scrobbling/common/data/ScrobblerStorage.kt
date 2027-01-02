package org.koitharu.kotatsu.scrobbling.common.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.jsoup.internal.StringUtil.StringJoiner
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerUser

private const val KEY_ACCESS_TOKEN = "access_token"
private const val KEY_REFRESH_TOKEN = "refresh_token"
private const val KEY_USER = "user"

class ScrobblerStorage(context: Context, service: ScrobblerService) {

	private val prefs = context.getSharedPreferences(service.name, Context.MODE_PRIVATE)
	// In-memory invalidation only: never expose credentials or change their persistence format.
	private val _sessionGeneration = MutableStateFlow(0L)
	val sessionGeneration = _sessionGeneration.asStateFlow()
	@get:Synchronized
	internal var loginGeneration = 0L
		private set

	val accessToken: String?
		get() = prefs.getString(KEY_ACCESS_TOKEN, null)

	val refreshToken: String?
		get() = prefs.getString(KEY_REFRESH_TOKEN, null)

	@Synchronized
	internal fun saveCredentials(generation: Long, access: String, refresh: String?, newLogin: Boolean) {
		requireCurrentGeneration(generation)
		if (newLogin) loginGeneration++
		prefs.edit {
			putString(KEY_ACCESS_TOKEN, access)
			putString(KEY_REFRESH_TOKEN, refresh)
			if (newLogin) remove(KEY_USER)
		}
		_sessionGeneration.update { it + 1 }
	}

	val user: ScrobblerUser?
		get() = prefs.getString(KEY_USER, null)?.let {
			val lines = it.lines()
			if (lines.size != 4) {
				return@let null
			}
			ScrobblerUser(
				id = lines[0].toLong(),
				nickname = lines[1],
				avatar = lines[2].nullIfEmpty(),
				service = ScrobblerService.valueOf(lines[3]),
			)
		}

	@Synchronized
	internal fun saveUser(generation: Long, value: ScrobblerUser) {
		if (generation != loginGeneration) throw java.io.IOException("Tracker session changed")
		val oldAccountId = prefs.getString(KEY_USER, null)?.lineSequence()?.firstOrNull()?.toLongOrNull()
		val accountChanged = oldAccountId != value.id
		prefs.edit {
			val str = StringJoiner("\n")
				.add(value.id)
				.add(value.nickname)
				.add(value.avatar.orEmpty())
				.add(value.service.name)
				.complete()
			putString(KEY_USER, str)
		}
		if (accountChanged) _sessionGeneration.update { it + 1 }
	}

	@Synchronized
	internal fun matchesAuthorization(accountId: Long, header: String?): Boolean =
		accessToken?.let { header == "Bearer $it" && user?.id == accountId } == true

	private fun requireCurrentGeneration(generation: Long) {
		if (generation != sessionGeneration.value) throw java.io.IOException("Tracker session changed")
	}

	operator fun get(key: String): String? = prefs.getString(key, null)

	operator fun set(key: String, value: String?) = prefs.edit { putString(key, value) }

	@Synchronized
	fun clear() {
		loginGeneration++
		prefs.edit { clear() }
		_sessionGeneration.update { it + 1 }
	}
}
