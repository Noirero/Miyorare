"""Fail-closed stable release preparation and APK readback.

Approval is an externally supplied SHA-256 of a reviewed manifest, not a flag
created by this program. The stable workflow supplies the trusted dispatch
identity and the complete paginated GitHub Releases response.
"""
from __future__ import annotations

import argparse
import json
import re
import runpy
import subprocess
import sys
from pathlib import Path

# The CLI must not dirty its own release checkout while importing local modules.
if __name__ == '__main__':
    sys.dont_write_bytecode = True

from release_continuity import (
    ApprovedContent, PublishedRelease, SHA256, VERSION, digest, encode_json,
    prepare_release_content, require, rolling_versions, unique_object, invalid_constant,
)
from release_continuity_integrity import (
    APPROVAL, NOTES, catalog_path, git_tree, source_fingerprint,
    verify_catalog_assets, verify_retained_catalogs,
)
from sync_app_changelog import split_notes

PACKAGE = 'org.noirero.miyorare'
APPROVAL_FIELDS = {'schemaVersion', 'version', 'auditedSourceSha', 'sourceFingerprint',
                   'notesSha256', 'catalogSha256', 'changedVersions', 'inventory',
                   'signingCertificateSha256'}


def command(*args: str, cwd: Path | None = None) -> bytes:
    return subprocess.check_output(args, cwd=cwd)


def parse_json(raw: bytes):
    return json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object, parse_constant=invalid_constant)


def official_inventory(pages: list) -> dict[str, dict]:
    """Classify actual published APK releases, never tags or supplied booleans.

    A canonical stable release containing unexpected APK naming/metadata is an
    ambiguity, not a reason to silently omit it from the rolling window.
    """
    require(isinstance(pages, list) and bool(pages) and all(isinstance(p, list) for p in pages),
            'Expected complete paginated releases response')
    inventory = {}
    for release in (r for page in pages for r in page):
        require(type(release['draft']) is bool and type(release['prerelease']) is bool, 'Invalid release state')
        if release['draft'] or release['prerelease']:
            continue
        tag = release['tag_name']
        if not isinstance(tag, str) or not tag.startswith('v') or not VERSION.fullmatch(tag[1:]):
            continue
        assets = [a for a in release['assets'] if a['name'].lower().endswith('.apk')]
        if not assets:
            continue
        version = tag[1:]
        require(bool(release['published_at']) and type(release['id']) is int, 'Unpublished APK release')
        require(version not in inventory, 'Duplicate stable APK release')
        pattern = re.compile(re.escape('Miyorare-v' + version) + r'(?:-app(?:-[A-Za-z0-9_.-]+)?-release)?\.apk')
        sealed = []
        for asset in assets:
            require(pattern.fullmatch(asset['name']) is not None and asset['state'] == 'uploaded'
                    and asset['content_type'] == 'application/vnd.android.package-archive'
                    and type(asset['id']) is int and isinstance(asset.get('digest'), str)
                    and re.fullmatch(r'sha256:[0-9a-f]{64}', asset['digest']) is not None,
                    'Ambiguous or unsealed stable APK asset: ' + asset['name'])
            sealed.append({k: asset[k] for k in ('id', 'name', 'digest')})
        require(len({a['id'] for a in sealed}) == len(sealed) and len({a['name'] for a in sealed}) == len(sealed),
                'Duplicate APK asset')
        inventory[version] = {'releaseId': release['id'], 'assets': sorted(sealed, key=lambda a: a['name'])}
    return inventory


def committed_bytes(repo: Path, sha: str, tree: dict, path: str) -> bytes:
    require(path in tree and tree[path][:2] == ('100644', 'blob'), 'Missing regular content blob: ' + path)
    return command('git', 'show', sha + ':' + path, cwd=repo)


