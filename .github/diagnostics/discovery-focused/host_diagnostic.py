#!/usr/bin/env python3
"""One-shot host package for the exact #1085 Discovery diagnostic."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import signal
import subprocess
import sys
import time
from urllib.error import URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener
from xml.etree import ElementTree as ET
from zipfile import BadZipFile, ZipFile

from trace_evidence import SOURCES, digest, epoch_ns, inspect_trace

PACKAGE = Path(__file__).resolve().parent
PREFLIGHT_REF = "diagnostic/discovery-1085-preflight-v2"
DIAGNOSTIC_REF = "diagnostic/discovery-1085-once-v2"
WORKFLOW = ".github/workflows/discovery-focused-exception.yml"
INSTALL_DIR = ".github/diagnostics/discovery-focused"
CLASS = "org.koitharu.kotatsu.discovery.DiscoveryNavigationRuntimeTest"
EARLY = "gearOpensSettingsOnlyAndPreservesFavouritesSearchBack"
PREDECESSORS = (
    "rapidUserTabSelectionsKeepLastDestinationWithoutExtraBackStack",
    "collapsedFavouritesPreviewRestoresAppBarScrollOnCancel",
    "fullLocalPreviewUsesSameVerticalViewportAsCommittedLocal",
)
TARGET = "matchedPreFeatureLocalTapFrames"
TARGET_WINDOW = (b"org.noirero.miyorare.debug/org.koitharu.kotatsu.main.ui.MainActivity",)
REPORTS = Path("app/build/reports/android-runtime-diagnostics")
RESULTS = Path("app/build/outputs/androidTest-results/connected")
R1 = "ACTUAL FAILURE - KNOWN EXTERNAL PLATFORM LIMITATION (owner-approved R1)"
LOG_ROW = re.compile(r"^\s*(\d+\.\d+)\s+(\d+)\s+\d+\s+[VDIWEFA]\s+(\w+)\s*:\s*(.*)$")
MATCHED_TIMEOUT = "Condition still not satisfied after 10000 ms"
READINESS_FRAME = f"{CLASS}.matchedPreFeatureTapFrames(DiscoveryNavigationRuntimeTest.kt:264)"
READINESS_STATE = re.compile(r"\bfocus=(true|false) resumed=(true|false) attached=(true|false) "
                             r"visible=(true|false) wait_ms=(\d+)\b")
CAPTURE_SUFFIXES = ("window.txt", "input.txt", "activities.txt", "screen.png")
MAX_PREFLIGHT_ARCHIVE = 72 * 1024 * 1024


class Invalid(RuntimeError):
    """Execution cannot substantiate the reviewed contract."""


def require(condition, message):
    if not condition:
        raise Invalid(message)


def command(args, *, cwd=None, data=None, timeout=20):
    result = subprocess.run(args, cwd=cwd, input=data, capture_output=True, text=True, timeout=timeout)
    if result.returncode:
        raise Invalid(f"{args[0]} {args[1]} failed ({result.returncode}): {result.stderr.strip()[:350]}")
    return result.stdout.strip()


def save_json(path, value):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(value, indent=2, sort_keys=True) + "\n")
    temporary.replace(path)


def load_json(path):
    return json.loads(path.read_text())


def git(repo, *args):
    return command(["git", *args], cwd=repo)


def replace_once(text, old, new):
    require(text.count(old) == 1, "Pinned shell-script review anchor changed")
    return text.replace(old, new, 1)


def derive_scripts(selector, collector):
    """Copies outside the checkout. The mandatory scripts remain byte-identical."""
    recovery_start = 'if [[ "$launcher_anr" == true ]]; then\n'
    recovery_end = "\n# Run the original T01 separately"
    prefix, tail = selector.split(recovery_start, 1)
    _, suffix = tail.split(recovery_end, 1)
    selector = (
        prefix + recovery_start
        + '  echo "Launcher ANR differs from historical prelude; stopping before suite." >&2\n'
        + '  exit 78\n'
        + 'fi\n'
        + 'if [[ "$focus_lines" != *"com.google.android.apps.nexuslauncher"* ]]; then\n'
        + '  echo "Historical prelude requires launcher focus; stopping before suite." >&2\n'
        + '  exit 78\n'
        + 'fi\n'
        + recovery_end + suffix
    )
    selector = replace_once(
        selector,
        '  bash .github/scripts/collect-android-runtime-diagnostics.sh \\\n    ./gradlew connectedDebugAndroidTest',
        '  bash "$DISCOVERY_COLLECTOR" \\\n'
        '    python3 "$DISCOVERY_DRIVER" observe \\\n'
        '    ./gradlew connectedDebugAndroidTest',
    )
    attempt = collector.index("# A real assertion must remain red.")
    collector = collector[:attempt] + 'exit "$runtime_exit_status"\n'
    collector = replace_once(collector, "adb logcat -b all -v threadtime", "adb logcat -b all -v threadtime -v epoch -v usec")
    collector = replace_once(collector, "timeout 10s sudo -n dmesg", "timeout 10s dmesg")
    for unused in ("stop_runtime_logcat", "is_incomplete_offline_run", "wait_for_android_device"):
        collector, matches = re.subn(rf"(?m)^{unused}\(\) \{{\n.*?^\}}\n\n", "", collector, flags=re.S)
        require(matches == 1, f"Missing or duplicate collector helper: {unused}")
    return selector, collector


def verify_package(repo, workflow):
    manifest = load_json(PACKAGE / "MANIFEST.json")
    for relative, expected in manifest["files"].items():
        path = workflow if relative == WORKFLOW else PACKAGE / relative
        require(digest(path) == expected, f"Package digest mismatch: {relative}")
    for relative, expected in manifest["source_blobs"].items():
        raw = (repo / relative).read_bytes()
        blob = hashlib.sha1(f"blob {len(raw)}\0".encode() + raw).hexdigest()
        require(blob == expected, f"Exact source blob changed: {relative}")
    identity = manifest["source"]
    require(git(repo, "rev-parse", "HEAD") == identity["head"], "Candidate HEAD changed")
    require(git(repo, "rev-parse", "HEAD^") == identity["base"], "Candidate parent changed")
    require(not git(repo, "status", "--porcelain", "--untracked-files=no"), "Tracked checkout is dirty")
    return manifest


def verify_execution(repo, workflow):
    manifest = verify_package(repo, workflow)
    identity = manifest["source"]
    branch = os.environ["GITHUB_REF_NAME"]
    require(branch in (PREFLIGHT_REF, DIAGNOSTIC_REF), "Unexpected execution ref")
    require(os.environ["GITHUB_REPOSITORY"] == identity["repository"], "Unexpected repository")
    require(os.environ["GITHUB_EVENT_NAME"] == "push" and os.environ["GITHUB_RUN_ATTEMPT"] == "1",
            "Expected the initial authorized push run")
    event = load_json(Path(os.environ["GITHUB_EVENT_PATH"]))
    expected_ref = "refs/heads/" + branch
    require(event.get("created") is True and event.get("deleted") is False and event.get("ref") == expected_ref,
            "Expected creation of the reviewed execution ref")
    staging = workflow.parents[2]
    require(git(staging, "rev-parse", "HEAD") == os.environ["GITHUB_SHA"] == event.get("after"),
            "Execution workflow checkout is not the event commit")
    require(git(staging, "rev-parse", "HEAD^") == identity["head"], "Execution commit must be a child of the candidate")
    require(len(git(staging, "rev-list", "--parents", "-n", "1", "HEAD").split()) == 2,
            "Execution commit must have exactly one parent")
    paths = set(git(staging, "diff", "--name-only", "HEAD^", "HEAD").splitlines())
    required = {WORKFLOW, *(f"{INSTALL_DIR}/{name}" for name in manifest["files"] if name != WORKFLOW)}
    required.add(f"{INSTALL_DIR}/MANIFEST.json")
    permitted = required | {f"{INSTALL_DIR}/debug-access.json"}
    if branch == DIAGNOSTIC_REF:
        required.add(f"{INSTALL_DIR}/preflight-approval.json")
        permitted |= required
    require(required <= paths <= permitted, "Unexpected files in execution commit")
    return manifest


def verify_live_refs(repo, manifest):
    source = manifest["source"]
    expected = {"refs/heads/main": source["main"], "refs/heads/Amain2": source["base"], "refs/pull/1085/head": source["head"]}
    remote = f'https://github.com/{source["repository"]}.git'
    rows = git(repo, "-c", "credential.helper=", "ls-remote", "--exit-code", remote, *expected)
    actual = {ref: sha for sha, ref in (row.split() for row in rows.splitlines())}
    require(actual == expected, "Live main, Amain2 or #1085 drift. Stop and review.")


def verify_plan(repo, manifest):
    changed = git(repo, "diff", "--name-only", manifest["source"]["base"], "HEAD") + "\n"
    output = command(["bash", ".github/scripts/select-pr-runtime-tests.sh", "--full"], cwd=repo, data=changed)
    plan = dict(line.split("=", 1) for line in output.splitlines())
    classes = plan.get("classes", "")
    context = manifest["historical_execution"]
    require(plan.get("run_runtime_isolation") == plan.get("run_migration_persistence") == "true",
            "Historical isolation and migration flags must both be true")
    require(len(classes.split(",")) == context["selector_class_count"], "Unexpected selector class count")
    require(hashlib.sha256(classes.encode()).hexdigest() == context["selector_classes_sha256"],
            "Selector order or membership differs from the historical job")
    return classes


def adb(*args, timeout=15):
    return command(["adb", "-s", "emulator-5554", *args], timeout=timeout)


def verify_emulator_flags():
    flags = (
        ("-avd", "test"), ("-port", "5554"), ("-no-snapshot",), ("-no-window",),
        ("-gpu", "swiftshader_indirect"), ("-noaudio",), ("-no-boot-anim",),
        ("-camera-back", "none"), ("-accel", "on"),
    )
    for entry in Path("/proc").glob("[0-9]*/cmdline"):
        try:
            argv = entry.read_bytes().decode(errors="replace").strip("\0").split("\0")
        except OSError:
            continue
        if not Path(argv[0]).name.startswith("qemu-system-x86_64"):
            continue
        if all(any(tuple(argv[i:i + len(flag)]) == flag for i in range(len(argv))) for flag in flags):
            return [shlex.join(flag) for flag in flags]
    raise Invalid("Expected emulator launch flags were not observed")


def guest_identity():
    devices = command(["adb", "devices"]).splitlines()[1:]
    require([line.split() for line in devices if line.strip()] == [["emulator-5554", "device"]],
            "Exactly one online emulator-5554 is required")
    sdk = Path(os.environ["ANDROID_HOME"])
    version = command([str(sdk / "emulator/emulator"), "-version"])
    require("37.3.10.0 (build_id 16970787)" in version, "Historical emulator binary unavailable")
    image = (sdk / "system-images/android-35/google_apis/x86_64/source.properties").read_text()
    image_properties = dict(line.strip().split("=", 1) for line in image.splitlines() if "=" in line)
    avd = Path(os.environ["ANDROID_AVD_HOME"]) / "test.avd/config.ini"
    avd_properties = dict(line.strip().split("=", 1) for line in avd.read_text().splitlines() if "=" in line)
    require(avd_properties.get("hw.device.name") == "pixel_2", "Unexpected AVD profile")
    require(avd_properties.get("image.sysdir.1", "").rstrip("/").endswith("system-images/android-35/google_apis/x86_64"),
            "Unexpected AVD image path")
    keys = ("ro.build.version.sdk", "ro.product.cpu.abi", "ro.build.type", "ro.debuggable", "ro.build.fingerprint")
    api, abi, build_type, debuggable, fingerprint = [adb("shell", "getprop", key) for key in keys]
    require((api, abi, debuggable) == ("35", "x86_64", "1") and build_type in ("userdebug", "eng"),
            "Expected an Android 15 x86_64 guest with official debug access")
    require(fingerprint and image_properties.get("Pkg.Revision"), "Unknown fingerprint or image package revision")
    require(adb("shell", "getenforce") == "Enforcing", "SELinux is not enforcing")
    animations = [adb("shell", "settings", "get", "global", name)
                  for name in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")]
    require(all(re.fullmatch(r"0(?:\.0+)?", value) for value in animations), "Animations are not disabled")
    return {
        "api": api, "abi": abi, "build_type": build_type, "fingerprint": fingerprint,
        "emulator_build": "37.3.10.0/16970787", "image_revision": image_properties["Pkg.Revision"],
        "profile": "pixel_2", "selinux": "Enforcing", "animation_scales": animations,
        "emulator_flags": verify_emulator_flags(),
        "image_os": os.environ.get("ImageOS", ""),
        "boot_id": adb("shell", "cat", "/proc/sys/kernel/random/boot_id"),
    }


def query_capability(identity, evidence, branch, manifest):
    uid = adb("shell", "id", "-u")
    if uid != "0":
        approval = PACKAGE / "debug-access.json"
        require(approval.is_file() and load_json(approval) == {
            "allow_android_debug_adb_root": True, "execution_ref": branch, "candidate": manifest["source"]["head"],
        }, "AOSP Winscope debug access requires separate owner approval for this ref")
        (evidence / "adb-root.txt").write_text(adb("root") + "\n")
        adb("wait-for-device", timeout=25)
        require(guest_identity() == identity, "Guest identity changed across debug ADB reconnect")
        require(adb("shell", "id", "-u") == "0", "Official Android debug ADB access refused")
    perfetto = adb("shell", "perfetto", "--version")
    query = adb("shell", "perfetto", "--query")
    (evidence / "perfetto-query.txt").write_text(query + "\n")
    require(all(re.search(rf"(?<![\w.]){re.escape(name)}(?![\w.])", query) for name in SOURCES),
            "One or more required Perfetto producers are unavailable")
    return {**identity, "perfetto": perfetto, "adb_shell_uid": 0}


def trace_start(evidence, duration_ms):
    config = (PACKAGE / "discovery.pbtxt").read_text()
    config = replace_once(config, "duration_ms: 180000", f"duration_ms: {duration_ms}")
    quarantine = evidence / "quarantine"
    quarantine.mkdir()
    with (quarantine / "winscope.partial").open("xb") as output, (quarantine / "perfetto-stderr.txt").open("x") as errors:
        process = subprocess.Popen(
            ["adb", "-s", "emulator-5554", "shell", "-T", "perfetto", "--txt", "-c", "-", "-o", "-"],
            stdin=subprocess.PIPE, stdout=output, stderr=errors,
        )
    try:
        with process.stdin:
            process.stdin.write(config.encode())
    except OSError:
        trace_cleanup(process)
        raise
    return process


def trace_cleanup(process):
    if process is not None and process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def trace_finish(evidence, process, deadline):
    try:
        status = process.wait(timeout=max(0, deadline - time.monotonic()))
        require(status == 0, f"Trace stream failed ({status})")
        partial = evidence / "quarantine/winscope.partial"
        require(partial.stat().st_size > 0, "Trace stream returned no bytes")
        return partial
    finally:
        trace_cleanup(process)


def validate_trace(evidence, partial, start, end, target, duration_ms, *, target_interval=None):
    verdict = inspect_trace(partial, start, end, target, duration_ms, target_interval=target_interval)
    if verdict["valid"]:
        partial.replace(evidence / "winscope.pftrace")
    return verdict


def receipt_identity(manifest):
    return {"source": manifest["source"], "package_manifest_sha256": digest(PACKAGE / "MANIFEST.json")}


class HTTPSRedirects(HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, msg, headers, url):
        require(urlsplit(url).scheme == "https", "Preflight artifact redirect is not HTTPS")
        return super().redirect_request(request, fp, code, msg, headers, url)


def github_read(path, token, *, limit=1024 * 1024):
    request = Request(f"https://api.github.com{path}", headers={"Accept": "application/vnd.github+json"})
    # The archive endpoint redirects to object storage. Do not forward the job token.
    request.add_unredirected_header("Authorization", f"Bearer {token}")
    try:
        with build_opener(HTTPSRedirects()).open(request, timeout=30) as response:
            payload = response.read(limit + 1)
    except (OSError, URLError, ValueError) as exc:
        raise Invalid(f"Could not read approved preflight evidence from GitHub ({type(exc).__name__})") from None
    require(len(payload) <= limit, "Preflight evidence exceeds the download limit")
    return payload


def verify_approved_preflight(manifest, approval, token):
    for key in ("run_id", "artifact_id"):
        require(type(approval[key]) is int and approval[key] > 0, f"Invalid approved {key}")
    for key, width in (("head_sha", 40), ("artifact_sha256", 64), ("receipt_sha256", 64)):
        require(re.fullmatch(f"[0-9a-f]{{{width}}}", approval[key]), f"Invalid approved {key}")
    require(bool(token), "Read-only Actions token unavailable")
    repo = manifest["source"]["repository"]
    prefix = f"/repos/{repo}/actions"
    run_id, artifact_id = approval["run_id"], approval["artifact_id"]
    run = json.loads(github_read(f"{prefix}/runs/{run_id}", token))
    expected_run = {
        "id": run_id, "head_sha": approval["head_sha"], "head_branch": PREFLIGHT_REF, "path": WORKFLOW,
        "event": "push", "run_attempt": 1, "status": "completed", "conclusion": "success",
    }
    require(all(run.get(key) == value for key, value in expected_run.items())
            and run["repository"]["full_name"] == run["head_repository"]["full_name"] == repo
            and run["actor"]["login"] == repo.split("/", 1)[0],
            "GitHub run does not match the approved successful preflight")
    artifact = json.loads(github_read(f"{prefix}/artifacts/{artifact_id}", token))
    require(artifact["id"] == artifact_id and artifact["name"] == f"discovery-evidence-{run_id}"
            and artifact["expired"] is False and artifact["workflow_run"]["id"] == run_id
            and artifact["workflow_run"]["head_sha"] == approval["head_sha"]
            and artifact["digest"] == f'sha256:{approval["artifact_sha256"]}',
            "GitHub artifact does not match the approved preflight digest and run")
    data = github_read(f"{prefix}/artifacts/{artifact_id}/zip", token, limit=MAX_PREFLIGHT_ARCHIVE)
    require(hashlib.sha256(data).hexdigest() == approval["artifact_sha256"], "Downloaded preflight artifact digest mismatch")
    try:
        with ZipFile(io.BytesIO(data)) as archive:
            for name, limit in (("preflight-receipt.json", 1024 * 1024), ("winscope.pftrace", MAX_PREFLIGHT_ARCHIVE)):
                require(archive.namelist().count(name) == 1, f"Missing or ambiguous preflight member: {name}")
                member = archive.getinfo(name)
                require(0 < member.file_size <= limit and not member.flag_bits & 1,
                        f"Oversized, empty or encrypted preflight member: {name}")
            raw = archive.read("preflight-receipt.json")
            require(hashlib.sha256(raw).hexdigest() == approval["receipt_sha256"], "Preflight receipt digest mismatch")
            receipt = json.loads(raw)
            with archive.open("winscope.pftrace") as trace:
                trace_digest = hashlib.file_digest(trace, "sha256").hexdigest()
    except BadZipFile:
        raise Invalid("Unreadable approved preflight ZIP") from None
    require(receipt["package"] == receipt_identity(manifest) and receipt["execution_ref"] == PREFLIGHT_REF
            and receipt["run_id"] == str(run_id) and receipt["workflow_sha"] == approval["head_sha"]
            and receipt["trace"]["valid"] is True and receipt["trace"]["sha256"] == trace_digest,
            "Preflight receipt does not bind the approved run, candidate, manifest and trace")
    return receipt


def verified_preflight(evidence):
    proof = load_json(evidence / "preflight-verified.json")
    require(proof["diagnostic_sha"] == os.environ["GITHUB_SHA"], "Preflight proof belongs to another diagnostic commit")
    return proof["receipt"]


def preflight(evidence, guest, manifest):
    process = trace_start(evidence, 12_000)
    deadline = time.monotonic() + 25
    try:
        time.sleep(2)
        adb("shell", "log", "-p", "i", "-t", "DiscoveryDiagnostic", "preflight_begin")
        adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS", timeout=8)
        time.sleep(2)
        adb("shell", "am", "force-stop", "com.android.settings")
        time.sleep(1)
        adb("shell", "log", "-p", "i", "-t", "DiscoveryDiagnostic", "preflight_end")
        path = trace_finish(evidence, process, deadline)
        rows = adb("logcat", "-d", "-b", "main", "-v", "threadtime", "-v", "epoch", "-v", "usec",
                   "-s", "DiscoveryDiagnostic:I", "*:S")
        hits = [LOG_ROW.fullmatch(line) for line in rows.splitlines()]
        markers = [(row[4], epoch_ns(row[1])) for row in hits if row and row[3] == "DiscoveryDiagnostic"]
        require([tag for tag, _ in markers] == ["preflight_begin", "preflight_end"],
                "Guest preflight logcat clock markers missing or ambiguous")
        (evidence / "preflight-markers.log").write_text(rows + "\n")
        verdict = validate_trace(evidence, path, markers[0][1], markers[1][1], (b"com.android.settings",), 12_000)
    finally:
        trace_cleanup(process)
    save_json(evidence / "trace-validation.json", verdict)
    require(verdict["valid"], "Short trace failed the AOSP packet, clock or metadata contract")
    save_json(evidence / "preflight-receipt.json", {
        "package": receipt_identity(manifest), "execution_ref": PREFLIGHT_REF,
        "workflow_sha": os.environ["GITHUB_SHA"], "run_id": os.environ["GITHUB_RUN_ID"],
        "guest": guest, "trace": verdict,
    })


class Markers:
    def __init__(self):
        self.events = {}
        self.raw = []
        self.pid = None
        self.readiness = None
        self.readiness_state = None
        self.capture_id = None
        self.invalid = False

    def add(self, line):
        row = LOG_ROW.fullmatch(line.rstrip())
        if not row:
            return False
        timestamp, pid, tag, msg = row.groups()
        time_ns = epoch_ns(timestamp)
        if tag == "TestRunner" and msg.startswith("started: ") and msg.endswith(f"({CLASS})"):
            method = msg.split("(", 1)[0].removeprefix("started: ")
            if method == EARLY and self.pid is None:
                self.pid = pid
                self.events[EARLY] = time_ns
                self.raw.append(line)
                return True
            if method in (EARLY, *PREDECESSORS, TARGET):
                if self.pid != pid or method in self.events:
                    self.invalid = True
                self.events[method] = time_ns
                self.raw.append(line)
        if (TARGET in self.events and "readiness" not in self.events and tag == "ActivityTaskManager"
                and re.match(r"START u0 \{[^}]*\bcmp=" + re.escape(TARGET_WINDOW[0].decode()) + r"[\s}]", msg)
                and msg.endswith("result code=0")):
            if "launch" in self.events:
                self.invalid = True
            self.events["launch"] = time_ns
            self.raw.append(line)
        if self.pid is None or pid != self.pid or TARGET not in self.events:
            return False
        if tag == "MiyorareNavMatched" and "scenario=matched_pre_feature_local_tap" in msg:
            ready = re.search(r"\binput_ready=(true|false)\b", msg)
            if ready:
                if "readiness" in self.events:
                    self.invalid = True
                self.events["readiness"] = time_ns
                self.readiness = ready.group(1)
                state = READINESS_STATE.search(msg)
                if state:
                    self.readiness_state = list(state.groups())
                self.raw.append(line)
        if tag == "DiscoveryFocusDiag" and ("route=local " in msg or "capture=matched-local-" in msg):
            self.raw.append(line)
            if msg.startswith("route=local readiness_initial_focus="):
                if "launched" in self.events:
                    self.invalid = True
                self.events["launched"] = time_ns
            capture = re.fullmatch(r"capture=(matched-local-\d+) (start|complete) uptime_ms=\d+", msg)
            if capture:
                capture_id, phase = capture.groups()
                marker = f"capture_{phase}"
                if (marker in self.events or self.readiness != "false"
                        or (phase == "complete" and self.capture_id != capture_id)):
                    self.invalid = True
                if phase == "start":
                    self.capture_id = capture_id
                self.events[marker] = time_ns
        if tag == "TestRunner" and msg == f"finished: {TARGET}({CLASS})":
            if "finished" in self.events:
                self.invalid = True
            self.events["finished"] = time_ns
            self.raw.append(line)
        return False

    def interval(self):
        order = [EARLY, *PREDECESSORS, TARGET, "launch", "launched", "readiness", "finished"]
        if self.invalid or not all(key in self.events for key in order):
            raise Invalid("Missing, duplicate or cross-process Discovery launch/readiness markers")
        times = [self.events[key] for key in order]
        require(all(left < right for left, right in zip(times, times[1:])), "Discovery marker order changed")
        end = self.events["readiness"]
        if self.readiness == "false":
            start, complete = (self.events.get(key, 0) for key in ("capture_start", "capture_complete"))
            require(end <= start < complete <= self.events["finished"],
                    "Missing or invalid target capture start/complete markers")
            end = complete
        return self.events[PREDECESSORS[0]], end


def exit_code(status):
    return 128 - status if status < 0 else status


def observe(argv):
    evidence = Path(os.environ["DISCOVERY_EVIDENCE"])
    require(len(argv) >= 2 and argv[:2] == ["./gradlew", "connectedDebugAndroidTest"], "Unexpected observer payload")
    try:
        save_json(evidence / "prelude.json", verify_prelude(REPORTS))
        require(adb("shell", "cat", "/proc/sys/kernel/random/boot_id") == os.environ["DISCOVERY_BOOT_ID"],
                "Guest rebooted between capability verification and the main suite")
    except (Invalid, OSError, KeyError, ValueError, ET.ParseError, subprocess.TimeoutExpired) as exc:
        save_json(evidence / "stop.json", {"outcome": "INVALID_OR_INCOMPLETE", "reason": str(exc)})
        print(f"Historical prelude check failed: {exc}", file=sys.stderr)
        return 78
    with (evidence / "suite-attempt.txt").open("x") as attempt:
        attempt.write(shlex.join(argv) + "\n")
    markers = Markers()
    trace = None
    deadline = None
    error = None
    offset = 0
    log = REPORTS / "device-logcat.txt"
    command_process = subprocess.Popen(argv)
    try:
        while True:
            try:
                if log.is_file():
                    with log.open(encoding="utf-8", errors="replace") as lines:
                        lines.seek(offset)
                        while line := lines.readline():
                            if not line.endswith("\n"):
                                break
                            offset = lines.tell()
                            if markers.add(line):
                                trace = trace_start(evidence, 180_000)
                                deadline = time.monotonic() + 195
            except (Invalid, OSError, ValueError) as exc:
                error = str(exc)
                # Retain the original test command and result if the sidecar fails.
                break
            if command_process.poll() is not None:
                break
            time.sleep(0.15)
        status = exit_code(command_process.wait())
        try:
            require(error is None, error)
            start, end = markers.interval()
            require(trace is not None and deadline is not None, "Trace did not start")
            path = trace_finish(evidence, trace, deadline)
            verdict = validate_trace(
                evidence, path, start, end, TARGET_WINDOW, 180_000,
                target_interval=(markers.events["launch"], markers.events["readiness"]),
            )
        except (Invalid, OSError, ValueError, KeyError, TypeError, subprocess.TimeoutExpired) as exc:
            verdict = {"valid": False, "problems": [str(exc)]}
        (evidence / "markers.log").write_text("".join(markers.raw))
        save_json(evidence / "trace-validation.json", verdict)
        save_json(evidence / "suite-command.json", {
            "exit_status": status, "readiness": markers.readiness, "capture_id": markers.capture_id,
            "readiness_state": markers.readiness_state,
            "guest_epoch_markers_ns": markers.events,
        })
        return status
    except (Invalid, OSError) as exc:
        print(f"Observation write failed: {exc}", file=sys.stderr)
        return exit_code(command_process.wait())
    finally:
        trace_cleanup(trace)
        if command_process.poll() is None:
            command_process.terminate()
            try:
                command_process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                command_process.kill()
                command_process.wait()


def suite_result(directory, expected):
    paths = sorted(directory.glob("**/TEST-*_app-.xml"))
    require(len(paths) == 1, f"Expected one JUnit app XML in {directory}")
    suite = ET.parse(paths[0]).getroot()
    cases = list(suite.iter("testcase"))
    require(int(suite.get("tests", "0")) == len(cases) == expected, f"Expected {expected} finished test cases")
    require(not any(case.find("skipped") is not None for case in cases), "Unexpected skipped tests")
    return paths[0], cases


def verify_prelude(reports):
    r1 = reports / "exhentai-external-race"
    isolation_xml, isolation_cases = suite_result(r1 / "preflight-xml", 61)
    require(not any(case.find("failure") is not None or case.find("error") is not None for case in isolation_cases),
            "Runtime isolation prelude is not equivalent")
    require((r1 / "outcome.txt").read_text().strip() == R1, "Historical exact ExHentai R1 outcome changed")
    r1_xml, r1_cases = suite_result(r1 / "xml", 1)
    require(r1_cases[0].get("name") == "confirmedDeleteRejectsReplacementAtRemovalBoundary"
            and r1_cases[0].get("classname") == "org.koitharu.kotatsu.local.domain.ExhentaiExternalRemovalRaceDiagnosticTest"
            and r1_cases[0].find("failure") is not None,
            "Exhentai prelude did not run historical method")
    migration = {}
    for label in ("batch", "annotation", "prepare", "reopen"):
        output = reports.parent / "migration-process" / f"{label}-output.txt"
        require(re.search(r"(?m)^OK \(1 test\)\s*$", output.read_text()), f"Migration prelude missing: {label}")
        migration[label] = digest(output)
    return {"isolation": {"tests": 61, "sha256": digest(isolation_xml)}, "migration_sha256": migration,
            "r1": {"tests": 1, "outcome": R1, "sha256": digest(r1_xml)}}


def validated_capture(reports, command_result):
    capture_id = command_result.get("capture_id")
    markers = command_result["guest_epoch_markers_ns"]
    if (not capture_id or not re.fullmatch(r"matched-local-\d+", capture_id)
            or not 0 < markers.get("readiness", 0) <= markers.get("capture_start", 0)
            < markers.get("capture_complete", 0) <= markers.get("finished", 0)):
        return []
    folder = reports / "navigation-motion/window-focus"
    files = [folder / f"{capture_id}-{suffix}" for suffix in CAPTURE_SUFFIXES]
    checks = (
        ("window", "WINDOW MANAGER WINDOWS", "mCurrentFocus="),
        ("input", "Input Dispatcher State:", "FocusedWindows:"),
        ("activity activities", "ACTIVITY MANAGER ACTIVITIES", "MainActivity"),
    )
    for path, (command_name, heading, marker) in zip(files[:3], checks, strict=True):
        try:
            header, _, payload = path.read_text().partition("\n")
        except (OSError, UnicodeError):
            return []
        if (not re.fullmatch(rf"command=dumpsys -t 3 {command_name} start_ms=\d+ end_ms=\d+", header)
                or heading not in payload or marker not in payload or "DUMP TIMEOUT" in payload.upper()):
            return []
    try:
        png = files[3].read_bytes()
    except OSError:
        return []
    if not png.startswith(b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR") or not png.endswith(b"\x00\x00\x00\x00IEND\xaeB\x60\x82"):
        return []
    return files


def evidence_result(evidence, original_status, main_suite=RESULTS, reports=REPORTS):
    suite_xml, cases = suite_result(main_suite, 604)
    failures = [case for case in cases if case.find("failure") is not None or case.find("error") is not None]
    actual_order = [case.get("name") for case in cases[481:485] if case.get("classname") == CLASS]
    require(actual_order == [*PREDECESSORS, TARGET], "Historical JUnit method order changed")
    shutil.copyfile(suite_xml, evidence / "suite-604.xml")
    require((evidence / "prelude.json").is_file(), "Historical prelude evidence is missing")
    command_result = load_json(evidence / "suite-command.json")
    require(command_result["exit_status"] == original_status, "Full-suite exit was altered by its wrapper")
    require(int((reports / "command-exit-status.txt").read_text()) == original_status,
            "Collector exit-status evidence does not match")
    require(not (reports / "runtime-command-attempt-2.txt").exists(), "Unexpected second full-suite invocation")
    verdict = load_json(evidence / "trace-validation.json")
    details = {"original_exit_status": original_status, "trace_valid": verdict["valid"], "causal_evidence_confirmed": False}
    if not failures and original_status == 0 and command_result["readiness"] == "true":
        return {**details, "outcome": "PASS_NO_REPRODUCTION" if verdict["valid"] else "INVALID_OR_INCOMPLETE"}
    require(len(failures) == 1 and failures[0].get("classname") == CLASS and failures[0].get("name") == TARGET
            and original_status != 0 and command_result["readiness"] == "false", "Different failure or inconsistent exit")
    failure = failures[0].find("failure")
    error_text = "" if failure is None else failure.get("message", "") + "\n" + (failure.text or "")
    state = command_result["readiness_state"]
    require(MATCHED_TIMEOUT in error_text and READINESS_FRAME in error_text and state
            and state[:4] == ["false", "true", "true", "true"] and int(state[4]) >= 10_000,
            "Local readiness timeout frame or focus/lifecycle signature differs")
    capture = validated_capture(reports, command_result)
    for path in capture:
        shutil.copyfile(path, evidence / path.name)
    return {
        **details, "pre_teardown_capture_complete": bool(capture),
        "outcome": "MATCHING_FAILURE_REVIEW_REQUIRED" if verdict["valid"] and capture
        else "MATCHING_FAILURE_INSUFFICIENT_EVIDENCE",
    }


def diagnose(repo, evidence, guest, manifest):
    approved = verified_preflight(evidence)["guest"]
    comparable = {key for key in guest if key != "boot_id"}
    require(guest["boot_id"] != approved["boot_id"] and all(guest[key] == approved.get(key) for key in comparable),
            "Diagnostic guest is not a fresh boot matching the reviewed preflight")
    classes = verify_plan(repo, manifest)
    require(not REPORTS.exists() and not RESULTS.exists(), "Android runtime evidence predates this one-shot invocation")
    harness = repo / ".github/scripts"
    selector, collector = derive_scripts(
        (harness / "run-selected-android-runtime.sh").read_text(),
        (harness / "collect-android-runtime-diagnostics.sh").read_text(),
    )
    (evidence / "selector.sh").write_text(selector)
    (evidence / "collector.sh").write_text(collector)
    environment = {
        **os.environ, "RUNTIME_CLASSES": classes, "RUN_RUNTIME_ISOLATION": "true", "RUN_MIGRATION_PERSISTENCE": "true",
        "ANDROID_SERIAL": "emulator-5554", "DISCOVERY_COLLECTOR": str(evidence / "collector.sh"),
        "DISCOVERY_DRIVER": str(Path(__file__).resolve()), "DISCOVERY_EVIDENCE": str(evidence),
        "DISCOVERY_BOOT_ID": guest["boot_id"],
    }
    status = exit_code(subprocess.run(["bash", str(evidence / "selector.sh")], env=environment).returncode)
    try:
        outcome = evidence_result(evidence, status)
    except (Invalid, OSError, KeyError, TypeError, ValueError, ET.ParseError) as exc:
        outcome = {"outcome": "INVALID_OR_INCOMPLETE", "original_exit_status": status, "reason": str(exc)}
    try:
        save_json(evidence / "outcome.json", outcome)
    except OSError as exc:
        print(f"Could not write outcome: {exc}", file=sys.stderr)
    return status


def main():
    if len(sys.argv) >= 3 and sys.argv[1] == "observe":
        return observe(sys.argv[2:])
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage", choices=("prepare", "verify-preflight", "android"))
    parser.add_argument("--workflow", type=Path, required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    args = parser.parse_args()
    token = os.environ.pop("DISCOVERY_ACTIONS_TOKEN", "")
    repository = Path.cwd()
    evidence = args.evidence.resolve()
    try:
        if args.stage == "prepare":
            evidence.mkdir(parents=True)
        manifest = verify_execution(repository, args.workflow.resolve())
        branch = os.environ["GITHUB_REF_NAME"]
        if args.stage == "prepare":
            verify_live_refs(repository, manifest)
            verify_plan(repository, manifest)
            save_json(evidence / "execution.json", {
                **receipt_identity(manifest), "ref": branch, "workflow_sha": os.environ["GITHUB_SHA"],
                "workflow_run": os.environ["GITHUB_RUN_ID"], "plan": manifest["historical_execution"],
                "host_image_version": os.environ.get("ImageVersion"),
            })
        elif args.stage == "verify-preflight":
            require(branch == DIAGNOSTIC_REF, "Preflight artifact verification belongs to the diagnostic ref")
            approval = load_json(PACKAGE / "preflight-approval.json")
            receipt = verify_approved_preflight(manifest, approval, token)
            save_json(evidence / "preflight-verified.json", {
                "diagnostic_sha": os.environ["GITHUB_SHA"], "approval": approval, "receipt": receipt,
            })
        else:
            with (evidence / "android-attempt.txt").open("x") as marker:
                marker.write(os.environ["GITHUB_RUN_ID"] + "\n")
            require(load_json(evidence / "execution.json")["workflow_sha"] == os.environ["GITHUB_SHA"],
                    "Preparation evidence does not match execution")
            identity = guest_identity()
            if branch == DIAGNOSTIC_REF:
                approved = verified_preflight(evidence)["guest"]
                require(all(identity[key] == approved.get(key) for key in identity if key != "boot_id"),
                        "Guest identity differs from preflight before ADB debug access")
            guest = query_capability(identity, evidence, branch, manifest)
            save_json(evidence / "guest.json", guest)
            if branch == DIAGNOSTIC_REF:
                return diagnose(repository, evidence, guest, manifest)
            preflight(evidence, guest, manifest)
        return 0
    except (Invalid, OSError, KeyError, TypeError, ValueError, subprocess.TimeoutExpired) as exc:
        print(f"Discovery diagnostic stopped: {exc}", file=sys.stderr)
        if evidence.is_dir():
            save_json(evidence / "stop.json", {"outcome": "INVALID_OR_INCOMPLETE", "reason": str(exc)})
        return 78


if __name__ == "__main__":
    # CI cancellation follows the same cleanup path as an interactive interrupt.
    signal.signal(signal.SIGTERM, lambda *_: signal.raise_signal(signal.SIGINT))
    sys.exit(main())
