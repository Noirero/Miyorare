package org.koitharu.kotatsu.scrobbling.discord

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DiscordPresenceTest {

	private val labels = DiscordPresenceLabels(
		generic = "Reading in Miyorare",
		kind = { it.name },
		chapterOnly = { "Chapter $it" },
		pageOf = { page, total -> "Page $page of $total" },
		pageOnly = { "Page $it" },
		source = { "Source: $it" },
		button = "View Miyorare",
	)

	private fun input() = DiscordPresenceInput(
		title = "Sample",
		kind = DiscordContentKind.MANGA,
		chapterNumber = 12,
		chaptersTotal = 40,
		pageNumber = 7,
		pagesTotal = 20,
		sourceName = "Source",
		coverUrl = "https://example.com/cover.jpg",
		startedAtMillis = 123L,
	)

	@Test
	fun fullProfileShowsEverything() {
		val presence = DiscordPresenceFormatter.format(
			input(),
			DiscordPresenceOptions(showButton = true),
			labels,
		)
		assertEquals("Sample", presence.details)
		assertTrue(presence.state!!.contains("Chapter 12"))
		assertTrue(presence.state!!.contains("Page 7 of 20"))
		assertEquals("https://example.com/cover.jpg", presence.largeImageUrl)
		assertEquals("View Miyorare", presence.buttonLabel)
	}

	@Test
	fun hiddenProfileAndGenericNeverLeakTitle() {
		val hidden = DiscordPresenceFormatter.format(
			input(),
			DiscordPresenceOptions(profile = DiscordPresenceProfile.HIDDEN),
			labels,
		)
		assertEquals("Reading in Miyorare", hidden.details)
		assertNull(hidden.largeImageUrl)
		val generic = DiscordPresenceFormatter.generic(labels, DiscordPresenceOptions(), input())
		assertFalse(generic.details.contains("Sample"))
	}

	@Test
	fun coverMustBePublicHttps() {
		assertTrue(DiscordPresenceFormatter.isPublicHttps("https://example.com/a.jpg"))
		assertFalse(DiscordPresenceFormatter.isPublicHttps("http://example.com/a.jpg"))
		assertFalse(DiscordPresenceFormatter.isPublicHttps("file:///data/cover.jpg"))
		assertFalse(DiscordPresenceFormatter.isPublicHttps("https://user@example.com/a.jpg"))
	}

	@Test
	fun gateFailsClosedForPrivateIncognitoAndHidden() {
		fun gate(
			private: Boolean = false,
			incognito: Boolean = false,
			hiddenSources: Set<String> = emptySet(),
		) = DiscordPresenceGate.evaluate(
			DiscordGateInput(
				enabled = true,
				pausedUntilMillis = 0L,
				nowMillis = 1L,
				scheduleEnabled = false,
				scheduleStartMinute = 0,
				scheduleEndMinute = 0,
				minuteOfDay = 0,
				isPrivateSpace = private,
				isPrivateOnly = false,
				privateBehaviour = DiscordPrivateBehaviour.GENERIC,
				isIncognito = incognito,
				isPeek = false,
				isNsfw = false,
				skipNsfw = false,
				sourceCandidates = listOf("Source"),
				hiddenSources = hiddenSources,
				categoryNames = emptyList(),
				hiddenCategories = emptySet(),
			),
		).decision

		assertEquals(DiscordGateDecision.SHOW, gate())
		assertEquals(DiscordGateDecision.SHOW_GENERIC, gate(private = true))
		assertEquals(DiscordGateDecision.CLEAR, gate(incognito = true))
		assertEquals(DiscordGateDecision.CLEAR, gate(hiddenSources = setOf("source")))
	}

	@Test
	fun ipcFramingAndPayloads() {
		val frame = DiscordIpcProtocol.frame(
			DiscordIpcProtocol.OP_HANDSHAKE,
			DiscordIpcProtocol.handshakePayload("123"),
		)
		val header = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
		assertEquals(0, header.int)
		val length = header.int
		assertEquals(frame.size - 8, length)
		assertEquals("123", JSONObject(String(frame, 8, length)).getString("client_id"))

		val payload = JSONObject(
			DiscordIpcProtocol.setActivityPayload(
				DiscordPresence(details = "Sample", state = "Chapter 1"),
				pid = 42,
				nonce = "n",
			),
		)
		assertEquals("SET_ACTIVITY", payload.getString("cmd"))
		assertEquals(42, payload.getJSONObject("args").getInt("pid"))
		assertEquals(
			"Sample",
			payload.getJSONObject("args").getJSONObject("activity").getString("details"),
		)

		val clear = JSONObject(DiscordIpcProtocol.setActivityPayload(null, 42, "n"))
		assertTrue(clear.getJSONObject("args").isNull("activity"))
	}

	@Test
	fun rejectedHandshakeMapsNotLoggedIn() {
		val error = runCatching {
			DiscordIpcProtocol.checkReady(
				"""{"evt":"ERROR","data":{"code":4006,"message":"not authenticated"}}""",
			)
		}.exceptionOrNull()
		assertTrue(error is DiscordRpcRejectedException)
		assertTrue((error as DiscordRpcRejectedException).notLoggedIn)
	}

	@Test
	fun failureLogRoundTripAndBackoffBounded() {
		val entries = DiscordFailureLog.append(
			emptyList(),
			DiscordFailureEntry(5L, DiscordFailureCode.DISCONNECTED),
		)
		assertEquals(entries, DiscordFailureLog.decode(DiscordFailureLog.encode(entries)))
		assertEquals(15_000L, DiscordReconnectBackoff.delayMillis(99))
	}
}
