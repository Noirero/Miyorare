package org.koitharu.kotatsu.scrobbling.discord

import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.nav.MangaIntent
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.IsolatedPreferencesContext
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.reader.ui.readerFavouriteSpace
import org.koitharu.kotatsu.reader.ui.readerLoadErrorHandler
import org.koitharu.kotatsu.reader.ui.readerParentIntent
import org.koitharu.kotatsu.reader.ui.requiresPrivateReading

@RunWith(AndroidJUnit4::class)
class DiscordBinderTest {
	private lateinit var events: MutableList<String>
	private lateinit var callback: IBinder
	private lateinit var fixture: DiscordProvider

	@Before
	fun setUp() {
		events = mutableListOf()
		callback = callbackFor(Process.myUid())
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val app = instrumentation.targetContext.packageManager.getApplicationInfo(instrumentation.context.packageName, 0)
		fixture = DiscordProvider(app.packageName, ColdRpcFixture::class.java.name, app.uid)
	}

	private fun callbackFor(uid: Int) = DiscordCallback(uid, { events.add(it) }, { events.add("close:$it") })

	@Test
	fun brokenPreferencesCannotEnablePublishingOrSwitchRecipientsOnRestore() {
		IsolatedPreferencesContext(InstrumentationRegistry.getInstrumentation().targetContext).use { context ->
			val prefs = context.defaultPreferences
			prefs.edit()
				.putString(AppSettings.KEY_DISCORD_RPC, "true")
				.putString(AppSettings.KEY_DISCORD_PROFILE, "future")
				.putInt(AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR, 7)
				.putString(AppSettings.KEY_DISCORD_SCHEDULE_START, "9")
				.putBoolean(AppSettings.KEY_DISCORD_HIDDEN_CATEGORIES, false)
				.putString(AppSettings.KEY_DISCORD_HIDDEN_SOURCES, "blocked")
				.apply()
			val settings = AppSettings(context)
			assertFalse(settings.isDiscordRpcEnabled)
			assertEquals(DiscordPresenceProfile.HIDDEN, settings.discordPresenceOptions().profile)
			assertEquals(DiscordPrivateBehaviour.EMPTY, settings.discordPrivateBehaviour)
			assertEquals(0, settings.discordScheduleStartMinute)
			assertEquals("", settings.discordHiddenCategories)
			settings.discordProviderPackage = fixture.packageName
			settings.upsertAll(mapOf(AppSettings.KEY_DISCORD_RPC to true, AppSettings.KEY_DISCORD_PROFILE to "COMPACT",
				AppSettings.KEY_DISCORD_PROVIDER to "com.discord"))
			assertFalse(settings.isDiscordRpcEnabled)
			assertEquals(fixture.packageName, settings.confirmedDiscordProvider)
			prefs.edit().putBoolean(AppSettings.KEY_DISCORD_RPC, true).apply()
			assertTrue(settings.isDiscordRpcEnabled)
			settings.upsertAll(mapOf(
				AppSettings.KEY_DISCORD_RPC to true,
				AppSettings.KEY_DISCORD_PROFILE to "future",
				AppSettings.KEY_DISCORD_PROVIDER to "com.discord",
				AppSettings.KEY_DISCORD_HIDDEN_SOURCES to "",
			))
			assertFalse(settings.isDiscordRpcEnabled)
			assertEquals(DiscordPresenceProfile.COMPACT, settings.discordPresenceProfile)
			assertEquals(fixture.packageName, settings.confirmedDiscordProvider)
			assertEquals("blocked", settings.discordHiddenSources)
		}
	}

	private fun frame(state: SavedStateHandle, onlyPrivate: Boolean, mode: DiscordPrivateBehaviour): JSONObject? {
		val labels = DiscordPresenceLabels("Reading", { "Manga" }, { "Ch. $it" }, { _, _ -> "Pages" }, { "Page" }, "View")
		val input = DiscordPresenceInput("BookMarker", DiscordContentKind.MANGA, chapterNumber = 12,
			sourceName = "SourceMarker", sourceUrl = "https://example.com/SourceMarker", coverUrl = "https://example.com/CoverMarker")
		val gate = DiscordGateInput(
			enabled = true, pausedUntilMillis = 0, nowMillis = 1, scheduleEnabled = false,
			scheduleStartMinute = 0, scheduleEndMinute = 0, minuteOfDay = 0,
			isPrivateSpace = state.requiresPrivateReading(), isPrivateOnly = onlyPrivate, privateBehaviour = mode,
			isIncognito = false, isPeek = false, isNsfw = false, skipNsfw = false,
			sourceCandidates = emptyList(), hiddenSources = emptySet(), categoryNames = emptyList(), hiddenCategories = emptySet(),
		)
		val card = DiscordPresenceGate.card(gate, input, DiscordPresenceOptions(), labels) as? DiscordPresence ?: return null
		return JSONObject(DiscordIpcProtocol.setActivityPayload(card, 42, "n")).getJSONObject("args").getJSONObject("activity")
	}

