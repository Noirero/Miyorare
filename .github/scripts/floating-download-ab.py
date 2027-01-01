"""Run the PR #1229 instrumentation comparison on one disposable Android 15 emulator."""

import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, redirect_stdout
import io
import json
import os
import re
import sqlite3
import subprocess
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import patch

PR = "1229"
SHA = "2a731f029cfea4a102c53671878406ea9ba6307c"
APP = "org.noirero.miyorare.debug"
TEST_APP = APP + ".test"
RUNNER = TEST_APP + "/org.koitharu.kotatsu.HiltTestRunner"
PREF = "show_floating_download"
PREF_FILE = f"shared_prefs/{APP}_preferences.xml"
ROOT = "org.koitharu.kotatsu."
CATEGORY = ROOT + "favourites.ui.CategorySetsUiTest#"
TARGETS = (
    CATEGORY + "longAndEmptySetRemainNavigableAcrossContentTypesAndWidths",
    CATEGORY + "globalManagementSwitchesPreserveMemoryUntilExplicitReselectionOrDeletion",
    ROOT + "discovery.DiscoveryNavigationRuntimeTest#matchedPreFeatureHubTapFrames",
)
CASES = [(target, enabled) for enabled in (False, True) for target in TARGETS]
ARTIFACT = Path("diagnostics-evidence")
DB_LOCATIONS = ("no_backup/androidx.work.workdb", "databases/androidx.work.workdb")
ACTIVE_QUERY = """SELECT count(*) FROM WorkSpec WHERE state IN (0, 1, 4)
    AND EXISTS (SELECT 1 FROM WorkTag WHERE work_spec_id = WorkSpec.id AND tag = 'download')"""
SCALES = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
ANR_TITLE = re.compile(r"Application Not Responding\b|\bANR(?: in|:)", re.I)
UNKNOWN = "UNKNOWN"
MAIN = APP + "/" + ROOT + "main.ui.MainActivity"


def validate(env, head):
    targets = tuple(target.strip() for target in env.get("TEST_TARGETS", "").split(","))
    binding = (env.get("PR_NUMBER"), env.get("EXPECTED_SHA"), head)
    mode = (env.get("TARGET_PLATFORM"), env.get("TEST_MODE"), env.get("TEST_REPEATS"))
    if binding != (PR, SHA, SHA) or mode != ("android", "isolated", "1") or targets != TARGETS:
        raise ValueError("A/B accepts only PR #1229 at the approved SHA, Android/isolated/1 and the three ordered targets")


def adb(serial, *args, timeout=12, check=True):
    return subprocess.run(["adb", "-s", serial, *args], capture_output=True, timeout=timeout, check=check)


def shell_text(serial, *args):
    try:
        return adb(serial, "shell", *args, timeout=4).stdout.decode(errors="replace")
    except subprocess.SubprocessError:
        return ""


def window_sample(dump):
    # On API 35 mCurrentFocus is in 'displays', not 'windows'. Ignore historical window dumps.
    current = dump.split("WINDOW MANAGER POLICY STATE")[-1]
    focuses = re.findall(r"(?m)^[ \t]*mCurrentFocus=([^\r\n]+)", current)
    for focus in focuses:
        if ANR_TITLE.search(focus):
            return focus.strip(), True
    for block in re.split(r"(?m)^[ \t]*Window #\d+ ", current)[1:]:
        if ANR_TITLE.search(block.partition("\n")[0]) and re.search(
            r"\b(?:mSurfaceShown|isVisible|isOnScreen)=true\b", block
        ):
            return block.partition("\n")[0], True
    if len(focuses) != 1 or "DUMP TIMEOUT" in dump:
        return UNKNOWN, False
    focus = focuses[0].strip()
    return (focus if focus == "null" or re.fullmatch(r"Window\{.+\}", focus) else UNKNOWN), False


