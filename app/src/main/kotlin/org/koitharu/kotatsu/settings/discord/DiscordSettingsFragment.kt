package org.koitharu.kotatsu.settings.discord

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.fragment.app.viewModels
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.main.ui.nav.rememberAnyDrawablePainter
import org.koitharu.kotatsu.scrobbling.discord.DEFAULT_DISCORD_NAME
import org.koitharu.kotatsu.scrobbling.discord.DiscordActivity
import org.koitharu.kotatsu.scrobbling.discord.DiscordApps
import org.koitharu.kotatsu.scrobbling.discord.DiscordContentKind
import org.koitharu.kotatsu.scrobbling.discord.DiscordFailureCode
import org.koitharu.kotatsu.scrobbling.discord.DiscordFailureEntry
import org.koitharu.kotatsu.scrobbling.discord.DiscordMemberDisplay
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceFormatter
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceInput
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceOptions
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceProfile
import org.koitharu.kotatsu.scrobbling.discord.DiscordPrivateBehaviour
import org.koitharu.kotatsu.scrobbling.discord.DiscordTransportStatus
import org.koitharu.kotatsu.scrobbling.discord.discordPresenceLabels
import org.koitharu.kotatsu.settings.compose.ActionSettingsItem
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.InfoSettingsItem
import org.koitharu.kotatsu.settings.compose.ListSettingsItem
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsGroupScope
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.SwitchSettingsItem
import org.koitharu.kotatsu.settings.compose.rememberBooleanPref
import org.koitharu.kotatsu.settings.compose.rememberIntPref
import org.koitharu.kotatsu.settings.compose.rememberStringPref
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@AndroidEntryPoint
class DiscordSettingsFragment : BaseComposeSettingsFragment(R.string.discord) {

	private val viewModel by viewModels<DiscordSettingsViewModel>()

	override fun onResume() {
		super.onResume()
		viewModel.refreshStatus()
	}

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View = ComposeView(requireContext()).apply {
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		setContent {
			MiyorareSettingsTheme("services") {
				DiscordScreen(viewModel)
			}
		}
	}
}

