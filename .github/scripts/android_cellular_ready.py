"""Guard the clean API 35 AVD before Quick Boot captures telephony initialization."""
import re
import subprocess
import time

WAIT_SECONDS = 90


def sample(run):
    sim = run("shell", "getprop", "gsm.sim.state")
    radio = run("logcat", "-b", "main,system,radio", "-d", "-v", "brief", "-s",
                "MultiSimSettingController:V", "*:S")
    loaded = re.findall(r"\bcarrierConfigsLoaded=(true|false)\b", radio)
    sub = run("shell", "settings", "get", "global", "multi_sim_data_call")
    registry = run("shell", "dumpsys", "telephony.registry")
    network = run("shell", "dumpsys", "connectivity").partition("Current Networks:")[2]
    network = network.partition("Status for known UIDs:")[0]
    cellular = any(line.lstrip().startswith("NetworkAgentInfo{") and re.search(r"\bCONNECTED\b", line)
                   and re.search(r"\bTransports: CELLULAR\b", line) and re.search(r"\bVALIDATED\b", line)
                   for line in network.splitlines())
    return {
        "sim_loaded": sim == "LOADED",
        "carrier_loaded": loaded[-1:] == ["true"],
        "default_data": sub.isdecimal() and int(sub) < 2147483647,
        "registered": bool(re.search(r"mServiceState=.*?mDataRegState=0\b", registry)),
        "data_connected": bool(re.search(r"\bmDataConnectionState=2\b", registry)),
        "cellular_validated": cellular,
    }


def wait(probe=sample, clock=time.monotonic, sleep=time.sleep):
    started = clock()
    deadline = started + WAIT_SECONDS

    def run(*args):
        remaining = deadline - clock()
        if remaining <= 0:
            raise TimeoutError
        return subprocess.check_output(["adb", "-s", "emulator-5554", *args], timeout=min(8, remaining),
                                       stderr=subprocess.DEVNULL, text=True, errors="replace").strip()

    previous = None
    while clock() < deadline:
        try:
            state = probe(run)
        except (OSError, subprocess.SubprocessError):
            state = {"adb_available": False}
        now = clock()
        if state != previous:
            print(f"Cellular readiness at {now - started:.2f}s: {state}", flush=True)
        # The carrier flag can briefly be true before the SIM has finished loading.
        if now <= deadline and state and all(state.values()) and state == previous:
            print(f"Cellular ready after {now - started:.2f}s (limit {WAIT_SECONDS}s)", flush=True)
            return
        previous = state
        sleep(max(0, min(1, deadline - clock())))
    raise SystemExit(f"INFRASTRUCTURE-INCOMPLETE: cellular readiness not confirmed within {WAIT_SECONDS}s")


if __name__ == "__main__":
    wait()
