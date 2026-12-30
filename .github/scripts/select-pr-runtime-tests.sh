#!/usr/bin/env bash
set -euo pipefail

# Select the smallest Android runtime suite that covers the PR diff.
# Input paths are read from stdin. Use --full for the repository-wide runtime suite.

FULL=false
SELF_TEST=false
CLASSIFY=false
DIFF=false
POLICY=false
for arg in "$@"; do
  case "$arg" in
    --full) FULL=true ;;
    --self-test) SELF_TEST=true ;;
    --diff) DIFF=true ;;
    --classify) CLASSIFY=true ;;
    --policy) POLICY=true ;;
    *) echo "Unknown argument: $arg" >&2; exit 64 ;;
  esac
done

CLASSES=()
RUN_RUNTIME_ISOLATION=false
RUN_MIGRATION_PERSISTENCE=false
REQUIRE_FULL=false
MAPPED=false

add_class() {
  local candidate="$1"
  local existing
  for existing in "${CLASSES[@]:-}"; do
    [[ "$existing" == "$candidate" ]] && return 0
  done
  CLASSES+=("$candidate")
}

add_exhentai_presence_migration_test() {
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/core/db/ExhentaiPresenceMigrationTest.kt ]]; then
    add_class org.koitharu.kotatsu.core.db.ExhentaiPresenceMigrationTest
  fi
}

add_sync_suite() {
  add_class org.koitharu.kotatsu.sync.data.GoogleDriveAuthRecoveryTest
  add_class org.koitharu.kotatsu.sync.data.SyncSettingsAuthStateTest
  add_class org.koitharu.kotatsu.sync.ui.BrowserDriveAuthCallbackRoutingTest
  MAPPED=true
}

add_tracker_suite() {
  add_class org.koitharu.kotatsu.details.ui.TrackerPeopleSectionTest
  add_class org.koitharu.kotatsu.scrobbling.common.data.TrackerDetailsSessionTest
  add_class org.koitharu.kotatsu.details.ui.TrackerRecommendationSectionTest
  add_class org.koitharu.kotatsu.details.domain.TrackerRecommendationMappingTest
  add_class org.koitharu.kotatsu.details.domain.FavouriteReleasePredictionsTest
  add_class org.koitharu.kotatsu.details.ui.prediction.ReleasePredictionHeaderTest
  add_class org.koitharu.kotatsu.details.ui.prediction.ChapterReleasePredictionSheetTest
  add_class org.koitharu.kotatsu.details.domain.DetailsLiveLocalStateTest
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/details/ui/MangaNoteCardUiTest.kt ]]; then
    add_class org.koitharu.kotatsu.details.ui.MangaNoteCardUiTest
  fi
  MAPPED=true
}

add_mangaupdates_suite() {
  add_class org.koitharu.kotatsu.scrobbling.mangaupdates.data.MangaUpdatesRepositoryTest
  add_class org.koitharu.kotatsu.scrobbling.mangaupdates.data.MangaUpdatesSessionStoreTest
  add_class org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivityTest
  MAPPED=true
}

add_reader_custom_tint_suite() {
  add_class org.koitharu.kotatsu.reader.domain.ReaderCustomTintRuntimeTest
  add_class org.koitharu.kotatsu.reader.domain.ReaderTileFailureRegressionTest
  MAPPED=true
}

add_verbose_diagnostics_suite() {
  add_class org.koitharu.kotatsu.core.logs.AppLoggerStopRecoveryRuntimeTest
  add_class org.koitharu.kotatsu.download.domain.DownloadDiagnosticPrivacyRuntimeTest
  MAPPED=true
}

add_migration_suite() {
  add_class org.koitharu.kotatsu.alternatives.domain.LosslessMigrationTransferRegressionTest
  add_class org.koitharu.kotatsu.alternatives.domain.SimpleMigrationTransferRegressionTest
  add_class org.koitharu.kotatsu.alternatives.domain.LosslessMigrationCopyRegressionTest
  add_class org.koitharu.kotatsu.alternatives.domain.ProfileMigrationPersistenceRegressionTest
  add_class org.koitharu.kotatsu.alternatives.domain.MigrationNonRoomDurabilityRegressionTest
  add_class org.koitharu.kotatsu.settings.sources.migration.MigrationBatchControlsTest
  add_class org.koitharu.kotatsu.settings.sources.migration.MigrationFlowScreenTest
  add_class org.koitharu.kotatsu.settings.sources.migration.MigrationLandingScreenTest
  add_class org.koitharu.kotatsu.alternatives.domain.MigrationBatchVisibilityTest
  RUN_MIGRATION_PERSISTENCE=true
  MAPPED=true
}

add_local_download_suite() {
  add_class org.koitharu.kotatsu.download.DownloadFixRegressionTest
  add_class org.koitharu.kotatsu.local.data.FastDownloadedNovelResolutionTest
  add_class org.koitharu.kotatsu.download.domain.maintenance.DownloadMaintenanceRegressionTest
  add_class org.koitharu.kotatsu.download.domain.maintenance.DownloadIndexCoverSafetyTest
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/local/data/ExhentaiImportedComicInfoTest.kt ]]; then
    add_class org.koitharu.kotatsu.local.data.ExhentaiImportedComicInfoTest
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/local/domain/ExhentaiTitleDownloadCompatibilityTest.kt ]]; then
    add_class org.koitharu.kotatsu.local.domain.ExhentaiTitleDownloadCompatibilityTest
  fi
  add_class org.koitharu.kotatsu.settings.DownloadMaintenanceSettingsTest
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/DownloadDestinationSettingsTest.kt ]]; then
    add_class org.koitharu.kotatsu.settings.DownloadDestinationSettingsTest
  fi
  add_class org.koitharu.kotatsu.favourites.domain.DownloadedLocalStateTest
  add_class org.koitharu.kotatsu.local.data.LocalChapterDeleteStateTest
  add_class org.koitharu.kotatsu.local.files.DeviceFilesTest
  add_class org.koitharu.kotatsu.details.domain.DetailsLiveLocalStateTest
  add_exhentai_presence_migration_test
  MAPPED=true
}