@Composable
private fun DiscordScreen(viewModel: DiscordSettingsViewModel) {
	val status by viewModel.status.collectAsState()
	val apps by viewModel.apps.collectAsState()
	val failures by viewModel.failureHistory.collectAsState()
	val pausedUntil by viewModel.pausedUntilMillis.collectAsState()
	val isPaused = pausedUntil > System.currentTimeMillis()

	// Do not read or migrate a restored switch while startup cleanup is blocked.
	val rpc = if (viewModel.restorePending) null else rememberBooleanPref(AppSettings.KEY_DISCORD_RPC, false)
	val rpcEnabled = rpc?.value == true
	var skipNsfw by rememberBooleanPref(AppSettings.KEY_DISCORD_RPC_SKIP_NSFW, false)
	var activity by rememberStringPref(AppSettings.KEY_DISCORD_ACTIVITY, DiscordActivity.WATCHING.name)
	var memberDisplay by rememberStringPref(AppSettings.KEY_DISCORD_MEMBER_DISPLAY, DiscordMemberDisplay.TITLE.name)
	var profileName by rememberStringPref(
		AppSettings.KEY_DISCORD_PROFILE,
		DiscordPresenceProfile.FULL.name,
	)
	var privateBehaviourName by rememberStringPref(
		AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR,
		DiscordPrivateBehaviour.GENERIC.name,
	)
	var showTitle by rememberBooleanPref(AppSettings.KEY_DISCORD_SHOW_TITLE, true)
	var showChapter by rememberBooleanPref(AppSettings.KEY_DISCORD_SHOW_CHAPTER, true)
	var showPage by rememberBooleanPref(AppSettings.KEY_DISCORD_SHOW_PAGE, true)
	var showCover by rememberBooleanPref(AppSettings.KEY_DISCORD_SHOW_COVER, true)
	var showSource by rememberBooleanPref(AppSettings.KEY_DISCORD_SHOW_SOURCE, true)
	var showButton by rememberBooleanPref(AppSettings.KEY_DISCORD_SHOW_BUTTON, false)
	var scheduleEnabled by rememberBooleanPref(AppSettings.KEY_DISCORD_SCHEDULE_ENABLED, false)
	var scheduleStart by rememberIntPref(AppSettings.KEY_DISCORD_SCHEDULE_START, 9 * 60)
	var scheduleEnd by rememberIntPref(AppSettings.KEY_DISCORD_SCHEDULE_END, 22 * 60)
	var hiddenSources by rememberStringPref(AppSettings.KEY_DISCORD_HIDDEN_SOURCES, "")
	var hiddenCategories by rememberStringPref(AppSettings.KEY_DISCORD_HIDDEN_CATEGORIES, "")

	val profile = DiscordPresenceProfile.entries.firstOrNull { it.name == profileName }
		?: DiscordPresenceProfile.HIDDEN
	val privateBehaviour = DiscordPrivateBehaviour.entries
		.firstOrNull { it.name == privateBehaviourName } ?: DiscordPrivateBehaviour.EMPTY
	val options = DiscordPresenceOptions(
		activity = DiscordActivity.entries.firstOrNull { it.name == activity } ?: DiscordActivity.WATCHING,
		memberDisplay = DiscordMemberDisplay.entries.firstOrNull { it.name == memberDisplay } ?: DiscordMemberDisplay.TITLE,
		profile = profile,
		showTitle = showTitle,
		showChapter = showChapter,
		showPage = showPage,
		showCover = showCover,
		showSource = showSource,
		showButton = showButton,
		privateBehaviour = privateBehaviour,
	)

	var editingHiddenSources by remember { mutableStateOf(false) }
	var editingHiddenCategories by remember { mutableStateOf(false) }
	var editingScheduleStart by remember { mutableStateOf(false) }
	var editingScheduleEnd by remember { mutableStateOf(false) }
	var showingFailures by remember { mutableStateOf(false) }
	var tab by rememberSaveable { mutableStateOf(DiscordTab.APPEARANCE) }

	SettingsScaffold {
		item { DiscordRpcSwitch(rpcEnabled, viewModel.restorePending) { rpc?.value = it } }
		item {
			DiscordOverview(status, rpcEnabled, isPaused, options, viewModel::toggleQuickPause, viewModel::testConnection)
		}
		item { DiscordTabs(tab) { tab = it } }

		if (tab == DiscordTab.APPEARANCE) item {
			DiscordAppearance(
				options = options,
				onActivity = { activity = it },
				onMemberDisplay = { memberDisplay = it },
			)
		}

		if (tab == DiscordTab.APPEARANCE) item {
			SettingsGroup {
				item { pos ->
					ListSettingsItem(
						title = stringResource(R.string.discord_profile),
						entries = listOf(
							stringResource(R.string.discord_profile_full),
							stringResource(R.string.discord_profile_compact),
							stringResource(R.string.discord_profile_hidden),
							stringResource(R.string.discord_profile_custom),
						),
						entryValues = DiscordPresenceProfile.entries.map { it.name },
						selectedValue = profile.name,
						onValueChange = { profileName = it },
						icon = R.drawable.ic_eye,
						shape = pos.shape,
					)
				}
				if (profile == DiscordPresenceProfile.CUSTOM) {
					item { pos ->
						SwitchSettingsItem(
							title = stringResource(R.string.discord_show_title),
							checked = showTitle,
							onCheckedChange = { showTitle = it },
							shape = pos.shape,
						)
					}
					item { pos ->
						SwitchSettingsItem(
							title = stringResource(R.string.discord_show_chapter),
							checked = showChapter,
							onCheckedChange = { showChapter = it },
							shape = pos.shape,
						)
					}
					item { pos ->
						SwitchSettingsItem(
							title = stringResource(R.string.discord_show_page),
							checked = showPage,
							onCheckedChange = { showPage = it },
							shape = pos.shape,
						)
					}
					item { pos ->
						SwitchSettingsItem(
							title = stringResource(R.string.discord_show_cover),
							subtitle = stringResource(R.string.discord_show_cover_summary),
							checked = showCover,
							onCheckedChange = { showCover = it },
							shape = pos.shape,
						)
					}
					item { pos ->
						SwitchSettingsItem(
							title = stringResource(R.string.discord_show_source),
							subtitle = stringResource(R.string.discord_source_summary),
							checked = showSource,
							onCheckedChange = { showSource = it },
							shape = pos.shape,
						)
					}
				}
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.discord_show_button),
						subtitle = stringResource(R.string.discord_show_button_summary),
						checked = showButton,
						onCheckedChange = { showButton = it },
						shape = pos.shape,
					)
				}
			}
		}
		if (tab == DiscordTab.PRIVACY) item {
			SettingsGroup {
				item { pos ->
					ListSettingsItem(
						title = stringResource(R.string.discord_private_behaviour),
						entries = listOf(
							stringResource(R.string.discord_private_generic),
							stringResource(R.string.discord_private_empty),
						),
						entryValues = DiscordPrivateBehaviour.entries.map { it.name },
						selectedValue = privateBehaviour.name,
						onValueChange = { privateBehaviourName = it },
						icon = R.drawable.ic_eye_off,
						shape = pos.shape,
					)
				}
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.disable_nsfw),
						subtitle = stringResource(R.string.rpc_skip_nsfw_summary),
						checked = skipNsfw,
						onCheckedChange = { skipNsfw = it },
						icon = R.drawable.ic_nsfw,
						shape = pos.shape,
					)
				}
				item { pos ->
					ActionSettingsItem(
						title = stringResource(R.string.discord_hidden_sources),
						subtitle = hiddenListSummary(hiddenSources),
						icon = R.drawable.ic_manga_source,
						shape = pos.shape,
						onClick = { editingHiddenSources = true },
					)
				}
				item { pos ->
					ActionSettingsItem(
						title = stringResource(R.string.discord_hidden_categories),
						subtitle = hiddenListSummary(hiddenCategories),
						icon = R.drawable.ic_bookmark,
						shape = pos.shape,
						onClick = { editingHiddenCategories = true },
					)
				}
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.discord_schedule),
						subtitle = stringResource(R.string.discord_schedule_summary),
						checked = scheduleEnabled,
						onCheckedChange = { scheduleEnabled = it },
						icon = R.drawable.ic_history,
						shape = pos.shape,
					)
				}
				if (scheduleEnabled) {
					item { pos ->
						ActionSettingsItem(
							title = stringResource(R.string.discord_schedule_start),
							subtitle = formatMinuteOfDay(scheduleStart),
							shape = pos.shape,
							onClick = { editingScheduleStart = true },
						)
					}
					item { pos ->
						ActionSettingsItem(
							title = stringResource(R.string.discord_schedule_end),
							subtitle = formatMinuteOfDay(scheduleEnd),
							shape = pos.shape,
							onClick = { editingScheduleEnd = true },
						)
					}
				}
			}
		}

		if (tab == DiscordTab.ADVANCED) item {
			SettingsGroup {
				discordConnectionRows(status, apps, viewModel::selectApp, viewModel::testConnection)
				item { pos ->
					ActionSettingsItem(
						title = stringResource(R.string.discord_failure_history),
						subtitle = if (failures.isEmpty()) {
							stringResource(R.string.discord_failure_history_empty)
						} else {
							stringResource(
								R.string.discord_failure_history_summary,
								failures.size,
							)
						},
						icon = R.drawable.ic_alert_outline,
						shape = pos.shape,
						onClick = { showingFailures = true },
					)
				}
			}
		}
		item { Spacer(Modifier.height(24.dp).fillMaxWidth()) }
	}

	if (editingHiddenSources) {
		HiddenListDialog(
			title = stringResource(R.string.discord_hidden_sources),
			initialValue = hiddenSources,
			onConfirm = { hiddenSources = it },
			onDismiss = { editingHiddenSources = false },
		)
	}
	if (editingHiddenCategories) {
		HiddenListDialog(
			title = stringResource(R.string.discord_hidden_categories),
			initialValue = hiddenCategories,
			onConfirm = { hiddenCategories = it },
			onDismiss = { editingHiddenCategories = false },
		)
	}
	if (editingScheduleStart) {
		TimeOfDayDialog(
			title = stringResource(R.string.discord_schedule_start),
			initialMinute = scheduleStart,
			onConfirm = { scheduleStart = it },
			onDismiss = { editingScheduleStart = false },
		)
	}
	if (editingScheduleEnd) {
		TimeOfDayDialog(
			title = stringResource(R.string.discord_schedule_end),
			initialMinute = scheduleEnd,
			onConfirm = { scheduleEnd = it },
			onDismiss = { editingScheduleEnd = false },
		)
	}
	if (showingFailures) {
		FailureHistoryDialog(
			failures = failures,
			onClear = viewModel::clearFailureHistory,
			onDismiss = { showingFailures = false },
		)
	}
}

