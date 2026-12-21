"""Read Android evidence after a failed job. Never decide the job result or retry tests."""
from __future__ import annotations

from collections import Counter
from dataclasses import dataclass
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET
import zipfile

from check_android_runtime_inventory import ROOT, declarations

CONNECTED = "outputs/androidTest-results/connected"
DIAGNOSTICS = "reports/android-runtime-diagnostics"
UNKNOWN = "UNKNOWN"
PASS, FAIL, SKIP, INTERRUPTED = "PASS", "FAIL", "SKIP", "INTERRUPTED"
FOCUS = "ACTUAL FAILURE - INFRASTRUCTURE-INCOMPLETE (owner-approved Discovery Local focus stall)"


def read(path: Path) -> str:
    try:
        return path.read_text(errors="replace")
    except OSError:
        return ""


def inline(value: str, limit=280) -> str:
    # Never render raw test output, markdown, or workflow commands.
    value = " ".join(value.split()).replace("`", "'").replace("|", "¦")
    value = re.sub(r"(?i)\b(bearer|token|password|authorization)([\s:=]+)(?:bearer\s+)?\S+",
                   r"\1\2[redacted]", value)
    return "`" + (value[:limit] + "…" if len(value) > limit else value) + "`"


@dataclass
class Case:
    name: str
    status: str
    trace: str = ""
    seconds: float | None = None
    issue: str = ""
    exception: str = ""


def parse_suite(data: bytes):
    if len(data) > 8 * 1024 * 1024 or b"<!DOCTYPE" in data:
        raise ValueError("Unsupported XML")
    results = []
    root = ET.fromstring(data)
    for node in root.iter("testcase"):
        name = node.attrib["classname"] + "." + node.attrib["name"]
        error = next((x for x in node if x.tag in ("failure", "error")), None)
        # AGP can write a testcase with a negative duration when the runner is killed.
        seconds = float(node.get("time")) if "time" in node.attrib else None
        if seconds is not None and seconds < 0:
            results.append(Case(name, INTERRUPTED))
        elif error is not None:
            trace = (error.text or "").strip() or error.get("message") or error.tag
            results.append(Case(name, FAIL, trace, seconds, error.tag, error.get("type", "")))
        else:
            results.append(Case(name, SKIP if node.find("skipped") is not None else PASS, seconds=seconds))
    return root, results


def parse_xml(data: bytes) -> list[Case]:
    return parse_suite(data)[1]


def read_agp_suite(path: Path):
    """UTP may close an unfinished method with a positive time and an empty failure."""
    root, rows = parse_suite(path.read_bytes())
    incomplete = re.fullmatch(r"Test run failed to complete\. Expected (\d+) tests, received (\d+)",
                              (root.findtext("system-err") or "").strip())
    if not incomplete or not rows or int(incomplete[2]) != len(rows) - 1:
        return root, rows
    last = rows[-1]
    if last.issue != "failure" or last.trace != "failure" or last.exception:
        return root, rows
    # Require the original runner log, with exactly one start per XML identity,
    # matching terminal events for every prior method and a final unmatched start.
    logs = list(path.parent.glob("*/testlog/test-results.log"))
    if len(logs) != 1:
        return root, rows
    text = read(logs[0])
    events = re.findall(r"^INSTRUMENTATION_STATUS: (?:class|test)=(\S+)$|"
                        r"^INSTRUMENTATION_STATUS_CODE: (-?\d+)$", text, re.M)
    expected = []
    for case in rows:
        cls, method = case.name.rsplit(".", 1)
        expected.extend([(cls, ""), (method, ""), ("", "1")])
        if case is not last:
            terminal = {PASS: "0", FAIL: "-2"}.get(case.status)
            expected.extend([(cls, ""), (method, ""), ("", terminal)])
    if (events == expected and len(rows) <= int(incomplete[1])
            and text.rstrip().endswith("INSTRUMENTATION_STATUS_CODE: 1")):
        last.status, last.issue = INTERRUPTED, "runner_start_only"
        last.trace = "Instrumentation ended after this method started, before its result"
    return root, rows