def observe(serial):
    # This disposable emulator has no snapshot. Never clear its events between cases.
    # Catch short-lived dialogs and ANRs that did not take focus, including app ANRs.
    events = shell_text(serial, "logcat -b events -d -v brief -s am_anr:I && echo EVENTS_OK")
    if re.search(r"\bam_anr\s*\(", events):
        return UNKNOWN, "am_anr"
    focus, dialog = window_sample(shell_text(serial, "dumpsys", "-t", "2", "window"))
    if not dialog and not events.rstrip().endswith("EVENTS_OK"):
        return UNKNOWN, None
    return focus, "anr_dialog" if dialog else None


def health(serial):
    # A newly closed activity can briefly leave the display without focus.
    for attempt in range(3):
        focus, reason = observe(serial)
        if reason or focus not in (UNKNOWN, "null"):
            break
        if attempt < 2:
            time.sleep(0.5)
    state = {"focus": focus}
    if reason:
        return state, reason
    if focus in (UNKNOWN, "null"):
        return state, "focus_unavailable"
    state["boot_completed"] = shell_text(serial, "getprop", "sys.boot_completed").strip()
    state["scales"] = {key: shell_text(serial, "settings", "get", "global", key).strip() for key in SCALES}
    if state["boot_completed"] != "1" or not all(
        re.fullmatch(r"0(?:\.0+)?", value) for value in state["scales"].values()
    ):
        return state, "boot_or_scale_mismatch"
    return state, None


def view_sample(dump):
    # Report the node's visibility flag only. Even V does not establish pixel visibility or overlap.
    if re.search(r"DUMP TIMEOUT|Error dumping|timed out|RemoteException", dump, re.I):
        return UNKNOWN
    blocks = re.split(r"(?m)^[ \t]*ACTIVITY\s+", dump)[1:]
    if not blocks or blocks[0].split()[:1] != [MAIN]:
        return UNKNOWN
    _, header, tree = blocks[0].partition("View Hierarchy:")
    if not header or not re.search(r"(?m)^\s*(?:[\w.]+\.)?DecorView[{@]", tree):
        return UNKNOWN
    nodes = [line for line in tree.splitlines() if re.search(
        r"\bFloatingDownloadView\{|\b(?:app|org\.noirero\.miyorare\.debug):id/floating_download\b", line
    )]
    if not nodes:
        # The indicator is a child of android.R.id.content. A root alone may be a partial dump.
        return "absent" if "android:id/content" in tree else UNKNOWN
    flag = re.search(r"\{[0-9a-fA-F]+\s+([VIG])", nodes[0])
    if not flag or len(nodes) != 1:
        return UNKNOWN
    return {"V": "attached_visible_flag", "I": "attached_invisible", "G": "attached_gone"}[flag[1]]


def preference_xml(enabled):
    value = "true" if enabled else "false"
    return f'<map><boolean name="{PREF}" value="{value}" /></map>\n'.encode()


def prepare(serial, enabled):
    for package in (TEST_APP, APP):
        adb(serial, "shell", "am", "force-stop", package)
        result = adb(serial, "shell", "pm", "clear", package, timeout=30)
        if result.stdout.strip() != b"Success":
            raise RuntimeError(f"pm clear did not confirm a reset for {package}")
    adb(serial, "shell", "run-as", APP, "mkdir", "-p", "shared_prefs")
    payload = base64.b64encode(preference_xml(enabled)).decode()
    command = f"echo {payload} | base64 -d | run-as {APP} tee {PREF_FILE} >/dev/null"
    adb(serial, "shell", command)
    if read_file(serial, PREF_FILE) != preference_xml(enabled):
        raise RuntimeError("Indicator preference readback differs from the requested condition")


def read_file(serial, name):
    # Only fixed relative paths. shell -T preserves binary data and propagates remote exit codes.
    # None means confirmed missing. Permission errors, short reads and timeouts are not absence.
    script = (
        f'if [ -f {name} ]; then wc -c < {name} && cat {name}; '
        f'elif [ ! -e {name} ] && [ -x {Path(name).parent} ]; then echo missing; else exit 1; fi'
    )
    raw = adb(serial, "shell", "-T", f"run-as {APP} sh -c '{script}'", timeout=3).stdout
    if raw == b"missing\n":
        return None
    length, sep, data = raw.partition(b"\n")
    if not sep or not length.strip().isdigit() or int(length) != len(data) or len(data) > 8_000_000:
        raise ValueError("Unconfirmed file read")
    return data


