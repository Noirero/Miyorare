package org.koitharu.kotatsu.scrobbling.common.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerUser
import java.io.IOException

class TrackerDetailsSessionTest {
	private val app = InstrumentationRegistry.getInstrumentation().targetContext
	private val context = object : ContextWrapper(app) {
		override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("b2-test-$name", mode)
	}
	private val service = ScrobblerService.ANILIST
	@After fun cleanup() { context.getSharedPreferences(service.name, Context.MODE_PRIVATE).edit().clear().commit() }

	@Test fun tokenAccountAndLogoutAdvanceGenerationWithoutChangingStorageFormat() {
		cleanup()
		val storage = ScrobblerStorage(context, service)
		val initial = storage.sessionGeneration.value
		storage.saveCredentials(initial, "fixture-only-token", null, newLogin = true)
		assertTrue(storage.sessionGeneration.value > initial)
		val tokenGeneration = storage.sessionGeneration.value
		storage.saveUser(storage.loginGeneration, ScrobblerUser(1, "Fixture", null, service))
		assertTrue(storage.sessionGeneration.value > tokenGeneration)
		val accountGeneration = storage.sessionGeneration.value
		storage.saveUser(storage.loginGeneration, ScrobblerUser(1, "Updated display name", null, service))
		assertEquals(accountGeneration, storage.sessionGeneration.value)
		storage.saveUser(storage.loginGeneration, ScrobblerUser(2, "Another Fixture", null, service))
		assertTrue(storage.sessionGeneration.value > accountGeneration)
		val replacementGeneration = storage.sessionGeneration.value
		storage.clear()
		assertTrue(storage.sessionGeneration.value > replacementGeneration)
		assertNull(storage.accessToken); assertNull(storage.user)
	}

	@Test fun restoredTokenStartsNewInMemoryGenerationAndMalformedOldUserDoesNotBreakReplacement() {
		cleanup()
		val prefs = context.getSharedPreferences(service.name, Context.MODE_PRIVATE)
		prefs.edit().putString("access_token", "fixture-only-token").putString("user", "malformed").commit()
		val storage = ScrobblerStorage(context, service)
		assertEquals(0L, storage.sessionGeneration.value)
		assertEquals("fixture-only-token", storage.accessToken)
		storage.saveUser(storage.loginGeneration, ScrobblerUser(1, "Fixture", null, service))
		assertEquals(1L, storage.sessionGeneration.value)
		assertEquals(1L, storage.user?.id)
	}

	@Test fun scoreRequestCannotReachAnotherAccountsTransport() {
		val storage = ScrobblerStorage(context, service)
		storage.saveCredentials(storage.sessionGeneration.value, "fixture-one", null, newLogin = true)
		val login = storage.loginGeneration
		storage.saveUser(login, ScrobblerUser(1, "First account", null, service))
		var sent = 0
		val client = OkHttpClient.Builder()
			.addInterceptor(trackerAccountInterceptor(storage))
			.addInterceptor { chain ->
				sent++
				Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
					.code(200).message("OK").body("{}".toResponseBody()).build()
			}.build()
		val approved = Request.Builder().url("https://example.invalid")
			.tag(TrackerAccountRequest::class.java, TrackerAccountRequest(1))
			.header("Authorization", "Bearer fixture-one").build()
		fun send(request: Request) = client.newCall(request).execute().use { it.code }
		assertEquals(200, send(approved))
		storage.saveCredentials(storage.sessionGeneration.value, "fixture-two", null, newLogin = true)
		assertNull(storage.user)
		assertTrue(runCatching { storage.saveUser(login, ScrobblerUser(1, "Old result", null, service)) }.exceptionOrNull() is IOException)
		storage.saveUser(storage.loginGeneration, ScrobblerUser(2, "Second account", null, service))
		assertTrue(runCatching { send(approved) }.exceptionOrNull() is IOException)
		assertTrue(runCatching { send(approved.newBuilder().header("Authorization", "Bearer fixture-two").build()) }.exceptionOrNull() is IOException)
		assertEquals(1, sent)
	}
}
