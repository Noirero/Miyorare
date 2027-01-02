package org.koitharu.kotatsu.scrobbling.mal.data

import android.content.Context
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.json.getStringOrNull
import org.koitharu.kotatsu.parsers.util.json.mapJSONNotNull
import org.koitharu.kotatsu.parsers.util.parseJson
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerRepository
import org.koitharu.kotatsu.scrobbling.common.data.requireTrackerScoreWrite
import org.koitharu.kotatsu.scrobbling.common.data.bindTrackerAccount
import org.koitharu.kotatsu.scrobbling.common.data.trackerDetailsClient
import org.koitharu.kotatsu.scrobbling.common.data.awaitTrackerDetails
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerDetailsProvider
import org.koitharu.kotatsu.scrobbling.common.domain.model.TrackerPage
import org.koitharu.kotatsu.scrobbling.common.domain.model.TrackerPerson
import org.koitharu.kotatsu.scrobbling.common.domain.model.TrackerRecommendation
import org.koitharu.kotatsu.scrobbling.common.domain.model.TrackerResult
import org.koitharu.kotatsu.scrobbling.common.domain.model.TrackerTarget
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaType
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerType
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerUser
import java.security.SecureRandom
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

private const val REDIRECT_URI = "kotatsu://mal-auth"
private const val BASE_WEB_URL = "https://myanimelist.net"
private const val BASE_API_URL = "https://api.myanimelist.net/v2"
private const val MANGA_PAGE_SIZE = 20
private val NOVEL_MEDIA_TYPES = setOf("novel", "light_novel")