internal enum class DiscordTab(val label: Int) {
	APPEARANCE(R.string.discord_appearance), PRIVACY(R.string.discord_privacy), ADVANCED(R.string.discord_advanced),
}

@Composable
internal fun DiscordTabs(tab: DiscordTab, select: (DiscordTab) -> Unit) {
	val colors = MaterialTheme.colorScheme
	Row(
		Modifier.fillMaxWidth().padding(vertical = 8.dp).selectableGroup()
			.background(colors.surfaceContainer, RoundedCornerShape(20.dp)).padding(4.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		DiscordTab.entries.forEach { option ->
			val selected = tab == option
			Box(
				Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
					.background(if (selected) colors.primaryContainer else colors.surfaceContainer)
					.selectable(selected, role = Role.Tab) { select(option) }
					.heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 8.dp),
				contentAlignment = Alignment.Center,
			) {
				Text(
					stringResource(option.label),
					style = MaterialTheme.typography.labelLarge,
					textAlign = TextAlign.Center,
					color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
				)
			}
		}
	}
}

private val DiscordTransportStatus.busy get() = this == DiscordTransportStatus.CONNECTING ||
	this == DiscordTransportStatus.PUBLISHING || this == DiscordTransportStatus.CLEARING

private fun DiscordTransportStatus.message() = when (this) {
	DiscordTransportStatus.NOT_INSTALLED -> R.string.discord_status_not_installed
	DiscordTransportStatus.SELECT_APP -> R.string.discord_select_app
	DiscordTransportStatus.NOT_TRIED -> R.string.discord_status_not_tried
	DiscordTransportStatus.CONNECTING -> R.string.discord_status_connecting
	DiscordTransportStatus.TEST_PASSED -> R.string.discord_status_test_passed
	DiscordTransportStatus.READY -> R.string.discord_status_ready
	DiscordTransportStatus.WAITING_READER -> R.string.discord_status_waiting
	// Normal settings must not identify a reader's space, mode or content.
	DiscordTransportStatus.HIDDEN, DiscordTransportStatus.PRIVATE, DiscordTransportStatus.INCOGNITO,
	DiscordTransportStatus.PEEK, DiscordTransportStatus.CATEGORY, DiscordTransportStatus.SOURCE,
	DiscordTransportStatus.NSFW -> R.string.discord_status_hidden
	DiscordTransportStatus.HOURS -> R.string.discord_hidden_hours
	DiscordTransportStatus.CLEARING -> R.string.discord_clearing
	DiscordTransportStatus.CLEAR_FAILED -> R.string.discord_failure_clear
	DiscordTransportStatus.ENDED -> R.string.discord_status_ended
	DiscordTransportStatus.PUBLISHING -> R.string.discord_status_publishing
	DiscordTransportStatus.READY_TIMEOUT -> R.string.discord_ready_timeout
	DiscordTransportStatus.UPDATE_TIMEOUT -> R.string.discord_update_timeout
	DiscordTransportStatus.UPDATE_REJECTED -> R.string.discord_update_rejected
	DiscordTransportStatus.CONNECTED -> R.string.discord_status_connected
	DiscordTransportStatus.NOT_LOGGED_IN -> R.string.discord_status_not_logged_in
	DiscordTransportStatus.REJECTED -> R.string.discord_status_rejected
	DiscordTransportStatus.DISCONNECTED -> R.string.discord_status_disconnected
	DiscordTransportStatus.UPDATE_FAILED -> R.string.discord_failure_update
	DiscordTransportStatus.CLOSED -> R.string.discord_status_closed
}

