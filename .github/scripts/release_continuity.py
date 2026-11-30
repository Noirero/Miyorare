"""Prepare offline release content from an explicitly approved snapshot.

Pure build-side functions: no GitHub calls, signing, writes or publication.
The caller must supply a verified official APK inventory and a source-tree
fingerprint calculated by the eventual release gate, not an approval flag.
"""
from __future__ import annotations

from dataclasses import dataclass
from hashlib import sha256
import json
import re
from typing import Mapping, Sequence

from sync_app_changelog import android_string_xml, split_notes

HISTORY_LIMIT = 10
MAX_CHARS = 65_536
VERSION = re.compile(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)")
SHA256 = re.compile(r"[0-9a-f]{64}")
CATEGORIES = {"NEW", "IMPROVED", "FIXED"}
DESTINATIONS = {
    "SCREEN_TRANSITIONS", "APPEARANCE", "READER_JOURNEY", "DISCOVERY_HUB",
    "DOWNLOADS", "SOURCES_EXTENSIONS", "BACKUP_RESTORE", "NAVIGATION_CONFIGURATION",
}
ASSET = "whats-new.json"
INDEX = "whats-new-history/index.json"


@dataclass(frozen=True)
class PublishedRelease:
    tag: str
    official_apk: bool
    draft: bool = False
    prerelease: bool = False


@dataclass(frozen=True)
class ApprovedContent:
    version: str
    source_fingerprint: str
    notes_sha256: str
    catalog_sha256: Mapping[str, str]


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def digest(raw: bytes) -> str:
    return sha256(raw).hexdigest()


def version_key(version: str) -> tuple[int, int, int]:
    require(isinstance(version, str) and VERSION.fullmatch(version) is not None,
            "Expected a canonical stable version")
    return tuple(map(int, version.split(".")))


def rolling_versions(current: str, releases: Sequence[PublishedRelease]) -> tuple[str, ...]:
    current_key = version_key(current)
    versions = set()
    for release in releases:
        require(all(type(flag) is bool for flag in (
            release.official_apk, release.draft, release.prerelease)), "Invalid release classification")
        if release.draft or release.prerelease or not release.official_apk:
            continue
        require(isinstance(release.tag, str) and release.tag.startswith("v"),
                "Official APK release must have a stable tag")
        version = release.tag[1:]
        require(version_key(version) < current_key, "Target must be newer than published APK releases")
        require(version not in versions, f"Duplicate official release: {version}")
        versions.add(version)
    return (current, *sorted(versions, key=version_key, reverse=True)[:HISTORY_LIMIT - 1])


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def invalid_constant(value):
    raise ValueError(f"Invalid JSON constant: {value}")


def utf16_length(value: str) -> int:
    # Match String.length in the existing Android catalog parser.
    return len(value.encode("utf-16-le")) // 2


def bounded_text(value, limit: int, label: str) -> str:
    require(isinstance(value, str) and bool(value.strip()) and utf16_length(value) <= limit,
            f"Invalid {label}")
    return value


def localized(value, label: str) -> None:
    require(isinstance(value, dict) and set(value) == {"en", "id"},
            f"Missing or unexpected language in {label}")
    for language in ("en", "id"):
        bounded_text(value[language], 2000, f"{label}.{language}")


