"""Small reproductions of the Android JUnit and Gradle records, without device dumps."""
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import textwrap
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

import android_runtime_metrics as metrics
import android_runtime_report as report
import android_network_preflight as network

ROOT = "org.koitharu.kotatsu."
NAV = ROOT + "discovery.DiscoveryNavigationRuntimeTest."
LOCAL = NAV + "matchedPreFeatureLocalTapFrames"
MOTION = NAV + "navigationMotionFrameTimingAndRapidSelectionEvidence"
PREFS = ROOT + "core.util.ext.PreferencesFlowTest.burstCoalescesRepeatedKeysWithoutDroppingDistinctKeys"
SRC = "app/src/main/kotlin/org/koitharu/kotatsu/"
PREF_FILE = SRC + "core/util/ext/Preferences.kt"
BASE = "59036a81228c284df4200ef87982a77bbd1ddabd"
REPO = "Noirero/Miyorare"


def junit(*cases, passed=0):
    root = ET.Element("testsuites")
    for i in range(passed):
        ET.SubElement(root, "testcase", classname="fixture.Passing", name=f"case{i}", time="0.1")
    for name, status, message in cases:
        cls, method = name.rsplit(".", 1)
        case = ET.SubElement(root, "testcase", classname=cls, name=method, time="1.0")
        if status == "interrupted":
            case.set("time", "-1.797476090625E9")
        elif status:
            ET.SubElement(case, status).text = message
    return ET.tostring(root)


class RuntimeReportTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.diag = self.root / report.DIAGNOSTICS
        self.diag.mkdir(parents=True)
        self.current = self.root / report.CONNECTED
        self.current.mkdir(parents=True)

    def render(self, status="", diff=(PREF_FILE,), history=None):
        return report.render(report.executions(self.root, status), diff, BASE, history or ("UNKNOWN", {}))

    def check_network(self, probe):
        self.elapsed = 0

        def advance(seconds):
            self.elapsed += seconds

        def run(*args, timeout):
            self.assertGreater(timeout, 0)
            self.assertLessEqual(timeout, min(8, 30 - self.elapsed))
            return probe(*args)

        return network.check_network(self.diag, run, clock=lambda: self.elapsed, pause=advance)

    def test_broken_guest_dns_stops_before_isolation_and_reports_no_main_passes(self):
        def offline(*args):
            if args[0] == "dumpsys":
                return 0, "  10.0.2.3 (12, 0, 12, 0, 0, -1ms, 1s) BROKEN"
            if args[0] == "ip":
                return 0, "default via 10.0.2.2 dev wlan0 table wlan0"
            return 2, "unknown host"

        self.assertFalse(self.check_network(offline))
        self.assertEqual(30, self.elapsed)
        evidence = (self.diag / "network-preflight.txt").read_text()
        for value in (*network.CONTROLS, "BROKEN", "default via", "unknown host", "elapsed=30.000s", network.FAILED):
            self.assertIn(value, evidence)
        self.assertTrue(evidence.rstrip().endswith(network.FAILED))
        summary = self.root / "summary.md"
        with patch.dict(os.environ, RUNNER_TEMP=str(self.root), BASE_SHA=BASE,
                        GITHUB_STEP_SUMMARY=str(summary), RUNTIME_OUTCOME="failure"), \
                patch.object(report, "selected_total", return_value=277), \
                patch.object(report, "executions", return_value=[]), \
                patch.object(report, "read", return_value=evidence):
            report.main()
        self.assertIn("Isolation not started", summary.read_text())
        self.assertIn("not started · 0/277 finished · 0 passed", summary.read_text())

    def test_route_required_but_icmp_and_live_source_are_not_preflight_gates(self):
        def probe(*args):
            if args[0] in ("ping", "ping6"):
                self.assertIn(args[-1], network.CONTROLS)
                if args[-1] == network.CONTROLS[0]:
                    return 1, "unknown host"
                return 1, f"PING {args[-1]} (192.0.2.1) 56(84) bytes of data.\n100% packet loss"
            if "get" in args:
                return route
            return 0, ""

        route = (2, "Network is unreachable")
        self.assertFalse(self.check_network(probe))
        route = (0, "192.0.2.1 via 10.0.2.2 dev wlan0")
        self.assertTrue(self.check_network(probe))
        self.assertEqual(0, self.elapsed)
        self.assertNotIn(network.FAILED, (self.diag / "network-preflight.txt").read_text())

    def test_network_waits_for_both_dns_and_a_usable_route_after_boot(self):
        def probe(*args):
            if args[0] in ("ping", "ping6"):
                if self.elapsed < 3:
                    return 2, "unknown host"
                return 0, f"PING {args[-1]} (192.0.2.1)"
            if "get" in args:
                return 0, "192.0.2.1 dev " + ("dummy0" if self.elapsed < 6 else "wlan0")
            return 0, ""

        self.assertTrue(self.check_network(probe))
        self.assertEqual(6, self.elapsed)
        evidence = (self.diag / "network-preflight.txt").read_text()
        for value in ("unknown host", "dev dummy0", "dev wlan0", "elapsed=6.000s"):
            self.assertIn(value, evidence)
        self.assertNotIn(network.FAILED, evidence)

    def test_slow_adb_commands_share_the_network_deadline(self):
        def stalled(*args, timeout):
            calls.append(timeout)
            self.elapsed += timeout
            return -1, "TimeoutExpired"

        calls = []
        self.elapsed = 0
        self.assertFalse(network.check_network(self.diag, stalled, clock=lambda: self.elapsed, pause=self.fail))
        self.assertEqual([8, 8, 8, 6], calls)
        self.assertEqual(30, self.elapsed)
        evidence = (self.diag / "network-preflight.txt").read_text()
        self.assertIn("TimeoutExpired", evidence)
        self.assertTrue(evidence.rstrip().endswith(network.FAILED))

    def test_real_failures_direct_source_test_area_and_no_overlap(self):
        # 49927505825 attempt 2, with the affected paths from the follow-up fixes.
        file = "app/src/androidTest/kotlin/org/koitharu/kotatsu/core/util/ext/PreferencesFlowTest.kt"
        case = report.Case(PREFS, report.FAIL, "java.lang.AssertionError: hot key was queued 67 times")
        self.assertIn("Related to diff · test file " + report.inline(file), report.overlap(case, [file]))
        view = report.Case(ROOT + "core.ui.widgets.SlidingBottomNavigationViewTest.hideWhileDetachedDoesNotForceMeasurement",
                           report.FAIL, "at " + ROOT + "core.ui.widgets.SlidingBottomNavigationView.<init>"
                           "(SlidingBottomNavigationView.kt:34)")
        widget = SRC + "core/ui/widgets/SlidingBottomNavigationView.kt"
        self.assertIn("Related to diff · stack frame " + report.inline(widget), report.overlap(view, [widget]))
        self.assertIn("Possibly related", report.overlap(case, [PREF_FILE]))
        self.assertIn("No demonstrated link", report.overlap(view, [PREF_FILE]))
        self.assertIn("UNKNOWN", report.overlap(view, []))

    def test_49950799911_attempt_1_original_and_timed_out_recovery(self):
        # Preserve counts and the actual failing/interrupted rows. Other passes are placeholders.
        focus = self.diag / "discovery-focus"
        (focus / "xml").mkdir(parents=True)
        (focus / "classification.txt").write_text(report.FOCUS + "\n")
        error = "androidx.compose.ui.test.ComposeTimeoutException: Condition still not satisfied after 10000 ms"
        (focus / "xml/TEST-device.xml").write_bytes(junit((LOCAL, "failure", error), passed=793))
        (self.diag / "runtime-command-attempt-1.txt").write_text(
            "Starting 794 tests on emulator-5554 - 15\nFinished 794 tests on emulator-5554 - 15\n")
        (self.diag / "runtime-command-attempt-2.txt").write_text(
            "Starting 794 tests on emulator-5554 - 15\n"
            "emulator-5554 - 15 Tests 571/794 completed. (0 skipped) (0 failed)\n")
        (self.current / "TEST-device.xml").write_bytes(
            junit((LOCAL, "", ""), (MOTION, "interrupted", ""), passed=570))
        out = self.render("124", history=("run 49830504805", {LOCAL: "PASS", MOTION: "PASS"}))
        for fact in ("794/794 finished · 793 passed · 1 failed · 0 skipped", error, "INFRASTRUCTURE-INCOMPLETE",
                     "NOT_VISIBLE", LOCAL, "PASS on recovery", "571/794 finished · 571 passed · 0 failed",
                     "1 interrupted · 222 not started", MOTION, "runtime timeout (exit 124)",
                     "No demonstrated link", PREF_FILE, "Amain2: **PASS**"):
            self.assertIn(fact, out)
        self.assertNotIn("572/794 finished", out)
        self.assertNotIn("runtime timeout", self.render())

    def test_skips_and_errors_do_not_pass_or_invent_history(self):
        (self.current / "TEST-device.xml").write_bytes(
            junit((LOCAL, "skipped", ""), (PREFS, "error", "hot key was queued 67 times")))
        (self.diag / "runtime-command-attempt-1.txt").write_text("Starting 2 tests on emulator")
        out = self.render()
        self.assertIn("2/2 finished · 0 passed · 1 failed · 1 skipped", out)
        self.assertIn("hot key was queued 67 times", out)
        self.assertIn("Amain2: **UNKNOWN**", out)
        self.assertNotIn("INFRASTRUCTURE-INCOMPLETE", out)

    def test_launcher_preflight_is_separate_from_planned_suite(self):
        name = ROOT + "favourites.ui.CategorySetsUiTest.menu"
        (self.diag / "phase.txt").write_text("preflight")
        (self.diag / "runtime-command-attempt-1.txt").write_text("Starting 1 test on emulator")
        (self.current / "TEST-device.xml").write_bytes(junit((name, "failure", "Menu missing")))
        out = report.render(report.executions(self.root, "1", 794), [], BASE, ("UNKNOWN", {}), planned=794)
        self.assertIn("not started · 0/794 finished", out)
        self.assertIn("Launcher recovery check", out)
        self.assertIn("Pixel Launcher ANR", out)
        self.assertIn(name, out)
        self.assertNotIn("1/794", out)

    def test_offline_recovery_preserves_original_and_separates_r1(self):
        (self.diag / "offline-xml").mkdir()
        (self.diag / "offline-xml/TEST-first.xml").write_bytes(junit((LOCAL, "interrupted", "")))
        (self.diag / "runtime-command-attempt-1.txt").write_text("Starting 2 tests on emulator\ndevice offline")
        (self.diag / "runtime-command-attempt-2.txt").write_text("Starting 2 tests on emulator")
        (self.current / "TEST-device.xml").write_bytes(junit((LOCAL, "", ""), (PREFS, "failure", "hot key")))
        r1 = self.diag / "exhentai-external-race"
        (r1 / "xml").mkdir(parents=True)
        (r1 / "xml/TEST-device.xml").write_bytes(junit(("fixture.R1.race", "failure", "replacement")))
        (r1 / "outcome.txt").write_text("ACTUAL FAILURE - KNOWN EXTERNAL PLATFORM LIMITATION (owner-approved R1)")
        out = self.render()
        self.assertIn("ADB device offline", out)
        self.assertIn("0/2 finished", out)
        self.assertIn("2/2 finished · 1 passed · 1 failed", out)
        self.assertIn("PASS on recovery", out)
        self.assertIn("R1 diagnostic", out)
        self.assertIn("non-gating", out)
        self.assertNotIn("2 failed", out)

    def test_gradle_failure_survives_missing_xml_and_unavailable_history(self):
        summary = self.root / "summary.md"
        (self.diag / "runtime-command-attempt-1.txt").write_text(
            f"Tests 778/794 completed. (0 skipped) (1 failed)\nExecute {LOCAL}: FAILED\n"
            "androidx.compose.ui.test.ComposeTimeoutException: Condition still not satisfied after 10000 ms\n")
        with patch.dict(os.environ, RUNNER_TEMP=str(self.root), BASE_SHA=BASE, GITHUB_REPOSITORY=REPO,
                        GITHUB_STEP_SUMMARY=str(summary), RUNTIME_OUTCOME="failure"), \
                patch.object(report, "executions", return_value=report.executions(self.root, "1")), \
                patch.object(report, "baseline", side_effect=TimeoutError):
            report.main()
        out = summary.read_text()
        for fact in (LOCAL, "ComposeTimeoutException", "Amain2: **UNKNOWN**", "778/794", "completion UNKNOWN"):
            self.assertIn(fact, out)

    def test_missing_xml_uses_last_progress_and_open_runner_event(self):
        (self.diag / "runtime-command-attempt-1.txt").write_text(
            "Tests 10/794 completed. (1 skipped) (0 failed)\ndevice offline")
        (self.diag / "device-logcat.txt").write_text(
            "I TestRunner: started: matchedPreFeatureLocalTapFrames(" + NAV[:-1] + ")\n")
        out = self.render()
        self.assertIn("10/794 finished · 9 passed · 0 failed · 1 skipped", out)
        self.assertIn("ADB device offline", out)
        self.assertIn(LOCAL, out)
        self.assertIn("unconfirmed", out)

    def test_baseline_requires_same_tree_exact_method_and_valid_evidence(self):
        data = io.BytesIO()
        with zipfile.ZipFile(data, "w") as z:
            z.writestr(report.DIAGNOSTICS + "/exhentai-external-race/preflight-xml/TEST-device.xml",
                       junit((MOTION, "", "")))
            z.writestr(report.CONNECTED + "/debug/TEST-device.xml",
                       junit((LOCAL, "", ""), (MOTION, "failure", "error"), (PREFS, "skipped", "")))
        blob = data.getvalue()
        head = "7" * 40
        run = dict(head_sha=head, id=49830504805, run_attempt=1, run_started_at="2026-12-16T15:16:52Z",
                   status="completed", event="pull_request", head_repository={"full_name": REPO})
        artifact = dict(name="android-runtime-evidence", id=1, expired=False, size_in_bytes=len(blob),
                        digest="sha256:" + hashlib.sha256(blob).hexdigest(),
                        workflow_run={"head_sha": head}, created_at="2026-12-16T16:39:32Z")
        tree = {"sha": "a" * 40}

        def get(path, binary=False):
            if path == "git/commits/" + BASE:
                return {"tree": {"sha": "a" * 40}, "parents": [{}, {"sha": head}]}
            if path == "git/commits/" + head:
                return {"tree": tree}
            if path.endswith("/artifacts"):
                return {"artifacts": [artifact]}
            if binary:
                return blob
            return {"workflow_runs": [run] if head in path else []}

        def history():
            return report.baseline(BASE, REPO, get)

        self.assertEqual(history()[1], {LOCAL: "PASS", MOTION: "FAIL", PREFS: "UNKNOWN"})
        with patch.dict(artifact, name="android-runtime-evidence-shard-3"):
            self.assertEqual(history()[1], {LOCAL: "PASS", MOTION: "FAIL", PREFS: "UNKNOWN"})
        for change in (dict(expired=True), dict(created_at="2026-12-15T00:00:00Z"),
                       dict(digest="bad"), dict(workflow_run={"head_sha": BASE})):
            with patch.dict(artifact, change):
                self.assertEqual(history(), ("UNKNOWN", {}))
        tree["sha"] = "b" * 40
        self.assertEqual(history(), ("UNKNOWN", {}))

    def test_failure_without_instrumentation_still_gets_a_summary(self):
        summary = self.root / "summary.md"
        with patch.dict(os.environ, RUNNER_TEMP=str(self.root), BASE_SHA=BASE, GITHUB_STEP_SUMMARY=str(summary),
                        BUILD_OUTCOME="failure"), patch.object(report, "baseline") as fetch:
            with patch.object(report, "executions", return_value=[]):
                report.main()
            fetch.assert_not_called()
        self.assertIn("Runtime APK build failed", summary.read_text())
        self.assertIn("Counts UNKNOWN", summary.read_text())

    def test_messages_are_one_line_and_credentials_are_redacted(self):
        text = report.inline("`\n## Example | authorization: Bearer secret")
        self.assertNotIn("secret", text)
        self.assertNotIn("\n", text)
        self.assertEqual(text.count("`"), 2)


class RuntimeMeasurementsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.diag = self.root / report.DIAGNOSTICS
        self.diag.mkdir(parents=True)
        self.current = self.root / report.CONNECTED / "TEST-device.xml"
        self.current.parent.mkdir(parents=True)
        self.cls = LOCAL.rsplit(".", 1)[0]
        self.methods = {self.cls: {LOCAL, MOTION}}
        self.env = dict(RUNTIME_CLASSES=self.cls, RUN_RUNTIME_ISOLATION="true")

    def measure(self, raw):
        self.current.write_bytes(raw)
        return metrics.measure(self.current, [self.cls], self.methods)[0]

    def test_complete_and_cross_context_timing(self):
        (self.diag / "runtime-command-attempt-1.txt").touch()
        (self.root / "isolation.xml").write_bytes(junit((LOCAL, "", ""), (MOTION, "", "")))
        self.current.write_bytes(junit((LOCAL, "", ""), (MOTION, "", "")).replace(b'1.0', b'2.5', 1))
        with patch.object(metrics, "inventory", return_value=self.methods), \
                patch.object(metrics, "isolation_plan", return_value=[self.cls]):
            suites, shared = metrics.collect(self.root, self.root, self.env)
        self.assertEqual(shared["main"], {"count": 2, "methods": sorted([LOCAL, MOTION])})
        self.assertEqual(suites["main"]["xml"], "complete")
        self.assertEqual(suites["main"]["outcomes"]["pass"], 2)
        self.assertEqual(suites["main"]["class_seconds"], {self.cls: 3.5})
        self.assertEqual(suites["isolation"]["class_seconds"], {self.cls: 2})
        self.assertEqual(next(iter(suites["main"]["slowest_seconds"])), LOCAL)
        self.assertIn(ROOT + "local.library.SmartLocalCoverPipelineTest", metrics.isolation_plan())

    def test_failure_is_a_result_and_not_a_pass_or_a_secret(self):
        data = self.measure(junit((LOCAL, "failure", "java.lang.AssertionError: secret"),
                                  (MOTION, "error", "private payload")))
        self.assertEqual(data["xml"], "complete")
        self.assertEqual(data["outcomes"]["pass"], 0)
        self.assertEqual(data["outcomes"]["assertion"], 1)
        self.assertEqual(data["outcomes"]["error"], 1)
        self.assertNotIn("secret", str(data))
        self.assertNotIn("private payload", str(data))
        data = self.measure(junit((LOCAL, "failure", "RuntimeException"), (MOTION, "skipped", "")))
        self.assertEqual(data["outcomes"]["other_failure"], 1)
        self.assertEqual(data["outcomes"]["skip"], 1)

    def test_missing_replaced_duplicate_and_interrupted(self):
        for extra in [(), ((LOCAL, "", ""),), (("unexpected.privatePayload", "", ""),)]:
            data = self.measure(junit((LOCAL, "", ""), *extra))
            self.assertEqual(data["xml"], "incomplete")
            self.assertEqual(data["missing_methods"], [MOTION])
            self.assertEqual(data["not_started"], report.UNKNOWN)
            self.assertNotIn("privatePayload", str(data))
        data = self.measure(junit((LOCAL, "", ""), (MOTION, "interrupted", "")))
        self.assertEqual(data["xml"], "incomplete")
        self.assertEqual(data["outcomes"]["interrupted"], 1)
        self.assertNotIn(MOTION, data["slowest_seconds"])

    def test_empty_truncated_unknown_and_never_started(self):
        for raw in (b"", b"<testsuite>", junit()):
            data = self.measure(raw)
            self.assertEqual(data["xml"], report.UNKNOWN)
            self.assertEqual(data["outcomes"]["pass"], report.UNKNOWN)
        self.current.write_bytes(junit((LOCAL, "", "")))
        self.assertEqual(metrics.measure(self.current, [self.cls], {})[0]["methods_planned"], report.UNKNOWN)
        with patch.object(metrics, "inventory", return_value=self.methods):
            suites, _ = metrics.collect(self.root, self.root, dict(self.env, BUILD_OUTCOME="failure"))
        self.assertEqual(suites["main"]["not_started"], 2)

    def test_adb_loss_does_not_credit_a_stale_retry(self):
        (self.diag / "runtime-command-attempt-1.txt").write_text("Tests 1/2 completed\ndevice offline")
        (self.diag / "runtime-command-attempt-2.txt").touch()
        (self.diag / "offline-xml").mkdir()
        self.current.write_bytes(junit((LOCAL, "interrupted", "")))
        (self.diag / "offline-xml/TEST-first.xml").write_bytes(self.current.read_bytes())
        with patch.object(metrics, "inventory", return_value=self.methods):
            suites, _ = metrics.collect(self.root, self.root, self.env)
            self.assertEqual(suites["main"]["last_progress"], [1, 2])
            self.assertTrue(suites["main"]["adb_offline"])
            self.assertEqual(suites["recovery"]["xml"], report.UNKNOWN)
            self.current.write_bytes(junit((LOCAL, "", ""), (MOTION, "", "")))
            suites, _ = metrics.collect(self.root, self.root, self.env)
        self.assertEqual(suites["main"]["outcomes"]["interrupted"], 1)
        self.assertEqual(suites["recovery"]["xml"], "complete")

    def test_timestamps_account_only_for_observed_intervals(self):
        def at(sec):
            return f"2026-12-21T04:00:{sec:02}Z"
        job = dict(created_at=at(0), started_at=at(2), completed_at=None,
                   steps=[dict(name=metrics.REAL_STEP, started_at=at(7), completed_at=at(40))])
        times = metrics.job_times(job, at(15))
        self.assertEqual(times["queue"], 2)
        self.assertEqual(times["emulator_setup_to_script"], 8)
        self.assertEqual(times["job_total"], report.UNKNOWN)
        self.assertEqual(times["upload_evidence"], report.UNKNOWN)
        job["completed_at"] = at(48)
        self.assertEqual(metrics.job_times(job, at(15))["job_total"], 46)
        times = self.root / "migration-install.times"
        times.write_text("10.123\n12.125\n")
        self.assertEqual(metrics.install_seconds(times), 2.002)
        times.write_text("10.123\n")
        self.assertEqual(metrics.install_seconds(times), report.UNKNOWN)

    def test_failing_command_remains_failed_after_workflow_reporting(self):
        # Exercise the actual post-step script in a disposable checkout without GitHub or a device.
        workflow = Path(".github/workflows/pr-compile-unit-check.yml").read_text()
        step = workflow.split("- name: " + metrics.STEPS["measurements"], 1)[1].split("- name:", 1)[0]
        self.assertIn("if: always()", step)
        self.assertIn("continue-on-error: true", step)
        command = textwrap.dedent(step.split("run: |", 1)[1])
        (self.root / ".github").mkdir()
        (self.root / ".github/scripts").symlink_to(Path(__file__).resolve().parent, target_is_directory=True)
        script = 'set -e\nstatus=0\n(exit 124) || status=$?\n' + command + '\nexit "$status"'
        (self.root / "android-runtime-exit").write_text("124")
        build = self.root / "app/build"
        diag = build / report.DIAGNOSTICS
        diag.mkdir(parents=True)
        (diag / "runtime-command-attempt-1.txt").write_text("Tests 1/2 completed\ndevice offline")
        env = dict(PATH=os.environ["PATH"], RUNNER_TEMP=str(self.root), PYTHONDONTWRITEBYTECODE="1",
                   GITHUB_STEP_SUMMARY=str(self.root / "summary"),
                   RUNTIME_CLASSES=self.cls, RUNTIME_OUTCOME="failure")
        result = subprocess.run(["bash", "-c", script], cwd=self.root, env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 124, result.stderr)
        data = json.loads((diag / "measurements.json").read_text())
        self.assertEqual(data["runtime"], "failure")
        self.assertEqual(data["timeout"], "exit 124")
        self.assertEqual(data["suites"]["main"]["xml"], report.UNKNOWN)
        self.assertIn("ADB offline", (self.root / "summary").read_text())
        self.assertIn("Last logged progress 1/2", result.stdout)


if __name__ == "__main__":
    unittest.main()