@Singleton
class MALRepository @Inject constructor(
	@ApplicationContext context: Context,
	@ScrobblerType(ScrobblerService.MAL) private val okHttp: OkHttpClient,
	@ScrobblerType(ScrobblerService.MAL) private val storage: ScrobblerStorage,
	private val db: MangaDatabase,
) : ScrobblerRepository, TrackerDetailsProvider {

	private val detailsHttpClient by lazy { trackerDetailsClient(okHttp) }

	override val detailsService = ScrobblerService.MAL
	override val detailsCapabilities = MAL_DETAILS_CAPABILITIES
	override val detailsSessionGeneration get() = storage.sessionGeneration

	override suspend fun loadStaff(target: TrackerTarget, page: TrackerPage): TrackerResult<TrackerPerson> =
		malStaff(supplementalRequest(target, page, "authors"), target)

	override suspend fun loadRecommendations(target: TrackerTarget, page: TrackerPage): TrackerResult<TrackerRecommendation> =
		malRecommendations(supplementalRequest(target, page, "recommendations"), target)

	private suspend fun supplementalRequest(target: TrackerTarget, page: TrackerPage, field: String): kotlinx.serialization.json.JsonObject {
		require(target.service == detailsService && page.number == 1 && page.url == null)
		val url = "$BASE_API_URL/manga/${target.id}".toHttpUrl().newBuilder().addQueryParameter("fields", field).build()
		val request = Request.Builder().url(url).get().build()
		return detailsHttpClient.newCall(request).awaitTrackerDetails { Json.parseToJsonElement(it.parseJson().toString()).jsonObject }
	}

	private val clientId = context.getString(R.string.mal_clientId)
	private val codeVerifier: String by lazy(::generateCodeVerifier)

	override val oauthUrl: String
		get() = "$BASE_WEB_URL/v1/oauth2/authorize?" +
			"response_type=code" +
			"&client_id=$clientId" +
			"&redirect_uri=$REDIRECT_URI" +
			"&code_challenge=$codeVerifier" +
			"&code_challenge_method=plain"

	override val isAuthorized: Boolean
		get() = storage.accessToken != null

	override val cachedUser: ScrobblerUser?
		get() {
			return storage.user
		}

	override suspend fun authorize(code: String?) {
		val generation = storage.sessionGeneration.value
		val body = FormBody.Builder()
		if (code != null) {
			body.add("client_id", clientId)
			body.add("grant_type", "authorization_code")
			body.add("code", code)
			body.add("redirect_uri", REDIRECT_URI)
			body.add("code_verifier", codeVerifier)
		}
		val request = Request.Builder()
			.post(body.build())
			.url("${BASE_WEB_URL}/v1/oauth2/token")

		val response = okHttp.newCall(request.build()).await().parseJson()
		storage.saveCredentials(generation, response.getString("access_token"), response.getString("refresh_token"), code != null)
	}

	override suspend fun loadUser(): ScrobblerUser {
		val generation = storage.loginGeneration
		val request = Request.Builder()
			.get()
			.url("${BASE_API_URL}/users/@me")
		val response = okHttp.newCall(request.build()).await().parseJson()
		return MALUser(response).also { storage.saveUser(generation, it) }
	}

	override suspend fun unregister(mangaId: Long) {
		return db.getScrobblingDao().delete(ScrobblerService.MAL.id, mangaId)
	}

	/**
	 * MAL's search has no media type parameter, so the type is filtered out of each page here. That
	 * makes a page yield fewer than [MANGA_PAGE_SIZE] items, which the caller's offset-based paging
	 * absorbs by re-requesting the overlap and de-duplicating.
	 */
	override suspend fun findManga(query: String, offset: Int, type: ScrobblerMangaType): List<ScrobblerManga> {
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addQueryParameter("offset", offset.toString())
			.addQueryParameter("limit", MANGA_PAGE_SIZE.toString())
			.addQueryParameter("nsfw", "true")
			.addQueryParameter("fields", "media_type,main_picture")
			.addQueryParameter("q", query.take(64))
			.build()
		val request = Request.Builder().url(url).get().build()
		val response = okHttp.newCall(request).await().parseJson()
		check(response.has("data")) { "Invalid response: \"$response\"" }
		val data = response.getJSONArray("data")
		return data.mapJSONNotNull { jo ->
			val mediaType = jo.optJSONObject("node")?.getStringOrNull("media_type")
			if ((mediaType in NOVEL_MEDIA_TYPES) != type.isNovel) return@mapJSONNotNull null
			jsonToManga(jo, query)
		}
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(id.toString())
			.addQueryParameter("fields", "synopsis,num_chapters,authors")
			.build()
		val request = Request.Builder().url(url)
		val response = okHttp.newCall(request.build()).await().parseJson()
		return ScrobblerMangaInfo(response)
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long): Boolean {
		findExistingRate(scrobblerMangaId)?.let {
			saveRate(it, mangaId, scrobblerMangaId)
			return true
		}
		val body = FormBody.Builder()
			.add("status", "reading")
			.add("score", "0")
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(scrobblerMangaId.toString())
			.addPathSegment("my_list_status")
			.addQueryParameter("fields", "synopsis")
			.build()
		val request = Request.Builder()
			.url(url)
			.put(body.build())
			.build()
		val response = okHttp.newCall(request).await().parseJson()
		saveRate(response, mangaId, scrobblerMangaId)
		return false
	}

	override suspend fun refreshRate(entity: ScrobblingEntity): ScrobblingEntity {
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(entity.targetId.toString())
			.addQueryParameter("fields", "my_list_status")
			.build()
		val response = okHttp.newCall(Request.Builder().url(url).get().bindTrackerAccount().build()).await().parseJson()
		return saveRate(response.getJSONObject("my_list_status"), entity.mangaId, entity.targetId)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		val body = FormBody.Builder()
			.add("num_chapters_read", chapter.toString())
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(rateId.toString())
			.addPathSegment("my_list_status")
			.build()
		val request = Request.Builder()
			.url(url)
			.put(body.build())
			.build()
		val response = okHttp.newCall(request).await().parseJson()
		saveRate(response, mangaId, rateId.toLong())
	}

	override suspend fun updateRate(
		rateId: Int,
		mangaId: Long,
		rating: Float?,
		status: String?,
		comment: String?,
		setStartDate: Boolean,
	) {
		val body = FormBody.Builder()
			.add("status", status.toString())
			.add("comments", comment.orEmpty())
		if (rating != null) body.add("score", rating.toInt().toString())
		if (rating != null) db.requireTrackerScoreWrite(ScrobblerService.MAL.id, mangaId, rateId)
		if (setStartDate) {
			body.add("start_date", LocalDate.now().toString())
		}
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(rateId.toString())
			.addPathSegment("my_list_status")
			.build()
		val request = Request.Builder()
			.url(url)
			.put(body.build())
			.bindTrackerAccount()
			.build()
		val response = okHttp.newCall(request).await().parseJson()
		saveRate(response, mangaId, rateId.toLong())
	}

	/** `null` when the series is not on the user's list yet, in which case MAL omits `my_list_status`. */
	private suspend fun findExistingRate(scrobblerMangaId: Long): JSONObject? {
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(scrobblerMangaId.toString())
			.addQueryParameter("fields", "my_list_status")
			.build()
		val response = okHttp.newCall(Request.Builder().url(url).get().build()).await().parseJson()
		return response.optJSONObject("my_list_status")
	}

	private suspend fun saveRate(
		json: JSONObject,
		mangaId: Long,
		scrobblerMangaId: Long,
	): ScrobblingEntity {
		val entity = ScrobblingEntity(
			scrobbler = ScrobblerService.MAL.id,
			id = scrobblerMangaId.toInt(),
			mangaId = mangaId,
			targetId = scrobblerMangaId,
			status = json.getStringOrNull("status").orEmpty(),
			chapter = json.optInt("num_chapters_read"),
			comment = json.getStringOrNull("comments"),
			rating = (json.optDouble("score", 0.0).toFloat() / 10f).coerceIn(0f, 1f),
		)
		db.getScrobblingDao().saveProviderResponse(entity)
		return entity
	}

	override fun logout() {
		storage.clear()
	}

	private fun jsonToManga(json: JSONObject, sourceTitle: String): ScrobblerManga {
		val node = json.getJSONObject("node")
		val title = node.getString("title")
		return ScrobblerManga(
			id = node.getLong("id"),
			name = title,
			altName = null,
			cover = node.optJSONObject("main_picture")?.getStringOrNull("large"),
			url = "$BASE_WEB_URL/manga/${node.getLong("id")}",
			isBestMatch = title.equals(sourceTitle, ignoreCase = true),
		)
	}

	private fun ScrobblerMangaInfo(json: JSONObject) = ScrobblerMangaInfo(
		id = json.getLong("id"),
		name = json.getString("title"),
		cover = json.optJSONObject("main_picture")?.getStringOrNull("large").orEmpty(),
		url = "$BASE_WEB_URL/manga/${json.getLong("id")}",
		descriptionHtml = json.getStringOrNull("synopsis").orEmpty(),
		totalChapters = json.optInt("num_chapters"),
		author = creatorNames(json, "Story"),
		artist = creatorNames(json, "Art"),
	)

	private fun creatorNames(json: JSONObject, roleToken: String): String? {
		val authors = json.optJSONArray("authors") ?: return null
		val names = ArrayList<String>()
		for (index in 0 until authors.length()) {
			val entry = authors.optJSONObject(index) ?: continue
			val role = entry.getStringOrNull("role").orEmpty()
			if (!role.contains(roleToken, ignoreCase = true)) continue
			val node = entry.optJSONObject("node") ?: continue
			val fullName = listOfNotNull(
				node.getStringOrNull("first_name")?.trim()?.takeIf { it.isNotEmpty() },
				node.getStringOrNull("last_name")?.trim()?.takeIf { it.isNotEmpty() },
			).joinToString(" ").trim()
			if (fullName.isNotEmpty()) names += fullName
		}
		return names.distinct().joinToString(", ").takeIf { it.isNotEmpty() }
	}

	@Suppress("FunctionName")
	private fun MALUser(json: JSONObject) = ScrobblerUser(
		id = json.getLong("id"),
		nickname = json.getString("name"),
		avatar = json.getStringOrNull("picture"),
		service = ScrobblerService.MAL,
	)

	private fun generateCodeVerifier(): String {
		val codeVerifier = ByteArray(50)
		SecureRandom().nextBytes(codeVerifier)
		return Base64.encodeToString(codeVerifier, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
	}
}