def preference(serial):
    try:
        root = ET.fromstring(read_file(serial, PREF_FILE) or b"")
        nodes = root.findall(f"./boolean[@name='{PREF}']")
        if len(nodes) == 1:
            return {"true": True, "false": False}.get(nodes[0].get("value"))
    except (ET.ParseError, ValueError, subprocess.SubprocessError):
        pass
    return None


def queue_sample(serial):
    try:
        for name in DB_LOCATIONS:
            database = read_file(serial, name)
            if database is None:
                continue
            wal = read_file(serial, name + "-wal")
            if database != read_file(serial, name) or wal != read_file(serial, name + "-wal"):
                return None, "snapshot_changed"
            if wal:
                page_size = int.from_bytes(wal[8:12], "big")
                if (len(wal) < 32 or wal[:4] not in (b"7\x7f\x06\x82", b"7\x7f\x06\x83")
                        or page_size not in {1 << i for i in range(9, 17)}
                        or (len(wal) - 32) % (page_size + 24)):
                    return None, "partial_wal"
            with tempfile.TemporaryDirectory() as temp:
                copy = Path(temp) / "work.db"
                copy.write_bytes(database)
                if wal:
                    copy.with_name("work.db-wal").write_bytes(wal)
                with closing(sqlite3.connect(copy.as_uri() + "?mode=ro", uri=True)) as sql:
                    return sql.execute(ACTIVE_QUERY).fetchone()[0], "measured"
    except (ValueError, OSError, subprocess.SubprocessError, sqlite3.Error) as error:
        return None, type(error).__name__
    return None, "db_missing"


def capture_detail(serial, start):
    def elapsed():
        return round(time.monotonic() - start, 3)

    sample = {"start_s": elapsed(), "preference": preference(serial)}
    sample["queue_start_s"] = elapsed()
    sample["active_download_count"], sample["queue_status"] = queue_sample(serial)
    sample["view_start_s"] = elapsed()
    sample["indicator_view"] = view_sample(shell_text(serial, "dumpsys", "-t", "2", "activity", "top"))
    sample["end_s"] = elapsed()
    return sample


def result_status(output, target):
    cls, method = target.split("#")
    # Require exactly one start and one terminal record for the requested method.
    blocks = re.split(r"(?m)^INSTRUMENTATION_STATUS_CODE: (-?\d+)\s*$", output)
    if len(blocks) != 5 or blocks[1] != "1":
        return "incomplete"
    for block in (blocks[0], blocks[2]):
        for key, expected in (("class", cls), ("test", method), ("numtests", "1")):
            if re.findall(rf"(?m)^INSTRUMENTATION_STATUS: {key}=([^\r\n]*)", block) != [expected]:
                return "incomplete"
    if re.findall(r"(?m)^INSTRUMENTATION_CODE: (\S+)\s*$", output) != ["-1"]:
        return "incomplete"
    return {"0": "passed", "-1": "failed", "-2": "failed"}.get(blocks[3], "incomplete")


def classify(record):
    # A clean test exit alone says nothing about the quality of the A/B observations.
    details = record["detail_samples"]
    enabled = record["indicator_enabled"]
    gaps = []
    if record.get("stop_reason"):
        gaps.append(record["stop_reason"])
    if record["instrumentation"] not in ("passed", "failed"):
        gaps.append("instrumentation_incomplete")
    if not record.get("preference_verified") or record.get("final_preference") is not enabled:
        gaps.append("preference_unconfirmed")
    if not any(s["focused_window"] not in (UNKNOWN, "null") for s in record["samples"]):
        gaps.append("no_window_sample")
    if not details:
        gaps.append("no_live_detail")
    if any(d["active_download_count"] is None or d["indicator_view"] == UNKNOWN
           or d["preference"] is not enabled for d in details):
        gaps.append("incomplete_live_detail")
    if any(d["active_download_count"] not in (None, 0) for d in details):
        gaps.append("unexpected_download_in_idle_case")
    if any(d["indicator_view"].startswith("attached") for d in details):
        gaps.append("unexpected_indicator_in_idle_case")
    record["gaps"] = list(dict.fromkeys(gaps))
    record["status"] = "INCONCLUSIVE" if gaps else record["instrumentation"]
    return record


