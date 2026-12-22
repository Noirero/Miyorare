"""Partition the existing full selector and verify each worker against source method IDs."""
from collections import Counter
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time

import android_runtime_metrics as metrics
import android_runtime_report as report
from check_android_runtime_inventory import MIGRATION, PACKAGE, R1, R1_TRIGGER

# Run 50848952907 took 31m21s on worker 1 and 51m09s on worker 2.
# Move six whole classes (574s of recorded test time) off the worker
# that also runs isolation, migration and R1. Preserve selector order.
FIRST = {
    PACKAGE + "details.ui.TrackerPeopleSectionTest",
    PACKAGE + "settings.sources.migration.MigrationFlowScreenTest",
    PACKAGE + "details.ui.prediction.ChapterReleasePredictionSheetTest",
    PACKAGE + "discovery.DiscoveryCatalogUiTest",
    PACKAGE + "discovery.DiscoveryNavigationRuntimeTest",
    PACKAGE + "discovery.DiscoverySearchBarOwnershipRuntimeTest",
    PACKAGE + "favourites.ui.CategorySetsUiTest",
    PACKAGE + "search.ui.UnifiedSearchSessionRuntimeTest",
}
DIAG = Path(report.DIAGNOSTICS)
RACE = DIAG / "exhentai-external-race"


def partition(plan):
    classes = plan["classes"].split(",")
    if not all(classes) or len(classes) != len(set(classes)):
        raise ValueError("Missing or duplicate class in runtime plan")

    def worker(slot, selected, isolation, migration):
        return dict(slot=slot, classes=",".join(selected), isolation=isolation, migration=migration)

    if plan["mode"] == "targeted":
        return [worker(0, classes, plan["run_runtime_isolation"], plan["run_migration_persistence"])]
    if (plan["mode"] != "full" or not FIRST < set(classes) or R1_TRIGGER not in classes
            or plan["run_runtime_isolation"] != "true" or plan["run_migration_persistence"] != "true"):
        raise ValueError("Incomplete full selection")
    return [worker(1, [c for c in classes if c in FIRST], "false", "false"),
            worker(2, [c for c in classes if c not in FIRST], "true", "true")]


def verify_xml(path, classes, methods, dest, *, not_started=False):
    suite, _ = metrics.measure(path, classes, methods, not_started=not_started)
    _, rows = metrics.xml_rows(path)
    suite["nonpassing"] = {r.name: metrics.outcome(r) for r in rows if r.status != report.PASS}
    suite["completed"] = sum(r.status in (report.PASS, report.FAIL) for r in rows)
    suite["ok"] = (suite["xml"] == "complete" and suite["outcomes"]["pass"] == suite["methods_planned"])
    if rows:
        xml = path if path.is_file() else next(path.rglob("TEST-*.xml"))
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(xml, dest)
    return suite


def migration(build):
    results = {}
    for label in ("batch", "annotation", "prepare", "reopen"):
        text = report.read(build / "reports/migration-process" / (label + "-output.txt"))
        names = {key: set(re.findall(r"^INSTRUMENTATION_STATUS: " + key + r"=([\w.]+)$", text, re.M))
                 for key in ("class", "test")}
        passed = (all(len(v) == 1 for v in names.values()) and text.count("OK (1 test)") == 1
                  and re.findall(r"^INSTRUMENTATION_STATUS_CODE: (-?\d+)$", text, re.M) == ["1", "0"])
        results[label] = names["class"].pop() + "." + names["test"].pop() if passed else report.UNKNOWN
    return results