@Composable
internal fun DiscordRpcSwitch(enabled: Boolean, restorePending: Boolean, onChange: (Boolean) -> Unit) {
	SettingsGroup {
		item { pos ->
			SwitchSettingsItem(
				title = stringResource(R.string.discord_rich_presence),
				subtitle = stringResource(if (restorePending) R.string.discord_restore_pending else R.string.discord_rpc_summary),
				checked = enabled && !restorePending,
				enabled = !restorePending,
				onCheckedChange = { if (!restorePending) onChange(it) },
				icon = R.drawable.ic_discord,
				shape = pos.shape,
			)
		}
	}
}

@Composable
internal fun DiscordOverview(
	status: DiscordTransportStatus,
	enabled: Boolean,
	paused: Boolean,
	options: DiscordPresenceOptions,
	togglePause: () -> Unit,
	test: () -> Unit,
) {
	val colors = MaterialTheme.colorScheme
	val connected = status == DiscordTransportStatus.CONNECTED || status == DiscordTransportStatus.READY
	val title = when {
		!enabled -> R.string.discord_off
		paused -> R.string.discord_paused
		connected -> R.string.discord_connected
		else -> R.string.discord_connection_status
	}
	val action = when {
		!enabled -> null
		paused -> R.string.discord_resume
		connected || status == DiscordTransportStatus.ENDED -> R.string.discord_quick_pause
		status.busy -> null
		else -> R.string.discord_test
	}
	val statusColor = when {
		!enabled -> colorResource(R.color.common_red)
		connected && !paused -> colorResource(R.color.common_green)
		paused -> colors.primary
		status.busy -> colors.primary
		else -> colorResource(R.color.common_red)
	}
	Column(Modifier.fillMaxWidth()) {
		Surface(
			modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
			shape = RoundedCornerShape(20.dp),
			color = lerp(colors.surfaceContainer, statusColor, 0.18f),
			contentColor = colors.onSurface,
		) {
			Row(
				Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Column(
					Modifier.weight(1f)
						.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
				) {
					Row(verticalAlignment = Alignment.CenterVertically) {
						Box(
							Modifier.size(12.dp).clip(CircleShape).background(statusColor),
						)
						Spacer(Modifier.size(8.dp))
						Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = statusColor)
					}
					val detail = when {
						status == DiscordTransportStatus.CLEAR_FAILED || status.busy -> status.message()
						!enabled -> R.string.discord_off_summary
						paused -> R.string.discord_paused_summary
						else -> status.message()
					}
					Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
				}
				if (action != null) {
					Surface(
						shape = RoundedCornerShape(14.dp),
						color = colors.primary,
						contentColor = colors.onPrimary,
					) {
						TextButton(
							modifier = Modifier.heightIn(min = 48.dp),
							onClick = if (action == R.string.discord_test) test else togglePause,
						) {
							Text(stringResource(action), color = colors.onPrimary)
						}
					}
				}
			}
		}
		DiscordPreview(options, enabled && !paused)
		if (enabled) {
			InfoSettingsItem(
				title = stringResource(R.string.discord_online_tip),
				subtitle = stringResource(R.string.discord_online_tip_body),
				icon = R.drawable.ic_info_outline,
				shape = RoundedCornerShape(20.dp),
			)
		}
	}
}

