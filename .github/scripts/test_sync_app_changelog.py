import os
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from sync_app_changelog import android_string_xml, split_notes, synchronize


VERSION = "1.4.30"
EN = "### What's New\n\n- **Reading** — 100% & <better>.\n  \"Quoted\" C:\\Books"
ID = "### Yang Baru\n\n- **Membaca** — 100% & <baik>.\n  Bahasa Indonesia 🇮🇩"


def notes(en=EN, id_=ID):
    return (
        f"## Miyorare v{VERSION}\n\n{en}\n\n"
        "<details>\n<summary><strong>🇮🇩 Bahasa Indonesia</strong></summary>\n\n"
        f"{id_}\n\n</details>\n"
    )


class ChangelogTests(unittest.TestCase):
    def test_bilingual_body_exact_and_no_github_wrappers(self):
        self.assertEqual(split_notes(notes(), VERSION), (EN, ID))

    def test_crlf(self):
        self.assertEqual(split_notes(notes().replace("\n", "\r\n"), VERSION), (EN, ID))

    def test_reject_wrong_version(self):
        with self.assertRaisesRegex(ValueError, "heading"):
            split_notes(notes(), "1.4.31")

    def test_reject_missing_empty_duplicate_or_extra_language(self):
        invalid = [
            "",
            notes(en=""),
            notes(id_=""),
            notes().split("<details>")[0],
            notes().replace("</details>", ""),
            notes().replace("Bahasa Indonesia</strong>", "English</strong>"),
            notes() + "Unexpected content",
            notes(id_="<details>\nNested\n</details>"),
            notes(en="## Miyorare v1.4.30\n\nDuplicate heading"),
        ]
        for source in invalid:
            with self.subTest(source=source):
                with self.assertRaises(ValueError):
                    split_notes(source, VERSION)

    def test_android_escaping(self):
        xml = android_string_xml("  @a?b & <x> \"q\" 's' \\n\n\t100% 🇮🇩  ")
        item = ET.fromstring(xml).find("string")
        self.assertEqual(item.attrib, {"name": "changelog_current_body", "formatted": "false"})
        self.assertEqual(
            item.text,
            r'''"  @a?b & <x> \"q\" \'s\' \\n\n\t100% 🇮🇩  "''',
        )
        self.assertIn(b"&amp;", xml)
        self.assertIn(b"&lt;", xml)

    def test_snapshot_and_resources(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "notes.md"
            source.write_bytes(notes().encode("utf-8"))
            res, snapshot = root / "res", root / "build/notes.md"
            synchronize(source, VERSION, res, snapshot)
            self.assertEqual(snapshot.read_bytes(), source.read_bytes())
            for locale, body in (("values", EN), ("values-in", ID)):
                self.assertEqual(
                    (res / locale / "changelog_current.xml").read_bytes(),
                    android_string_xml(body),
                )

    def test_invalid_input_does_not_overwrite_existing_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "notes.md"
            source.write_text(notes(id_=""), encoding="utf-8")
            res, snapshot = root / "res", root / "snapshot.md"
            snapshot.write_bytes(b"previous")
            with self.assertRaises(ValueError):
                synchronize(source, VERSION, res, snapshot)
            self.assertEqual(snapshot.read_bytes(), b"previous")
            self.assertFalse(res.exists())

    def test_repository_notes_contract(self):
        source = Path(__file__).resolve().parents[1] / "release-notes.md"
        raw = source.read_text(encoding="utf-8")
        version = raw.splitlines()[0].removeprefix("## Miyorare v")
        en, id_ = split_notes(raw, version)
        self.assertTrue(en and id_)

    @unittest.skipUnless(os.environ.get("MIYORARE_AAPT2"), "Android SDK AAPT2 not configured")
    def test_generated_resources_compile_with_aapt2(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "notes.md"
            source.write_text(notes(), encoding="utf-8")
            res = root / "res"
            synchronize(source, VERSION, res, root / "snapshot.md")
            subprocess.run(
                [os.environ["MIYORARE_AAPT2"], "compile", "--dir", str(res),
                 "-o", str(root / "compiled.zip")],
                check=True,
            )
            self.assertTrue((root / "compiled.zip").is_file())


if __name__ == "__main__":
    unittest.main()
