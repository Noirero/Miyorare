package org.koitharu.kotatsu.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.main.ui.protect.ProtectScreen
import org.koitharu.kotatsu.tracker.domain.LegacyFeedItem
import org.koitharu.kotatsu.tracker.domain.LegacyFeedReview
import org.koitharu.kotatsu.tracker.domain.ReviewDecision
import org.koitharu.kotatsu.tracker.domain.ReviewResult
import java.text.DateFormat
import java.util.Date

private val secureReview = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn)

@Composable
internal fun FeedReviewPin(onClose: () -> Unit, verify: (String, (Boolean) -> Unit) -> Unit) {
	Dialog(onDismissRequest = onClose, properties = secureReview) {
		Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState())) {
			ProtectScreen(isPinMode = true, onVerifyPin = verify, onBiometric = {}, onCancel = onClose)
		}
	}
}

@Composable
internal fun FeedReviewDialog(db: MangaDatabase, grant: PrivateFavouritesSecurityStore.Change, close: () -> Unit) {
	val review = remember(grant) { LegacyFeedReview(db, grant::isValid) }
	val scope = rememberCoroutineScope()
	var rows by remember(review) { mutableStateOf(emptyList<LegacyFeedItem>()) }
	var busy by remember(review) { mutableStateOf(true) }
	var message by remember(review) { mutableStateOf<Int?>(null) }
	suspend fun runDecision(selection: List<LegacyFeedItem>, decision: ReviewDecision?) {
		try {
			val result = decision?.let { review.decide(selection, it) }
			if (!grant.isValid()) return close()
			message = when (result) {
				null -> null
				ReviewResult.FULL -> R.string.feed_review_full
				ReviewResult.CHANGED -> R.string.feed_review_changed
				ReviewResult.UNAVAILABLE -> R.string.feed_review_unavailable
				ReviewResult.DONE -> if (decision == ReviewDecision.KEEP) R.string.feed_review_kept else R.string.feed_review_done
			}
			rows = when (result) {
				null, ReviewResult.CHANGED -> review.load()
				ReviewResult.DONE -> rows - selection.toSet()
				else -> rows
			}
		} catch (e: CancellationException) {
			if (!grant.isValid()) close()
			throw e
		} catch (_: Exception) {
			message = R.string.feed_review_error
		} finally {
			busy = false
		}
	}
	LaunchedEffect(review) { runDecision(emptyList(), null) }
	Dialog(onDismissRequest = close, properties = secureReview) {
		FeedReviewContent(rows, busy, message, close) { selection, decision ->
			if (!busy && grant.isValid()) {
				busy = true
				scope.launch { runDecision(selection, decision) }
			}
		}
	}
}