add_local_reader_suite() {
  # Reader/SAF-specific regression tests; unrelated local/download edits keep the lighter suite.
  add_class org.koitharu.kotatsu.local.library.SmartLocalCoverPipelineTest
  MAPPED=true
}

add_discovery_suite() {
  add_class org.koitharu.kotatsu.discovery.DiscoveryCatalogUiTest
  add_class org.koitharu.kotatsu.discovery.CatalogReadingBridgeTest
  add_class org.koitharu.kotatsu.discovery.DiscoveryNavigationRuntimeTest
  add_class org.koitharu.kotatsu.discovery.DiscoverySearchBarOwnershipRuntimeTest
  MAPPED=true
}

add_database_suite() {
  add_class org.koitharu.kotatsu.core.db.ChapterPersistenceRegressionTest
  add_exhentai_presence_migration_test
  MAPPED=true
}

add_history_visual_suite() {
  # History-specific real View/locale/theme runtime acceptance.
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/history/ui/HistoryAccordionVisualRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.history.ui.HistoryAccordionVisualRuntimeTest
  fi
}

add_history_suite() {
  # Performance benchmark is standalone/manual, not PR runtime coverage.
  add_class org.koitharu.kotatsu.history.data.PrivateHistoryIsolationRuntimeTest
  add_history_visual_suite
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/history/ui/HistoryCoverABRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.history.ui.HistoryCoverABRuntimeTest
  fi
  MAPPED=true
}

add_runtime_pack_suite() {
  RUN_RUNTIME_ISOLATION=true
  MAPPED=true
}

add_backup_suite() {
  add_class org.koitharu.kotatsu.backup.local.LocalBackupIdentityTest
  MAPPED=true
}

add_onboarding_suite() {
  add_class org.koitharu.kotatsu.main.ui.welcome.OnboardingAppearanceIntegrationTest
  MAPPED=true
}

add_category_sets_data_suite() {
  add_class org.koitharu.kotatsu.core.db.CategorySetsMigrationTest
  add_class org.koitharu.kotatsu.favourites.CategorySetsRuntimeTest
  MAPPED=true
}

add_category_sets_ui_suite() {
  add_category_sets_data_suite
  add_class org.koitharu.kotatsu.favourites.ui.CategorySetsUiTest
}

