"""One clean, cellular-ready snapshot, one restore and one original VPN test."""
import os
from pathlib import Path
import re
import subprocess as sp
import tempfile
import time
import android_cellular_ready

TARGET = "org.koitharu.kotatsu.core.network.vpn.lab.VpnRouteRuntimeTest#systemConsentTunnelLossAndPermissionTakeover"
RUNNER = "org.noirero.miyorare.debug.test/org.koitharu.kotatsu.HiltTestRunner"
EMU = Path(os.environ["ANDROID_HOME"]) / "emulator/emulator"
OPTIONS = "-no-window -gpu lavapipe -noaudio -no-boot-anim -camera-back none".split()


def adb(*args, timeout=15):
    return sp.check_output(["adb", "-s", "emulator-5554", *args], stderr=sp.DEVNULL,
                           timeout=timeout, text=True, errors="replace").strip()


def last(pattern, text):
    values = re.findall(pattern, text)
    return values[-1] if values else "unknown"


def observe(label):
    sim = adb("shell", "getprop", "gsm.sim.state")
    radio = adb("logcat", "-b", "main,system,radio", "-d", "-v", "time", "-s",
                "CarrierConfigLoader:V", "MultiSimSettingController:V", "SMSVC:V", "DNC-0:V", "*:S")
    if label == "pre-test":
        for line in radio.splitlines():
            event = re.search(r"EVENT_SYSTEM_UNLOCKED|EVENT_FETCH_DEFAULT_DONE|Received response for stale request"
                              r"|Fetch config for|Default data subId changed|onDataNetworkConnected"
                              r"|MultiSimSettingController.*?onCarrierConfigChanged .*?subId \d+", line)
            if event:
                print(last(r"\b(\d\d:\d\d:\d\d\.\d{3})\b", line),
                      "active sub callback" if "onCarrierConfigChanged" in event[0] else event[0])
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
    print("status", re.findall(r"^INSTRUMENTATION_STATUS_CODE: (-?\d{1,2})$", result, re.M)[:6],
          "frames", re.findall(r"\b((?:VpnRouteRuntimeTest|EmulatorVpn|EmulatorRadios)\.kt:\d{1,4})\)", result)[:8],
          "failure", re.findall(r"\b(IllegalStateException|AssertionError|IOException|SocketTimeoutException"
                                r"|SecurityException|TimeoutException|NullPointerException|Process crashed"
                                r"|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|FAILURES!!!)", result)[:4])
    for line in log.splitlines():
        milestone = re.search(r"before-consent held|permission=(?:requested|existing|confirmed)|system dialog positive"
                              r"|TUN established|descriptor closed|onRevoke=received|revocation held"
                              r"|network-restored held|off-after-revocation direct controls", line)
        if milestone:
            print(last(r"\b(\d\d:\d\d:\d\d\.\d{3})\b", line), milestone[0])
        phase = re.search(r"Radio baseline|Wi-Fi to cellular observed|airplane on observed|Radio readback", line)
        transports = re.search(r"transports=\[((?:(?:wifi|cellular)(?:, )?)*)\]", line)
        if phase and transports:
            print(last(r"\b(\d\d:\d\d:\d\d\.\d{3})\b", line), phase[0], transports[0])
    passed = bool(re.search(r"^OK \(1 test\)\s*$", result, re.M)) and TARGET.split("#")[1] in result
    switched = bool(re.search(r"Wi-Fi to cellular observed: .*transports=\[cellular\]", log))
    print("methodOK", passed, "switchObserved", switched,
          "missingSwitch", "Missing Android VPN evidence: Wi-Fi to cellular" in result)
    baseline = re.search(r"Radio baseline: .*transports=\[(wifi, cellular|cellular, wifi)\]", log)
    return passed and switched and bool(baseline) and "FAILURES!!!" not in result


def run(seed):
    print("create" if seed else "recover", "default_boot")
    launch = time.monotonic()
    with tempfile.TemporaryFile() as output:
        process = sp.Popen(["stdbuf", "-oL", "-eL", EMU, "-port", "5554", "-avd", "test",
                            "-no-snapshot-load" if seed else "-no-snapshot-save", *OPTIONS],
                           stdout=output, stderr=sp.STDOUT)
        ready = False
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
            print("launchToBootSeconds", round(started - launch, 3))
            if adb("shell", "getprop", "ro.build.version.sdk") != "35":
                raise RuntimeError("API mismatch")
            adb("shell", "input", "keyevent", "82")
            if seed:
                android_cellular_ready.wait(started=started)
                ready = True
                return
            for key in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
                adb("shell", "settings", "put", "global", key, "0.0")
            observe("boot")
            for apk in ("app.apk", "test.apk"):
                if "Success" not in adb("install", "-r", "-t", apk, timeout=120):
                    raise RuntimeError("Installation failed")
            # Retain the sampling point used for both historical arms.
            time.sleep(max(0, started + 60 - time.monotonic()))
            observe("pre-test")
            state = android_cellular_ready.sample(adb)
            print("restoredState", state)
            boot_log = os.pread(output.fileno(), 1024 * 1024, 0)
            loaded = b"Successfully loaded snapshot 'default_boot'" in boot_log
            print("loadedDefaultBoot", loaded, "api", 35, "loadMs",
                  last(r"Successfully loaded snapshot 'default_boot' using (\d+) ms", boot_log.decode(errors="replace")))
            print("secondsAfterBoot", round(time.monotonic() - started, 1))
            result = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", TARGET, RUNNER, timeout=180)
            ok = verdict(result, adb("logcat", "-d", "-v", "time", "-s", "MiyoVpnProbe:I", "*:S"))
            return ok and loaded and all(state.values())
        finally:
            if process.poll() is None:
                if seed and not ready:
                    process.kill()  # Do not autosave a failed seed on graceful emulator shutdown.
                else:
                    adb("emu", "kill")
            process.wait(timeout=60)
            if seed and ready:
                text = os.pread(output.fileno(), 1024 * 1024, 0).decode(errors="replace")
                print("emulator", last(r"Android emulator version ([0-9.]+)", text),
                      "saveMs", last(r"Saving snapshot 'default_boot' took (\d+) ms", text),
                      "launchThroughShutdownSeconds", round(time.monotonic() - launch, 3))


if __name__ == "__main__":
    avd = Path.home() / ".android/avd/test.avd"
    run(True)
    if not (avd / "snapshots/default_boot/snapshot.pb").is_file():
        raise RuntimeError("Missing clean snapshot")
    if not run(False):
        raise SystemExit("Incomplete or failed snapshot observation")
