package org.koitharu.kotatsu.settings.sources.migration

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.doOnDetach
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.google.android.material.appbar.AppBarLayout
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.alternatives.domain.MigrationExecutionMode
import org.koitharu.kotatsu.alternatives.domain.MigrationSourceStrategy
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.main.ui.owners.AppBarOwner
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import javax.inject.Inject

@AndroidEntryPoint
class MigrationManualSearchFragment : BaseComposeSettingsFragment(R.string.manga_migration) {
	@Inject
	lateinit var imageLoader: ImageLoader

	private val viewModel by viewModels<MigrationManualSearchViewModel>()

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				MiyorareSettingsTheme("extensions") {
					Surface(
						modifier = Modifier.fillMaxSize(),
						color = Color.Transparent,
						contentColor = MaterialTheme.colorScheme.onSurface,
					) {
						val state by viewModel.state.collectAsState()
						LaunchedEffect(state.skipped, state.selectedReady) {
							if (state.skipped || state.selectedReady) requireActivity().onBackPressedDispatcher.onBackPressed()
						}
						MigrationManualSearchScreen(
							state = state,
							imageLoader = imageLoader,
							onQueryChange = viewModel::setQuery,
							onSearch = viewModel::search,
							onSelect = viewModel::select,
							onClearSelection = viewModel::clearSelection,
							onUseSelected = viewModel::useSelected,
							onMigrate = viewModel::migrateSelected,
							onCopy = viewModel::copySelected,
							onSkip = viewModel::skip,
							onOpenResult = { router.openDetails(it) },
						)
					}
				}
			}
		}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		bindMigrationContentInsets(view, (requireActivity() as AppBarOwner).appBar)
	}

	companion object {
		const val ARG_MANGA_ID = "manual_migration_manga_id"
		const val ARG_SOURCE_NAMES = "manual_migration_source_names"
		const val ARG_STRATEGY = "manual_migration_strategy"
		const val ARG_EXTRA_SEARCH = "manual_migration_extra_search"
		const val ARG_CONFIG = "manual_migration_config"
		const val ARG_TARGET_SOURCE = "manual_migration_target_source"
		const val ARG_TARGET_ID = "manual_migration_target_id"

		fun args(
			mangaId: Long,
			selectedSourceNames: List<String>,
			strategy: MigrationSourceStrategy,
			extraSearchParams: String,
			configKey: String,
			initialTargetSource: String?,
			initialTargetId: Long?,
			origin: org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess,
		) = Bundle().apply {
			org.koitharu.kotatsu.core.nav.RatingRoute.setProof(this, origin.space)
			putLong(ARG_MANGA_ID, mangaId)
			putStringArray(ARG_SOURCE_NAMES, selectedSourceNames.toTypedArray())
			putString(ARG_STRATEGY, strategy.name)
			putString(ARG_EXTRA_SEARCH, extraSearchParams)
			putString(ARG_CONFIG, configKey)
			putString(ARG_TARGET_SOURCE, initialTargetSource)
			putLong(ARG_TARGET_ID, initialTargetId ?: 0L)
		}
	}
}

