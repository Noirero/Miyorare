"""Check the emulator's resolver and routing before the live Kotatsu suite."""
from datetime import datetime, timezone
from ipaddress import ip_address
from pathlib import Path
from time import monotonic, sleep
import re
import subprocess
import sys

CONTROLS = ("connectivitycheck.gstatic.com", "www.google.com")
WAIT_SECONDS = 30
FAILED = "INFRASTRUCTURE-INCOMPLETE: emulator DNS/route check failed before isolation"


def shell(*args, timeout):
    try:
        result = subprocess.run(["adb", "shell", *args], stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True, timeout=timeout)
        return result.returncode, result.stdout.strip()
    except (OSError, subprocess.TimeoutExpired) as error:
        return -1, type(error).__name__


def check_network(directory, run=shell, clock=monotonic, pause=sleep):
    # A restored AVD can report boot completion before DHCP supplies a route.
    started = clock()
    deadline = started + WAIT_SECONDS

    def command(*args):
        remaining = deadline - clock()
        if remaining <= 0:
            raise TimeoutError
        return run(*args, timeout=min(8, remaining))

    def probe():
        # Keep DNS server statistics and default routes, not a full device dump.
        for args, pattern in [
            (("dumpsys", "dnsresolver"), r"(?i)^\s*(?:netid|(?:no )?dns servers|[\da-f:.]+\s+(?:\(|<no data>))"),
            (("ip", "route", "show", "table", "all"), r"^default "),
            (("ip", "-6", "route", "show", "table", "all"), r"^default "),
        ]:
            status, text = command(*args)
            rows = [line.strip()[:200] for line in text.splitlines() if re.match(pattern, line)]
            evidence = text[:200] if status == -1 else rows[:24]
            record(f"{' '.join(args)} exit={status} {evidence}")

        for host in CONTROLS:
            # ICMP replies are often blocked. A numeric destination in the banner
            # proves guest name resolution; check its route separately.
            for ping in ("ping", "ping6"):
                status, text = command(ping, "-n", "-c", "1", "-W", "1", host)
                record(f"{host} {ping} exit={status} {text[:240]}")
                match = re.search(r"^PING6?\s+\S+?\s*\(([\da-fA-F:.]+)\)", text, re.M)
                if not match:
                    continue
                try:
                    address = ip_address(match[1])
                except ValueError:
                    continue
                status, route = command("ip", f"-{address.version}", "route", "get", str(address))
                record(f"{host} route to {address} exit={status} {route[:240]}")
                if status == 0 and re.search(r"\bdev\s+(?!(?:lo|dummy0)\b)\S+", route):
                    return True
        return False

    directory.mkdir(parents=True, exist_ok=True)
    with (directory / "network-preflight.txt").open("w") as output:
        def record(message):
            print(datetime.now(timezone.utc).isoformat(), message, file=output, flush=True)

        ready = False
        attempts = 0
        while clock() < deadline:
            attempts += 1
            record(f"Attempt {attempts} elapsed={clock() - started:.3f}s")
            try:
                if probe() and clock() <= deadline:
                    ready = True
                    break
            except TimeoutError:
                record("Network preflight deadline reached during probe")
                break
            remaining = deadline - clock()
            if remaining > 0:
                pause(min(1, remaining))

        timing = f"Network preflight: ready={ready} attempts={attempts} elapsed={clock() - started:.3f}s"
        print(timing, flush=True)
        record(timing)
        # The runtime report identifies unstarted suites by this final line.
        record("Control lookup and route available" if ready else FAILED)
        return ready


if __name__ == "__main__":
    if not check_network(Path("app/build/reports/android-runtime-diagnostics")):
        sys.exit(f"{FAILED}. Isolation and main suite not started. See network-preflight.txt.")
    print("Emulator control DNS and route available. Live source assertions still required.")