	@Test
	fun failedChapterCloseKeepsPrivateOnlyAndDualReadsPrivateThroughDetails() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val manga = Manga(
			id = 42L, title = "Fixture", altTitles = emptySet(), authors = emptySet(),
			url = "/fixture", publicUrl = "https://fixture.invalid/", rating = -1f, contentRating = null,
			coverUrl = null, largeCoverUrl = null, tags = emptySet(), state = null, description = null,
			chapters = emptyList(), source = MissingMangaSource("fixture"),
		)
		val normal = FavouriteSpace.NORMAL.dbValue
		val hidden = FavouriteSpace.PRIVATE.dbValue
		for ((reader, group, expected) in listOf(
			Triple(hidden, null, hidden), Triple(null, hidden, hidden),
			Triple(normal, hidden, hidden), Triple(hidden, normal, hidden),
			Triple(hidden, hidden, hidden), Triple(99, null, hidden),
			Triple(normal, null, normal), Triple(null, null, normal),
		)) {
			val state = SavedStateHandle(mapOf(EXTRA_FAVOURITE_SPACE to reader, ReaderIntent.EXTRA_LIBRARY_GROUP_SPACE to group))
			var parent: Intent? = null
			val close = readerLoadErrorHandler({ false }, { error("Unexpected reload") }) {
				parent = readerParentIntent(context, manga, state.readerFavouriteSpace())
			}
			close.accept(false)
			val detailsSpace = requireNotNull(parent).getIntExtra(EXTRA_FAVOURITE_SPACE, -1)
			assertEquals(expected, detailsSpace)
			val again = ReaderIntent.Builder(context).mangaForRead(manga, manga).favouriteSpace(detailsSpace).build().intent
			val reopened = SavedStateHandle(mapOf(EXTRA_FAVOURITE_SPACE to again.getIntExtra(EXTRA_FAVOURITE_SPACE, -1)))
			if (expected == normal) {
				assertTrue(frame(reopened, false, DiscordPrivateBehaviour.EMPTY)?.has("details") == true)
				continue
			}
			for (onlyPrivate in listOf(true, false)) {
				assertTrue(frame(reopened, onlyPrivate, DiscordPrivateBehaviour.EMPTY) == null)
				val generic = requireNotNull(frame(reopened, onlyPrivate, DiscordPrivateBehaviour.GENERIC))
				assertTrue(generic.getString("details") == "Reading")
				assertTrue(generic.getJSONObject("assets").getString("large_image") == DISCORD_LOGO)
				assertFalse(generic.has("state") || generic.has("buttons") || "Marker" in generic.toString())
			}
		}
	}

	@Test
	fun privateGroupRoundTripProtectsEveryFrameIncludingTheFirstForDualMembers() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val space = FavouriteSpace.PRIVATE
		val normal = FavouriteSpace.NORMAL.dbValue
		for (mode in DiscordPrivateBehaviour.entries) {
			for (dual in listOf(false, true)) {
				for (id in listOf(10L, 20L, 10L)) {
					val target = MangaIntent.forGroupMember(id, space)
					assertEquals(id, target.mangaId)
					assertEquals(space.dbValue, target.favouriteSpace)
					val intent = ReaderIntent.Builder(context).mangaId(id).libraryGroup(7, space.dbValue).build().intent
					val extras = requireNotNull(intent.extras)
					assertEquals(space.dbValue, extras.getInt(EXTRA_FAVOURITE_SPACE))
					assertEquals(space.dbValue, extras.getInt(ReaderIntent.EXTRA_LIBRARY_GROUP_SPACE))
					val state = SavedStateHandle(mapOf(
						EXTRA_FAVOURITE_SPACE to extras.getInt(EXTRA_FAVOURITE_SPACE),
						ReaderIntent.EXTRA_LIBRARY_GROUP_SPACE to extras.getInt(ReaderIntent.EXTRA_LIBRARY_GROUP_SPACE),
					))
					val activity = frame(state, id != 20L || !dual, mode)
					if (mode == DiscordPrivateBehaviour.EMPTY) {
						assertEquals(null, activity)
					} else {
						assertEquals("Reading", requireNotNull(activity).getString("details"))
						assertEquals(DISCORD_LOGO, activity.getJSONObject("assets").getString("large_image"))
						assertFalse(activity.has("state") || activity.has("buttons") || "Marker" in activity.toString())
					}
				}
			}
			val direct = SavedStateHandle(mapOf(EXTRA_FAVOURITE_SPACE to normal))
			assertEquals("BookMarker", frame(direct, false, mode)?.getString("details"))
		}
		for ((reader, group) in listOf(normal to space.dbValue, space.dbValue to normal, null to space.dbValue)) {
			val state = SavedStateHandle(mapOf(EXTRA_FAVOURITE_SPACE to reader, ReaderIntent.EXTRA_LIBRARY_GROUP_SPACE to group))
			assertEquals(null, frame(state, false, DiscordPrivateBehaviour.EMPTY))
		}
	}

	@Test
	fun enablingStartsColdServiceAndReaderUsesTheSameReadyBinding() = runBlocking {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val dispatcher = Dispatchers.IO.limitedParallelism(1)
		val scope = CoroutineScope(SupervisorJob() + dispatcher)
		var binds = 0
		val session = DiscordSession(scope, { listOf(fixture) }, { fixture.packageName }, { true },
			{ events.add(it.name) }, Process.myPid()) { provider, listener ->
			binds++
			DiscordBinding(context, scope, provider, listener)
		}
		try {
			withContext(dispatcher) { session.settingsChanged() }
			withTimeout(15_000) { session.status.first { it == DiscordTransportStatus.READY } }
			withContext(dispatcher) { session.update({ DiscordPresence("Sample") }) }
			withTimeout(15_000) { session.status.first { it == DiscordTransportStatus.CONNECTED } }
			withContext(dispatcher) { session.clear() }
			withTimeout(15_000) { session.status.first { it == DiscordTransportStatus.ENDED } }
			assertTrue(events.isEmpty())
			assertEquals(1, binds)
		} finally {
			withContext(dispatcher) { session.clear() }
			scope.cancel()
		}
	}

	private fun deliver(code: Int, write: Parcel.() -> Unit): Boolean {
		val data = Parcel.obtain()
		val reply = Parcel.obtain()
		try {
			data.writeInterfaceToken("com.discord.socialsdk.rpc.IDiscordRpcCallback")
			data.write()
			val accepted = callback.transact(code, data, reply, 0)
			if (accepted) reply.readException()
			return accepted
		} finally {
			reply.recycle()
			data.recycle()
		}
	}

	@Test
	fun openMessageSendAndCloseUseTheServiceContract() {
		val connection = object : Binder() {
			override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
				data.enforceInterface("com.discord.socialsdk.rpc.IDiscordRpcConnection")
				when (code) {
					1 -> events.add("send:${data.readString()}")
					2 -> events.add("disconnect")
					else -> return false
				}
				assertEquals(0, data.dataAvail())
				checkNotNull(reply).writeNoException()
				return true
			}
		}
		val service = object : Binder() {
			override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
				assertEquals(1, code)
				data.enforceInterface("com.discord.socialsdk.rpc.IDiscordRpcService")
				assertEquals(1444242650067894303L, data.readLong())
				assertEquals("1", data.readString())
				assertEquals(callback, data.readStrongBinder())
				assertEquals(0, data.dataAvail())
				events.add("open")
				checkNotNull(reply).writeNoException()
				reply.writeStrongBinder(connection)
				return true
			}
		}
		val remote = service.openDiscordConnection(1444242650067894303L, callback)
		assertTrue(deliver(1) { writeString("READY") })
		remote.sendDiscordFrame("frame")
		remote.closeDiscordConnection()
		assertTrue(deliver(2) { writeInt(1000); writeString("ignored") })
		assertEquals(listOf("open", "READY", "send:frame", "disconnect", "close:1000"), events)
	}

	@Test
	fun anotherUidCannotSignalReadyOrClose() {
		callback = callbackFor(Process.myUid() + 1)
		assertFalse(deliver(1) { writeString("READY") })
		assertFalse(deliver(2) { writeInt(4006); writeString("ignored") })
		assertTrue(events.isEmpty())
	}
}
