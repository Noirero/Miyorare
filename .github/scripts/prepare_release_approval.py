#!/usr/bin/env python3
"""Prepare a review-only stable approval package using native RC validation.

Run from a trusted checkout with Git and (for live review) authenticated gh
read access. No repository writes, approval, PR, dispatch, signing or publish.
Signer/owner evidence references must be verified independently by the reviewer.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.dont_write_bytecode = True

from release_continuity import (
    PublishedRelease, SHA256, digest, encode_json, require, rolling_versions, version_key,
)
from release_continuity_gate import (
    APPROVAL_FIELDS, committed_bytes, official_inventory, parse_json, resolve_snapshot,
)
from release_continuity_integrity import APPROVAL, CATALOG_DIR, NOTES, catalog_path, git_tree, source_fingerprint

REPOSITORY = 'Noirero/Miyorare'


def git(repo, *args, raw=None):
    return subprocess.check_output(['git', '-C', str(repo), *args], input=raw)


def ancestor(repo, old, new):
    require(subprocess.run(['git', '-C', str(repo), 'merge-base', '--is-ancestor', old, new],
                           check=False).returncode == 0, 'Source ancestry mismatch')


def delta(old, new):
    return sorted(p for p in old.keys() | new.keys() if old.get(p) != new.get(p))


def archive(tree):
    return {p: record for p, record in tree.items() if p.startswith(CATALOG_DIR) and p != APPROVAL}


def candidate_commit(repo, audited, files):
    """Write only into a disposable clone's private index/object store."""
    git(repo, 'read-tree', audited)
    for path, raw in sorted(files.items()):
        blob = git(repo, 'hash-object', '-w', '--stdin', raw=raw).decode().strip()
        git(repo, 'update-index', '--add', '--cacheinfo', '100644,' + blob + ',' + path)
    tree = git(repo, 'write-tree').decode().strip()
    commit = git(repo, '-c', 'user.name=Miyorare review fixture',
                 '-c', 'user.email=review@example.invalid', '-c', 'commit.gpgsign=false',
                 'commit-tree', tree, '-p', audited, '-m', 'Local review-only candidate').decode().strip()
    return commit, tree


