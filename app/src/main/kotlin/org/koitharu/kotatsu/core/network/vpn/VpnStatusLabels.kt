package org.koitharu.kotatsu.core.network.vpn

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import org.koitharu.kotatsu.R

/** Use the same text for the visible status and its accessible name. No profile or IP here. */
internal data class VpnIndicator(@DrawableRes val icon: Int, @StringRes val label: Int)

internal fun VpnStatus.indicator(): VpnIndicator = when (this) {
	VpnStatus.Off -> VpnIndicator(R.drawable.ic_shield_off, R.string.miyorare_vpn_off)
	VpnStatus.AwaitingDecision -> VpnIndicator(R.drawable.ic_pause, R.string.miyorare_vpn_awaiting)
	VpnStatus.WaitingPermission -> VpnIndicator(R.drawable.ic_info_outline, R.string.miyorare_vpn_permission)
	VpnStatus.Connecting -> VpnIndicator(R.drawable.ic_timer, R.string.miyorare_vpn_connecting)
	VpnStatus.Testing -> VpnIndicator(R.drawable.ic_timer_run, R.string.miyorare_vpn_testing)
	VpnStatus.Connected -> VpnIndicator(R.drawable.ic_shield, R.string.miyorare_vpn_connected)
	is VpnStatus.Reconnecting -> VpnIndicator(R.drawable.ic_sync, R.string.miyorare_vpn_reconnecting)
	is VpnStatus.Failed -> VpnIndicator(R.drawable.ic_error_small, R.string.miyorare_vpn_failed)
}

@StringRes
internal fun VpnLastTest.resultLabel(): Int = when (failure) {
	null -> R.string.miyorare_vpn_test_passed
	VpnFailure.INVALID_CONFIG -> R.string.miyorare_vpn_invalid
	VpnFailure.PERMISSION_DENIED -> R.string.miyorare_vpn_denied
	VpnFailure.SERVER_NO_REPLY -> R.string.miyorare_vpn_unreachable
	VpnFailure.HANDSHAKE_FAILED -> R.string.miyorare_vpn_handshake
	VpnFailure.DNS_FAILED -> R.string.miyorare_vpn_dns
	VpnFailure.LEGACY_PACK -> R.string.miyorare_vpn_legacy
	VpnFailure.NOT_IDLE -> R.string.miyorare_vpn_not_idle
	VpnFailure.UNKNOWN -> R.string.miyorare_vpn_unknown
}
