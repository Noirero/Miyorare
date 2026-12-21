"""Passive Android job snapshot. Never replay a command or decide test success."""
from collections import Counter
from datetime import datetime
import json
import math
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

import android_runtime_report as report
from android_runtime_report import UNKNOWN, read
from check_android_runtime_inventory import ROOT, declarations
from ci_android_runtime_reuse import ANDROID_JOB, REAL_STEP

STEPS = {
    "checkout": "Checkout exact PR head",
    "jdk": "Set up JDK 17",
    "gradle_including_cache": "Set up Gradle",
    "build_apks": "Build runtime APKs before booting the emulator",
    "emulator_action": REAL_STEP,
    "upload_evidence": "Upload Android evidence",
    "measurements": "Measure Android phases and XML coverage",
}


def elapsed(start, end):
    try:
        a, b = (datetime.fromisoformat(t.replace("Z", "+00:00")) for t in (start, end) if t)
        if a.tzinfo and b.tzinfo and b >= a:
            return round((b - a).total_seconds(), 3)
    except (TypeError, ValueError, AttributeError):
        pass
    return UNKNOWN


def job_times(job, runtime_start):
    """Actions timestamps. The running job cannot observe its own completion."""
    steps = {s["name"]: s for s in job.get("steps", []) if s.get("conclusion") != "skipped"}
    times = {"queue": elapsed(job.get("created_at"), job.get("started_at")),
             "job_total": elapsed(job.get("started_at"), job.get("completed_at"))}
    for key, name in STEPS.items():
        step = steps.get(name, {})
        times[key] = elapsed(step.get("started_at"), step.get("completed_at"))
    times["emulator_setup_to_script"] = elapsed(steps.get(REAL_STEP, {}).get("started_at"), runtime_start)
    return times


def current_job(env):
    try:
        run, attempt = int(env["GITHUB_RUN_ID"]), int(env["GITHUB_RUN_ATTEMPT"])
        data = report.github(f"actions/runs/{run}/attempts/{attempt}/jobs")
        job, = [j for j in data["jobs"] if j["name"] == env.get("ANDROID_EXECUTION_JOB", ANDROID_JOB)
                and j["head_sha"] == env["HEAD_SHA"]
                and j["run_id"] == run and j["run_attempt"] == attempt]
        return job
    except (OSError, subprocess.SubprocessError, ValueError, KeyError, TypeError):
        return {}


def install_seconds(path):
    try:
        start, end = map(float, read(path).splitlines())
        if 0 < start <= end and math.isfinite(end):
            return round(end - start, 3)
    except ValueError:
        pass
    return UNKNOWN


def inventory():
    methods = {}
    try:
        for path in ROOT.rglob("*"):
            if path.suffix in (".kt", ".java"):
                for cls, names in declarations(path).items():
                    if cls in methods or None in names or len(set(names)) != len(names):
                        return {}
                    methods[cls] = {cls + "." + name for name in names}
    except (OSError, ValueError):
        return {}
    return methods


def isolation_plan():
    # Include shared cover tests too. ISOLATION only lists isolation-only classes.
    script = read(Path(__file__).with_name("run-kotatsu-runtime-isolation-test.sh"))
    filters = re.findall(r"^\s*-Pandroid\.testInstrumentationRunnerArguments\.class=([\w.,]+)\s", script, re.M)
    return filters[0].split(",") if len(filters) == 1 else []


def xml_rows(path):
    try:
        if path is None:
            return None, []
        if path.is_dir():
            path, = path.rglob("TEST-*.xml")
        if path.stat().st_size <= 8 * 1024 * 1024:
            return report.read_agp_suite(path)
    except (KeyError, ValueError, OSError, ET.ParseError, LookupError):
        pass
    return None, []


def outcome(case):
    if case.status != report.FAIL:
        return case.status.lower()
    if case.issue == "error":
        return "error"
    if re.match(r"(?:[\w$]+\.)*(?:AssertionError|AssertionFailedError)\b", case.exception or case.trace):
        return "assertion"
    return "other_failure"


