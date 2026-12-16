"""Check the selector's actual class filter against Android instrumentation sources."""
from pathlib import Path
import re
import sys

ROOT = Path("app/src/androidTest")
PACKAGE = "org.koitharu.kotatsu."

# These classes run in separate invocations with APK arguments or persistent app data.
ISOLATION = {
    PACKAGE + "core.image.MiyorareImageDiskCacheTest",
    PACKAGE + "kotatsu.runtime.KotatsuRuntimeIsolationTest",
    PACKAGE + "kotatsu.runtime.KotatsuRuntimeRealSourceTest",
}
MIGRATION = {
    PACKAGE + "alternatives.work.MigrationBatchWorkRuntimeTest": {
        "actualWorkersPersistResultsRejectOverlappingBatchesAndRecoverCancellationAndReplay",
    },
    PACKAGE + "alternatives.domain.ChapterPersonalCompatibilityMigrationRuntimeTest": {
        "compatibilityMigrationPersistsChapterNoteAndRatingOnReplacementIdentity",
    },
    PACKAGE + "alternatives.domain.MigrationEndToEndRuntimeTest": {
        "prepareCommittedAndInterruptedCheckpoints", "reopenCheckpointsRetryWithoutLossAndClean",
    },
}
R1 = PACKAGE + "local.domain.ExhentaiExternalRemovalRaceDiagnosticTest"
R1_TRIGGER = PACKAGE + "local.domain.ExhentaiTitleDownloadCompatibilityTest"

# Pin individual methods so a new test cannot inherit a diagnostic exemption.
SPECIAL_METHODS = {
    **MIGRATION,
    # run-selected-android-runtime.sh records only this original R1 case separately.
    R1: {"confirmedDeleteRejectsReplacementAtRemovalBoundary"},
    # Manual History benchmark and opt-in SCALE-01 disposable-emulator experiments.
    PACKAGE + "history.ui.HistoryScrollBenchmarkTest": {"scrollTodayThroughSevenDaysWithCoverABBA"},
    PACKAGE + "download.ui.list.DownloadScaleDiagnosticTest": {
        "oneGroup", "fiftyGroups", "fourHundredGroups", "fourHundredSeventyNineGroups",
    },
    # Golden screenshots need the P0/P1 preview viewport or the opt-in dark 720x1606 viewport.
    PACKAGE + "favourites.ui.FavouritesGoldenVisualTest": {"captureCanonicalNormalFavourites"},
    PACKAGE + "reader.ui.epub.translation.NovelTranslationLanguagePickerVisualTest": {
        "captureSourceAndTargetPickerGeometry",
    },
    # Retired feasibility experiments, explicitly opt-in in the source.
    PACKAGE + "local.domain.ExhentaiAtomicCaptureFeasibilityProbeTest": {
        "atomicCaptureProbeVerifiesCapturedInodeAndRestoresMismatchWithoutOverwrite",
        "atomicCaptureProbeCollisionRetainsBothFilesAcrossRecoveryRetry",
        "atomicCaptureProbeDoesNotFreezePreviouslyOpenedWriter",
        "atomicCaptureProbeExternalBackendsFailClosedWithoutCopyFallback",
    },
}

# Read declarations, not filenames. Helper classes and test-like text in fixtures are common.
LITERALS = re.compile(r'''//[^\n]*|/\*.*?\*/|""".*?"""|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*[']''', re.S)
TOKEN = re.compile(r"(?<![:.])\bclass\s+(\w+)|[{}]|@(?:(?:org\.junit|kotlin\.test)\.)?Test\b")


def declarations(path):
    source = LITERALS.sub(" ", path.read_text(encoding="utf-8"))
    for alias in re.findall(r"import\s+(?:org\.junit|kotlin\.test)\.Test\s+as\s+(\w+)", source):
        source = re.sub(r"@" + alias + r"\b", "@Test", source)
    package = re.search(r"(?m)^\s*package\s+([\w.]+)", source)
    prefix = package[1] + "." if package else ""
    depth = 0
    owner = None
    classes = {}
    for token in TOKEN.finditer(source):
        if token[1] and depth == 0:
            owner = prefix + token[1]
        elif token[0] == "{":
            depth += 1
        elif token[0] == "}":
            depth -= 1
            if depth == 0:
                owner = None
        elif token[0].startswith("@"):
            if depth != 1 or not owner:
                raise ValueError(f"{path}: cannot identify top-level class for {token[0]}")
            method = re.match(r"\s+fun\s+(\w+)", source[token.end():])
            classes.setdefault(owner, []).append(method[1] if method else None)
    return classes


def check(plan, paths):
    full = plan["mode"] == "full"
    selected = set(filter(None, plan["classes"].split(",")))
    special = ISOLATION | SPECIAL_METHODS.keys()
    if selected & special:
        raise ValueError(f"Special tests in ordinary filter: {sorted(selected & special)}")
    required = set()
    found = set()
    for path in paths:
        if path.suffix not in (".kt", ".java") or not path.is_file():
            continue
        for name, methods in declarations(path).items():
            if name in found:
                raise ValueError(f"Duplicate instrumentation class: {name}")
            found.add(name)
            if name in SPECIAL_METHODS:
                approved = SPECIAL_METHODS[name]
                if len(methods) != len(approved) or set(methods) != approved:
                    raise ValueError(f"Unapproved method change in special class: {name}")
            if name in ISOLATION:
                if plan["run_runtime_isolation"] != "true":
                    raise ValueError(f"Missing runtime isolation for {name}")
            elif name in MIGRATION:
                if plan["run_migration_persistence"] != "true":
                    raise ValueError(f"Missing migration persistence for {name}")
            elif name == R1:
                required.add(R1_TRIGGER)
            elif name not in special:
                required.add(name)
    missing = required - selected
    stale = (selected | special) - found if full else set()
    if missing or stale:
        raise ValueError(f"Uncovered instrumentation classes: {sorted(missing)}; stale entries: {sorted(stale)}")


if __name__ == "__main__":
    plan = dict(line.rstrip("\n").split("=", 1) for line in sys.stdin)
    paths = ROOT.rglob("*") if plan["mode"] == "full" else map(Path, sys.argv[1:])
    try:
        check(plan, paths)
    except ValueError as error:
        sys.exit(str(error))
