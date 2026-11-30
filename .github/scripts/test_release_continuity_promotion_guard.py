from pathlib import Path
import subprocess
import tempfile
import unittest

from release_continuity_promotion_guard import check_promotion, PROTECTED_FILES, PROTECTED_ROOT


class PromotionProtectionTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.repo = Path(self.tmp.name)
        self.git('init', '-q')
        self.git('config', 'user.email', 'test@example.invalid')
        self.git('config', 'user.name', 'Synthetic Test')
        self.git('config', 'core.filemode', 'true')
        self.write('app.txt', 'baseline')
        for path in PROTECTED_FILES:
            self.write(path.decode(), 'protected baseline')
        self.write('.github/release-highlights/1.0.0.json', '{}')
        self.ancestor = self.commit()

    def git(self, *args):
        return subprocess.check_output(['git', '-C', str(self.repo), *args], stderr=subprocess.STDOUT).decode().strip()

    def write(self, path, content):
        target = self.repo / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content)

    def commit(self):
        self.git('add', '-A')
        self.git('commit', '-qm', 'Synthetic change')
        return self.git('rev-parse', 'HEAD')

    def reject(self, path, base=None):
        head = self.commit()
        with self.assertRaisesRegex(ValueError, 'Protected promotion paths') as failure:
            check_promotion(self.repo, base or self.ancestor, head)
        self.assertIn(path, str(failure.exception))

    def test_diverged_main_only_content_and_neighbor_are_allowed(self):
        self.write('.github/release-highlights/1.0.1.json', '{}')
        self.write('.github/release-notes.md', 'new main notes')
        base = self.commit()
        self.git('checkout', '--detach', self.ancestor)
        self.write('app.txt', 'candidate')
        self.write('.github/release-highlights-other/data.json', '{}')
        check_promotion(self.repo, base, self.commit())

    def test_each_existing_protected_file_is_blocked(self):
        for path in sorted(PROTECTED_FILES):
            with self.subTest(path=path):
                self.git('checkout', '--detach', self.ancestor)
                self.write(path.decode(), 'changed')
                self.reject(path.decode())

    def test_future_descendant_addition(self):
        path = '.github/release-highlights/nested/future.json'
        self.write(path, '{}')
        self.reject(path)

    def test_historical_deletion(self):
        path = '.github/release-highlights/1.0.0.json'
        (self.repo / path).unlink()
        self.reject(path)

    def test_mode_change(self):
        path = '.github/release-notes.md'
        (self.repo / path).chmod(0o755)
        self.reject(path)

    def test_type_change(self):
        path = '.github/release-notes.md'
        (self.repo / path).unlink()
        (self.repo / path).symlink_to('../app.txt')
        self.reject(path)

    def test_rename_out_of_protected_path(self):
        path = '.github/release-highlights/1.0.0.json'
        self.git('mv', path, 'moved.json')
        self.reject(path)

    def test_rename_into_protected_path(self):
        path = '.github/release-highlights/new.json'
        self.git('mv', 'app.txt', path)
        self.reject(path)

    def test_protected_root_even_when_directory_absent(self):
        self.git('rm', '-r', PROTECTED_ROOT.decode())
        base = self.commit()
        self.write(PROTECTED_ROOT.decode(), 'not a directory')
        self.reject(PROTECTED_ROOT.decode(), base)

    def test_wrong_checkout_and_invalid_ref_fail_closed(self):
        self.write('app.txt', 'candidate')
        head = self.commit()
        with self.assertRaisesRegex(ValueError, 'Checkout'):
            check_promotion(self.repo, head, self.ancestor)
        with self.assertRaisesRegex(ValueError, 'full commit SHA'):
            check_promotion(self.repo, 'HEAD', head)
        with self.assertRaises(subprocess.CalledProcessError):
            check_promotion(self.repo, '0' * 40, head)


if __name__ == '__main__':
    unittest.main()