def measure(path, classes, methods, *, not_started=False):
    """Compare identities, not just two counts. Do not emit unrecognized XML strings."""
    root, rows = xml_rows(path)
    planned = set(classes)
    known = bool(planned) and len(planned) == len(classes) and planned <= methods.keys()
    expected = set().union(*(methods[c] for c in planned)) if known else set()
    actual = {r.name for r in rows}
    seen = {name.rsplit(".", 1)[0] for name in actual}
    counts = Counter(map(outcome, rows))
    # Ignore negative sentinel durations. Count each context independently.
    matched = expected & actual
    classes_s, slow = Counter(), {}
    for row in rows:
        if row.name in matched and row.seconds is not None and 0 <= row.seconds < math.inf:
            classes_s[row.name.rsplit(".", 1)[0]] += row.seconds
            slow[row.name] = row.seconds
    duration = UNKNOWN
    if root is not None:
        try:
            seconds = float(root.get("time", ""))
            if 0 <= seconds < math.inf:
                duration = seconds
        except ValueError:
            pass
    status = UNKNOWN
    if known and rows:
        totals = {"tests": len(rows), "failures": counts["assertion"] + counts["other_failure"],
                  "errors": counts["error"], "skipped": counts["skip"]}
        complete = (expected == actual and len(rows) == len(actual) and not counts["interrupted"]
                    and all(root.get(key, str(n)) == str(n) for key, n in totals.items()))
        status = "complete" if complete else "incomplete"
    # A missing row is not evidence that a method never started.
    absent = 0 if status == "complete" else UNKNOWN
    if (known and rows and rows[-1].issue == "runner_start_only" and len(rows) == len(matched)
            and f"Expected {len(expected)} tests," in root.findtext("system-err", "")):
        absent = len(expected - actual)
    if not_started and known and not rows:
        absent = len(expected)
    return {
        "xml": status, "xml_seconds": duration,
        "classes_planned": len(planned) if planned else UNKNOWN, "classes_found": len(seen),
        "methods_planned": len(expected) if known else UNKNOWN, "methods_found": len(actual),
        "missing": len(expected - actual) if known and rows else UNKNOWN,
        "missing_methods": sorted(expected - actual) if known and rows else UNKNOWN,
        "unexpected": len(actual - expected) if known and rows else UNKNOWN,
        "duplicate_rows": len(rows) - len(actual), "not_started": absent,
        "outcomes": {k: counts[k] if rows else UNKNOWN for k in
                     ("pass", "assertion", "other_failure", "error", "skip", "interrupted")},
        "class_seconds": {k: round(v, 3) for k, v in classes_s.most_common()},
        "slowest_seconds": dict(sorted(slow.items(), key=lambda t: -t[1])[:5]),
    }, matched


def collect(build, temp, env):
    diag = build / report.DIAGNOSTICS
    current = build / report.CONNECTED
    r1 = diag / "exhentai-external-race"
    focus = diag / "discovery-focus"
    methods = inventory()
    suites, ids = {}, {}
    classes = list(filter(None, env.get("RUNTIME_CLASSES", "").split(",")))
    before_tests = env.get("BUILD_OUTCOME") == "failure"
    first = diag / "runtime-command-attempt-1.txt"
    second = diag / "runtime-command-attempt-2.txt"
    preflight = read(diag / "phase.txt").strip() == "preflight"
    if env.get("RUN_RUNTIME_ISOLATION") == "true":
        # AGP replaces its output on the next connected test invocation.
        candidates = [temp / "isolation.xml", r1 / "preflight-xml", focus / "pre-runtime-xml"]
        if not first.exists() and not (r1 / "gradle.log").exists():
            candidates.append(current)
        path = None if before_tests else next((p for p in candidates if p.exists()), None)
        suites["isolation"], ids["isolation"] = measure(path, isolation_plan(), methods,
                                                        not_started=before_tests)
    if classes:
        original = focus / "xml" if (focus / "xml").is_dir() else diag / "offline-xml"
        attempts = [("main", original if original.exists() or second.exists() else current, first)]
        if second.exists():
            attempts.append(("recovery", current, second))
        for key, path, command in attempts:
            if preflight or not command.exists() or before_tests:
                path = None
            elif key == "recovery" and original.name == "offline-xml":
                # A disconnect before AGP replaces the first XML leaves a stale copy.
                archived = list(original.glob("TEST-*.xml"))
                live = list(current.rglob("TEST-*.xml"))
                if len(archived) == len(live) == 1 and archived[0].read_bytes() == live[0].read_bytes():
                    path = None
            suite, ids[key] = measure(path, classes, methods, not_started=before_tests or preflight)
            if not preflight and command.exists() and suite["xml"] != "complete":
                log = read(command)
                progress = re.findall(r"Tests (\d+)/(\d+) completed", log)
                if progress and not re.search(r"Finished \d+ tests? on ", log):
                    suite["last_progress"] = list(map(int, progress[-1]))
                if "device offline" in log:
                    suite["adb_offline"] = True
            suites[key] = suite
    shared = {}
    for name in ("main", "recovery"):
        if ids.get("isolation") and ids.get(name):
            overlap = ids["isolation"] & ids[name]
            shared[name] = {"count": len(overlap), "methods": sorted(overlap)}
    return suites, shared


