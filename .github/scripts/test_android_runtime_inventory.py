"""Regression tests for the PR runtime selector and its instrumentation inventory."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from check_android_runtime_inventory import (
    ISOLATION, MIGRATION, PACKAGE, R1, R1_TRIGGER, ROOT, SPECIAL_METHODS, check, declarations,
)


def select(*args, path=""):
    output = subprocess.check_output(
        ["bash", ".github/scripts/select-pr-runtime-tests.sh", *args], input=path + "\n", text=True,
        stderr=subprocess.PIPE if "--classify" in args else None,
    )
    return dict(line.split("=", 1) for line in output.splitlines())


class InventoryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.full = select("--full")
        cls.sources = list(ROOT.rglob("*"))

    def fixture(self, name, source):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        path = Path(directory.name) / name
        path.write_text(source)
        return path

    def test_new_unregistered_class_fails_even_with_a_diagnostic_name(self):
        path = self.fixture("Fixture.java", """package example;
            // @Test class Comment {}
            class Helper { String value = "@Test"; }
            class DownloadScaleDiagnosticTest { @org.junit.Test public void added() {} }
        """)
        self.assertEqual(set(declarations(path)), {"example.DownloadScaleDiagnosticTest"})
        with self.assertRaisesRegex(ValueError, "example.DownloadScaleDiagnosticTest"):
            check(self.full, [*self.sources, path])

    def test_renamed_declaration_reports_both_missing_and_stale(self):
        old = next(ROOT.rglob("CatalogViewportTest.kt"))
        renamed = self.fixture(old.name, old.read_text().replace("class CatalogViewportTest", "class Renamed"))
        with self.assertRaisesRegex(ValueError, r"remotelist.ui.Renamed.*stale.*CatalogViewportTest"):
            check(self.full, [renamed, *[p for p in self.sources if p != old]])

    def test_new_method_cannot_inherit_r1(self):
        path = self.fixture("Diagnostic.kt", f"""package {PACKAGE}local.domain
            import org.junit.Test as Case
            class ExhentaiExternalRemovalRaceDiagnosticTest {{
                @Case fun confirmedDeleteRejectsReplacementAtRemovalBoundary() {{}}
                @Case fun extra() {{}}
            }}
        """)
        with self.assertRaisesRegex(ValueError, "Unapproved method"):
            check(self.full, [path])

    def test_special_execution_contracts(self):
        self.assertRaisesRegex(ValueError, "Special tests", check,
                               dict(self.full, classes=R1), self.sources)
        scripts = Path(__file__).parent
        runner = (scripts / "run-selected-android-runtime.sh").read_text()
        self.assertIn(R1_TRIGGER, runner)
        self.assertIn(R1, runner)
        for method in SPECIAL_METHODS[R1]:
            self.assertIn("#" + method, runner)
        isolation = (scripts / "run-kotatsu-runtime-isolation-test.sh").read_text()
        migration = (scripts / "check-migration-process-persistence.sh").read_text()
        for name in ISOLATION:
            self.assertIn(name, isolation)
        for name, methods in MIGRATION.items():
            self.assertIn(name, migration)
            for method in methods:
                self.assertIn(method, migration)
        for flag in ("run_runtime_isolation", "run_migration_persistence"):
            with self.assertRaisesRegex(ValueError, "Missing"):
                check({**self.full, flag: "false"}, self.sources)

    def test_changed_class_must_be_covered_by_targeted_plan(self):
        mapped = str(next(ROOT.rglob("BrowserDriveAuthCallbackRoutingTest.kt")))
        self.assertEqual(select("--classify", path=mapped)["full"], "false")
        plan = select(path=mapped)
        self.assertEqual(plan["mode"], "targeted")
        self.assertEqual(plan["classes"].split(","), [
            PACKAGE + "sync.data.GoogleDriveAuthRecoveryTest",
            PACKAGE + "sync.data.SyncSettingsAuthStateTest",
            PACKAGE + "sync.ui.BrowserDriveAuthCallbackRoutingTest",
        ])
        unmapped = str(next(ROOT.rglob("DetailsEntryAdmissionRuntimeTest.kt")))
        self.assertEqual(select("--classify", path=mapped + "\n" + unmapped)["full"], "true")


if __name__ == "__main__":
    unittest.main()
