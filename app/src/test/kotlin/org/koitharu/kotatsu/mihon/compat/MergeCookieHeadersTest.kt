package org.koitharu.kotatsu.mihon.compat

import okhttp3.Cookie
import org.junit.Assert.assertEquals
import org.junit.Test

class MergeCookieHeadersTest {

	@Test
	fun `explicit cookie header wins over webview cookie with same name`() {
		val result = mergeCookieHeaders(
			existingHeader = "uconfig=prn_n-xl_other; nw=1",
			webViewCookies = listOf(
				cookie("uconfig", "webview-value"),
				cookie("nw", "0"),
			),
		)

		assertEquals("uconfig=prn_n-xl_other; nw=1", result)
	}

	@Test
	fun `webview cookies fill in names missing from explicit header`() {
		val result = mergeCookieHeaders(
			existingHeader = "uconfig=prn_n-xl_other; nw=1",
			webViewCookies = listOf(
				cookie("uconfig", "webview-value"),
				cookie("ipb_member_id", "12345"),
			),
		)

		assertEquals("uconfig=prn_n-xl_other; nw=1; ipb_member_id=12345", result)
	}

	@Test
	fun `webview cookies are used unchanged without explicit header`() {
		val result = mergeCookieHeaders(
			existingHeader = null,
			webViewCookies = listOf(
				cookie("session", "abc"),
				cookie("cf_clearance", "xyz"),
			),
		)

		assertEquals("session=abc; cf_clearance=xyz", result)
	}

	@Test
	fun `blank explicit header does not block webview cookies`() {
		assertEquals(
			"session=abc",
			mergeCookieHeaders("", listOf(cookie("session", "abc"))),
		)
		assertEquals(
			"session=abc",
			mergeCookieHeaders("  ;  ", listOf(cookie("session", "abc"))),
		)
	}

	@Test
	fun `blocking exhentai cookies are not merged into e-hentai requests`() {
		val result = mergeCookieHeaders(
			existingHeader = "uconfig=prn_n-xl_other; nw=1",
			webViewCookies = listOf(
				cookie("igneous", "mystery"),
				cookie("yay", "louder"),
				cookie("ipb_member_id", "0"),
				cookie("ipb_pass_hash", ""),
			),
			host = "e-hentai.org",
		)

		assertEquals("uconfig=prn_n-xl_other; nw=1", result)
	}

	@Test
	fun `igneous is never merged into e-hentai even with a real value`() {
		val result = mergeCookieHeaders(
			existingHeader = "nw=1",
			webViewCookies = listOf(cookie("igneous", "real-value")),
			host = "e-hentai.org",
		)

		assertEquals("nw=1", result)
	}

	@Test
	fun `valid exhentai session cookies still pass through`() {
		val result = mergeCookieHeaders(
			existingHeader = "nw=1",
			webViewCookies = listOf(
				cookie("igneous", "real-value"),
				cookie("ipb_member_id", "12345"),
				cookie("ipb_pass_hash", "hash"),
			),
			host = "exhentai.org",
		)

		assertEquals("nw=1; igneous=real-value; ipb_member_id=12345; ipb_pass_hash=hash", result)
	}

	@Test
	fun `blocking cookie names are untouched on other hosts`() {
		val result = mergeCookieHeaders(
			existingHeader = null,
			webViewCookies = listOf(
				cookie("igneous", "mystery"),
				cookie("yay", "louder"),
				cookie("cf_clearance", "xyz"),
			),
			host = "example.org",
		)

		assertEquals("igneous=mystery; yay=louder; cf_clearance=xyz", result)
	}

	@Test
	fun `stored cookies are never added to e-hentai requests`() {
		// Any stored name, not only the previously guarded ones: the planted cookie that
		// empties E-Hentai catalogs after opening ExHentai was not one of the guarded names.
		val result = mergeCookieHeaders(
			existingHeader = "nw=1",
			webViewCookies = listOf(
				cookie("uconfig", "planted-value"),
				cookie("sk", "planted-value"),
				cookie("ipb_member_id", "12345"),
				cookie("cf_clearance", "xyz"),
			),
			host = "e-hentai.org",
		)

		assertEquals("nw=1", result)
	}

	@Test
	fun `jar copied header is dropped on e-hentai keeping only nw`() {
		// No explicit header: OkHttp's BridgeInterceptor copies the cookie jar into the
		// Cookie header before the network interceptor, so the header equals the stored set.
		val result = mergeCookieHeaders(
			existingHeader = "uconfig=planted-value; igneous=mystery; nw=1",
			webViewCookies = listOf(
				cookie("uconfig", "planted-value"),
				cookie("igneous", "mystery"),
				cookie("nw", "1"),
			),
			host = "e-hentai.org",
		)

		assertEquals("nw=1", result)
	}

	@Test
	fun `e-hentai request without explicit header sends no stored cookies`() {
		assertEquals(
			"",
			mergeCookieHeaders(
				existingHeader = null,
				webViewCookies = listOf(cookie("uconfig", "planted-value")),
				host = "e-hentai.org",
			),
		)
		assertEquals(
			"nw=1",
			mergeCookieHeaders(
				existingHeader = null,
				webViewCookies = listOf(
					cookie("uconfig", "planted-value"),
					cookie("nw", "1"),
				),
				host = "e-hentai.org",
			),
		)
	}

	@Test
	fun `explicit e-hentai login header is preserved`() {
		val result = mergeCookieHeaders(
			existingHeader = "nw=1; ipb_member_id=12345; ipb_pass_hash=hash",
			webViewCookies = listOf(cookie("uconfig", "planted-value")),
			host = "e-hentai.org",
		)

		assertEquals("nw=1; ipb_member_id=12345; ipb_pass_hash=hash", result)
	}

	@Test
	fun `blocking cookies already in exhentai header are stripped`() {
		val result = mergeCookieHeaders(
			existingHeader = "igneous=mystery; yay=louder; nw=1",
			webViewCookies = listOf(
				cookie("igneous", "mystery"),
				cookie("yay", "louder"),
				cookie("nw", "1"),
			),
			host = "exhentai.org",
		)

		assertEquals("nw=1", result)
	}

	private fun cookie(name: String, value: String): Cookie = Cookie.Builder()
		.name(name)
		.value(value)
		.domain("example.org")
		.build()
}
