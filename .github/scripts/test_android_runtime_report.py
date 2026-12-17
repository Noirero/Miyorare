"""Small reproductions of the Android JUnit and Gradle records, without device dumps."""
import hashlib
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

import android_runtime_report as report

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


if __name__ == "__main__":
    unittest.main()
