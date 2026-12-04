#!/usr/bin/env python3
"""Allow one recovery only for the approved, pre-tap Local focus-stall signature."""
import argparse
import os
import re
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

CLASS = "org.koitharu.kotatsu.discovery.DiscoveryNavigationRuntimeTest"
METHOD = "matchedPreFeatureLocalTapFrames"
TARGET = (CLASS, METHOD)
ACTIVITY = "org.koitharu.kotatsu.main.ui.MainActivity"
WINDOW = "org.noirero.miyorare.debug/" + ACTIVITY
READINESS = "route=local readiness_timeout=true input_ready=false focus=false resumed=true attached=true visible=true"
INFRA = r"device offline|Test run failed to complete|INSTRUMENTATION_FAILED|Process crashed|No tests found|No connected devices"


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def report(results, log, classes, failures):
    reports = list(results.rglob("TEST-*.xml"))
    require(len(reports) == 1, "Expected one fresh Android device report")
    root = ET.parse(reports[0]).getroot()
    cases = list(root.iter("testcase"))
    keys = [(c.get("classname"), c.get("name")) for c in cases]
    failed = [c for c in cases if c.findall("failure")]
    require(root.tag in ("testsuites", "testsuite") and cases and
            len(keys) == len(set(keys)) and all(all(k) for k in keys), "Invalid test identities")
    require(set(c for c, _ in keys) == set(classes.split(",")), "Selected classes do not match XML")
    for node in [root, *root.findall("testsuite")]:
        suite_cases = list(node.iter("testcase"))
        require(node.get("tests") == str(len(suite_cases)) and
                node.get("failures") == str(sum(len(c.findall("failure")) for c in suite_cases)) and
                node.get("errors") == node.get("skipped") == "0" and
                not any(c.findall("error") or c.findall("skipped") for c in suite_cases),
                "Incomplete, inconsistent, skipped or errored XML")
    require(len(failed) == failures and root.get("failures") == str(failures), "Unexpected failed test count")
    command = log.read_text()
    require(not re.search(INFRA, command, re.I), "Other infrastructure failure")
    count = str(len(cases))
    require(re.findall(r"(?m)^Starting (\d+) tests? on .+$", command) == [count] and
            re.findall(r"(?m)^Finished (\d+) tests? on .+$", command) == [count], "Incomplete command test count")
    if failures:
        tasks = set(re.findall(r"Execution failed for task '([^']+)'", command))
        require(tasks == {":app:connectedDebugAndroidTest"} and
                "There were failing tests. See the report at:" in command and
                command.count("BUILD FAILED") == 1 and "BUILD SUCCESSFUL" not in command and
                not re.search(r"Build completed with \d+ failures", command), "Other Gradle failure")
    else:
        require(command.count("BUILD SUCCESSFUL") == 1 and "BUILD FAILED" not in command, "Recovery did not pass")
    return keys, failed


