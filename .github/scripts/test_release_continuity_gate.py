import copy
import os
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from pathlib import Path

from release_continuity import digest, encode_json
import release_continuity_gate as gate
from release_continuity_gate import official_inventory, resolve_snapshot, stage_snapshot, verify_stage, verify_localized_resources, localized_dump_values
from release_continuity_integrity import APPROVAL, NOTES, catalog_path, git_tree, source_fingerprint
from sync_app_changelog import android_string_xml, split_notes
from test_release_continuity import catalog, notes, CURRENT

OLD = '9.0.11'


def release(version=OLD):
    return {'tag_name': 'v' + version, 'draft': False, 'prerelease': False,
            'published_at': '2026-01-01T00:00:00Z', 'id': 1,
            'assets': [{'id': 2, 'name': 'Miyorare-v' + version + '.apk', 'state': 'uploaded',
                        'content_type': 'application/vnd.android.package-archive', 'digest': 'sha256:' + 'a' * 64}]}


class SigningConsumerTests(unittest.TestCase):
    def test_stable_consumer_requires_verified_signer(self):
        expected = 'ab' * 32
        approval = {'version': CURRENT, 'signingCertificateSha256': expected}
        snapshot = {'stable-release-notes.md': notes()}
        apk = Path('probe.apk')
        output = f'Number of signers: 1\nV9.1 Signer: certificate SHA-256 digest: {expected}\n'.encode()
        with mock.patch.object(gate, 'verify_catalog_assets'), \
                mock.patch.object(gate, 'analyzer_value', side_effect=[gate.PACKAGE, CURRENT, '123']), \
                mock.patch.object(gate, 'verify_localized_resources'), \
                mock.patch.object(subprocess, 'check_output', return_value=output) as command:
            gate.verify_apk(apk, snapshot, approval, '123', 'analyzer', 'apksigner', 'aapt2')
            command.assert_called_once_with(['apksigner', 'verify', '--verbose', '--print-certs', str(apk)],
                                            stderr=subprocess.PIPE)
        failure = subprocess.CalledProcessError(1, ['apksigner', 'verify'], output=output)
        with mock.patch.object(gate, 'verify_catalog_assets'), \
                mock.patch.object(gate, 'analyzer_value', side_effect=[gate.PACKAGE, CURRENT, '123']), \
                mock.patch.object(gate, 'verify_localized_resources'), \
                mock.patch.object(subprocess, 'check_output', side_effect=[failure, b'0.9\n']), \
                mock.patch('sys.stderr'):
            with self.assertRaises(subprocess.CalledProcessError):
                gate.verify_apk(apk, snapshot, approval, '123', 'analyzer', 'apksigner', 'aapt2')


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

    def renewal(self, audited, **overrides):
        renewed = {**copy.deepcopy(self.approved), 'auditedSourceSha': audited,
                   'sourceFingerprint': source_fingerprint(git_tree(self.root, audited), {NOTES, APPROVAL}),
                   'changedVersions': []}
        renewed.update(overrides)
        return renewed

    def commit_renewal(self, renewed):
        raw = encode_json(renewed)
        self.write(APPROVAL, raw)
        return self.commit(), digest(raw)

    def test_manifest_only_reapproval_after_source_change(self):
        original, _ = self.resolve()
        for code in (b'corrective source', b'next corrective source'):
            self.write('app.kt', code)
            audited = self.commit()
            renewed = self.renewal(audited)
            head, approval_digest = self.commit_renewal(renewed)
            snapshot, approval = self.resolve(head=head, approval=approval_digest)
            self.assertEqual(snapshot, original)
            self.assertEqual(approval, renewed)
            with self.assertRaisesRegex(ValueError, 'Approval manifest digest mismatch'):
                self.resolve(head=head)
        self.head, self.raw = head, encode_json(renewed)
        result = self.prepare_cli()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual((self.root / 'build/rc/stable-release-notes.md').read_bytes(), notes())

    def test_manifest_only_reapproval_rejects_unapproved_delta(self):
        self.write('app.kt', b'corrective source')
        audited = self.commit()
        for path, raw in ((NOTES, notes() + b'\n'), (catalog_path(CURRENT), self.current + b'\n'),
                          (catalog_path(OLD), self.old + b'\n'), (catalog_path(OLD), None),
                          ('app.kt', b'unapproved source')):
            with self.subTest(path=path, raw=raw):
                self.git('reset', '--hard', audited)
                renewed = self.renewal(audited)
                if raw is None:
                    (self.root / path).unlink()
                else:
                    self.write(path, raw)
                if path == NOTES:
                    renewed['notesSha256'] = digest(raw)
                elif path == catalog_path(CURRENT):
                    renewed['catalogSha256'][CURRENT] = digest(raw)
                elif path == catalog_path(OLD) and raw is not None:
                    renewed['catalogSha256'][OLD] = digest(raw)
                head, approval_digest = self.commit_renewal(renewed)
                with self.assertRaisesRegex(ValueError, 'Manifest-only reapproval requires only the approval manifest to change'):
                    self.resolve(head=head, approval=approval_digest)

    def test_manifest_only_reapproval_requires_existing_valid_manifest(self):
        for prior in (None, {}, {**self.approved, 'schemaVersion': True},
                      {**self.approved, 'sourceFingerprint': 'f' * 64}):
            with self.subTest(prior=prior):
                self.git('reset', '--hard', self.head)
                if prior is None:
                    (self.root / APPROVAL).unlink()
                else:
                    self.write(APPROVAL, encode_json(prior))
                audited = self.commit()
                head, approval_digest = self.commit_renewal(self.renewal(audited))
                with self.assertRaises(ValueError):
                    self.resolve(head=head, approval=approval_digest)

    def test_manifest_only_reapproval_rejects_changed_binding(self):
        self.write('app.kt', b'corrective source')
        audited = self.commit()
        for overrides in ({'signingCertificateSha256': 'c' * 64},
                          {'notesSha256': 'c' * 64}, {'catalogSha256': {CURRENT: 'c' * 64}},
                          {'inventory': {}}, {'sourceFingerprint': 'c' * 64}):
            with self.subTest(overrides=overrides):
                self.git('reset', '--hard', audited)
                head, approval_digest = self.commit_renewal(self.renewal(audited, **overrides))
                with self.assertRaises(ValueError):
                    self.resolve(head=head, approval=approval_digest)

    def test_manifest_only_reapproval_rejects_preexisting_content_drift(self):
        # Rebinding after a content change in the audited baseline is not an editorial approval.
        self.write(NOTES, notes() + b'\n')
        audited = self.commit()
        for overrides in ({}, {'notesSha256': digest(notes() + b'\n')}):
            with self.subTest(overrides=overrides):
                self.git('reset', '--hard', audited)
                head, approval_digest = self.commit_renewal(self.renewal(audited, **overrides))
                with self.assertRaises(ValueError):
                    self.resolve(head=head, approval=approval_digest)

    def test_nonempty_changed_versions_still_require_actual_current_delta(self):
        self.write('app.kt', b'corrective source')
        audited = self.commit()
        for changed in ([OLD], [CURRENT]):
            with self.subTest(changed=changed):
                self.git('reset', '--hard', audited)
                allowed = {NOTES, APPROVAL, *(catalog_path(v) for v in changed)}
                renewed = self.renewal(audited, changedVersions=changed,
                                       sourceFingerprint=source_fingerprint(git_tree(self.root, audited), allowed))
                head, approval_digest = self.commit_renewal(renewed)
                with self.assertRaises(ValueError):
                    self.resolve(head=head, approval=approval_digest)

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