add_full_suite() {
  # Preserve the pre-refactor full-runtime class order. New optional mapped tests
  # are appended only when their source exists in the exact PR head.
  add_class org.koitharu.kotatsu.sync.data.GoogleDriveAuthRecoveryTest
  add_class org.koitharu.kotatsu.sync.data.SyncSettingsAuthStateTest
  add_class org.koitharu.kotatsu.sync.ui.BrowserDriveAuthCallbackRoutingTest
  add_class org.koitharu.kotatsu.details.ui.TrackerPeopleSectionTest
  add_class org.koitharu.kotatsu.scrobbling.common.data.TrackerDetailsSessionTest
  add_class org.koitharu.kotatsu.core.db.ChapterPersistenceRegressionTest
  add_class org.koitharu.kotatsu.backup.local.LocalBackupIdentityTest
  add_class org.koitharu.kotatsu.details.ui.TrackerRecommendationSectionTest
  add_class org.koitharu.kotatsu.details.domain.TrackerRecommendationMappingTest
  add_class org.koitharu.kotatsu.scrobbling.mangaupdates.data.MangaUpdatesRepositoryTest
  add_class org.koitharu.kotatsu.scrobbling.mangaupdates.data.MangaUpdatesSessionStoreTest
  add_class org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivityTest
  add_class org.koitharu.kotatsu.alternatives.domain.LosslessMigrationTransferRegressionTest
  add_class org.koitharu.kotatsu.alternatives.domain.SimpleMigrationTransferRegressionTest
  add_class org.koitharu.kotatsu.alternatives.domain.LosslessMigrationCopyRegressionTest
  add_class org.koitharu.kotatsu.alternatives.domain.ProfileMigrationPersistenceRegressionTest
  add_class org.koitharu.kotatsu.alternatives.domain.MigrationNonRoomDurabilityRegressionTest
  add_class org.koitharu.kotatsu.settings.sources.migration.MigrationBatchControlsTest
  add_class org.koitharu.kotatsu.settings.sources.migration.MigrationFlowScreenTest
  add_class org.koitharu.kotatsu.settings.sources.migration.MigrationLandingScreenTest
  add_class org.koitharu.kotatsu.alternatives.domain.MigrationBatchVisibilityTest
  add_class org.koitharu.kotatsu.local.data.FastDownloadedNovelResolutionTest
  add_class org.koitharu.kotatsu.local.library.SmartLocalCoverPipelineTest
  add_class org.koitharu.kotatsu.details.domain.FavouriteReleasePredictionsTest
  add_class org.koitharu.kotatsu.details.ui.prediction.ReleasePredictionHeaderTest
  add_class org.koitharu.kotatsu.details.ui.prediction.ChapterReleasePredictionSheetTest
  add_class org.koitharu.kotatsu.download.domain.maintenance.DownloadMaintenanceRegressionTest
  add_class org.koitharu.kotatsu.download.domain.maintenance.DownloadIndexCoverSafetyTest
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/local/data/ExhentaiImportedComicInfoTest.kt ]]; then
    add_class org.koitharu.kotatsu.local.data.ExhentaiImportedComicInfoTest
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/local/domain/ExhentaiTitleDownloadCompatibilityTest.kt ]]; then
    add_class org.koitharu.kotatsu.local.domain.ExhentaiTitleDownloadCompatibilityTest
  fi
  add_class org.koitharu.kotatsu.settings.DownloadMaintenanceSettingsTest
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/DownloadDestinationSettingsTest.kt ]]; then
    add_class org.koitharu.kotatsu.settings.DownloadDestinationSettingsTest
  fi
  add_class org.koitharu.kotatsu.favourites.domain.DownloadedLocalStateTest
  add_class org.koitharu.kotatsu.local.data.LocalChapterDeleteStateTest
  add_class org.koitharu.kotatsu.local.files.DeviceFilesTest
  add_class org.koitharu.kotatsu.details.domain.DetailsLiveLocalStateTest
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/details/ui/MangaNoteCardUiTest.kt ]]; then
    add_class org.koitharu.kotatsu.details.ui.MangaNoteCardUiTest
  fi
  add_class org.koitharu.kotatsu.discovery.DiscoveryCatalogUiTest
  add_class org.koitharu.kotatsu.discovery.CatalogReadingBridgeTest
  add_class org.koitharu.kotatsu.discovery.DiscoveryNavigationRuntimeTest
  add_class org.koitharu.kotatsu.discovery.DiscoverySearchBarOwnershipRuntimeTest
  add_class org.koitharu.kotatsu.core.db.CategorySetsMigrationTest
  add_class org.koitharu.kotatsu.favourites.CategorySetsRuntimeTest
  add_class org.koitharu.kotatsu.favourites.ui.CategorySetsUiTest
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/reader/domain/ReaderCustomTintRuntimeTest.kt ]]; then
    add_reader_custom_tint_suite
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/sources/KotatsuSourceManagementScreenTest.kt ]]; then
    add_class org.koitharu.kotatsu.settings.sources.KotatsuSourceManagementScreenTest
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/core/image/KotatsuCoverNetworkTest.kt ]]; then
    add_class org.koitharu.kotatsu.core.image.KotatsuCoverNetworkTest
  fi

  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/main/ui/welcome/OnboardingAppearanceIntegrationTest.kt ]]; then
    add_onboarding_suite
  fi

  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/history/data/PrivateHistoryIsolationRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.history.data.PrivateHistoryIsolationRuntimeTest
  fi

  add_history_visual_suite

  # Include the searchable Group picker in full Android 15 regression coverage.
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/favourites/groups/ui/LibraryGroupAddMembersRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupAddMembersRuntimeTest
  fi

  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/history/ui/HistoryCoverABRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.history.ui.HistoryCoverABRuntimeTest
  fi

  # Execute scoped View-palette regressions in full Android 15 runs when present.
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/core/ui/dialog/ModernConfirmationDialogColorsTest.kt ]]; then
    add_class org.koitharu.kotatsu.core.ui.dialog.ModernConfirmationDialogColorsTest
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/reader/ui/config/ModernReaderSheetChromeProbeTest.kt ]]; then
    add_class org.koitharu.kotatsu.reader.ui.config.ModernReaderSheetChromeProbeTest
  fi

  # Measure actual grouped Global Search rows on narrow screens and large font scales.
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/search/ui/GlobalSearchGeometryRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.search.ui.GlobalSearchGeometryRuntimeTest
  fi

  # Exercise session retention, cancellation and visibility on the real Android runtime.
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/search/ui/UnifiedSearchSessionRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.search.ui.UnifiedSearchSessionRuntimeTest
  fi

  # Enforce launcher widget palette compatibility on Android 15 when the test exists.
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/widget/common/ModernWidgetThemeRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.widget.common.ModernWidgetThemeRuntimeTest
  fi

  # Full runs must also execute the download ownership/offline boundary regressions.
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/download/DownloadFixRegressionTest.kt ]]; then
    add_class org.koitharu.kotatsu.download.DownloadFixRegressionTest
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/explore/ui/SourceOverviewSkeletonTest.kt ]]; then
    add_class org.koitharu.kotatsu.explore.ui.SourceOverviewSkeletonTest
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/favourites/ui/FavouritesTitleNavigationTest.kt ]]; then
    add_class org.koitharu.kotatsu.favourites.ui.FavouritesTitleNavigationTest
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/favourites/ui/CategorySelectedOverlayTest.kt ]]; then
    add_class org.koitharu.kotatsu.favourites.ui.CategorySelectedOverlayTest
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/WhatsNewRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewRuntimeTest
  fi
  add_verbose_diagnostics_suite
  add_exhentai_presence_migration_test
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/mihon/MihonNovelIdentityRuntimeTest.kt ]]; then
    add_class org.koitharu.kotatsu.mihon.MihonNovelIdentityRuntimeTest
  fi

  # Keep these in the full inventory only. A source change must cover its own tests.
  add_class org.koitharu.kotatsu.bookmarks.domain.ChapterSwipeBookmarkRuntimeTest
  add_class org.koitharu.kotatsu.core.cache.ChapterPageMetadataCacheTest
  add_class org.koitharu.kotatsu.core.db.BookmarkOriginMigrationTest
  add_class org.koitharu.kotatsu.core.db.ChapterProgressMigrationTest
  add_class org.koitharu.kotatsu.core.db.MangaDatabaseTest
  add_class org.koitharu.kotatsu.core.network.vpn.lab.VpnRouteRuntimeTest
  add_class org.koitharu.kotatsu.core.network.vpn.lab.EmulatorRadiosTest
  add_class org.koitharu.kotatsu.core.os.AppShortcutManagerTest
  add_class org.koitharu.kotatsu.core.ui.SplashThemeResourcesTest
  add_class org.koitharu.kotatsu.core.ui.widgets.SlidingBottomNavigationViewTest
  add_class org.koitharu.kotatsu.core.util.ext.PreferencesFlowTest
  add_class org.koitharu.kotatsu.core.util.ext.ZipUriReservedCharactersTest
  add_class org.koitharu.kotatsu.details.data.ChapterProgressRuntimeTest
  add_class org.koitharu.kotatsu.details.ui.ChapterGroupingPreferencesTest
  add_class org.koitharu.kotatsu.details.ui.ChapterPersonalIdentityRegressionTest
  add_class org.koitharu.kotatsu.details.ui.ChapterRangeHeaderContrastTest
  add_class org.koitharu.kotatsu.details.ui.DetailsEntryAdmissionRuntimeTest
  add_class org.koitharu.kotatsu.discovery.DiscoveryResponsiveUiTest
  add_class org.koitharu.kotatsu.discovery.MALCatalogDetailsUiTest
  add_class org.koitharu.kotatsu.explore.ui.ExplorePrivatePaletteRuntimeTest
  add_class org.koitharu.kotatsu.favourites.ui.SystemFavouriteCategoryLabelTest
  add_class org.koitharu.kotatsu.filter.data.SavedFiltersRepositoryTest
  add_class org.koitharu.kotatsu.history.data.HistoryContentSectionRuntimeTest
  add_class org.koitharu.kotatsu.image.ui.CoverBorderRequestTokenTest
  add_class org.koitharu.kotatsu.local.data.output.DownloadedNovelRoundTripProbeTest
  add_class org.koitharu.kotatsu.local.library.LocalBulkPersistenceTest
  add_class org.koitharu.kotatsu.remotelist.ui.CatalogViewportTest
  add_class org.koitharu.kotatsu.scrobbling.discord.DiscordBinderTest
  add_class org.koitharu.kotatsu.settings.PrivateSanctuaryHostRuntimeTest
  add_class org.koitharu.kotatsu.settings.PrivateSanctuaryRuntimeTest
  add_class org.koitharu.kotatsu.settings.about.AboutProjectCommunityTest
  add_class org.koitharu.kotatsu.settings.appearance.MangaDetailsPreviewNavigationTest
  add_class org.koitharu.kotatsu.settings.backup.AppBackupAgentTest
  add_class org.koitharu.kotatsu.settings.discord.DiscordConnectionColorsTest
  add_class org.koitharu.kotatsu.tracker.domain.FeedNotificationReadStateRuntimeTest

  RUN_RUNTIME_ISOLATION=true
  RUN_MIGRATION_PERSISTENCE=true
  MAPPED=true
}

