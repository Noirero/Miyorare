#!/usr/bin/env python3
"""Read-only public source evidence export and private offline P3 preparation.

The local reviewer must independently verify the GitHub run, request, artifact
digest, current main, full paginated inventory and published tag before use.
A receipt is an external evidence input, not authenticated owner approval.
For private preparation, supply schemaVersion=1, binding from independently read
run/comment metadata, sourceTreeSha from the remote commit, artifactSha256 from
artifact metadata, freshMainSha, complete freshPages, peeled freshBaseline and
runEvidenceReference. Refresh main/inventory/tag again after preparation.
"""
from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZipFile

sys.dont_write_bytecode = True

from prepare_release_approval import (
    REPOSITORY, ancestor, git, live_inputs, prepare, read_draft, write_review,
)
from release_continuity import SHA256, VERSION, encode_json, require, version_key
from release_continuity_gate import official_inventory, parse_json
from release_continuity_integrity import git_tree

OWNER = 'Noirero'
THREAD = 1104
REQUEST = re.compile(r'/release-prepare-source ([0-9a-f]{40}) ([0-9a-f]{32})')
COMMIT = re.compile(r'[0-9a-f]{40}')
LIMITS = {'source.bundle': 256 * 1024 * 1024,
          'inventory.json': 8 * 1024 * 1024, 'evidence.json': 64 * 1024}
BINDING_FIELDS = {'repository', 'actor', 'issueNumber', 'commentId', 'requestId',
                  'runId', 'workflowSha', 'auditedSourceSha'}
RECEIPT_FIELDS = {'schemaVersion', 'binding', 'sourceTreeSha', 'artifactSha256',
                  'freshMainSha', 'freshPages', 'freshBaseline', 'runEvidenceReference'}


def request_binding(event, env):
    """Only a new exact owner command on the designated public request thread."""
    repository = event['repository']
    comment = event['comment']
    issue = event['issue']
    require(env.get('GITHUB_EVENT_NAME') == 'issue_comment' and event['action'] == 'created'
            and env.get('GITHUB_REPOSITORY') == REPOSITORY
            and repository['full_name'] == REPOSITORY and repository['private'] is False
            and repository['default_branch'] == 'main'
            and repository['owner']['login'] == OWNER
            and env.get('GITHUB_REF') == 'refs/heads/main', 'Unexpected request repository/event/ref')
    require(env.get('GITHUB_ACTOR') == OWNER and env.get('GITHUB_TRIGGERING_ACTOR') == OWNER
            and comment['user']['login'] == OWNER and event['sender']['login'] == OWNER
            and comment['author_association'] == 'OWNER', 'Unauthorized evidence request')
    require(issue['number'] == THREAD and isinstance(issue.get('pull_request'), dict),
            'Unexpected evidence request thread')
    require(env.get('GITHUB_RUN_ATTEMPT') == '1', 'Evidence request reruns are not authorized')
    match = REQUEST.fullmatch(comment['body'])
    require(match is not None, 'Malformed metadata-only evidence request')
    sha, request_id = match.groups()
    require(sha == env.get('GITHUB_WORKFLOW_SHA'), 'Request must bind the trusted workflow source')
    require(type(comment['id']) is int and comment['id'] > 0
            and re.fullmatch(r'[1-9][0-9]*', env.get('GITHUB_RUN_ID', '')) is not None,
            'Invalid request identity')
    return {'repository': REPOSITORY, 'actor': OWNER, 'issueNumber': THREAD,
            'commentId': comment['id'], 'requestId': request_id, 'runId': int(env['GITHUB_RUN_ID']),
            'workflowSha': sha, 'auditedSourceSha': sha}


def validate_binding(binding):
    require(isinstance(binding, dict) and set(binding) == BINDING_FIELDS
            and binding['repository'] == REPOSITORY and binding['actor'] == OWNER
            and binding['issueNumber'] == THREAD
            and all(type(binding[k]) is int and binding[k] > 0 for k in ('commentId', 'runId'))
            and isinstance(binding['requestId'], str)
            and re.fullmatch(r'[0-9a-f]{32}', binding['requestId']) is not None
            and isinstance(binding['auditedSourceSha'], str)
            and COMMIT.fullmatch(binding['auditedSourceSha']) is not None
            and binding['workflowSha'] == binding['auditedSourceSha'], 'Invalid evidence binding')


def public_inventory(pages):
    """Minimize public records only after the native classifier has checked all pages."""
    expected = official_inventory(pages)
    records = []
    for release in (r for page in pages for r in page):
        if release['draft'] or release['prerelease']:
            continue
        tag = release['tag_name']
        if not isinstance(tag, str) or not tag.startswith('v') or tag[1:] not in expected:
            continue
        assets = [a for a in release['assets'] if a['name'].lower().endswith('.apk')]
        if not assets:
            continue
        record = {k: release[k] for k in ('tag_name', 'draft', 'prerelease', 'published_at', 'id')}
        record['assets'] = sorted(
            ({k: a[k] for k in ('name', 'id', 'digest', 'state', 'content_type')} for a in assets),
            key=lambda a: a['name'])
        records.append(record)
    minimized = [sorted(records, key=lambda r: version_key(r['tag_name'][1:]))]
    require(official_inventory(minimized) == expected, 'Public inventory classification changed')
    return minimized


