import copy
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from release_continuity import digest, encode_json
from release_continuity_gate import official_inventory, resolve_snapshot, stage_snapshot, verify_stage, verify_localized_resources
from release_continuity_integrity import APPROVAL, NOTES, catalog_path, git_tree, source_fingerprint
from sync_app_changelog import android_string_xml
from test_release_continuity import catalog, notes, CURRENT

OLD = '9.0.11'


def release(version=OLD):
    return {'tag_name': 'v' + version, 'draft': False, 'prerelease': False,
            'published_at': '2026-01-01T00:00:00Z', 'id': 1,
            'assets': [{'id': 2, 'name': 'Miyorare-v' + version + '.apk', 'state': 'uploaded',
                        'content_type': 'application/vnd.android.package-archive', 'digest': 'sha256:' + 'a' * 64}]}


class InventoryTests(unittest.TestCase):
    def test_pagination_and_nonofficial_records(self):
        other = {**release(), 'tag_name': 'miyorare-sources-v1.0.0'}
        draft = {**release(), 'draft': True}
        prerelease = {**release(), 'prerelease': True}
        no_apk = {**release(), 'assets': []}
        self.assertEqual(list(official_inventory([[other, draft], [prerelease, no_apk, release()]])), [OLD])

    def test_ambiguous_and_missing_digest_fail_closed(self):
        for field, value in [('name', 'test.apk'), ('digest', None), ('state', 'new')]:
            bad = release()
            bad['assets'][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                official_inventory([[bad]])
        with self.assertRaises(ValueError):
            official_inventory([[release()], [release()]])


class GateTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.git('init', '-q')
        self.git('config', 'user.name', 'Synthetic Test')
        self.git('config', 'user.email', 'test@example.invalid')
        self.write('.gitignore', b'/build\n')
        scripts = Path(__file__).resolve().parent
        for name in ('release_continuity_gate.py', 'release_continuity.py',
                     'release_continuity_integrity.py', 'sync_app_changelog.py'):
            self.write('.github/scripts/' + name, (scripts / name).read_bytes())
        self.write('app.kt', b'code')
        self.write(NOTES, b'previous notes')
        self.old = encode_json(catalog(OLD))
        self.current = encode_json(catalog(CURRENT))
        self.write(catalog_path(OLD), self.old)
        self.base = self.commit()
        self.pages = [[release()]]
        self.approved = {'schemaVersion': 1, 'version': CURRENT, 'auditedSourceSha': self.base,
                         'sourceFingerprint': source_fingerprint(git_tree(self.root, self.base), {NOTES, APPROVAL, catalog_path(CURRENT)}),
                         'notesSha256': digest(notes()), 'catalogSha256': {OLD: digest(self.old), CURRENT: digest(self.current)},
                         'changedVersions': [CURRENT], 'inventory': official_inventory(self.pages),
                         'signingCertificateSha256': 'b' * 64}
        self.write(NOTES, notes())
        self.write(catalog_path(CURRENT), self.current)
        self.raw = encode_json(self.approved)
        self.write(APPROVAL, self.raw)
        self.head = self.commit()

    def git(self, *args):
        return subprocess.check_output(['git', '-C', str(self.root), *args]).decode().strip()

    def write(self, path, raw):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(raw)

    def commit(self):
        self.git('add', '-A')
        self.git('commit', '-qm', 'synthetic')
        return self.git('rev-parse', 'HEAD')

    def resolve(self, head=None, approval=None, pages=None):
        return resolve_snapshot(self.root, head or self.head, CURRENT,
                                digest(self.raw) if approval is None else approval,
                                self.pages if pages is None else pages)

    def prepare_cli(self):
        self.write('build/inventory.json', encode_json(self.pages))
        env = os.environ.copy()
        env.pop('PYTHONDONTWRITEBYTECODE', None)
        env.pop('PYTHONPYCACHEPREFIX', None)
        return subprocess.run(
            [sys.executable, '.github/scripts/release_continuity_gate.py', 'prepare',
             '--source', self.head, '--version', CURRENT, '--version-code', '123',
             '--approval-sha256', digest(self.raw), '--inventory', 'build/inventory.json',
             '--stage', 'build/rc'],
            cwd=self.root, env=env, capture_output=True, text=True,
        )

    def test_prepare_cli_does_not_dirty_clean_checkout(self):
        self.assertEqual(self.git('status', '--porcelain'), '')
        result = self.prepare_cli()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertFalse((self.root / '.github/scripts/__pycache__').exists())
        self.assertEqual((self.root / 'build/rc/stable-release-notes.md').read_bytes(), notes())

    def test_prepare_cli_rejects_existing_untracked_files(self):
        for path in ('.github/scripts/unexpected.bin', '.github/scripts/__pycache__/unexpected.pyc'):
            with self.subTest(path=path):
                self.write(path, b'untracked')
                result = self.prepare_cli()
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('Unexpected untracked files in release checkout', result.stderr)
                self.assertFalse((self.root / 'build/rc').exists())
                (self.root / path).unlink()

    def test_content_only_approved_snapshot_and_stage(self):
        snapshot, approved = self.resolve()
        self.assertEqual(approved, self.approved)
        self.assertEqual(snapshot['stable-release-notes.md'], notes())
        stage = self.root / 'build/rc'
        stage_snapshot(self.root, stage, snapshot)
        verify_stage(stage, snapshot)
        self.assertEqual((self.root / 'app/src/main/assets/whats-new.json').read_bytes(), self.current)
        self.assertEqual((self.root / catalog_path(OLD)).read_bytes(), self.old)
        with self.assertRaises(ValueError):
            stage_snapshot(self.root, stage, snapshot)
        (stage / 'stable-release-notes.md').write_bytes(b'tampered')
        with self.assertRaises(ValueError):
            verify_stage(stage, snapshot)

    def test_wrong_approval_and_new_source_rejected(self):
        for invalid in ('', 'f' * 64):
            with self.assertRaises(ValueError):
                self.resolve(approval=invalid)
        self.write('app.kt', b'new code')
        with self.assertRaises(ValueError):
            self.resolve(head=self.commit())

    def test_historical_asset_change_invalidates(self):
        changed = copy.deepcopy(self.pages)
        changed[0][0]['assets'][0]['digest'] = 'sha256:' + 'c' * 64
        with self.assertRaises(ValueError):
            self.resolve(pages=changed)

    def test_historical_catalog_cannot_disappear(self):
        (self.root / catalog_path(OLD)).unlink()
        with self.assertRaises(ValueError):
            self.resolve(head=self.commit())

    def test_stale_release_assets_fail_before_stage(self):
        snapshot, _ = self.resolve()
        self.write('app/src/release/assets/whats-new.json', b'leftover')
        stage = self.root / 'build/rc'
        with self.assertRaises(ValueError):
            stage_snapshot(self.root, stage, snapshot)
        self.assertFalse(stage.exists())

    def test_worktree_notes_do_not_replace_approved_snapshot(self):
        self.write(NOTES, b'uncommitted')
        self.assertEqual(self.resolve()[0]['stable-release-notes.md'], notes())


@unittest.skipUnless(all(os.environ.get(k) for k in ('MIYORARE_AAPT2', 'MIYORARE_APKANALYZER', 'MIYORARE_ANDROID_JAR')),
                     'Android SDK packaging tools not configured')
class CompiledResourceTests(unittest.TestCase):
    def test_compiled_bilingual_resource_readback(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            en = 'English "quoted" & <text>\nSecond line'
            id_ = 'Indonesia "kutipan" & <teks>\nBaris kedua'
            for locale, body in [('values', en), ('values-in', id_)]:
                path = root / 'res' / locale / 'changelog_current.xml'
                path.parent.mkdir(parents=True)
                path.write_bytes(android_string_xml(body))
            manifest = root / 'AndroidManifest.xml'
            manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="org.noirero.miyorare"><application /></manifest>')
            compiled, apk = root / 'compiled.zip', root / 'synthetic.apk'
            subprocess.run([os.environ['MIYORARE_AAPT2'], 'compile', '--dir', str(root / 'res'), '-o', str(compiled)], check=True)
            subprocess.run([os.environ['MIYORARE_AAPT2'], 'link', '-I', os.environ['MIYORARE_ANDROID_JAR'],
                            '--manifest', str(manifest), '-o', str(apk), str(compiled)], check=True)
            verify_localized_resources(os.environ['MIYORARE_APKANALYZER'], apk, en, id_)
            with self.assertRaises(ValueError):
                verify_localized_resources(os.environ['MIYORARE_APKANALYZER'], apk, en, 'wrong')


if __name__ == '__main__':
    unittest.main()