def junit(folder: Path) -> list[Case]:
    try:
        reports = list(folder.rglob("TEST-*.xml"))
        if len(reports) == 1:  # PR runtime uses a single emulator.
            return read_agp_suite(reports[0])[1]
    except (OSError, ET.ParseError, ValueError, KeyError):
        pass
    return []


def source(path):
    match = re.search(r"/src/(main|androidTest)/(?:java|kotlin)/(.+)\.(kt|java)$", path)
    return match.groups()[:2] if match else ("", "")


def area(package):
    parts = package.removeprefix("org/koitharu/kotatsu/").split("/")
    return "/".join(parts[:2] if parts[0] == "core" else parts[:1])


def overlap(case, changed):
    """Require a test file or stack frame for a direct hit. Proximity is not causation."""
    if not changed:
        return "Overlap UNKNOWN (diff unavailable)"
    test = case.name.rsplit(".", 1)[0].split("$")[0].replace(".", "/")
    frames = set()
    for package, filename in re.findall(
        r"\bat ([\w.]+)\.[\w$]+\.[\w$<>-]+\(([\w-]+)\.(?:kt|java):\d+\)", case.trace
    ):
        frames.add(package.replace(".", "/") + "/" + filename)
    nearby = []
    for path in changed:
        kind, stem = source(path)
        if (kind == "androidTest" and stem == test) or (kind and stem in frames):
            reason = "test file" if stem == test else "stack frame"
            return f"Related to diff · {reason} {inline(path)}"
        if stem and area(stem) == area(test):
            nearby.append(path)
    if nearby:
        return f"Possibly related · shared {inline(area(test))} area with {inline(nearby[0])}"
    return (f"No demonstrated link · no test, frame or {inline(area(test))} area match "
            f"in {len(changed)} changed paths")


@dataclass
class Suite:
    label: str
    cases: list[Case]
    total: int | None
    note: str = ""
    progress: tuple[int, int, int] | None = None
    partial_log: bool = False

    def counts(self):
        counts = Counter(c.status for c in self.cases)
        passed, failed, skipped = self.progress or (counts[PASS], counts[FAIL], counts[SKIP])
        done = passed + failed + skipped
        state = "complete" if self.total == done and not counts[INTERRUPTED] else "incomplete"
        if self.total is None or self.partial_log:
            state = "completion UNKNOWN"
        if self.partial_log and self.progress is None:
            return f"**{self.label}** — counts UNKNOWN · {self.note}"
        text = (f"**{self.label}** — {state} · {done}/{self.total if self.total is not None else '?'} finished"
                f" · {passed} passed · {failed} failed · {skipped} skipped")
        if counts[INTERRUPTED]:
            text += f" · {counts[INTERRUPTED]} interrupted"
        if self.total and self.total > done + counts[INTERRUPTED]:
            text += f" · {self.total - done - counts[INTERRUPTED]} " + (
                "unconfirmed" if self.partial_log else "not started")
        if state == "incomplete" and not counts[INTERRUPTED]:
            text += " · interrupted test UNKNOWN"
        return text + (f" · {self.note}" if self.note else "")


def active_test(logcat):
    # Use only the last observed runner event, never the last completed test.
    if not logcat.is_file():
        return None
    with logcat.open("rb") as stream:
        stream.seek(max(0, logcat.stat().st_size - 4 * 1024 * 1024))
        events = re.findall(r"TestRunner:\s+(started|finished): ([^\n(]+)\(([\w.$]+)\)",
                            stream.read().decode(errors="replace"))
    if events and events[-1][0] == "started":
        _, method, cls = events[-1]
        return cls + "." + method
    return None