def monitor(serial, process, start, record, sampler):
    pending = None
    next_detail = start + 4
    lost = 0
    while True:
        focus, reason = observe(serial)
        now = time.monotonic()
        running = process.poll() is None
        if running:
            record["samples"].append({"seconds": round(now - start, 3), "focused_window": focus})
        if reason:
            record["anr_focus"] = focus
            return reason
        lost = lost + 1 if focus == UNKNOWN else 0
        if lost >= 3:
            return "focus_observation_lost"
        if now - start > 240:
            return "timeout"
        if not running:
            # A sample finishing during process teardown cannot establish in-test state.
            return None
        if pending is not None and pending.done():
            detail = pending.result()
            record["detail_samples"].append(detail)
            if detail["preference"] is not record["indicator_enabled"]:
                return "preference_drift"
            pending = None
            next_detail = now + 5
        if now >= next_detail and pending is None and focus != UNKNOWN:
            pending = sampler.submit(capture_detail, serial, start)
        time.sleep(0.5)


def run_case(serial, case, directory):
    target, enabled = case
    record = {"test": target, "indicator_enabled": enabled, "instrumentation": "not_run",
              "samples": [], "detail_samples": [], "health": {}}
    try:
        for phase in ("before_reset", "before_test"):
            state, reason = health(serial)
            record["health"][phase] = state
            if reason:
                record["stop_reason"] = reason
                return classify(record)
            if phase == "before_reset":
                prepare(serial, enabled)
                record["preference_verified"] = True
        start = time.monotonic()
        log_path = directory / "instrumentation.log"
        with ThreadPoolExecutor(max_workers=1) as sampler, log_path.open("wb") as log:
            process = subprocess.Popen(
                ["adb", "-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", "class", target, RUNNER],
                stdout=log, stderr=subprocess.STDOUT,
            )
            record["instrumentation"] = "incomplete"
            try:
                record["stop_reason"] = monitor(serial, process, start, record, sampler)
            finally:
                record["duration_s"] = round(time.monotonic() - start, 3)
                if process.poll() is None:
                    process.kill()
                    process.wait(timeout=10)
                    for package in (TEST_APP, APP):
                        adb(serial, "shell", "am", "force-stop", package, check=False)
        if not record.get("stop_reason"):
            if process.returncode == 0:
                record["instrumentation"] = result_status(log_path.read_text(errors="replace"), target)
            record["final_preference"] = preference(serial)
            state, reason = health(serial)
            record["health"]["after_test"] = state
            if record["final_preference"] is not enabled:
                reason = reason or "preference_drift"
            if record["instrumentation"] == "incomplete":
                reason = reason or "instrumentation_incomplete"
            record["stop_reason"] = reason
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        record["stop_reason"] = record.get("stop_reason") or "harness_error"
        record["error"] = str(error)
    return classify(record)