def validate_baseline(baseline, inventory):
    require(bool(inventory), 'Missing published APK baseline')
    latest = max(inventory, key=version_key)
    require(isinstance(baseline, dict) and set(baseline) == {'tag', 'sourceSha', 'releaseId', 'assets'}
            and baseline['tag'] == 'v' + latest
            and isinstance(baseline['sourceSha'], str) and COMMIT.fullmatch(baseline['sourceSha']) is not None
            and {k: baseline[k] for k in ('releaseId', 'assets')} == inventory[latest],
            'Published baseline binding mismatch')


def file_digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def export_evidence(repo, output, binding):
    validate_binding(binding)
    sha = binding['auditedSourceSha']
    require(git(repo, 'rev-parse', 'HEAD').decode().strip() == sha
            and git(repo, 'rev-parse', '--is-shallow-repository').strip() == b'false'
            and not git(repo, 'for-each-ref', 'refs/replace').strip(), 'Expected complete exact source checkout')
    git_tree(repo, sha)
    tree = git(repo, 'rev-parse', sha + '^{tree}').decode().strip()
    pages, baseline = live_inputs(sha)
    public = public_inventory(pages)
    inventory = official_inventory(public)
    validate_baseline(baseline, inventory)
    git_tree(repo, baseline['sourceSha'])
    ancestor(repo, baseline['sourceSha'], sha)
    root = Path(git(repo, 'rev-parse', '--show-toplevel').decode().strip()).resolve()
    require(not output.resolve().is_relative_to(root) and not output.exists()
            and not output.is_symlink(), 'Expected fresh external evidence directory')
    output.mkdir()
    bundle = output / 'source.bundle'
    # Export only the ancestry of public main HEAD, never all refs, tags or worktree files.
    git(repo, 'bundle', 'create', str(bundle.resolve()), 'HEAD')
    require(bundle.stat().st_size <= LIMITS['source.bundle'], 'Git bundle exceeds evidence size budget')
    require(git(repo, 'bundle', 'list-heads', str(bundle.resolve())).decode().split() == [sha, 'HEAD'],
            'Unexpected exported refs')
    inventory_raw = encode_json(public)
    require(len(inventory_raw) <= LIMITS['inventory.json'], 'Inventory exceeds evidence size budget')
    (output / 'inventory.json').write_bytes(inventory_raw)
    latest_pages, latest_baseline = live_inputs(sha)
    require(official_inventory(latest_pages) == inventory and latest_baseline == baseline,
            'Published inventory or source changed during export')
    metadata = encode_json({
        'schemaVersion': 1, 'binding': binding, 'sourceTreeSha': tree, 'baseline': baseline,
        'bundleSha256': file_digest(bundle), 'inventorySha256': hashlib.sha256(inventory_raw).hexdigest(),
    })
    require(len(metadata) <= LIMITS['evidence.json'], 'Evidence metadata exceeds size budget')
    (output / 'evidence.json').write_bytes(metadata)


def restore_evidence(archive, receipt, root):
    """Restore Git objects into a disposable repository; never execute exported code."""
    require(isinstance(receipt, dict) and set(receipt) == RECEIPT_FIELDS
            and type(receipt['schemaVersion']) is int and receipt['schemaVersion'] == 1,
            'Invalid external evidence receipt')
    binding = receipt['binding']
    validate_binding(binding)
    require(isinstance(receipt['runEvidenceReference'], str) and receipt['runEvidenceReference'].strip(),
            'Independent run evidence reference required')
    require(isinstance(receipt['artifactSha256'], str) and SHA256.fullmatch(receipt['artifactSha256']) is not None
            and archive.stat().st_size <= sum(LIMITS.values()) + 1024 * 1024
            and file_digest(archive) == receipt['artifactSha256'], 'Artifact digest or size mismatch')
    with ZipFile(archive) as packed:
        entries = packed.infolist()
        require(len(entries) == len(LIMITS) and {i.filename for i in entries} == set(LIMITS)
                and all(not i.is_dir() and i.file_size <= LIMITS[i.filename] for i in entries),
                'Unexpected evidence archive entries or size')
        # Use fixed destinations, not extractall or paths supplied by the archive.
        for name in LIMITS:
            with packed.open(name) as stream, (root / name).open('xb') as target:
                shutil.copyfileobj(stream, target)
    meta = parse_json((root / 'evidence.json').read_bytes())
    require(isinstance(meta, dict) and set(meta) == {'schemaVersion', 'binding', 'sourceTreeSha',
            'baseline', 'bundleSha256', 'inventorySha256'} and type(meta['schemaVersion']) is int
            and meta['schemaVersion'] == 1 and meta['binding'] == binding
            and meta['sourceTreeSha'] == receipt['sourceTreeSha'], 'Evidence identity mismatch')
    inventory_path = root / 'inventory.json'
    bundle = root / 'source.bundle'
    require(file_digest(bundle) == meta['bundleSha256']
            and file_digest(inventory_path) == meta['inventorySha256'], 'Evidence member digest mismatch')
    pages = parse_json(inventory_path.read_bytes())
    require(public_inventory(pages) == pages, 'Evidence contains nonpublic or unexpected inventory metadata')
    inventory = official_inventory(pages)
    # Fresh full pages and the peeled published tag are independently fetched by the agent.
    require(official_inventory(receipt['freshPages']) == inventory
            and receipt['freshBaseline'] == meta['baseline'], 'Stale official inventory or published baseline')
    validate_baseline(meta['baseline'], inventory)
    sha = binding['auditedSourceSha']
    require(receipt['freshMainSha'] == sha, 'Audited main HEAD changed')
    repo = root / 'repo'
    subprocess.run(['git', 'init', '-q', '--template=', '-b', 'review-empty', str(repo)], check=True)
    git(repo, 'bundle', 'verify', str(bundle))
    require(git(repo, 'bundle', 'list-heads', str(bundle)).decode().split() == [sha, 'HEAD'],
            'Unexpected bundle refs')
    git(repo, 'fetch', '--no-tags', '--no-write-fetch-head', str(bundle), 'HEAD:refs/heads/evidence')
    git(repo, 'symbolic-ref', 'HEAD', 'refs/heads/evidence')
    git(repo, 'fsck', '--full', '--no-reflogs')
    git_tree(repo, sha)
    require(git(repo, 'rev-parse', 'HEAD').decode().strip() == sha
            and git(repo, 'rev-parse', sha + '^{tree}').decode().strip() == receipt['sourceTreeSha'],
            'Restored Git source mismatch')
    git_tree(repo, meta['baseline']['sourceSha'])
    ancestor(repo, meta['baseline']['sourceSha'], sha)
    return repo, pages, meta['baseline']