def resolve_snapshot(repo: Path, source: str, version: str, approval_digest: str, pages: list):
    """Bind content to actual immutable Git objects and live release inventory."""
    require(SHA256.fullmatch(approval_digest) is not None, 'Missing externally approved manifest digest')
    tree = git_tree(repo, source)
    raw = committed_bytes(repo, source, tree, APPROVAL)
    require(digest(raw) == approval_digest, 'Approval manifest digest mismatch')
    approval = parse_json(raw)
    require(isinstance(approval, dict) and set(approval) == APPROVAL_FIELDS
            and type(approval['schemaVersion']) is int and approval['schemaVersion'] == 1,
            'Invalid approval manifest')
    require(approval['version'] == version, 'Approval version mismatch')
    require(isinstance(approval['signingCertificateSha256'], str)
            and SHA256.fullmatch(approval['signingCertificateSha256']) is not None, 'Missing approved signer')
    previous_sha = approval['auditedSourceSha']
    previous = git_tree(repo, previous_sha)
    command('git', 'merge-base', '--is-ancestor', previous_sha, source, cwd=repo)
    inventory = official_inventory(pages)
    releases = [PublishedRelease('v' + v, True) for v in inventory]
    versions = rolling_versions(version, releases)
    require(approval['inventory'] == {v: inventory[v] for v in versions[1:]}, 'Approved rolling inventory changed')
    changed_versions = approval['changedVersions']
    require(isinstance(changed_versions, list) and all(isinstance(v, str) and v in versions for v in changed_versions)
            and len(set(changed_versions)) == len(changed_versions) and (not changed_versions or version in changed_versions),
            'Invalid approved content change scope')
    changed_catalogs = {catalog_path(v) for v in changed_versions}
    allowed = {NOTES, APPROVAL, *changed_catalogs}
    actual_delta = {p for p in previous.keys() | tree.keys() if previous.get(p) != tree.get(p)}
    if changed_versions:
        require(actual_delta <= allowed and changed_catalogs <= actual_delta and APPROVAL in actual_delta,
                'Audited source or approved content delta changed')
    else:
        # Renew source binding only; the externally approved new digest is still mandatory.
        require(actual_delta == {APPROVAL}, 'Manifest-only reapproval requires only the approval manifest to change')
        prior = parse_json(committed_bytes(repo, previous_sha, previous, APPROVAL))
        require(isinstance(prior, dict) and set(prior) == APPROVAL_FIELDS
                and type(prior['schemaVersion']) is int and prior['schemaVersion'] == 1,
                'Invalid prior approval manifest')
        require(all(prior[field] == approval[field] for field in
                    ('version', 'notesSha256', 'catalogSha256', 'inventory', 'signingCertificateSha256')),
                'Manifest-only reapproval cannot change prior content, inventory or signer binding')
        prior_versions = prior['changedVersions']
        require(isinstance(prior_versions, list) and all(isinstance(v, str) and v in versions for v in prior_versions)
                and len(set(prior_versions)) == len(prior_versions) and (not prior_versions or version in prior_versions),
                'Invalid prior approved content change scope')
        prior_source = prior['auditedSourceSha']
        require(isinstance(prior_source, str), 'Invalid prior audited source')
        prior_tree = git_tree(repo, prior_source)
        command('git', 'merge-base', '--is-ancestor', prior_source, previous_sha, cwd=repo)
        prior_catalogs = {catalog_path(v) for v in prior_versions}
        require(source_fingerprint(prior_tree, {NOTES, APPROVAL, *prior_catalogs}) == prior['sourceFingerprint'],
                'Prior audited fingerprint mismatch')
        verify_retained_catalogs(prior_tree, previous, prior_catalogs & prior_tree.keys())
    require(source_fingerprint(previous, allowed) == approval['sourceFingerprint'], 'Audited fingerprint mismatch')
    observed = source_fingerprint(tree, allowed)
    verify_retained_catalogs(previous, tree, changed_catalogs & previous.keys())
    notes = committed_bytes(repo, source, tree, NOTES)
    catalogs = {v: committed_bytes(repo, source, tree, catalog_path(v)) for v in versions}
    approved = ApprovedContent(version, approval['sourceFingerprint'], approval['notesSha256'], approval['catalogSha256'])
    snapshot = prepare_release_content(version, releases, catalogs, notes, approved, observed)
    return snapshot, approval