def execute(serial, artifact, run=run_case):
    rows = [{"test": target, "indicator_enabled": enabled, "status": "not_run"} for target, enabled in CASES]
    report = artifact / "floating-download-ab.json"
    for i, case in enumerate(CASES):
        directory = artifact / f"invocation-{i + 1:02d}"
        directory.mkdir(parents=True)
        rows[i] = run(serial, case, directory)
        statuses = {row["status"] for row in rows}
        if statuses == {"passed"}:
            outcome = "passed"
        elif statuses <= {"passed", "failed"}:
            outcome = "failed"
        else:
            outcome = "INCONCLUSIVE"
        summary = {"pr": PR, "head": SHA, "status": outcome, "runs": rows,
                   "scope": "Single boot, idle queue, OFF then ON. Samples do not prove causality or pixel coverage."}
        report.write_text(json.dumps(summary, indent=2) + "\n")
        print(f"A/B invocation {i + 1}: {rows[i]['status']} {rows[i].get('gaps', [])}", flush=True)
        if rows[i].get("stop_reason"):
            break
    return 0 if outcome == "passed" else 1


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--validate-only", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        return 0 if unittest.TextTestRunner().run(unittest.defaultTestLoader.loadTestsFromTestCase(Contract)).wasSuccessful() else 1
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    validate(os.environ, head)
    if args.validate_only:
        return 0
    devices = subprocess.check_output(["adb", "devices"], text=True).splitlines()[1:]
    serials = [line.split()[0] for line in devices if re.fullmatch(r"emulator-\d+\s+device\s*", line)]
    if len(serials) != 1:
        raise RuntimeError("A/B requires exactly one booted emulator")
    serial = serials[0]
    if shell_text(serial, "getprop", "ro.kernel.qemu").strip() != "1" or shell_text(
        serial, "getprop", "ro.build.version.sdk"
    ).strip() != "35":
        raise RuntimeError("A/B requires an Android 15 emulator")
    for folder in ("apk/debug", "apk/androidTest/debug"):
        apks = list((Path("app/build/outputs") / folder).glob("*.apk"))
        if len(apks) != 1:
            raise RuntimeError(f"Expected exactly one APK in {folder}")
        adb(serial, "install", "-t", "-r", str(apks[0]), timeout=120)
    return execute(serial, ARTIFACT)