def parse_catalog(raw: bytes, expected_version: str) -> dict:
    """Validate the existing schema-1 record plus the proposed popup entry selection.

    Stable only. The debug parser and fixture behavior remain unchanged.
    """
    version_key(expected_version)
    require(len(raw) <= MAX_CHARS * 4, "Catalog exceeds byte safety bound")
    decoded = raw.decode("utf-8")
    require(utf16_length(decoded) <= MAX_CHARS, "Catalog exceeds character safety bound")
    root = json.loads(decoded, object_pairs_hook=unique_object, parse_constant=invalid_constant)
    require(isinstance(root, dict), "Catalog must be an object")
    required = {"schemaVersion", "version", "contentId", "summary", "entries", "popupEntryIds"}
    require(required <= root.keys() <= required | {"fixture"}, "Invalid catalog fields")
    require(type(root["schemaVersion"]) is int and root["schemaVersion"] == 1, "Unsupported schema")
    require(root["version"] == expected_version, "Catalog version mismatch")
    require(root.get("fixture", False) is False, "Stable catalog cannot be a fixture")
    bounded_text(root["contentId"], 100, "content identity")
    localized(root["summary"], "summary")
    entries = root["entries"]
    require(isinstance(entries, list) and 1 <= len(entries) <= 20, "Expected 1–20 entries")
    ids = set()
    for entry in entries:
        fields = {"id", "category", "title", "description"}
        require(isinstance(entry, dict) and fields <= entry.keys() <= fields | {"destination"},
                "Invalid entry fields")
        entry_id = bounded_text(entry["id"], 100, "entry ID")
        require(entry_id not in ids, "Duplicate entry ID")
        ids.add(entry_id)
        require(isinstance(entry["category"], str) and entry["category"] in CATEGORIES, "Invalid category")
        localized(entry["title"], "title")
        localized(entry["description"], "description")
        destination = entry.get("destination")
        require(destination is None or (isinstance(destination, str) and destination in DESTINATIONS),
                "Unsafe destination")
    selection = root["popupEntryIds"]
    require(isinstance(selection, list) and bool(selection), "Missing popup selection")
    require(all(isinstance(item, str) and item in ids for item in selection), "Unknown popup entry ID")
    require(len(set(selection)) == len(selection), "Duplicate popup entry ID")
    return root


def popup_entries(catalog: dict) -> tuple[dict, ...]:
    """Select approved entries in explicit order, without duplicate authored text."""
    by_id = {entry["id"]: entry for entry in catalog["entries"]}
    return tuple(by_id[entry_id] for entry_id in catalog["popupEntryIds"])


def encode_json(value) -> bytes:
    return (json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + "\n").encode("utf-8")


def prepare_release_content(
    current: str,
    releases: Sequence[PublishedRelease],
    catalogs: Mapping[str, bytes],
    notes: bytes,
    approved: ApprovedContent,
    observed_source_fingerprint: str,
) -> dict[str, bytes]:
    """Return one in-memory output snapshot; raise before returning on any bad input.

    Inventory classification, owner approval provenance, Git-tree fingerprint
    computation and actual route availability belong to the future integration gate.
    No production output is written and no archived source record is removed.
    """
    versions = rolling_versions(current, releases)
    require(approved.version == current, "Approval version mismatch")
    require(isinstance(observed_source_fingerprint, str) and SHA256.fullmatch(observed_source_fingerprint)
            and approved.source_fingerprint == observed_source_fingerprint, "Stale approved source fingerprint")
    require(digest(notes) == approved.notes_sha256, "Unapproved release notes bytes")
    require(set(approved.catalog_sha256) == set(versions), "Approval does not bind exact rolling membership")
    en, id_ = split_notes(notes.decode("utf-8"), current)
    assets = {}
    index = []
    for version in versions:
        require(version in catalogs, f"Missing official catalog: {version}")
        raw = catalogs[version]
        require(digest(raw) == approved.catalog_sha256[version], f"Unapproved catalog bytes: {version}")
        catalog = parse_catalog(raw, version)
        path = ASSET if version == current else f"whats-new-history/{version}.json"
        assets[path] = raw
        index.append({"version": version, "contentId": catalog["contentId"], "asset": path,
                      "sha256": digest(raw)})
    assets[INDEX] = encode_json({"schemaVersion": 1, "currentVersion": current, "releases": index})
    # Use the existing changelog converter, preserving the exact publication bytes.
    return {
        **{f"assets/{path}": raw for path, raw in assets.items()},
        "res/values/changelog_current.xml": android_string_xml(en),
        "res/values-in/changelog_current.xml": android_string_xml(id_),
        "stable-release-notes.md": notes,
    }
