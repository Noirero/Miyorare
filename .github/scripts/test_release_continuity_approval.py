"""Native, credential-free review preparation tests with temporary Git objects."""
import copy
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

from prepare_release_approval import prepare, write_review, live_inputs
from release_continuity import digest, encode_json
from release_continuity_gate import parse_json, resolve_snapshot
from release_continuity_integrity import APPROVAL, NOTES, catalog_path
from test_release_continuity import CURRENT, catalog, notes
from test_release_continuity_gate import OLD, release


class ApprovalPreparationTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.repo = self.root / 'repo'
        self.repo.mkdir()
        self.git('init', '-q')
        self.git('config', 'user.name', 'Synthetic Test')
        self.git('config', 'user.email', 'test@example.invalid')
        self.write('app.kt', b'old code')
        self.write(NOTES, b'old notes')
        self.write(catalog_path(OLD), encode_json(catalog(OLD)))
        self.base = self.commit()
        self.pages = [[release()]]
        self.signer = 'b' * 64
        self.draft = {NOTES: notes(), catalog_path(CURRENT): encode_json(catalog(CURRENT))}

    def git(self, *args):
        return subprocess.check_output(['git', '-C', str(self.repo), *args]).decode().strip()

    def write(self, path, raw):
        file = self.repo / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_bytes(raw)

    def commit(self):
        self.git('add', '-A')
        self.git('commit', '-qm', 'synthetic')
        return self.git('rev-parse', 'HEAD')

    def prepare(self, audited, **kwargs):
        args = dict(version=CURRENT, pages=self.pages, signer=self.signer,
                    signer_evidence='synthetic independently supplied certificate',
                    review_context='Synthetic delta and no gaps', fixture=True)
        args.update(kwargs)
        return prepare(self.repo, audited, **args)

    def apply_fixture(self, files):
        for p, raw in files.items():
            if p.startswith('proposed/'):
                self.write(p.removeprefix('proposed/'), raw)
        return self.commit()

    def approved_fixture(self):
        package = self.prepare(self.base, draft=self.draft)
        prior_source = self.apply_fixture(package)
        prior_digest = parse_json(package['review.json'])['manifestSha256']
        self.write('app.kt', b'corrective code')
        audited = self.commit()
        return audited, dict(prior_source=prior_source, prior_digest=prior_digest,
                             prior_evidence='synthetic owner approved exact digest')

    def assert_native_acceptance(self, package, audited):
        report = parse_json(package['review.json'])
        self.assertEqual(report['status'], 'PROPOSED_NOT_APPROVED')
        self.assertEqual(report['auditedSourceSha'], audited)
        candidate = self.apply_fixture(package)
        self.assertEqual(self.git('rev-parse', candidate + '^{tree}'), report['proposedTreeSha'])
        _, manifest = resolve_snapshot(self.repo, candidate, CURRENT, report['manifestSha256'], self.pages)
        self.assertEqual(manifest, parse_json(package['proposed/' + APPROVAL]))

    def test_full_draft_deterministic_native_readback_and_no_source_write(self):
        # Dirty worktree deliberately disagrees with immutable audited source.
        self.write(catalog_path(OLD), b'not approved working tree bytes')
        before = self.git('status', '--porcelain')
        refs = self.git('show-ref')
        objects = self.git('count-objects', '-v')
        a = self.prepare(self.base, draft=self.draft)
        b = self.prepare(self.base, draft=dict(reversed(list(self.draft.items()))))
        self.assertEqual(a, b)
        self.assertEqual(self.git('status', '--porcelain'), before)
        self.assertEqual(self.git('show-ref'), refs)
        self.assertEqual(self.git('count-objects', '-v'), objects)
        self.assertEqual(a['content/' + OLD + '.json'], encode_json(catalog(OLD)))
        self.write(catalog_path(OLD), encode_json(catalog(OLD)))
        self.assert_native_acceptance(a, self.base)

    def test_renewal_deterministic_native_readback(self):
        audited, prior = self.approved_fixture()
        a = self.prepare(audited, **prior)
        b = self.prepare(audited, **prior)
        self.assertEqual(a, b)
        report = parse_json(a['review.json'])
        self.assertEqual(report['mode'], 'manifest_only_renewal')
        self.assertEqual(report['actualDelta'], [APPROVAL])
        self.assertEqual(report['changedVersions'], [])
        self.assertEqual(report['sourceDeltaSincePriorApproval'], ['app.kt'])
        self.assertEqual(report['priorApprovalSha256'], prior['prior_digest'])
        self.assert_native_acceptance(a, audited)

    def test_renewal_rejects_changed_binding_and_missing_evidence(self):
        audited, prior = self.approved_fixture()
        altered = copy.deepcopy(self.pages)
        altered[0][0]['assets'][0]['digest'] = 'sha256:' + 'c' * 64
        for overrides in (
            {'signer': 'c' * 64}, {'pages': altered}, {'version': OLD},
            {'prior_digest': 'f' * 64}, {'prior_evidence': ''}, {'signer_evidence': ''},
        ):
            with self.subTest(overrides=overrides), self.assertRaises(ValueError):
                self.prepare(audited, **{**prior, **overrides})

    def test_renewal_rejects_committed_notes_catalog_archive_and_manifest_drift(self):
        audited, prior = self.approved_fixture()
        for path, raw in (
            (NOTES, notes() + b'\n'), (catalog_path(CURRENT), b'changed'),
            (catalog_path(OLD), b'changed'), (catalog_path('0.0.1'), b'extra history'),
            (APPROVAL, b'{}'),
        ):
            with self.subTest(path=path):
                self.git('reset', '--hard', audited)
                self.write(path, raw)
                changed = self.commit()
                with self.assertRaises(ValueError):
                    self.prepare(changed, **prior)

    def test_renewal_rejects_nonancestor(self):
        _, prior = self.approved_fixture()
        self.git('checkout', '--detach', self.base)
        self.write('app.kt', b'different history')
        diverged = self.commit()
        with self.assertRaisesRegex(ValueError, 'ancestry'):
            self.prepare(diverged, **prior)

    def test_full_rejects_unapproved_paths_and_invalid_content(self):
        for draft in (
            {**self.draft, 'app.kt': b'not content'},
            {NOTES: notes()},
            {**self.draft, catalog_path(CURRENT): b'{}'},
            {**self.draft, NOTES: b'malformed'},
            {**self.draft, catalog_path('0.0.1'): b'outside window'},
        ):
            with self.subTest(paths=list(draft)), self.assertRaises(ValueError):
                self.prepare(self.base, draft=draft)

    def test_full_review_requires_actual_changed_catalog(self):
        source = self.apply_fixture(self.prepare(self.base, draft=self.draft))
        with self.assertRaises(ValueError):
            self.prepare(source, draft=self.draft)

    def test_review_output_is_external_and_no_overwrite(self):
        files = self.prepare(self.base, draft=self.draft)
        with self.assertRaises(ValueError):
            write_review(self.repo, self.repo / 'review', files)
        dest = self.root / 'review'
        write_review(self.repo, dest, files)
        self.assertEqual((dest / ('proposed/' + APPROVAL)).read_bytes(), files['proposed/' + APPROVAL])
        with self.assertRaises(ValueError):
            write_review(self.repo, dest, files)

    def test_cli_fixture_dry_run(self):
        draft = self.root / 'draft'
        draft.mkdir()
        (draft / 'release-notes.md').write_bytes(self.draft[NOTES])
        (draft / (CURRENT + '.json')).write_bytes(self.draft[catalog_path(CURRENT)])
        inventory = self.root / 'inventory.json'
        inventory.write_bytes(encode_json(self.pages))
        context = self.root / 'context.md'
        context.write_text('Synthetic review only', encoding='utf-8')
        output = self.root / 'cli-output'
        before = self.git('status', '--porcelain')
        result = subprocess.run([
            sys.executable, str(Path(__file__).with_name('prepare_release_approval.py')),
            '--repo', str(self.repo), '--audited-source', self.base, '--version', CURRENT,
            '--signer-sha256', self.signer, '--signer-evidence', 'synthetic signer',
            '--review-context', str(context), '--draft-dir', str(draft),
            '--fixture-inventory', str(inventory), '--output', str(output),
        ], capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('FIXTURE ONLY', result.stdout)
        self.assertIn('SYNTHETIC FIXTURE ONLY', (output / 'REVIEW.md').read_text())
        report = parse_json((output / 'review.json').read_bytes())
        self.assertTrue(report['fixture'])
        self.assertEqual(report['manifestSha256'], digest((output / ('proposed/' + APPROVAL)).read_bytes()))
        self.assertEqual(self.git('status', '--porcelain'), before)
        self.assertEqual(self.git('rev-parse', 'HEAD'), self.base)

    def test_live_inputs_uses_full_pagination_and_peels_tag(self):
        with mock.patch('prepare_release_approval.gh_json', side_effect=[
            {'object': {'sha': self.base}}, self.pages,
            {'object': {'type': 'tag', 'sha': 'a' * 40}},
            {'object': {'type': 'commit', 'sha': self.base}},
        ]) as call:
            pages, baseline = live_inputs(self.base)
        self.assertEqual(pages, self.pages)
        self.assertEqual(baseline['sourceSha'], self.base)
        self.assertEqual(call.call_args_list[1].args[1:], ('--paginate', '--slurp'))
        self.assertEqual(baseline['tag'], 'v' + OLD)
        with mock.patch('prepare_release_approval.gh_json', return_value={'object': {'sha': '0' * 40}}):
            with self.assertRaises(ValueError):
                live_inputs(self.base)


if __name__ == '__main__':
    unittest.main()
