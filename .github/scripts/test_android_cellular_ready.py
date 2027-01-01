import subprocess
import unittest
from unittest.mock import patch

import android_cellular_ready as cellular


class CellularReadinessTest(unittest.TestCase):
    def test_requires_current_cellular_service(self):
        wifi = "NetworkAgentInfo{ni{WIFI CONNECTED} nc{Transports: WIFI Capabilities: INTERNET&VALIDATED}}"
        mobile = "NetworkAgentInfo{ni{MOBILE CONNECTED} nc{Transports: CELLULAR Capabilities: INTERNET&VALIDATED}}"
        inputs = ["LOADED", "carrierConfigsLoaded=false\ncarrierConfigsLoaded=true", "1",
                  "mServiceState= mDataRegState=0(IN_SERVICE)\nmDataConnectionState=2",
                  f"Current Networks:\n  {wifi}\n  {mobile}\nStatus for known UIDs:"]

        def ready(values):
            responses = iter(values)
            return all(cellular.sample(lambda *args: next(responses)).values())

        self.assertTrue(ready(inputs))
        for index, replacement in [
            (0, "NOT_READY"), (1, ""), (1, inputs[1] + "\ncarrierConfigsLoaded=false"),
            (2, "-1"), (2, "null"), (2, "2147483647"),
            (3, inputs[3].replace("State=0", "State=1")),
            (3, inputs[3].replace("State=2", "State=3")),
            (4, inputs[4].replace(mobile, "") + "\n" + mobile),
            (4, inputs[4].replace("MOBILE CONNECTED", "MOBILE DISCONNECTED")),
            (4, inputs[4].replace(mobile, mobile.replace("&VALIDATED", ""))),
        ]:
            with self.subTest(index=index, replacement=replacement):
                self.assertFalse(ready(inputs[:index] + [replacement] + inputs[index + 1:]))

    def test_requires_two_consecutive_ready_samples(self):
        states = iter([True, False, True, True])
        pauses = []
        cellular.wait(lambda run: {"ready": next(states)}, lambda: sum(pauses), pauses.append)
        self.assertEqual(pauses, [1, 1, 1])

    def test_adb_timeout_uses_remaining_budget_and_fails(self):
        now = 0

        def advance(seconds):
            nonlocal now
            now += seconds

        def timeout(args, **kwargs):
            if now == 0:
                advance(2)
                return "LOADED"
            advance(kwargs["timeout"])
            raise subprocess.TimeoutExpired(args, kwargs["timeout"])

        with patch.object(subprocess, "check_output", side_effect=timeout):
            with self.assertRaisesRegex(SystemExit, "INFRASTRUCTURE-INCOMPLETE"):
                cellular.wait(clock=lambda: now, sleep=advance)
        self.assertEqual(now, 90)
