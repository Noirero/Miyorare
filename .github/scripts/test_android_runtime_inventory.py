"""Regression tests for the PR runtime selector and its instrumentation inventory."""
import os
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
        # Sync still has a candidate mapping, but the PR policy must now require full.
        self.assertEqual(select("--classify", path=mapped)["full"], "true")
        plan = select(path=mapped)
        self.assertEqual(plan["mode"], "targeted")
        self.assertEqual(plan["classes"].split(","), [
            PACKAGE + "sync.data.GoogleDriveAuthRecoveryTest",
            PACKAGE + "sync.data.SyncSettingsAuthStateTest",
            PACKAGE + "sync.ui.BrowserDriveAuthCallbackRoutingTest",
        ])
        unmapped = str(next(ROOT.rglob("DetailsEntryAdmissionRuntimeTest.kt")))
        self.assertEqual(select("--classify", path=mapped + "\n" + unmapped)["full"], "true")


class ClassifierTests(unittest.TestCase):
    root = "app/src/main/kotlin/org/koitharu/kotatsu/"
    tabs = root + "settings/about/whatsnew/DossierTabsModel.kt"
    labels = "app/src/main/res/values/whats_new_dossier.xml"
    jvm = tabs.replace("/main/", "/test/").replace("TabsModel", "TabsTest")
    db = root + "core/db/MangaDatabase.kt"
    selector = Path(".github/scripts/select-pr-runtime-tests.sh").resolve()
    full = {"run_runtime": "true", "full": "true"}
    targeted = {"run_runtime": "true", "full": "false"}
    light = {"run_runtime": "false", "full": "false"}

    def test_pure_documentation_and_jvm(self):
        for p in ["README.md\ndocs/validation-apk.md", self.jvm]:
            self.assertEqual(select("--classify", path=p), self.light)

    def test_local_component_and_changed_test_run_the_entire_class(self):
        test = str(next(ROOT.rglob("WhatsNewRuntimeTest.kt")))
        for path in [self.tabs, test]:
            self.assertEqual(select("--classify", path=path), self.targeted)
            self.assertEqual(select(path=path), {
                "mode": "targeted", "classes": PACKAGE + "settings.about.whatsnew.WhatsNewRuntimeTest",
                "run_runtime_isolation": "false", "run_migration_persistence": "false",
            })

    def test_only_known_literal_labels(self):
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder, self.labels)
            target.parent.mkdir(parents=True)
            test = next(ROOT.rglob("WhatsNewRuntimeTest.kt"))
            (Path(folder) / test).parent.mkdir(parents=True)
            (Path(folder) / test).write_text("fixture")
            keys = ["identity", "highlights", "details", "more", "close"]
            body = "".join(f'<string name="whats_new_dossier_{key}">Label</string>' for key in keys)
            for extra, expected in [("", self.targeted), ('<color name="palette">#fff</color>', self.full),
                                    ('<string name="unexpected">Extra</string>', self.full)]:
                target.write_text('<?xml version="1.0" encoding="utf-8"?><resources>' + body + extra + '</resources>')
                out = subprocess.check_output(["bash", self.selector, "--classify"], cwd=folder,
                                              input=self.labels + "\n", text=True, stderr=subprocess.PIPE,
                                              env=dict(os.environ, BASE_SHA=""))
                self.assertEqual(dict(line.split("=") for line in out.splitlines()), expected)

    def test_foundations_unknown_and_mixed_diffs_require_full(self):
        for path in [
            "app/src/main/res/values/themes.xml", "app/build.gradle", "app/src/main/AndroidManifest.xml",
            self.db, self.root + "discovery/ui/DiscoveryHubScreen.kt", self.root + "discovery/NewFile.kt",
            self.root + "backup/local/data/LocalBackupRepository.kt", self.root + "reader/domain/PageLoader.kt",
            self.root + "reader/ui/pager/NewPager.kt", self.root + "sync/data/SyncSettings.kt",
            self.root + "local/data/input/LocalPdfCache.kt", self.root + "download/ui/worker/DownloadWorker.kt",
            ".github/workflows/pr-compile-unit-check.yml", ".github/scripts/select-pr-runtime-tests.sh",
            ".github/scripts/test_android_runtime_inventory.py", "unknown.md", "", "docs/unknown.kt",
            self.tabs + "\n" + self.db, self.db + "\n" + self.tabs, self.jvm + "\nREADME.md",
            self.tabs + "\n" + self.labels, self.tabs + "\nREADME.md",
        ]:
            with self.subTest(path=path):
                self.assertEqual(select("--classify", path=path), self.full)

    def test_rename_between_light_paths_cannot_hide_the_old_path(self):
        with tempfile.TemporaryDirectory() as folder:
            def git(*args):
                return subprocess.check_output(["git", *args], cwd=folder, text=True).strip()

            git("init", "-q")
            Path(folder, "README.md").write_text("original")
            git("add", "README.md")
            before = git("write-tree")
            git("mv", "README.md", "SECURITY.md")
            after = git("write-tree")
            result = subprocess.run(["bash", self.selector, "--diff"], cwd=folder, capture_output=True,
                                    text=True, env=dict(os.environ, BASE_SHA=before, HEAD_SHA=after))
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(set(result.stdout.splitlines()), {"README.md", "SECURITY.md"})
            self.assertIn("structural change", result.stderr)

    def test_workflow_fallbacks_and_owner_label(self):
        # Run the actual classification block without a network call or recursive self-tests.
        workflow = Path(".github/workflows/pr-compile-unit-check.yml").read_text()
        block = workflow.split('          selector=', 1)[1].split('  compile-unit:', 1)[0]
        code = "set -euo pipefail\nselector=" + block
        stub = """
git() {
    if [[ $1 == fetch ]]; then [[ $FAIL != fetch ]]; return; fi
    [[ $FAIL != diff ]] || return 1
    printf ':100644 100644 abc def %s\\t%s\\n' "$STATUS" "$FILE"
}
export -f git
bash() {
    if [[ $2 == --classify && $FAIL == classifier ]]; then return 1; fi
    if [[ $2 == --policy && $FAIL == malformed ]]; then echo unknown; return; fi
    command bash "$@"
}
"""
        for failure, status, path, expected in [
            ("", "M", "README.md", self.light), ("", "M", self.tabs, self.targeted),
            ("", "M", self.db, self.full), ("", "A", "README.md", self.full),
            ("fetch", "M", "README.md", self.full), ("diff", "M", "README.md", self.full),
            ("classifier", "M", "README.md", self.full), ("malformed", "M", "README.md", self.full),
        ]:
            with self.subTest(failure=failure, status=status, path=path), tempfile.TemporaryDirectory() as folder:
                output = Path(folder, "output")
                env = dict(os.environ, BASE_SHA="abc", HEAD_SHA="def", RUNNER_TEMP=folder,
                           GITHUB_OUTPUT=str(output), GITHUB_STEP_SUMMARY=str(Path(folder, "summary")),
                           DRAFT="false", LABEL_OWNER="true", LABEL_RUNTIME="false", LABEL_FULL="false",
                           LABEL_USER_ISSUE="false", LABEL_THEME="false", FAIL=failure, STATUS=status, FILE=path)
                result = subprocess.run(["bash", "-c", stub + code], env=env, capture_output=True, text=True)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(dict(line.split("=") for line in output.read_text().splitlines()), expected)
                if not failure:
                    self.assertIn(path, result.stderr)


if __name__ == "__main__":
    unittest.main()
