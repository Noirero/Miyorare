from pathlib import Path
import re
from textwrap import dedent
import unittest


WORKFLOWS = Path(__file__).resolve().parents[1] / "workflows"


class RuntimeSigningContractTests(unittest.TestCase):
    def test_runtime_release_uses_permanent_signing_credentials(self):
        workflow = (WORKFLOWS / "kotatsu-runtime-pack.yml").read_text(encoding="utf-8")
        step_name = "      - name: Build release host and release-signed runtime\n"
        self.assertEqual(workflow.count(step_name), 1)
        step = workflow.split(step_name, 1)[1].split("\n      - ", 1)[0]
        expected = {
            "RELEASE_STORE_B64": "KEYSTORE_BASE64",
            "RELEASE_STORE_PASSWORD": "RELEASE_STORE_PASSWORD",
            "RELEASE_KEY_ALIAS": "RELEASE_KEY_ALIAS",
            "RELEASE_KEY_PASSWORD": "RELEASE_KEY_PASSWORD",
        }
        # Inspect the signing step's env bindings without resolving any secrets.
        for env, secret in expected.items():
            with self.subTest(env=env):
                bindings = re.findall(rf"(?m)^          {env}: (.*)$", step)
                self.assertEqual(bindings, ["${{ secrets." + secret + " }}"])
        self.assertNotIn("secrets.RELEASE_STORE_B64", workflow)

    def test_runtime_create_and_edit_are_prereleases_with_the_same_notice(self):
        workflow = (WORKFLOWS / "kotatsu-runtime-pack.yml").read_text(encoding="utf-8")
        step = workflow.partition("      - name: Publish latest-compatible runtime\n")[2].split("\n      - ", 1)[0]
        self.assertIn("if: ${{ github.event_name == 'schedule' || inputs.publish }}", step)
        notes = step.partition("          RELEASE_NOTES: |-\n")[2].split("\n        run:", 1)[0]
        self.assertEqual(dedent(notes), (
            "**Internal Runtime Pack — Not a Miyorare Update**\n"
            "This internal runtime package is managed automatically by Miyorare. "
            "You do not need to download or install it manually.\n\n"
            "**Paket Runtime Internal — Bukan Pembaruan Miyorare**\n"
            "Paket runtime internal ini dikelola otomatis oleh Miyorare. "
            "Anda tidak perlu mengunduh atau memasangnya secara manual.\n\n"
            "Miyorare-managed Kotatsu parser runtime. Do not install manually."
        ))
        flags = '--prerelease --latest=false --notes "$RELEASE_NOTES"'
        self.assertEqual(re.findall(r"gh release (?:create|edit) .*", step), [
            f"gh release edit kotatsu-runtime-latest {flags}",
            f"gh release create kotatsu-runtime-latest --title 'Kotatsu Runtime Pack' {flags}",
        ])
        self.assertEqual(len(re.findall(r"gh release (?:create|edit)\b", workflow)), 2)

    def test_runtime_uploads_the_versioned_apk_before_the_manifest(self):
        workflow = (WORKFLOWS / "kotatsu-runtime-pack.yml").read_text(encoding="utf-8")
        self.assertIn('asset_name="kotatsu-runtime-${REVISION}-${sha}.apk"', workflow)
        self.assertIn("https://github.com/Noirero/Miyorare/releases/download/kotatsu-runtime-latest/{asset_name}", workflow)
        uploads = re.findall(
            r'gh release upload kotatsu-runtime-latest\s+"\$RUNNER_TEMP/runtime-release/([^"]+)"',
            workflow.replace("\\\n", ""),
        )
        self.assertEqual(uploads, ["$ASSET_NAME", "manifest.json"])


if __name__ == "__main__":
    unittest.main()
