package org.koitharu.kotatsu.settings

import android.app.Dialog
import android.content.ContentResolver
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.network.vpn.VpnConfig
import org.koitharu.kotatsu.core.network.vpn.VpnController
import org.koitharu.kotatsu.core.network.vpn.VpnFailure
import org.koitharu.kotatsu.core.network.vpn.VpnLastTest
import org.koitharu.kotatsu.core.network.vpn.VpnNetwork
import org.koitharu.kotatsu.core.network.vpn.VpnStatus
import org.koitharu.kotatsu.core.network.vpn.indicator
import org.koitharu.kotatsu.core.network.vpn.resultLabel
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import org.koitharu.kotatsu.settings.compose.NavigationSettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.SwitchSettingsItem
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class VpnSettingsFragment : BaseComposeSettingsFragment(R.string.miyorare_vpn_name) {
	private val controller by lazy { VpnController.get(requireContext()) }
	private var requestToken: UUID? = null
	private var importCountry: String? = null
	private var dialog: Dialog? = null

	private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
		val token = requestToken ?: return@registerForActivityResult
		requestToken = null
		controller.permission(token, it.resultCode)
	}

	private val document = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
		val country = importCountry ?: return@registerForActivityResult
		importCountry = null
		if (uri == null) return@registerForActivityResult
		val resolver = requireContext().applicationContext.contentResolver
		controller.add(country) {
			require(uri.scheme == ContentResolver.SCHEME_CONTENT)
			checkNotNull(resolver.openInputStream(uri)).use(VpnConfig::read)
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		requestToken = savedInstanceState?.getString("permission")?.let(UUID::fromString)
		importCountry = savedInstanceState?.getString("country")
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		outState.putString("permission", requestToken?.toString())
		outState.putString("country", importCountry)
	}

	override fun onDestroyView() {
		dialog?.dismiss()
		dialog = null
		super.onDestroyView()
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) =
		ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent { MiyorareSettingsTheme("storage") { Screen() } }
		}

	private fun confirm(message: Int, action: Int, yes: () -> Unit) {
		dialog = MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.miyorare_vpn_name).setMessage(message)
			.setNegativeButton(R.string.miyorare_vpn_cancel, null)
			.setPositiveButton(action) { _, _ -> yes() }.show()
	}

	private fun request(id: UUID, test: Boolean = false) {
		controller.request(id, test) { intent, token ->
			requestToken = token
			permission.launch(intent)
		}
	}

	private fun pickCountry(paste: Boolean) {
		val locale = resources.configuration.locales[0]
		val countries = Locale.getISOCountries().map { it to countryName(it, locale) }.sortedBy { it.second }
		dialog = MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.miyorare_vpn_country)
			.setItems(countries.map { it.second }.toTypedArray()) { _, index ->
				val country = countries[index].first
				if (paste) pasteConfig(country) else {
					importCountry = country
					document.launch("*/*")
				}
			}.setNegativeButton(R.string.miyorare_vpn_cancel, null).show()
	}

	private fun pasteConfig(country: String) {
		val field = EditText(requireContext()).apply {
			isSaveEnabled = false
			importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
				InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
			imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
			minLines = 4
			maxLines = 8
			filters = arrayOf(InputFilter.LengthFilter(VpnConfig.LIMIT + 1))
			hint = getString(R.string.miyorare_vpn_paste)
		}
		dialog = MaterialAlertDialogBuilder(requireContext())
			.setTitle(countryName(country, resources.configuration.locales[0]))
			.setView(field)
			.setNegativeButton(R.string.miyorare_vpn_cancel, null)
			.setPositiveButton(R.string.miyorare_vpn_confirm) { _, _ ->
				val bytes = field.text.toString().encodeToByteArray()
				field.text.clear()
				controller.add(country) { bytes }
			}.setOnDismissListener { field.text.clear() }
			.create().also {
				it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
				it.show()
			}
	}

	@Composable
	private fun Screen() {
		val catalog by controller.catalog.collectAsState()
		val actual by VpnNetwork.gate.status.collectAsState()
		val active by controller.active.collectAsState()
		val testing by controller.testId.collectAsState()
		val saving by controller.saving.collectAsState()
		val notice by controller.notice.collectAsState()
		val status by VpnController.display.collectAsState(initial = VpnController.displayNow)
		val indicator = status.indicator()
		val locale = LocalConfiguration.current.locales[0]
		val selected = catalog.selected
		val busy = saving || testing != null || actual == VpnStatus.WaitingPermission ||
			actual == VpnStatus.Connecting || actual is VpnStatus.Reconnecting
		val current = catalog.profiles.find { it.id == (active ?: selected) }
		val failed = (status as? VpnStatus.Failed)?.reason
		SettingsScaffold {
			item {
				SettingsGroup {
					item { pos ->
						SwitchSettingsItem(
							title = stringResource(R.string.miyorare_vpn_name),
							subtitle = stringResource(indicator.label),
							icon = indicator.icon, shape = pos.shape,
							checked = actual != VpnStatus.Off,
							enabled = actual != VpnStatus.Off || (selected != null && !busy),
							onCheckedChange = { on ->
								if (!on) controller.off()
								else if (selected != null) confirm(R.string.miyorare_vpn_warning, R.string.miyorare_vpn_continue) {
									request(selected)
								}
							},
						)
					}
				}
			}
			if (current != null) item {
				Info(countryName(current.country, locale) + " · " + current.id.toString().take(6))
			}
			val retry = status as? VpnStatus.Reconnecting
			if (retry != null) item {
				Info(stringResource(R.string.miyorare_vpn_attempt, retry.attempt))
			}
			if (failed != null || status == VpnStatus.AwaitingDecision) item {
				Column {
					if (failed != null) Info(stringResource(VpnLastTest(0L, failed).resultLabel()), true)
					Info(stringResource(R.string.miyorare_vpn_paused))
					Row {
						if (current != null) TextButton(enabled = !busy, onClick = { request(current.id) }) {
							Text(stringResource(if (failed == VpnFailure.LEGACY_PACK) R.string.miyorare_vpn_continue else R.string.miyorare_vpn_retry))
						}
						TextButton(onClick = controller::off) { Text(stringResource(R.string.miyorare_vpn_turn_off)) }
					}
					TextButton(enabled = !busy, onClick = {
						dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.miyorare_vpn_choose)
							.setItems(catalog.profiles.map { countryName(it.country, locale) + " · " + it.id.toString().take(6) }
								.toTypedArray()) { _, i -> request(catalog.profiles[i].id) }
							.setNegativeButton(R.string.miyorare_vpn_cancel, null).show()
					}) { Text(stringResource(R.string.miyorare_vpn_choose)) }
				}
			}
			item {
				Info(stringResource(R.string.miyorare_vpn_intro))
				Info(stringResource(R.string.miyorare_vpn_limits))
				if (actual != VpnStatus.Off) Info(stringResource(R.string.miyorare_vpn_proxy))
				notice?.let { Info(stringResource(it), true) }
			}
			if (catalog.profiles.isEmpty()) item { Info(stringResource(R.string.miyorare_vpn_empty)) }
			for (profile in catalog.profiles) item {
				val id = profile.id
				val label = countryName(profile.country, locale) + " · " + id.toString().take(6)
				SettingsGroup {
					item { pos ->
						NavigationSettingsItem(
							title = label, shape = pos.shape, enabled = !busy,
							subtitle = stringResource(if (id == selected) R.string.miyorare_vpn_selected else R.string.miyorare_vpn_select),
							onClick = {
								if (actual == VpnStatus.Off) controller.select(id)
								else if (active != id || actual != VpnStatus.Connected) {
									confirm(R.string.miyorare_vpn_switch, R.string.miyorare_vpn_continue) { request(id) }
								}
							},
						)
					}
				}
				profile.lastTest?.let {
					val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(it.finishedAtMillis))
					Info(stringResource(R.string.miyorare_vpn_last_test, time, stringResource(it.resultLabel())), it.failure != null)
				}
				Row(Modifier.fillMaxWidth()) {
					TextButton(enabled = !busy, onClick = {
						confirm(R.string.miyorare_vpn_test_confirm, R.string.miyorare_vpn_test_now) { request(id, true) }
					}) { Text(stringResource(R.string.miyorare_vpn_test)) }
					TextButton(enabled = !busy, onClick = {
						confirm(R.string.miyorare_vpn_confirm_delete, R.string.miyorare_vpn_remove) { controller.delete(id) }
					}) { Text(stringResource(R.string.miyorare_vpn_remove)) }
				}
			}
			item {
				SettingsGroup(title = stringResource(R.string.miyorare_vpn_add)) {
					item { pos -> NavigationSettingsItem(stringResource(R.string.miyorare_vpn_import), { pickCountry(false) },
						shape = pos.shape, enabled = !busy) }
					item { pos -> NavigationSettingsItem(stringResource(R.string.miyorare_vpn_paste), { pickCountry(true) },
						shape = pos.shape, enabled = !busy) }
					item { pos -> NavigationSettingsItem(stringResource(R.string.miyorare_vpn_guide), {
						dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.miyorare_vpn_guide)
							.setMessage(R.string.miyorare_vpn_steps).setPositiveButton(R.string.miyorare_vpn_confirm, null).show()
					}, icon = R.drawable.ic_info_outline, shape = pos.shape) }
				}
				Info(stringResource(R.string.miyorare_vpn_storage))
			}
		}
	}

	@Composable
	private fun Info(message: String, error: Boolean = false) {
		Text(message, style = MaterialTheme.typography.bodyMedium,
			color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
			modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
	}

	private fun countryName(code: String, locale: Locale) = Locale("", code).getDisplayCountry(locale)
}
