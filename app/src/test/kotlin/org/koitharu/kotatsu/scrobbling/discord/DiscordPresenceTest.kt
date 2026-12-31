package org.koitharu.kotatsu.scrobbling.discord

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.lnreader.model.LnMangaSource
import org.koitharu.kotatsu.lnreader.model.LnPlugin
import org.koitharu.kotatsu.lnreader.model.toManga
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.scrobbling.discord.ui.discordChapterPercent
import org.koitharu.kotatsu.scrobbling.discord.ui.discordTitle
import org.koitharu.kotatsu.scrobbling.discord.ui.isAdultForDiscord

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
	fun scrollingEpubUsesChapterProgressOnlyWhenRequested() {
		val options = DiscordPresenceOptions(memberDisplay = DiscordMemberDisplay.CHAPTER)
		val novel = input().copy(kind = DiscordContentKind.NOVEL, pageNumber = 501, pagesTotal = 1001)
		for ((position, percent) in listOf(0 to 0, 499 to 49, 500 to 50, 1000 to 100)) {
			val scrolling = novel.copy(chapterPercent = discordChapterPercent(true, false, position))
			val presence = DiscordPresenceFormatter.format(scrolling, options, labels)
			assertEquals("📖 Novel · Ch. 12 · $percent%", activity(presence).getString("state"))
			assertEquals(presence.state, presence.memberText)
			val custom = options.copy(profile = DiscordPresenceProfile.CUSTOM)
			assertEquals(presence, DiscordPresenceFormatter.format(scrolling, custom, labels))
			assertEquals("📖 Novel · Ch. 12", DiscordPresenceFormatter.format(scrolling, custom.copy(showPage = false), labels).state)
			assertNull(DiscordPresenceFormatter.format(scrolling, options.copy(profile = DiscordPresenceProfile.HIDDEN), labels).state)
		}
		assertNull(discordChapterPercent(false, false, 500))
		val paged = novel.copy(chapterPercent = discordChapterPercent(true, true, 500))
		assertEquals("📖 Novel · Ch. 12 · Page 501/1001", DiscordPresenceFormatter.format(paged, options, labels).state)
	}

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
	fun activityNameIsFixedForEveryTypeAndNeverExpandsReadingText() {
		for ((kind, id) in mapOf(DiscordActivity.PLAYING to 0, DiscordActivity.WATCHING to 3,
			DiscordActivity.LISTENING to 2, DiscordActivity.COMPETING to 5)) {
			val options = DiscordPresenceOptions(activity = kind)
			val card = activity(DiscordPresenceFormatter.format(input().copy(title = "{title} · {source}"), options, labels))
			assertEquals(id, card.getInt("type"))
			assertEquals("🌸 Miyorare 🌸", card.getString("name"))
			assertEquals("{title} · {source}", card.getString("details"))
		}
		val longName = DiscordPresenceFormatter.format(input().copy(title = "🌸".repeat(90)),
			DiscordPresenceOptions(), labels).details
		assertTrue(longName.length <= 128)
		assertEquals(longName, longName.toByteArray().toString(Charsets.UTF_8))
	}

	@Test
	fun memberDisplayUsesOnlyTheSelectedCardField() {
		for ((choice, field, text) in listOf(
			Triple(DiscordMemberDisplay.NAME, 0, "🌸 Miyorare 🌸"),
			Triple(DiscordMemberDisplay.TITLE, 2, "Sample"),
			Triple(DiscordMemberDisplay.CHAPTER, 1, "📖 Manga · Ch. 12 · Page 7/20"),
		)) {
			val options = DiscordPresenceOptions(memberDisplay = choice)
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
			memberDisplay = DiscordMemberDisplay.CHAPTER)
		val card = DiscordPresenceFormatter.format(input(), hidden, labels)
		assertEquals(DEFAULT_DISCORD_NAME, activity(card).getString("name"))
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
			val options = DiscordPresenceOptions(memberDisplay = member)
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
		assertTrue(DiscordPresenceFormatter.isPublicCover("https://example.com/a.jpg"))
		assertFalse(DiscordPresenceFormatter.isPublicCover("http://example.com/a.jpg"))
		assertFalse(DiscordPresenceFormatter.isPublicCover("file:///data/cover.jpg"))
		assertFalse(DiscordPresenceFormatter.isPublicCover("https://user@example.com/a.jpg"))
	}

	@Test
	fun directCoverLinksKeepTheirEncodingAndUseTheImageLimitOnly() {
		val prefix = "https://cdn.example.com/"
		val options = DiscordPresenceOptions(showButton = true)
		val page = prefix.padEnd(512, 'a')
		for (url in listOf(prefix.padEnd(300, 'a'), "https://cdn.example.com:443/a%20b-%C3%A9.webp")) {
			val presence = DiscordPresenceFormatter.format(input().copy(coverUrl = url, sourceUrl = page), options, labels)
			assertEquals(url, activity(presence).getJSONObject("assets").getString("large_image"))
			assertEquals(page, presence.buttons.first().url)
		}
		val compact = options.copy(profile = DiscordPresenceProfile.COMPACT)
		val custom = options.copy(profile = DiscordPresenceProfile.CUSTOM, showCover = false)
		for (profile in listOf(compact, custom)) {
			assertNull(DiscordPresenceFormatter.format(input(), profile, labels).largeImageUrl)
		}
	}

	@Test
	fun unsuitableCoversUseOnlyTheLogoAndPreserveTheRestOfTheCard() {
		val prefix = "https://cdn.example.com/"
		for (profile in listOf(DiscordPresenceProfile.FULL, DiscordPresenceProfile.CUSTOM)) {
			val options = DiscordPresenceOptions(profile = profile, showButton = true)
			val expected = DiscordPresenceFormatter.format(input().copy(coverUrl = null), options, labels)
			for (url in listOf(
				prefix.padEnd(301, 'a'), prefix + "a?signature=secret", prefix + "a#fragment",
				prefix + "a b.jpg", prefix + "é.jpg", prefix + "a%0D.jpg", prefix + "a%5Cb", prefix + "bad%",
				prefix, prefix + "/host/path", "https://cdn.example.com:8443/a", "https://user@cdn.example.com/a",
				"http://cdn.example.com/a", "file:///cover", "https://127.0.0.1/a", "https://cdn.local/a",
			)) {
				val presence = DiscordPresenceFormatter.format(input().copy(coverUrl = url), options, labels)
				assertEquals(expected, presence)
				val assets = activity(presence).getJSONObject("assets")
				assertEquals(DISCORD_LOGO, assets.getString("large_image"))
				assertEquals("Miyorare", assets.getString("large_text"))
				assertFalse(assets.has("small_image"))
			}
		}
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
	fun privateGenericNeverOverridesPublicationFilters() {
		val options = DiscordPresenceOptions()
		val base = DiscordGateInput(
			enabled = true, pausedUntilMillis = 0, nowMillis = 1, scheduleEnabled = false,
			scheduleStartMinute = 0, scheduleEndMinute = 0, minuteOfDay = 0,
			isPrivateSpace = true, isPrivateOnly = false, privateBehaviour = DiscordPrivateBehaviour.GENERIC,
			isIncognito = false, isPeek = false, isNsfw = true, skipNsfw = false,
			sourceCandidates = listOf("Source", "SOURCE_ID"), hiddenSources = emptySet(),
			categoryNames = listOf("Normal"), hiddenCategories = emptySet(),
		)
		for (privateGate in listOf(base, base.copy(isPrivateSpace = false, isPrivateOnly = true),
			base.copy(isPrivateOnly = true))) {
			assertEquals(DiscordGateDecision.SHOW_GENERIC, DiscordPresenceGate.evaluate(privateGate).decision)
			for (mode in DiscordPrivateBehaviour.entries) {
				val disabled = privateGate.copy(enabled = false, privateBehaviour = mode)
				assertNull(DiscordPresenceGate.card(disabled, input(), options, labels))
			}
			val generic = DiscordPresenceGate.card(privateGate, input(), options, labels) as DiscordPresence
			assertEquals(labels.generic, generic.details)
			val payload = activity(generic).toString()
			assertFalse(listOf("Sample", "Ch. 12", "Source", "example.com").any { it in payload })
			for ((blocked, reason) in listOf(
				privateGate.copy(skipNsfw = true) to DiscordSuppression.NSFW,
				privateGate.copy(hiddenSources = setOf("source")) to DiscordSuppression.SOURCE,
				privateGate.copy(hiddenSources = setOf("source_id")) to DiscordSuppression.SOURCE,
				privateGate.copy(hiddenCategories = setOf("normal")) to DiscordSuppression.CATEGORY,
				privateGate.copy(isIncognito = true, skipNsfw = true) to DiscordSuppression.INCOGNITO,
				privateGate.copy(isPeek = true, skipNsfw = true) to DiscordSuppression.PEEK,
				privateGate.copy(privateBehaviour = DiscordPrivateBehaviour.EMPTY) to DiscordSuppression.PRIVATE,
			)) {
				assertEquals(reason, DiscordPresenceGate.card(blocked, input(), options, labels))
			}
		}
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

	private fun novel(name: String, genres: String = "", path: String = "/novel/42?ref=DEMO"): Manga {
		val source = LnMangaSource(LnPlugin.fromJson(JSONObject().put("id", "fixture").put("site", "https://example.com")))
		return JSONObject().put("name", name).put("path", path).put("genres", genres).toManga(source, details = true)
	}

	@Test
	fun unnamedNovelNeverSharesItsAddressAsTheTitleOrSourceButton() {
		for (profile in listOf(DiscordPresenceProfile.FULL, DiscordPresenceProfile.COMPACT, DiscordPresenceProfile.CUSTOM)) {
			val options = DiscordPresenceOptions(profile = profile, showButton = true)
			for (path in listOf("/novel/42?ref=DEMO", "/novel/DEMO", "https://example.com/DEMO")) {
				val manga = novel("", path = path)
				assertEquals(path, manga.title)
				val data = input().copy(title = manga.discordTitle(manga.title), sourceUrl = manga.publicUrl,
					kind = DiscordContentKind.NOVEL)
				val payload = activity(DiscordPresenceFormatter.format(data, options, labels))
				assertEquals(labels.generic, payload.getString("details"))
				assertEquals(0, payload.getInt("status_display_type"))
				assertEquals(1, payload.getJSONArray("buttons").length())
				assertEquals(labels.button, payload.getJSONArray("buttons").getJSONObject(0).getString("label"))
				assertFalse(payload.toString().contains("DEMO"))
				assertEquals("New title", manga.discordTitle("New title"))
			}
			val named = novel("https://a.title.example/story")
			val input = input().copy(title = named.discordTitle(null))
			assertEquals(named.title, activity(DiscordPresenceFormatter.format(input, options, labels)).getString("details"))
		}
	}

	@Test
	fun novelTagsOnlyFillMissingRatingsForTheAdultFilter() {
		val adult = novel("Title", "Adult, 18+")
		val gate = DiscordGateInput(
			enabled = true, pausedUntilMillis = 0, nowMillis = 1, scheduleEnabled = false,
			scheduleStartMinute = 0, scheduleEndMinute = 0, minuteOfDay = 0,
			isPrivateSpace = false, isPrivateOnly = false, privateBehaviour = DiscordPrivateBehaviour.EMPTY,
			isIncognito = false, isPeek = false, isNsfw = false, skipNsfw = true,
			sourceCandidates = emptyList(), hiddenSources = emptySet(), categoryNames = emptyList(), hiddenCategories = emptySet(),
		)
		fun result(manga: Manga, skip: Boolean = true) = DiscordPresenceGate.evaluate(
			gate.copy(isNsfw = manga.isAdultForDiscord(), skipNsfw = skip),
		)
		assertNull(adult.contentRating)
		assertEquals(DiscordSuppression.NSFW, result(adult).reason)
		for (tag in listOf("ADULT", "18+", "NSFW", "Hentai", "Mature", "Ecchi")) {
			assertEquals(DiscordSuppression.NSFW, result(novel("Title", tag)).reason)
		}
		for (tag in listOf("", "Young Adult", "Adventure")) {
			assertEquals(DiscordGateDecision.SHOW, result(novel("Title", tag)).decision)
		}
		assertEquals(DiscordGateDecision.SHOW, result(adult, skip = false).decision)
		assertEquals(DiscordGateDecision.SHOW, result(adult.copy(contentRating = ContentRating.SAFE)).decision)
		assertEquals(DiscordGateDecision.SHOW, result(adult.copy(contentRating = ContentRating.SUGGESTIVE)).decision)
		assertEquals(DiscordSuppression.NSFW, result(novel("Title").copy(contentRating = ContentRating.ADULT)).reason)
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