internal fun SettingsGroupScope.discordConnectionRows(
	status: DiscordTransportStatus,
	apps: DiscordApps,
	select: (String) -> Unit,
	test: () -> Unit,
) {
	if (apps.providers.isNotEmpty()) {
		item { pos ->
			val prompt = if (apps.selected == null) listOf(stringResource(R.string.discord_select_app)) else emptyList()
			ListSettingsItem(
				title = stringResource(R.string.discord_provider),
				entries = prompt + apps.labels,
				entryValues = if (prompt.isEmpty()) apps.packages else listOf("") + apps.packages,
				selectedValue = apps.selected.orEmpty(),
				onValueChange = { if (it.isNotEmpty()) select(it) },
				shape = pos.shape,
			)
		}
	} else {
		item { pos ->
			InfoSettingsItem(
				title = stringResource(R.string.discord_provider),
				subtitle = stringResource(status.message()),
				shape = pos.shape,
			)
		}
	}
	item { pos ->
		ActionSettingsItem(
			title = stringResource(R.string.discord_test),
			subtitle = stringResource(if (status == DiscordTransportStatus.NOT_TRIED) R.string.discord_test_summary else status.message()),
			shape = pos.shape,
			enabled = !status.busy,
			accentColor = MaterialTheme.colorScheme.primary,
			onClick = test,
		)
	}
}

