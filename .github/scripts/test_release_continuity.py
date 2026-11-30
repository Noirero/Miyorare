import copy
from dataclasses import replace
import json
import unittest
from unittest.mock import patch

from release_continuity import (
    ASSET, INDEX, ApprovedContent, PublishedRelease, digest, encode_json,
    parse_catalog, popup_entries, prepare_release_content, rolling_versions,
)
from sync_app_changelog import INDONESIAN_SUMMARY, android_string_xml


# Synthetic test data only. Never install these as production assets.
CURRENT = "9.0.12"
SOURCE = "a" * 64


def catalog(version=CURRENT):
    return {
        "schemaVersion": 1, "version": version, "contentId": f"synthetic-{version}",
        "summary": {"en": "Synthetic fixes", "id": "Perbaikan sintetis"},
        "entries": [
            {"id": "first", "category": "FIXED", "title": {"en": "Fix A", "id": "Perbaikan A"},
             "description": {"en": "Synthetic A", "id": "Sintetis A"}},
            {"id": "second", "category": "IMPROVED", "title": {"en": "Change B", "id": "Perubahan B"},
             "description": {"en": "Synthetic B", "id": "Sintetis B"}, "destination": "DOWNLOADS"},
        ],
        "popupEntryIds": ["first"],
    }


def notes(version=CURRENT):
    return (f"## Miyorare v{version}\n\nSynthetic notes\n<details>\n{INDONESIAN_SUMMARY}\n"
            "Catatan sintetis\n</details>\n").encode()


class RollingTests(unittest.TestCase):
    def test_9_10_11_window(self):
        for count in (8, 9, 10):
            with self.subTest(count=count):
                releases = [PublishedRelease(f"v9.0.{n}", True) for n in range(1, count + 1)]
                expected = (CURRENT, *(f"9.0.{n}" for n in range(count, max(0, count - 9), -1)))
                self.assertEqual(rolling_versions(CURRENT, releases), expected)
                self.assertEqual(len(releases), count)

    def test_non_official_drafts_prereleases_and_gaps(self):
        releases = [PublishedRelease("v9.0.2", True), PublishedRelease("source-pack", False),
                    PublishedRelease("v9.0.11", True, draft=True),
                    PublishedRelease("v9.0.10", True, prerelease=True),
                    PublishedRelease("v9.0.8", False), PublishedRelease("v9.0.5", True)]
        self.assertEqual(rolling_versions(CURRENT, releases), (CURRENT, "9.0.5", "9.0.2"))

    def test_numeric_order(self):
        self.assertEqual(rolling_versions(CURRENT, [PublishedRelease("v9.0.9", True),
                                                    PublishedRelease("v9.0.10", True)]),
                         (CURRENT, "9.0.10", "9.0.9"))

    def test_empty_history(self):
        self.assertEqual(rolling_versions(CURRENT, []), (CURRENT,))

    def test_duplicate_invalid_and_non_monotonic_versions(self):
        for releases in ([PublishedRelease("v9.0.1", True)] * 2,
                         [PublishedRelease("v9.0.12", True)], [PublishedRelease("v9.0.13", True)],
                         [PublishedRelease("v9.0.01", True)], [PublishedRelease("v9.0", True)],
                         [PublishedRelease("9.0.1", True)], [PublishedRelease("v9.0.1", "yes")]):
            with self.subTest(releases=releases), self.assertRaises(ValueError):
                rolling_versions(CURRENT, releases)


