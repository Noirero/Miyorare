package org.koitharu.kotatsu.core.network.vpn.lab

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.network.vpn.VpnCatalog
import org.koitharu.kotatsu.core.network.vpn.VpnFailure
import org.koitharu.kotatsu.core.network.vpn.VpnLastTest
import org.koitharu.kotatsu.core.network.vpn.VpnProfile
import org.koitharu.kotatsu.core.network.vpn.VpnStatus
import org.koitharu.kotatsu.core.network.vpn.indicator
import org.koitharu.kotatsu.settings.VpnSettingsContent
import java.util.Locale
import java.util.UUID

// Use layout positions even below the viewport. Clipped bounds hide collisions until scrolled.
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.assertVpnLayoutSeparated() {
	val insidePage = hasAnyAncestor(hasScrollAction())
	val text = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
	val labels = onAllNodes(insidePage and text, useUnmergedTree = true).fetchSemanticsNodes()
	val actions = onAllNodes(insidePage and hasClickAction()).fetchSemanticsNodes()
	check(labels.size >= 10 && actions.size >= 3)
	runOnIdle {
		for (nodes in listOf(labels, actions.filterNot { it.config.contains(SemanticsProperties.ToggleableState) })) {
			val bounds = nodes.map { Rect(it.positionInRoot, it.size.toSize()) }
			for ((i, area) in bounds.withIndex()) {
				check(!area.isEmpty)
				for (j in 0 until i) {
					check(!area.overlaps(bounds[j])) { "VPN layout collision: $area and ${bounds[j]}" }
				}
			}
		}
	}
}

/** Synthetic presentation only. Never inject Connected into the real gate or start a VPN. */
@OptIn(ExperimentalTestApi::class)
internal fun verifyVpnLayout(context: Context) {
	val japan = VpnProfile(UUID(1L, 1L), "JP", VpnLastTest(1700000000000L, VpnFailure.HANDSHAKE_FAILED))
	val other = VpnProfile(UUID(0x1234560000000000L, 2L), "DE", VpnLastTest(1700100000000L, null))
	for (language in listOf("id", "en")) {
		val config = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
		val res = context.createConfigurationContext(config).resources
		runComposeUiTest {
			val profiles = mutableStateOf(VpnCatalog())
			val state = mutableStateOf<VpnStatus>(VpnStatus.Off)
			val events = mutableListOf<String>()
			setContent {
				CompositionLocalProvider(
					LocalDensity provides Density(LocalDensity.current.density, 2f),
					LocalConfiguration provides config,
					LocalResources provides res,
				) {
					MaterialTheme(colorScheme = if (language == "id") lightColorScheme() else darkColorScheme()) {
						Box(Modifier.width(320.dp)) {
							VpnSettingsContent(
								catalog = profiles.value, status = state.value, switchedOn = state.value != VpnStatus.Off,
								busy = false, notice = null, current = profiles.value.selected,
								onToggle = { events += "toggle:$it" }, onRetry = { events += "retry:$it" },
								onChoose = { events += "choose" }, onSelect = { events += "select:$it" },
								onTest = { events += "test:$it" }, onDelete = { events += "delete:$it" },
								onAdd = { events += "add:$it" }, onGuide = { events += "guide" },
							)
						}
					}
				}
			}
			fun text(id: Int) = onNodeWithText(res.getString(id), useUnmergedTree = true)
			fun tap(id: Int, index: Int = 0) {
				onAllNodes(hasText(res.getString(id)) and hasClickAction())[index]
					.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
			}
			text(R.string.miyorare_vpn_off).assertExists()
			text(R.string.miyorare_vpn_empty).assertExists()
			assertVpnLayoutSeparated()
			tap(R.string.miyorare_vpn_import)
			tap(R.string.miyorare_vpn_paste)
			tap(R.string.miyorare_vpn_guide)
			text(R.string.miyorare_vpn_storage).performScrollTo().assertIsDisplayed()
			runOnIdle {
				profiles.value = VpnCatalog(listOf(japan), japan.id)
				state.value = VpnStatus.Connected
			}
			text(state.value.indicator().label).assertExists()
			text(R.string.miyorare_vpn_selected).assertExists()
			val country = Locale("", "JP").getDisplayCountry(config.locales[0])
			onNodeWithContentDescription(res.getString(R.string.miyorare_vpn_test) + ", " + country).assertExists()
			onNodeWithText(japan.id.toString().take(6), substring = true).assertDoesNotExist()
			onNodeWithText(res.getString(R.string.miyorare_vpn_handshake), substring = true)
				.performScrollTo().assertIsDisplayed()
			assertVpnLayoutSeparated()
			onNode(isToggleable()).performScrollTo().assertIsDisplayed().assertHasClickAction().performClick()
			tap(R.string.miyorare_vpn_test)
			tap(R.string.miyorare_vpn_remove)
			runOnIdle {
				profiles.value = VpnCatalog(listOf(other, japan, other.copy(id = UUID(0x6543210000000000L, 3L), lastTest = null)), japan.id)
				state.value = VpnStatus.Failed(VpnFailure.DNS_FAILED)
			}
			text(R.string.miyorare_vpn_dns).assertExists()
			text(R.string.miyorare_vpn_never_tested).assertExists()
			for (id in listOf("123456", "654321")) {
				onNodeWithText(res.getString(R.string.miyorare_vpn_config_id, id), useUnmergedTree = true).assertExists()
			}
			onNodeWithText(res.getString(R.string.miyorare_vpn_test_passed), substring = true).assertExists()
			assertVpnLayoutSeparated()
			tap(R.string.miyorare_vpn_retry)
			tap(R.string.miyorare_vpn_choose)
			tap(R.string.miyorare_vpn_turn_off)
			tap(R.string.miyorare_vpn_select)
			tap(R.string.miyorare_vpn_test, 1)
			tap(R.string.miyorare_vpn_remove, 1)
			runOnIdle {
				check(events == listOf(
					"add:false", "add:true", "guide", "toggle:false", "test:${japan.id}", "delete:${japan.id}",
					"retry:${japan.id}", "choose", "toggle:false", "select:${other.id}", "test:${other.id}", "delete:${other.id}",
				))
			}
		}
	}
	evidence("VPN settings layout: Indonesian/light and English/dark, 320dp at 2x font, 0/1/3 profiles, bounds and actions")
}