class LocalizedDumpTests(unittest.TestCase):
    HEADER = ('Binary APK\nPackage name=org.noirero.miyorare id=7f\n'
              '  type string id=01 entryCount=1\n'
              '    resource 0x7f010000 string/changelog_current_body\n')

    def test_exact_values_and_boundaries(self):
        raw = (self.HEADER + '      () "🚀 "quoted" & <text>\n\n      \t  second 🐞  "\n'
               '      (in) "Indonesia ✨"\n'
               '    resource 0x7f010001 string/other\n      () "unrelated"\n')
        self.assertEqual(localized_dump_values(raw),
                         {'default': '🚀 "quoted" & <text>\n\n\t  second 🐞  ', 'in': 'Indonesia ✨'})

    def test_reject_missing_ambiguous_or_malformed_dump(self):
        valid = self.HEADER + '      () "English"\n      (in) "Indonesia"\n'
        for raw in (valid.replace('org.noirero.miyorare', 'other'),
                    valid.replace('string/changelog_current_body', 'string/other'),
                    valid + self.HEADER,
                    valid + '      (in) "duplicate"\n',
                    valid + '    resource 0x7f010001 string/changelog_current_body\n',
                    valid.replace('English"', 'English'),
                    valid.replace('English"', 'English"\nwrong indentation'),
                    self.HEADER):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                localized_dump_values(raw)