plan_path() {
  local path="$1"
  case "$path" in
    app/src/main/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/DossierTabsModel.kt|app/src/main/res/values/whats_new_dossier.xml|app/src/main/res/values-in/whats_new_dossier.xml|app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/WhatsNewRuntimeTest.kt)
      # WhatsNewDossier consumes dossierTabs and these labels. The test
      # exercises the popup, tab switching, archive and settings navigation.
      add_class org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewRuntimeTest
      MAPPED=true ;;

    app/src/main/kotlin/org/koitharu/kotatsu/main/ui/welcome/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/main/ui/welcome/*)
      add_onboarding_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/local/library/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/local/library/*|app/src/main/kotlin/org/koitharu/kotatsu/local/data/input/LocalPdfCache.kt)
      add_local_download_suite
      add_local_reader_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/details/ui/pager/pages/MangaPageFetcher.kt)
      add_tracker_suite
      add_local_reader_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/reader/domain/PageLoader.kt|app/src/main/kotlin/org/koitharu/kotatsu/picker/ui/page/PagePickerViewModel.kt)
      add_local_reader_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/reader/domain/ReaderColorFilter.kt|app/src/main/kotlin/org/koitharu/kotatsu/reader/domain/ReaderCustomTint.kt|app/src/main/kotlin/org/koitharu/kotatsu/reader/ui/colorfilter/*|app/src/main/kotlin/org/koitharu/kotatsu/reader/ui/pager/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/reader/domain/ReaderCustomTintRuntimeTest.kt|app/src/androidTest/kotlin/org/koitharu/kotatsu/reader/domain/ReaderTileFailureRegressionTest.kt)
      add_reader_custom_tint_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/core/logs/AppLogger.kt|app/src/main/kotlin/org/koitharu/kotatsu/core/logs/VerboseLogStore.kt|app/src/main/kotlin/org/koitharu/kotatsu/core/diagnostics/*|app/src/main/kotlin/org/koitharu/kotatsu/reader/domain/ReaderDiagnostics.kt|app/src/androidTest/kotlin/org/koitharu/kotatsu/core/logs/AppLoggerStopRecoveryRuntimeTest.kt)
      add_verbose_diagnostics_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/download/domain/DownloadObservation.kt|app/src/main/kotlin/org/koitharu/kotatsu/download/ui/worker/DownloadTask.kt|app/src/main/kotlin/org/koitharu/kotatsu/download/ui/worker/DownloadWorker.kt|app/src/androidTest/kotlin/org/koitharu/kotatsu/download/domain/DownloadDiagnosticPrivacyRuntimeTest.kt)
      add_local_download_suite
      add_verbose_diagnostics_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/history/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/history/*)
      add_history_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/sync/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/sync/*)
      add_sync_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/scrobbling/mangaupdates/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/scrobbling/mangaupdates/*)
      add_mangaupdates_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/scrobbling/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/scrobbling/*|app/src/main/kotlin/org/koitharu/kotatsu/details/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/details/*)
      add_tracker_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/alternatives/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/alternatives/*|app/src/main/kotlin/org/koitharu/kotatsu/settings/sources/migration/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/sources/migration/*)
      add_migration_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/download/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/download/*|app/src/main/kotlin/org/koitharu/kotatsu/local/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/local/*|app/src/main/kotlin/org/koitharu/kotatsu/settings/DownloadMaintenanceSettings*|app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/DownloadMaintenanceSettings*|app/src/main/kotlin/org/koitharu/kotatsu/settings/DownloadDestinationAvailability.kt|app/src/main/kotlin/org/koitharu/kotatsu/settings/DownloadsSettingsFragment.kt|app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/DownloadDestinationSettingsTest.kt)
      add_local_download_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/discovery/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/discovery/*)
      add_discovery_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/favourites/ui/container/FavouritesTabConfigurationStrategy.kt|app/src/main/kotlin/org/koitharu/kotatsu/core/ui/MiyorareHeaderLayouts.kt|app/src/androidTest/kotlin/org/koitharu/kotatsu/favourites/ui/CategorySelectedOverlayTest.kt)
      add_class org.koitharu.kotatsu.favourites.ui.CategorySelectedOverlayTest
      MAPPED=true ;;

    app/src/main/kotlin/org/koitharu/kotatsu/favourites/ui/sets/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/favourites/ui/CategorySetsUiTest.kt|app/src/androidTest/kotlin/org/koitharu/kotatsu/favourites/CategorySetsRuntimeTest.kt|app/src/main/kotlin/org/koitharu/kotatsu/favourites/data/CategorySet*|app/src/main/kotlin/org/koitharu/kotatsu/core/db/migrations/CategorySetsSchema.kt|app/src/main/kotlin/org/koitharu/kotatsu/core/db/migrations/Migration49To50.kt)
      add_category_sets_ui_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/backup/local/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/backup/local/*)
      add_backup_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/core/db/DatabasePrePopulateCallback.kt)
      add_database_suite
      add_category_sets_data_suite ;;

    app/src/main/kotlin/org/koitharu/kotatsu/core/db/*|app/src/androidTest/kotlin/org/koitharu/kotatsu/core/db/*)
      add_database_suite ;;

    kotatsu-runtime/*|kotatsu-runtime-fixture/*|app/src/main/kotlin/org/koitharu/kotatsu/tsuki/runtime/*)
      add_runtime_pack_suite ;;

    build.gradle*|settings.gradle*|gradle/*|gradle.properties|buildSrc/*|.github/workflows/pr-compile-unit-check.yml|.github/scripts/select-pr-runtime-tests.sh)
      REQUIRE_FULL=true ;;

    *) ;;
  esac
}

emit_plan() {
  local mode="$1"
  local joined=""
  if ((${#CLASSES[@]})); then
    local IFS=,
    joined="${CLASSES[*]}"
  fi
  printf 'mode=%s\n' "$mode"
  printf 'classes=%s\n' "$joined"
  printf 'run_runtime_isolation=%s\n' "$RUN_RUNTIME_ISOLATION"
  printf 'run_migration_persistence=%s\n' "$RUN_MIGRATION_PERSISTENCE"
}

changed_tests_covered() {
  local path
  local -a tests=()
  for path in "$@"; do
    case "$path" in
      app/src/androidTest/*.kt|app/src/androidTest/*.java) tests+=("$path") ;;
    esac
  done
  if ((${#tests[@]})); then
    emit_plan targeted | python3 .github/scripts/check_android_runtime_inventory.py "${tests[@]}"
  fi
}

plan_from_paths() {
  local full="$1"; shift
  CLASSES=()
  RUN_RUNTIME_ISOLATION=false
  RUN_MIGRATION_PERSISTENCE=false
  REQUIRE_FULL=false
  MAPPED=false

  if [[ "$full" == true ]]; then
    add_full_suite
    emit_plan full | python3 .github/scripts/check_android_runtime_inventory.py || return 1
    emit_plan full
    return 0
  fi

  local path
  for path in "$@"; do
    [[ -n "$path" ]] && plan_path "$path"
  done

  if [[ "$REQUIRE_FULL" == true ]]; then
    echo "Runtime selection touched shared CI/build infrastructure; use ci:runtime-full." >&2
    return 2
  fi
  if [[ "$MAPPED" != true ]]; then
    echo "ci:runtime-required has no targeted runtime mapping for this diff; add a mapping or use ci:runtime-full." >&2
    return 3
  fi
  changed_tests_covered "$@" || return 2
  emit_plan targeted
}

# Both jobs read the same two trees. Disable rename detection so both sides of
# a move stay visible. Even a move into an allowed path requires the full plan.
diff_paths() {
  local rows meta path status=0
  if ! rows="$(git diff --no-renames --raw "$BASE_SHA" "$HEAD_SHA" --)"; then
    echo 'Full Android: cannot read the complete diff.' >&2
    return 1
  fi
  while IFS=$'\t' read -r meta path; do
    if [[ ! "$path" =~ ^[A-Za-z0-9_./+-]+$ ]]; then
      echo 'Full Android: empty diff or unsupported path encoding.' >&2
      return 1
    fi
    printf '%s\n' "$path"
    if [[ "$meta" != ':100644 100644 '*" M" && "$meta" != ':100755 100755 '*" M" ]]; then
      echo "Full Android: structural change (add/delete/move/type/mode) — $path" >&2
      status=1
    fi
  done <<< "$rows"
  return "$status"
}

# These files are dedicated to the What's New panel. A new key, alias,
# formatted string, style or other resource is outside the label-only mapping.
dossier_labels_only() {
  python3 - "$1" "${BASE_SHA:-}" <<'PY'
from pathlib import Path
import re
import subprocess
import sys

path, base = sys.argv[1:]
keys = ("identity", "highlights", "details", "more", "close")
body = "".join(r'\s*<string name="whats_new_dossier_' + key + r'">[\w -]+</string>' for key in keys)
pattern = r'<\?xml version="1\.0" encoding="utf-8"\?>\s*<resources>' + body + r'\s*</resources>\s*'
try:
    versions = [Path(path).read_text(encoding="utf-8")]
    if base:
        # Removing a shared key or style must not look like a label edit.
        versions.append(subprocess.check_output(["git", "show", f"{base}:{path}"],
                                                stderr=subprocess.DEVNULL).decode("utf-8"))
except (OSError, UnicodeError, subprocess.CalledProcessError):
    sys.exit(1)
sys.exit(0 if all(re.fullmatch(pattern, text) for text in versions) else 1)
PY
}

# A legacy candidate class list is not proof that a production diff is local.
# Only homogeneous changes to explicitly reviewed files may run less than full.
classify_paths() {
  local path category family="" run=true full=true
  for path in "$@"; do
    if [[ ! "$path" =~ ^[A-Za-z0-9_./+-]+$ ]]; then
      echo 'Full Android: empty or malformed path.' >&2
      family=full
      break
    fi
    case "$path" in
      README.md|SECURITY.md|docs/release-continuity.md|docs/validation-apk.md)
        category=documentation ;;
      app/src/test/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/DossierTabsTest.kt|app/src/test/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/DossierColorsTest.kt)
        category=jvm-only ;;
      app/src/main/res/values/whats_new_dossier.xml|app/src/main/res/values-in/whats_new_dossier.xml)
        category=dossier-labels
        dossier_labels_only "$path" || category=unverified-resource ;;
      app/src/main/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/DossierTabsModel.kt)
        category=dossier-tabs ;;
      app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/WhatsNewRuntimeTest.kt)
        category=dossier-instrumentation ;;
      .github/*) category=ci-infrastructure ;;
      *gradle*|buildSrc/*|*/AndroidManifest.xml|*proguard*) category=build ;;
      extensions/*|kotatsu-runtime*/*) category=runtime-pack ;;
      */discovery/*|*/reader/*|*/core/*|*/local/*|*/backup/*|*/sync/*|*/download/*|*/tracker/*|*/favourites/*|*/res/*)
        category=shared-runtime ;;
      *) category=unmapped ;;
    esac
    echo "Android risk [$category] $path" >&2
    if [[ -n "$family" && "$category" != "$family" ]]; then
      echo 'Full Android: mixed change categories.' >&2
      family=full
      break
    fi
    family="$category"
  done
  case "$family" in
    documentation|jvm-only) run=false; full=false ;;
    dossier-*)
      if [[ -s app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/WhatsNewRuntimeTest.kt ]] &&
          plan_from_paths false "$@" >/dev/null; then
        full=false
      else
        echo 'Full Android: targeted coverage unavailable.' >&2
      fi ;;
    *) echo 'Full Android: shared, unknown or incomplete change set.' >&2 ;;
  esac
  printf 'run_runtime=%s\nfull=%s\n' "$run" "$full"
}

# PR event policy is based on current labels and draft state, not the event's
# changed-label payload. Therefore labeled/unlabeled/synchronize/reopened
# resolve identically for the same PR state.
resolve_policy() {
  local run="$1" full="$2" draft="$3" required="$4" force_full="$5" mapped="$6" user_issue="$7" theme="$8" owner="${9:-false}"
  local v
  for v in "$run" "$full" "$draft" "$required" "$force_full" "$mapped" "$user_issue" "$theme" "$owner"; do
    [[ "$v" == true || "$v" == false ]] || return 2
  done
  if [[ "$user_issue" == true || "$theme" == true ]]; then
    required=true
  fi
  if [[ "$force_full" == true ]]; then
    run=true; full=true
  elif [[ "$required" == true ]]; then
    run=true
    [[ "$mapped" == true ]] || full=true
  fi
  if [[ "$draft" == true && "$required" == false && "$force_full" == false ]]; then
    run=false; full=false
  elif [[ "$full" == true ]]; then
    run=true
  fi
  printf 'run_runtime=%s\nfull=%s\n' "$run" "$full"
}

policy_self_test() {
  local got expected
  policy_check() {
    got="$(resolve_policy "$1" "$2" "$3" "$4" "$5" "$6" "${9:-false}" "${10:-false}" "${11:-false}")"
    expected="$(printf 'run_runtime=%s\nfull=%s' "$7" "$8")"
    [[ "$got" == "$expected" ]] || { echo "Policy mismatch: $got != $expected" >&2; return 1; }
  }
  # File changes, including docs-only, mapped, and unknown paths.
  policy_check false false false false false false false false
  policy_check true false false false false true true false
  policy_check true true false false false false true true
  policy_check true true true false false false false false
  # Label additions/removals, including priority of full over required.
  policy_check false false false true false false true true
  policy_check true false false true false true true false
  policy_check false false false false true false true true
  policy_check true false false true true true true true
  policy_check false false false false false false false false
  # Owner labels cannot downgrade the diff on ready PRs. Draft scheduling stays unchanged.
  policy_check true true false false false false true true false false true
  policy_check true false true false false true false false false false true
  policy_check false false false false false false false false false false true
  # Explicit heavy labels request runtime even on draft PRs.
  policy_check true false false true false true true false false false true
  policy_check false false true false true false true true false false true
  policy_check true true false false false false true true true false true
  policy_check false false true false false false true true false true true
  # Explicit label precedence on draft and ready PRs, including reversions.
  # Args: path_run path_full draft required full_override mapped expected_run expected_full user theme owner
  policy_check false false true false false true true false false true true
  policy_check false false true false false false true true true false true
  policy_check false false true true false true true false false false true
  policy_check false false true false true true true true false false true
  policy_check true false false false false true true false false false true
  policy_check true false false false false true true false false false false
  # Documentation-only PRs must run Android Runtime for either mandatory label.
  policy_check false false false false false false true true true false
  policy_check false false false false false false true true false true
  policy_check false false true false false false true true true false
  policy_check false false true false false false true true false true
  # Draft and ready_for_review event transitions.
  policy_check true false true false false true false false
  policy_check true false false false false true true false
  policy_check false false true true false false true true
  policy_check false false true false true false true true
  # Same PR state on opened, synchronize, reopened, labeled, unlabeled:
  # the resolver has no event-dependent branch.
  if resolve_policy invalid false false false false false false false >/dev/null 2>&1; then return 1; fi
  echo 'Runtime label/event policy self-test: PASS'
}

classify_self_test() {
  local result
  result="$(classify_paths README.md docs/validation-apk.md)"
  [[ "$result" == "$(printf 'run_runtime=false\nfull=false')" ]]
  # Source Pack and CI changes always require full Android.
  local path
  for path in extensions/miyorare-sources/multi-upstream.json \
              extensions/miyorare-sources/packs.json \
              extensions/miyorare-sources/tools/verify_multi_upstream.py \
              extensions/miyorare-sources/overlays/gekkoushi/all/Foo.kt; do
    result="$(classify_paths "$path")"
    [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  done
  result="$(classify_paths extensions/miyorare-sources/packs.json extensions/miyorare-sources/tools/prepare_pack.py)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  # Include standalone Source Pack workflows.
  for path in .github/workflows/miyorare-source-pack-check.yml \
              .github/workflows/miyorare-global-source-pack-check.yml \
              .github/workflows/miyorare-multi-upstream-check.yml; do
    result="$(classify_paths "$path")"
    [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  done
  result="$(classify_paths .github/workflows/source-pack-contract.yml)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  # C: Mixed app/runtime changes win regardless of order.
  result="$(classify_paths extensions/miyorare-sources/multi-upstream.json app/src/main/kotlin/org/koitharu/kotatsu/history/data/HistoryDao.kt)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths app/src/main/kotlin/org/koitharu/kotatsu/history/data/HistoryDao.kt .github/workflows/miyorare-multi-upstream-check.yml)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths extensions/miyorare-sources/packs.json app/src/main/assets/important.txt)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  # Heavy labels still raise documentation-only decisions.
  result="$(resolve_policy false false false true false false false false false)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(resolve_policy false false false false true false false false true)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(resolve_policy false false false false false false true false false)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(resolve_policy false false false false false false false true false)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  # E: Central runtime decision machinery stays fail-conservative.
  result="$(classify_paths extensions/miyorare-sources/multi-upstream.json .github/scripts/select-pr-runtime-tests.sh)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths .github/workflows/pr-compile-unit-check.yml extensions/miyorare-sources/packs.json)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths extensions/miyorare-sources-unknown/packs.json)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths app/src/main/assets/important.txt)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths .github/ISSUE_TEMPLATE/config.md)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths app/src/main/kotlin/org/koitharu/kotatsu/history/data/HistoryDao.kt)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths app/src/main/kotlin/org/koitharu/kotatsu/history/data/HistoryDao.kt app/src/main/kotlin/unknown/Unknown.kt)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths .github/workflows/pr-compile-unit-check.yml)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  result="$(classify_paths)"
  [[ "$result" == "$(printf 'run_runtime=true\nfull=true')" ]]
  echo 'Runtime risk classifier self-test: PASS'
}

self_test() {
  local out
  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/history/data/HistoryDao.kt')"
  grep -q '^mode=targeted$' <<<"$out"
  grep -q 'PrivateHistoryIsolationRuntimeTest' <<<"$out"
  ! grep -q 'HistoryScrollBenchmarkTest' <<<"$out"
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/history/ui/HistoryAccordionVisualRuntimeTest.kt ]]; then
    grep -q 'HistoryAccordionVisualRuntimeTest' <<<"$out"
  fi

  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/local/library/LocalContentReader.kt')"
  grep -q 'SmartLocalCoverPipelineTest' <<<"$out"
  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/local/data/LocalStorageCache.kt')"
  grep -q 'FastDownloadedNovelResolutionTest' <<<"$out"
  ! grep -q 'SmartLocalCoverPipelineTest' <<<"$out"
  for path in app/src/main/kotlin/org/koitharu/kotatsu/download/ui/worker/DownloadWorker.kt \
              app/src/androidTest/kotlin/org/koitharu/kotatsu/download/DownloadFixRegressionTest.kt; do
    out="$(plan_from_paths false "$path")"
    [[ "$(sed -n 's/^classes=//p' <<<"$out" | tr ',' '\n' | grep -cx 'org.koitharu.kotatsu.download.DownloadFixRegressionTest')" == 1 ]]
  done
  # A class omitted from the filter never executes, even in --full mode.
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/local/data/ExhentaiImportedComicInfoTest.kt ]]; then
    for path in 'app/src/main/kotlin/org/koitharu/kotatsu/local/data/ExhentaiDownloadedCopy.kt' \
                'app/src/androidTest/kotlin/org/koitharu/kotatsu/local/data/ExhentaiImportedComicInfoTest.kt'; do
      out="$(plan_from_paths false "$path")"
      grep -q '^mode=targeted$' <<<"$out"
      [[ "$(sed -n 's/^classes=//p' <<<"$out" | tr ',' '\n' | grep -cx 'org.koitharu.kotatsu.local.data.ExhentaiImportedComicInfoTest')" == 1 ]]
    done
    out="$(plan_from_paths true 'README.md')"
    grep -q '^mode=full$' <<<"$out"
    [[ "$(sed -n 's/^classes=//p' <<<"$out" | tr ',' '\n' | grep -cx 'org.koitharu.kotatsu.local.data.ExhentaiImportedComicInfoTest')" == 1 ]]
  fi
  for out in "$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/core/logs/VerboseLogStore.kt')" \
             "$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/download/ui/worker/DownloadWorker.kt')" \
             "$(plan_from_paths true 'README.md')"; do
    grep -q 'org.koitharu.kotatsu.core.logs.AppLoggerStopRecoveryRuntimeTest' <<<"$out"
    grep -q 'org.koitharu.kotatsu.download.domain.DownloadDiagnosticPrivacyRuntimeTest' <<<"$out"
  done
  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/reader/domain/PageLoader.kt')"
  grep -q 'SmartLocalCoverPipelineTest' <<<"$out"

  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/main/ui/welcome/OnboardingScreen.kt')"
  grep -q '^mode=targeted$' <<<"$out"
  grep -q 'OnboardingAppearanceIntegrationTest' <<<"$out"
  out="$(plan_from_paths false 'app/src/androidTest/kotlin/org/koitharu/kotatsu/main/ui/welcome/OnboardingAppearanceIntegrationTest.kt')"
  grep -q 'OnboardingAppearanceIntegrationTest' <<<"$out"

  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/discovery/data/CatalogJson.kt')"
  grep -q 'DiscoveryCatalogUiTest' <<<"$out"
  grep -q 'DiscoveryNavigationRuntimeTest' <<<"$out"
  grep -q 'DiscoverySearchBarOwnershipRuntimeTest' <<<"$out"
  ! grep -q 'CategorySetsUiTest' <<<"$out"

  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/backup/local/data/LocalBackupRepository.kt')"
  grep -q 'LocalBackupIdentityTest' <<<"$out"
  ! grep -q 'CategorySetsUiTest' <<<"$out"

  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/alternatives/domain/Foo.kt')"
  grep -q '^run_migration_persistence=true$' <<<"$out"
  grep -q 'SimpleMigrationTransferRegressionTest' <<<"$out"
  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/reader/domain/ReaderCustomTint.kt')"
  grep -q 'ReaderCustomTintRuntimeTest' <<<"$out"
  out="$(plan_from_paths false 'app/src/main/kotlin/org/koitharu/kotatsu/reader/ui/pager/PageRender.kt')"
  grep -q 'ReaderTileFailureRegressionTest' <<<"$out"

  out="$(plan_from_paths false 'kotatsu-runtime/src/main/kotlin/example/Foo.kt')"
  grep -q '^run_runtime_isolation=true$' <<<"$out"

  if plan_from_paths false 'gradle/libs.versions.toml' >/dev/null 2>&1; then
    echo 'Expected shared build infrastructure to require full runtime.' >&2
    return 1
  fi
  if plan_from_paths false 'README.md' >/dev/null 2>&1; then
    echo 'Expected an unmapped runtime request to fail closed.' >&2
    return 1
  fi

  # This test may not exist on branches predating DL-05.
  out="$(plan_from_paths false 'app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/DownloadDestinationSettingsTest.kt')"
  grep -q '^mode=targeted$' <<<"$out"
  grep -q 'DownloadMaintenanceSettingsTest' <<<"$out"
  for out in "$out" "$(plan_from_paths true 'README.md')"; do
    if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/DownloadDestinationSettingsTest.kt ]]; then
      grep -q 'org.koitharu.kotatsu.settings.DownloadDestinationSettingsTest' <<<"$out"
    else
      ! grep -q 'org.koitharu.kotatsu.settings.DownloadDestinationSettingsTest' <<<"$out"
    fi
  done

  out="$(plan_from_paths true 'README.md')"
  grep -q '^mode=full$' <<<"$out"
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/core/db/ExhentaiPresenceMigrationTest.kt ]]; then
    local check_path selected
    for check_path in 'app/src/main/kotlin/org/koitharu/kotatsu/download/domain/DownloadDestinationStore.kt' \
                      'app/src/main/kotlin/org/koitharu/kotatsu/core/db/MangaDatabase.kt'; do
      selected="$(plan_from_paths false "$check_path")"
      [[ "$(sed -n 's/^classes=//p' <<<"$selected" | tr ',' '\n' | grep -cx 'org.koitharu.kotatsu.core.db.ExhentaiPresenceMigrationTest')" == 1 ]]
    done
    [[ "$(sed -n 's/^classes=//p' <<<"$out" | tr ',' '\n' | grep -cx 'org.koitharu.kotatsu.core.db.ExhentaiPresenceMigrationTest')" == 1 ]]
  fi
  grep -q 'CategorySetsUiTest' <<<"$out"
  grep -q 'SimpleMigrationTransferRegressionTest' <<<"$out"
  grep -q 'SmartLocalCoverPipelineTest' <<<"$out"
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/download/DownloadFixRegressionTest.kt ]]; then
    [[ "$(sed -n 's/^classes=//p' <<<"$out" | tr ',' '\n' | grep -cx 'org.koitharu.kotatsu.download.DownloadFixRegressionTest')" == 1 ]]
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/history/ui/HistoryAccordionVisualRuntimeTest.kt ]]; then
    grep -q 'HistoryAccordionVisualRuntimeTest' <<<"$out"
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/explore/ui/SourceOverviewSkeletonTest.kt ]]; then
    [[ "$(sed -n 's/^classes=//p' <<<"$out" | tr ',' '\n' | grep -cx 'org.koitharu.kotatsu.explore.ui.SourceOverviewSkeletonTest')" == 1 ]]
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/favourites/ui/FavouritesTitleNavigationTest.kt ]]; then
    [[ "$(sed -n 's/^classes=//p' <<<"$out" | tr ',' '\n' | grep -cx 'org.koitharu.kotatsu.favourites.ui.FavouritesTitleNavigationTest')" == 1 ]]
  fi
  if [[ -f app/src/androidTest/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/WhatsNewRuntimeTest.kt ]]; then
    [[ "$(sed -n 's/^classes=//p' <<<"$out" | tr ',' '\n' | grep -cx 'org.koitharu.kotatsu.settings.about.whatsnew.WhatsNewRuntimeTest')" == 1 ]]
  fi
  grep -q '^run_runtime_isolation=true$' <<<"$out"
  grep -q '^run_migration_persistence=true$' <<<"$out"
  ! grep -q 'HistoryScrollBenchmarkTest' <<<"$out"

  classify_self_test
  policy_self_test
  echo 'Runtime selector self-test: PASS'
}

if [[ "$SELF_TEST" == true ]]; then
  python3 -B .github/scripts/test_android_runtime_inventory.py
  self_test
  exit 0
fi

if [[ "$POLICY" == true ]]; then
  : "${DRAFT:?}" "${LABEL_RUNTIME:?}" "${LABEL_FULL:?}" "${TARGETED_AVAILABLE:?}" "${LABEL_USER_ISSUE:?}" "${LABEL_THEME:?}" "${LABEL_OWNER:?}"
  input="$(cat)"
  run="$(sed -n 's/^run_runtime=//p' <<< "$input")"
  full="$(sed -n 's/^full=//p' <<< "$input")"
  resolve_policy "$run" "$full" "$DRAFT" "$LABEL_RUNTIME" "$LABEL_FULL" "$TARGETED_AVAILABLE" "$LABEL_USER_ISSUE" "$LABEL_THEME" "$LABEL_OWNER"
  exit 0
fi
if [[ "$DIFF" == true ]]; then
  diff_paths
  exit 0
fi
mapfile -t PATHS
if [[ "$CLASSIFY" == true ]]; then
  classify_paths "${PATHS[@]}"
  exit 0
fi
plan_from_paths "$FULL" "${PATHS[@]}"
