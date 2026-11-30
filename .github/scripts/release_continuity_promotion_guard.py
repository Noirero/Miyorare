"""Reject protected paths in the exact promotion PR delta, not main-only work."""
import argparse
from pathlib import Path
import re
import subprocess


PROTECTED_FILES = frozenset({
    b'.github/release-notes.md',
    b'.github/scripts/test_miyori_status.py',
    b'.github/workflows/manual-targeted-ci-diagnostics.yml',
    b'.github/workflows/miyorare-farm-pack-membership-sync.yml',
    b'.github/workflows/source-pack-contract.yml',
})
PROTECTED_ROOT = b'.github/release-highlights'


def git(repo, *args):
    return subprocess.check_output(['git', '-C', str(repo), *args])


def require_commit(repo, sha):
    if not re.fullmatch(r'[0-9a-f]{40}', sha):
        raise ValueError('Expected full commit SHA')
    if git(repo, 'rev-parse', '--verify', sha + '^{commit}').strip() != sha.encode('ascii'):
        raise ValueError('Expected exact commit object')


def check_promotion(repo, base, head):
    require_commit(repo, base)
    require_commit(repo, head)
    if git(repo, 'rev-parse', 'HEAD').strip() != head.encode('ascii'):
        raise ValueError('Checkout does not match promotion head')
    if git(repo, 'rev-parse', '--is-shallow-repository').strip() != b'false':
        raise ValueError('Promotion requires complete history')
    bases = git(repo, 'merge-base', '--all', base, head).splitlines()
    if len(bases) != 1:
        raise ValueError('Expected one unambiguous promotion merge base')
    # No rename detection: both old and new paths are present as delete/add.
    # NUL separation preserves whitespace and non-UTF8 Git path bytes.
    changed = git(repo, 'diff', '--no-ext-diff', '--no-renames', '--name-only', '-z',
                  bases[0].decode('ascii'), head, '--').split(b'\0')
    blocked = sorted(p for p in changed if p in PROTECTED_FILES or p == PROTECTED_ROOT
                     or p.startswith(PROTECTED_ROOT + b'/'))
    if blocked:
        raise ValueError('Protected promotion paths: ' + ', '.join(repr(p) for p in blocked))
    print(f'Protected promotion paths: none (base={base}, head={head}, merge-base={bases[0].decode()})')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path.cwd())
    parser.add_argument('--base', required=True)
    parser.add_argument('--head', required=True)
    args = parser.parse_args()
    try:
        check_promotion(args.repo, args.base, args.head)
    except (ValueError, subprocess.CalledProcessError, OSError) as exc:
        parser.exit(1, f'Promotion protection failed: {exc}\n')
