from pathlib import Path
import re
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


if __name__ == "__main__":
    unittest.main()
