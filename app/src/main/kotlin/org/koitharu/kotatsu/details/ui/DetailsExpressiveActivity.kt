package org.koitharu.kotatsu.details.ui

import android.app.Activity
import android.app.assist.AssistContent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import androidx.lifecycle.repeatOnLifecycle
import coil3.ImageLoader
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.core.diagnostics.DetailsEntryTiming
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.TABLE_FAVOURITES
import org.koitharu.kotatsu.core.db.TABLE_FAVOURITE_CATEGORIES
import org.koitharu.kotatsu.core.db.TABLE_PRIVATE_FAVOURITES
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.os.AppShortcutManager
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.prefs.VisualEffectPreferences
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.MiyorareHeaderShapeDrawable
import org.koitharu.kotatsu.core.ui.prepareNavigationBackground
import org.koitharu.kotatsu.core.ui.miyorareViewPalette
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.util.MenuInvalidator
import org.koitharu.kotatsu.core.ui.util.ReversibleActionObserver
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.core.util.ext.withArgs
import org.koitharu.kotatsu.databinding.ActivityDetailsExpressiveBinding
import org.koitharu.kotatsu.details.service.MangaPrefetchService
import org.koitharu.kotatsu.details.domain.FavouriteReleasePredictionsUseCase
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.local.data.isEpub
import org.koitharu.kotatsu.details.ui.prediction.ChapterReleasePredictionRoute
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.details.ui.pager.ChapterOptionsSheet
import org.koitharu.kotatsu.details.ui.pager.ChapterOptionsTab
import org.koitharu.kotatsu.details.ui.pager.ChaptersPagesViewModel
import org.koitharu.kotatsu.download.ui.worker.DownloadStartedObserver
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.PendingFavouriteSearch
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.favourites.ui.categories.select.FavoriteDialog
import org.koitharu.kotatsu.main.ui.protect.ProtectActivity
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.reader.ui.showChapterJumpDialog
import org.koitharu.kotatsu.settings.compose.rememberBooleanPref
import org.koitharu.kotatsu.settings.compose.rememberDetailsBackdropBlurPref
import javax.inject.Inject

/**
 * Material 3 Expressive details screen. The chapter list is rendered inline by Compose using the
 * same DetailsViewModel state as the existing chapter management sheet, so there is no second
 * database/repository pipeline and advanced chapter controls remain available through Manage.
 */