@Composable
internal fun FeedReviewContent(
	rows: List<LegacyFeedItem>,
	busy: Boolean,
	message: Int?,
	close: () -> Unit,
	decide: (List<LegacyFeedItem>, ReviewDecision) -> Unit,
) {
	val colors = MaterialTheme.colorScheme
	val typography = MaterialTheme.typography
	var selected by remember(rows) { mutableStateOf(emptySet<String>()) }
	var choosing by remember(rows) { mutableStateOf(false) }
	var pending by remember(rows) { mutableStateOf<ReviewDecision?>(null) }
	val dates = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
	Column(
		Modifier.fillMaxSize().background(colors.surface).systemBarsPadding().padding(horizontal = 16.dp),
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		Row(Modifier.widthIn(max = 680.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
			Text(stringResource(R.string.feed_review_title), Modifier.weight(1f), color = colors.onSurface, style = typography.titleLarge)
			TextButton(onClick = close) { Text(stringResource(R.string.feed_review_close), color = colors.primary) }
		}
		if (busy) {
			Text(stringResource(R.string.feed_review_busy), color = colors.onSurfaceVariant)
		} else if (choosing) {
			Column(Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
				verticalArrangement = Arrangement.spacedBy(8.dp)) {
				Text(stringResource(R.string.feed_review_selected, selected.size), color = colors.onSurface, style = typography.titleMedium)
				val action = pending
				if (action == null) {
					for (choice in ReviewDecision.entries) {
						ReviewButton(choice.label()) { pending = choice }
					}
				} else {
					val explanation = when (action) {
						ReviewDecision.NORMAL -> R.string.feed_review_public_warning
						ReviewDecision.PRIVATE -> R.string.feed_review_private_warning
						ReviewDecision.KEEP -> R.string.feed_review_keep_warning
						ReviewDecision.DELETE -> R.string.feed_review_delete_warning
					}
					Text(stringResource(explanation), color = colors.onSurface)
					ReviewButton(action.label()) {
						val selection = rows.filter { it.key in selected }
						choosing = false
						pending = null
						selected = emptySet()
						decide(selection, action)
					}
				}
				TextButton(onClick = { if (pending != null) pending = null else choosing = false }) {
					Text(stringResource(android.R.string.cancel), color = colors.primary)
				}
			}
		} else {
			LazyColumn(Modifier.widthIn(max = 680.dp).fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				if (message != null) item { Text(stringResource(message), color = colors.primary, style = typography.titleMedium) }
				if (rows.isEmpty()) {
					if (message != R.string.feed_review_error) item { Text(stringResource(R.string.feed_review_empty), color = colors.onSurface) }
				} else {
					item {
						Text(stringResource(R.string.feed_review_help), color = colors.onSurfaceVariant)
						TextButton(onClick = { selected = if (selected.size == rows.size) emptySet() else rows.map { it.key }.toSet() }) {
							Text(stringResource(if (selected.size == rows.size) R.string.feed_review_none else R.string.feed_review_all), color = colors.primary)
						}
					}
					items(rows) { row ->
						val checked = row.key in selected
						Row(
							Modifier.fillMaxWidth().background(if (checked) colors.primaryContainer else colors.surfaceContainer, MaterialTheme.shapes.medium)
								.toggleable(checked, role = Role.Checkbox) {
									selected = if (it) selected + row.key else selected - row.key
								}.padding(12.dp),
							horizontalArrangement = Arrangement.spacedBy(12.dp),
						) {
							Checkbox(checked, onCheckedChange = null, colors = CheckboxDefaults.colors(
								checkedColor = colors.primary, uncheckedColor = colors.onSurfaceVariant, checkmarkColor = colors.onPrimary,
							))
							Column {
								val ink = if (checked) colors.onPrimaryContainer else colors.onSurface
								Text(if (row.readable) row.title else stringResource(R.string.feed_review_invalid), color = ink, style = typography.titleMedium)
								if (row.payload != null) Text(stringResource(R.string.feed_review_held), color = ink, style = typography.labelMedium)
								if (row.readable) Text(row.source, color = ink, style = typography.bodySmall)
								row.chapters?.let {
									val label = it.ifBlank { row.chapterIds }
									Text(if (label.isBlank()) stringResource(R.string.feed_review_no_chapter) else label, color = ink)
								}
								row.count?.let { Text(stringResource(R.string.feed_review_count, it), color = ink) }
								if (row.time > 0) Text(dates.format(Date(row.time)), color = ink, style = typography.bodySmall)
							}
						}
					}
				}
			}
			if (selected.isNotEmpty()) ReviewButton(stringResource(R.string.feed_review_selected, selected.size)) { choosing = true }
		}
	}
}

@Composable
private fun ReviewDecision.label() = stringResource(when (this) {
	ReviewDecision.NORMAL -> R.string.feed_review_normal
	ReviewDecision.PRIVATE -> R.string.feed_review_private
	ReviewDecision.KEEP -> R.string.feed_review_keep
	ReviewDecision.DELETE -> R.string.feed_review_delete
})

@Composable
private fun ReviewButton(label: String, onClick: () -> Unit) {
	val colors = MaterialTheme.colorScheme
	Button(onClick, Modifier.widthIn(max = 680.dp).fillMaxWidth(),
		colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary)) {
		Text(label, color = colors.onPrimary)
	}
}
