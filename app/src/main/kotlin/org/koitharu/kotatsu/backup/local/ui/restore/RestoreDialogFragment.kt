package org.koitharu.kotatsu.backup.local.ui.restore

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.local.domain.BackupSection
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.ComposeAlertDialogFragment
import org.koitharu.kotatsu.core.ui.dialog.ExpressiveDialogCard
import org.koitharu.kotatsu.core.ui.dialog.ExpressiveDialogTextButton
import org.koitharu.kotatsu.core.ui.dialog.ExpressivePillButton
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.tryLaunch
import org.koitharu.kotatsu.core.util.ext.withArgs
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date

@AndroidEntryPoint
class RestoreDialogFragment : ComposeAlertDialogFragment() {

	private val viewModel: RestoreViewModel by viewModels()
	private var restoreLegacy by mutableStateOf(false)
	private val chooseAnother = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
		if (uri != null) {
			val manager = parentFragmentManager
			dismiss()
			RestoreDialogFragment.show(manager, uri)
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		isCancelable = false
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		viewModel.onError.observeEvent(viewLifecycleOwner, ::onError)
	}

	@Composable
	override fun Content() {
		val loaded by viewModel.loaded.collectAsState()
		val isLoading = !loaded
		val entries by viewModel.availableEntries.collectAsState()
		val empty = loaded && entries.isEmpty()
		val includesStats = entries.any { it.section == BackupSection.STATS && it.isChecked }
		val needsHistory = entries.any { it.section == BackupSection.STATS && it.isChecked } &&
			entries.none { it.section == BackupSection.HISTORY && it.isChecked }
		var confirmWithoutHistory by rememberSaveable { mutableStateOf(false) }
		val backupDate by viewModel.backupDate.collectAsState()
		val subtitle = when {
			isLoading -> stringResource(R.string.processing_)
			empty -> stringResource(R.string.backup_no_sections)
			backupDate != null -> formatBackupDate(backupDate!!)
			else -> null
		}
		ExpressiveDialogCard(
			icon = painterResource(R.drawable.ic_backup_restore),
			title = stringResource(R.string.restore_backup),
			message = subtitle,
		) {
			if (isLoading) {
				Box(
					modifier = Modifier
						.fillMaxWidth()
						.padding(24.dp),
					contentAlignment = Alignment.Center,
				) {
					CircularProgressIndicator(color = MaterialTheme.colorScheme.backupChoiceColor(true))
				}
			} else if (empty) {
				ExpressivePillButton(
					text = stringResource(R.string.backup_choose_another),
					colors = ButtonDefaults.buttonColors(
						containerColor = MaterialTheme.colorScheme.backupChoiceColor(true),
						contentColor = MaterialTheme.colorScheme.backupActionLabel(),
					),
				) {
					if (!chooseAnother.tryLaunch(arrayOf("*/*"))) {
						Toast.makeText(requireContext(), R.string.operation_not_supported, Toast.LENGTH_SHORT).show()
					}
				}
			} else {
				Column(
					modifier = Modifier
						.heightIn(max = 360.dp)
						.verticalScroll(rememberScrollState()),
				) {
					entries.forEach { item ->
						RestoreOptionRow(
							checked = item.isChecked,
							enabled = item.isEnabled,
							title = stringResource(item.titleResId),
							onClick = {
								if (item.section == BackupSection.STATS) restoreLegacy = false
								viewModel.onItemClick(item)
							},
						)
					}
					if (includesStats && viewModel.hasLegacyJourney) {
						RestoreOptionRow(
							checked = restoreLegacy,
							enabled = true,
							title = stringResource(R.string.journey_legacy_restore),
							summary = stringResource(R.string.journey_legacy_restore_warning),
							onClick = { restoreLegacy = !restoreLegacy },
						)
					}
				}
			}
			Spacer(Modifier.size(16.dp))
			if (!empty) ExpressivePillButton(
				text = stringResource(R.string.restore_backup),
				primary = true,
				enabled = !isLoading && entries.any { it.isChecked },
			) {
				val selected = viewModel.getCheckedSections()
				if (needsHistory) {
					confirmWithoutHistory = true
				} else {
					startRestore(selected)
				}
			}
			Spacer(Modifier.size(8.dp))
			ExpressiveDialogTextButton(text = stringResource(android.R.string.cancel)) { dismiss() }
		}
		if (confirmWithoutHistory && needsHistory) {
			val hasHistory = entries.any { it.section == BackupSection.HISTORY }
			AlertDialog(
				onDismissRequest = { confirmWithoutHistory = false },
				title = { Text(stringResource(R.string.reading_stats)) },
				text = {
					Column {
						Text(stringResource(if (hasHistory) R.string.restore_stats_include_history else R.string.restore_stats_without_history))
						if (hasHistory) {
							TextButton(onClick = { startRestore(viewModel.getCheckedSections() + BackupSection.HISTORY) }) {
								Text(stringResource(R.string.restore_include_history))
							}
						}
					}
				},
				dismissButton = {
					TextButton(onClick = { confirmWithoutHistory = false }) { Text(stringResource(android.R.string.cancel)) }
				},
				confirmButton = {
					TextButton(onClick = { startRestore(viewModel.getCheckedSections()) }) {
						Text(stringResource(R.string.restore_selected_sections))
					}
				},
			)
		}
	}

