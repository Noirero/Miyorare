package org.koitharu.kotatsu.settings.about

import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.viewModels
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.diagnostics.DiagnosticPrivacy
import org.koitharu.kotatsu.core.logs.AppLogger
import org.koitharu.kotatsu.core.logs.AppLogger.Phase
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.settings.SettingsActivity
import org.koitharu.kotatsu.settings.compose.ActionSettingsItem
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.CategoryPalette
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.SwitchSettingsItem
import org.koitharu.kotatsu.settings.developer.DeveloperToolsFragment
import java.text.DateFormat
import java.util.Date

@AndroidEntryPoint
class DiagnosticsFragment : BaseComposeSettingsFragment(R.string.diagnostics_title) {
	private val model by viewModels<AboutSettingsViewModel>()
	private val save = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
		model.saveLog(it)
	}

	override fun onResume() {
		super.onResume()
		model.appLogger.checkExpiry()
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				MiyorareSettingsTheme("about") {
					val state by model.appLogger.state.collectAsState()
					val busy by model.isLoading.collectAsState()
					Content(state, busy)
				}
			}
		}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		model.onLogActionResult.observeEvent(viewLifecycleOwner) {
			val message = when (it) {
				AboutSettingsViewModel.LogActionResult.SAVED -> R.string.about_verbose_logging_saved
				AboutSettingsViewModel.LogActionResult.DELETED -> R.string.about_verbose_logging_deleted
				AboutSettingsViewModel.LogActionResult.FAILED -> R.string.error_occurred
			}
			Snackbar.make(view, message, Snackbar.LENGTH_SHORT).show()
		}
		model.onShare.observeEvent(viewLifecycleOwner) { uri ->
			val send = Intent(Intent.ACTION_SEND).apply {
				type = "text/plain"
				putExtra(Intent.EXTRA_STREAM, uri)
				clipData = ClipData.newRawUri(null, uri)
				addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
			}
			runCatching { startActivity(Intent.createChooser(send, getString(R.string.diagnostics_share))) }
				.onFailure { Snackbar.make(view, R.string.error_occurred, Snackbar.LENGTH_SHORT).show() }
		}
	}

	private fun date(time: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(time))

	private enum class Action(val title: Int, val icon: Int) {
		SAVE(R.string.about_verbose_logging_save, R.drawable.ic_save),
		SHARE(R.string.diagnostics_share, R.drawable.ic_share),
		DELETE(R.string.about_verbose_logging_delete, R.drawable.ic_delete),
	}

	@Composable
	private fun Content(state: AppLogger.State, busy: Boolean) {
		var pending by remember(state.info, state.phase) { mutableStateOf<Action?>(null) }
		val logger = model.appLogger
		val recording = state.phase == Phase.RECORDING
		val colors = CategoryPalette.forKey("downloads")
		val tools = CategoryPalette.forKey("extensions")
		val summary = when {
			recording -> stringResource(R.string.about_verbose_logging_enabled_summary, date(state.endsAt)) +
				if (state.capturePartial) "\n" + stringResource(R.string.about_verbose_logging_recording_partial) else ""
			state.phase == Phase.STOP_FAILED -> stringResource(R.string.about_verbose_logging_stop_failed)
			state.phase != Phase.IDLE -> stringResource(R.string.about_verbose_logging_preparing)
			state.failed -> stringResource(R.string.about_verbose_logging_failed)
			state.expired -> stringResource(R.string.diagnostics_auto_stop)
			else -> stringResource(R.string.about_verbose_logging_disabled_summary)
		}
		SettingsScaffold {
			item {
				SettingsGroup {
					item { pos ->
						SwitchSettingsItem(
							title = stringResource(R.string.about_verbose_logging_title),
							subtitle = summary,
							icon = R.drawable.ic_script, iconColors = colors, shape = pos.shape,
							checked = recording,
							enabled = !busy && (state.phase == Phase.IDLE || recording),
							onCheckedChange = logger::setEnabled,
						)
					}
					if (state.phase == Phase.STOP_FAILED) item { pos ->
						ActionSettingsItem(
							title = stringResource(R.string.diagnostics_retry_stop), shape = pos.shape,
							onClick = { logger.setEnabled(false) },
						)
					}
					if (recording) item { pos ->
						ActionSettingsItem(
							title = stringResource(R.string.diagnostics_mark),
							subtitle = stringResource(R.string.diagnostics_mark_hint),
							shape = pos.shape, accentColor = MaterialTheme.colorScheme.primary,
							onClick = {
								val time = logger.mark()
								if (time == null) logger.checkExpiry() else Snackbar.make(
									requireView(), getString(R.string.diagnostics_marked, date(time)), Snackbar.LENGTH_SHORT,
								).show()
							},
						)
					}
				}
			}
			item {
				SettingsGroup(title = stringResource(R.string.diagnostics_last)) {
					item {
						val details = when {
							!state.hasSavedLog -> stringResource(R.string.diagnostics_empty)
							state.info == null -> stringResource(R.string.diagnostics_unavailable)
							else -> stringResource(
								R.string.diagnostics_info, date(state.info.finished),
								Formatter.formatFileSize(requireContext(), state.info.bytes), state.info.lines,
							)
						}
						Text(
							if (state.savedPartial) "$details\n" + stringResource(R.string.about_verbose_logging_partial) else details,
							Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
							style = MaterialTheme.typography.bodyMedium,
						)
					}
					if (state.hasSavedLog) Action.entries.forEach { action ->
						item { pos ->
							ActionSettingsItem(
								title = stringResource(action.title), icon = action.icon, iconColors = colors,
								shape = pos.shape, enabled = !busy && state.phase == Phase.IDLE &&
									(state.info != null || action == Action.DELETE),
								onClick = { pending = action },
							)
						}
					}
				}
			}
			item {
				SettingsGroup {
					item { pos ->
						ActionSettingsItem(
							title = stringResource(R.string.developer_testing_tools),
							subtitle = stringResource(R.string.developer_testing_tools_summary),
							icon = R.drawable.ic_timer_run, iconColors = tools, shape = pos.shape,
							onClick = {
								(activity as? SettingsActivity)?.openFragment(DeveloperToolsFragment::class.java, null, isFromRoot = false)
							},
						)
					}
				}
			}
		}
		pending?.let { action ->
			Confirmation(action, { pending = null }) { note ->
				pending = null
				when (action) {
					Action.DELETE -> model.deleteLog()
					Action.SHARE -> model.shareLog(note)
					Action.SAVE -> state.info?.let { log ->
						model.pendingNote = note
						runCatching { save.launch(log.filename()) }.onFailure {
							model.pendingNote = null
							Snackbar.make(requireView(), R.string.error_occurred, Snackbar.LENGTH_SHORT).show()
						}
					}
				}
			}
		}
	}

	@Composable
	private fun Confirmation(action: Action, dismiss: () -> Unit, confirm: (String) -> Unit) {
		var note by remember { mutableStateOf("") }
		val safe = DiagnosticPrivacy.note(note)
		AlertDialog(
			onDismissRequest = dismiss,
			title = { Text(stringResource(action.title)) },
			text = {
				if (action == Action.DELETE) Text(stringResource(R.string.diagnostics_remove))
				else Column(Modifier.verticalScroll(rememberScrollState())) {
					Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.tertiaryContainer) {
						Text(stringResource(R.string.diagnostics_warning), Modifier.padding(12.dp))
					}
					OutlinedTextField(
						value = note, onValueChange = { note = it.take(240) },
						modifier = Modifier.fillMaxWidth().padding(top = 12.dp), maxLines = 3,
						label = { Text(stringResource(R.string.diagnostics_note)) },
					)
					if (safe != note.trim()) Text(stringResource(R.string.diagnostics_hidden))
				}
			},
			confirmButton = { TextButton(onClick = { confirm(safe) }) { Text(stringResource(action.title)) } },
			dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
		)
	}
}
