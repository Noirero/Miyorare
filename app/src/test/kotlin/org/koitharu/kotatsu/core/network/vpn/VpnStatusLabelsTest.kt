package org.koitharu.kotatsu.core.network.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.R
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class VpnStatusLabelsTest {
	@Test
	fun indicatorsHaveDistinctNamesAndShapesWithoutUsingColor() {
		val indicators = listOf(
			VpnStatus.Off, VpnStatus.AwaitingDecision, VpnStatus.Testing, VpnStatus.WaitingPermission, VpnStatus.Connecting,
			VpnStatus.Reconnecting(1), VpnStatus.Connected, VpnStatus.Failed(VpnFailure.UNKNOWN),
		).map { it.indicator() }
		assertEquals(indicators.size, indicators.map { it.icon }.distinct().size)
		assertEquals(indicators.size, indicators.map { it.label }.distinct().size)
		assertEquals(R.string.miyorare_vpn_connected, VpnStatus.Connected.indicator().label)
		assertEquals(R.string.miyorare_vpn_failed, VpnStatus.Failed(VpnFailure.DNS_FAILED).indicator().label)
	}

	@Test
	fun testHistoryDistinguishesUnknownFromEveryConfirmedFailureAndSuccess() {
		val failures = VpnFailure.entries.map { VpnLastTest(1, it).resultLabel() }
		assertEquals(VpnFailure.entries.size, failures.distinct().size)
		assertEquals(R.string.miyorare_vpn_unknown, VpnLastTest(1, VpnFailure.UNKNOWN).resultLabel())
		assertTrue(VpnLastTest(1, null).resultLabel() !in failures)
	}

	@Test
	fun bothLanguagesOfferMatchingActionsAndDistinctStatusText() {
		val english = labels("values")
		val indonesian = labels("values-in")
		assertEquals(english.keys, indonesian.keys)
		assertEquals("Test configuration", english.getValue("test"))
		assertEquals("Uji config", indonesian.getValue("test"))
		for (labels in listOf(english, indonesian)) {
			val status = listOf("off", "awaiting", "permission", "connecting", "connected", "testing", "reconnecting", "failed")
			assertEquals(status.size, status.map { labels.getValue(it) }.distinct().size)
			for (name in listOf("retry", "choose", "turn_off", "open", "paused", "test_confirm")) {
				assertTrue(labels.getValue(name).isNotBlank())
			}
			val history = labels.getValue("last_test").format("12:34", labels.getValue("unknown"))
			assertTrue(history.contains("12:34") && history.contains(labels.getValue("unknown")))
		}
	}

	private fun labels(folder: String): Map<String, String> {
		val file = File("src/main/res/$folder/miyorare_vpn.xml")
		val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
		return (0 until nodes.length).associate {
			val element = nodes.item(it) as Element
			element.getAttribute("name").removePrefix("miyorare_vpn_") to element.textContent
		}
	}
}