def prepare(repo, audited, version, pages, signer, signer_evidence, review_context,
            *, draft=None, prior_source=None, prior_digest=None, prior_evidence=None,
            baseline=None, fixture=False):
    """Return exact review bytes; no output directory or original repo mutation."""
    require(SHA256.fullmatch(signer) is not None and bool(signer_evidence.strip()),
            'Independently verified stable signer evidence required')
    require(bool(review_context.strip()), 'Human delta evidence and gaps required')
    require((draft is None) != (prior_source is None), 'Choose full draft or manifest-only renewal')
    require(not any(k in os.environ for k in (
        'GIT_DIR', 'GIT_COMMON_DIR', 'GIT_WORK_TREE', 'GIT_INDEX_FILE',
        'GIT_OBJECT_DIRECTORY', 'GIT_ALTERNATE_OBJECT_DIRECTORIES', 'GIT_NAMESPACE',
        'GIT_REPLACE_REF_BASE')), 'Unexpected Git environment overrides')
    require(not git(repo, 'for-each-ref', 'refs/replace').strip(), 'Git replacement refs not supported')
    source_tree = git_tree(repo, audited)
    inventory = official_inventory(pages)
    versions = rolling_versions(version, [PublishedRelease('v' + v, True) for v in inventory])
    window = {v: inventory[v] for v in versions[1:]}
    before = {}
    prior_raw = None
    if draft is None:
        require(isinstance(prior_digest, str) and SHA256.fullmatch(prior_digest) is not None
                and bool((prior_evidence or '').strip()), 'External prior owner approval evidence required')
        prior_tree = git_tree(repo, prior_source)
        ancestor(repo, prior_source, audited)
        prior_raw = committed_bytes(repo, prior_source, prior_tree, APPROVAL)
        # Validate the externally approved prior package, not just its existence.
        _, prior = resolve_snapshot(repo, prior_source, version, prior_digest, pages)
        require(committed_bytes(repo, audited, source_tree, APPROVAL) == prior_raw,
                'Prior committed manifest changed')
        require(archive(prior_tree) == archive(source_tree), 'Retained catalog archive changed')
        require(committed_bytes(repo, audited, source_tree, NOTES) ==
                committed_bytes(repo, prior_source, prior_tree, NOTES), 'Approved notes changed')
        require(prior['signingCertificateSha256'] == signer, 'Approved signer changed')
        changed = []
        files = {}
        manifest = {**prior, 'auditedSourceSha': audited,
                    'sourceFingerprint': source_fingerprint(source_tree, {NOTES, APPROVAL}),
                    'changedVersions': []}
    else:
        require(prior_source is None and prior_digest is None and prior_evidence is None,
                'Prior renewal inputs are not valid for a full draft')
        require(NOTES in draft and all(isinstance(raw, bytes) for raw in draft.values()),
                'Full draft requires complete notes and catalog bytes')
        changed = [v for v in versions if catalog_path(v) in draft]
        require(version in changed and set(draft) == {NOTES, *(catalog_path(v) for v in changed)},
                'Draft contains unapproved paths or lacks current catalog')
        files = dict(draft)
        catalogs = {v: (files[catalog_path(v)] if catalog_path(v) in files else
                        committed_bytes(repo, audited, source_tree, catalog_path(v))) for v in versions}
        manifest = {'schemaVersion': 1, 'version': version, 'auditedSourceSha': audited,
                    'sourceFingerprint': source_fingerprint(source_tree, {NOTES, APPROVAL,
                                                                          *(catalog_path(v) for v in changed)}),
                    'notesSha256': digest(files[NOTES]),
                    'catalogSha256': {v: digest(catalogs[v]) for v in versions},
                    'changedVersions': changed, 'inventory': window,
                    'signingCertificateSha256': signer}
    require(set(manifest) == APPROVAL_FIELDS, 'Unexpected manifest fields')
    manifest_raw = encode_json(manifest)
    files[APPROVAL] = manifest_raw
    allowed = {NOTES, APPROVAL, *(catalog_path(v) for v in changed)}
    with tempfile.TemporaryDirectory(prefix='miyorare-approval-review-') as tmp:
        scratch = Path(tmp) / 'repo'
        subprocess.run(['git', 'clone', '--quiet', '--local', '--shared', '--no-checkout',
                        '--', str(repo.resolve()), str(scratch)], check=True)
        # Native gate checks exact proposed commit, prior binding, content and inventory.
        candidate, tree = candidate_commit(scratch, audited, files)
        snapshot, observed = resolve_snapshot(scratch, candidate, version, digest(manifest_raw), pages)
        require(observed == manifest, 'Native manifest readback mismatch')
        actual_delta = delta(source_tree, git_tree(scratch, candidate))
        require(set(actual_delta) <= allowed, 'Unexpected proposed delta')
        for path in actual_delta:
            if path in source_tree:
                before[path] = committed_bytes(repo, audited, source_tree, path)
    if baseline is not None:
        git_tree(repo, baseline['sourceSha'])
        ancestor(repo, baseline['sourceSha'], audited)
    report = {
        'status': 'PROPOSED_NOT_APPROVED', 'fixture': fixture,
        'mode': 'full_review' if changed else 'manifest_only_renewal',
        'auditedSourceSha': audited, 'proposedTreeSha': tree, 'version': version,
        'manifestSha256': digest(manifest_raw), 'sourceFingerprint': manifest['sourceFingerprint'],
        'baseline': baseline, 'rollingVersions': list(versions),
        'inventory': window, 'notesSha256': manifest['notesSha256'],
        'catalogSha256': manifest['catalogSha256'], 'signingCertificateSha256': signer,
        'signerEvidenceReference': signer_evidence, 'reviewContext': review_context,
        'allowedPaths': sorted(allowed if changed else {APPROVAL}),
        'actualDelta': actual_delta, 'changedVersions': changed,
        'priorApprovedSourceSha': prior_source, 'priorApprovalSha256': prior_digest,
        'priorSourceFingerprint': prior['sourceFingerprint'] if prior_raw is not None else None,
        'priorAuditedSourceSha': prior['auditedSourceSha'] if prior_raw is not None else None,
        'priorApprovalEvidenceReference': prior_evidence,
        'sourceDeltaSincePriorApproval': delta(prior_tree, source_tree) if prior_raw is not None else None,
        'sourceDeltaSincePublishedBaseline': delta(git_tree(repo, baseline['sourceSha']), source_tree)
        if baseline is not None else None,
        'nativeCandidateValidation': 'PASS',
        'ownerApproval': 'REQUIRED; evidence references are external reviewer inputs, not authenticated by this tool',
    }
    result = {'review.json': encode_json(report), 'inventory.json': encode_json(pages),
              'content/release-notes.md': snapshot['stable-release-notes.md']}
    for v in versions:
        asset = 'assets/whats-new.json' if v == version else f'assets/whats-new-history/{v}.json'
        result['content/' + v + '.json'] = snapshot[asset]
    for p in actual_delta:
        result['proposed/' + p] = files[p]
    for p, raw in before.items():
        result['before/' + p] = raw
    if prior_raw is not None:
        result['prior-approval.json'] = prior_raw
    review = [
        '# Release approval review — NOT APPROVED', '',
        'SYNTHETIC FIXTURE ONLY' if fixture else 'Live review draft; external evidence must be independently verified',
        f"Mode: {report['mode']}",
        f'Target: {version}', f'Audited source: {audited}', f'Proposed tree: {tree}',
        f"Proposed manifest SHA-256: {report['manifestSha256']}",
        f"Source fingerprint: {report['sourceFingerprint']}",
        f'Trusted signer supplied by reviewer: {signer}', f'Signer evidence: {signer_evidence}',
        f"Baseline: {baseline}", f"Rolling versions: {', '.join(versions)}",
        f"Exact delta: {', '.join(actual_delta)}", '',
        '## Delta evidence / exclusions / gaps', '', review_context, '',
        '## Exact content', '',
        'See content/release-notes.md and the bilingual catalog JSON files in content/.',
        'See review.json for all hashes, inventory bindings and source delta.',
        'See proposed/ for the only bytes eligible for a later separately authorized content PR.',
        'See before/ for replaced source bytes. No release or approval authority is granted.',
    ]
    if prior_raw is not None:
        review.extend(['', '## Prior approval', '', f'Source: {prior_source}',
                       f'Digest: {prior_digest}', f'Evidence: {prior_evidence}',
                       f"Prior fingerprint: {prior['sourceFingerprint']}",
                       'Original manifest: prior-approval.json; unchanged notes/catalogs: content/.'])
    result['REVIEW.md'] = ('\n'.join(review) + '\n').encode()
    return result