private fun DiscordActivity.label() = when (this) {
	DiscordActivity.PLAYING -> R.string.discord_playing
	DiscordActivity.WATCHING -> R.string.discord_watching
	DiscordActivity.LISTENING -> R.string.discord_listening
	DiscordActivity.COMPETING -> R.string.discord_competing
}

@Composable
internal fun DiscordAppearance(
	options: DiscordPresenceOptions,
	onActivity: (String) -> Unit,
	onMemberDisplay: (String) -> Unit,
) {
	SettingsGroup {
		item { pos ->
			ListSettingsItem(
				title = stringResource(R.string.discord_activity),
				entries = DiscordActivity.entries.map { stringResource(it.label()) },
				entryValues = DiscordActivity.entries.map { it.name },
				selectedValue = options.activity.name,
				onValueChange = onActivity,
				shape = pos.shape,
			)
		}
		item { pos ->
			ListSettingsItem(
				title = stringResource(R.string.discord_member_display),
				entries = listOf(
					stringResource(R.string.discord_activity_name),
					stringResource(R.string.discord_member_title),
					stringResource(R.string.discord_member_chapter),
				),
				entryValues = DiscordMemberDisplay.entries.map { it.name },
				selectedValue = options.memberDisplay.name,
				onValueChange = onMemberDisplay,
				shape = pos.shape,
			)
		}
	}
}

