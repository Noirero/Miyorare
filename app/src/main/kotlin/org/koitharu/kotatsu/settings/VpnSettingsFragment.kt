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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.network.vpn.VpnCatalog
import org.koitharu.kotatsu.core.network.vpn.VpnConfig
import org.koitharu.kotatsu.core.network.vpn.VpnController
import org.koitharu.kotatsu.core.network.vpn.VpnFailure
import org.koitharu.kotatsu.core.network.vpn.VpnLastTest
import org.koitharu.kotatsu.core.network.vpn.VpnNetwork
import org.koitharu.kotatsu.core.network.vpn.VpnProfile
import org.koitharu.kotatsu.core.network.vpn.VpnStatus
import org.koitharu.kotatsu.core.network.vpn.indicator
import org.koitharu.kotatsu.core.network.vpn.resultLabel
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import org.koitharu.kotatsu.settings.compose.NavigationSettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsItem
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
		val selected = catalog.selected
		VpnSettingsContent(
			catalog = catalog, status = status, switchedOn = actual != VpnStatus.Off,
			busy = saving || testing != null || actual == VpnStatus.WaitingPermission ||
				actual == VpnStatus.Connecting || actual is VpnStatus.Reconnecting,
			notice = notice, current = active ?: selected,
			onToggle = { on ->
				if (!on) controller.off()
				else if (selected != null) confirm(R.string.miyorare_vpn_warning, R.string.miyorare_vpn_continue) {
					request(selected)
				}
			},
			onRetry = { request(it) },
			onChoose = {
				val locale = resources.configuration.locales[0]
				val available = catalog
				val labels = available.profiles.map {
					val country = countryName(it.country, locale)
					if (available.needsId(it)) "$country · " + getString(R.string.miyorare_vpn_config_id, it.shortId)
					else country
				}
				dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.miyorare_vpn_choose)
					.setItems(labels.toTypedArray()) { _, i -> request(available.profiles[i].id) }
					.setNegativeButton(R.string.miyorare_vpn_cancel, null).show()
			},
			onSelect = { id ->
				if (actual == VpnStatus.Off) controller.select(id)
				else if (active != id || actual != VpnStatus.Connected) {
					confirm(R.string.miyorare_vpn_switch, R.string.miyorare_vpn_continue) { request(id) }
				}
			},
			onTest = { id ->
				confirm(R.string.miyorare_vpn_test_confirm, R.string.miyorare_vpn_test_now) { request(id, true) }
			},
			onDelete = { id ->
				confirm(R.string.miyorare_vpn_confirm_delete, R.string.miyorare_vpn_remove) { controller.delete(id) }
			},
			onAdd = ::pickCountry,
			onGuide = {
				dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.miyorare_vpn_guide)
					.setMessage(R.string.miyorare_vpn_steps).setPositiveButton(R.string.miyorare_vpn_confirm, null).show()
			},
		)
	}
}

private fun countryName(code: String, locale: Locale) = Locale("", code).getDisplayCountry(locale)

private val VpnProfile.shortId get() = id.toString().take(6)