	@Composable
	private fun RestoreOptionRow(
		checked: Boolean,
		enabled: Boolean,
		title: String,
		summary: String? = null,
		onClick: () -> Unit,
	) {
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.heightIn(min = 52.dp)
				.clip(RoundedCornerShape(16.dp))
				.clickable(enabled = enabled, onClick = onClick)
				.padding(horizontal = 8.dp, vertical = 4.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Checkbox(
				checked = checked,
				enabled = enabled,
				colors = CheckboxDefaults.colors(
					checkedColor = MaterialTheme.colorScheme.backupChoiceColor(true),
					uncheckedColor = MaterialTheme.colorScheme.backupChoiceColor(false),
					checkmarkColor = MaterialTheme.colorScheme.onPrimary,
				),
				onCheckedChange = { onClick() },
			)
			Spacer(Modifier.size(8.dp))
			Column(modifier = Modifier.fillMaxWidth()) {
				Text(
					text = title,
					style = MaterialTheme.typography.bodyLarge,
					color = if (enabled) {
						MaterialTheme.colorScheme.onSurface
					} else {
						MaterialTheme.colorScheme.onSurfaceVariant
					},
				)
				if (summary != null) {
					Text(
						text = summary,
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
					)
				}
			}
		}
	}

	private fun startRestore(selected: Set<BackupSection>) {
		val ctx = context ?: return
		val started = viewModel.uri?.let { uri ->
			RestoreService.start(ctx, uri, selected,
				restoreLegacyJourney = restoreLegacy && BackupSection.STATS in selected)
		} == true
		if (started) {
			Toast.makeText(ctx, R.string.restoring_backup, Toast.LENGTH_SHORT).show()
			dismiss()
		}
	}

	private fun onError(e: Throwable) {
		MaterialAlertDialogBuilder(context ?: return)
			.setNegativeButton(android.R.string.cancel, null)
			.setTitle(R.string.error_occurred)
			.setMessage(e.getDisplayMessage(resources))
			.show()
		dismiss()
	}

	private fun formatBackupDate(date: Date): String {
		return getString(
			R.string.backup_date_,
			SimpleDateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(date),
		)
	}

	companion object {

		private const val TAG = "RestoreDialogFragment"

		fun show(fm: FragmentManager, uri: Uri) {
			RestoreDialogFragment().withArgs(1) {
				putString(AppRouter.KEY_FILE, uri.toString())
			}.show(fm, TAG)
		}
	}
}

internal fun ColorScheme.backupChoiceColor(checked: Boolean) = if (checked) primary else onSurfaceVariant

internal fun ColorScheme.backupActionLabel() = onPrimary
