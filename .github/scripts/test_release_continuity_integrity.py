import subprocess
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from release_continuity_integrity import (
    NOTES, catalog_path, git_tree, source_fingerprint,
    verify_retained_catalogs, verify_catalog_assets,
)


class GitIntegrityTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.git('init', '-q')
        self.git('config', 'user.name', 'Synthetic Test')
        self.git('config', 'user.email', 'test@example.invalid')
        self.old_catalog = catalog_path('1.0.0')
        self.new_catalog = catalog_path('1.0.1')
        self.write('app.kt', 'source')
        self.write(NOTES, 'old notes')
        self.write(self.old_catalog, 'old catalog')
        self.base = self.commit()
        self.exclusions = {NOTES, self.new_catalog}

    def git(self, *args):
        return subprocess.check_output(['git', '-C', str(self.root), *args]).decode().strip()

    def write(self, path, text):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text)

    def commit(self):
        self.git('add', '-A')
        self.git('commit', '-qm', 'synthetic')
        return self.git('rev-parse', 'HEAD')

    def fingerprint(self, commit):
        return source_fingerprint(git_tree(self.root, commit), self.exclusions)

    def test_exact_content_only_commit_keeps_fingerprint(self):
        self.write(NOTES, 'new notes')
        self.write(self.new_catalog, 'new catalog')
        self.assertEqual(self.fingerprint(self.base), self.fingerprint(self.commit()))

    def test_source_change_invalidates(self):
        self.write('app.kt', 'different')
        self.assertNotEqual(self.fingerprint(self.base), self.fingerprint(self.commit()))

    def test_unapproved_catalog_invalidates(self):
        self.write(self.old_catalog, 'altered')
        self.assertNotEqual(self.fingerprint(self.base), self.fingerprint(self.commit()))

    def test_worktree_does_not_change_commit_fingerprint(self):
        before = self.fingerprint(self.base)
        self.write('app.kt', 'dirty')
        self.assertEqual(before, self.fingerprint(self.base))

    def test_exclusion_scope_is_bound(self):
        tree = git_tree(self.root, self.base)
        self.assertNotEqual(source_fingerprint(tree, self.exclusions), source_fingerprint(tree, {NOTES}))
        for bad in ('app.kt', '.github/release-highlights/*', '.github/release-highlights/../1.0.0.json'):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                source_fingerprint(tree, {NOTES, bad})

    def test_mode_changes_are_detected(self):
        self.git('update-index', '--chmod=+x', 'app.kt')
        self.git('commit', '-qm', 'mode')
        self.assertNotEqual(self.fingerprint(self.base), self.fingerprint(self.git('rev-parse', 'HEAD')))

    def test_history_correction_requires_explicit_scope(self):
        old = git_tree(self.root, self.base)
        self.write(self.old_catalog, 'corrected')
        new = git_tree(self.root, self.commit())
        with self.assertRaises(ValueError):
            verify_retained_catalogs(old, new, set())
        verify_retained_catalogs(old, new, {self.old_catalog})

    def test_history_deletion_never_allowed_by_correction(self):
        old = git_tree(self.root, self.base)
        (self.root / self.old_catalog).unlink()
        new = git_tree(self.root, self.commit())
        with self.assertRaises(ValueError):
            verify_retained_catalogs(old, new, {self.old_catalog})

    def test_non_exact_ref_rejected(self):
        with self.assertRaises(ValueError):
            git_tree(self.root, 'HEAD')


class ArtifactTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.apk = Path(self.tmp.name) / 'synthetic.apk'
        self.snapshot = {'assets/whats-new.json': b'current', 'assets/whats-new-history/index.json': b'index', 'assets/whats-new-history/1.0.0.json': b'old'}

    def write_zip(self, entries):
        with ZipFile(self.apk, 'w') as z:
            for name, raw in entries:
                z.writestr(name, raw)
            z.writestr('classes.dex', b'not a real APK')

    def test_identical_catalogs(self):
        self.write_zip(self.snapshot.items())
        verify_catalog_assets(self.apk, self.snapshot)

    def test_missing_changed_and_extra_assets_rejected(self):
        variants = [
            dict(list(self.snapshot.items())[:-1]),
            {**self.snapshot, 'assets/whats-new.json': b'fixture'},
            {**self.snapshot, 'assets/whats-new-history/0.0.0.json': b'stale'},
        ]
        for entries in variants:
            self.write_zip(entries.items())
            with self.assertRaises(ValueError):
                verify_catalog_assets(self.apk, self.snapshot)

    def test_duplicate_asset_rejected(self):
        import warnings
        with warnings.catch_warnings():
            warnings.simplefilter('ignore', UserWarning)
            self.write_zip([*self.snapshot.items(), ('assets/whats-new.json', b'current')])
        with self.assertRaises(ValueError):
            verify_catalog_assets(self.apk, self.snapshot)


if __name__ == '__main__':
    unittest.main()