def execution(label, xml, command, logcat, exit_code="", note="", planned=None):
    cases = junit(xml)
    log = re.sub(r"\x1b\[[0-9;]*m", "", read(command))
    start = re.search(r"(?:Starting|Finished) (\d+) tests? on ", log)
    progress = re.findall(r"Tests (\d+)/(\d+) completed\. \((\d+) skipped\) \((\d+) failed\)", log)
    total = int(start[1]) if start else int(progress[-1][1]) if progress else planned
    cause = ""
    if exit_code == "124":
        cause = "runtime timeout (exit 124)"
    elif "device offline" in log:
        cause = "ADB device offline"
    elif "Process crashed" in log:
        cause = "instrumentation process crashed"
    elif "No connected devices" in log:
        cause = "no connected device"
    suite = Suite(label, cases, total, " · ".join(filter(None, (note, cause))))
    if not cases:
        # Partial logs are a lower bound. They do not establish a passing run.
        for name, message in re.findall(r"(?m)^Execute ([\w.$]+): FAILED\r?\n([^\n]*)", log):
            cases.append(Case(name, FAIL, message.strip()))
        for cls, method, message in re.findall(
            r"(?m)^([\w.$]+) > ([^\n]+?)\[emulator[^\n]*\]\s*FAILED[ \t]*\r?\n([^\n]*)", log
        ):
            name = cls + "." + method.strip()
            if all(c.name != name for c in cases):
                cases.append(Case(name, FAIL, message.strip()))
        if progress:
            done, _, skipped, failed = map(int, progress[-1])
            if failed >= len(cases) and done >= failed + skipped:
                suite.progress = done - failed - skipped, failed, skipped
        suite.partial_log = True
        suite.note = (suite.note + " · " if suite.note else "") + "JUnit unavailable, last reported progress only"
    if not any(c.status == INTERRUPTED for c in cases) and (total is None or len(cases) < total):
        active = active_test(logcat)
        if active and all(c.name != active for c in cases):
            cases.append(Case(active, INTERRUPTED))
    for case in cases:
        if case.status == INTERRUPTED:
            case.trace = cause or "interruption cause UNKNOWN"
    return suite


def migration(folder):
    cases = []
    for key in ("batch", "annotation", "prepare", "reopen"):
        output = read(folder / f"{key}-output.txt")
        if not output:
            break
        cls = re.search(r"INSTRUMENTATION_STATUS: class=(\S+)", output)
        method = re.search(r"INSTRUMENTATION_STATUS: test=(\S+)", output)
        if not cls or not method:
            break
        name = cls[1] + "." + method[1]
        stack = re.search(r"INSTRUMENTATION_STATUS: stack=(.+)", output, re.S)
        if stack or "FAILURES!!!" in output:
            cases.append(Case(name, FAIL, stack[1] if stack else "Instrumentation failure"))
        elif "OK (1 test)" in output:
            cases.append(Case(name, PASS))
        else:
            cases.append(Case(name, INTERRUPTED, "Migration invocation incomplete"))
    return Suite("Migration", cases, 4)


def selected_total(classes):
    """Use the P1 inventory only when all classes in this plan can be resolved."""
    selected = set(filter(None, classes.split(",")))
    if selected:
        try:
            counts = {name: len(methods) for path in ROOT.rglob("*") if path.suffix in (".kt", ".java")
                      for name, methods in declarations(path).items()}
            return sum(counts[name] for name in selected)
        except (OSError, KeyError, ValueError):
            return None


