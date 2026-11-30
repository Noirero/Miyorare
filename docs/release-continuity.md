# Release Continuity engineering contract

This documents the candidate implementation interface. It does not activate a
governing document, approve any content, or authorize release publication.
Production content is prepared separately after the applicable promotion and
owner-approved governance changes.

## Content inputs

- The complete bilingual Markdown body remains in .github/release-notes.md.
- The proposed main-owned .github/release-highlights/<version>.json records use
  the bounded schema-1 catalog, with popupEntryIds referring to the full entries.
- A separate .github/release-highlights/approval.json manifest binds the
  externally reviewed content package. It must not be generated and trusted by
  the release job itself.

The manifest has schemaVersion (integer 1), version (canonical stable version),
auditedSourceSha (exact main commit before the content-only delta),
sourceFingerprint (from git_tree and source_fingerprint), notesSha256,
catalogSha256 (version to raw catalog SHA-256 for the exact rolling window),
changedVersions (the exact approved added or corrected catalog versions),
inventory (version to releaseId and sorted asset id/name/digest records for the
historical window), and signingCertificateSha256 (independently verified
official signer fingerprint).

Compute the source fingerprint using the exact exclusion set: the notes file,
the approval manifest, and only the explicitly approved changed catalog paths.
The gate verifies the actual content-only delta against the audited commit,
keeps all existing historical catalogs, and rejects unapproved changes.
Catalog eviction from the packaged window never deletes source history.

The owner reviews the manifest and content bytes together; the manual stable
workflow requires the independently approved manifest SHA-256 as an explicit
dispatch input. The repository owner is required as both original and triggering
actor. This binds the release to an explicit trusted dispatch input, but cannot
establish semantic correctness of notes or substitute for the content review.
The revised content ownership and approval procedure require separate approval.

## Build and verification

The stable workflow remains manual and main-only. The release version resolver
is unchanged. It reads all GitHub Releases API pages and rejects ambiguous or
unsealed APK records. The current release plus up to nine earlier official APK
versions determines the offline window. Drafts, prereleases, Source Pack and
tag-only records are not historical APK releases.

The gate reads approved bytes from Git objects, stages one fresh snapshot,
generates the existing bilingual changelog resources with the unchanged
converter, and uses the same snapshot for publication. Debug fixture assets
are not production assets. Preview and other nonstable builds must identify
themselves as test builds and never render stable content as their own.

The packaged APK is checked against the snapshot, installed version/code,
application identity, both localized compiled changelog values and the approved
signing certificate. Before publication, the workflow refreshes inventory,
checks the source ref and target tag, verifies artifact hashes again, and pins
the release target to the original source SHA. GitHub does not provide a single
atomic transaction for checking the main ref and creating a release; a final
remote tag/body/asset digest check reports mismatches without silent rollback.

## Validation

The existing PR compile and promotion candidate jobs execute the synthetic
Python contracts, including a compiled-resource readback using Android SDK
tools. The Android runtime suite covers the debug-only rolling history fixture
and popup selection. Physical-device acceptance and the separately approved
production content/release checks remain required as applicable.