class CatalogTests(unittest.TestCase):
    def test_popup_references_full_catalog_without_duplicate_text(self):
        record = parse_catalog(encode_json(catalog()), CURRENT)
        self.assertEqual([e["id"] for e in popup_entries(record)], ["first"])
        self.assertEqual(len(record["entries"]), 2)
        self.assertIs(popup_entries(record)[0], record["entries"][0])

    def test_fix_only(self):
        record = catalog()
        record["entries"] = record["entries"][:1]
        self.assertEqual(popup_entries(parse_catalog(encode_json(record), CURRENT))[0]["category"], "FIXED")

    def test_popup_order(self):
        record = catalog()
        record["popupEntryIds"] = ["second", "first"]
        self.assertEqual([e["id"] for e in popup_entries(parse_catalog(encode_json(record), CURRENT))],
                         ["second", "first"])

    def test_version_identity(self):
        with self.assertRaises(ValueError):
            parse_catalog(encode_json(catalog("9.0.11")), CURRENT)

    def test_schema_fixture_and_bad_identity(self):
        for key, value in (("schemaVersion", 2), ("schemaVersion", True), ("fixture", True),
                           ("fixture", "false"), ("contentId", " "), ("contentId", "a" * 101)):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                parse_catalog(encode_json({**catalog(), key: value}), CURRENT)

    def test_missing_and_invalid_localization(self):
        for value in ({"en": "Only English"}, {"en": "x", "id": " "}, {"en": 1, "id": "x"},
                      {"en": "🙂" * 1001, "id": "x"}, {"en": "x", "id": "x", "fr": "x"}):
            with self.subTest(value=str(value)[:40]), self.assertRaises(ValueError):
                parse_catalog(encode_json({**catalog(), "summary": value}), CURRENT)

    def test_bad_entries_and_routes(self):
        for field, value in (("destination", "WHATS_NEW"), ("destination", "https://example.org"),
                             ("destination", {}), ("category", "UNKNOWN"), ("id", " "),
                             ("title", {"en": "x"}), ("description", None)):
            record = catalog()
            record["entries"][0][field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                parse_catalog(encode_json(record), CURRENT)

    def test_null_destination(self):
        record = catalog()
        record["entries"][0]["destination"] = None
        self.assertIsNone(parse_catalog(encode_json(record), CURRENT)["entries"][0]["destination"])

    def test_duplicate_ids_and_no_silent_truncation(self):
        for entries in ([], [catalog()["entries"][0]] * 2,
                        [{**catalog()["entries"][0], "id": str(i)} for i in range(21)]):
            with self.subTest(count=len(entries)), self.assertRaises(ValueError):
                parse_catalog(encode_json({**catalog(), "entries": entries}), CURRENT)

    def test_missing_duplicate_and_unknown_popup_ids(self):
        for selection in (None, [], ["first", "first"], ["unknown"], [{}], "first"):
            with self.subTest(selection=selection), self.assertRaises(ValueError):
                parse_catalog(encode_json({**catalog(), "popupEntryIds": selection}), CURRENT)
        record = catalog()
        del record["popupEntryIds"]
        with self.assertRaises(ValueError):
            parse_catalog(encode_json(record), CURRENT)

    def test_invalid_json_duplicate_keys_and_character_bound(self):
        for raw in (b"{", b"\xff", b'{"version":"a","version":"b"}',
                    b'{"schemaVersion":NaN}', encode_json(catalog()) + b" " * 65536):
            with self.subTest(raw=raw[:30]), self.assertRaises(ValueError):
                parse_catalog(raw, CURRENT)


class PackageTests(unittest.TestCase):
    def setUp(self):
        self.releases = [PublishedRelease(f"v9.0.{i}", True) for i in range(1, 12)]
        self.catalogs = {v: encode_json(catalog(v)) for v in [CURRENT, *(f"9.0.{i}" for i in range(1, 12))]}
        self.notes = notes()
        self.approval = self.approve()

    def approve(self):
        return ApprovedContent(CURRENT, SOURCE, digest(self.notes),
                               {v: digest(self.catalogs[v]) for v in rolling_versions(CURRENT, self.releases) if v in self.catalogs})

    def prepare(self, approval=None, source=SOURCE):
        return prepare_release_content(CURRENT, self.releases, self.catalogs, self.notes,
                                       approval or self.approval, source)

    def test_package_membership_current_and_readback(self):
        original = copy.deepcopy(self.catalogs)
        output = self.prepare()
        index = json.loads(output[f"assets/{INDEX}"])
        self.assertEqual(index["currentVersion"], CURRENT)
        self.assertEqual(len(index["releases"]), 10)
        self.assertEqual(index["releases"][0]["asset"], ASSET)
        self.assertEqual(index["releases"][-1]["version"], "9.0.3")
        for entry in index["releases"]:
            raw = output["assets/" + entry["asset"]]
            self.assertEqual(digest(raw), entry["sha256"])
            self.assertEqual(parse_catalog(raw, entry["version"])["contentId"], entry["contentId"])
        self.assertNotIn("assets/whats-new-history/9.0.2.json", output)
        self.assertEqual(self.catalogs, original)

    def test_successive_release_snapshots_including_fix_only_update(self):
        # Simulate three successive official releases, not three publications.
        published = [PublishedRelease(f"v9.0.{i}", True) for i in range(1, 9)]
        catalogs = {f"9.0.{i}": encode_json(catalog(f"9.0.{i}")) for i in range(1, 9)}
        for number in (9, 10, 11):
            version = f"9.0.{number}"
            with self.subTest(version=version):
                previous_catalogs = dict(catalogs)
                record = catalog(version)
                for entry in record["entries"]:
                    entry["id"] += f"-{number}"
                    entry["title"] = {"en": f"Change {entry['id']}", "id": f"Perubahan {entry['id']}"}
                if number == 11:
                    for entry in record["entries"]:
                        entry["category"] = "FIXED"
                        entry.pop("destination", None)
                    record["summary"] = {"en": "Reliability fixes only", "id": "Hanya perbaikan keandalan"}
                record["popupEntryIds"] = [f"first-{number}"]
                catalogs[version] = encode_json(record)
                en = f"Synthetic {'fixes' if number == 11 else 'changes'} for {version}"
                id_ = f"{'Perbaikan' if number == 11 else 'Perubahan'} sintetis {version}"
                release_notes = (f"## Miyorare v{version}\n\n{en}\n<details>\n{INDONESIAN_SUMMARY}\n"
                                 f"{id_}\n</details>\n").encode()
                # The expected membership is independent of rolling_versions().
                expected = [f"9.0.{i}" for i in range(number, max(0, number - 10), -1)]
                approval = ApprovedContent(version, SOURCE, digest(release_notes),
                                           {v: digest(catalogs[v]) for v in expected})
                snapshot = prepare_release_content(version, published, catalogs, release_notes, approval, SOURCE)
                index = json.loads(snapshot[f"assets/{INDEX}"])
                self.assertEqual(index["currentVersion"], version)
                self.assertEqual([r["version"] for r in index["releases"]], expected)
                expected_assets = {f"assets/{INDEX}", f"assets/{ASSET}"}
                for position, item in enumerate(index["releases"]):
                    v = item["version"]
                    path = ASSET if position == 0 else f"whats-new-history/{v}.json"
                    self.assertEqual(item["asset"], path)
                    expected_assets.add(f"assets/{path}")
                    raw = snapshot[f"assets/{path}"]
                    self.assertEqual(raw, catalogs[v])
                    self.assertEqual(item["sha256"], digest(raw))
                    self.assertEqual(item["contentId"], parse_catalog(raw, v)["contentId"])
                self.assertEqual({p for p in snapshot if p.startswith("assets/")}, expected_assets)
                current = parse_catalog(snapshot[f"assets/{ASSET}"], version)
                self.assertEqual(current, record)
                self.assertEqual([e["id"] for e in popup_entries(current)], [f"first-{number}"])
                self.assertEqual(len(current["entries"]), 2)
                self.assertEqual(snapshot["stable-release-notes.md"], release_notes)
                self.assertEqual(snapshot["res/values/changelog_current.xml"], android_string_xml(en))
                self.assertEqual(snapshot["res/values-in/changelog_current.xml"], android_string_xml(id_))
                self.assertEqual({v: catalogs[v] for v in previous_catalogs}, previous_catalogs)
                if number == 11:
                    self.assertEqual({e["category"] for e in current["entries"]}, {"FIXED"})
                    self.assertTrue(all(e.get("destination") is None for e in current["entries"]))
                    self.assertNotIn("assets/whats-new-history/9.0.1.json", snapshot)
                    self.assertIn("9.0.1", catalogs)
                published.append(PublishedRelease(f"v{version}", True))

    def test_changelog_exact_snapshot_and_bilingual_resources(self):
        output = self.prepare()
        self.assertEqual(output["stable-release-notes.md"], self.notes)
        self.assertEqual(output["res/values/changelog_current.xml"], android_string_xml("Synthetic notes"))
        self.assertEqual(output["res/values-in/changelog_current.xml"], android_string_xml("Catatan sintetis"))

    def test_skipped_versions_only_current_popup(self):
        output = self.prepare()
        current = parse_catalog(output[f"assets/{ASSET}"], CURRENT)
        self.assertEqual(current["version"], CURRENT)
        self.assertEqual([e["id"] for e in popup_entries(current)], ["first"])

    def test_missing_approved_history_is_rejected(self):
        del self.catalogs["9.0.5"]
        with self.assertRaisesRegex(ValueError, "Missing official catalog"):
            self.prepare()

    def test_unapproved_content_and_stale_source(self):
        with self.assertRaisesRegex(ValueError, "Stale"):
            self.prepare(source="b" * 64)
        self.catalogs[CURRENT] += b" "
        with self.assertRaisesRegex(ValueError, "Unapproved catalog"):
            self.prepare()

    def test_unapproved_notes(self):
        self.notes += b" "
        with self.assertRaisesRegex(ValueError, "Unapproved release notes"):
            self.prepare()

    def test_wrong_approval_version_and_membership(self):
        with self.assertRaisesRegex(ValueError, "Approval version"):
            self.prepare(replace(self.approval, version="9.0.11"))
        # Remove one selected version to change the approved rolling membership.
        self.releases = [r for r in self.releases if r.tag not in ("v9.0.2", "v9.0.11")]
        with self.assertRaisesRegex(ValueError, "rolling membership"):
            self.prepare()

    def test_structural_validation_even_when_hash_matches(self):
        self.catalogs[CURRENT] = encode_json({**catalog(), "fixture": True})
        with self.assertRaisesRegex(ValueError, "fixture"):
            self.prepare(self.approve())

    def test_wrong_notes_version_and_missing_language_even_when_approved(self):
        for invalid in (notes("9.0.11"), b"## Miyorare v9.0.12\nOnly English\n"):
            self.notes = invalid
            with self.subTest(notes=invalid), self.assertRaises(ValueError):
                self.prepare(self.approve())

    def test_no_output_generated_if_any_catalog_invalid(self):
        self.catalogs["9.0.3"] = b"{}"
        with patch("release_continuity.android_string_xml") as converter:
            with self.assertRaises(ValueError):
                self.prepare(self.approve())
            converter.assert_not_called()


if __name__ == "__main__":
    unittest.main()
