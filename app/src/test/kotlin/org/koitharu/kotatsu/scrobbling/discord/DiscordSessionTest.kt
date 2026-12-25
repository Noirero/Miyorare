package org.koitharu.kotatsu.scrobbling.discord

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiscordSessionTest {
	private val official = DiscordProvider("com.discord", "Service", 100)
	private val variant = DiscordProvider("org.example.chat", "Variant", 101)
	private var providers = listOf(variant, official)
	private var preferred: String? = null
	private var enabled = true
	private var paused = false
	private var bindAllowed = true
	private val failures = mutableListOf<DiscordFailureCode>()
	private val links = mutableListOf<FakeLink>()
	private val times = mutableListOf<Long>()
	private val ready = """{"evt":"READY"}"""
	private val error = """{"evt":"ERROR","data":{"code":4000}}"""
	private var card: DiscordPresence? = null
	private val read: DiscordReading = { card }

	private fun DiscordSession.update(presence: DiscordPresence) {
		card = presence
		update(read)
	}

	private inner class FakeLink(val provider: DiscordProvider, val listener: DiscordLink.Listener) : DiscordLink {
		val frames = mutableListOf<String>()
		fun accept() {
			listener.opened()
			listener.frame(ready)
		}
		fun reply(data: String = "{}", frame: String = frames.last()) {
			val id = JSONObject(frame).getString("nonce")
			listener.frame("""{"cmd":"SET_ACTIVITY","evt":null,"nonce":"$id","data":$data}""")
		}
		fun activity() = JSONObject(frames.last()).getJSONObject("args").getJSONObject("activity")
		var closed = false
		override fun bind() = bindAllowed
		override fun ping() = !closed
		override fun send(frame: String) {
			check(!closed)
			frames.add(frame)
		}
		override fun close() {
			check(!closed)
			closed = true
		}
	}

	private fun TestScope.session() = DiscordSession(
		scope = this,
		discover = { providers },
		preference = { preferred },
		allowed = { enabled && !paused },
		failure = { failures.add(it) },
		pid = 42,
		link = { provider, listener ->
			times.add(testScheduler.currentTime)
			FakeLink(provider, listener).also { links.add(it) }
		},
	)

	@Test
	fun discoveryDefaultsToDiscordAndRequiresConsentForOtherPackages() = runTest {
		val session = session()
		session.refresh()
		assertEquals(listOf(variant.packageName, official.packageName), session.apps.value.packages)
		assertEquals(official.packageName, session.apps.value.selected)
		assertEquals(DiscordTransportStatus.NOT_TRIED, session.status.value)
		providers = listOf(variant)
		session.update(DiscordPresence("Sample"))
		assertEquals(DiscordTransportStatus.SELECT_APP, session.status.value)
		assertTrue(links.isEmpty())
		providers = listOf(official, variant)
		preferred = variant.packageName
		session.testConnection()
		assertEquals(variant, links.single().provider)
		providers = emptyList()
		session.testConnection()
		assertEquals(DiscordTransportStatus.NOT_INSTALLED, session.status.value)
		assertEquals(listOf(DiscordFailureCode.SELECT_APP, DiscordFailureCode.NOT_INSTALLED), failures)
		assertTrue(links.single().closed)
	}

	@Test
	fun cancelledPageDoesNotCancelOpenAndOnlyNewestFrameIsSentAfterReady() = runTest {
		val session = session()
		val page = launch(start = CoroutineStart.UNDISPATCHED) {
			session.update(DiscordPresence("Old"))
			awaitCancellation()
		}
		val link = links.single()
		page.cancel()
		link.listener.opened()
		session.update(DiscordPresence("Newest"))
		runCurrent()
		assertTrue(link.frames.isEmpty())
		link.listener.frame(ready)
		runCurrent()
		assertEquals(DiscordTransportStatus.PUBLISHING, session.status.value)
		link.reply()
		runCurrent()
		assertEquals(DiscordTransportStatus.CONNECTED, session.status.value)
		val frame = JSONObject(link.frames.single())
		assertEquals("SET_ACTIVITY", frame.getString("cmd"))
		assertEquals("Newest", frame.getJSONObject("args").getJSONObject("activity").getString("details"))
		session.update(DiscordPresence("Another"))
		link.listener.frame(error)
		runCurrent()
		assertEquals(DiscordTransportStatus.UPDATE_REJECTED, session.status.value)
		assertFalse(link.closed)
		assertEquals(listOf(DiscordFailureCode.UPDATE_REJECTED), failures)
		session.update(DiscordPresence("Next"))
		advanceTimeBy(2_000)
		assertEquals(2, link.frames.size)
		runCurrent()
		assertEquals(3, link.frames.size)
		assertEquals("Next", link.activity().getString("details"))
		session.clear()
	}

	@Test
	fun stopDuringBackoffOrPrivacyLookupCannotReviveAnOldReader() = runTest {
		val session = session()
		session.update(DiscordPresence("First"))
		links.single().listener.closed(0)
		runCurrent()
		session.stop(read)
		val suspended: DiscordReading = { awaitCancellation() }
		session.update(suspended)
		session.stop(suspended)
		session.update(DiscordPresence("New reader"))
		session.stop(suspended)
		links.last().accept()
		runCurrent()
		assertEquals(2, links.size)
		assertEquals("New reader", links.last().activity().getString("details"))
		session.stop(read)
		advanceUntilIdle()
		assertTrue(links.all { it.closed })
	}

	@Test
	fun stationaryReaderRenewsPastElevenMinutesAndStopCancelsFurtherSends() = runTest {
		val session = session()
		session.update(DiscordPresence("Title", "Page 1", startedAtMillis = 123))
		val link = links.single()
		link.accept()
		runCurrent()
		repeat(6) { index ->
			link.reply()
			runCurrent()
			advanceTimeBy(120_000)
			assertEquals(index + 1, link.frames.size)
			runCurrent()
			assertEquals(index + 2, link.frames.size)
			assertEquals("Page 1", link.activity().getString("state"))
			assertEquals(123L, link.activity().getJSONObject("timestamps").getLong("start"))
		}
		session.stop(read)
		assertEquals(DiscordTransportStatus.CLEARING, session.status.value)
		assertFalse(link.closed)
		link.reply("null")
		advanceUntilIdle()
		assertTrue(link.closed)
		assertEquals(8, link.frames.size)
		assertTrue(JSONObject(link.frames.last()).getJSONObject("args").isNull("activity"))
		assertTrue(failures.isEmpty())
	}

	@Test
	fun pageBurstsRepublishLatestAndOldRepliesCannotConfirmANewUpdate() = runTest {
		val session = session()
		session.update(DiscordPresence("Title", "Page 1"))
		val link = links.single()
		link.accept()
		runCurrent()
		link.reply()
		runCurrent()
		for (page in 2..16) {
			card = DiscordPresence("Title", "Page $page")
			session.update(read, page = true)
		}
		advanceTimeBy(16_000)
		assertEquals(1, link.frames.size)
		runCurrent()
		assertEquals(2, link.frames.size)
		assertEquals("Page 16", link.activity().getString("state"))
		link.reply(frame = link.frames.first())
		runCurrent()
		session.testConnection()
		assertEquals(DiscordTransportStatus.PUBLISHING, session.status.value)
		link.reply()
		runCurrent()
		assertEquals(DiscordTransportStatus.CONNECTED, session.status.value)
		session.clear()
	}

	@Test
	fun successfulActivityRestoresRetryBudgetAcrossRepeatedServiceLosses() = runTest {
		val session = session()
		session.update(DiscordPresence("Title", "Page 1"))
		repeat(5) { index ->
			val link = links.last()
			link.accept()
			runCurrent()
			assertEquals("Page ${index + 1}", link.activity().getString("state"))
			link.reply()
			link.listener.closed(0)
			runCurrent()
			card = DiscordPresence("Title", "Page ${index + 2}")
			session.update(read, page = true)
			advanceTimeBy(2_000)
			assertEquals(index + 1, links.size)
			runCurrent()
			assertEquals(index + 2, links.size)
		}
		session.clear()
	}

	@Test
	fun silentOrEmptyActivityResponseReconnectsAndFailedRecoveryStopsHonestly() = runTest {
		val session = session()
		session.update(DiscordPresence("Title"))
		val first = links.single()
		first.accept()
		runCurrent()
		first.reply()
		advanceTimeBy(120_000)
		runCurrent()
		first.reply("null")
		runCurrent()
		assertTrue(first.closed)
		assertEquals(DiscordTransportStatus.UPDATE_FAILED, session.status.value)
		advanceTimeBy(2_000)
		runCurrent()
		val second = links.last()
		second.accept()
		runCurrent()
		assertEquals("Title", second.activity().getString("details"))
		second.reply()
		runCurrent()
		assertEquals(DiscordTransportStatus.CONNECTED, session.status.value)
		advanceTimeBy(120_000)
		runCurrent()
		repeat(3) { i ->
			advanceTimeBy(10_000 + DiscordReconnectBackoff.delayMillis(i + 1))
			runCurrent()
			links.last().accept()
			runCurrent()
		}
		advanceUntilIdle()
		assertEquals(DiscordTransportStatus.UPDATE_TIMEOUT, session.status.value)
		assertEquals(listOf(DiscordFailureCode.UPDATE_FAILED, DiscordFailureCode.UPDATE_TIMEOUT), failures)
		assertEquals(5, links.size)
		assertTrue(links.all { it.closed })
		session.stop(read)
	}

	@Test
	fun privacyChangesApplyOnRenewalAndDuringReconnectWithoutAPageEvent() = runTest {
		val labels = DiscordPresenceLabels("Reading", { "Manga" }, { "Ch. $it" }, { _, _ -> "Pages" },
			{ "Page $it" }, "View")
		val input = DiscordPresenceInput("Secret", DiscordContentKind.MANGA, chapterNumber = 34,
			sourceName = "Secret", sourceUrl = "https://example.com/secret", coverUrl = "https://example.com/cover")
		val options = DiscordPresenceOptions(memberDisplay = DiscordMemberDisplay.CHAPTER)
		val open = DiscordGateInput(
			enabled = true, pausedUntilMillis = 0, nowMillis = 1, scheduleEnabled = false,
			scheduleStartMinute = 30, scheduleEndMinute = 60, minuteOfDay = 10,
			isPrivateSpace = false, isPrivateOnly = false, privateBehaviour = DiscordPrivateBehaviour.GENERIC,
			isIncognito = false, isPeek = false, isNsfw = true, skipNsfw = false,
			sourceCandidates = listOf("Secret"), hiddenSources = emptySet(),
			categoryNames = listOf("Mystery"), hiddenCategories = emptySet(),
		)
		var gate = open
		val reading: DiscordReading = { DiscordPresenceGate.card(gate, input, options, labels) }
		val session = session()
		for ((blocked, expected) in listOf(
			open.copy(enabled = false) to DiscordTransportStatus.HIDDEN,
			open.copy(pausedUntilMillis = 2) to DiscordTransportStatus.HIDDEN,
			open.copy(scheduleEnabled = true) to DiscordTransportStatus.HOURS,
			open.copy(isIncognito = true) to DiscordTransportStatus.INCOGNITO,
			open.copy(isPeek = true) to DiscordTransportStatus.PEEK,
			open.copy(skipNsfw = true) to DiscordTransportStatus.NSFW,
			open.copy(hiddenSources = setOf("secret")) to DiscordTransportStatus.SOURCE,
			open.copy(hiddenCategories = setOf("mystery")) to DiscordTransportStatus.CATEGORY,
			open.copy(isPrivateSpace = true, privateBehaviour = DiscordPrivateBehaviour.EMPTY) to DiscordTransportStatus.PRIVATE,
		)) {
			gate = open
			session.update(reading)
			val link = links.last()
			link.accept()
			runCurrent()
			assertTrue(link.activity().has("buttons"))
			link.reply()
			gate = blocked
			advanceTimeBy(120_000)
			runCurrent()
			link.reply("null")
			advanceUntilIdle()
			assertEquals(expected, session.status.value)
			assertTrue(link.closed)
			assertEquals(2, link.frames.size)
			assertTrue(JSONObject(link.frames.last()).getJSONObject("args").isNull("activity"))
		}
		gate = open
		session.update(reading)
		links.last().accept()
		runCurrent()
		links.last().reply()
		gate = open.copy(isPrivateSpace = true)
		advanceTimeBy(120_000)
		runCurrent()
		assertFalse(links.last().activity().toString().contains("Secret"))
		links.last().listener.closed(0)
		gate = open
		advanceTimeBy(2_000)
		runCurrent()
		gate = open.copy(isPrivateOnly = true)
		links.last().accept()
		runCurrent()
		val activity = links.last().activity()
		assertEquals(DEFAULT_DISCORD_NAME, activity.getString("name"))
		assertEquals(0, activity.getInt("status_display_type"))
		assertFalse(activity.has("state"))
		assertFalse(activity.has("buttons"))
		assertFalse(activity.toString().contains("Secret"))
		session.stop(reading)
	}

	@Test
	fun probeSendsNothingAndOnlyAnEligibleReaderUsesTheReadyConnection() = runTest {
		val session = session()
		session.testConnection()
		val probe = links.single()
		probe.listener.frame(ready)
		runCurrent()
		assertEquals(DiscordTransportStatus.CONNECTING, session.status.value)
		probe.listener.opened()
		runCurrent()
		assertEquals(DiscordTransportStatus.READY, session.status.value)
		assertFalse(probe.closed)
		assertTrue(probe.frames.isEmpty())
		advanceTimeBy(60_000)
		runCurrent()
		assertTrue(probe.closed)
		assertEquals(DiscordTransportStatus.TEST_PASSED, session.status.value)
		session.update(read)
		assertEquals(DiscordTransportStatus.HIDDEN, session.status.value)
		assertEquals(1, links.size)
		session.testConnection()
		val concurrent = links.last()
		session.update(DiscordPresence("Sample", "Chapter 2"))
		concurrent.listener.opened()
		concurrent.listener.frame(ready)
		runCurrent()
		assertEquals("Chapter 2", concurrent.activity().getString("state"))
		assertFalse(concurrent.closed)
		assertEquals(2, links.size)
		session.clear()
	}

	@Test
	fun enableRetriesASleepingServiceThenHandsReadyToTheCurrentReaderOnly() = runTest {
		val session = session()
		preferred = variant.packageName
		bindAllowed = false
		session.settingsChanged()
		assertEquals(DiscordTransportStatus.DISCONNECTED, session.status.value)
		assertEquals(listOf(DiscordFailureCode.DISCONNECTED), failures)
		bindAllowed = true
		advanceTimeBy(2_000)
		runCurrent()
		val link = links.last()
		link.accept()
		runCurrent()
		assertEquals(DiscordTransportStatus.READY, session.status.value)
		assertTrue(links.all { it.provider == variant && it.frames.isEmpty() })
		session.update(DiscordPresence("Reading"))
		assertEquals("Reading", link.activity().getString("details"))
		link.reply()
		runCurrent()
		assertEquals(DiscordTransportStatus.CONNECTED, session.status.value)
		session.stop(read)
		link.reply("null")
		runCurrent()
		assertEquals(DiscordTransportStatus.ENDED, session.status.value)
		assertEquals(2, links.size)
	}

	@Test
	fun aClosedTestDoesNotMaskWaitingOrPreventFreshReaderBinding() = runTest {
		val session = session()
		session.testConnection()
		links.single().accept()
		advanceUntilIdle()
		assertEquals(DiscordTransportStatus.TEST_PASSED, session.status.value)
		session.waiting(read)
		assertEquals(DiscordTransportStatus.WAITING_READER, session.status.value)
		session.update(DiscordPresence("Chapter 1"))
		assertEquals(DiscordTransportStatus.CONNECTING, session.status.value)
		links.last().accept()
		runCurrent()
		assertEquals("Chapter 1", links.last().activity().getString("details"))
		assertEquals(DiscordTransportStatus.PUBLISHING, session.status.value)
		assertTrue(links.first().frames.isEmpty())
		session.clear()
	}

	@Test
	fun preReadyErrorsAndTimeoutHaveDistinctOutcomes() = runTest {
		val session = session()
		session.testConnection()
		links.last().listener.frame(error)
		advanceUntilIdle()
		assertEquals(DiscordTransportStatus.REJECTED, session.status.value)
		session.testConnection()
		links.last().listener.frame("""{"evt":"ERROR","data":{"code":4006}}""")
		advanceUntilIdle()
		assertEquals(DiscordTransportStatus.NOT_LOGGED_IN, session.status.value)
		session.testConnection()
		links.last().listener.opened()
		advanceUntilIdle()
		assertEquals(42_000L, testScheduler.currentTime)
		assertEquals(DiscordTransportStatus.READY_TIMEOUT, session.status.value)
		assertTrue(links.all { it.closed && it.frames.isEmpty() })
		assertEquals(listOf(DiscordFailureCode.REJECTED, DiscordFailureCode.NOT_LOGGED_IN, DiscordFailureCode.READY_TIMEOUT), failures)
	}

	@Test
	fun failedBindingStopsAfterThreeBackoffsEvenAcrossPageTurns() = runTest {
		val session = session()
		bindAllowed = false
		session.update(DiscordPresence("First"))
		session.update(DiscordPresence("Next"))
		advanceTimeBy(23_000)
		session.update(DiscordPresence("Last"))
		advanceUntilIdle()
		assertEquals(listOf(0L, 2_000L, 7_000L, 22_000L), times)
		assertTrue(links.all { it.closed })
		assertEquals(DiscordTransportStatus.DISCONNECTED, session.status.value)
		assertEquals(listOf(DiscordFailureCode.DISCONNECTED), failures)
		bindAllowed = true
		card = DiscordPresence("After cooldown")
		session.update(read, page = true)
		links.last().accept()
		runCurrent()
		assertEquals("After cooldown", links.last().activity().getString("details"))
		assertEquals(5, links.size)
		session.clear()
	}

	@Test
	fun pauseAndOffClearAndCloseWithoutRebindingOrAcceptingLateCallbacks() = runTest {
		val session = session()
		session.clear()
		assertTrue(links.isEmpty())
		for (pause in listOf(true, false)) {
			paused = false
			enabled = true
			session.update(DiscordPresence("Reading"))
			val link = links.last()
			link.listener.opened()
			link.listener.frame(ready)
			runCurrent()
			paused = pause
			enabled = pause
			session.settingsChanged()
			assertFalse(link.closed)
			assertEquals(2, link.frames.size)
			assertTrue(JSONObject(link.frames.last()).getJSONObject("args").isNull("activity"))
			link.reply(frame = link.frames.first())
			runCurrent()
			assertFalse(link.closed)
			link.reply("null")
			runCurrent()
			assertTrue(link.closed)
			link.listener.closed(0)
			session.clear()
			advanceUntilIdle()
			assertEquals(DiscordTransportStatus.ENDED, session.status.value)
		}
		assertEquals(2, links.size)
	}

	@Test
	fun pauseClearsConfirmedActivityAndResumePublishesCurrentChapterBeforeOldClearReply() = runTest {
		val session = session()
		session.update(DiscordPresence("Sample", "Chapter 3"))
		val old = links.single()
		old.accept()
		runCurrent()
		old.reply()
		runCurrent()
		assertEquals(DiscordTransportStatus.CONNECTED, session.status.value)
		paused = true
		session.settingsChanged()
		session.update(DiscordPresence("Sample", "Chapter 2"))
		assertEquals(2, old.frames.size)
		assertEquals(JSONObject.NULL, JSONObject(old.frames.last()).getJSONObject("args").get("activity"))
		paused = false
		session.settingsChanged()
		session.update(read)
		val current = links.last()
		current.accept()
		runCurrent()
		assertEquals("Chapter 2", current.activity().getString("state"))
		current.reply()
		old.reply("null")
		runCurrent()
		assertTrue(old.closed)
		assertFalse(current.closed)
		assertEquals(DiscordTransportStatus.CONNECTED, session.status.value)
		session.stop(read)
		assertEquals(JSONObject.NULL, JSONObject(current.frames.last()).getJSONObject("args").get("activity"))
		current.reply("null")
		advanceUntilIdle()
		assertTrue(current.closed)
		assertEquals(2, current.frames.size)
		assertTrue(failures.isEmpty())
	}

	@Test
	fun noRemovalReplyClosesAndReportsFailureWithoutReplayingReading() = runTest {
		val session = session()
		session.update(DiscordPresence("Sample"))
		val link = links.single()
		link.accept()
		runCurrent()
		link.reply()
		runCurrent()
		session.stop(read)
		advanceTimeBy(10_000)
		assertFalse(link.closed)
		advanceUntilIdle()
		assertTrue(link.closed)
		assertEquals(2, link.frames.size)
		assertEquals(DiscordTransportStatus.CLEAR_FAILED, session.status.value)
		assertEquals(listOf(DiscordFailureCode.CLEAR_FAILED), failures)
	}

	@Test
	fun disconnectThenClearCancelsRetriesAndStaleReady() = runTest {
		val session = session()
		session.update(DiscordPresence("Title"))
		val link = links.single()
		link.listener.closed(0)
		runCurrent()
		session.clear()
		link.listener.opened()
		link.listener.frame(ready)
		advanceUntilIdle()
		assertTrue(links.single().frames.isEmpty())
		assertTrue(link.closed)
	}

	@Test
	fun privateGenericFrameContainsNoReadingDetails() = runTest {
		val session = session()
		val labels = DiscordPresenceLabels("Reading", { "Manga" }, { "Chapter $it" }, { _, _ -> "Pages" },
			{ "Page $it" }, "View")
		val input = DiscordPresenceInput("Secret", DiscordContentKind.MANGA, chapterNumber = 34,
			pageNumber = 56, sourceName = "Secret", coverUrl = "https://example.com/private")
		val options = DiscordPresenceOptions(memberDisplay = DiscordMemberDisplay.CHAPTER)
		session.update(DiscordPresenceFormatter.generic(labels, options, input))
		val link = links.single()
		link.listener.opened()
		link.listener.frame(ready)
		runCurrent()
		val activity = JSONObject(link.frames.single()).getJSONObject("args").getJSONObject("activity")
		assertEquals("Reading", activity.getString("details"))
		assertFalse(activity.has("state"))
		assertEquals(DEFAULT_DISCORD_NAME, activity.getString("name"))
		assertEquals(0, activity.getInt("status_display_type"))
		assertEquals(DISCORD_LOGO, activity.getJSONObject("assets").getString("large_image"))
		assertFalse(activity.has("buttons"))
		assertFalse(activity.toString().contains("Secret"))
		session.clear()
	}
}
