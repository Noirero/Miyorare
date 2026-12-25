"""Exercise the real selector, proof inputs, matrix gate and XML verification."""
from pathlib import Path
import subprocess
import tempfile
import textwrap
import unittest

import android_runtime_shards as shards
from test_android_runtime_inventory import select
from test_ci_android_runtime_reuse import build_scope, env


WORKFLOW = Path(".github/workflows/pr-compile-unit-check.yml")


class AndroidShardTests(unittest.TestCase):
    def test_full_partition_preserves_every_selected_class_and_harness(self):
        plan = select("--full")
        classes = plan["classes"].split(",")
        methods = shards.inventory()
        rows = shards.partition(classes, methods, True, True, True)
        self.assertEqual([row["index"] for row in rows], [1, 2, 3, 4])
        self.assertCountEqual([c for r in rows for c in r["classes"].split(",")], classes)
        for key in ("migration", "isolation"):
            self.assertEqual(sum(r[key] for r in rows), 1)
        scope = build_scope(dict(env(), RUNTIME_CLASSES=plan["classes"]), lambda p: Path(p).read_bytes())
        self.assertLess(len(str(scope).encode()), 16 * 1024)
        self.assertIn(".github/scripts/android_runtime_shards.py", scope["execution"]["input_sha256"])

    def test_targeted_and_missing_history(self):
        methods = {k: set(range(n)) for k, n in zip("ABCDE", [1, 1, 2, 2, 2])}
        self.assertEqual(shards.partition(["A"], methods, False, False, False),
                         [dict(index=1, classes="A", isolation=False, migration=False)])
        rows = shards.partition(list(methods), methods, True, False, False)
        self.assertEqual([sum(len(methods[c]) for c in r["classes"].split(",")) for r in rows], [2] * 4)
        for invalid in ("", "ABC", "ABCDEA", "ABCX"):
            self.assertRaises(ValueError, shards.partition, list(invalid), methods, True, False, False)

    def test_partial_skipped_duplicate_or_wrong_xml_blocks_success(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "TEST-device.xml"
            case = '<testcase classname="C" name="a"/>'
            for data in ("", case * 2, case.replace('"a"', '"b"'),
                         case.replace("/>", "><skipped/></testcase>"), case):
                path.write_text("<testsuite>" + data + "</testsuite>")
                if data == case:
                    shards.verify(path, ["C"], {"C": {"C.a"}})
                else:
                    self.assertRaises(ValueError, shards.verify, path, ["C"], {"C": {"C.a"}})

    def test_aggregate_requires_all_shards_or_original_reuse(self):
        workflow = WORKFLOW.read_text()
        self.assertIn("fail-fast: false", workflow.split("  android-shard:\n")[1])
        body = workflow.split("  android-runtime:\n")[1].split("run: |\n", 1)[1].split("\n      - name:", 1)[0]
        for build, reuse, result, ok in (
            ("success", "false", "success", True), ("success", "true", "skipped", True),
            ("success", "false", "failure", False), ("success", "false", "cancelled", False),
            ("success", "false", "skipped", False), ("failure", "true", "skipped", False),
            ("success", "", "success", False),
        ):
            with self.subTest(build=build, reuse=reuse, result=result):
                proc = subprocess.run(["bash", "-ec", textwrap.dedent(body)], env={
                    "BUILD": build, "REUSE": reuse, "SHARDS": result, "GITHUB_STEP_SUMMARY": "/dev/null"})
                self.assertEqual(proc.returncode == 0, ok)
