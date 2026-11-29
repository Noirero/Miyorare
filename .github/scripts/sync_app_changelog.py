#!/usr/bin/env python3
"""Package the approved bilingual release notes for a stable APK and its GitHub release."""

import argparse
import re
import xml.etree.ElementTree as ET
from pathlib import Path

INDONESIAN_SUMMARY = "<summary><strong>🇮🇩 Bahasa Indonesia</strong></summary>"
VERSION_HEADER = re.compile(r"## Miyorare v(\d+\.\d+\.\d+)")


def split_notes(notes: str, version: str) -> tuple[str, str]:
    heading, _, body = notes.strip().partition("\n")
    match = VERSION_HEADER.fullmatch(heading.rstrip("\r"))
    if not match or match.group(1) != version:
        raise ValueError(f"Release notes heading must be ## Miyorare v{version}")
    body = body.replace("\r\n", "\n")
    # The release-notes contract has one English body and one Indonesian details block.
    pattern = (
        r"(?P<en>.*?)\n<details>\n"
        + re.escape(INDONESIAN_SUMMARY)
        + r"\n(?P<id>.*?)\n</details>\s*"
    )
    match = re.fullmatch(pattern, body, flags=re.DOTALL)
    if not match:
        raise ValueError("Expected exactly one trailing Indonesian details block")
    en, id_ = (match.group(lang).strip() for lang in ("en", "id"))
    for content in (en, id_):
        if not content or re.search(
            r"<(?:/?details\b|/?summary\b)|^## Miyorare v|<!-- MIYORARE_RELEASE_",
            content,
            flags=re.MULTILINE,
        ):
            raise ValueError("Empty language body or unexpected release-note wrapper")
    return en, id_


def android_string_xml(body: str) -> bytes:
    # XML escaping alone is insufficient: AAPT also interprets Android string escapes.
    # Quoting the entire value preserves Markdown spaces; explicit escapes preserve
    # line breaks, literal backslashes and quotation marks.
    escaped = (
        body.replace("\\", "\\\\")
        .replace('"', '\\"')
        .replace("'", "\\'")
        .replace("\t", "\\t")
        .replace("\n", "\\n")
    )
    root = ET.Element("resources")
    item = ET.SubElement(
        root, "string", {"name": "changelog_current_body", "formatted": "false"}
    )
    item.text = '"' + escaped + '"'
    ET.indent(root, space="    ")
    return ET.tostring(root, encoding="utf-8", xml_declaration=True) + b"\n"


def synchronize(notes_path: Path, version: str, res_dir: Path, snapshot: Path) -> None:
    # Validate both languages before writing anything. Publish exactly the input bytes
    # that were used to generate the APK, not a second read after Gradle has run.
    raw = notes_path.read_bytes()
    en, id_ = split_notes(raw.decode("utf-8"), version)
    outputs = {
        res_dir / "values/changelog_current.xml": android_string_xml(en),
        res_dir / "values-in/changelog_current.xml": android_string_xml(id_),
        snapshot: raw,
    }
    for path, content in outputs.items():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--notes", type=Path, required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--res-dir", type=Path, required=True)
    parser.add_argument("--snapshot", type=Path, required=True)
    args = parser.parse_args()
    try:
        synchronize(args.notes, args.version, args.res_dir, args.snapshot)
    except (OSError, ValueError) as exc:
        parser.exit(1, f"Changelog synchronization failed: {exc}\n")
    print(f"Prepared bilingual changelog for v{args.version}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