def stage_snapshot(repo: Path, stage: Path, snapshot: dict[str, bytes]) -> None:
    """Fresh stage only; never silently remove stale source-set assets."""
    for source_set in ('main', 'release'):
        assets = repo / 'app/src' / source_set / 'assets'
        for name in ('whats-new.json', 'whats-new-history'):
            path = assets / name
            require(not path.exists() and not path.is_symlink(), 'Unexpected release source-set asset: ' + str(path))
    require(not stage.exists() and not stage.is_symlink(), 'Release stage already exists')
    stage.mkdir(parents=True)
    for relative, raw in snapshot.items():
        output = stage / relative
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_bytes(raw)
        if relative.startswith(('assets/', 'res/')):
            target = repo / 'app/src/main' / relative
            require(target.resolve().is_relative_to(repo.resolve() / 'app/src/main'), 'Unsafe generated path')
            require(not target.is_symlink(), 'Unsafe generated symlink')
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(raw)


def verify_stage(stage: Path, snapshot: dict[str, bytes]) -> None:
    actual = {str(p.relative_to(stage)): p for p in stage.rglob('*') if p.is_file() or p.is_symlink()}
    require(set(actual) == set(snapshot), 'Generated snapshot files changed')
    for path, raw in snapshot.items():
        require(not actual[path].is_symlink() and actual[path].read_bytes() == raw, 'Generated snapshot bytes changed: ' + path)


def analyzer_value(analyzer: str, apk: Path, *args: str) -> str:
    return command(analyzer, *args, str(apk)).decode('utf-8').removesuffix('\n')


def localized_dump_values(output: str) -> dict[str, str]:
    """Read exact plain string values from AAPT2's indented resource dump."""
    lines = output.removesuffix('\n').split('\n')
    packages = [i for i, line in enumerate(lines)
                if re.fullmatch(r'Package name=' + re.escape(PACKAGE) + r' id=[0-9a-fA-F]+', line)]
    require(len(packages) == 1, 'Missing or ambiguous AAPT2 package')
    package_start = packages[0]
    package_end = next((i for i in range(package_start + 1, len(lines))
                        if lines[i].startswith('Package ')), len(lines))
    entries = [i for i in range(package_start + 1, package_end)
               if re.fullmatch(r'    resource 0x[0-9a-fA-F]{8} string/changelog_current_body', lines[i])]
    require(len(entries) == 1, 'Missing or ambiguous AAPT2 changelog resource')
    start = entries[0]
    end = next((i for i in range(start + 1, package_end)
                if lines[i].startswith(('    resource ', '  type '))), package_end)
    values: dict[str, str] = {}
    config = None
    parts: list[str] = []

    def finish() -> None:
        if config is not None:
            require(parts[-1].endswith('"'), 'Malformed AAPT2 changelog value: ' + config)
            parts[-1] = parts[-1][:-1]
            values[config] = '\n'.join(parts)

    for line in lines[start + 1:end]:
        match = re.fullmatch(r'      \(([^()]*)\) "(.*)', line)
        if match:
            finish()
            config = match[1] or 'default'
            require(config not in values, 'Duplicate AAPT2 changelog configuration: ' + config)
            parts = [match[2]]
        else:
            require(config is not None and (line == '' or (line.startswith('      ') and line != '      ')),
                    'Malformed AAPT2 changelog continuation')
            # Remove only AAPT2's presentation indentation, not string whitespace.
            parts.append(line[6:] if line else '')
    finish()
    require(bool(values), 'Missing AAPT2 changelog values')
    return values


def verify_localized_resources(analyzer: str, aapt2: str, apk: Path, en: str, id_: str) -> None:
    configs = set(analyzer_value(analyzer, apk, 'resources', 'configs', '--type', 'string', '--package', PACKAGE).splitlines())
    require('default' in configs and bool(configs & {'in', 'id'}), 'Missing localized resource configuration')
    expected_values = {'default': en, **{c: id_ for c in sorted(configs & {'in', 'id'})}}
    # apkanalyzer's value command loses supplementary Unicode characters.
    # Keep its independent config/name checks; read values from AAPT2 instead.
    values = localized_dump_values(command(aapt2, 'dump', 'resources', str(apk)).decode('utf-8'))
    require(set(values) == set(expected_values), 'Unexpected or missing AAPT2 changelog configurations')
    for config, expected in expected_values.items():
        names = analyzer_value(analyzer, apk, 'resources', 'names', '--config', config,
                               '--type', 'string', '--package', PACKAGE).splitlines()
        require('changelog_current_body' in names, 'Missing localized changelog resource: ' + config)
        require(values[config] == expected, 'Packaged changelog mismatch: ' + config)

