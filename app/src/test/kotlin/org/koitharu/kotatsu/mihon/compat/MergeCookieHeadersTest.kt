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

	private fun cookie(name: String, value: String): Cookie = Cookie.Builder()
		.name(name)
		.value(value)
		.domain("example.org")
		.build()
}