def classify(results, log, focus, classes, status):
    require(status == 1, "Unexpected command exit")
    _, failed = report(results, log, classes, 1)
    case = failed[0]
    require((case.get("classname"), case.get("name")) == TARGET, "Not the approved Local test")
    trace = case.find("failure").text or ""
    require(trace.startswith("androidx.compose.ui.test.ComposeTimeoutException:") and
            CLASS + ".matchedPreFeatureTapFrames(" in trace and CLASS + "." + METHOD + "(" in trace and
            ".waitUntil(" in trace and "Caused by:" not in trace and "Suppressed:" not in trace,
            "Not the original readiness timeout")
    logs = list(results.rglob(f"logcat-{CLASS}-{METHOD}.txt"))
    require(len(logs) == 1, "Expected the failing test's own logcat")
    messages = logs[0].read_text().splitlines()
    # Scope every diagnostic to this single test invocation, not global or previous-run logcat.
    identity = f"{METHOD}({CLASS})"
    starts = [i for i, line in enumerate(messages) if line.endswith("TestRunner: started: " + identity)]
    ends = [i for i, line in enumerate(messages) if line.endswith("TestRunner: finished: " + identity)]
    require(len(starts) == len(ends) == 1 and starts[0] < ends[0], "Missing test boundaries")
    messages = messages[starts[0] + 1:ends[0]]
    diag = [line.split(" I DiscoveryFocusDiag: ", 1)[1] for line in messages if " I DiscoveryFocusDiag: " in line]
    initials = [re.fullmatch(r"route=local readiness_initial_focus=false token=(\S+) uptime_ms=\d+", line) for line in diag]
    initials = [m for m in initials if m]
    require(len(initials) == 1 and initials[0][1] != "null" and diag.count(READINESS) == 1 and
            not any("focus_callback=true" in line for line in diag), "Initial focus/readiness signature missing")
    require(not any("MiyorareNavMatched:" in line and (" step=" in line or " repeat=" in line) for line in messages),
            "Navigation measurement had started")
    captures = [re.fullmatch(r"capture=(matched-local-\d+) start uptime_ms=\d+", line) for line in diag]
    captures = [m[1] for m in captures if m]
    require(len(captures) == 1, "Missing or ambiguous failure capture")
    name = captures[0]
    snapshots = [line for line in diag if line.startswith(f"capture={name} activity=")]
    require(len(snapshots) == 1, "Missing application snapshot")
    fields = dict(re.findall(r"(\w+)=(\S+)", snapshots[0]))
    required = dict(activity=ACTIVITY, lifecycle="RESUMED", finishing="false", destroyed="false",
                    activityFocus="false", decorFocus="false", attached="true", shown="true", display="0",
                    currentFocus="null", windowToken=initials[0][1])
    require(all(fields.get(k) == v for k, v in required.items()) and fields.get("task", "").isdigit(),
            "Application snapshot mismatch")
    require(any(line.startswith(f"capture={name} complete uptime_ms=") for line in diag), "Incomplete capture")

    def dump(kind):
        filename = f"{name}-{kind}.txt"
        paths = list(focus.rglob(filename))
        require(len(paths) == 1 and f"capture={name} saved={filename}" in diag, "Missing raw " + kind + " capture")
        data = paths[0].read_text()
        require("DUMP TIMEOUT" not in data and data.startswith(f"command=dumpsys -t 3 {kind} "), "Invalid " + kind + " dump")
        return data

    window, dispatcher = dump("window"), dump("input")
    current = re.findall(r"(?m)^\s*mCurrentFocus=Window\{(\w+) u0 " + re.escape(WINDOW) + r"\}\s*$", window)
    apps = re.findall(r"(?m)^\s*mFocusedApp=ActivityRecord\{\w+ u0 " + re.escape(WINDOW) + r" t(\d+)\}\s*$", window)
    require(len(current) == 1 and apps == [fields["task"]] and
            len(re.findall(r"(?m)^\s*mCurrentFocus=", window)) == 1 and
            len(re.findall(r"(?m)^\s*mFocusedApp=", window)) == 1, "WindowManager focus mismatch")
    require("Input Dispatcher State:" in dispatcher and
            re.findall(r"(?m)^\s*FocusedWindows:.*$", dispatcher) == ["  FocusedWindows: <none>"] and
            f"displayId=0, name='{current[0]} {WINDOW}' result='NOT_VISIBLE'" in dispatcher,
            "InputDispatcher signature mismatch")
    return "ACTUAL FAILURE - INFRASTRUCTURE-INCOMPLETE (owner-approved Discovery Local focus stall)"


def verify_recovery(original, original_log, recovered, recovered_log, classes, status):
    require(status == 0, "Recovery command failed")
    before, _ = report(original, original_log, classes, 1)
    after, _ = report(recovered, recovered_log, classes, 0)
    require(set(before) == set(after) and TARGET in after, "Recovery changed selected test inventory")
    return "ACTUAL PASS - complete original runtime scope after one infrastructure recovery"


class PolicyTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.xml = self.folder / "xml"
        self.focus = self.folder / "focus"
        self.xml.mkdir()
        self.focus.mkdir()
        self.log = self.folder / "gradle.log"
        self.classes = CLASS + ",test.Control"
        self.target = self.xml / "TEST-device.xml"
        self.logcat = self.xml / f"logcat-{CLASS}-{METHOD}.txt"
        self.capture = "matched-local-12345"
        self.trace = ("androidx.compose.ui.test.ComposeTimeoutException: Condition still not satisfied after 10000 ms\n"
                      "at androidx.compose.ui.test.AndroidComposeUiTestImpl.waitUntil(Test.kt:1)\n"
                      f"at {CLASS}.matchedPreFeatureTapFrames(Test.kt:2)\nat {CLASS}.{METHOD}(Test.kt:3)")
        self.write_report(self.xml, self.log, self.trace)
        self.logcat.write_text("I TestRunner: started: " + METHOD + "(" + CLASS + ")\n" + "\n".join(
            "fixture I DiscoveryFocusDiag: " + line for line in [
                "route=local readiness_initial_focus=false token=token uptime_ms=1000", READINESS,
                f"capture={self.capture} start uptime_ms=12345",
                f"capture={self.capture} activity={ACTIVITY} task=7 lifecycle=RESUMED finishing=false destroyed=false "
                "activityFocus=false decorFocus=false attached=true shown=true display=0 windowToken=token currentFocus=null",
                f"capture={self.capture} saved={self.capture}-window.txt",
                f"capture={self.capture} saved={self.capture}-input.txt",
                f"capture={self.capture} complete uptime_ms=12400",
            ]) + "\nI TestRunner: finished: " + METHOD + "(" + CLASS + ")\n")
        self.window = self.focus / f"{self.capture}-window.txt"
        self.input = self.focus / f"{self.capture}-input.txt"
        self.window.write_text(f"command=dumpsys -t 3 window start_ms=12345 end_ms=12350\n"
                               f"  mCurrentFocus=Window{{abc u0 {WINDOW}}}\n"
                               f"  mFocusedApp=ActivityRecord{{def u0 {WINDOW} t7}}\n")
        self.input.write_text(f"command=dumpsys -t 3 input start_ms=12351 end_ms=12360\nInput Dispatcher State:\n"
                              f"  FocusedWindows: <none>\n  FocusRequests:\n    displayId=0, name='abc {WINDOW}' result='NOT_VISIBLE'\n")

    def write_report(self, folder, log, trace):
        root = ET.Element("testsuites", tests="2", failures=str(int(trace is not None)), errors="0", skipped="0")
        case = ET.SubElement(root, "testcase", classname=CLASS, name=METHOD)
        if trace is not None:
            ET.SubElement(case, "failure").text = trace
        ET.SubElement(root, "testcase", classname="test.Control", name="control")
        ET.ElementTree(root).write(folder / "TEST-device.xml")
        log.write_text("Starting 2 tests on emulator-5554 - 15\nFinished 2 tests on emulator-5554 - 15\n" +
                       ("Execution failed for task ':app:connectedDebugAndroidTest'.\n"
                        "There were failing tests. See the report at: report\nBUILD FAILED\n" if trace else "BUILD SUCCESSFUL\n"))

    def classify(self):
        return classify(self.xml, self.log, self.focus, self.classes, 1)

    def test_exact_signature(self):
        self.assertIn("INFRASTRUCTURE-INCOMPLETE", self.classify())

    def test_changed_or_missing_signature_fails_closed(self):
        for path, old, new in (
            (self.logcat, "readiness_initial_focus=false", "readiness_initial_focus=true"),
            (self.logcat, READINESS, "route=local readiness_timeout=false"),
            (self.logcat, "activityFocus=false", "activityFocus=true"),
            (self.logcat, "currentFocus=null", "currentFocus=TextView"),
            (self.logcat, "lifecycle=RESUMED", "lifecycle=STARTED"),
            (self.logcat, "windowToken=token", "windowToken=other"),
            (self.logcat, "I TestRunner: finished:", "I TestRunner: missing:"),
            (self.window, "mCurrentFocus=Window{abc", "mCurrentFocus=Window{xyz"),
            (self.window, " t7}", " t8}"),
            (self.input, "FocusedWindows: <none>", "FocusedWindows: present"),
            (self.input, "NOT_VISIBLE", "NOT_FOCUSABLE"),
            (self.log, "Finished 2", "Finished 1"),
            (self.log, "BUILD FAILED", "device offline\nBUILD FAILED"),
        ):
            with self.subTest(path=path.name, old=old):
                original = path.read_text()
                self.assertIn(old, original)
                path.write_text(original.replace(old, new))
                with self.assertRaises(ValueError):
                    self.classify()
                path.write_text(original)
        self.input.unlink()
        with self.assertRaises(ValueError):
            self.classify()

    def test_assertions_and_additional_failures_are_not_retried(self):
        for trace in ("java.lang.AssertionError: selection", "java.lang.IllegalStateException: Home input failed:", self.trace + "\nSuppressed: other"):
            self.write_report(self.xml, self.log, trace)
            with self.assertRaises(ValueError):
                self.classify()
        self.write_report(self.xml, self.log, self.trace)
        root = ET.parse(self.target).getroot()
        root.set("failures", "2")
        ET.SubElement(root.findall("testcase")[1], "failure").text = "real assertion"
        ET.ElementTree(root).write(self.target)
        with self.assertRaises(ValueError):
            self.classify()

    def test_recovery_requires_complete_same_inventory_and_success(self):
        recovered = self.folder / "recovered"
        recovered.mkdir()
        log = self.folder / "recovery.log"
        self.write_report(recovered, log, None)
        def verify(status=0):
            return verify_recovery(self.xml, self.log, recovered, log, self.classes, status)
        self.assertIn("ACTUAL PASS", verify())
        with self.assertRaises(ValueError):
            verify(1)
        root = ET.parse(recovered / "TEST-device.xml").getroot()
        root.findall("testcase")[0].set("name", "differentTest")
        ET.ElementTree(root).write(recovered / "TEST-device.xml")
        with self.assertRaises(ValueError):
            verify()
        self.write_report(recovered, log, self.trace)
        with self.assertRaises(ValueError):
            verify()


    def test_wrapper_recovers_once_and_preserves_original_failure(self):
        collector = Path(__file__).with_name("collect-android-runtime-diagnostics.sh")
        for mode, expected_exit, expected_calls in (
            ("recover", 0, 2), ("persistent", 1, 2), ("assertion", 1, 1),
            ("incomplete", 1, 2), ("healthy", 0, 1), ("missing-capture", 1, 1),
        ):
            with self.subTest(mode=mode):
                work = self.folder / mode
                scripts = work / ".github/scripts"
                scripts.mkdir(parents=True)
                shutil.copy2(collector, scripts / collector.name)
                shutil.copy2(__file__, scripts / Path(__file__).name)
                first = work / "first"
                second = work / "second"
                shutil.copytree(self.xml, first)
                second.mkdir()
                shutil.copy2(self.log, work / "first.log")
                self.write_report(second, work / "second.log", self.trace if mode == "persistent" else None)
                if mode == "assertion":
                    self.write_report(first, work / "first.log", "java.lang.AssertionError: real regression")
                if mode == "healthy":
                    self.write_report(first, work / "first.log", None)
                if mode == "incomplete":
                    root = ET.parse(second / "TEST-device.xml").getroot()
                    root.findall("testcase")[0].set("name", "differentTest")
                    ET.ElementTree(root).write(second / "TEST-device.xml")
                original = (first / "TEST-device.xml").read_bytes()
                bin_dir = work / "bin"
                bin_dir.mkdir()
                commands = {
                    "git": "#!/bin/sh\nprintf '%040d\\n' 0\n",
                    "sudo": "#!/bin/sh\nexit 0\n",
                    "adb": '''#!/bin/sh
case "$1" in
  logcat) exec sleep 60 ;;
  get-state) echo device ;;
  shell|devices) exit 0 ;;
  pull)
    case "$2" in
      */window-focus)
        [ "$MOCK_MODE" != missing-capture ] || exit 1
        cp -R "$MOCK_FOCUS" "$3" ;;
      *) exit 0 ;;
    esac ;;
  *) exit 1 ;;
esac
''',
                    "runtime": '''#!/bin/sh
printf '%s\\n' "$*" >> calls.txt
case "$(wc -l < calls.txt)" in
  1) attempt=first ;;
  2) attempt=second ;;
  *) exit 99 ;;
esac
mkdir -p app/build/outputs/androidTest-results
cp -R "$attempt" app/build/outputs/androidTest-results/connected
cat "$attempt.log"
if grep -q 'BUILD FAILED' "$attempt.log"; then exit 1; fi
''',
                }
                for name, source in commands.items():
                    path = bin_dir / name
                    path.write_text(source)
                    path.chmod(0o755)
                env = {**os.environ, "PATH": str(bin_dir) + os.pathsep + os.environ["PATH"],
                       "MOCK_MODE": mode, "MOCK_FOCUS": str(self.focus), "RUNTIME_CLASSES": self.classes,
                       "DISCOVERY_FOCUS_RECOVERY": "true", "GITHUB_STEP_SUMMARY": str(work / "summary.txt")}
                arg = "-Pandroid.testInstrumentationRunnerArguments.class=" + self.classes
                result = subprocess.run(["bash", str(scripts / collector.name), "runtime", arg],
                                        cwd=work, env=env, capture_output=True, text=True, timeout=20)
                self.assertEqual(result.returncode, expected_exit, result.stdout + result.stderr)
                self.assertEqual((work / "calls.txt").read_text().splitlines(), [arg] * expected_calls)
                diagnostics = work / "app/build/reports/android-runtime-diagnostics"
                self.assertEqual((diagnostics / "command-exit-status.txt").read_text().strip(), str(expected_exit))
                if expected_calls == 2:
                    archive = diagnostics / "discovery-focus"
                    self.assertEqual((archive / "original-exit-status.txt").read_text().strip(), "1")
                    self.assertEqual((archive / "xml/TEST-device.xml").read_bytes(), original)
                    self.assertIn("INFRASTRUCTURE-INCOMPLETE", (archive / "classification.txt").read_text())
                    self.assertTrue((diagnostics / "runtime-command-attempt-2.txt").is_file())
                else:
                    self.assertFalse((diagnostics / "runtime-command-attempt-2.txt").exists())


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("mode", nargs="?", choices=("classify", "verify"))
    parser.add_argument("paths", nargs="*")
    args = parser.parse_args()
    if args.self_test:
        unittest.main(argv=[__file__])
    else:
        try:
            if args.mode == "classify" and len(args.paths) == 5:
                xml, log, focus, classes, status = args.paths
                print(classify(Path(xml), Path(log), Path(focus), classes, int(status)))
            elif args.mode == "verify" and len(args.paths) == 6:
                old, old_log, new, new_log, classes, status = args.paths
                print(verify_recovery(Path(old), Path(old_log), Path(new), Path(new_log), classes, int(status)))
            else:
                parser.error("Invalid arguments")
        except (ValueError, OSError, ET.ParseError) as error:
            parser.exit(1, f"Discovery focus recovery rejected: {error}\n")
