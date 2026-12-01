"""Secret-free tests of SDK selection/provisioning; native checks run separately."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name('setup-sdk-verifiers.sh')


class SdkVerifierTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.sdk = self.root / 'sdk'
        self.envfile = self.root / 'env'
        self.calls = self.root / 'calls'
        self.env = dict(os.environ, ANDROID_HOME=str(self.sdk), GITHUB_ENV=str(self.envfile),
                        SDK_INSTALL_CALLS=str(self.calls))

    def executable(self, path, body='exit 0\n'):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('#!/usr/bin/env bash\n' + body)
        path.chmod(0o755)

    def package(self, relative, revision, tools):
        directory = self.sdk / relative
        directory.mkdir(parents=True, exist_ok=True)
        (directory / 'source.properties').write_text(f'Pkg.Revision={revision}\n')
        for tool in tools:
            self.executable(directory / tool)

    def pinned(self):
        self.package('build-tools/37.0.0', '37.0.0', ['aapt2', 'apksigner', 'zipalign'])
        self.package('cmdline-tools/20.0', '20.0', ['bin/apkanalyzer'])

    def setup(self):
        return subprocess.run(['bash', str(SCRIPT)], env=self.env, capture_output=True, text=True)

    def check_paths(self):
        values = dict(line.split('=', 1) for line in self.envfile.read_text().splitlines())
        self.assertEqual(values, {
            'MIYORARE_APKSIGNER': str(self.sdk / 'build-tools/37.0.0/apksigner'),
            'MIYORARE_AAPT2': str(self.sdk / 'build-tools/37.0.0/aapt2'),
            'MIYORARE_ZIPALIGN': str(self.sdk / 'build-tools/37.0.0/zipalign'),
            'MIYORARE_APKANALYZER': str(self.sdk / 'cmdline-tools/20.0/bin/apkanalyzer'),
        })

    def test_coexisting_versions_never_selected(self):
        self.pinned()
        self.package('build-tools/99.0.0', '99.0.0', ['aapt2', 'apksigner', 'zipalign'])
        self.package('cmdline-tools/latest', '99.0', ['bin/apkanalyzer'])
        result = self.setup()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.check_paths()

    def test_install_exact_missing_package(self):
        self.package('build-tools/37.0.0', '37.0.0', ['aapt2', 'apksigner', 'zipalign'])
        self.executable(self.sdk / 'cmdline-tools/latest/bin/sdkmanager', '''
set -eu
printf '%s\\n' "$@" > "$SDK_INSTALL_CALLS"
mkdir -p "$ANDROID_HOME/cmdline-tools/20.0/bin"
printf 'Pkg.Revision=20.0\\n' > "$ANDROID_HOME/cmdline-tools/20.0/source.properties"
printf '#!/usr/bin/env bash\\nexit 0\\n' > "$ANDROID_HOME/cmdline-tools/20.0/bin/apkanalyzer"
chmod +x "$ANDROID_HOME/cmdline-tools/20.0/bin/apkanalyzer"
''')
        result = self.setup()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.calls.read_text().splitlines(),
                         [f'--sdk_root={self.sdk}', '--install', 'cmdline-tools;20.0'])
        self.check_paths()

    def test_missing_installer_fails_without_fallback(self):
        self.package('build-tools/99.0.0', '99.0.0', ['aapt2', 'apksigner', 'zipalign'])
        self.package('cmdline-tools/latest', '99.0', ['bin/apkanalyzer'])
        result = self.setup()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('sdkmanager unavailable', result.stderr)
        self.assertFalse(self.envfile.exists())

    def test_failed_install_fails_closed(self):
        self.executable(self.sdk / 'cmdline-tools/latest/bin/sdkmanager', 'exit 1\n')
        result = self.setup()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Exact SDK package installation failed', result.stderr)
        self.assertFalse(self.envfile.exists())

    def test_wrong_revision_fails_closed(self):
        self.pinned()
        (self.sdk / 'cmdline-tools/20.0/source.properties').write_text('Pkg.Revision=99.0\n')
        result = self.setup()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Expected SDK package revision 20.0', result.stderr)
        self.assertFalse(self.envfile.exists())

    def test_missing_executable_fails_closed(self):
        self.pinned()
        (self.sdk / 'build-tools/37.0.0/apksigner').chmod(0o644)
        result = self.setup()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Missing executable', result.stderr)
        self.assertFalse(self.envfile.exists())


if __name__ == '__main__':
    unittest.main()