@Composable
internal fun MigrationManualSearchScreen(
	state: MigrationManualSearchState,
	imageLoader: ImageLoader,
	onQueryChange: (String) -> Unit,
	onSearch: () -> Unit,
	onSelect: (Manga) -> Unit,
	onClearSelection: () -> Unit,
	onUseSelected: () -> Unit,
	onMigrate: () -> Unit,
	onCopy: () -> Unit,
	onSkip: () -> Unit,
	onOpenResult: (Manga) -> Unit,
) {
	val context = LocalContext.current
	val busy = state.migrating || state.skipping
	var sourceFilter by rememberSaveable { mutableStateOf<String?>(null) }
	val selected = state.selected
	var pendingAction by remember(selected?.id, selected?.source) {
		mutableStateOf<MigrationExecutionMode?>(null)
	}
	if (state.loading) {
		Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
		return
	}
	state.completed?.let { manga ->
		Column(Modifier.fillMaxSize().padding(20.dp),
			verticalArrangement = Arrangement.spacedBy(12.dp)) {
			Text(if (state.completedMode == MigrationExecutionMode.COPY) stringResource(R.string.migration_copied)
				else stringResource(R.string.migration_surface_migrated), style = MaterialTheme.typography.titleLarge)
			Text(manga.title, style = MaterialTheme.typography.titleMedium)
			Button(onClick = { onOpenResult(manga) }) {
				Text(stringResource(R.string.migration_open_result))
			}
		}
		return
	}
	Column(Modifier.fillMaxSize()) {
		LazyColumn(
			Modifier.weight(1f).nestedScroll(rememberNestedScrollInteropConnection()),
			contentPadding = PaddingValues(16.dp),
			verticalArrangement = Arrangement.spacedBy(12.dp),
		) {
			item {
				Text(stringResource(R.string.migration_surface_choose_replacement), style = MaterialTheme.typography.titleLarge)
				state.seed?.let { seed ->
					Text(seed.title, style = MaterialTheme.typography.titleMedium)
					Text(stringResource(R.string.migration_surface_source_to_destination, seed.source.getTitle(context).toString()),
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant)
				}
			}
			item {
				OutlinedTextField(
					value = state.query, onValueChange = onQueryChange,
					enabled = !state.searching && !busy, singleLine = true,
					label = { Text(stringResource(R.string.migration_surface_search_title)) }, modifier = Modifier.fillMaxWidth()
						.testTag("migration-manual-query"),
				)
				Spacer(Modifier.height(8.dp))
				Button(onClick = onSearch, enabled = !state.searching && !busy &&
					state.query.isNotBlank() && state.sources.isNotEmpty(),
					modifier = Modifier.fillMaxWidth().testTag("migration-manual-search")) {
					Text(if (state.searching) stringResource(R.string.migration_flow_searching) else stringResource(R.string.migration_surface_search_again))
				}
			}
			state.error?.let { error ->
				item {
					Text(
					stringResource(when (error) {
						ManualMigrationError.NOT_FAVOURITE -> R.string.migration_flow_not_favourite
						ManualMigrationError.BATCH_ACTIVE -> R.string.migration_flow_other_running
						ManualMigrationError.IDENTITY_CONFLICT -> R.string.migration_surface_identity_conflict
						ManualMigrationError.SOURCE_CONFLICT -> R.string.migration_surface_source_conflict
						ManualMigrationError.SESSION_FAILED -> R.string.migration_flow_session_failed
						ManualMigrationError.RESULT_UNAVAILABLE -> R.string.migration_surface_result_unavailable
						ManualMigrationError.ACTION_FAILED -> R.string.migration_surface_action_failed
					}),
					color = MaterialTheme.colorScheme.error,
				)
				}
			}
			item {
				Text(stringResource(R.string.migration_flow_results), style = MaterialTheme.typography.titleMedium)
				if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
				Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
					horizontalArrangement = Arrangement.spacedBy(6.dp)) {
					FilterChip(selected = sourceFilter == null, onClick = { sourceFilter = null },
						label = { Text(stringResource(R.string.migration_flow_all)) })
					for (source in state.sources) {
						val count = state.groups[source.name]?.manga?.size ?: 0
						FilterChip(selected = sourceFilter == source.name,
							onClick = { sourceFilter = source.name },
							label = { Text(stringResource(R.string.migration_scope_with_count, source.getTitle(context).toString(), count)) })
					}
				}
			}
			if (sourceFilter == null && !state.searching) {
				val groups = state.groups.values
				val failed = groups.count { it.failed }
				val empty = groups.all { it.manga.isEmpty() }
				if (failed > 0) {
					item {
						val message = when {
							failed == groups.size -> R.string.migration_surface_all_failed
							empty -> R.string.migration_surface_partial_empty
							else -> R.string.migration_surface_partial_results
						}
						Text(stringResource(message), style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.error)
					}
				} else if (empty) {
					item { Text(stringResource(R.string.migration_surface_no_candidates_yet), style = MaterialTheme.typography.bodySmall) }
				}
			}
			for (source in state.sources.filter { source ->
				sourceFilter == source.name ||
					(sourceFilter == null && state.groups[source.name]?.manga?.isNotEmpty() == true)
			}) {
				val group = state.groups[source.name]
				item(key = "source:" + source.name) {
					Text(source.getTitle(context).toString(), style = MaterialTheme.typography.titleSmall)
					when {
						group?.loading == true -> LinearProgressIndicator(Modifier.fillMaxWidth())
						group?.failed == true -> Text(stringResource(R.string.migration_surface_source_failed),
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.error)
						group != null && group.manga.isEmpty() -> Text(stringResource(R.string.migration_surface_no_candidate),
							style = MaterialTheme.typography.bodySmall)
					}
				}
				items(group?.manga.orEmpty(), key = { manga -> source.name + ":" + manga.id }) { manga ->
					val checked = manga.sameMigrationIdentity(selected)
					Surface(tonalElevation = if (checked) 3.dp else 0.dp,
						shape = MaterialTheme.shapes.medium) {
						Row(
							Modifier.fillMaxWidth().clickable(enabled = !busy) { onSelect(manga) }
								.padding(vertical = 8.dp, horizontal = 6.dp)
								.testTag("migration-manual-result"),
							verticalAlignment = Alignment.CenterVertically,
							horizontalArrangement = Arrangement.spacedBy(12.dp),
						) {
							MigrationMangaCover(
								manga = manga, imageLoader = imageLoader,
								modifier = Modifier.width(55.dp).aspectRatio(0.72f))
							Column(Modifier.weight(1f)) {
								Text(manga.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
								Text(manga.source.getTitle(context).toString(),
									style = MaterialTheme.typography.bodySmall)
								manga.authors.firstOrNull()?.let { author ->
									Text(author, style = MaterialTheme.typography.labelSmall)
								}
							}
							RadioButton(selected = checked, onClick = { onSelect(manga) },
								enabled = !busy)
						}
					}
				}
			}
		}
		Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
			Column(Modifier.fillMaxWidth().padding(12.dp),
				verticalArrangement = Arrangement.spacedBy(7.dp)) {
				if (selected != null) {
					Text(stringResource(R.string.migration_surface_replacement_title, selected.title), style = MaterialTheme.typography.bodyMedium,
						maxLines = 1, overflow = TextOverflow.Ellipsis)
					Text(selected.source.getTitle(context).toString(),
						style = MaterialTheme.typography.bodySmall)
					Button(onClick = onUseSelected, enabled = !busy,
						modifier = Modifier.fillMaxWidth().testTag("migration-manual-use")) {
						Text(stringResource(R.string.migration_surface_use_candidate))
					}
					TextButton(onClick = onClearSelection, enabled = !busy) { Text(stringResource(R.string.migration_surface_change_candidate)) }
				} else {
					Text(stringResource(R.string.migration_surface_choose_to_continue),
						style = MaterialTheme.typography.bodySmall)
				}
				TextButton(onClick = onSkip, enabled = !busy,
					modifier = Modifier.testTag("migration-manual-skip")) {
					Text(if (state.skipping) stringResource(R.string.migration_surface_skipping) else stringResource(R.string.migration_surface_skip_this))
				}
			}
		}
	}
}