private fun VpnCatalog.needsId(profile: VpnProfile) =
	profiles.any { it.id != profile.id && it.country == profile.country }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VpnSettingsContent(
	catalog: VpnCatalog,
	status: VpnStatus,
	switchedOn: Boolean,
	busy: Boolean,
	notice: Int?,
	current: UUID?,
	onToggle: (Boolean) -> Unit,
	onRetry: (UUID) -> Unit,
	onChoose: () -> Unit,
	onSelect: (UUID) -> Unit,
	onTest: (UUID) -> Unit,
	onDelete: (UUID) -> Unit,
	onAdd: (Boolean) -> Unit,
	onGuide: () -> Unit,
) {
	val indicator = status.indicator()
	val selected = catalog.profiles.find { it.id == catalog.selected }
	val others = catalog.profiles.filterNot { it.id == catalog.selected }
	val target = catalog.profiles.find { it.id == current }
	val failed = (status as? VpnStatus.Failed)?.reason
	// SettingsScaffold places each item in a Box. Give every item one vertically measured root.
	SettingsScaffold(Modifier.navigationBarsPadding()) {
		item {
			Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				SettingsGroup {
					item { pos ->
						SwitchSettingsItem(
							title = stringResource(R.string.miyorare_vpn_name),
							subtitle = stringResource(indicator.label),
							icon = indicator.icon, shape = pos.shape,
							checked = switchedOn,
							enabled = switchedOn || (selected != null && !busy),
							onCheckedChange = onToggle,
						)
					}
				}
				if (target != null && target != selected) {
					Info(stringResource(R.string.miyorare_vpn_target, profileLabel(target, catalog.needsId(target))))
				}
				if (status is VpnStatus.Reconnecting) Info(stringResource(R.string.miyorare_vpn_attempt, status.attempt))
				if (failed != null || status == VpnStatus.AwaitingDecision) {
					if (failed != null) Info(stringResource(VpnLastTest(0L, failed).resultLabel()), error = true)
					Info(stringResource(R.string.miyorare_vpn_paused))
					FlowRow {
						if (target != null) TextButton(enabled = !busy, onClick = { onRetry(target.id) }) {
							val retry = if (failed == VpnFailure.LEGACY_PACK) R.string.miyorare_vpn_continue
							else R.string.miyorare_vpn_retry
							Text(stringResource(retry))
						}
						TextButton(enabled = !busy, onClick = onChoose) { Text(stringResource(R.string.miyorare_vpn_choose)) }
						TextButton(onClick = { onToggle(false) }) { Text(stringResource(R.string.miyorare_vpn_turn_off)) }
					}
				}
				notice?.let { Info(stringResource(it), error = true) }
				if (catalog.profiles.isEmpty()) Info(stringResource(R.string.miyorare_vpn_empty))
			}
		}
		if (selected != null) item {
			SettingsGroup(Modifier.padding(top = 12.dp)) {
				item { pos ->
					ProfileCard(selected, catalog.needsId(selected), true, busy, pos.shape, onSelect, onTest, onDelete)
				}
			}
		}
		if (others.isNotEmpty()) item {
			SettingsGroup(title = stringResource(R.string.miyorare_vpn_other)) {
				for (profile in others) item { pos ->
					ProfileCard(profile, catalog.needsId(profile), false, busy, pos.shape, onSelect, onTest, onDelete)
				}
			}
		}
		item {
			SettingsGroup(title = stringResource(R.string.miyorare_vpn_add)) {
				item { pos -> NavigationSettingsItem(stringResource(R.string.miyorare_vpn_import), { onAdd(false) },
					shape = pos.shape, enabled = !busy) }
				item { pos -> NavigationSettingsItem(stringResource(R.string.miyorare_vpn_paste), { onAdd(true) },
					shape = pos.shape, enabled = !busy) }
			}
		}
		item {
			SettingsGroup(Modifier.padding(top = 12.dp)) {
				item { pos -> NavigationSettingsItem(stringResource(R.string.miyorare_vpn_guide), onGuide,
					icon = R.drawable.ic_info_outline, shape = pos.shape) }
			}
		}
		item {
			SettingsGroup(title = stringResource(R.string.miyorare_vpn_notes)) {
				item { pos ->
					SettingsItem(title = stringResource(R.string.miyorare_vpn_notes), shape = pos.shape, contentOverride = {
						Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
							Text(stringResource(R.string.miyorare_vpn_intro), style = MaterialTheme.typography.bodyMedium)
							Text(stringResource(R.string.miyorare_vpn_limits), style = MaterialTheme.typography.bodyMedium)
							if (switchedOn) Text(stringResource(R.string.miyorare_vpn_proxy), style = MaterialTheme.typography.bodyMedium)
							Text(stringResource(R.string.miyorare_vpn_country_note), style = MaterialTheme.typography.bodyMedium)
							Text(stringResource(R.string.miyorare_vpn_storage), style = MaterialTheme.typography.bodyMedium)
						}
					})
				}
			}
		}
	}
}

@Composable
private fun profileLabel(profile: VpnProfile, showId: Boolean): String {
	val country = countryName(profile.country, LocalConfiguration.current.locales[0])
	return if (showId) "$country · " + stringResource(R.string.miyorare_vpn_config_id, profile.shortId) else country
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCard(
	profile: VpnProfile,
	showId: Boolean,
	selected: Boolean,
	busy: Boolean,
	shape: Shape,
	onSelect: (UUID) -> Unit,
	onTest: (UUID) -> Unit,
	onDelete: (UUID) -> Unit,
) {
	val locale = LocalConfiguration.current.locales[0]
	val country = countryName(profile.country, locale)
	val label = profileLabel(profile, showId)
	val test = stringResource(R.string.miyorare_vpn_test)
	val remove = stringResource(R.string.miyorare_vpn_remove)
	SettingsItem(title = country, shape = shape, contentOverride = {
		Column(Modifier.fillMaxWidth()) {
			Column(
				Modifier.fillMaxWidth().heightIn(min = 48.dp)
					.clickable(enabled = !busy, role = Role.Button) { onSelect(profile.id) },
				verticalArrangement = Arrangement.Center,
			) {
				Text(country, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
				if (showId) Text(stringResource(R.string.miyorare_vpn_config_id, profile.shortId),
					style = MaterialTheme.typography.bodySmall)
				Text(stringResource(if (selected) R.string.miyorare_vpn_selected else R.string.miyorare_vpn_select),
					style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
			}
			FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				TextButton(enabled = !busy, onClick = { onTest(profile.id) },
					modifier = Modifier.semantics { contentDescription = "$test, $label" }) { Text(test) }
				TextButton(enabled = !busy, onClick = { onDelete(profile.id) },
					modifier = Modifier.semantics { contentDescription = "$remove, $label" }) { Text(remove) }
			}
			HorizontalDivider()
			val history = profile.lastTest?.let {
				val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale)
					.format(Date(it.finishedAtMillis))
				stringResource(R.string.miyorare_vpn_last_test, time, stringResource(it.resultLabel()))
			} ?: stringResource(R.string.miyorare_vpn_never_tested)
			Text(history, modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
				style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
		}
	})
}

@Composable
private fun Info(message: String, error: Boolean = false) {
	Text(message, style = MaterialTheme.typography.bodyMedium,
		color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
		modifier = Modifier.padding(horizontal = 16.dp))
}
