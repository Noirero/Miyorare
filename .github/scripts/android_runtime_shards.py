"""Partition only the selector's main suite. Keep each class and stateful harness intact."""
import json
import os
from pathlib import Path
import sys

from android_runtime_metrics import inventory, isolation_plan, measure
from android_runtime_report import CONNECTED
from check_android_runtime_inventory import PACKAGE, R1_TRIGGER


# Rounded class seconds >= 1 from run 51293637885, artifact 17651564475,
# reports/android-runtime-diagnostics/measurements.json (Amain2 tree 8dd57ec38).
# Short and new classes use method counts as a tiebreaker / fallback.
SECONDS = {
    "discovery.DiscoveryNavigationRuntimeTest": 1236,
    "favourites.ui.CategorySetsUiTest": 445,
    "search.ui.UnifiedSearchSessionRuntimeTest": 324,
    "local.library.SmartLocalCoverPipelineTest": 322,
    "details.ui.TrackerPeopleSectionTest": 189,
    "details.ui.prediction.ChapterReleasePredictionSheetTest": 63,
    "settings.sources.migration.MigrationFlowScreenTest": 55,
    "discovery.DiscoverySearchBarOwnershipRuntimeTest": 53,
    "local.domain.ExhentaiTitleDownloadCompatibilityTest": 49,
    "details.ui.DetailsEntryAdmissionRuntimeTest": 47,
    "core.network.vpn.lab.VpnRouteRuntimeTest": 45,
    "explore.ui.ExplorePrivatePaletteRuntimeTest": 36,
    "settings.about.whatsnew.WhatsNewRuntimeTest": 33,
    "core.db.ChapterPersistenceRegressionTest": 33,
    "discovery.DiscoveryCatalogUiTest": 32,
    "favourites.ui.FavouritesTitleNavigationTest": 30,
    "explore.ui.SourceOverviewSkeletonTest": 22,
    "settings.DownloadDestinationSettingsTest": 21,
    "search.ui.GlobalSearchGeometryRuntimeTest": 16,
    "settings.sources.migration.MigrationLandingScreenTest": 15,
    "settings.PrivateSanctuaryHostRuntimeTest": 14,
    "settings.PrivateSanctuaryRuntimeTest": 13,
    "settings.appearance.MangaDetailsPreviewNavigationTest": 13,
    "settings.sources.KotatsuSourceManagementScreenTest": 12,
    "favourites.groups.ui.LibraryGroupAddMembersRuntimeTest": 12,
    "main.ui.welcome.OnboardingAppearanceIntegrationTest": 11,
    "details.ui.TrackerRecommendationSectionTest": 10,
    "settings.sources.migration.MigrationBatchControlsTest": 10,
    "discovery.MALCatalogDetailsUiTest": 9,
    "download.domain.maintenance.DownloadMaintenanceRegressionTest": 7,
    "settings.about.AboutProjectCommunityTest": 7,
    "details.ui.prediction.ReleasePredictionHeaderTest": 7,
    "scrobbling.mangaupdates.ui.MangaUpdatesAuthActivityTest": 5,
    "details.ui.MangaNoteCardUiTest": 5,
    "settings.DownloadMaintenanceSettingsTest": 5,
    "backup.local.LocalBackupIdentityTest": 5,
    "details.ui.ChapterRangeHeaderContrastTest": 4,
    "favourites.domain.DownloadedLocalStateTest": 4,
    "scrobbling.mangaupdates.data.MangaUpdatesRepositoryTest": 4,
    "history.ui.HistoryCoverABRuntimeTest": 2,
    "discovery.DiscoveryResponsiveUiTest": 2,
    "discovery.CatalogReadingBridgeTest": 2,
    "settings.backup.AppBackupAgentTest": 1,
}


def partition(classes, methods, full, isolation, migration):
    count = 4 if full else 1
    if len(classes) != len(set(classes)) or len(classes) < count or not all(methods.get(c) for c in classes):
        raise ValueError("Empty, duplicate or unresolved Android class selection")
    # Account for separate invocations: isolation XML 342s, migration ~42s,
    # R1 including Gradle startup ~36s. Never split the migration installation.
    loads = [0] * count
    if isolation:
        loads[-1] += 342
    if migration:
        loads[0] += 42
    weights = {c: SECONDS.get(c.removeprefix(PACKAGE), len(methods[c]) / 10)
               + (36 if c == R1_TRIGGER else 0) for c in classes}
    assigned = {}
    for cls in sorted(classes, key=weights.get, reverse=True):
        index = loads.index(min(loads))
        assigned[cls] = index
        loads[index] += weights[cls]
    rows = []
    for i, load in enumerate(loads):
        group = [c for c in classes if assigned[c] == i]
        if not group:
            raise ValueError("Empty Android shard")
        rows.append(dict(index=i + 1, classes=",".join(group),
                         isolation=isolation and i == count - 1, migration=migration and i == 0))
        print(f"Shard {i + 1}: {len(group)} classes, {sum(len(methods[c]) for c in group)} "
              f"main tests, estimated {load:.1f}s including separate harnesses")
    return rows


def verify(path, classes, methods):
    result, _ = measure(path, classes, methods)
    if result["xml"] != "complete" or result["outcomes"]["pass"] != result["methods_planned"]:
        raise ValueError(f"Missing, duplicate, skipped or failed tests in {path}: "
                         f"{result['outcomes']}, missing={result['missing_methods']}")
    print(f"Verified {result['methods_found']} passing methods from {path}")


if __name__ == "__main__":
    env = os.environ
    methods = inventory()
    classes = env["RUNTIME_CLASSES"].split(",")
    isolation = env["RUN_RUNTIME_ISOLATION"] == "true"
    if sys.argv[1:] == ["verify"]:
        verify(Path("app/build") / CONNECTED, classes, methods)
        if isolation:
            verify(Path(env["RUNNER_TEMP"]) / "isolation.xml", isolation_plan(), methods)
    elif sys.argv[1:] == ["plan"]:
        rows = partition(classes, methods, env["RUNTIME_MODE"] == "full", isolation,
                         env["RUN_MIGRATION_PERSISTENCE"] == "true")
        with open(env["GITHUB_OUTPUT"], "a") as output:
            print("matrix=" + json.dumps({"include": rows}), file=output)
    else:
        sys.exit("Expected plan or verify")