@Composable
private fun MigrationManualSelectionCard(
	state: MigrationManualSearchState,
	selected: Manga,
	imageLoader: ImageLoader,
	busy: Boolean,
	onOpenResult: (Manga) -> Unit,
	onMigrate: () -> Unit,
	onCopy: () -> Unit,
	onClearSelection: () -> Unit,
) {
	val context = LocalContext.current
	Card(Modifier.fillMaxWidth().testTag("migration-manual-confirmation")) {
		Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
			Text(stringResource(R.string.migration_current_selection), style = MaterialTheme.typography.labelLarge)
			Text(state.seed?.title.orEmpty())
			Text("→", style = MaterialTheme.typography.titleLarge)
			Text(stringResource(R.string.migration_new_selection), style = MaterialTheme.typography.labelLarge)
			Row(
				modifier = Modifier.fillMaxWidth(),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(12.dp),
			) {
				MigrationMangaCover(
					manga = selected,
					imageLoader = imageLoader,
					modifier = Modifier.width(68.dp).aspectRatio(0.72f),
				)
				Column(Modifier.weight(1f)) {
					Text(
						selected.title,
						style = MaterialTheme.typography.titleMedium,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
					)
					Text(selected.source.getTitle(context), style = MaterialTheme.typography.bodySmall)
					selected.authors.firstOrNull()?.let { author ->
						Text(
							author,
							style = MaterialTheme.typography.bodySmall,
							maxLines = 1,
							overflow = TextOverflow.Ellipsis,
						)
					}
				}
			}
			OutlinedButton(
				onClick = { onOpenResult(selected) },
				enabled = !busy,
				modifier = Modifier.fillMaxWidth().testTag("migration-manual-details"),
			) {
				Text(stringResource(R.string.hub_view_details))
			}
			Text(stringResource(R.string.migration_preserve_all_fixed), style = MaterialTheme.typography.bodySmall)
			Button(
				onClick = onMigrate,
				enabled = !busy,
				modifier = Modifier.fillMaxWidth().testTag("migration-manual-migrate"),
			) {
				if (state.migrating) {
					CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
					Spacer(Modifier.width(8.dp))
				}
				Text(stringResource(R.string.migration_yokai_migrate_now))
			}
			OutlinedButton(
				onClick = onCopy,
				enabled = !busy,
				modifier = Modifier.fillMaxWidth().testTag("migration-manual-copy"),
			) {
				Text(stringResource(R.string.migration_yokai_copy_now))
			}
			TextButton(onClick = onClearSelection, enabled = !busy) {
				Text(stringResource(R.string.migration_change_result))
			}
		}
	}
}

private fun Manga.sameMigrationIdentity(other: Manga?): Boolean =
	other != null && id == other.id && source.name == other.source.name

@Composable
private fun MigrationMangaCover(
	manga: Manga,
	imageLoader: ImageLoader,
	modifier: Modifier = Modifier,
) {
	val context = LocalContext.current
	val coverRequest = remember(manga.id, manga.coverUrl, manga.source) {
		manga.coverUrl?.takeIf { it.isNotBlank() }?.let { coverUrl ->
			ImageRequest.Builder(context)
				.data(coverUrl)
				.mangaSourceExtra(manga.source)
				.build()
		}
	}
	Box(
		modifier = modifier
			.clip(RoundedCornerShape(8.dp))
			.background(MaterialTheme.colorScheme.surfaceContainerHighest),
		contentAlignment = Alignment.Center,
	) {
		Icon(
			painter = painterResource(R.drawable.ic_placeholder),
			contentDescription = null,
			tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
			modifier = Modifier.size(32.dp),
		)
		if (coverRequest != null) {
			AsyncImage(
				model = coverRequest,
				imageLoader = imageLoader,
				contentDescription = null,
				contentScale = ContentScale.Crop,
				modifier = Modifier.fillMaxSize(),
			)
		}
	}
}
