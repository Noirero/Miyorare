"""One paired observation of the original VPN assertion. Never emit raw device output."""
import os
from pathlib import Path
import re
import shutil
import subprocess as sp
import tempfile
import time

TARGET = "org.koitharu.kotatsu.core.network.vpn.lab.VpnRouteRuntimeTest#systemConsentTunnelLossAndPermissionTakeover"
RUNNER = "org.noirero.miyorare.debug.test/org.koitharu.kotatsu.HiltTestRunner"
EMU = Path(os.environ["ANDROID_HOME"]) / "emulator/emulator"
OPTIONS = "-no-snapshot-save -no-window -gpu lavapipe -noaudio -no-boot-anim -camera-back none".split()


def adb(*args, timeout=15):
    return sp.check_output(["adb", "-s", "emulator-5554", *args], stderr=sp.DEVNULL,
                           timeout=timeout, text=True, errors="replace").strip()


def last(pattern, text):
    values = re.findall(pattern, text)
    return values[-1] if values else "unknown"


def observe(label):
    sim = adb("shell", "getprop", "gsm.sim.state")
    radio = adb("logcat", "-b", "radio", "-d", "-v", "brief", "-s",
                "CarrierConfigLoader:V", "MultiSimSettingController:V", "SMSVC:V", "DNC-0:V", "*:S")
    registry = adb("shell", "dumpsys", "telephony.registry")
    sub = adb("shell", "settings", "get", "global", "multi_sim_data_call")
    net = adb("shell", "dumpsys", "connectivity")
    connected = [line for line in net.splitlines() if "NetworkAgentInfo" in line and re.search(r"\bCONNECTED\b", line)]
    print(label, "sim", sim if sim in ("LOADED", "READY", "NOT_READY", "ABSENT") else "unknown",
          "carrierLoaded", last(r"carrierConfigsLoaded=(true|false)", radio),
          "staleCarrierResponse", bool(re.search(r"CarrierConfigLoader.*Received response for stale request", radio)),
          "carrierFetchDone", radio.count("EVENT_FETCH_DEFAULT_DONE"),
          "defaultDataSelected", bool(re.search(r"Default data subId changed from -1 to \d+", radio)),
          "dataNetworkConnected", "onDataNetworkConnected" in radio,
          "defaultDataSetting", "set" if sub.isdecimal() else "unset" if sub in ("-1", "null") else "unknown",
          "dataReg", last(r"mServiceState=.*?mDataRegState=([0-3])\b", registry),
          "dataState", last(r"mDataConnectionState=(-?[0-4])\b", registry),
          "connected", sorted(set(re.findall(r"Transports: (WIFI|CELLULAR)\b", "\n".join(connected)))))


def verdict(result, log):
    for line in log.splitlines():
        phase = re.search(r"Radio baseline|Wi-Fi to cellular observed|airplane on observed|Radio readback", line)
        transports = re.search(r"transports=\[((?:(?:wifi|cellular)(?:, )?)*)\]", line)
        if phase and transports:
            print(last(r"\b(\d\d:\d\d:\d\d\.\d{3})\b", line), phase[0], transports[0])
    passed = bool(re.search(r"^OK \(1 test\)\s*$", result, re.M)) and TARGET.split("#")[1] in result
    switched = bool(re.search(r"Wi-Fi to cellular observed: .*transports=\[cellular\]", log))
    print("methodOK", passed, "switchObserved", switched,
          "missingSwitch", "Missing Android VPN evidence: Wi-Fi to cellular" in result)
    return passed and switched and "Radio baseline:" in log and "FAILURES!!!" not in result


def run(cold):
    print("arm", "cold" if cold else "snapshot")
    with tempfile.TemporaryFile() as output:
        process = sp.Popen(["stdbuf", "-oL", "-eL", EMU, "-port", "5554", "-avd", "test", *OPTIONS,
                            *(["-no-snapshot-load"] if cold else [])], stdout=output, stderr=sp.STDOUT)
        try:
            deadline = time.monotonic() + 600
            while process.poll() is None and time.monotonic() < deadline:
                try:
                    if adb("shell", "getprop", "sys.boot_completed") == "1":
                        break
                except (sp.CalledProcessError, sp.TimeoutExpired):
                    pass
                time.sleep(1)
            else:
                raise RuntimeError("Boot incomplete")
            started = time.monotonic()
            if adb("shell", "getprop", "ro.build.version.sdk") != "35":
                raise RuntimeError("API mismatch")
            adb("shell", "input", "keyevent", "82")
            for key in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
                adb("shell", "settings", "put", "global", key, "0.0")
            observe("boot")
            for apk in ("app.apk", "test.apk"):
                if "Success" not in adb("install", "-r", "-t", apk, timeout=120):
                    raise RuntimeError("Installation failed")
            # Fixed sampling point in both arms, independent of radio readiness.
            time.sleep(max(0, started + 60 - time.monotonic()))
            observe("pre-test")
            boot_log = os.pread(output.fileno(), 1024 * 1024, 0)
            loaded = b"Successfully loaded snapshot 'default_boot'" in boot_log
            print("loadedDefaultBoot", loaded, "api", 35)
            print("secondsAfterBoot", round(time.monotonic() - started, 1))
            result = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", TARGET, RUNNER, timeout=180)
            ok = verdict(result, adb("logcat", "-d", "-v", "time", "-s", "MiyoVpnProbe:I", "*:S"))
            return ok and loaded != cold
        finally:
            if process.poll() is None:
                adb("emu", "kill")
            process.wait(timeout=60)


if __name__ == "__main__":
    avd = Path.home() / ".android/avd/test.avd"
    sp.run(["timeout", "90", "bash", "-c", "while pgrep -f '^/[^ ]+/qemu-system-x86_64(-headless)? ' >/dev/null; do sleep 1; done"], check=True)
    if not (avd / "snapshots/default_boot/snapshot.pb").is_file():
        raise RuntimeError("Missing clean snapshot")
    seed = avd.with_name("untouched")
    shutil.copytree(avd, seed, symlinks=True)
    snapshot_ok = run(False)
    avd.rename(avd.with_name("used"))
    seed.rename(avd)
    cold_ok = run(True)
    if not (snapshot_ok and cold_ok):
        raise SystemExit("Incomplete or failed VPN comparison")
