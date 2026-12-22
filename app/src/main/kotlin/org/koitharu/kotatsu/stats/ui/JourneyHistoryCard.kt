package org.koitharu.kotatsu.stats.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.readerjourney.domain.JourneyHistory
import org.koitharu.kotatsu.readerjourney.domain.ReaderJourneyRules
import org.koitharu.kotatsu.readerjourney.domain.nextRank
import org.koitharu.kotatsu.readerjourney.domain.xpUntilNextRank
import org.koitharu.kotatsu.readerjourney.ui.titleRes
import java.text.DateFormat
import java.util.Date

internal data class JourneyHistoryColors(val background: Color, val foreground: Color, val accent: Color)

internal fun ColorScheme.journeyHistoryColors() = JourneyHistoryColors(surfaceContainer, onSurface, primary)

@Composable
internal fun JourneyHistoryCard(history: JourneyHistory, privateSpace: Boolean = false) {
	val (background, foreground, accent) = MaterialTheme.colorScheme.journeyHistoryColors()
	val progress = remember(history.total) { ReaderJourneyRules.progress(history.total) }
	var expanded by remember { mutableStateOf(false) }
	Surface(
		modifier = Modifier.fillMaxWidth(),
		shape = MaterialTheme.shapes.extraLarge,
		color = background,
		contentColor = foreground,
	) {
		Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
			Text(
				stringResource(if (privateSpace) R.string.journey_private else R.string.journey_history),
				modifier = Modifier.semantics { heading() },
				style = MaterialTheme.typography.titleLarge,
			)
			if (privateSpace) {
				Text(stringResource(R.string.journey_identity, stringResource(progress.rank.titleRes), progress.level, history.total))
			}
			val next = progress.nextRank
			Text(
				if (next == null) stringResource(R.string.journey_legend)
				else stringResource(R.string.journey_preview, stringResource(next.titleRes), next.minLevel, checkNotNull(progress.xpUntilNextRank)),
				style = MaterialTheme.typography.titleMedium,
				color = accent,
			)
			Text(stringResource(R.string.journey_sources, history.mangaXp, history.novelXp, history.rereadXp))
			if (history.carriedXp > 0) Text(stringResource(R.string.journey_carried, history.carriedXp))
			Text(stringResource(R.string.journey_verification), style = MaterialTheme.typography.bodyMedium)
			if (history.recent.isNotEmpty()) {
				TextButton(onClick = { expanded = !expanded }) {
					Text(stringResource(if (expanded) R.string.journey_hide else R.string.journey_recent))
				}
				if (expanded) {
					val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
					for (row in history.recent) {
						val kind = stringResource(if (row.novel) R.string.journey_novel else R.string.journey_manga)
						val first = stringResource(R.string.journey_first, date.format(Date(row.firstAt)), kind, row.firstXp)
						Text(
							if (row.rereadXp == 0L) first else first + "\n" +
								stringResource(R.string.journey_repeat, row.completions - 1, row.rereadXp, date.format(Date(row.latestAt))),
							style = MaterialTheme.typography.bodyMedium,
						)
					}
				}
			}
		}
	}
}
