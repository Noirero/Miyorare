package org.koitharu.kotatsu.scrobbling.discord

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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

	private inner class FakeLink(val provider: DiscordProvider, val listener: DiscordLink.Listener) : DiscordLink {
		val frames = mutableListOf<String>()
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
		assertEquals(listOf(DiscordFailureCode.NOT_INSTALLED), failures)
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
		assertEquals(DiscordTransportStatus.CONNECTED, session.status.value)
		val frame = JSONObject(link.frames.single())
		assertEquals("SET_ACTIVITY", frame.getString("cmd"))
		assertEquals("Newest", frame.getJSONObject("args").getJSONObject("activity").getString("details"))
		link.listener.frame(error)
		runCurrent()
		assertEquals(DiscordTransportStatus.UPDATE_FAILED, session.status.value)
		assertFalse(link.closed)
		assertEquals(listOf(DiscordFailureCode.UPDATE_FAILED), failures)
		session.update(DiscordPresence("Next"))
		assertEquals(2, link.frames.size)
		session.clear()
	}

	@Test
	fun probeNeverPublishesEvenWhenReadyPrecedesOpenOrReaderStarts() = runTest {
		val session = session()
		session.testConnection()
		val probe = links.single()
		probe.listener.frame(ready)
		runCurrent()
		assertEquals(DiscordTransportStatus.CONNECTING, session.status.value)
		probe.listener.opened()
		runCurrent()
		assertEquals(DiscordTransportStatus.TEST_PASSED, session.status.value)
		assertTrue(probe.closed)
		assertTrue(probe.frames.isEmpty())
		session.testConnection()
		val concurrent = links.last()
		session.update(DiscordPresence("Sample", "Chapter 2"))
		concurrent.listener.opened()
		concurrent.listener.frame(ready)
		runCurrent()
		assertTrue(concurrent.frames.isEmpty())
		assertTrue(concurrent.closed)
		assertEquals(3, links.size)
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
		assertEquals(5_000L, testScheduler.currentTime)
		assertEquals(DiscordTransportStatus.DISCONNECTED, session.status.value)
		assertTrue(links.all { it.closed && it.frames.isEmpty() })
		assertEquals(listOf(DiscordFailureCode.REJECTED, DiscordFailureCode.NOT_LOGGED_IN, DiscordFailureCode.DISCONNECTED), failures)
	}

	@Test
	fun failedBindingStopsAfterThreeBackoffsEvenAcrossPageTurns() = runTest {
		val session = session()
		bindAllowed = false
		session.update(DiscordPresence("First"))
		session.update(DiscordPresence("Next"))
		advanceUntilIdle()
		session.update(DiscordPresence("Last"))
		advanceUntilIdle()
		assertEquals(listOf(0L, 2_000L, 7_000L, 22_000L), times)
		assertTrue(links.all { it.closed })
		assertEquals(DiscordTransportStatus.DISCONNECTED, session.status.value)
		assertEquals(listOf(DiscordFailureCode.DISCONNECTED), failures)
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
			assertTrue(link.closed)
			assertEquals(2, link.frames.size)
			assertTrue(JSONObject(link.frames.last()).getJSONObject("args").isNull("activity"))
			link.listener.closed(0)
			session.clear()
			advanceUntilIdle()
			assertEquals(DiscordTransportStatus.CLOSED, session.status.value)
		}
		assertEquals(2, links.size)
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
		val options = DiscordPresenceOptions(activityName = "{title} {source}", memberDisplay = DiscordMemberDisplay.CHAPTER)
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