def combine(plan, workers, dest, methods):
    start = time.monotonic()
    shards = {}
    selections = partition(plan)
    assigned = [c for s in selections for c in s["classes"].split(",")]
    if [s["slot"] for s in selections] != [1, 2] or Counter(assigned) != Counter(plan["classes"].split(",")):
        raise ValueError("Shard membership differs from the full selector")
    for selection in selections:
        slot = selection["slot"]
        build = workers / f"android-runtime-evidence-shard-{slot}"
        diag = build / DIAG
        classes = selection["classes"].split(",")
        # Never fill a missing result with preflight, isolation or a prior execution.
        phase = report.read(diag / "phase.txt").strip()
        started = phase == "main" and (diag / "runtime-command-attempt-1.txt").exists()
        xml = build / report.CONNECTED if started else None
        suite = verify_xml(xml, classes, methods, dest / report.CONNECTED / f"TEST-shard-{slot}.xml",
                           not_started=phase == "preflight" or (diag / "before-tests").exists())
        suite["recovery"] = (diag / "runtime-command-attempt-2.txt").exists()
        # A failed recovery that left the old offline XML in place is not fresh evidence.
        if suite["recovery"] and (diag / "offline-xml").is_dir() and xml:
            old = list((diag / "offline-xml").glob("TEST-*.xml"))
            new = list(xml.rglob("TEST-*.xml"))
            if len(old) == len(new) == 1 and old[0].read_bytes() == new[0].read_bytes():
                suite["ok"] = False
                suite["xml"] = "stale"
        shards[slot] = suite
    main = shards.values()
    # Isolation runs before migration and R1. Preserve it even if preflight replaced AGP output.
    build = workers / "android-runtime-evidence-shard-2"
    isolated = build / DIAG / "isolation.xml"
    if not isolated.exists():
        isolated = build / RACE / "preflight-xml"
        if not isolated.exists() and not (build / DIAG / "phase.txt").exists() and not (build / RACE).exists():
            isolated = build / report.CONNECTED
    isolation = verify_xml(isolated, metrics.isolation_plan(), methods,
                           dest / RACE / "preflight-xml/TEST-isolation.xml")
    diagnostic = verify_xml(build / RACE / "xml", [R1], methods, dest / RACE / "xml/TEST-R1.xml")
    migration_ids = migration(build)
    expected = {cls + "." + method for cls, names in MIGRATION.items() for method in names}
    # The existing R1 checker alone decides whether its recorded outcome is acceptable.
    ok = (all(s["ok"] for s in main) and isolation["ok"] and set(migration_ids.values()) == expected
          and diagnostic["xml"] == "complete" and (build / RACE / "outcome.txt").is_file())
    counts = Counter()
    for suite in main:
        counts.update({k: v for k, v in suite["outcomes"].items() if v != report.UNKNOWN})
    not_started = [s["not_started"] for s in main]
    return dict(ok=ok, shards=shards, isolation=isolation, migration=migration_ids,
                not_started=sum(not_started) if report.UNKNOWN not in not_started else report.UNKNOWN,
                diagnostic=diagnostic, recorded=dict(counts),
                planned=sum(s["methods_planned"] for s in main),
                completed=sum(s["completed"] for s in main),
                combine_seconds=round(time.monotonic() - start, 4))


def summary(result):
    lines = ["## Full Android verification", "",
             "| Execution | XML | Planned | Completed | Passed | Assertion | Other failure/error | Interrupted | Not started | Skipped |",
             "|---|---|---:|---:|---:|---:|---:|---:|---:|---:|"]
    details = []
    for label, suite in [*(("Shard " + str(k), s) for k, s in result["shards"].items()),
                         ("Isolation (2)", result["isolation"]), ("R1 diagnostic (2)", result["diagnostic"])]:
        c = suite["outcomes"]
        lines.append(f"| {label} | {suite['xml']} | {suite['methods_planned']} | {suite['completed']} | "
                     f"{c['pass']} | {c['assertion']} | {c['other_failure']} / {c['error']} | "
                     f"{c['interrupted']} | {suite['not_started']} | {c['skip']} |")
        for name, outcome in suite["nonpassing"].items():
            details.append(f"- {label} · {report.inline(name)} · {outcome}")
        if suite["class_seconds"]:
            cls, seconds = next(iter(suite["class_seconds"].items()))
            details.append(f"- {label} · heaviest recorded class {report.inline(cls)} · {seconds}s")
        if suite["xml"] != "complete":
            details.append(f"- {label} · missing {suite['missing']} · unexpected {suite['unexpected']} · "
                           f"duplicate rows {suite['duplicate_rows']}. Missing rows alone cannot prove a test never started.")
    c = result["recorded"]
    lines += ["", "Main outcomes (recorded rows only): " + " · ".join(f"{k} {v}" for k, v in c.items()),
              f"Not started: {result['not_started']}.",
              f"Main methods completed: {result['completed']}/{result['planned']}. "
              f"Migration on shard 2: {sum(v != report.UNKNOWN for v in result['migration'].values())}/4. "
              f"XML verification and collection: {result['combine_seconds']}s.",
              "R1 is separate. See each worker for phases, recovery, diff overlap and failure evidence.", "", *details]
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    if sys.argv[1] == "plan":
        selected = dict(line.rstrip().split("=", 1) for line in sys.stdin)
        print("matrix=" + json.dumps({"include": partition(selected)}, separators=(",", ":")))
    elif sys.argv[1] == "verify":
        raw = subprocess.check_output(["bash", ".github/scripts/select-pr-runtime-tests.sh", "--full"],
                                      stdin=subprocess.DEVNULL, text=True)
        full = dict(line.split("=", 1) for line in raw.splitlines())
        out = Path("combined")
        out.mkdir()
        result = combine(full, Path(os.environ["RUNNER_TEMP"]) / "shards", out, metrics.inventory())
        (out / "verification.json").write_text(json.dumps(result, indent=2, allow_nan=False) + "\n")
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a") as dest:
            dest.write(summary(result))
        sys.exit(0 if result["ok"] else 1)
    else:
        sys.exit("Expected plan or verify")
