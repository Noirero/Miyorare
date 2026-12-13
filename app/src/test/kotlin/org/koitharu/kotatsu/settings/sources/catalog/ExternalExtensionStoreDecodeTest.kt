package org.koitharu.kotatsu.settings.sources.catalog

import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalExtensionStoreDecodeTest {

	private val json = Json { ignoreUnknownKeys = true }
	private val protoBuf = ProtoBuf { }

	private val sampleStore = NetworkExtensionStore(
		name = "Sample",
		badgeLabel = "S",
		signingKey = "deadbeef",
		extensionList = NetworkExtensionStore.ExtensionList(
			listOf(
				NetworkExtensionStore.Extension(
					name = "Cool Source",
					packageName = "eu.kanade.tachiyomi.extension.en.cool",
					resources = NetworkExtensionStore.Resources(
						apkUrl = "https://repo.example/apk/cool.apk",
						iconUrl = "https://repo.example/icon/cool.png",
					),
					extensionLib = "1.5",
					versionCode = 12,
					versionName = "1.5.3",
					contentWarning = NetworkExtensionStore.ContentWarning.NSFW,
					sources = listOf(
						NetworkExtensionStore.Source(
							id = 42L, name = "Cool", language = "en",
							homeUrl = "https://cool.example",
							mirrorUrls = listOf("https://mirror.example"),
						),
					),
				),
			),
		),
	)

	@Test
	fun `protobuf round-trip preserves field numbering`() {
		val bytes = protoBuf.encodeToByteArray(sampleStore)
		val decoded = protoBuf.decodeFromByteArray<NetworkExtensionStore>(bytes)
		assertEquals("Sample", decoded.name)
		assertEquals("deadbeef", decoded.signingKey)
		assertEquals(1, decoded.extensionList!!.extensions.size)
		assertEquals(listOf("https://cool.example", "https://mirror.example"),
			decoded.extensionList!!.extensions.single().toRepoEntry().previewWebsiteUrls())
	}

	@Test
	fun `extension maps onto repo entry with absolute urls and nsfw flag`() {
		val entry = sampleStore.extensionList!!.extensions.first().toRepoEntry()
		assertEquals("eu.kanade.tachiyomi.extension.en.cool", entry.packageName)
		assertEquals("https://repo.example/apk/cool.apk", entry.apkName) // absolute; resolveApkUrl passes through
		assertEquals("https://repo.example/icon/cool.png", entry.iconUrl)
		assertEquals("en", entry.lang)
		assertEquals(12L, entry.versionCode)
		assertEquals(1, entry.isNsfw) // NSFW >= MIXED
		assertEquals("42", entry.sources.single().id)
	}

	@Test
	fun `safe content warning is not nsfw`() {
		val entry = sampleStore.extensionList!!.extensions.first()
			.copy(contentWarning = NetworkExtensionStore.ContentWarning.SAFE)
			.toRepoEntry()
		assertEquals(0, entry.isNsfw)
	}

	@Test
	fun `json store decodes with CONTENT_WARNING string names`() {
		val body = """
			{"name":"S","badgeLabel":"S","signingKey":"k","extensionList":{"extensions":[
			{"name":"X","packageName":"p","resources":{"apkUrl":"https://a/x.apk","iconUrl":"https://a/x.png"},
			"extensionLib":"1.4","versionCode":1,"versionName":"1.4.0","contentWarning":"CONTENT_WARNING_MIXED",
			"sources":[{"id":7,"name":"X","language":"fr","homeUrl":"https://x.example","mirrorUrls":["https://mirror.example"]}]}]}}
		""".trimIndent()
		val store = json.decodeFromString<NetworkExtensionStore>(body)
		val entry = store.extensionList!!.extensions.first().toRepoEntry()
		assertEquals("p", entry.packageName)
		assertEquals(1, entry.isNsfw) // MIXED
		assertEquals("fr", entry.lang)
		assertEquals(listOf("https://x.example", "https://mirror.example"), entry.previewWebsiteUrls())
	}

	@Test
	fun `legacy source baseUrl and homeUrl alias decode without requiring website metadata`() {
		val entry = json.decodeFromString<ExternalExtensionRepoEntry>("""{
			"name":"X","pkg":"p","apk":"x.apk","code":1,"version":"1.0",
			"sources":[{"id":"1","name":"A","baseUrl":"https://a.example"},
			{"id":"2","name":"B","homeUrl":"https://b.example"},
			{"id":"3","name":"Missing"}]
		}""".trimIndent())
		assertEquals(listOf("https://a.example", "https://b.example"), entry.previewWebsiteUrls())
		assertEquals(emptyList<String>(), entry.copy(sources = emptyList()).previewWebsiteUrls())
	}

	@Test
	fun `LNReader website is not its plugin download URL`() {
		val entry = json.decodeFromString<LnStoreEntry>("""{
			"id":"novel","name":"Novel","site":"https://novel.example",
			"url":"https://repo.example/plugin.js"
		}""".trimIndent()).toRepoEntry()
		assertEquals(listOf("https://novel.example"), entry.previewWebsiteUrls())
		assertEquals(emptyList<String>(), entry.copy(websiteUrl = null).previewWebsiteUrls())
	}

	@Test
	fun `preview accepts distinct HTTP websites and rejects malformed or privileged schemes`() {
		val invalid = listOf(null, "", "relative/path", "//example.org", "javascript:alert(1)",
			"file:///data/local/tmp", "content://example/path", "intent://example", "data:text/html,x",
			"https://", "https://user:password@example.org", "https://example.org:65536",
			"https://example.org\\@evil.example", "https://example.org/path with space")
		invalid.forEach { assertNull("Unexpected URL: $it", validExtensionWebsiteUrl(it)) }
		assertEquals("http://example.org", validExtensionWebsiteUrl("http://example.org"))
		assertEquals("https://example.org/path", validExtensionWebsiteUrl(" HTTPS://example.org/path "))
		val entry = sampleStore.extensionList!!.extensions.single().toRepoEntry()
			.copy(sources = listOf(
				ExternalExtensionRepoSource(baseUrl = "https://one.example", mirrorUrls = listOf("https://one.example", "file:///tmp")),
				ExternalExtensionRepoSource(baseUrl = "https://two.example"),
			))
		assertEquals(listOf("https://one.example", "https://two.example"), entry.previewWebsiteUrls())
	}

	@Test
	fun `parseRepoInfo reads new top-level store shape`() {
		val info = parseRepoInfo(
			"https://repo.example",
			"""{"name":"NewRepo","badgeLabel":"NR","signingKey":"abcd","contact":{"website":"https://site.example","discord":"https://discord.gg/example"}}""",
		)!!
		assertEquals("NewRepo", info.name)
		assertEquals("abcd", info.fingerprint)
		assertEquals("NR", info.shortName)
		assertEquals("https://site.example", info.website)
		assertEquals("https://discord.gg/example", info.discord)
	}

	@Test
	fun `parseRepoInfo still reads legacy meta shape`() {
		val info = parseRepoInfo("https://repo.example", """{"meta":{"name":"Old","signingKeyFingerprint":"ffff"}}""")!!
		assertEquals("Old", info.name)
		assertEquals("ffff", info.fingerprint)
	}

	@Test
	fun `parseRepoInfo returns null for a plain array`() {
		assertNull(parseRepoInfo("https://repo.example", """[{"name":"x"}]"""))
	}
}