def executions(build, exit_code, planned=None):
    diagnostics = build / DIAGNOSTICS
    focus = diagnostics / "discovery-focus"
    first = diagnostics / "runtime-command-attempt-1.txt"
    second = diagnostics / "runtime-command-attempt-2.txt"
    current = build / CONNECTED
    suites = []
    preflight = read(diagnostics / "phase.txt").strip() == "preflight"
    r1 = diagnostics / "exhentai-external-race"
    if first.exists():
        label = "Launcher recovery check" if preflight else "Main suite"
        total = None if preflight else planned
        original = focus / "xml" if (focus / "xml").is_dir() else diagnostics / "offline-xml"
        recovered = second.exists()
        classification = read(focus / "classification.txt").strip()
        note = "Pixel Launcher ANR detected before this check" if preflight else ""
        if classification == FOCUS:
            note = ("INFRASTRUCTURE-INCOMPLETE · Discovery Local focus stall before tap "
                    "(WindowManager: MainActivity, InputDispatcher: no focused window / NOT_VISIBLE)")
        elif "device offline" in read(diagnostics / "retry.txt"):
            note = "Incomplete Android transport · device offline"
        xml = original if recovered or original.is_dir() else current
        if preflight and (r1 / "preflight-xml").is_dir():
            xml = r1 / "preflight-xml"
        suites.append(execution(label, xml, first, diagnostics / "device-logcat.txt",
                                "" if recovered else exit_code, note, total))
        if recovered:
            suites.append(execution("Automatic recovery", current, second,
                                    diagnostics / "device-logcat-retry.txt", exit_code, planned=total))
    else:
        # A failed build, isolation run or migration may stop the job before the main command.
        cases = junit(current)
        if cases:
            suites.append(Suite("Before main suite", cases, None))
        steps = migration(build / "reports/migration-process")
        if steps.cases:
            suites.append(steps)
    cases = junit(r1 / "xml")
    if any(case.status != PASS for case in cases):
        approved = "KNOWN EXTERNAL PLATFORM LIMITATION (owner-approved R1)" in read(r1 / "outcome.txt")
        suites.append(Suite("R1 diagnostic", cases, 1,
                            "Known external platform limitation · non-gating" if approved else "See R1 outcome"))
    return suites


def github(path, *, binary=False, deadline=None):
    # Only fixed same-repository GitHub API routes. gh handles artifact redirects.
    budget = 90 if binary else 8
    if deadline is not None:
        budget = min(budget, deadline - time.monotonic())
        if budget <= 0:
            raise TimeoutError
    data = subprocess.check_output(["gh", "api", "repos/{owner}/{repo}/" + path],
                                   stderr=subprocess.DEVNULL, timeout=budget)
    return data if binary else json.loads(data)


def baseline(base, repo, get=github):
    """Only a completed run on Amain2's exact tree can supply a per-method result."""
    if not re.fullmatch(r"[0-9a-f]{40}", base):
        return UNKNOWN, {}
    commit = get("git/commits/" + base)
    revisions = [base]
    # The PR workflow is not triggered by pushes to Amain2. Verify a merge's second parent
    # has identical content before considering its PR results, including failed runs.
    if len(commit["parents"]) == 2:
        head = commit["parents"][1]["sha"]
        if get("git/commits/" + head)["tree"]["sha"] == commit["tree"]["sha"]:
            revisions.append(head)
    runs = []
    for sha in revisions:
        path = f"actions/workflows/pr-compile-unit-check.yml/runs?head_sha={sha}&per_page=10"
        for run in get(path)["workflow_runs"]:
            if (run["head_sha"] == sha and run["status"] == "completed"
                    and run["head_repository"]["full_name"] == repo and run["event"] == "pull_request"):
                runs.append(run)
    for run in sorted(runs, key=lambda item: item["run_started_at"], reverse=True):
        run_id = int(run["id"])
        artifacts = get(f"actions/runs/{run_id}/artifacts")["artifacts"]
        candidates = [a for a in artifacts if a["name"] == "android-runtime-evidence"
                      and a["created_at"] >= run["run_started_at"]]
        if not candidates:
            continue
        if len(candidates) != 1:
            break
        artifact = candidates[0]
        if (artifact["expired"] or artifact["size_in_bytes"] > 200 * 1024 * 1024
                or artifact["workflow_run"]["head_sha"] != run["head_sha"]):
            break
        data = get(f"actions/artifacts/{int(artifact['id'])}/zip", binary=True)
        if "sha256:" + hashlib.sha256(data).hexdigest() != artifact.get("digest"):
            break
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            outcomes = {}
            preliminary = {}
            for info in archive.infolist():
                if not Path(info.filename).match("TEST-*.xml") or info.file_size > 8 * 1024 * 1024:
                    continue
                r1 = DIAGNOSTICS + "/exhentai-external-race/"
                if info.filename.startswith((CONNECTED + "/", r1 + "xml/")):
                    target = outcomes
                elif info.filename.startswith(r1 + "preflight-xml/"):
                    # Isolation also executes some main-suite tests. Prefer the main result.
                    target = preliminary
                else:
                    continue
                for case in parse_xml(archive.read(info)):
                    value = case.status if case.status in (PASS, FAIL) else UNKNOWN
                    target[case.name] = value if case.name not in target else UNKNOWN
        link = f"https://github.com/{repo}/actions/runs/{run_id}/attempts/{int(run['run_attempt'])}"
        origin = "same tree, merged PR" if run["head_sha"] != base else "exact SHA"
        return f"[run {run_id}]({link}) ({origin})", preliminary | outcomes
    return UNKNOWN, {}


