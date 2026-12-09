package org.koitharu.kotatsu.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R

/**
 * Explains how the two download-performance limits interact: how many manga download at the
 * same time, how many page requests each of them may run, and why the next manga has to wait.
 * Mirrors the folder-structure bottom sheet; the diagram and the summary line are generated
 * from the values currently configured, so the explanation can never drift from the settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadPerformanceInfoSheet(
	parallelDownloads: Int,
	parallelPages: Int,
	onDismiss: () -> Unit,
) {
	val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
	ModalBottomSheet(
		onDismissRequest = onDismiss,
		sheetState = sheetState,
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.verticalScroll(rememberScrollState())
				.padding(horizontal = 24.dp)
				.padding(bottom = 32.dp),
		) {
			Text(
				text = stringResource(R.string.download_performance),
				style = MaterialTheme.typography.headlineSmall,
				fontWeight = FontWeight.SemiBold,
			)
			Spacer(Modifier.height(16.dp))
			Surface(
				modifier = Modifier.fillMaxWidth(),
				shape = RoundedCornerShape(16.dp),
				color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
			) {
				Text(
					text = stringResource(
						R.string.download_performance_tree,
						parallelDownloads,
						parallelPages,
						parallelDownloads + 1,
					),
					style = MaterialTheme.typography.bodyMedium,
					fontFamily = FontFamily.Monospace,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
					modifier = Modifier.padding(16.dp),
				)
			}
			Spacer(Modifier.height(12.dp))
			Text(
				text = stringResource(R.string.download_performance_explain_parallel),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
			Spacer(Modifier.height(8.dp))
			Text(
				text = stringResource(R.string.download_performance_explain_pages),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
			Spacer(Modifier.height(8.dp))
			Text(
				text = stringResource(R.string.download_performance_explain_modes),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
			Spacer(Modifier.height(12.dp))
			Text(
				text = stringResource(
					R.string.download_performance_current,
					parallelDownloads,
					parallelPages,
					parallelDownloads + 1,
					parallelDownloads * parallelPages,
				),
				style = MaterialTheme.typography.bodyMedium,
				fontWeight = FontWeight.SemiBold,
			)
			Spacer(Modifier.height(8.dp))
			Text(
				text = stringResource(R.string.download_performance_advice),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
		}
	}
}