def prepare_offline(archive, receipt, output, *, fixture=False, **kwargs):
    with tempfile.TemporaryDirectory(prefix='miyorare-offline-evidence-') as tmp:
        repo, pages, baseline = restore_evidence(archive.resolve(), receipt, Path(tmp))
        files = prepare(repo, receipt['binding']['auditedSourceSha'], pages=pages,
                        baseline=baseline, fixture=fixture, **kwargs)
        # The externally obtained receipt is not an approval or authentication by this tool.
        files['evidence-receipt.json'] = encode_json({
            'binding': receipt['binding'], 'sourceTreeSha': receipt['sourceTreeSha'],
            'artifactSha256': receipt['artifactSha256'], 'runEvidenceReference': receipt['runEvidenceReference'],
            'fixture': fixture, 'postPreparationRefreshRequired': True,
            'status': 'EXTERNAL_RECEIPT_NOT_AUTHENTICATED_BY_TOOL',
        })
        files['REVIEW.md'] += (
            '\n## Offline evidence\n'
            'External receipt checked for identity, integrity and inventory equality; '
            'not independently authenticated by this tool. Agent must refresh actual main, '
            'complete live inventory and published baseline again before presenting for owner approval.\n'
        ).encode()
        # Do not write into the trusted implementation checkout either.
        implementation_root = Path(__file__).resolve().parents[2]
        require(not output.resolve().is_relative_to(implementation_root), 'Output must be outside implementation checkout')
        write_review(repo, output, files)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest='command', required=True)
    export = modes.add_parser('export', help='Trusted Actions event only')
    export.add_argument('--repo', type=Path, required=True)
    export.add_argument('--output', type=Path, required=True)
    local = modes.add_parser('prepare', help='Private workspace only; external receipt required')
    local.add_argument('--archive', type=Path, required=True)
    local.add_argument('--receipt', type=Path, required=True)
    local.add_argument('--output', type=Path, required=True)
    local.add_argument('--version', required=True)
    local.add_argument('--signer-sha256', required=True)
    local.add_argument('--signer-evidence', required=True)
    local.add_argument('--review-context', type=Path, required=True)
    local.add_argument('--fixture', action='store_true', help='Mark synthetic test output only')
    choice = local.add_mutually_exclusive_group(required=True)
    choice.add_argument('--draft-dir', type=Path)
    choice.add_argument('--prior-approved-source')
    local.add_argument('--prior-approval-sha256')
    local.add_argument('--prior-approval-evidence')
    args = parser.parse_args()
    if args.command == 'export':
        event = parse_json(Path(os.environ['GITHUB_EVENT_PATH']).read_bytes())
        export_evidence(args.repo, args.output, request_binding(event, os.environ))
        print('Public source evidence exported; no approval or release.')
    else:
        prepare_offline(args.archive, parse_json(args.receipt.read_bytes()), args.output,
                        fixture=args.fixture, version=args.version, signer=args.signer_sha256,
                        signer_evidence=args.signer_evidence,
                        review_context=args.review_context.read_text(encoding='utf-8'),
                        draft=read_draft(args.draft_dir) if args.draft_dir else None,
                        prior_source=args.prior_approved_source, prior_digest=args.prior_approval_sha256,
                        prior_evidence=args.prior_approval_evidence)
        print('Proposed review only; independent final freshness check and owner approval required.')


if __name__ == '__main__':
    main()
