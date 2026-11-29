"""Host-only contract tests. No test here invokes Android or Gradle."""
from contextlib import redirect_stderr
from hashlib import sha256
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest.mock import Mock, patch
from urllib.request import Request
from xml.etree import ElementTree as ET
from zipfile import ZipFile

import host_diagnostic as host
from trace_evidence import NS, SOURCES, inspect_trace

WALL = 1_700_000_000 * NS


def varint(number):
    result = bytearray()
    while number >= 128:
        result.append((number & 127) | 128)
        number >>= 7
    result.append(number)
    return bytes(result)


def wire(number, value, kind=None):
    if isinstance(value, bytes):
        return varint(number * 8 + 2) + varint(len(value)) + value
    if kind in (1, 5):
        return varint(number * 8 + kind) + value.to_bytes(8 if kind == 1 else 4, "little")
    return varint(number * 8) + varint(value)


def packet(*parts):
    return wire(1, b"".join(parts))


def sample_trace(*, loss=0, start=NS, target=True, absent=None, raw_input=False,
                 delta=0, repeated_drop=False, duration=180_000, sink=False):
    def clock_at(at, offset):
        return packet(wire(6, wire(1, wire(1, 1) + wire(2, at + offset)) + wire(1, wire(1, 6) + wire(2, at))))

    def service(at, event):
        return packet(wire(8, at), wire(69, wire(event, 1)))

    name = b"org.noirero.miyorare.debug/org.koitharu.kotatsu.main.ui.MainActivity"
    if sink:
        name = b"ActivityRecordInputSink " + name
    composition = wire(1, 42) + wire(2, name) + wire(20, wire(4, 0, 5))
    if target:
        composition += wire(47, wire(8, 1) + wire(17, 0))
    layer = wire(93, wire(1, 4 * NS, 1) + wire(3, wire(1, composition)))
    wm = wire(112, wire(6, wire(1, 3 * NS, 1) + wire(3, b"\x08\x01")))
    transaction = wire(94, wire(1, 4 * NS))
    transition = wire(96, wire(1, 6) + wire(2, 3 * NS) + wire(9, 5 * NS))
    stream = b""
    for index, payload in enumerate((wm, layer, transaction, transition), start=1):
        if index != absent:
            stream += packet(wire(10, index), wire(42, 1), payload)
    if repeated_drop:
        stream += packet(wire(10, 2), wire(42, 1), layer)
    if raw_input:
        stream += packet(wire(112, wire(5, b"\x08\x01")))
    config = wire(3, duration) + b"".join(wire(2, wire(1, wire(1, name.encode()))) for name in SOURCES)
    return (
        packet(wire(33, config)) + clock_at(NS, WALL) + service(start, 1)
        + stream + clock_at(6 * NS, WALL + delta)
        + service(7 * NS, 5) + packet(wire(35, wire(1, wire(3, loss)) + wire(15, 1)))
    )


def row(second, tag, message, pid=102):
    return f"17000000{second:02d}.123456 {pid} 103 I {tag}: {message}\n"


def start(second, test, pid=102):
    return row(second, "TestRunner", f"started: {test}({host.CLASS})", pid)


def synthetic_log(ready=False, include_complete=True):
    yield start(1, host.EARLY)
    for index, method in enumerate((*host.PREDECESSORS, host.TARGET), 2):
        yield start(index, method)
    yield row(6, "ActivityTaskManager", f"START u0 {{cmp={host.TARGET_WINDOW[0].decode()}}} result code=0", pid=54)
    yield row(7, "DiscoveryFocusDiag", "route=local readiness_initial_focus=false token=synthetic")
    state = "focus=true resumed=true attached=true visible=true wait_ms=0" if ready else (
        "focus=false resumed=true attached=true visible=true wait_ms=10011"
    )
    yield row(8, "MiyorareNavMatched",
              f"scenario=matched_pre_feature_local_tap input_ready={str(ready).lower()} {state}")
    if not ready:
        yield row(8, "DiscoveryFocusDiag", "capture=matched-local-123 start uptime_ms=123")
        if include_complete:
            yield row(9, "DiscoveryFocusDiag", "capture=matched-local-123 complete uptime_ms=124")
    yield row(10, "TestRunner", f"finished: {host.TARGET}({host.CLASS})")