@AndroidEntryPoint
class DetailsExpressiveActivity :
	BaseActivity<ActivityDetailsExpressiveBinding>() {

	@Inject lateinit var mangaRepositoryFactory: org.koitharu.kotatsu.core.parser.MangaRepository.Factory
	@Inject lateinit var smartLocalLibrary: org.koitharu.kotatsu.local.library.SmartLocalLibrary
	@Inject lateinit var coil: ImageLoader
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var database: MangaDatabase
	@Inject lateinit var shortcutManager: AppShortcutManager
	@Inject lateinit var visualEffectPreferences: VisualEffectPreferences
	@Inject lateinit var privateFavouritesSession: PrivateFavouritesSession
	@Inject lateinit var favouriteReleasePredictions: FavouriteReleasePredictionsUseCase

	private val viewModel: DetailsViewModel by viewModels()
	private lateinit var menuProvider: DetailsMenuProvider

	private val topInset = mutableIntStateOf(0)
	private val bottomInset = mutableIntStateOf(0)
	private val mangaNote = mutableStateOf<String?>(null)
	private val chapterOptionsVisible = mutableStateOf(false)
	private val predictionCalendarVisible = mutableStateOf(false)
	private val chapterOptionsInitialTab = mutableStateOf(ChapterOptionsTab.FILTER)
	private val notesPreferences by lazy { getSharedPreferences(NOTES_PREFERENCES, Context.MODE_PRIVATE) }
	private var noteDialog: androidx.appcompat.app.AlertDialog? = null
	private var isDarkTheme = false
	private var pendingPrivateFavourite: Manga? = null
	internal val pendingFavouriteSearch = PendingFavouriteSearch()

	override fun onDestroy() {
		noteDialog?.dismiss()
		pendingFavouriteSearch.clear()
		super.onDestroy()
	}
	private var exhentaiDeleteDialog: androidx.appcompat.app.AlertDialog? = null

	internal fun trackExhentaiDeleteDialog(dialog: androidx.appcompat.app.AlertDialog) {
		exhentaiDeleteDialog?.dismiss()
		exhentaiDeleteDialog = dialog
		dialog.setOnDismissListener {
			if (exhentaiDeleteDialog === dialog) exhentaiDeleteDialog = null
		}
	}

	/**
	 * Tri-state membership prevents a resolved deep-link from briefly clearing FLAG_SECURE while its
	 * Private/Normal classification is still being refreshed. UNKNOWN is secure-only; only PRIVATE
	 * is treated as an actual vault item and may trigger authentication.
	 */
	private val privateContentStateFlow by lazy {
		// Capture the Activity-owned opt-in probe before entering the lookup dispatcher.
		val timing = entryTiming
		// Use the canonical route only to schedule a fresh lookup, not to grant Normal admission.
		val navigationId = intent.data
			?.takeIf { it.isHierarchical && it.scheme == "kotatsu" && it.path?.trim('/') == "manga" }
			?.getQueryParameter("id")?.toLongOrNull()?.takeIf { it != 0L }
		startDetailsMembershipResolution(
			scope = lifecycleScope,
			navigationId = navigationId,
			invalidations = database.invalidationTracker.createFlow(
				TABLE_PRIVATE_FAVOURITES, TABLE_FAVOURITES, TABLE_FAVOURITE_CATEGORIES,
				emitInitialState = true,
			),
			resolvePrivateOnly = { id ->
				val lookup = timing?.beginMembershipLookup(id)
				val result = runCatchingCancellable {
					database.getPrivateFavouritesDao().isPrivateOnly(id)
				}.getOrNull()
				if (lookup != null) timing?.finishMembershipLookup(lookup)
				result
			},
			details = { viewModel.mangaDetails },
			detailsId = { it?.id },
		)
	}

	private val privateVaultContentFlow by lazy {
		privateContentStateFlow
			.map { it.state == PrivateContentState.PRIVATE }
			.distinctUntilChanged()
	}

	private val privateUnlockLauncher = registerForActivityResult(
		ActivityResultContracts.StartActivityForResult(),
	) { result ->
		if (result.resultCode == Activity.RESULT_OK && privateFavouritesSession.isUnlocked.value) {
			pendingPrivateFavourite?.let(::showPrivateFavouriteDialog)
		}
		pendingPrivateFavourite = null
	}

	private var pickerSubject by mutableStateOf<Long?>(null)
	private fun eligibleStyleSubject(): Long? {
		val details = viewModel.mangaDetails.value ?: return null
		val membership = privateContentStateFlow.value
		val manga = details.toManga()
		return details.id.takeIf { membership.mangaId == it && !membership.pending &&
			membership.state == PrivateContentState.NORMAL && viewModel.favouriteSpace == FavouriteSpace.NORMAL &&
			!manga.isNovelContent && !manga.isEpub }
	}

	private var contentAtTop = true

	// Debug-only observation; never part of the rendering or privacy decisions.
	private var entryTiming: DetailsEntryTiming? = null
	private var entryTimingListener: ViewTreeObserver.OnPreDrawListener? = null
	private var entryTimingSubject: Long? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		// Keep the first frame protected. ScreenshotPolicyHelper becomes the sole owner of clearing it
		// once both the global policy and this screen's Private-only classification are known.
		window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
		if (PerformanceDiagnostics.enabled) {
			val trace = PerformanceDiagnostics.trace(intent.getStringExtra(PerformanceDiagnostics.TRACE_EXTRA))
				?: PerformanceDiagnostics.navigation("system", "DetailsExpressiveActivity")
			PerformanceDiagnostics.bind(this, trace)
			if (trace != null) {
				intent.putExtra(PerformanceDiagnostics.TRACE_EXTRA, trace.id)
				if (BuildConfig.DEBUG) {
					PerformanceDiagnostics.recordingId()?.takeIf {
						PerformanceDiagnostics.trace(trace.id) === trace
					}?.let { recording ->
						entryTiming = DetailsEntryTiming(recording, trace.started, SystemClock::elapsedRealtimeNanos)
					}
				}
			}
		}
		super.onCreate(savedInstanceState)
		// Schedule the fresh lookup before opening the note or inflating the view.
		val membershipState = privateContentStateFlow
		if (savedInstanceState == null && viewModel.favouriteSpace == FavouriteSpace.NORMAL) {
			applyNavigationTransition(opening = true)
		}
		setContentView(ActivityDetailsExpressiveBinding.inflate(layoutInflater))
		WindowCompat.setDecorFitsSystemWindows(window, false)
		isDarkTheme = ColorUtils.calculateLuminance(getThemeColor(android.R.attr.colorBackground)) <= 0.5
		WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = !isDarkTheme
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		supportActionBar?.setDisplayShowTitleEnabled(false)
		if (settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN) {
			visualEffectPreferences.level.observe(this, ::applyModernDetailsBackground)
		}
		val noteSpace = viewModel.migrationSpace
		if (noteSpace != null) {
			val access = viewModel.bookmarkAccess
			lifecycleScope.launch {
				access.observe(database.getReadingNotesDao().observeTitle(viewModel.mangaId, access.id), null)
					.collect { row ->
						mangaNote.value = if (row == null && access.space == FavouriteSpace.NORMAL) loadNote() else row?.text
						if (!access.valid()) noteDialog?.dismiss()
					}
			}
		}
		val styleState = setupContent(membershipState)
		setupSwipeRefresh()

		menuProvider = DetailsMenuProvider(
			activity = this,
			viewModel = viewModel,
			snackbarHost = viewBinding.composeView,
			appShortcutManager = shortcutManager,
			canPickStyle = { eligibleStyleSubject() != null },
			openStylePicker = { pickerSubject = eligibleStyleSubject() },
			onNoteClick = ::showNoteDialog,
		)
		addMenuProvider(menuProvider)

		val menuInvalidator = MenuInvalidator(this)
		viewModel.isStatsAvailable.observe(this, menuInvalidator)
		viewModel.remoteManga.observe(this, menuInvalidator)
		viewModel.exhentaiDownloadedPresence.observe(this, menuInvalidator)
		viewModel.screenDetails.observe(this) {
			it?.let { details -> title = details.toManga().title }
			invalidateOptionsMenu()
		}
		viewModel.mangaDetails.map { it?.local != null }.distinctUntilChanged().observe(this, menuInvalidator)
		viewModel.onChapterDownloadRenameMessage.observeEvent(this) { message ->
			Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
		}
		viewModel.onTrackingProgressSynced.observeEvent(this) { chapter ->
			Toast.makeText(
				this,
				getString(R.string.tracking_progress_synced, chapter),
				Toast.LENGTH_SHORT,
			).show()
		}
		viewModel.onSwipeBookmarkMessage
            .filterNot { router.isChapterPagesSheetShown() }
            .observeEvent(this) { message -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
		viewModel.onActionDone
			.filterNot { router.isChapterPagesSheetShown() }
			.observeEvent(this, ReversibleActionObserver(viewBinding.composeView))
		viewModel.onError
			.filterNot { router.isChapterPagesSheetShown() }
			.observeEvent(
				this,
				DetailsErrorObserver(
					activity = this,
					snackbarHost = viewBinding.composeView,
					bottomSheet = null,
					viewModel = viewModel,
					resolver = exceptionResolver,
				),
			)
		viewModel.onMangaRemoved.observeEvent(this) { finishAfterTransition() }
		viewModel.onTrackerRecommendationNavigation.observeEvent(this) { event ->
			if (!viewModel.isRecommendationNavigationCurrent(event) || privateContentStateFlow.value.state != PrivateContentState.NORMAL) return@observeEvent
			when {
				event.providerUrl != null -> router.openBrowser(event.providerUrl, source = null, title = event.recommendation.title)
				event.selected != null -> router.openDetails(event.selected)
				event.candidates.isEmpty() -> router.openSearch(event.recommendation.title)
				event.candidates.size == 1 -> router.openDetails(event.candidates.single())
				else -> buildAlertDialog(this) {
					setTitle(getString(R.string.tracker_recommendation_choose, event.recommendation.title))
					setItems(event.candidates.map { "${it.title} · ${it.source.getTitle(this@DetailsExpressiveActivity)}" }.toTypedArray()) { _, index ->
						viewModel.selectTrackerRecommendation(event, event.candidates[index].id)
					}
					setNeutralButton(R.string.tracker_recommendation_search) { _, _ ->
						if (viewModel.isRecommendationNavigationCurrent(event)) router.openSearch(event.recommendation.title)
					}
					setNegativeButton(android.R.string.cancel, null)
				}.show()
			}
		}
		viewModel.onDownloadStarted
			.filterNot { router.isChapterPagesSheetShown() }
			.observeEvent(this, DownloadStartedObserver(viewBinding.composeView))
		viewModel.onDownloadAlreadyActive.observeEvent(this) {
			Snackbar.make(viewBinding.composeView, R.string.chapter_download_already_active, Snackbar.LENGTH_SHORT).show()
		}
		viewModel.chapters.observe(this, PrefetchObserver(this))
		entryTiming?.activityReady()
		observeEntryPreDraw(styleState)
	}

	private fun observeEntryPreDraw(styleState: StateFlow<MangaDetailsVisualStyle?>) {
		val timing = entryTiming ?: return
		val view = viewBinding.composeView
		val listener = ViewTreeObserver.OnPreDrawListener {
			if (timing.expired() || PerformanceDiagnostics.recordingId() != timing.recording) {
				stopEntryTiming()
				return@OnPreDrawListener true
			}
			val membership = privateContentStateFlow.value
			val details = viewModel.mangaDetails.value
			val manga = details?.toManga()
			val incognito = settings.isIncognitoModeEnabled || viewModel.historyInfo.value.isIncognitoMode
			val normalSpace = viewModel.favouriteSpace == FavouriteSpace.NORMAL
			val safeManga = manga != null && manga.contentRating == ContentRating.SAFE &&
				!manga.isNovelContent && !manga.isEpub
			// Discard rather than publishing timings from an explicitly excluded entry.
			if (!normalSpace || incognito || membership.state == PrivateContentState.PRIVATE ||
				(!membership.pending && membership.state == PrivateContentState.UNKNOWN) ||
				(manga != null && !safeManga) ||
				(entryTimingSubject != null && details?.id != entryTimingSubject)
			) {
				stopEntryTiming()
				return@OnPreDrawListener true
			}
			val allowExport = DetailsEntryTiming.canExport(
				normalSpace = normalSpace,
				confirmedNormal = !membership.pending && membership.state == PrivateContentState.NORMAL,
				matchingSubject = details != null && membership.mangaId == details.id && entryTimingSubject == details.id,
				safeManga = safeManga,
				incognito = incognito,
				secure = window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0,
			)
			if (view.isShown) {
				// Compare the latest source values with the last applied composition.
				val sourceReady = details != null && membership.mangaId == details.id &&
					!membership.pending && membership.state == PrivateContentState.NORMAL && styleState.value != null
				timing.preDraw(allowExport, subject = details?.id, sourceReady = sourceReady)?.let { sample ->
					PerformanceDiagnostics.captureDetailsEntry(timing.recording, sample)
					stopEntryTiming()
				}
			}
			true
		}
		entryTimingListener = listener
		view.viewTreeObserver.addOnPreDrawListener(listener)
	}

	private fun stopEntryTiming() {
		entryTiming?.close()
		entryTimingListener?.let { listener ->
			val observer = viewBinding.composeView.viewTreeObserver
			if (observer.isAlive) observer.removeOnPreDrawListener(listener)
		}
		entryTimingListener = null
		entryTiming = null
		entryTimingSubject = null
	}

	private fun textActionSpace(id: Long): FavouriteSpace? {
		if (viewModel.getMangaOrNull()?.id != id) return null
		if (viewModel.favouriteSpace == FavouriteSpace.PRIVATE) return FavouriteSpace.PRIVATE
		val membership = privateContentStateFlow.value
		if (membership.pending || membership.mangaId != id) return null
		return when (membership.state) {
			PrivateContentState.NORMAL -> FavouriteSpace.NORMAL
			PrivateContentState.PRIVATE -> FavouriteSpace.PRIVATE
			PrivateContentState.UNKNOWN -> null
		}
	}

	private var backgroundJob: kotlinx.coroutines.Job? = null

	private fun applyModernDetailsBackground(level: VisualEffectLevel) {
		backgroundJob?.cancel()
		val palette = miyorareViewPalette(settings, level)
		if (viewModel.favouriteSpace == FavouriteSpace.PRIVATE || isPrivateThemeHost()) {
			viewBinding.root.setBackgroundColor(palette.background)
		} else {
			backgroundJob = prepareNavigationBackground(viewBinding.root, palette, MiyorareHeaderShapeDrawable.Variant.APP_BACKGROUND)
		}
	}


	override fun finish() {
		val normal = privateContentStateFlow.value.state == PrivateContentState.NORMAL &&
			viewModel.favouriteSpace == FavouriteSpace.NORMAL
		if (normal && android.os.Build.VERSION.SDK_INT >= 34) applyNavigationTransition(opening = false)
		super.finish()
		if (normal && android.os.Build.VERSION.SDK_INT < 34) applyNavigationTransition(opening = false)
	}

	override fun onStart() {
		super.onStart()
		viewModel.refreshChapterReleasePrediction()
		viewModel.resumeExpandedRelatedIfNeeded()
		viewModel.resumeGenreRecommendations()
		viewModel.resumeTrackerPeople()
		viewModel.resumeTrackerRecommendations()
	}

	override fun onResume() {
		super.onResume()
		if (PerformanceDiagnostics.enabled && viewBinding.composeView.isLaidOut && viewModel.mangaDetails.value != null) {
			PerformanceDiagnostics.milestone(this, "content_state_ready")
			PerformanceDiagnostics.drawn(this, viewBinding.composeView, meaningful = true)
		}
	}

	override fun onStop() {
		pickerSubject = null
		stopEntryTiming()
		// A suspended/locked Private session must not leave a physical CBZ path in a dialog.
		exhentaiDeleteDialog?.dismiss()
		viewModel.pauseExpandedRelated()
		viewModel.pauseGenreRecommendations()
		viewModel.pauseTrackerPeople()
		viewModel.pauseTrackerRecommendations()
		super.onStop()
	}

	override fun onProvideAssistContent(outContent: AssistContent) {
		super.onProvideAssistContent(outContent)
		if (privateContentStateFlow.value.state != PrivateContentState.NORMAL ||
			window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
		) return
		viewModel.getMangaOrNull()?.publicUrl?.toUriOrNull()?.let { outContent.webUri = it }
	}

	override fun isNsfwContent(): Flow<Boolean> =
		viewModel.manga.map { it?.contentRating == ContentRating.ADULT }

	override fun isPrivacySensitiveContent(): Flow<Boolean> = combine(
		privateContentStateFlow,
		snapshotFlow { predictionCalendarVisible.value },
	) { state, predictionVisible ->
		state.state != PrivateContentState.NORMAL || (predictionVisible && viewModel.favouriteSpace == FavouriteSpace.PRIVATE)
	}
		.distinctUntilChanged()

	override fun isPrivateVaultContent(): Flow<Boolean> = privateVaultContentFlow

	private fun setupContent(membershipState: StateFlow<DetailsMembership>): StateFlow<MangaDetailsVisualStyle?> {
		val styleState = settings.observeMangaDetailsVisualStyle().stateIn(
			lifecycleScope, SharingStarted.Eagerly, settings.currentMangaDetailsVisualStyleOrNull(),
		)
		val actions = DetailsExpressiveActions(
			onCoverClick = { manga ->
				val url = viewModel.coverUrl.value ?: return@DetailsExpressiveActions
				router.openImage(url = url, source = manga.source, manga = manga)
			},
			onTitleClick = { title ->
				val manga = viewModel.getMangaOrNull() ?: return@DetailsExpressiveActions
				showDetailsTextActions(
					context = this,
					space = { textActionSpace(manga.id) },
					router = router,
					manga = manga,
					text = title,
					kind = DetailsTextActionKind.TITLE,
				)
			},
			onSourceClick = { manga -> router.openList(manga.source, null, null) },
			onLocalClick = { manga -> router.showLocalInfoDialog(manga) },
			onFavoriteClick = { manga -> router.showFavoriteDialog(manga, null) },
			onFavoriteLongClick = ::openPrivateFavourite,
			onAuthorClick = { author ->
				val manga = viewModel.getMangaOrNull() ?: return@DetailsExpressiveActions
				showDetailsTextActions(
					context = this,
					space = { textActionSpace(manga.id) },
					router = router,
					manga = manga,
					text = author,
					kind = DetailsTextActionKind.AUTHOR,
				)
			},
			onTagClick = { tag -> router.showTagDialog(tag) },
			onScrobblingMore = {
				router.showScrobblingSelectorSheet(
					manga = viewModel.getMangaOrNull() ?: return@DetailsExpressiveActions,
					scrobblerService = viewModel.scrobblingInfo.value.firstOrNull()?.scrobbler,
					ratingSpace = viewModel.ratingSpace,
				)
			},
			onScrobblingCardClick = { index -> router.showScrobblingInfoSheet(index) },
			onRelatedMore = { manga -> router.openRelated(manga) },
			onRelatedClick = { item -> router.openDetails(item.toMangaWithOverride()) },
			onRelatedMangaClick = { manga -> router.openDetails(manga) },
			onRelatedKeywordMore = { manga, keyword ->
				router.openList(manga.source, MangaListFilter(query = keyword), null)
			},
			onRelatedDiscoveryRequested = viewModel::requestExpandedRelated,
			onGenreRecommendationsVisibilityChanged = viewModel::setGenreRecommendationsVisible,
			onReadClick = { openReader(isIncognitoMode = false) },
			onReadUnavailableClick = { isChapterMissing ->
				Snackbar.make(
					viewBinding.composeView,
					if (isChapterMissing) R.string.chapter_is_missing else R.string.chapters_not_loaded_yet,
					Snackbar.LENGTH_SHORT,
				).show()
			},
			onGenreRecommendationsRetry = viewModel::retryGenreRecommendations,
			onIncognitoClick = { openReader(isIncognitoMode = true) },
			onForgetHistoryClick = { viewModel.removeFromHistory() },
			onChaptersClick = { router.showChapterPagesSheet() },
			onChapterOptionsClick = { tab ->
				chapterOptionsInitialTab.value = tab
				chapterOptionsVisible.value = true
			},
			onChapterOptionsSetDefaultClick = {
				viewModel.saveChapterOptionsAsDefault()
				Toast.makeText(
					this@DetailsExpressiveActivity,
					R.string.chapter_options_default_saved,
					Toast.LENGTH_SHORT,
				).show()
			},
			onChapterOptionsResetClick = viewModel::resetChapterOptions,
			onChapterClick = ::openChapter,
			onChapterMarkRead = { item -> viewModel.setChapterReadState(item.chapter.id, true) },
			onChapterMarkUnread = { item -> viewModel.setChapterReadState(item.chapter.id, false) },
            onChapterBookmarkToggle = viewModel::toggleChapterSwipeBookmark,
			onChaptersMarkRead = { ids -> viewModel.setChaptersReadState(ids, true) },
			onChaptersMarkUnread = { ids -> viewModel.setChaptersReadState(ids, false) },
			onChapterPersonalClick = viewModel::editChapterPersonal,
			onChapterRenameClick = ::showChapterRenameDialog,
			onChapterNotesSearchClick = { viewModel.performChapterNoteSearch("") },
			onChapterNotesQueryChange = viewModel::performChapterNoteSearch,
			onChapterNotesSearchExit = viewModel::exitChapterNoteSearch,
			onChapterRangeToggle = viewModel::toggleChapterRange,
			onReleasePredictionClick = { predictionCalendarVisible.value = true },
			onChapterDownloadClick = { item ->
				if (!item.canDownload) return@DetailsExpressiveActions
				router.askForDownloadOverMeteredNetwork { allowMeteredNetwork ->
					viewModel.download(setOf(item.chapter.id), allowMeteredNetwork)
				}
			},
			onTrackerPeopleRequested = viewModel::requestTrackerPeople,
			onTrackerPeopleRetry = viewModel::retryTrackerPeople,
			onTrackerPeopleRefresh = viewModel::refreshTrackerPeople,
			onTrackerRecommendationsRequested = viewModel::requestTrackerRecommendations,
			onTrackerRecommendationsRetry = viewModel::retryTrackerRecommendations,
			onTrackerRecommendationsRefresh = viewModel::refreshTrackerRecommendations,
			onTrackerRecommendationClick = viewModel::openTrackerRecommendation,
			onTrackerRecommendationProvider = viewModel::openTrackerRecommendationProvider,
			onMangaUpdatesProgressRetry = viewModel::retryMangaUpdatesProgress,
		)
		viewBinding.composeView.setViewCompositionStrategy(
			ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed,
		)
		viewBinding.composeView.setContent {
			org.koitharu.kotatsu.settings.compose.MiyorareTheme {
				val density = androidx.compose.ui.platform.LocalDensity.current
				val details by viewModel.screenDetails.collectAsState()
				val liveDetails by viewModel.mangaDetails.collectAsState()
				val history by viewModel.historyInfo.collectAsState()
				val exhentaiDownloaded by viewModel.exhentaiDownloadedPresence.collectAsState()
				val exhentaiPresentChapter by viewModel.exhentaiPresentChapter.collectAsState()
				val chapterReleaseOrigin by viewModel.chapterReleaseCalendarOrigin.collectAsState()
				val chapterPresentation by viewModel.groupedChapterPresentation.collectAsState()
				val chapterNotesQuery by viewModel.chapterNotesQuery.collectAsState()
				val chapterOptions by viewModel.chapterListOptions.collectAsState()
				val chapterBranches by viewModel.chapterBranchOptions.collectAsState()
				val selectedChapterBranch by viewModel.selectedBranch.collectAsState()
				val hasAllChapterBranch by viewModel.hasAllChapterBranch.collectAsState()
				val chapterScanlators by viewModel.chapterScanlatorOptions.collectAsState()
				val selectedChapterScanlator by viewModel.selectedScanlator.collectAsState()
				val downloadedFilterAvailable by viewModel.isDownloadedFilterAvailable.collectAsState()
				val chapterFilterActive by viewModel.isChapterFilterActive.collectAsState()
				val loading by viewModel.isLoading.collectAsState()
				val favs by viewModel.favouriteCategories.collectAsState()
				val scrob by viewModel.scrobblingInfo.collectAsState()
				val trackerPeople by viewModel.trackerPeople.collectAsState()
				val trackerRecommendations by viewModel.trackerRecommendations.collectAsState()
				val mangaUpdatesProgressFailed by viewModel.mangaUpdatesProgressFailed.collectAsState()
				val membership by membershipState.collectAsState()
				val privateContent = membership.state
				val privateUnlocked by privateFavouritesSession.isUnlocked.collectAsState()
				val genreRecommendations by viewModel.genreRecommendations.collectAsState()
				val chaptersEmptyReason by viewModel.emptyReason.collectAsState()
				val expandedRelated by viewModel.expandedRelated.collectAsState()
				val localSize by viewModel.localSize.collectAsState()
				val indexedBook by viewModel.indexedLocalBook.collectAsState()
                val localSnapshot by smartLocalLibrary.state.collectAsState()
				val srcTitle by viewModel.cachedSourceTitle.collectAsState()
				val coverUrl by viewModel.coverUrl.collectAsState()
				val backdropUrl by viewModel.backdropUrl.collectAsState()
				val tags by viewModel.tags.collectAsState()
				val visualEffectLevel by visualEffectPreferences.level.collectAsState()
				val favLabel = favs.takeIf { it.isNotEmpty() }?.joinToString { it.title }
				val isBackdropEnabled by rememberBooleanPref(AppSettings.KEY_DETAILS_BACKDROP, true)
				val backdropBlurAmount by rememberDetailsBackdropBlurPref(AppSettings.KEY_DETAILS_BACKDROP_BLUR_AMOUNT, 2)

				val appliedMaterial by styleState.collectAsState()
				val inScopeManga = remember(details) {
					details?.toManga()?.let { !it.isNovelContent && !it.isEpub } == true
				}
				val subject = pickerSubject
				val eligible = subject != null && subject == details?.id && subject == membership.mangaId &&
					!membership.pending && membership.state == PrivateContentState.NORMAL && inScopeManga &&
					viewModel.favouriteSpace == FavouriteSpace.NORMAL && appliedMaterial != null
				var draft by remember(subject, appliedMaterial) { mutableStateOf(appliedMaterial) }
				if (subject != null && !eligible) SideEffect { pickerSubject = null }
				if (eligible) {
					LiveDetailsStyleSheet(requireNotNull(appliedMaterial), requireNotNull(draft),
						centered = settings.detailsUiMode == org.koitharu.kotatsu.core.prefs.DetailsUiMode.EXPRESSIVE,
						onSelect = { draft = it }, onClose = { pickerSubject = null },
						save = { style -> eligibleStyleSubject() == subject && settings.saveMangaDetailsVisualStyle(style) })
				}
				val presented = remember(details?.id) { mutableStateOf(false) }
				val visualStyle = membership.presentationStyle(
					detailsId = details?.id, inScope = inScopeManga && viewModel.favouriteSpace == FavouriteSpace.NORMAL,
					applied = if (eligible) draft else appliedMaterial, alreadyPresented = presented.value,
				)
				if (entryTiming != null) SideEffect {
					val timing = entryTiming ?: return@SideEffect
					val id = details?.id
					if (entryTimingSubject != null && id != entryTimingSubject) {
						stopEntryTiming()
						return@SideEffect
					}
					if (id != null) entryTimingSubject = id
					timing.composition(
						hasDetails = id != null,
						styleReady = appliedMaterial != null,
						membershipReady = id != null && membership.mangaId == id && !membership.pending,
						contentComposed = id != null && visualStyle != null,
						detailsLoaded = details?.isLoaded == true,
					)
				}
				MangaDetailsMaterialTheme(visualStyle ?: MangaDetailsVisualStyle.CLASSIC) {
					val material = LocalMangaDetailsMaterial.current
					SideEffect { viewBinding.appbar.showDetailsMaterial(material) }
					if (visualStyle == null) {
						LoadingHero()
						return@MangaDetailsMaterialTheme
					}
					if (details != null && !presented.value) SideEffect { presented.value = true }
					if (PerformanceDiagnostics.enabled && details != null) {
						androidx.compose.runtime.SideEffect {
							PerformanceDiagnostics.milestone(this@DetailsExpressiveActivity, "content_composed")
							PerformanceDiagnostics.drawn(this@DetailsExpressiveActivity, viewBinding.composeView, meaningful = true)
						}
					}
					DetailsExpressiveScreen(
						details = details,
						downloadDetails = { liveDetails },
						isExhentaiDownloaded = { exhentaiDownloaded },
						exhentaiPresentChapterId = { exhentaiPresentChapter?.takeIf { it.first == details?.id }?.second },
						note = mangaNote.value,
						tags = tags,
						historyInfo = history,
						chapterPresentation = { chapterPresentation },
						chapterReleasePrediction = chapterReleaseOrigin?.prediction,
						chapterNotesQuery = chapterNotesQuery,
						isChapterFilterActive = chapterFilterActive,
						isLoading = loading,
						favouriteCount = favs.size,
						favouriteLabel = favLabel,
						scrobblings = scrob,
						trackerPeople = if (privateContent == PrivateContentState.NORMAL && !history.isIncognitoMode) trackerPeople else DetailsPeopleUiState(),
						trackerRecommendations = if (privateContent == PrivateContentState.NORMAL && !history.isIncognitoMode) trackerRecommendations else DetailsPeopleUiState(),
						mangaUpdatesProgressFailed = privateContent == PrivateContentState.NORMAL && !history.isIncognitoMode && mangaUpdatesProgressFailed,
						genreRecommendations = genreRecommendations,
						chaptersEmptyReason = chaptersEmptyReason,
						expandedRelated = expandedRelated,
						relatedDiscoveryEnabled = viewModel.isRelatedDiscoveryEnabled,
						localSize = { localSize },
						indexedLocalBook = indexedBook?.let { indexed -> localSnapshot.books.find { it.id == indexed.id } },
                        onPdfOptions = { id, shelf, mode ->
                            lifecycleScope.launch { smartLocalLibrary.setPdfOptions(id, shelf, mode) }
                        },
						sourceTitle = srcTitle,
						imageLoader = coil,
						coverUrl = coverUrl,
						backdropUrl = backdropUrl,
						isBackdropEnabled = isBackdropEnabled,
						backdropBlurAmount = backdropBlurAmount,
						visualEffectLevel = visualEffectLevel,
						style = settings.detailsUiMode,
						topInset = with(density) { topInset.intValue.toDp() },
						bottomContentPadding = with(density) { bottomInset.intValue.toDp() },
						onScroll = ::onContentScroll,
						coverForChapter = { chapter ->
							smartLocalLibrary.chapterGalleryThumbnail(chapter)
						},
						galleryMemoryKey = { chapter ->
							smartLocalLibrary.chapterGalleryMemoryKey(chapter)
						},
						actions = actions,
					)
				}

				val predictionSpace = if (privateContent == PrivateContentState.PRIVATE) FavouriteSpace.PRIVATE else viewModel.favouriteSpace
				if (predictionCalendarVisible.value && privateContent != PrivateContentState.UNKNOWN) {
					ChapterReleasePredictionRoute(
						originMangaId = details?.id ?: viewModel.mangaId,
						origin = chapterReleaseOrigin,
						originTitle = details?.displayTitle(full = false),
						onCheckLatestChapters = details?.sourceManga
							?.takeIf { !it.isLocal && it.chapters != null }
							?.let { viewModel::checkLatestChaptersForCalendar },
						onReloadChapterList = {
							predictionCalendarVisible.value = false
							viewModel.reload()
						},
						space = predictionSpace,
						canReadFavourites = predictionSpace == FavouriteSpace.NORMAL || privateUnlocked,
						useCase = favouriteReleasePredictions,
						imageLoader = coil,
						onDismiss = { predictionCalendarVisible.value = false },
					)
				}

				val personalEditor by viewModel.chapterPersonalEditor.collectAsState()
				val personalSaving by viewModel.isSavingChapterPersonal.collectAsState()
				personalEditor?.let { item ->
					ChapterPersonalEditor(
						item = item,
						saving = personalSaving,
						privateSpace = viewModel.bookmarkAccess.space == FavouriteSpace.PRIVATE,
						notesAllowed = viewModel.chapterNotesAllowed,
						ratingsAllowed = item.ratingsAllowed && viewModel.chapterRatingsAllowed,
						onDismiss = viewModel::dismissChapterPersonalEditor,
						onSave = viewModel::saveChapterPersonal,
					)
				}
				if (chapterOptionsVisible.value) {
					ChapterOptionsSheet(
						initialTab = chapterOptionsInitialTab.value,
						options = chapterOptions,
						branches = chapterBranches,
						selectedBranch = selectedChapterBranch,
						allowAllBranches = hasAllChapterBranch,
						scanlators = chapterScanlators,
						selectedScanlator = selectedChapterScanlator,
						downloadedFilterAvailable = downloadedFilterAvailable,
						onDismiss = { chapterOptionsVisible.value = false },
						onDownloadedChange = viewModel::setDownloadedOnly,
						onUnreadChange = viewModel::setUnreadOnly,
						onBookmarkedChange = viewModel::setBookmarkedOnly,
						onNewChange = viewModel::setNewOnly,
						onBranchChange = viewModel::setSelectedBranch,
						onScanlatorChange = viewModel::setSelectedScanlator,
						onSortModeChange = viewModel::setChapterSortMode,
						onTitleModeChange = viewModel::setChapterTitleMode,
						onGridChange = viewModel::setChaptersGridView,
						onGroupingChange = viewModel::setChapterGroupingMode,
					)
				}
			}
		}
		return styleState
	}

	internal fun canShowExhentaiFileDetails(): Boolean {
		val state = privateContentStateFlow.value.state
		if (state == PrivateContentState.UNKNOWN) return false
		val protected = state == PrivateContentState.PRIVATE ||
			viewModel.favouriteSpace == FavouriteSpace.PRIVATE
		return !protected || privateFavouritesSession.isUnlocked.value
	}

	private fun openPrivateFavourite(manga: Manga) {
		if (privateFavouritesSession.isUnlocked.value) {
			showPrivateFavouriteDialog(manga)
			return
		}
		pendingPrivateFavourite = manga
		privateUnlockLauncher.launch(
			Intent(this, ProtectActivity::class.java)
				.putExtra(ProtectActivity.EXTRA_PRIVATE_FAVOURITES, true)
				.putExtra(ProtectActivity.EXTRA_OPEN_PRIVATE_ON_SUCCESS, false),
		)
	}

	private fun showPrivateFavouriteDialog(manga: Manga) {
		FavoriteDialog().withArgs(2) {
			putParcelableArrayList(
				AppRouter.KEY_MANGA_LIST,
				arrayListOf(ParcelableManga(manga, withDescription = false)),
			)
			putInt(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
		}.show(supportFragmentManager, PRIVATE_FAVOURITE_DIALOG_TAG)
	}

	private fun setupSwipeRefresh() {
		val swipeRefresh = viewBinding.swipeRefreshLayout
		swipeRefresh.setOnRefreshListener { viewModel.reload() }
		viewModel.isRefreshing.observe(this) { swipeRefresh.isRefreshing = it }
		updateSwipeRefreshEnabled()
	}

	private fun updateSwipeRefreshEnabled() {
		viewBinding.swipeRefreshLayout.isEnabled = contentAtTop
	}

	private fun openReader(isIncognitoMode: Boolean) {
		val manga = viewModel.getMangaOrNull() ?: return
		if (viewModel.historyInfo.value.isChapterMissing) {
			Snackbar.make(viewBinding.composeView, R.string.chapter_is_missing, Snackbar.LENGTH_SHORT).show()
			return
		}
		val intentBuilder = ReaderIntent.Builder(this)
			.mangaForRead(manga, viewModel.mangaDetails.value?.sourceManga ?: manga)
			.favouriteSpace(viewModel.favouriteSpace.dbValue)
			.ratingSpace(viewModel.ratingSpace)
			.branch(viewModel.selectedBranchValue)
		if (isIncognitoMode) intentBuilder.incognito()
		router.openReader(intentBuilder.build())
		if (isIncognitoMode) {
			Toast.makeText(this, R.string.incognito_mode, Toast.LENGTH_SHORT).show()
		}
	}

	private fun openChapter(item: ChapterListItem) {
		val manga = viewModel.getMangaOrNull() ?: return
		lifecycleScope.launch {
			val state = viewModel.getChapterResumeState(item)
			val openReader = { peek: Boolean ->
				val builder = ReaderIntent.Builder(this@DetailsExpressiveActivity)
					.mangaForRead(manga, viewModel.mangaDetails.value?.sourceManga ?: manga)
					.favouriteSpace(viewModel.favouriteSpace.dbValue)
					.ratingSpace(viewModel.ratingSpace)
					.branch(viewModel.selectedBranchValue)
					.state(state)
				if (peek) builder.peek()
				router.openReader(builder.build())
			}
			when (viewModel.getChapterOpenMode(item.chapter.id)) {
				ChaptersPagesViewModel.ChapterOpenMode.NORMAL -> openReader(false)
				ChaptersPagesViewModel.ChapterOpenMode.ASK -> showChapterJumpDialog(
					activity = this@DetailsExpressiveActivity,
					onPeek = { openReader(true) },
					onMoveProgress = { openReader(false) },
					onDisable = { viewModel.disableChapterJumpDialog() },
				)
			}
		}
	}

	private fun onContentScroll(scrollY: Int) {
		contentAtTop = scrollY <= 0
		updateSwipeRefreshEnabled()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		topInset.intValue = bars.top
		bottomInset.intValue = bars.bottom
		viewBinding.appbar.updatePadding(top = bars.top)
		viewBinding.swipeRefreshLayout.setProgressViewOffset(false, bars.top, bars.top + 180)
		return insets
	}

	private fun loadNote(): String? = notesPreferences
		.getString(viewModel.mangaId.toString(), null)
		?.trim()
		?.takeIf { it.isNotEmpty() }

	private fun saveNote(value: String?) {
		val space = viewModel.migrationSpace
		if (space == null) {
			Toast.makeText(this, R.string.note_space_expired, Toast.LENGTH_SHORT).show()
			return
		}
		val note = value?.trim()?.takeIf { it.isNotEmpty() }
		val access = viewModel.bookmarkAccess
		val id = viewModel.mangaId
		lifecycleScope.launch {
			try {
				database.withTransaction {
					access.checkActive()
					val notes = database.getReadingNotesDao()
					if (space == FavouriteSpace.NORMAL && notes.find(id, "", "", access.id) == null) {
						loadNote()?.let { notes.restore(org.koitharu.kotatsu.details.data.ReadingNoteEntity(id, "", "", access.id, it, 0, 0)) }
					}
					notes.edit(id, "", "", access.id, note)
					access.checkActive()
				}
			} catch (e: kotlinx.coroutines.CancellationException) {
				if (access.valid()) throw e
				Toast.makeText(this@DetailsExpressiveActivity, R.string.note_space_expired, Toast.LENGTH_SHORT).show()
			}
		}
	}

	private fun showChapterRenameDialog(item: ChapterListItem) {
		val currentName = viewModel.mangaDetails.value?.renameableChapterFile(item)?.nameWithoutExtension ?: return
		val input = EditText(this).apply {
			setSingleLine(true)
			inputType = InputType.TYPE_CLASS_TEXT
			setText(currentName)
			selectAll()
		}
		val dialog = buildAlertDialog(this) {
			setTitle(R.string.rename_chapter_download)
			setView(input)
			setPositiveButton(R.string.done, null)
			setNegativeButton(android.R.string.cancel, null)
		}
		dialog.show()
		dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
			val name = input.text.toString()
			if (org.koitharu.kotatsu.local.data.chapterDownloadStem(name) == null) {
				input.error = getString(R.string.invalid_chapter_download_name)
			} else {
				dialog.dismiss()
				viewModel.renameChapterDownload(item, name)
			}
		}
		input.requestFocus()
		dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
	}

	private fun showNoteDialog() {
		if (viewModel.migrationSpace == null) {
			Toast.makeText(this, R.string.note_space_expired, Toast.LENGTH_SHORT).show()
			return
		}
		val input = EditText(this).apply {
			setText(mangaNote.value.orEmpty())
			setSelection(text.length)
			minLines = 3
			maxLines = 8
			gravity = Gravity.TOP or Gravity.START
			inputType = InputType.TYPE_CLASS_TEXT or
				InputType.TYPE_TEXT_FLAG_MULTI_LINE or
				InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
			setHorizontallyScrolling(false)
		}
		val dialog = buildAlertDialog(this) {
			setTitle(R.string.reading_note_title)
			setView(input)
			setPositiveButton(android.R.string.ok) { _, _ -> saveNote(input.text?.toString()) }
			setNegativeButton(android.R.string.cancel, null)
			if (!mangaNote.value.isNullOrBlank()) {
				setNeutralButton(R.string.delete) { _, _ -> saveNote(null) }
			}
		}
		dialog.show()
		noteDialog = dialog
		dialog.setOnDismissListener { if (noteDialog === dialog) noteDialog = null }
		input.requestFocus()
		dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
	}

	private class PrefetchObserver(
		private val context: android.content.Context,
	) : kotlinx.coroutines.flow.FlowCollector<List<ChapterListItem>?> {
		private var isCalled = false
		override suspend fun emit(value: List<ChapterListItem>?) {
			if (value.isNullOrEmpty() || isCalled) return
			isCalled = true
			val item = value.find { it.isCurrent } ?: value.first()
			MangaPrefetchService.prefetchPages(context, item.chapter)
		}
	}

	private companion object {
		const val NOTES_PREFERENCES = "manga_notes"
		const val PRIVATE_FAVOURITE_DIALOG_TAG = "private_favourite_dialog"
	}
}

