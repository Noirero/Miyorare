#!/usr/bin/env python3
"""Bounded, passive Linux host evidence. Never controls the emulator or test result."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import select
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import time
import unittest
from datetime import datetime, timezone

INTERVAL = 2
MAX_SECONDS = 90 * 60
MAX_BYTES = 20 * 1024 * 1024
EXIT = 0x80000000
NL = struct.Struct("=IHHII")
CN = struct.Struct("=IIIIHH")
EVENT = struct.Struct("=IIQ")
EXIT_DATA = struct.Struct("=iiIIii")
MEMORY_FILES = ("memory.current", "memory.max", "memory.high", "memory.peak",
                "memory.events", "memory.events.local", "memory.pressure",
                "memory.swap.current")


def stamp():
    return {"utc": datetime.now(timezone.utc).isoformat(), "monotonic_ns": time.monotonic_ns()}


def write_json(path, value):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(value, sort_keys=True) + "\n")
    tmp.replace(path)


def stat_fields(text):
    # comm may contain spaces or parentheses; field 3 follows its final ')'.
    f = text[text.rindex(")") + 2:].split()
    return {"state": f[0], "ppid": int(f[1]), "threads": int(f[17]),
            "start_ticks": int(f[19]), "rss_bytes": int(f[21]) * os.sysconf("SC_PAGE_SIZE")}


def proc_stat(pid):
    try:
        return stat_fields(Path(f"/proc/{pid}/stat").read_text())
    except (OSError, ValueError, IndexError):
        return None


def same_process(expected, current):
    return current is not None and current["start_ticks"] == expected["start_ticks"]


def event_matches(event, identity, current, gone_at):
    # A leader event is not proof of group exit or of the sender of a signal.
    return (identity is not None
            and event["pid"] == event["tgid"] == identity["pid"]
            and event["kernel_monotonic_ns"] >= identity["observed_ns"]
            and (gone_at is None or event["kernel_monotonic_ns"] <= gone_at)
            and (current is None or same_process(identity, current)))


def qemu_candidates():
    sdk = os.environ.get("ANDROID_HOME")
    if not sdk:
        return []
    emulator_root = (Path(sdk) / "emulator").resolve()
    result = []
    for entry in Path("/proc").iterdir():
        if not entry.name.isdecimal():
            continue
        try:
            exe = Path(os.readlink(entry / "exe"))
            if (entry.stat().st_uid == os.getuid()
                    and exe.is_relative_to(emulator_root)
                    and exe.name.startswith("qemu-system-")):
                info = proc_stat(int(entry.name))
                if info and info["state"] != "Z":
                    result.append({"pid": int(entry.name), "exe": str(exe), **info})
        except OSError:
            continue
    return result


def unescape_mount(value):
    return re.sub(r"\\([0-7]{3})", lambda m: chr(int(m[1], 8)), value)


def cgroup_paths(membership, mountinfo):
    """Resolve the actual v2 membership through the mount root, including ancestors."""
    groups = [line.split(":", 2)[2] for line in membership.splitlines()
              if line.startswith("0::")]
    if len(groups) != 1:
        return []
    group = PurePosixPath(groups[0])
    if not group.is_absolute() or ".." in group.parts:
        return []
    matches = []
    for line in mountinfo.splitlines():
        before, sep, after = line.partition(" - ")
        fields = before.split()
        if not sep or not after.startswith("cgroup2 ") or len(fields) < 5:
            continue
        root = PurePosixPath(unescape_mount(fields[3]))
        mount = Path(unescape_mount(fields[4]))
        if group.is_relative_to(root):
            matches.append((len(root.parts), mount, group.relative_to(root)))
    if not matches:
        return []
    _, mount, relative = max(matches, key=lambda row: row[0])
    leaf = mount / relative
    return [leaf, *[p for p in leaf.parents if p == mount or p.is_relative_to(mount)]]


def read_small(path):
    try:
        with path.open() as f:
            return f.read(4096).strip()
    except OSError:
        return None


def process_cgroups(pid):
    membership = read_small(Path(f"/proc/{pid}/cgroup"))
    try:
        mounts = Path("/proc/self/mountinfo").read_text()
    except OSError:
        return []
    return cgroup_paths(membership or "", mounts)


def memory_snapshot(paths):
    return [{"path": str(path), **{name: read_small(path / name) for name in MEMORY_FILES}}
            for path in paths]


def decode_events(packet):
    """Linux UAPI cn_proc.h: only accept complete kernel exit records."""
    offset = 0
    while offset < len(packet):
        if len(packet) - offset < NL.size:
            raise ValueError("short netlink header")
        size, kind, _, _, _ = NL.unpack_from(packet, offset)
        if size < NL.size or offset + size > len(packet):
            raise ValueError("invalid netlink length")
        data = packet[offset + NL.size:offset + size]
        offset += (size + 3) & ~3
        if kind == 2:  # NLMSG_ERROR
            error = struct.unpack_from("=i", data)[0]
            if error:
                raise OSError(abs(error), "netlink error")
            continue
        if kind != 3 or len(data) < CN.size:
            continue
        idx, val, seq, _, length, _ = CN.unpack_from(data)
        if (idx, val) != (1, 1):
            continue
        body = data[CN.size:]
        if len(body) < length or length < EVENT.size:
            raise ValueError("short connector event")
        what, cpu, timestamp = EVENT.unpack_from(body)
        if what == 0 and length >= EVENT.size + 4:
            error = struct.unpack_from("=I", body, EVENT.size)[0]
            if error:
                raise OSError(error, "process connector subscription rejected")
        if what != EXIT:
            continue
        if length < EVENT.size + EXIT_DATA.size:
            raise ValueError("short exit event")
        pid, tgid, status, notification, _, _ = EXIT_DATA.unpack_from(body, EVENT.size)
        yield {"pid": pid, "tgid": tgid, "kernel_monotonic_ns": timestamp,
               "cpu": cpu, "sequence": seq, "wait_status": status,
               "exit_notification_signal": notification}


class ExitEvents:
    def __init__(self):
        self.sock = socket.socket(socket.AF_NETLINK, socket.SOCK_DGRAM, 11)
        try:
            self.sock.bind((0, 1))
            payload = struct.pack("=II", 1, EXIT)  # PROC_CN_MCAST_LISTEN, exit events
            msg = CN.pack(1, 1, 0, 0, len(payload), 0) + payload
            self.sock.sendto(NL.pack(NL.size + len(msg), 3, 0, 0,
                                     self.sock.getsockname()[0]) + msg, (0, 0))
        except BaseException:
            self.sock.close()
            raise

    def receive(self, timeout):
        if not select.select([self.sock], [], [], timeout)[0]:
            return []
        packet, _, flags, address = self.sock.recvmsg(65536)
        if flags & socket.MSG_TRUNC:
            raise ValueError("truncated netlink packet")
        return list(decode_events(packet)) if address[0] == 0 else []

    def close(self):
        self.sock.close()


def probe(events):
    """Prove the stream, not a successful wait() alone, using short-lived children."""
    records = []
    simple = "import sys; sys.stdin.buffer.read(1); sys.exit(int(sys.argv[1]))"
    threaded = ("import os,sys,threading; sys.stdin.buffer.read(1); "
                "t=threading.Thread(target=lambda: os._exit(7)); t.start(); t.join()")
    for mode, code, expected in (("normal", simple, 0), ("nonzero", simple, 7),
                                 ("signal", simple, -signal.SIGTERM),
                                 ("thread_group", threaded, 7)):
        child = subprocess.Popen(
            [sys.executable, "-c", code, str(max(0, expected))], stdin=subprocess.PIPE,
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            observed = time.monotonic_ns()
            if expected < 0:
                child.terminate()
            else:
                child.stdin.write(b"x")
                child.stdin.flush()
            actual = child.wait(timeout=3)
            deadline = time.monotonic() + 2
            matched = None
            while time.monotonic() < deadline and matched is None:
                for event in events.receive(max(0, min(.2, deadline - time.monotonic()))):
                    if (event["pid"] == event["tgid"] == child.pid
                            and event["kernel_monotonic_ns"] >= observed):
                        matched = event
                        break
            decoded = os.waitstatus_to_exitcode(matched["wait_status"]) if matched else None
            records.append({"mode": mode, "expected": int(expected), "actual": actual,
                            "event": matched, "decoded": decoded})
            if actual != expected or decoded != expected:
                return {"status": "EXIT_STATUS_UNAVAILABLE", "probes": records}
        finally:
            if child.poll() is None:
                child.kill()
                child.wait()
            child.stdin.close()
    return {"status": "AVAILABLE", "probes": records}


class Journal:
    def __init__(self, path, limit=MAX_BYTES):
        self.path = path
        self.limit = limit
        self.size = 0
        self.dropped = 0

    def append(self, kind, **data):
        line = (json.dumps({"kind": kind, **stamp(), **data}, sort_keys=True) + "\n").encode()
        if self.size + len(line) > self.limit:
            self.dropped += 1
            return
        with self.path.open("ab") as f:
            f.write(line)
        self.size += len(line)


def observe(folder):
    log = Journal(folder / "timeline.jsonl")
    events = None
    tracked = None
    paths = []
    pidfd = None
    gone_at = None
    stream_status = "UNPROBED"
    exit_candidates = 0
    conflicts = 0
    deadline = time.monotonic() + MAX_SECONDS
    completed = False
    try:
        try:
            events = ExitEvents()
            capability = probe(events)
        except (OSError, ValueError, struct.error, subprocess.SubprocessError) as error:
            capability = {"status": "EXIT_STATUS_UNAVAILABLE", "error": type(error).__name__,
                          "errno": getattr(error, "errno", None)}
        if capability["status"] != "AVAILABLE" and events is not None:
            events.close()
            events = None
        stream_status = capability["status"]
        preexisting = {(p["pid"], p["start_ticks"]) for p in qemu_candidates()}
        own_memory = memory_snapshot(process_cgroups(os.getpid()))
        write_json(folder / "ready.json", {**stamp(), "exit_capture": capability,
                   "cgroup_v2": any(row["memory.events"] is not None for row in own_memory),
                   "preexisting_qemu_count": len(preexisting),
                   "probe_memory": own_memory, "kernel": os.uname().release})
        next_sample = 0
        while not (folder / "stop").exists() and time.monotonic() < deadline:
            if time.monotonic() >= next_sample:
                next_sample = time.monotonic() + INTERVAL
                if tracked is None:
                    candidates = [p for p in qemu_candidates()
                                  if (p["pid"], p["start_ticks"]) not in preexisting]
                    if len(candidates) == 1:
                        tracked = candidates[0]
                        tracked["observed_ns"] = time.monotonic_ns()
                        paths = process_cgroups(tracked["pid"])
                        try:
                            pidfd = os.pidfd_open(tracked["pid"])
                            if not same_process(tracked, proc_stat(tracked["pid"])):
                                os.close(pidfd)
                                pidfd = None
                        except (AttributeError, OSError):
                            pidfd = None
                        log.append("qemu_bound", identity=tracked, pidfd=pidfd is not None)
                    elif len(candidates) > 1:
                        log.append("ambiguous_qemu", count=len(candidates))
                if tracked is not None:
                    current = proc_stat(tracked["pid"])
                    current_paths = []
                    if same_process(tracked, current):
                        current_paths = process_cgroups(tracked["pid"])
                        if current_paths:
                            paths = current_paths
                    else:
                        current = None
                    if gone_at is None and (current is None or current["state"] == "Z"):
                        gone_at = time.monotonic_ns()
                        log.append("qemu_liveness_lost", identity=tracked,
                                   reason="missing/reused/zombie")
                    log.append("sample", process=current, memory=memory_snapshot(paths),
                               cgroup_source="current" if current_paths else "last_known")
            if pidfd is not None and gone_at is None and select.select([pidfd], [], [], 0)[0]:
                gone_at = time.monotonic_ns()
                log.append("pidfd_exit_ready", identity=tracked)
            if events is None:
                time.sleep(.2)
                continue
            try:
                for event in events.receive(.2):
                    if tracked and event["pid"] == event["tgid"] == tracked["pid"]:
                        current = proc_stat(tracked["pid"])
                        if not event_matches(event, tracked, current, gone_at):
                            conflicts += 1
                            log.append("exit_event_identity_conflict", identity=tracked)
                        else:
                            exit_candidates += 1
                            log.append("qemu_leader_exit_candidate", identity=tracked, event=event,
                                       decoded_wait_status=os.waitstatus_to_exitcode(event["wait_status"]))
            except (OSError, ValueError, struct.error) as error:
                stream_status = "EXIT_STATUS_UNAVAILABLE"
                log.append("exit_event_stream_unavailable", error=type(error).__name__,
                           errno=getattr(error, "errno", None))
                events.close()
                events = None
        completed = (folder / "stop").exists()
    finally:
        if events is not None:
            events.close()
        if pidfd is not None:
            os.close(pidfd)
        write_json(folder / "summary.json", {**stamp(), "stopped": completed,
                   "qemu_identity": tracked, "liveness_lost": gone_at is not None,
                   "liveness_lost_ns": gone_at, "exit_stream": stream_status,
                   "leader_exit_candidates": exit_candidates, "identity_conflicts": conflicts,
                   "journal_bytes": log.size, "dropped_records": log.dropped})


def start(folder):
    folder.mkdir(parents=True, exist_ok=False)
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    expected = os.environ.get("QEMU_EXPECTED_HEAD")
    write_json(folder / "identity.json", {**stamp(), "head": head,
               "expected_head": expected, "base": os.environ.get("QEMU_BASE_SHA"),
               "pr": os.environ.get("QEMU_PR_NUMBER"),
               "repository": os.environ.get("GITHUB_REPOSITORY"),
               "run_id": os.environ.get("GITHUB_RUN_ID"),
               "attempt": os.environ.get("GITHUB_RUN_ATTEMPT")})
    if expected and expected != head:
        print("Observer candidate SHA mismatch", file=sys.stderr)
        return 1
    with (folder / "observer.log").open("wb") as output:
        child = subprocess.Popen([sys.executable, str(Path(__file__).resolve()), "observe", str(folder)],
                                 stdin=subprocess.DEVNULL, stdout=output, stderr=output,
                                 start_new_session=True)
    child_stat = proc_stat(child.pid)
    if child_stat:
        write_json(folder / "observer-process.json", {"pid": child.pid, **child_stat})
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        if (folder / "ready.json").exists():
            return 0
        if child.poll() is not None:
            break
        time.sleep(.2)
    (folder / "stop").touch()
    print("Observer readiness unavailable", file=sys.stderr)
    return 1


def file_digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(65536), b""):
            h.update(block)
    return h.hexdigest()


def manifest(folder, status):
    files = {p.name: file_digest(p) for p in sorted(folder.iterdir())
             if p.is_file() and p.name != "manifest.json" and p.suffix != ".tmp"}
    write_json(folder / "manifest.json", {**stamp(), "status": status, "sha256": files})


def observer_running(folder):
    path = folder / "observer-process.json"
    if not path.exists():
        return None
    identity = json.loads(path.read_text())
    current = proc_stat(identity["pid"])
    return same_process(identity, current) and current["state"] != "Z"


def stop(folder):
    if not folder.exists():
        folder.mkdir(parents=True)
        manifest(folder, "NOT_STARTED")
        print("Observer was not started", file=sys.stderr)
        return 1
    write_json(folder / "stop-request.json", stamp())
    (folder / "stop").touch()
    deadline = time.monotonic() + 10
    while time.monotonic() < deadline:
        if (folder / "summary.json").exists() and observer_running(folder) is False:
            summary = json.loads((folder / "summary.json").read_text())
            manifest(folder, "COMPLETE" if summary["stopped"] else "PARTIAL")
            return int(not summary["stopped"])
        time.sleep(.2)
    manifest(folder, "PARTIAL")
    print("Observer finalization incomplete; retain partial evidence", file=sys.stderr)
    return 1


def check(folder):
    ready = json.loads((folder / "ready.json").read_text())
    summary = json.loads((folder / "summary.json").read_text())
    evidence = json.loads((folder / "manifest.json").read_text())
    identity = json.loads((folder / "identity.json").read_text())
    intact = (evidence["status"] == "COMPLETE"
              and all(file_digest(folder / name) == digest for name, digest in evidence["sha256"].items()))
    print(json.dumps({"exit_capture": ready["exit_capture"], "cgroup_v2": ready["cgroup_v2"],
                      "stopped": summary["stopped"], "stream": summary["exit_stream"],
                      "dropped_records": summary["dropped_records"], "manifest_intact": intact}))
    return int(not (ready["exit_capture"]["status"] == "AVAILABLE" and ready["cgroup_v2"]
                   and summary["stopped"] and summary["exit_stream"] == "AVAILABLE"
                   and summary["dropped_records"] == 0 and intact
                   and identity["head"] == identity["expected_head"]
                   and observer_running(folder) is False))


class ContractTests(unittest.TestCase):
    def test_stat_identity(self):
        fields = ["S", "1"] + ["0"] * 15 + ["4", "0", "987", "0", "5"]
        parsed = stat_fields("123 (qemu ) with space) " + " ".join(fields))
        self.assertEqual(parsed["start_ticks"], 987)
        self.assertEqual(parsed["threads"], 4)
        self.assertTrue(same_process(parsed, dict(parsed, rss_bytes=42)))
        self.assertFalse(same_process(parsed, dict(parsed, start_ticks=988)))
        self.assertFalse(same_process(parsed, None))

    def test_mount_root_and_ancestors(self):
        mount = "42 23 0:9 /runner /sys/fs/cgroup rw - cgroup2 none rw"
        paths = cgroup_paths("0::/runner/job/qemu", mount)
        self.assertEqual(paths, [Path("/sys/fs/cgroup/job/qemu"),
                                 Path("/sys/fs/cgroup/job"), Path("/sys/fs/cgroup")])
        self.assertEqual(cgroup_paths("0::/other", mount), [])
        self.assertEqual(cgroup_paths("2:memory:/runner/job", mount), [])

    def test_missing_counter_is_not_zero(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            self.assertIsNone(memory_snapshot([p])[0]["memory.events"])
            (p / "memory.events").write_text("oom_kill 0\n")
            self.assertEqual(memory_snapshot([p])[0]["memory.events"], "oom_kill 0")

    def test_kernel_exit_record(self):
        body = EVENT.pack(EXIT, 1, 100) + EXIT_DATA.pack(42, 42, 7 << 8, 17, 1, 1)
        msg = CN.pack(1, 1, 0, 0, len(body), 0) + body
        packet = NL.pack(NL.size + len(msg), 3, 0, 0, 0) + msg
        event, = decode_events(packet)
        self.assertEqual(os.waitstatus_to_exitcode(event["wait_status"]), 7)
        self.assertEqual(event["exit_notification_signal"], 17)
        with self.assertRaises(ValueError):
            list(decode_events(packet[:-1]))

    def test_exit_identity_and_time_bounds(self):
        identity = {"pid": 42, "start_ticks": 10, "observed_ns": 100}
        event = {"pid": 42, "tgid": 42, "kernel_monotonic_ns": 120}
        self.assertTrue(event_matches(event, identity, None, 130))
        self.assertFalse(event_matches(event, identity, {"start_ticks": 11}, 130))
        self.assertFalse(event_matches(event, identity, None, 110))
        self.assertFalse(event_matches(dict(event, kernel_monotonic_ns=90), identity, None, 130))
        self.assertFalse(event_matches(dict(event, pid=43), identity, None, 130))

    def test_real_proc_discovery(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "emulator"
            root.mkdir()
            dummy = root / "qemu-system-fixture"
            # A native fixture avoids multicall coreutils dispatch by executable basename.
            subprocess.run(["cc", "-x", "c", "-o", str(dummy), "-"],
                           input="#include <unistd.h>\nint main(void) { for (;;) pause(); }\n",
                           text=True, check=True)
            child = subprocess.Popen([str(dummy)])
            try:
                with patch.dict(os.environ, ANDROID_HOME=tmp):
                    candidates = qemu_candidates()
                    self.assertEqual([p["pid"] for p in candidates], [child.pid])
                    self.assertTrue(same_process(candidates[0], proc_stat(child.pid)))
                    child.terminate()
                    self.assertEqual(child.wait(timeout=3), -signal.SIGTERM)
                    self.assertEqual(qemu_candidates(), [])
            finally:
                if child.poll() is None:
                    child.kill()
                    child.wait()

    def test_bounded_journal(self):
        with tempfile.TemporaryDirectory() as tmp:
            journal = Journal(Path(tmp) / "test.jsonl", limit=200)
            journal.append("short")
            journal.append("long", value="x" * 200)
            self.assertEqual(journal.dropped, 1)
            self.assertLessEqual(journal.path.stat().st_size, 200)


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        unittest.main(argv=[sys.argv[0]])
    else:
        parser = argparse.ArgumentParser()
        parser.add_argument("command", choices=("start", "stop", "observe", "check"))
        parser.add_argument("folder", type=Path)
        args = parser.parse_args()
        sys.exit({"start": start, "stop": stop, "observe": observe, "check": check}[args.command](args.folder))
