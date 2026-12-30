"""Check the emulator's resolver and routing before the live Kotatsu suite."""
from datetime import datetime, timezone
from ipaddress import ip_address
from pathlib import Path
import re
import subprocess
import sys

CONTROLS = ("connectivitycheck.gstatic.com", "www.google.com")
FAILED = "INFRASTRUCTURE-INCOMPLETE: emulator DNS/route check failed before isolation"


def shell(*args):
    try:
        result = subprocess.run(["adb", "shell", *args], stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True, timeout=8)
        return result.returncode, result.stdout.strip()
    except (OSError, subprocess.TimeoutExpired) as error:
        return -1, type(error).__name__


def check_network(directory, run=shell):
    directory.mkdir(parents=True, exist_ok=True)
    with (directory / "network-preflight.txt").open("w") as output:
        def record(message):
            print(datetime.now(timezone.utc).isoformat(), message, file=output, flush=True)

        # Keep DNS server statistics and default routes, not a full device dump.
        for command, pattern in [
            (("dumpsys", "dnsresolver"), r"(?i)^\s*(?:netid|(?:no )?dns servers|[\da-f:.]+\s+(?:\(|<no data>))"),
            (("ip", "route", "show", "table", "all"), r"^default "),
            (("ip", "-6", "route", "show", "table", "all"), r"^default "),
        ]:
            status, text = run(*command)
            rows = [line.strip()[:200] for line in text.splitlines() if re.match(pattern, line)]
            record(f"{' '.join(command)} exit={status} {rows[:24]}")

        ready = False
        for host in CONTROLS:
            # ICMP replies are often blocked. A numeric destination in the banner
            # proves guest name resolution; check its route separately.
            for ping in ("ping", "ping6"):
                status, text = run(ping, "-n", "-c", "1", "-W", "1", host)
                record(f"{host} {ping} exit={status} {text[:240]}")
                match = re.search(r"^PING6?\s+\S+?\s*\(([\da-fA-F:.]+)\)", text, re.M)
                if not match:
                    continue
                try:
                    address = ip_address(match[1])
                except ValueError:
                    continue
                status, route = run("ip", f"-{address.version}", "route", "get", str(address))
                record(f"{host} route to {address} exit={status} {route[:240]}")
                if status == 0 and re.search(r"\bdev\s+(?!lo\b)\S+", route):
                    ready = True
                    break
        record("Control lookup and route available" if ready else FAILED)
        return ready


if __name__ == "__main__":
    if not check_network(Path("app/build/reports/android-runtime-diagnostics")):
        sys.exit(f"{FAILED}. Isolation and main suite not started. See network-preflight.txt.")
    print("Emulator control DNS and route available. Live source assertions still required.")