class Contract(unittest.TestCase):
    def test_target_guard(self):
        env = {"PR_NUMBER": PR, "EXPECTED_SHA": SHA, "TARGET_PLATFORM": "android",
               "TEST_MODE": "isolated", "TEST_REPEATS": "1", "TEST_TARGETS": ",".join(TARGETS)}
        validate(env, SHA)
        for name, value in (("TEST_REPEATS", "3"), ("TEST_TARGETS", TARGETS[0]), ("PR_NUMBER", "1230")):
            with self.assertRaises(ValueError):
                validate({**env, name: value}, SHA)
        with self.assertRaises(ValueError):
            validate(env, "0" * 40)

    def test_reset_both_packages_each_time(self):
        for enabled in (False, True):
            with patch(__name__ + ".adb") as mock:
                mock.return_value.stdout = b"Success\n"
                with patch(__name__ + ".read_file", return_value=preference_xml(enabled)) as read:
                    prepare("serial", enabled)
                    read.assert_called_once_with("serial", PREF_FILE)
                calls = [c.args[2:] for c in mock.call_args_list]
                self.assertEqual(calls[:4], [(cmd, op, pkg) for pkg in (TEST_APP, APP)
                                            for cmd, op in (("am", "force-stop"), ("pm", "clear"))])
                self.assertIn(base64.b64encode(preference_xml(enabled)).decode(), calls[-1][0])

    def test_reset_rejects_clear_failure_or_wrong_preference(self):
        with patch(__name__ + ".adb") as mock:
            mock.return_value.stdout = b"Failed\n"
            with self.assertRaises(RuntimeError):
                prepare("serial", False)
            mock.return_value.stdout = b"Success\n"
            with patch(__name__ + ".read_file", return_value=preference_xml(True)):
                with self.assertRaises(RuntimeError):
                    prepare("serial", False)

    def test_anr_and_missing_focus(self):
        self.assertEqual((UNKNOWN, False), window_sample(""))
        for owner in ("system", APP, "com.android.systemui"):
            title = f"Window{{123 u0 Application Not Responding: {owner}}}"
            self.assertTrue(window_sample("  mCurrentFocus=" + title)[1])
            dump = f"mCurrentFocus=Window{{other}}\n  Window #1 {title}:\n    mSurfaceShown="
            self.assertTrue(window_sample(dump + "true")[1])
            self.assertFalse(window_sample(dump + "false")[1])
        with patch(__name__ + ".shell_text", return_value="I/am_anr  (  421): [0,123,app,...]"):
            self.assertEqual(observe("serial")[1], "am_anr")

    def test_health_checks(self):
        with patch(__name__ + ".observe", return_value=(UNKNOWN, None)) as sample, \
                patch(__name__ + ".shell_text") as shell, patch("time.sleep"):
            self.assertEqual(health("serial")[1], "focus_unavailable")
            self.assertEqual(sample.call_count, 3)
            sample.return_value = ("Window{abc u0 launcher}", None)
            for boot, value, ok in [("1", "0.0", True), ("1", "1", False), ("0", "0", False), ("1", "", False)]:
                shell.side_effect = [boot, "0", value, "0.0"]
                self.assertEqual(health("serial")[1] is None, ok)

    def test_view_needs_live_hierarchy_and_visibility_flags(self):
        node = f"ACTIVITY {MAIN} pid=123\n  View Hierarchy:\n"
        self.assertEqual(view_sample(node), UNKNOWN)
        node += "    DecorView@abc[MainActivity]\n"
        self.assertEqual(view_sample(node), UNKNOWN)
        node += "      android.widget.FrameLayout{abc V..... #1020002 android:id/content}\n"
        self.assertEqual(view_sample(node), "absent")
        self.assertEqual(view_sample(node.replace(APP, "other")), UNKNOWN)
        self.assertEqual(view_sample(node + "DUMP TIMEOUT"), UNKNOWN)
        for letter, expected in (("V", "attached_visible_flag"), ("G", "attached_gone"),
                                 ("I", "attached_invisible"), ("?", UNKNOWN)):
            self.assertEqual(view_sample(node + "  FloatingDownloadView{abc " + letter + "....}"), expected)

    def test_method_identity_and_completion(self):
        target = TARGETS[0]
        cls, method = target.split("#")
        fields = (f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: numtests=1\n"
                  f"INSTRUMENTATION_STATUS: test={method}\n")
        output = fields + "INSTRUMENTATION_STATUS_CODE: 1\n" + fields + "INSTRUMENTATION_STATUS_CODE: 0\n"
        self.assertEqual(result_status(output, target), "incomplete")
        output += "INSTRUMENTATION_CODE: -1\n"
        self.assertEqual(result_status(output, target), "passed")
        self.assertEqual(result_status(output.replace("CODE: 0", "CODE: -2"), target), "failed")
        self.assertEqual(result_status(output, TARGETS[1]), "incomplete")
        self.assertEqual(result_status(output + output, target), "incomplete")

    def test_file_read_protocol(self):
        with patch(__name__ + ".adb") as mock:
            for raw, expected in [(b"missing\n", None), (b"0\n", b""), (b"3\nA\x00B", b"A\x00B")]:
                mock.return_value.stdout = raw
                self.assertEqual(read_file("serial", PREF_FILE), expected)
            for raw in (b"", b"Permission denied", b"3\nab", b"missing\nerror"):
                mock.return_value.stdout = raw
                with self.assertRaises(ValueError):
                    read_file("serial", PREF_FILE)

    def test_queue_uses_uncheckpointed_wal_and_rejects_unstable_reads(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "work.db"
            with closing(sqlite3.connect(path)) as sql:
                sql.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE WorkSpec(id TEXT PRIMARY KEY, state INTEGER);
                CREATE TABLE WorkTag(work_spec_id TEXT, tag TEXT);
                PRAGMA wal_checkpoint(TRUNCATE);
                INSERT INTO WorkSpec VALUES('active', 1),('waiting', 4),('done', 2),('other', 0);
                INSERT INTO WorkTag VALUES('active','download'),('waiting','download'),
                    ('done','download'),('other','refresh');
                """)
                db = path.read_bytes()
                wal = path.with_name("work.db-wal").read_bytes()
        for reads, count in [
            ([db, wal, db, wal], 2), ([db, None, db, None], 0),
            ([db, wal, db + b"x"], None), ([db, wal, db, None], None),
            ([db, wal[:-1], db, wal[:-1]], None), ([None, None], None),
            ([db, subprocess.TimeoutExpired("adb", 3)], None),
            ([db, subprocess.CalledProcessError(1, "adb")], None),
        ]:
            with patch(__name__ + ".read_file", side_effect=reads):
                self.assertEqual(queue_sample("serial")[0], count)

    def test_incomplete_evidence_cannot_pass(self):
        detail = {"preference": False, "indicator_view": "absent", "active_download_count": 0}
        row = {"indicator_enabled": False, "instrumentation": "passed", "preference_verified": True,
               "final_preference": False, "samples": [{"focused_window": "Window{abc}"}], "detail_samples": [detail]}
        self.assertEqual(classify(row.copy())["status"], "passed")
        for change in ({"active_download_count": None}, {"active_download_count": 1},
                       {"indicator_view": UNKNOWN}, {"indicator_view": "attached_gone"}, {"preference": True}):
            self.assertEqual(classify({**row, "detail_samples": [{**detail, **change}]})["status"], "INCONCLUSIVE")
        for change in ({"samples": []}, {"samples": [{"focused_window": "null"}]},
                       {"detail_samples": []}, {"final_preference": None},
                       {"instrumentation": "incomplete"}, {"samples": [{"focused_window": UNKNOWN}]}):
            self.assertEqual(classify({**row, **change})["status"], "INCONCLUSIVE")

    def test_monitor_stops_and_cleans_up(self):
        for signal, reason in [(("Window{anr}", "anr_dialog"), "anr_dialog"),
                               ((UNKNOWN, None), "focus_observation_lost")]:
            with tempfile.TemporaryDirectory() as tmp, patch(__name__ + ".health", return_value=({}, None)), \
                    patch(__name__ + ".prepare"), patch(__name__ + ".observe", return_value=signal), \
                    patch(__name__ + ".adb") as stop, patch("time.sleep"), patch("subprocess.Popen") as popen:
                popen.return_value.poll.return_value = None
                result = run_case("serial", CASES[0], Path(tmp))
                self.assertEqual(result["stop_reason"], reason)
                self.assertEqual(result["status"], "INCONCLUSIVE")
                popen.return_value.kill.assert_called_once()
                self.assertEqual([c.args[-1] for c in stop.call_args_list], [TEST_APP, APP])

    def test_stop_before_launch_and_after_scale_drift(self):
        for stage in range(3):
            with tempfile.TemporaryDirectory() as tmp, patch(__name__ + ".health") as check, \
                    patch(__name__ + ".prepare") as reset, patch(__name__ + ".monitor", return_value=None), \
                    patch(__name__ + ".preference", return_value=False), patch("subprocess.Popen") as popen:
                popen.return_value.poll.return_value = 0
                reason = "boot_or_scale_mismatch" if stage == 2 else "am_anr"
                check.side_effect = [({}, None)] * stage + [({}, reason)]
                row = run_case("serial", CASES[0], Path(tmp))
                self.assertEqual(row["stop_reason"], reason)
                self.assertEqual(reset.call_count, int(stage > 0))
                self.assertEqual(popen.call_count, int(stage == 2))

    def test_order_report_and_stop(self):
        for stop_at, exit_code in [(None, 0), (0, 1), (3, 1), (5, 1)]:
            seen = []

            def fake(serial, case, directory):
                seen.append(case)
                if len(seen) - 1 == stop_at:
                    return {"status": "INCONCLUSIVE", "stop_reason": "anr_dialog"}
                return {"status": "passed"}

            with tempfile.TemporaryDirectory() as tmp, redirect_stdout(io.StringIO()):
                root = Path(tmp)
                self.assertEqual(execute("serial", root, fake), exit_code)
                report = json.loads((root / "floating-download-ab.json").read_text())
            count = 6 if stop_at is None else stop_at + 1
            self.assertEqual(seen, [(t, on) for on in (False, True) for t in TARGETS][:count])
            self.assertEqual(report["status"], "INCONCLUSIVE" if exit_code else "passed")
            self.assertEqual([r["status"] for r in report["runs"][count:]], ["not_run"] * (6 - count))


if __name__ == "__main__":
    raise SystemExit(main())