@Composable
private fun DiscordPreview(options: DiscordPresenceOptions, enabled: Boolean) {
	val context = LocalContext.current
	val labels = remember(context) { context.discordPresenceLabels() }
	val sample = DiscordPresenceInput(
		title = stringResource(R.string.discord_preview_title),
		kind = DiscordContentKind.MANGA,
		chapterNumber = 12,
		chaptersTotal = 40,
		pageNumber = 7,
		pagesTotal = 20,
		sourceName = stringResource(R.string.discord_preview_source),
		sourceUrl = "https://example.com/title/sample",
		coverUrl = "https://example.com/cover.jpg",
	)
	val presence = DiscordPresenceFormatter.format(sample, options, labels)
	val activity = stringResource(presence.activity.label())
	val colors = MaterialTheme.colorScheme
	Surface(
		shape = RoundedCornerShape(16.dp),
		color = MaterialTheme.colorScheme.surfaceContainerHigh,
		contentColor = MaterialTheme.colorScheme.onSurface,
		modifier = Modifier
			.fillMaxWidth()
			.padding(bottom = 6.dp)
			.alpha(if (enabled) 1f else 0.65f),
	) {
		Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
			Text(stringResource(R.string.discord_preview), style = MaterialTheme.typography.labelLarge, color = colors.primary)
			Spacer(Modifier.height(8.dp))
			Row(verticalAlignment = Alignment.CenterVertically) {
				Box(Modifier.size(60.dp)) {
					if (presence.largeImageUrl != null) {
						Surface(shape = RoundedCornerShape(10.dp), color = colors.secondaryContainer) {
							Icon(
								rememberAnyDrawablePainter(R.drawable.ic_novel_book), null,
								Modifier.size(56.dp).padding(10.dp), tint = colors.onSecondaryContainer,
							)
						}
					}
					Image(
						rememberAnyDrawablePainter(R.drawable.ic_launcher_main_art), "Miyorare",
						Modifier.align(Alignment.BottomEnd).size(if (presence.largeImageUrl == null) 60.dp else 24.dp),
					)
				}
				Column(Modifier.padding(start = 12.dp)) {
					Text(
						stringResource(R.string.discord_activity_preview, activity, DEFAULT_DISCORD_NAME),
						style = MaterialTheme.typography.titleMedium,
						fontWeight = FontWeight.SemiBold,
						color = colors.onSurface,
					)
					Text(presence.details, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
					presence.state?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
					Text(stringResource(R.string.discord_preview_time), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
				}
			}
			presence.buttons.forEach { button ->
				Spacer(Modifier.height(8.dp))
				Surface(
					modifier = Modifier.fillMaxWidth(),
					shape = RoundedCornerShape(10.dp),
					color = MaterialTheme.colorScheme.primaryContainer,
					contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
				) {
					Text(
						text = button.label,
						textAlign = TextAlign.Center,
						style = MaterialTheme.typography.labelLarge,
						modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
					)
				}
			}
			Spacer(Modifier.height(10.dp))
			Text(
				stringResource(R.string.discord_member_preview, activity, presence.memberText),
				style = MaterialTheme.typography.bodySmall,
				color = colors.onSurfaceVariant,
			)
			if (!enabled) {
				Spacer(Modifier.height(6.dp))
				Text(
					text = stringResource(R.string.discord_preview_disabled),
					style = MaterialTheme.typography.bodySmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}
		}
	}
}

@Composable
private fun hiddenListSummary(raw: String): String {
	val count = raw.lines().count { it.isNotBlank() }
	return if (count == 0) {
		stringResource(R.string.discord_hidden_list_empty)
	} else {
		stringResource(R.string.discord_hidden_list_summary, count)
	}
}

@Composable
private fun HiddenListDialog(
	title: String,
	initialValue: String,
	onConfirm: (String) -> Unit,
	onDismiss: () -> Unit,
) {
	var value by remember { mutableStateOf(initialValue) }
	AlertDialog(
		onDismissRequest = onDismiss,
		title = { Text(title) },
		text = {
			Column {
				Text(
					text = stringResource(R.string.discord_hidden_list_hint),
					style = MaterialTheme.typography.bodyMedium,
				)
				Spacer(Modifier.height(12.dp))
				OutlinedTextField(
					value = value,
					onValueChange = { value = it },
					modifier = Modifier.fillMaxWidth(),
					minLines = 3,
					maxLines = 6,
				)
			}
		},
		confirmButton = {
			TextButton(onClick = {
				onConfirm(value.trim())
				onDismiss()
			}) { Text(stringResource(android.R.string.ok)) }
		},
		dismissButton = {
			TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
		},
	)
}

@Composable
private fun TimeOfDayDialog(
	title: String,
	initialMinute: Int,
	onConfirm: (Int) -> Unit,
	onDismiss: () -> Unit,
) {
	var value by remember { mutableStateOf(formatMinuteOfDay(initialMinute)) }
	val parsed = parseMinuteOfDay(value)
	AlertDialog(
		onDismissRequest = onDismiss,
		title = { Text(title) },
		text = {
			OutlinedTextField(
				value = value,
				onValueChange = { value = it },
				label = { Text(stringResource(R.string.discord_schedule_time_hint)) },
				singleLine = true,
				isError = parsed == null,
				keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
				modifier = Modifier.fillMaxWidth(),
			)
		},
		confirmButton = {
			TextButton(
				enabled = parsed != null,
				onClick = {
					parsed?.let(onConfirm)
					onDismiss()
				},
			) { Text(stringResource(android.R.string.ok)) }
		},
		dismissButton = {
			TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
		},
	)
}

@Composable
internal fun FailureHistoryDialog(
	failures: List<DiscordFailureEntry>,
	onClear: () -> Unit,
	onDismiss: () -> Unit,
) {
	val dateFormat = remember {
		DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
	}
	val colors = MaterialTheme.colorScheme
	AlertDialog(
		onDismissRequest = onDismiss,
		containerColor = colors.surfaceContainerHigh,
		titleContentColor = colors.onSurface,
		textContentColor = colors.onSurfaceVariant,
		title = { Text(stringResource(R.string.discord_failure_history)) },
		text = {
			Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
				if (failures.isEmpty()) {
					Text(
						text = stringResource(R.string.discord_failure_history_empty),
						style = MaterialTheme.typography.bodyMedium,
					)
				} else {
					failures.asReversed().forEach { entry ->
						Text(
							text = stringResource(
								R.string.discord_failure_entry,
								dateFormat.format(Date(entry.timeMillis)),
								stringResource(
									when (entry.code) {
										DiscordFailureCode.NOT_INSTALLED ->
											R.string.discord_status_not_installed

										DiscordFailureCode.UNAVAILABLE_IN_BUILD ->
											R.string.discord_status_unavailable_in_build

										DiscordFailureCode.NOT_LOGGED_IN ->
											R.string.discord_status_not_logged_in

										DiscordFailureCode.REJECTED -> R.string.discord_status_rejected

										DiscordFailureCode.DISCONNECTED ->
											R.string.discord_status_disconnected

										DiscordFailureCode.SELECT_APP -> R.string.discord_select_app
										DiscordFailureCode.READY_TIMEOUT -> R.string.discord_ready_timeout
										DiscordFailureCode.UPDATE_TIMEOUT -> R.string.discord_update_timeout
										DiscordFailureCode.UPDATE_REJECTED -> R.string.discord_update_rejected
										DiscordFailureCode.UPDATE_FAILED ->
											R.string.discord_failure_update

										DiscordFailureCode.CLEAR_FAILED ->
											R.string.discord_failure_clear
									},
								),
							),
							style = MaterialTheme.typography.bodyMedium,
						)
						Spacer(Modifier.height(6.dp))
					}
				}
			}
		},
		confirmButton = {
			TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok), color = colors.primary) }
		},
		dismissButton = {
			if (failures.isNotEmpty()) {
				TextButton(onClick = {
					onClear()
					onDismiss()
				}) { Text(stringResource(R.string.discord_failure_history_clear), color = colors.primary) }
			}
		},
	)
}

private fun formatMinuteOfDay(minute: Int): String {
	val normalized = minute.mod(24 * 60)
	return String.format(Locale.ROOT, "%02d:%02d", normalized / 60, normalized % 60)
}

private fun parseMinuteOfDay(value: String): Int? {
	val parts = value.trim().split(':')
	if (parts.size != 2) return null
	val hour = parts[0].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
	val minute = parts[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
	return hour * 60 + minute
}