def summary(data):
    lines = ["## Android measurements (seconds, diagnostic only)", "",
             " · ".join(f"{k} {v}" for k, v in data["phases_s"].items()),
             "Job total and upload finish after this snapshot. XML times overlap the emulator action.",
             f"Runtime step {data['runtime']} · timeout {data['timeout']} · "
             f"report preparation {data['prepare_s']}s", ""]
    for name, suite in data["suites"].items():
        lines.append(f"**{name}** — XML {suite['xml']} · {suite['xml_seconds']}s · "
                     f"classes {suite['classes_found']}/{suite['classes_planned']} · "
                     f"methods {suite['methods_found']}/{suite['methods_planned']} · "
                     f"missing {suite['missing']} · unexpected {suite['unexpected']} · "
                     f"duplicate rows {suite['duplicate_rows']} · not started {suite['not_started']}")
        lines.append(" · ".join(f"{k} {v}" for k, v in suite["outcomes"].items()))
        if suite.get("adb_offline"):
            lines.append("ADB offline")
        if "last_progress" in suite:
            done, total = suite["last_progress"]
            lines.append(f"Last logged progress {done}/{total} (partial evidence only)")
        for key, label in (("class_seconds", "Heaviest classes"), ("slowest_seconds", "Slowest methods")):
            top = list(suite[key].items())[:3]
            if top:
                lines.append(label + " — " + " · ".join(f"`{k}` {v}s" for k, v in top))
        shared = data["also_in_isolation"].get(name)
        if name != "isolation" and "isolation" in data["suites"]:
            count = shared["count"] if shared else UNKNOWN
            lines.append(f"Methods also observed in isolation — {count}")
        lines.append("")
    return "  \n".join(lines) + "\n"


def main():
    start = time.monotonic()
    env = os.environ
    build, temp = Path("app/build"), Path(env["RUNNER_TEMP"])
    diag = build / report.DIAGNOSTICS
    suites, shared = collect(build, temp, env)
    parsed = time.monotonic()
    runtime_start = read(temp / "qemu-observer/runtime-start.txt").strip()
    job = current_job(env)
    phases = job_times(job, runtime_start)
    phases["collect_xml_inventory"] = round(parsed - start, 4)
    for key in ("isolation", "migration"):
        phases[key + "_adb_install"] = install_seconds(temp / (key + "-install.times"))
    data = {
        "job_id": job.get("id", UNKNOWN), "phases_s": phases,
        "suites": suites, "also_in_isolation": shared,
        "runtime": env.get("RUNTIME_OUTCOME", UNKNOWN),
        "timeout": "exit 124" if read(temp / "android-runtime-exit").strip() == "124" else "not observed",
        "prepare_s": round(time.monotonic() - start, 4),
    }
    diag.mkdir(parents=True, exist_ok=True)
    (diag / "measurements.json").write_text(json.dumps(data, indent=2, allow_nan=False) + "\n")
    text = summary(data)
    print(text)
    with Path(env["GITHUB_STEP_SUMMARY"]).open("a") as dest:
        dest.write(text)


if __name__ == "__main__":
    main()