def gh_json(endpoint, *options):
    return parse_json(subprocess.check_output(['gh', 'api', '--method', 'GET', *options, endpoint]))


def live_inputs(audited):
    prefix = 'repos/' + REPOSITORY
    require(gh_json(prefix + '/git/ref/heads/main')['object']['sha'] == audited,
            'Audited main HEAD changed')
    pages = gh_json(prefix + '/releases?per_page=100', '--paginate', '--slurp')
    inventory = official_inventory(pages)
    require(bool(inventory), 'No published stable APK baseline')
    latest = max(inventory, key=version_key)
    tag = 'v' + latest
    obj = gh_json(prefix + '/git/ref/tags/' + tag)['object']
    seen = set()
    while obj['type'] == 'tag':
        require(obj['sha'] not in seen, 'Cyclic tag reference')
        seen.add(obj['sha'])
        obj = gh_json(prefix + '/git/tags/' + obj['sha'])['object']
    require(obj['type'] == 'commit', 'Published tag does not resolve to a commit')
    baseline = {'tag': tag, 'sourceSha': obj['sha'], **inventory[latest]}
    return pages, baseline


def read_draft(directory):
    require(directory.is_dir() and not directory.is_symlink(), 'Expected external draft directory')
    draft = {}
    for p in sorted(directory.iterdir()):
        require(p.is_file() and not p.is_symlink(), 'Draft must contain regular files only')
        path = NOTES if p.name == 'release-notes.md' else catalog_path(p.name.removesuffix('.json'))
        require(p.name == 'release-notes.md' or p.name.endswith('.json'), 'Unexpected draft filename')
        draft[path] = p.read_bytes()
    return draft


def write_review(repo, output, files):
    roots = [Path(git(repo, 'rev-parse', '--show-toplevel').decode().strip()).resolve()]
    for option in ('--git-dir', '--git-common-dir'):
        roots.append(Path(git(repo, 'rev-parse', '--path-format=absolute', option).decode().strip()).resolve())
    require(not any(output.resolve().is_relative_to(root) for root in roots),
            'Review output must be outside source checkout and Git object store')
    require(not output.exists() and not output.is_symlink(), 'Review output already exists')
    output.mkdir(parents=False)
    for path, raw in files.items():
        dest = output / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(raw)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, required=True)
    parser.add_argument('--audited-source', required=True)
    parser.add_argument('--version', required=True)
    parser.add_argument('--signer-sha256', required=True)
    parser.add_argument('--signer-evidence', required=True, help='Independently verified evidence reference')
    parser.add_argument('--review-context', type=Path, required=True, help='Human delta mapping and unresolved gaps')
    parser.add_argument('--output', type=Path, required=True)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--draft-dir', type=Path)
    mode.add_argument('--prior-approved-source')
    parser.add_argument('--prior-approval-sha256')
    parser.add_argument('--prior-approval-evidence')
    parser.add_argument('--fixture-inventory', type=Path, help='Synthetic test input only; report marked fixture')
    args = parser.parse_args()
    if args.fixture_inventory is None:
        pages, baseline = live_inputs(args.audited_source)
    else:
        pages, baseline = parse_json(args.fixture_inventory.read_bytes()), None
    files = prepare(args.repo, args.audited_source, args.version, pages, args.signer_sha256,
                    args.signer_evidence, args.review_context.read_text(encoding='utf-8'),
                    draft=read_draft(args.draft_dir) if args.draft_dir else None,
                    prior_source=args.prior_approved_source, prior_digest=args.prior_approval_sha256,
                    prior_evidence=args.prior_approval_evidence, baseline=baseline,
                    fixture=args.fixture_inventory is not None)
    if args.fixture_inventory is None:
        latest_pages, latest_baseline = live_inputs(args.audited_source)
        require(official_inventory(latest_pages) == official_inventory(pages) and latest_baseline == baseline,
                'Published inventory or tag changed during preparation')
    write_review(args.repo, args.output, files)
    print('FIXTURE ONLY;' if args.fixture_inventory is not None else 'Live review;',
          'not approved. Proposed manifest SHA-256:',
          parse_json(files['review.json'])['manifestSha256'])


if __name__ == '__main__':
    main()