def make_suite(folder, cases):
    folder.mkdir(parents=True)
    suite = ET.Element("testsuite", tests=str(len(cases)))
    for attributes, failure in cases:
        case = ET.SubElement(suite, "testcase", attrib=attributes)
        if failure:
            ET.SubElement(case, "failure").text = failure
    ET.ElementTree(suite).write(folder / "TEST-mock_app-.xml")


class TraceContract(unittest.TestCase):
    def test_four_sources_and_target_input_metadata(self):
        with tempfile.TemporaryDirectory() as temporary:
            p = Path(temporary) / "trace"
            p.write_bytes(sample_trace())
            info = inspect_trace(p, WALL + 2 * NS, WALL + 6 * NS, host.TARGET_WINDOW, 180_000)
            self.assertTrue(info["valid"], info)
            self.assertEqual(info["target_input_layer_samples"], 1)
            self.assertEqual(info["target_input_layer_ids"], [42])
            self.assertEqual(len(info["sha256"]), 64)

    def test_loss_actions_and_clock_fail_closed(self):
        for args in ({"loss": 1}, {"absent": 4}, {"raw_input": True}, {"target": False},
                     {"start": 3 * NS}, {"start": 2 * NS}, {"delta": NS}, {"repeated_drop": True},
                     {"duration": 12_000}, {"sink": True}):
            with self.subTest(args=args), tempfile.TemporaryDirectory() as temporary:
                p = Path(temporary) / "trace"
                p.write_bytes(sample_trace(**args))
                self.assertFalse(inspect_trace(p, WALL + 2 * NS, WALL + 6 * NS, host.TARGET_WINDOW, 180_000)["valid"])

    def test_truncation_cannot_be_classified_as_complete(self):
        with tempfile.TemporaryDirectory() as temporary:
            p = Path(temporary) / "trace"
            p.write_bytes(sample_trace()[:-1])
            with self.assertRaisesRegex(ValueError, "Truncated"):
                inspect_trace(p, WALL + 2 * NS, WALL + 6 * NS, host.TARGET_WINDOW, 180_000)

    def test_prelaunch_only_payload_does_not_cover_local_phase(self):
        with tempfile.TemporaryDirectory() as temporary:
            p = Path(temporary) / "trace"
            p.write_bytes(sample_trace())
            info = inspect_trace(
                p, WALL + 2 * NS, WALL + 6 * NS, host.TARGET_WINDOW, 180_000,
                target_interval=(WALL + 5 * NS + NS // 2, WALL + 6 * NS),
            )
            self.assertFalse(info["valid"], info)
            self.assertEqual(info["target_input_layer_samples"], 0)

    def test_only_validated_trace_reaches_upload_path(self):
        for kind in ("valid", "raw", "legacy-raw", "hidden-raw", "malformed"):
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as temporary:
                evidence = Path(temporary)
                quarantine = evidence / "quarantine"
                quarantine.mkdir()
                partial = quarantine / "winscope.partial"
                data = sample_trace(raw_input=kind == "raw")
                if kind == "legacy-raw":
                    data += packet(wire(106, b"\x08\x01"))
                if kind == "hidden-raw":
                    data += packet(wire(112, wire(5, b"\x08\x01")), wire(112, wire(6, b"")))
                if kind == "malformed":
                    data = data[:-1]
                partial.write_bytes(data)
                process = Mock()
                process.wait.return_value = process.poll.return_value = 0
                quarantined = host.trace_finish(evidence, process, time.monotonic() + 1)
                self.assertEqual(quarantined, partial)
                final = evidence / "winscope.pftrace"
                self.assertFalse(final.exists())
                args = (evidence, quarantined, WALL + 2 * NS, WALL + 6 * NS, host.TARGET_WINDOW, 180_000)
                if kind == "malformed":
                    with self.assertRaises(ValueError):
                        host.validate_trace(*args)
                else:
                    self.assertEqual(host.validate_trace(*args)["valid"], kind == "valid")
                self.assertEqual(final.exists(), kind == "valid")
                self.assertEqual(partial.exists(), kind != "valid")

    def test_host_trace_timeout_cleans_up_owned_transport(self):
        process = Mock()
        process.poll.return_value = None
        process.wait.side_effect = [subprocess.TimeoutExpired("mock-transport", 1), 0]
        with self.assertRaises(subprocess.TimeoutExpired):
            host.trace_finish(Path("/unused"), process, time.monotonic())
        process.terminate.assert_called_once()
        process.kill.assert_not_called()

    def test_failed_or_empty_extraction_never_creates_final_trace(self):
        with tempfile.TemporaryDirectory() as temporary:
            evidence = Path(temporary)
            (evidence / "quarantine").mkdir()
            (evidence / "quarantine/winscope.partial").touch()
            for status in (9, 0):
                with self.subTest(status=status):
                    process = Mock()
                    process.wait.return_value = status
                    process.poll.return_value = status
                    with self.assertRaises(host.Invalid):
                        host.trace_finish(evidence, process, time.monotonic() + 1)
                    self.assertFalse((evidence / "winscope.pftrace").exists())


class MarkerContract(unittest.TestCase):
    def test_exact_start_predecessors_target_readiness_and_capture(self):
        markers = host.Markers()
        self.assertFalse(markers.add(row(0, "Other", host.EARLY)))
        self.assertEqual([markers.add(line) for line in synthetic_log()].count(True), 1)
        self.assertEqual(markers.interval(), (WALL + 2 * NS + 123456000, WALL + 9 * NS + 123456000))
        self.assertEqual(markers.events["launch"], WALL + 6 * NS + 123456000)
        self.assertEqual(markers.capture_id, "matched-local-123")

    def test_hub_and_cross_pid_are_ignored_or_invalidated(self):
        markers = host.Markers()
        rows = list(synthetic_log())
        rows[2] = start(3, host.PREDECESSORS[1], pid=404)
        for line in rows:
            markers.add(line)
        with self.assertRaises(host.Invalid):
            markers.interval()
        markers = host.Markers()
        for line in rows[:5]:
            markers.add(line)
        markers.add(row(6, "MiyorareNavMatched", "scenario=matched_pre_feature_hub_tap input_ready=false"))
        self.assertIsNone(markers.readiness)

    def test_duplicate_early_never_starts_a_second_trace(self):
        markers = host.Markers()
        self.assertTrue(markers.add(start(1, host.EARLY)))
        self.assertFalse(markers.add(start(2, host.EARLY)))
        self.assertTrue(markers.invalid)

    def test_partial_or_missing_readiness_is_incomplete(self):
        markers = host.Markers()
        for line in list(synthetic_log())[:5]:
            markers.add(line)
        with self.assertRaises(host.Invalid):
            markers.interval()

    def test_failure_requires_matching_capture_complete_even_if_junit_finished(self):
        for mode in ("absent", "wrong-id"):
            with self.subTest(mode=mode):
                markers = host.Markers()
                for line in synthetic_log(include_complete=mode != "absent"):
                    if " complete " in line and mode == "wrong-id":
                        line = line.replace("matched-local-123", "matched-local-456")
                    markers.add(line)
                with self.assertRaises(host.Invalid):
                    markers.interval()


class HostContract(unittest.TestCase):
    def test_sources_missing_blocks_before_sample(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(
            host, "adb", side_effect=["0", "fake Perfetto", SOURCES[0]],
        ) as adb:
            with self.assertRaisesRegex(host.Invalid, "producers"):
                host.query_capability({}, Path(directory), host.PREFLIGHT_REF, {})
            self.assertEqual(adb.call_count, 3)

    def test_root_requires_separately_approved_ref(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(
            host, "PACKAGE", Path(directory),
        ), patch.object(host, "adb", return_value="2000") as adb:
            with self.assertRaisesRegex(host.Invalid, "separate owner approval"):
                host.query_capability({}, Path(directory), host.PREFLIGHT_REF, {})
            adb.assert_called_once_with("shell", "id", "-u")

    def test_wrong_guest_never_reaches_selector(self):
        actual = {"boot_id": "two", "fingerprint": "changed"}
        approved = {"guest": {"boot_id": "one", "fingerprint": "original"}}
        with patch.object(host, "verified_preflight", return_value=approved), patch.object(host, "verify_plan") as plan:
            with self.assertRaisesRegex(host.Invalid, "fresh boot matching"):
                host.diagnose(Path("."), Path("."), actual, {})
            plan.assert_not_called()

    def test_trace_failure_preserves_command_exit_and_single_attempt(self):
        with tempfile.TemporaryDirectory() as directory:
            evidence = Path(directory)
            reports = evidence / "reports"
            reports.mkdir()
            (reports / "device-logcat.txt").write_text("".join(synthetic_log()))
            test_process = Mock()
            test_process.poll.return_value = 37
            test_process.wait.return_value = 37
            capture_process = Mock()
            capture_process.poll.return_value = 2
            old_args = ["./gradlew", "connectedDebugAndroidTest", "original-flag"]
            with patch.object(host, "REPORTS", reports), patch.dict(
                os.environ, {"DISCOVERY_EVIDENCE": directory, "DISCOVERY_BOOT_ID": "mock-boot"},
            ), patch.object(host, "adb", return_value="mock-boot"), \
                    patch.object(host, "verify_prelude", return_value={}), \
                    patch.object(host.subprocess, "Popen", return_value=test_process) as spawn, \
                    patch.object(host, "trace_start", return_value=capture_process) as tracing, \
                    patch.object(host, "trace_finish", side_effect=host.Invalid("missing stream")):
                self.assertEqual(host.observe(old_args), 37)
                spawn.assert_called_once_with(old_args)
                tracing.assert_called_once()
            self.assertEqual(host.load_json(evidence / "suite-command.json")["exit_status"], 37)
            self.assertFalse(host.load_json(evidence / "trace-validation.json")["valid"])
            self.assertIn("original-flag", (evidence / "suite-attempt.txt").read_text())

    def test_bad_prelude_does_not_start_full_suite(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {"DISCOVERY_EVIDENCE": directory}), \
                patch.object(host, "verify_prelude", side_effect=host.Invalid("R1 drift")), \
                patch.object(host.subprocess, "Popen") as spawn, redirect_stderr(io.StringIO()):
            self.assertEqual(host.observe(["./gradlew", "connectedDebugAndroidTest"]), 78)
            spawn.assert_not_called()

    def test_reboot_after_prelude_does_not_start_full_suite(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(
            os.environ, {"DISCOVERY_EVIDENCE": directory, "DISCOVERY_BOOT_ID": "first-boot"},
        ), patch.object(host, "verify_prelude", return_value={}), patch.object(host, "adb", return_value="second-boot"), \
                patch.object(host.subprocess, "Popen") as spawn, redirect_stderr(io.StringIO()):
            self.assertEqual(host.observe(["./gradlew", "connectedDebugAndroidTest"]), 78)
            spawn.assert_not_called()

    def test_decision_preserves_pass_failure_and_incomplete_evidence(self):
        states = ("pass", "failure", "partial", "missing-trace", "missing-capture", "dump-timeout", "wrong-frame", "wrong-state")
        for state in states:
            with self.subTest(state=state), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                suite = root / "results"
                reports = root / "reports"
                reports.mkdir()
                cases = [({"name": f"test{index}", "classname": "fixture"}, None) for index in range(604)]
                for index, method in enumerate((*host.PREDECESSORS, host.TARGET), 481):
                    failure = None
                    if method == host.TARGET and state not in ("pass", "partial"):
                        failure = host.MATCHED_TIMEOUT
                        if state != "wrong-frame":
                            failure += "\nat " + host.READINESS_FRAME
                    cases[index] = ({"name": method, "classname": host.CLASS}, failure)
                make_suite(suite, cases[:603] if state == "partial" else cases)
                status = int(state != "pass")
                (reports / "command-exit-status.txt").write_text(str(status))
                host.save_json(root / "prelude.json", {})
                host.save_json(root / "trace-validation.json", {"valid": state != "missing-trace"})
                markers = host.Markers()
                for line in synthetic_log(ready=state == "pass"):
                    markers.add(line)
                if state == "wrong-state":
                    markers.readiness_state[2] = "false"
                host.save_json(root / "suite-command.json", {
                    "exit_status": status, "readiness": markers.readiness, "readiness_state": markers.readiness_state,
                    "capture_id": markers.capture_id, "guest_epoch_markers_ns": markers.events,
                })
                if state != "missing-capture":
                    capture = reports / "navigation-motion/window-focus"
                    capture.mkdir(parents=True)
                    for suffix, cmd, payload in (
                        ("window", "window", "WINDOW MANAGER WINDOWS\nmCurrentFocus=Window{fixture}"),
                        ("input", "input", "Input Dispatcher State:\nFocusedWindows: <none>"),
                        ("activities", "activity activities", "ACTIVITY MANAGER ACTIVITIES\nMainActivity"),
                    ):
                        timeout = "\nDUMP TIMEOUT" if state == "dump-timeout" and suffix == "input" else ""
                        (capture / f"matched-local-123-{suffix}.txt").write_text(
                            f"command=dumpsys -t 3 {cmd} start_ms=1 end_ms=2\n{payload}{timeout}"
                        )
                    (capture / "matched-local-123-screen.png").write_bytes(
                        b"\x89PNG\r\n\x1a\n\0\0\0\rIHDRfixture\0\0\0\0IEND\xaeB\x60\x82"
                    )
                if state == "partial":
                    with self.assertRaisesRegex(host.Invalid, "604"):
                        host.evidence_result(root, status, suite, reports)
                elif state in ("wrong-frame", "wrong-state"):
                    with self.assertRaisesRegex(host.Invalid, "signature"):
                        host.evidence_result(root, status, suite, reports)
                else:
                    outcome = host.evidence_result(root, status, suite, reports)
                    self.assertEqual(outcome["outcome"], {
                        "pass": "PASS_NO_REPRODUCTION", "failure": "MATCHING_FAILURE_REVIEW_REQUIRED",
                        "missing-trace": "MATCHING_FAILURE_INSUFFICIENT_EVIDENCE",
                        "missing-capture": "MATCHING_FAILURE_INSUFFICIENT_EVIDENCE",
                        "dump-timeout": "MATCHING_FAILURE_INSUFFICIENT_EVIDENCE",
                    }[state])
                    self.assertFalse(outcome["causal_evidence_confirmed"])


class ApprovalContract(unittest.TestCase):
    def test_approved_run_artifact_receipt_and_trace_are_bound(self):
        manifest = {"source": {"repository": "Noirero/Miyorare", "head": "a" * 40}}
        package = host.receipt_identity(manifest)
        commit = "b" * 40
        trace = b"validated preflight bytes"
        run = {
            "id": 101, "head_sha": commit, "head_branch": host.PREFLIGHT_REF, "path": host.WORKFLOW,
            "event": "push", "run_attempt": 1, "status": "completed", "conclusion": "success",
            "repository": {"full_name": "Noirero/Miyorare"}, "head_repository": {"full_name": "Noirero/Miyorare"},
            "actor": {"login": "Noirero"},
        }
        for fault in (None, "branch", "attempt", "expired", "zip", "receipt", "manifest", "trace", "wrong-run"):
            with self.subTest(fault=fault):
                receipt = {
                    "package": {} if fault == "manifest" else package,
                    "execution_ref": host.PREFLIGHT_REF,
                    "workflow_sha": commit, "run_id": "101", "guest": {"boot_id": "fixture"},
                    "trace": {"valid": True, "sha256": sha256(trace).hexdigest()},
                }
                receipt_raw = json.dumps(receipt).encode()
                buffer = io.BytesIO()
                with ZipFile(buffer, "w") as archive:
                    archive.writestr("preflight-receipt.json", receipt_raw)
                    archive.writestr("winscope.pftrace", trace if fault != "trace" else b"substituted trace")
                zip_bytes = buffer.getvalue()
                approval = {
                    "run_id": 101, "head_sha": commit, "artifact_id": 202,
                    "artifact_sha256": sha256(zip_bytes).hexdigest(),
                    "receipt_sha256": "0" * 64 if fault == "receipt" else sha256(receipt_raw).hexdigest(),
                }
                artifact = {
                    "id": 202, "name": "discovery-evidence-101", "expired": fault == "expired",
                    "digest": "sha256:" + approval["artifact_sha256"],
                    "workflow_run": {"id": 102 if fault == "wrong-run" else 101, "head_sha": commit},
                }
                remote_run = dict(run)
                if fault == "branch":
                    remote_run["head_branch"] = host.DIAGNOSTIC_REF
                if fault == "attempt":
                    remote_run["run_attempt"] = 2
                replies = (json.dumps(remote_run), json.dumps(artifact), zip_bytes + (b"!" if fault == "zip" else b""))
                with patch.object(host, "github_read", side_effect=replies) as read:
                    if fault is None:
                        self.assertEqual(host.verify_approved_preflight(manifest, approval, "fixture"), receipt)
                        self.assertEqual(read.call_args_list[-1].args[0], "/repos/Noirero/Miyorare/actions/artifacts/202/zip")
                    else:
                        with self.assertRaises(host.Invalid):
                            host.verify_approved_preflight(manifest, approval, "fixture")

    def test_redirect_does_not_forward_actions_token_or_downgrade_transport(self):
        source = Request("https://api.github.com/repos/Noirero/Miyorare/actions/artifacts/202/zip")
        source.add_unredirected_header("Authorization", "Bearer fixture")
        redirect = host.HTTPSRedirects()
        storage = redirect.redirect_request(source, None, 302, "", {}, "https://storage.example.test/artifact")
        self.assertFalse(storage.has_header("Authorization"))
        with self.assertRaisesRegex(host.Invalid, "HTTPS"):
            redirect.redirect_request(source, None, 302, "", {}, "http://storage.example.test/artifact")


@unittest.skipUnless(os.environ.get("DISCOVERY_TEST_CANDIDATE"), "exact checkout path not provided")
class ExactSourceContract(unittest.TestCase):
    def setUp(self):
        self.candidate = Path(os.environ["DISCOVERY_TEST_CANDIDATE"]).resolve()
        self.scripts = self.candidate / ".github/scripts"

    def test_candidate_manifest_and_history_selector(self):
        manifest = host.verify_package(self.candidate, host.PACKAGE / "discovery-focused-exception.yml")
        self.assertEqual(len(host.verify_plan(self.candidate, manifest).split(",")), 62)

    def test_disposable_scripts_parse_and_collector_never_retries(self):
        selector, collector = host.derive_scripts(
            (self.scripts / "run-selected-android-runtime.sh").read_text(),
            (self.scripts / "collect-android-runtime-diagnostics.sh").read_text(),
        )
        for script in (selector, collector):
            subprocess.run(["bash", "-n"], input=script, text=True, check=True)
        self.assertEqual(selector.count(" observe \\"), 1)
        self.assertEqual(selector.count('"-Pandroid.testInstrumentationRunnerArguments.class=${RUNTIME_CLASSES}"'), 1)
        self.assertNotIn("am force-stop com.google.android.apps.nexuslauncher", selector)
        self.assertNotIn("runtime-command-attempt-2", collector)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "collector.sh").write_text(collector)
            (root / "adb").write_text("#!/bin/bash\nexit 0\n")
            (root / "adb").chmod(0o755)
            (root / "test-command").write_text(
                "#!/bin/bash\necho one >> calls\nprintf '%s\\n' 'device offline' "
                "'Test run failed to complete. Expected 604 received 505'\nexit 37\n"
            )
            (root / "test-command").chmod(0o755)
            (root / "git").write_text("#!/bin/bash\n[[ \"$*\" == 'rev-parse HEAD' ]] && echo fixture-head\n")
            (root / "git").chmod(0o755)
            result = subprocess.run(
                ["bash", "collector.sh", "./test-command"], cwd=root,
                env={**os.environ, "PATH": f'{root}:{os.environ["PATH"]}'},
                capture_output=True, text=True, timeout=15,
            )
            self.assertEqual(result.returncode, 37, result.stderr)
            self.assertEqual((root / "calls").read_text(), "one\n")
            reports = root / host.REPORTS
            self.assertEqual((reports / "command-exit-status.txt").read_text().strip(), "37")
            self.assertFalse((reports / "runtime-command-attempt-2.txt").exists())


if __name__ == "__main__":
    unittest.main(verbosity=2)