def render(suites, changed, base, history, phase="", planned=None):
    source_label, results = history
    lines = ["## Android runtime failure", ""]
    if phase:
        lines.append(phase)
        lines.append("")
    lines.extend([f"Amain2 {inline(base[:12] or UNKNOWN)} · {source_label}. "
                  "Diff labels describe file or area overlap only.", ""])
    if changed:
        paths = sorted(changed, key=lambda p: "/src/main/" not in p)
        lines.extend([f"<details><summary>Diff evidence ({len(paths)} changed paths)</summary>", ""])
        lines.extend("- " + inline(path) for path in paths[:12])
        if len(paths) > 12:
            lines.append(f"- … and {len(paths) - 12} more paths checked")
        lines.extend(["", "</details>", ""])
    if not any(s.label == "Main suite" for s in suites):
        before = any(s.label in ("Launcher recovery check", "Migration") for s in suites)
        if planned and (before or phase.startswith("Runtime APK build failed")):
            lines.extend([f"**Main suite** — not started · 0/{planned} finished · 0 passed · 0 failed · 0 skipped", ""])
        else:
            lines.extend(["**Main suite** — no execution evidence. Counts UNKNOWN.", ""])
    previous = set()
    for suite in suites:
        lines.extend([suite.counts(), ""])
        if suite.label == "Automatic recovery":
            for case in suite.cases:
                if case.name in previous and case.status == PASS:
                    lines.append(f"- **PASS on recovery** {inline(case.name)}")
        for case in suite.cases:
            if case.status not in (FAIL, INTERRUPTED):
                continue
            message = case.trace.strip().splitlines()[0] if case.trace.strip() else UNKNOWN
            previous.add(case.name)
            lines.append(f"- **{case.status}** {inline(case.name)} — {inline(message, 170)}  ")
            lines.append(f"  {overlap(case, changed)} · Amain2: **{results.get(case.name, UNKNOWN)}**")
        lines.append("")
    return "\n".join(lines).rstrip() + "\n"


def main():
    env = os.environ
    temp = Path(env["RUNNER_TEMP"])
    base = env["BASE_SHA"]
    changed = read(temp / "runtime-changed-files.txt").splitlines()
    exit_code = read(temp / "android-runtime-exit").strip()
    planned = selected_total(env.get("RUNTIME_CLASSES", ""))
    suites = executions(Path("app/build"), exit_code, planned)
    phase = ""
    if env.get("BUILD_OUTCOME") == "failure":
        phase = "Runtime APK build failed before instrumentation."
    elif env.get("RUNTIME_OUTCOME") != "failure":
        phase = "Failure outside the emulator step. See the failed job step."
    elif exit_code == "124":
        phase = "Runtime deadline reached (exit 124)."
    elif not suites:
        phase = "Emulator step failed without a test result. Cause UNKNOWN."
    history = (UNKNOWN, {})
    try:
        if any(c.status in (FAIL, INTERRUPTED) for s in suites for c in s.cases):
            deadline = time.monotonic() + 100
            history = baseline(base, env["GITHUB_REPOSITORY"],
                               lambda path, **kw: github(path, deadline=deadline, **kw))
    except (OSError, subprocess.SubprocessError, ValueError, TypeError, KeyError, ET.ParseError, zipfile.BadZipFile):
        pass  # Missing, expired, malformed or inaccessible evidence never implies a test outcome.
    with Path(env["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as summary:
        summary.write(render(suites, changed, base, history, phase, planned))


if __name__ == "__main__":
    main()
