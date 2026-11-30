"""Local integrity primitives for the Release Continuity integration.

No approval discovery, release dispatch, signing or publication. Callers must
bind the expected approval to independently verified owner authorization.
"""
from __future__ import annotations

import hashlib
import re
import subprocess
from pathlib import Path
from zipfile import ZipFile

from release_continuity import ASSET, INDEX, digest, require, version_key

NOTES = '.github/release-notes.md'
CATALOG_DIR = '.github/release-highlights/'
APPROVAL = CATALOG_DIR + 'approval.json'
OBJECT_ID = re.compile(r'(?:[0-9a-f]{40}|[0-9a-f]{64})')


def git_tree(repo: Path, commit: str) -> dict[str, tuple[str, str, str]]:
    """Read immutable Git objects, not the mutable working directory."""
    require(OBJECT_ID.fullmatch(commit) is not None, 'Expected exact commit ID')
    resolved = subprocess.check_output(['git', '-C', str(repo), 'rev-parse', '--verify', commit + '^{commit}']).decode().strip()
    require(resolved == commit, 'Expected a commit, not a tag or abbreviated object')
    raw = subprocess.check_output(['git', '-C', str(repo), 'ls-tree', '-r', '-z', '--full-tree', commit])
    records = {}
    for item in raw.split(b'\0'):
        if not item:
            continue
        meta, path_bytes = item.split(b'\t', 1)
        path = path_bytes.decode('utf-8', errors='strict')
        mode, kind, sha = meta.decode('ascii').split(' ')
        require(path not in records and OBJECT_ID.fullmatch(sha) is not None, 'Invalid tree record')
        records[path] = (mode, kind, sha)
    return records


def catalog_path(version: str) -> str:
    version_key(version)
    return CATALOG_DIR + version + '.json'


def source_fingerprint(tree: dict[str, tuple[str, str, str]], approved_content_paths: set[str]) -> str:
    """Exclude exact approved content files only; reject wildcards/unknown kinds.

    Exclusions are themselves bound into the digest to prevent changing the
    exclusion policy without invalidating the approval.
    """
    require(NOTES in approved_content_paths, 'Missing approved notes path')
    for path in approved_content_paths:
        if path not in (NOTES, APPROVAL):
            require(path.startswith(CATALOG_DIR) and path.endswith('.json'), 'Invalid content exclusion')
            require(path == catalog_path(path[len(CATALOG_DIR):-5]), 'Noncanonical content exclusion')
        if path in tree:
            require(tree[path][:2] == ('100644', 'blob'), 'Content must be a regular non-executable blob')
    h = hashlib.sha256(b'miyorare-rc-source-v1\0')
    for path in sorted(approved_content_paths):
        h.update(b'exclude\0' + path.encode('utf-8') + b'\0')
    for path, (mode, kind, sha) in sorted(tree.items()):
        if path not in approved_content_paths:
            h.update(b'entry\0' + path.encode('utf-8') + b'\0' + f'{mode} {kind} {sha}'.encode('ascii') + b'\0')
    return h.hexdigest()


def verify_retained_catalogs(previous: dict[str, tuple[str, str, str]], current: dict[str, tuple[str, str, str]], approved_corrections: set[str]) -> None:
    """Eviction from APK never authorizes deletion from the source archive."""
    historical = {p for p in previous if p.startswith(CATALOG_DIR) and p != APPROVAL}
    require(approved_corrections <= historical, 'Correction does not refer to existing history')
    for path in historical:
        require(path in current, f'Historical catalog deleted: {path}')
        require(current[path][:2] == ('100644', 'blob'), f'Invalid historical catalog mode: {path}')
        require(current[path] == previous[path] or path in approved_corrections, f'Unapproved historical change: {path}')


def verify_catalog_assets(apk: Path, snapshot: dict[str, bytes]) -> None:
    """Check raw packaged catalog/index bytes and no unexpected RC assets.

    Does not verify APK signer, manifest, or compiled localized resources.
    The stable workflow must additionally enforce those checks.
    """
    def is_rc_asset(name: str) -> bool:
        return name == 'assets/' + ASSET or name.startswith('assets/whats-new-history/')
    expected = {name: raw for name, raw in snapshot.items() if is_rc_asset(name)}
    require('assets/' + ASSET in expected and 'assets/' + INDEX in expected, 'Missing catalog snapshot')
    with ZipFile(apk) as archive:
        entries = [info for info in archive.infolist() if is_rc_asset(info.filename) and not info.is_dir()]
        names = [info.filename for info in entries]
        require(len(names) == len(set(names)), 'Duplicate APK catalog path')
        require(set(names) == set(expected), 'Missing or unexpected APK catalog assets')
        for info in entries:
            raw = expected[info.filename]
            require(info.file_size == len(raw), f'APK catalog size mismatch: {info.filename}')
            require(digest(archive.read(info)) == digest(raw), f'APK catalog digest mismatch: {info.filename}')
