package org.koitharu.kotatsu.scrobbling.discord

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordPresenceTest {

	private val labels = DiscordPresenceLabels(
		generic = "Reading in Miyorare",
		kind = { when (it) {
			DiscordContentKind.NOVEL -> "Novel"
			DiscordContentKind.PDF_TEXT, DiscordContentKind.PDF_IMAGE -> "PDF"
			else -> "Manga"
		} },
		chapterOnly = { "Ch. $it" },
		pageOf = { page, total -> "Page $page/$total" },
		pageOnly = { "Page $it" },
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
		sourceUrl = "https://example.com/manga/sample",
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
		assertEquals("📖 Manga · Ch. 12 · Page 7/20", presence.state)
		assertEquals("https://example.com/cover.jpg", presence.largeImageUrl)
		val card = activity(presence)
		assertEquals("🌸 Miyorare 🌸", card.getString("name"))
		assertEquals(3, card.getInt("type"))
		assertEquals(2, card.getInt("status_display_type"))
		assertEquals("Sample", presence.memberText)
		assertEquals(123L, card.getJSONObject("timestamps").getLong("start"))
		val assets = card.getJSONObject("assets")
		assertEquals(input().coverUrl, assets.getString("large_image"))
		assertEquals(DISCORD_LOGO, assets.getString("small_image"))
		assertEquals("Miyorare", assets.getString("small_text"))
		val buttons = card.getJSONArray("buttons")
		assertEquals(2, buttons.length())
		assertEquals("Source", buttons.getJSONObject(0).getString("label"))
		assertEquals(input().sourceUrl, buttons.getJSONObject(0).getString("url"))
		assertEquals("View Miyorare", buttons.getJSONObject(1).getString("label"))
	}

	private fun activity(presence: DiscordPresence) =
		JSONObject(DiscordIpcProtocol.setActivityPayload(presence, 42, "n"))
			.getJSONObject("args").getJSONObject("activity")

	@Test
	fun activityTypesAndMarkersAreEncodedWithoutRecursiveExpansion() {
		for ((kind, id) in mapOf(DiscordActivity.PLAYING to 0, DiscordActivity.WATCHING to 3,
			DiscordActivity.LISTENING to 2, DiscordActivity.COMPETING to 5)) {
			val options = DiscordPresenceOptions(activity = kind, activityName = "{title} / {source} / {unknown}")
			val card = activity(DiscordPresenceFormatter.format(input().copy(title = "{source}"), options, labels))
			assertEquals(id, card.getInt("type"))
			assertEquals("{source} / Source / {unknown}", card.getString("name"))
		}
		for (name in listOf("", "   \t")) {
			val options = DiscordPresenceOptions(activityName = name)
			assertEquals(DEFAULT_DISCORD_NAME, DiscordPresenceFormatter.format(input(), options, labels).activityName)
		}
		val longName = DiscordPresenceFormatter.format(input().copy(title = "🌸".repeat(90)),
			DiscordPresenceOptions(activityName = "{title}"), labels).activityName
		assertTrue(longName.length <= 128)
		assertEquals(longName, longName.toByteArray().toString(Charsets.UTF_8))
	}

	@Test
	fun memberDisplayUsesOnlyTheSelectedCardField() {
		for ((choice, field, text) in listOf(
			Triple(DiscordMemberDisplay.NAME, 0, "Reader"),
			Triple(DiscordMemberDisplay.TITLE, 2, "Sample"),
			Triple(DiscordMemberDisplay.CHAPTER, 1, "📖 Manga · Ch. 12 · Page 7/20"),
		)) {
			val options = DiscordPresenceOptions(activityName = "Reader", memberDisplay = choice)
			val presence = DiscordPresenceFormatter.format(input(), options, labels)
			assertEquals(field, activity(presence).getInt("status_display_type"))
			assertEquals(text, presence.memberText)
		}
	}

	@Test
	fun allContentKindsHaveOneLabelAndMissingCoverUsesTheAppLogo() {
		for (kind in DiscordContentKind.entries) {
			val data = input().copy(kind = kind, coverUrl = null)
			val presence = DiscordPresenceFormatter.format(data, DiscordPresenceOptions(), labels)
			assertEquals("📖 ${labels.kind(kind)} · Ch. 12 · Page 7/20", presence.state)
			val assets = activity(presence).getJSONObject("assets")
			assertEquals(DISCORD_LOGO, assets.getString("large_image"))
			assertFalse(assets.has("small_image"))
		}
	}

	@Test
	fun sourceButtonNeedsAPublicTitlePageAndBothVisibleFields() {
		val options = DiscordPresenceOptions(profile = DiscordPresenceProfile.CUSTOM, showButton = true)
		for (url in listOf(null, "file:///books/sample", "content://provider/sample", "https://localhost/title",
			"https://192.168.0.1/title", "https://[::1]/title", "https://host.local/a", "http://example.com/a",
			"https://user:pass@example.com/a", "https://example.com/a?token=secret", "https://example.com/a#key",
			"https://example.com/", "https://example.com/%0a", "not a URL")) {
			val presence = DiscordPresenceFormatter.format(input().copy(sourceUrl = url), options, labels)
			assertEquals("View Miyorare", presence.buttons.single().label)
		}
		val sourceOnly = DiscordPresenceFormatter.format(input(), options.copy(showButton = false), labels)
		assertEquals("Source", sourceOnly.buttons.single().label)
		val hidden = options.copy(showTitle = false, showSource = false, showChapter = false, showCover = false,
			activityName = "{title}{source}", memberDisplay = DiscordMemberDisplay.CHAPTER)
		val card = DiscordPresenceFormatter.format(input(), hidden, labels)
		assertEquals(DEFAULT_DISCORD_NAME, card.activityName)
		assertEquals(DEFAULT_DISCORD_NAME, card.memberText)
		assertEquals("View Miyorare", card.buttons.single().label)
		assertEquals(DISCORD_LOGO, activity(card).getJSONObject("assets").getString("large_image"))
		assertFalse(card.state!!.contains("Ch."))
		for (choice in listOf(options.copy(showTitle = false), options.copy(showSource = false))) {
			assertEquals("View Miyorare", DiscordPresenceFormatter.format(input(), choice, labels).buttons.single().label)
		}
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
		for (member in DiscordMemberDisplay.entries) {
			val options = DiscordPresenceOptions(activityName = "Reading {title} at {source}", memberDisplay = member)
			val privateCard = DiscordPresenceFormatter.generic(labels, options, input())
			assertEquals(DEFAULT_DISCORD_NAME, privateCard.memberText)
			assertEquals(privateCard, DiscordPresenceFormatter.format(input(), options.copy(profile = DiscordPresenceProfile.HIDDEN), labels))
			val payload = activity(privateCard)
			assertFalse(payload.has("state"))
			assertFalse(payload.has("buttons"))
			assertFalse(payload.toString().contains("Sample"))
			assertFalse(payload.toString().contains("Source"))
		}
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
			peek: Boolean = false,
			hiddenSources: Set<String> = emptySet(),
			hiddenCategories: Set<String> = emptySet(),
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
				isPeek = peek,
				isNsfw = false,
				skipNsfw = false,
				sourceCandidates = listOf("Source"),
				hiddenSources = hiddenSources,
				categoryNames = listOf("Mystery"),
				hiddenCategories = hiddenCategories,
			),
		).decision

		assertEquals(DiscordGateDecision.SHOW, gate())
		assertEquals(DiscordGateDecision.SHOW_GENERIC, gate(private = true))
		assertEquals(DiscordGateDecision.CLEAR, gate(incognito = true))
		assertEquals(DiscordGateDecision.CLEAR, gate(peek = true))
		assertEquals(DiscordGateDecision.CLEAR, gate(hiddenCategories = setOf("mystery")))
		assertEquals(DiscordGateDecision.CLEAR, gate(hiddenSources = setOf("source")))
	}

	@Test
	fun activityAndClearPayloads() {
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
		val error = JSONObject("""{"evt":"ERROR","data":{"code":4006,"message":"not authenticated"}}""")
		assertTrue(DiscordIpcProtocol.notLoggedIn(error))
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