@unittest.skipUnless(all(os.environ.get(k) for k in ('MIYORARE_AAPT2', 'MIYORARE_APKANALYZER', 'MIYORARE_ANDROID_JAR')),
                     'Android SDK packaging tools not configured')
class CompiledResourceTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.aapt2 = os.environ['MIYORARE_AAPT2']
        self.analyzer = os.environ['MIYORARE_APKANALYZER']

    def compile(self, en, id_, name='changelog_current_body'):
        root = self.root
        for locale, body in [('values', en), ('values-in', id_)]:
            if body is None:
                continue
            path = root / 'res' / locale / 'changelog_current.xml'
            path.parent.mkdir(parents=True)
            path.write_bytes(android_string_xml(body).replace(b'changelog_current_body', name.encode()))
        manifest = root / 'AndroidManifest.xml'
        manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="org.noirero.miyorare"><application /></manifest>')
        compiled, apk = root / 'compiled.zip', root / 'synthetic.apk'
        subprocess.run([self.aapt2, 'compile', '--dir', str(root / 'res'), '-o', str(compiled)], check=True)
        subprocess.run([self.aapt2, 'link', '-I', os.environ['MIYORARE_ANDROID_JAR'],
                        '--manifest', str(manifest), '-o', str(apk), str(compiled)], check=True)
        return apk

    def verify(self, apk, en, id_):
        verify_localized_resources(self.analyzer, self.aapt2, apk, en, id_)

    def test_compiled_bilingual_resource_readback(self):
        en = 'English "quoted" & <text>\n\n  Second line 🚀 ✨'
        id_ = 'Indonesia "kutipan" & <teks>\nBaris kedua 🐞'
        apk = self.compile(en, id_)
        self.verify(apk, en, id_)
        for wrong_en, wrong_id in [(en + ' ', id_), (en, 'wrong'), (en.replace('🚀', '\ufffd\ufffd'), id_)]:
            with self.subTest(en=wrong_en, id=wrong_id), self.assertRaises(ValueError):
                self.verify(apk, wrong_en, wrong_id)

    def test_actual_approved_v1430_readback(self):
        # Frozen reproduction from production run 46538330762, not a live release input.
        raw = (Path(__file__).parent / 'fixtures' / 'release-notes-v1.4.30.md').read_bytes()
        self.assertEqual(digest(raw), 'd032287bb35480aba6ef8afe1da8d7d36e7c3293fa63a8585fe2f329ca1bd7c2')
        en, id_ = split_notes(raw.decode('utf-8'), '1.4.30')
        apk = self.compile(en, id_)
        self.verify(apk, en, id_)

    def test_missing_locale_rejected(self):
        apk = self.compile('English 🚀', None)
        with self.assertRaises(ValueError):
            self.verify(apk, 'English 🚀', 'Indonesia 🐞')

    def test_missing_resource_rejected(self):
        apk = self.compile('English 🚀', 'Indonesia 🐞', name='other_body')
        with self.assertRaises(ValueError):
            self.verify(apk, 'English 🚀', 'Indonesia 🐞')

if __name__ == '__main__':
    unittest.main()