def verify_apk(apk: Path, snapshot: dict[str, bytes], approval: dict, code: str, analyzer: str, signer: str, aapt2: str) -> None:
    verify_catalog_assets(apk, snapshot)
    for key, expected in [('application-id', PACKAGE), ('version-name', approval['version']), ('version-code', code)]:
        require(analyzer_value(analyzer, apk, 'manifest', key) == expected, 'APK manifest mismatch: ' + key)
    en, id_ = split_notes(snapshot['stable-release-notes.md'].decode('utf-8'), approval['version'])
    verify_localized_resources(analyzer, aapt2, apk, en, id_)
    verify_cert = runpy.run_path(str(Path(__file__).with_name('validation-apk.py')))['verify_signing_certificate']
    verify_cert(command(signer, 'verify', '--verbose', '--print-certs', str(apk)).decode('utf-8'),
                approval['signingCertificateSha256'])


def apk_hashes(apks: list[Path]) -> dict[str, str]:
    require(bool(apks) and len({p.name for p in apks}) == len(apks), 'Missing or duplicate APK')
    return {p.name: digest(p.read_bytes()) for p in apks}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=['prepare', 'verify', 'recheck'])
    parser.add_argument('--repo', type=Path, default=Path.cwd())
    parser.add_argument('--source', required=True)
    parser.add_argument('--version', required=True)
    parser.add_argument('--version-code', required=True)
    parser.add_argument('--approval-sha256', required=True)
    parser.add_argument('--inventory', type=Path, required=True)
    parser.add_argument('--stage', type=Path, required=True)
    parser.add_argument('--evidence', type=Path)
    parser.add_argument('--apkanalyzer')
    parser.add_argument('--apksigner')
    parser.add_argument('--aapt2')
    parser.add_argument('--apk', type=Path, nargs='*', default=[])
    args = parser.parse_args()
    snapshot, approval = resolve_snapshot(args.repo, args.source, args.version, args.approval_sha256,
                                          parse_json(args.inventory.read_bytes()))
    if args.mode == 'prepare':
        require(command('git', 'rev-parse', 'HEAD', cwd=args.repo).decode().strip() == args.source,
                'Checkout is not the approved source')
        command('git', 'diff', '--quiet', 'HEAD', cwd=args.repo)
        require(not command('git', 'ls-files', '--others', '--exclude-standard', cwd=args.repo).strip(),
                'Unexpected untracked files in release checkout')
        stage_snapshot(args.repo, args.stage, snapshot)
    else:
        verify_stage(args.stage, snapshot)
        require(args.evidence is not None, 'Missing artifact evidence path')
        evidence = {'schemaVersion': 1, 'sourceSha': args.source, 'version': args.version,
                    'versionCode': args.version_code, 'approvalSha256': args.approval_sha256,
                    'signingCertificateSha256': approval['signingCertificateSha256'],
                    'notesSha256': digest(snapshot['stable-release-notes.md']), 'apkSha256': apk_hashes(args.apk)}
        if args.mode == 'verify':
            require(bool(args.apkanalyzer and args.apksigner and args.aapt2), 'Missing Android artifact verification tools')
            for apk in args.apk:
                verify_apk(apk, snapshot, approval, args.version_code, args.apkanalyzer, args.apksigner, args.aapt2)
            args.evidence.write_bytes(encode_json(evidence))
        else:
            require(parse_json(args.evidence.read_bytes()) == evidence, 'Verified APK or release evidence changed')
    print('Release Continuity ' + args.mode + ' passed for v' + args.version)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
