"""Credential-free evidence bridge tests using actual disposable Git bundles."""
import copy
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from zipfile import ZipFile

from release_approval_evidence import (
    OWNER, REPOSITORY, THREAD, LIMITS, export_evidence, file_digest, prepare_offline,
    public_inventory, request_binding, restore_evidence,
)
from prepare_release_approval import prepare
from release_continuity import digest, encode_json
from release_continuity_gate import official_inventory, parse_json
from release_continuity_integrity import APPROVAL, NOTES, catalog_path
from test_release_continuity import CURRENT, catalog, notes
from test_release_continuity_gate import OLD, release


class EvidenceBridgeTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.repo = self.root / 'source'
        self.git('init', '-q', '-b', 'main', str(self.repo), cwd=self.root)
        self.git('config', 'user.name', 'Synthetic Test')
        self.git('config', 'user.email', 'test@example.invalid')
        self.write('app.kt', b'public source')
        self.write(NOTES, b'previous notes')
        self.write(catalog_path(OLD), encode_json(catalog(OLD)))
        self.base = self.commit()
        self.git('checkout', '-qb', 'unrelated')
        self.write('unrelated.txt', b'unrelated branch')
        self.unrelated = self.commit()
        self.git('checkout', '-q', 'main')
        self.write('app.kt', b'new public source')
        self.head = self.commit()
        self.tree = self.git('rev-parse', 'HEAD^{tree}')
        self.env = {'GITHUB_EVENT_NAME': 'issue_comment', 'GITHUB_REPOSITORY': REPOSITORY,
                    'GITHUB_REF': 'refs/heads/main', 'GITHUB_ACTOR': OWNER,
                    'GITHUB_TRIGGERING_ACTOR': OWNER, 'GITHUB_RUN_ATTEMPT': '1',
                    'GITHUB_WORKFLOW_SHA': self.head, 'GITHUB_RUN_ID': '42'}
        self.event = {'action': 'created', 'repository': {'full_name': REPOSITORY, 'private': False,
                      'default_branch': 'main', 'owner': {'login': OWNER}},
                      'sender': {'login': OWNER}, 'issue': {'number': THREAD, 'pull_request': {}},
                      'comment': {'id': 17, 'user': {'login': OWNER}, 'author_association': 'OWNER',
                                  'body': '/release-prepare-source ' + self.head + ' ' + 'a' * 32}}
        self.binding = request_binding(self.event, self.env)
        public = {**release(), 'body': 'not required in export'}
        hidden = {**release('0.0.1'), 'draft': True, 'body': 'UNPUBLISHED_FIXTURE_SENTINEL'}
        self.pages = [[hidden], [public]]
        self.baseline = {'tag': 'v' + OLD, 'sourceSha': self.base, **official_inventory(self.pages)[OLD]}
        self.draft = {NOTES: notes(), catalog_path(CURRENT): encode_json(catalog(CURRENT))}

    def git(self, *args, cwd=None):
        return subprocess.check_output(['git', '-C', str(cwd or self.repo), *args]).decode().strip()

    def write(self, path, raw):
        target = self.repo / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(raw)

    def commit(self):
        self.git('add', '-A')
        self.git('commit', '-qm', 'synthetic')
        return self.git('rev-parse', 'HEAD')

    def exported(self):
        out = self.root / 'export'
        with mock.patch('release_approval_evidence.live_inputs', return_value=(self.pages, self.baseline)):
            export_evidence(self.repo, out, self.binding)
        archive = self.root / 'artifact.zip'
        with ZipFile(archive, 'w') as z:
            for name in LIMITS:
                z.write(out / name, name)
        receipt = {'schemaVersion': 1, 'binding': self.binding, 'sourceTreeSha': self.tree, 'freshMainSha': self.head,
                   'freshPages': self.pages, 'freshBaseline': self.baseline,
                   'artifactSha256': file_digest(archive), 'runEvidenceReference': 'Synthetic external receipt'}
        return archive, receipt

    def restore(self, archive, receipt):
        root = Path(tempfile.mkdtemp(dir=self.root))
        return restore_evidence(archive, receipt, root)

    def test_request_rejects_wrong_actor_ref_thread_rerun_and_shell(self):
        for key, value in [('GITHUB_ACTOR', 'other'), ('GITHUB_TRIGGERING_ACTOR', 'other'),
                           ('GITHUB_REF', 'refs/heads/other'), ('GITHUB_RUN_ATTEMPT', '2'),
                           ('GITHUB_WORKFLOW_SHA', '0' * 40)]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                request_binding(self.event, {**self.env, key: value})
        for path, value in [(('issue', 'number'), 999), (('comment', 'author_association'), 'MEMBER'),
                            (('comment', 'body'), self.event['comment']['body'] + '\n$(id)'),
                            (('repository', 'private'), True)]:
            event = copy.deepcopy(self.event)
            event[path[0]][path[1]] = value
            with self.subTest(path=path), self.assertRaises(ValueError):
                request_binding(event, self.env)

    def test_public_inventory_minimized_and_native_equivalent(self):
        public = public_inventory(self.pages)
        self.assertEqual(official_inventory(public), official_inventory(self.pages))
        raw = encode_json(public)
        self.assertNotIn(b'UNPUBLISHED_FIXTURE_SENTINEL', raw)
        self.assertNotIn(b'not required in export', raw)
        self.assertEqual(public_inventory(public), public)

    def test_native_bundle_exact_ancestry_no_unrelated_branch_or_source_write(self):
        before = (self.git('status', '--porcelain'), self.git('show-ref'), self.git('count-objects', '-v'))
        archive, receipt = self.exported()
        self.assertEqual(before, (self.git('status', '--porcelain'), self.git('show-ref'),
                                  self.git('count-objects', '-v')))
        repo, pages, baseline = self.restore(archive, receipt)
        self.assertEqual(self.git('rev-parse', 'HEAD', cwd=repo), self.head)
        self.assertEqual(self.git('rev-parse', 'HEAD^{tree}', cwd=repo), self.tree)
        self.assertEqual(baseline, self.baseline)
        self.assertEqual(official_inventory(pages), official_inventory(self.pages))
        with self.assertRaises(subprocess.CalledProcessError):
            self.git('cat-file', '-e', self.unrelated, cwd=repo)

    def test_stale_source_inventory_baseline_and_identity_fail_closed(self):
        archive, receipt = self.exported()
        pages = copy.deepcopy(self.pages)
        pages[1][0]['assets'][0]['digest'] = 'sha256:' + 'c' * 64
        for overrides in ({'freshMainSha': '0' * 40}, {'freshPages': pages},
                          {'freshBaseline': {**self.baseline, 'sourceSha': self.head}},
                          {'sourceTreeSha': '0' * 40}, {'artifactSha256': '0' * 64},
                          {'binding': {**self.binding, 'requestId': 'b' * 32}},
                          {'runEvidenceReference': ''}):
            with self.subTest(overrides=overrides.keys()), self.assertRaises(ValueError):
                self.restore(archive, {**receipt, **overrides})

    def test_export_rejects_live_drift_before_completion(self):
        altered = copy.deepcopy(self.pages)
        altered[1][0]['assets'][0]['digest'] = 'sha256:' + 'c' * 64
        output = self.root / 'drift'
        with mock.patch('release_approval_evidence.live_inputs',
                        side_effect=[(self.pages, self.baseline), (altered, self.baseline)]):
            with self.assertRaisesRegex(ValueError, 'changed during export'):
                export_evidence(self.repo, output, self.binding)
        self.assertFalse((output / 'evidence.json').exists())

    def test_archive_extra_member_and_tampered_payload_rejected(self):
        archive, receipt = self.exported()
        with ZipFile(archive, 'a') as z:
            z.writestr('../outside', b'no')
        with self.assertRaises(ValueError):
            self.restore(archive, {**receipt, 'artifactSha256': file_digest(archive)})
        self.assertFalse((self.root / 'outside').exists())
        with ZipFile(archive, 'w') as z:
            for name in LIMITS:
                raw = (self.root / 'export' / name).read_bytes()
                z.writestr(name, raw + b'x' if name == 'source.bundle' else raw)
        with self.assertRaisesRegex(ValueError, 'member digest'):
            self.restore(archive, {**receipt, 'artifactSha256': file_digest(archive)})

    def test_offline_cli_fixture_native_deterministic_review(self):
        archive, receipt = self.exported()
        receipt_path = self.root / 'receipt.json'
        receipt_path.write_bytes(encode_json(receipt))
        draft = self.root / 'draft'
        draft.mkdir()
        (draft / 'release-notes.md').write_bytes(self.draft[NOTES])
        (draft / (CURRENT + '.json')).write_bytes(self.draft[catalog_path(CURRENT)])
        context = self.root / 'context.md'
        context.write_text('Synthetic source delta', encoding='utf-8')
        outputs = [self.root / 'review-a', self.root / 'review-b']
        for out in outputs:
            result = subprocess.run([
                sys.executable, str(Path(__file__).with_name('release_approval_evidence.py')),
                'prepare', '--archive', str(archive), '--receipt', str(receipt_path), '--output', str(out),
                '--fixture', '--version', CURRENT, '--signer-sha256', 'b' * 64,
                '--signer-evidence', 'synthetic certificate', '--review-context', str(context),
                '--draft-dir', str(draft),
            ], capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            report = parse_json((out / 'review.json').read_bytes())
            self.assertTrue(report['fixture'])
            self.assertEqual(report['status'], 'PROPOSED_NOT_APPROVED')
            self.assertEqual(report['nativeCandidateValidation'], 'PASS')
            self.assertEqual(report['manifestSha256'], digest((out / 'proposed' / APPROVAL).read_bytes()))
            self.assertTrue(parse_json((out / 'evidence-receipt.json').read_bytes())['postPreparationRefreshRequired'])
        def files(root):
            return {str(p.relative_to(root)): p.read_bytes() for p in root.rglob('*') if p.is_file()}
        self.assertEqual(files(outputs[0]), files(outputs[1]))
        self.assertFalse((self.repo / APPROVAL).exists())
        self.assertEqual(self.git('rev-parse', 'HEAD'), self.head)

    def test_offline_renewal_preserves_approved_bytes_and_ancestry(self):
        initial = prepare(self.repo, self.head, CURRENT, self.pages, 'b' * 64,
                          'synthetic signer', 'synthetic full review', draft=self.draft, fixture=True)
        for p, raw in initial.items():
            if p.startswith('proposed/'):
                self.write(p.removeprefix('proposed/'), raw)
        prior = self.commit()
        prior_digest = digest(initial['proposed/' + APPROVAL])
        self.write('app.kt', b'corrective public source')
        self.head = self.commit()
        self.tree = self.git('rev-parse', 'HEAD^{tree}')
        self.binding = {**self.binding, 'auditedSourceSha': self.head, 'workflowSha': self.head}
        archive, receipt = self.exported()
        args = dict(fixture=True, version=CURRENT, signer='b' * 64, signer_evidence='synthetic signer',
                    review_context='synthetic renewal', prior_source=prior, prior_digest=prior_digest,
                    prior_evidence='synthetic independent prior approval')
        output = self.root / 'renewal'
        prepare_offline(archive, receipt, output, **args)
        report = parse_json((output / 'review.json').read_bytes())
        self.assertEqual(report['actualDelta'], [APPROVAL])
        self.assertEqual(report['mode'], 'manifest_only_renewal')
        self.assertEqual(report['priorApprovalSha256'], prior_digest)
        self.assertEqual((output / 'content' / 'release-notes.md').read_bytes(), initial['content/release-notes.md'])
        self.assertEqual((output / 'content' / (CURRENT + '.json')).read_bytes(), initial['content/' + CURRENT + '.json'])
        invalid = self.root / 'bad-renewal'
        with self.assertRaises(ValueError):
            prepare_offline(archive, receipt, invalid, **{**args, 'prior_digest': '0' * 64})
        self.assertFalse(invalid.exists())

    def test_offline_native_negative_content(self):
        archive, receipt = self.exported()
        output = self.root / 'invalid'
        with self.assertRaises(ValueError):
            prepare_offline(archive, receipt, output, fixture=True, version=CURRENT,
                            signer='b' * 64, signer_evidence='synthetic', review_context='fixture',
                            draft={**self.draft, NOTES: b'invalid notes'})
        self.assertFalse(output.exists())


if __name__ == '__main__':
    unittest.main()
