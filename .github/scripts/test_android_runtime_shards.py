"""Exercise the real selector, source inventory and XML gate without an emulator."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

import android_runtime_shards as shards
from check_android_runtime_inventory import MIGRATION, PACKAGE, R1, R1_TRIGGER
from test_android_runtime_inventory import select


class ShardTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.full = select("--full")
        cls.methods = shards.metrics.inventory()
        cls.workers = shards.partition(cls.full)

    def test_full_selector_exact_method_union_and_fixture_boundaries(self):
        self.assertEqual(self.workers, shards.partition(select("--full")))
        a, b = self.workers
        self.assertEqual([(s["slot"], s["isolation"], s["migration"]) for s in self.workers],
                         [(1, "false", "false"), (2, "true", "true")])
        self.assertEqual(set(a["classes"].split(",")), shards.FIRST)
        self.assertIn(R1_TRIGGER, b["classes"].split(","))
        selected = self.full["classes"].split(",")
        ids = []
        for s in self.workers:
            part = s["classes"].split(",")
            self.assertEqual(part, [c for c in selected if c in part])
            ids.extend(m for c in part for m in self.methods[c])
        self.assertEqual(sorted(ids), sorted(m for c in selected for m in self.methods[c]))
        self.assertEqual(len(ids), len(set(ids)))
        isolation = {m for c in shards.metrics.isolation_plan() for m in self.methods[c]}
        self.assertEqual(isolation.intersection(ids), self.methods[PACKAGE + "local.library.SmartLocalCoverPipelineTest"])
        self.assertTrue(set(MIGRATION).isdisjoint(selected))
        self.assertNotIn(R1, selected)
        for bad in (dict(self.full, classes=self.full["classes"] + "," + R1_TRIGGER),
                    dict(self.full, run_migration_persistence="false"), dict(self.full, run_runtime_isolation="false")):
            self.assertRaises(ValueError, shards.partition, bad)

    def test_targeted_single_worker_and_documentation_skip(self):
        path = "app/src/main/kotlin/org/koitharu/kotatsu/settings/about/whatsnew/DossierTabsModel.kt"
        self.assertEqual(select("--classify", path="README.md")["run_runtime"], "false")
        self.assertEqual(select("--classify", path=path)["full"], "false")
        self.assertEqual(shards.partition(select(path=path)), [
            dict(slot=0, classes=PACKAGE + "settings.about.whatsnew.WhatsNewRuntimeTest",
                 isolation="false", migration="false")])

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def write(self, slot, name, text):
        path = self.root / f"android-runtime-evidence-shard-{slot}" / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        return path

    def xml(self, slot, folder, classes):
        root = ET.Element("testsuite")
        for cls in classes:
            for name in sorted(self.methods[cls]):
                ET.SubElement(root, "testcase", classname=cls, name=name.split(".")[-1], time="0.2")
        return self.write(slot, Path(folder) / "TEST-results.xml", ET.tostring(root, encoding="unicode"))

    def fixtures(self):
        for item in self.workers:
            slot = item["slot"]
            self.write(slot, shards.DIAG / "phase.txt", "main")
            self.write(slot, shards.DIAG / "runtime-command-attempt-1.txt", "running")
            self.xml(slot, shards.report.CONNECTED, item["classes"].split(","))
        self.xml(2, shards.RACE / "preflight-xml", shards.metrics.isolation_plan())
        self.xml(2, shards.RACE / "xml", [R1])
        self.write(2, shards.RACE / "outcome.txt", "PASS")
        methods = [(c, m) for c, names in MIGRATION.items() for m in sorted(names)]
        for label, (c, m) in zip(("batch", "annotation", "prepare", "reopen"), methods):
            self.write(2, f"reports/migration-process/{label}-output.txt",
                       f"INSTRUMENTATION_STATUS: class={c}\nINSTRUMENTATION_STATUS: test={m}\n"
                       "INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\n")
        return next((self.root / "android-runtime-evidence-shard-1" / shards.report.CONNECTED).glob("TEST-*.xml"))

    def verify(self):
        return shards.combine(self.full, self.root, self.root / "out", self.methods)

    def test_combined_evidence_requires_special_phases(self):
        self.fixtures()
        good = self.verify()
        self.assertTrue(good["ok"])
        self.assertEqual(good["planned"], good["completed"])
        self.assertEqual(good["recorded"]["pass"], good["completed"])
        self.assertEqual(good["not_started"], 0)
        self.assertEqual(len(list((self.root / "out" / shards.report.CONNECTED).glob("TEST-*.xml"))), 2)
        self.assertIn("Migration on shard 2: 4/4", shards.summary(good))
        for pattern in ("**/reopen-output.txt", "**/preflight-xml/TEST-results.xml", "**/xml/TEST-results.xml"):
            path = next(self.root.glob(pattern))
            text = path.read_text()
            path.unlink()
            self.assertFalse(self.verify()["ok"])
            path.write_text(text)
        with patch.object(shards, "partition", return_value=[self.workers[0], dict(self.workers[0], slot=2)]):
            self.assertRaises(ValueError, self.verify)

    def test_failed_worker_does_not_hide_the_other(self):
        xml = self.fixtures()
        original = xml.read_bytes()
        for issue in ("failure", "error", "skip", "interrupted", "duplicate", "wrong", "missing", "invalid"):
            with self.subTest(issue=issue):
                root = ET.fromstring(original)
                if issue in ("failure", "error"):
                    ET.SubElement(root[0], issue, type="java.lang.AssertionError")
                elif issue == "skip":
                    ET.SubElement(root[0], "skipped")
                elif issue == "interrupted":
                    root[0].set("time", "-1")
                elif issue == "duplicate":
                    root[0] = root[1]
                elif issue == "wrong":
                    root[0].set("classname", R1_TRIGGER)
                elif issue == "missing":
                    root.remove(root[0])
                xml.write_bytes(b"<broken" if issue == "invalid" else ET.tostring(root))
                result = self.verify()
                self.assertFalse(result["ok"])
                self.assertTrue(result["shards"][2]["ok"])
                if issue in ("failure", "error", "skip", "interrupted"):
                    key = "assertion" if issue == "failure" else issue
                    self.assertEqual(result["recorded"][key], 1)
                    self.assertIn(root[0].get("name"), shards.summary(result))
        xml.unlink()
        self.assertFalse(self.verify()["ok"])
        self.assertEqual(self.verify()["not_started"], "UNKNOWN")
        self.write(1, shards.DIAG / "before-tests", "")
        result = self.verify()
        self.assertEqual(result["not_started"], result["shards"][1]["methods_planned"])

    def test_unfinished_method_requires_consistent_xml_and_instrumentation(self):
        folder = self.root / "debug"
        path = folder / "TEST-device.xml"
        log = folder / "device/testlog/test-results.log"
        log.parent.mkdir(parents=True)
        cls = "demo.Suite"
        methods = {cls: {cls + "." + name for name in ("passed", "failed", "active", "later")}}
        path.write_text("""<testsuites tests="3" failures="2">
            <testcase classname="demo.Suite" name="passed" time="1.0"/>
            <testcase classname="demo.Suite" name="failed" time="0.3"><failure>IllegalStateException</failure></testcase>
            <testcase classname="demo.Suite" name="active" time="3.043"><failure/></testcase>
            <system-err>Test run failed to complete. Expected 4 tests, received 2</system-err>
            </testsuites>""")

        def event(name, code):
            return ("INSTRUMENTATION_STATUS: class=demo.Suite\n"
                    f"INSTRUMENTATION_STATUS: test={name}\nINSTRUMENTATION_STATUS_CODE: {code}\n")

        events = (event("passed", 1) + event("passed", 0) + event("failed", 1)
                  + event("failed", -2) + event("active", 1))

        def result():
            return shards.verify_xml(folder, [cls], methods, self.root / "out.xml")

        for invalid in ("", events.replace("active", "later"), events + event("active", -2)):
            log.write_text(invalid)
            self.assertEqual(result()["not_started"], "UNKNOWN")
            self.assertEqual(result()["outcomes"]["other_failure"], 2)
            self.assertFalse(result()["ok"])
        log.write_text(events)
        suite = result()
        self.assertFalse(suite["ok"])
        self.assertEqual((suite["completed"], suite["not_started"]), (2, 1))
        self.assertEqual(suite["nonpassing"], {"demo.Suite.failed": "other_failure",
                                              "demo.Suite.active": "interrupted"})
        self.assertEqual(shards.report.junit(folder)[-1].status, shards.report.INTERRUPTED)
        self.assertEqual(path.read_bytes(), (self.root / "out.xml").read_bytes())
        path.write_text(path.read_text().replace("received 2", "received 3"))
        self.assertEqual(result()["outcomes"]["interrupted"], 0)
