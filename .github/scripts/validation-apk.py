#!/usr/bin/env python3
"""Trusted, opt-in packaging overlay for an exact Miyorare debug source commit."""
import argparse
import hashlib
import json
import re
import subprocess
import sys
import unittest
from unittest import mock
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "org.noirero.miyorare.validation"
LABEL = "Miyorare Validation"
ANDROID = "http://schemas.android.com/apk/res/android"
TOOLS = "http://schemas.android.com/tools"
ET.register_namespace("android", ANDROID)
ET.register_namespace("tools", TOOLS)
A = "{" + ANDROID + "}"
T = "{" + TOOLS + "}"
BLOCKED_PERMISSIONS = {
    "android.permission.MANAGE_EXTERNAL_STORAGE",
    "android.permission.READ_EXTERNAL_STORAGE",
    "android.permission.WRITE_EXTERNAL_STORAGE",
    "android.permission.READ_MEDIA_IMAGES",
    "android.permission.READ_MEDIA_VIDEO",
    "android.permission.READ_MEDIA_AUDIO",
    "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
    "android.permission.ACCESS_MEDIA_LOCATION",
    "android.permission.MANAGE_MEDIA",
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "android.permission.REQUEST_DELETE_PACKAGES",
}
SHA = re.compile(r"[0-9a-f]{40}")
VERSION = re.compile(r"[0-9]+(?:\.[0-9]+){2}(?:[-+][A-Za-z0-9.-]+)?")
KOTLIN = Path("app/src/main/kotlin/org/koitharu/kotatsu")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args])


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def once(text, old, new):
    require(text.count(old) == 1, "Unsupported source anchor: " + old[:100])
    return text.replace(old, new, 1)


def allocate(run_number, slot):
    require(run_number > 0 and slot in (0, 1), "Invalid build sequence")
    code = 1_000_000 + 2 * run_number + slot
    require(code <= 2_100_000_000, "Android versionCode exhausted")
    return code


def edit_gradle(text, code, version):
    require("applicationId = 'org.noirero.miyorare'" in text, "Unexpected base identity")
    require("buildConfigField 'boolean', 'SELF_UPDATE_SUPPORTED', 'false'" in text,
            "Expected debug self-update disabled by default")
    require(VERSION.fullmatch(version), "Unsupported version name")
    text, count = re.subn(r"(?m)^(\s*)versionCode = \d+$", lambda m: m[1] + f"versionCode = {code}", text)
    require(count == 1, "Expected exactly one versionCode")
    text, count = re.subn(r"(?m)^(\s*)versionName = '[^']+'$", lambda m: m[1] + f"versionName = '{version}'", text)
    require(count == 1, "Expected exactly one versionName")
    return once(text,
        "applicationIdSuffix = globalValidation ? '.debug.globalvalidation' : '.debug'",
        """if (project.findProperty('MIYORARE_VALIDATION') != 'true' || globalValidation) {
                throw new GradleException('Validation overlay requires exclusive MIYORARE_VALIDATION=true')
            }
            applicationIdSuffix = '.validation'
            signingConfig = null""")


def allowed_filter(node):
    actions = {e.get(A + "name") for e in node.findall("action")}
    categories = {e.get(A + "name") for e in node.findall("category")}
    if node.findall("data"):
        return False
    return (actions == {"android.intent.action.MAIN"} and
            categories == {"android.intent.category.LAUNCHER"}) or (
        bool(actions) and all(x and x.startswith("${applicationId}.action.") for x in actions)
        and not categories)


def read_xml(path):
    return ET.parse(path, parser=ET.XMLParser(target=ET.TreeBuilder(insert_comments=True)))


def isolate_manifest(tree, debug):
    root = tree.getroot()
    for node in list(root):
        if node.tag in ("uses-permission", "uses-permission-sdk-23") and node.get(A + "name") in BLOCKED_PERMISSIONS:
            root.remove(node)
    app = root.find("application")
    require(app is not None, "Missing application")
    if debug:
        # Remove permissions contributed by lower-priority manifests too.
        for permission in sorted(BLOCKED_PERMISSIONS):
            for tag in ("uses-permission", "uses-permission-sdk-23"):
                ET.SubElement(root, tag, {A + "name": permission, T + "node": "remove"})
    else:
        app.set(A + "label", LABEL)
        app.set(A + "allowBackup", "false")
        app.set(A + "requestLegacyExternalStorage", "false")
        for key in ("backupAgent", "dataExtractionRules", "fullBackupContent", "fullBackupOnly", "restoreAnyVersion"):
            app.attrib.pop(A + key, None)
        for provider in app.findall("provider"):
            if provider.get(A + "name") == "rikka.shizuku.ShizukuProvider":
                provider.set(A + "enabled", "false")
                provider.set(T + "replace", "android:enabled")
    for component in list(app):
        if component.tag not in ("activity", "activity-alias"):
            continue
        removed = False
        for intent in component.findall("intent-filter"):
            if not allowed_filter(intent):
                component.remove(intent)
                removed = True
        if removed and not component.findall("intent-filter"):
            component.set(A + "exported", "false")
    return tree


def own_storage(root):
    """Limit configured manga roots to the app's own directories in the validation overlay."""
    prefs = root / KOTLIN / "core/prefs/AppSettings.kt"
    store = root / KOTLIN / "download/domain/DownloadDestinationStore.kt"
    helper = root / KOTLIN / "core/prefs/ValidationStoragePolicy.kt"
    require(not helper.exists(), "Validation helper already exists")
    p = prefs.read_text()
    p = once(p, "class AppSettings @Inject constructor(@ApplicationContext context: Context) {",
             "class AppSettings @Inject constructor(@ApplicationContext private val context: Context) {")
    p = once(p, "return set.mapNotNullToSet { File(it).takeIfReadable() }",
             "return set.mapNotNullToSet { File(it).takeIfReadable()?.takeIf { file -> ValidationStoragePolicy.owns(context, file) } }")
    p = once(p, "val set = value.mapToSet { it.absolutePath }",
             "require(value.all { ValidationStoragePolicy.owns(context, it) }) { \"Validation requires app-owned storage\" }\n\t\t\tval set = value.mapToSet { it.absolutePath }")
    p = once(p, "set(value) = synchronized(downloadDestinationMutationLock) {\n\t\t\tprefs.edit {",
             "set(value) = synchronized(downloadDestinationMutationLock) {\n\t\t\trequire(value == null || ValidationStoragePolicy.owns(context, value)) { \"Validation requires app-owned storage\" }\n\t\t\tprefs.edit {")
    s = store.read_text()
    s = once(s, "import org.koitharu.kotatsu.core.prefs.AppSettings\n",
             "import org.koitharu.kotatsu.core.prefs.AppSettings\nimport org.koitharu.kotatsu.core.prefs.ValidationStoragePolicy\n")
    s = once(s, 'prefs.getString(AppSettings.KEY_LOCAL_STORAGE, null)?.let(::File)',
             'prefs.getString(AppSettings.KEY_LOCAL_STORAGE, null)?.let(::File)?.takeIf { ValidationStoragePolicy.owns(context, it) }')
    s = once(s, 'prefs.getString(KEY_PRIVATE_DOWNLOAD_ROOT, null)?.let(::File)',
             'prefs.getString(KEY_PRIVATE_DOWNLOAD_ROOT, null)?.let(::File)?.takeIf { ValidationStoragePolicy.owns(context, it) }')
    s = once(s, "fun setRoot(space: FavouriteSpace, root: File?) {",
             "fun setRoot(space: FavouriteSpace, root: File?) {\n\t\trequire(root == null || ValidationStoragePolicy.owns(context, root)) { \"Validation requires app-owned storage\" }")
    s = once(s, 'prefs.getStringSet(legacyKey(space), emptySet()).orEmpty().map(::File)',
             'prefs.getStringSet(legacyKey(space), emptySet()).orEmpty().map(::File).filter { ValidationStoragePolicy.owns(context, it) }')
    prefs.write_text(p)
    store.write_text(s)
    helper.write_text("""package org.koitharu.kotatsu.core.prefs

import android.content.Context
import java.io.File

/** Validation-only policy, never packaged in Main or Beta. */
internal object ValidationStoragePolicy {
    fun owns(context: Context, file: File): Boolean = runCatching {
        val path = file.canonicalFile.toPath()
        val roots = listOf(context.filesDir) + context.getExternalFilesDirs(null).filterNotNull()
        roots.any { path.startsWith(it.canonicalFile.toPath()) }
    }.getOrDefault(false)
}
""")
    return [prefs, store, helper]


def runtime_compatibility(root):
    """Keep permission-dependent UI and package operations compatible with Validation isolation."""
    edits = [
        ("main/ui/welcome/OnboardingActivity.kt",
         "OnboardingPermissions(false, false, false)",
         "OnboardingPermissions(null, false, false)"),
        ("main/ui/welcome/OnboardingActivity.kt",
         "private fun hasInstallPermission(): Boolean {\n        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true\n        return packageManager.canRequestPackageInstalls()\n    }",
         "private fun hasInstallPermission(): Boolean? = null // System installer unavailable in Validation."),
        ("main/ui/welcome/OnboardingActivity.kt",
         "private fun requestInstallPermission() {\n        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return\n        runCatching {\n            installPermissionLauncher.launch(\n                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse(\"package:$packageName\")),\n            )\n        }.onFailure {\n            Toast.makeText(this, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()\n        }\n    }",
         "private fun requestInstallPermission() = Unit // No system installer capability in Validation."),
        ("main/ui/welcome/OnboardingScreen.kt",
         "val hasInstall: Boolean,",
         "val hasInstall: Boolean?, // null means this capability is unavailable"),
        ("main/ui/welcome/OnboardingScreen.kt",
         "        PermissionRow(\n            iconRes = R.drawable.ic_plug_large,\n            titleRes = R.string.modern_onboarding_permission_install,\n            badgeRes = R.string.modern_onboarding_badge_important,\n            isGranted = permissions.hasInstall,\n            onClick = actions.onPermissionInstall,\n        )\n        GlassDivider()",
         "        permissions.hasInstall?.let { granted ->\n            PermissionRow(\n                iconRes = R.drawable.ic_plug_large,\n                titleRes = R.string.modern_onboarding_permission_install,\n                badgeRes = R.string.modern_onboarding_badge_important,\n                isGranted = granted,\n                onClick = actions.onPermissionInstall,\n            )\n            GlassDivider()\n        }"),
        ("settings/sources/catalog/SourcesCatalogActivity.kt",
         "private fun canInstallPackages(): Boolean {\n\t\tif (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true\n\t\treturn packageManager.canRequestPackageInstalls()\n\t}",
         "private fun canInstallPackages(): Boolean = false // Validation cannot install system packages."),
        ("settings/sources/catalog/SourcesCatalogActivity.kt",
         "private fun requestInstallPackagesPermission() {\n\t\tif (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return\n\t\tval intent = Intent(\n\t\t\tSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,\n\t\t\tUri.parse(\"package:$packageName\"),\n\t\t)\n\t\tinstallPermissionLauncher.launch(intent)\n\t}",
         "private fun requestInstallPackagesPermission() {\n\t\tcancelPendingInstalls(recordAsFailed = true)\n\t\tToast.makeText(this, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()\n\t}"),
        ("settings/sources/catalog/SourcesCatalogActivity.kt",
         "private fun enqueueInstall(request: SourcesCatalogViewModel.InstallRequest) {\n",
         "private fun enqueueInstall(request: SourcesCatalogViewModel.InstallRequest) {\n\t\tif (!request.isNovelPlugin && request.mode == ExtensionInstallMode.SYSTEM &&\n\t\t\tinstallerPreferences.method != ExtensionInstallerMethod.PRIVATE) {\n\t\t\trejectInstallRequest(request)\n\t\t\tToast.makeText(this, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()\n\t\t\treturn\n\t\t}\n"),
        ("settings/sources/catalog/SourcesCatalogActivity.kt",
         "\t\t\tval uri = Uri.fromParts(\"package\", pkg, null)\n\t\t\tval action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {\n\t\t\t\tIntent.ACTION_DELETE\n\t\t\t} else {\n\t\t\t\t@Suppress(\"DEPRECATION\")\n\t\t\t\tIntent.ACTION_UNINSTALL_PACKAGE\n\t\t\t}\n\t\t\ttry {\n\t\t\t\tpendingUninstallPackage = pkg\n\t\t\t\tviewModel.setExtensionInProgress(pkg, true)\n\t\t\t\tuninstallLauncher.launch(Intent(action, uri))\n\t\t\t} catch (_: ActivityNotFoundException) {\n\t\t\t\tpendingUninstallPackage = null\n\t\t\t\tviewModel.clearExtensionInProgress(pkg)\n\t\t\t\tToast.makeText(this, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()\n\t\t\t}",
         "\t\t\t// Validation permits private extension removal only.\n\t\t\tviewModel.clearExtensionInProgress(pkg)\n\t\t\tToast.makeText(this, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()"),
        ("settings/sources/catalog/SourcesCatalogActivity.kt",
         "\t\tif (\n\t\t\tpendingDownload.isProviderReplacement &&\n",
         "\t\t// Reject system/Shizuku routes before external package removal or installation.\n\t\tif (method != ExtensionInstallerMethod.PRIVATE) {\n\t\t\tviewModel.clearExtensionInProgress(expectedPackage)\n\t\t\tremoveDownloadedApk(pendingDownload.fileName)\n\t\t\trecordBatchResult(expectedPackage, false)\n\t\t\tToast.makeText(this, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()\n\t\t\treturn\n\t\t}\n\t\tif (\n\t\t\tpendingDownload.isProviderReplacement &&\n"),
        ("settings/sources/SourceSettingsFragment.kt",
         "private fun uninstallExtension(packageName: String) {\n\t\tval uri = Uri.fromParts(\"package\", packageName, null)\n\t\tval action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {\n\t\t\tIntent.ACTION_DELETE\n\t\t} else {\n\t\t\t@Suppress(\"DEPRECATION\")\n\t\t\tIntent.ACTION_UNINSTALL_PACKAGE\n\t\t}\n\t\tstartActivity(Intent(action, uri))\n\t}",
         "private fun uninstallExtension(packageName: String) {\n\t\tandroid.widget.Toast.makeText(requireContext(), R.string.operation_not_supported, android.widget.Toast.LENGTH_SHORT).show()\n\t}"),
        ("extensions/install/ExtensionUpdateWorker.kt",
         "\t\tval method = installerPreferences.method\n\t\tval autoUpdate = settings.isAutoUpdateExtensionsEnabled",
         "\t\tval method = installerPreferences.method\n\t\tif (method == ExtensionInstallerMethod.SHIZUKU) return Result.success()\n\t\tval autoUpdate = settings.isAutoUpdateExtensionsEnabled"),
        ("settings/storage/RequestStorageManagerPermissionContract.kt",
         "return if (Environment.isExternalStorageManager()) {\n\t\t\tSynchronousResult(true)\n\t\t} else {\n\t\t\tnull\n\t\t}",
         "return SynchronousResult(false) // Validation cannot request all-files access."),
        ("settings/storage/MangaDirectorySelectDialog.kt",
         "private fun pickCustomDirectory() {\n\t\tif (!permissionRequestLauncher.tryLaunch(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {\n\t\t\tToast.makeText(context ?: return, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()\n\t\t}\n\t}",
         "private fun pickCustomDirectory() {\n\t\tToast.makeText(context ?: return, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()\n\t}"),
        ("settings/storage/directories/MangaDirectoriesActivity.kt",
         "override fun onClick(v: View?) {\n\t\tif (!permissionRequestLauncher.tryLaunch(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {\n\t\t\tSnackbar.make(\n\t\t\t\tviewBinding.recyclerView, R.string.operation_not_supported, Snackbar.LENGTH_SHORT,\n\t\t\t).show()\n\t\t}\n\t}",
         "override fun onClick(v: View?) {\n\t\tSnackbar.make(viewBinding.recyclerView, R.string.operation_not_supported, Snackbar.LENGTH_SHORT).show()\n\t}"),
    ]
    paths = {}
    for relative, old, new in edits:
        path = root / KOTLIN / relative
        if path not in paths:
            paths[path] = path.read_text()
        paths[path] = once(paths[path], old, new)
    for path, content in paths.items():
        path.write_text(content)
    return list(paths)


def prepare(args):
    root = args.root.resolve()
    out = args.out.resolve()
    require(not out.is_relative_to(root), "Output must be outside candidate checkout")
    require(SHA.fullmatch(args.sha), "Invalid source SHA")
    require(git(root, "rev-parse", "HEAD").decode().strip() == args.sha, "Source HEAD mismatch")
    require(not git(root, "status", "--porcelain", "--untracked-files=all").strip(), "Candidate checkout is not clean")
    code = allocate(args.run_number, args.slot)
    gradle = root / "app/build.gradle"
    original = gradle.read_text()
    versions = re.findall(r"(?m)^\s*versionName = '([^']+)'$", original)
    require(len(versions) == 1, "Ambiguous versionName")
    version = args.version_name or versions[0]
    require(args.slot == 0 or not args.version_name, "Candidate versionName must be preserved")
    gradle.write_text(edit_gradle(original, code, version))
    paths = [gradle]
    for kind in ("main", "debug"):
        path = root / f"app/src/{kind}/AndroidManifest.xml"
        tree = isolate_manifest(read_xml(path), kind == "debug")
        tree.write(path, encoding="utf-8", xml_declaration=True)
        paths.append(path)
    label = root / "app/src/debug/res/values/strings.xml"
    label.write_text(once(label.read_text(), ">Miyorare Debug</string>", ">Miyorare Validation</string>"))
    paths.append(label)
    paths.extend(own_storage(root))
    paths.extend(runtime_compatibility(root))
    # Explicitly record the generated helper in the patch without committing.
    git(root, "add", "-N", "--", *(str(p.relative_to(root)) for p in paths))
    out.mkdir(parents=True, exist_ok=False)
    patch = out / "overlay.patch"
    patch.write_bytes(git(root, "diff", "--binary", "HEAD", "--"))
    require(patch.stat().st_size > 0, "Empty overlay")
    metadata = {
        "schemaVersion": 1, "pr": args.pr, "sourceSha": args.sha,
        "workflowSha": args.workflow_sha, "runId": args.run_id, "runNumber": args.run_number,
        "runAttempt": args.run_attempt, "slot": args.slot, "applicationId": PACKAGE,
        "variant": "debug-validation", "versionCode": code, "versionName": version,
        "overlaySha256": digest(patch), "overlayFiles": [str(p.relative_to(root)) for p in paths],
    }
    (out / "build.json").write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n")
    print(f"Prepared {args.sha} slot={args.slot} version={version} code={code}")


def manifest_check(root, code, version):
    require(root.get("package") == PACKAGE, "Wrong APK applicationId")
    require(root.get(A + "versionCode") == str(code), "Wrong versionCode")
    require(root.get(A + "versionName") == version, "Wrong versionName")
    app = root.find("application")
    require(app is not None and app.get(A + "allowBackup") == "false", "Backup must be disabled")
    require(app.get(A + "label") == LABEL, "Wrong Validation label")
    require(not app.get(A + "backupAgent"), "Unexpected backup agent")
    require(app.get(A + "debuggable") == "true", "Expected debug build")
    require(app.get(A + "requestLegacyExternalStorage") != "true", "Legacy storage enabled")
    for node in root:
        if isinstance(node.tag, str) and node.tag.startswith("uses-permission"):
            require(node.get(A + "name") not in BLOCKED_PERMISSIONS, "Forbidden permission")
    launchers = []
    for node in app:
        if node.tag == "provider":
            authority = node.get(A + "authorities", "")
            require(all(a.startswith(PACKAGE + ".") for a in authority.split(";")), "Unexpected provider authority: " + authority)
            if node.get(A + "name") == "rikka.shizuku.ShizukuProvider":
                require(node.get(A + "enabled") == "false", "Shizuku must be disabled")
        if node.tag in ("activity", "activity-alias"):
            for intent in node.findall("intent-filter"):
                # Disabled GlobalValidationActivity is an existing debug-only component.
                if node.get(A + "enabled") == "false":
                    continue
                actions = {e.get(A + "name") for e in intent.findall("action")}
                categories = {e.get(A + "name") for e in intent.findall("category")}
                require(not intent.findall("data"), "External activity data filter remains")
                if actions == {"android.intent.action.MAIN"} and categories == {"android.intent.category.LAUNCHER"}:
                    launchers.append(node.get(A + "name"))
                else:
                    require(bool(actions) and all(x and x.startswith(PACKAGE + ".action.") for x in actions)
                            and not categories, "Unexpected activity intent filter")
    require(launchers == ["org.koitharu.kotatsu.main.ui.MainActivity"], "Expected one MainActivity launcher")


def signing_fingerprint(value):
    # Accept contiguous hex or exactly 32 colon-separated bytes, not arbitrary punctuation.
    if isinstance(value, str) and re.fullmatch(r"(?:[0-9a-fA-F]{64}|[0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){31})", value):
        return value.replace(":", "").lower()
    return None


def signing_lines(lines):
    # Bounded, escaped diagnostic data; never dump the complete verifier output.
    return f"{len(lines)} line(s): " + ", ".join(ascii(line[:160]) for line in lines[:3])


def verify_signing_certificate(output, certificate):
    lines = [line.removesuffix("\r") for line in output.split("\n")]
    counts = [line for line in lines if re.search(r"Number[ \t]+of[ \t]+signers\b", line, re.IGNORECASE)]
    require(len(counts) == 1 and re.fullmatch(r"[ \t]*Number[ \t]+of[ \t]+signers[ \t]*:[ \t]*1[ \t]*", counts[0]),
            "Expected exactly one APK signer; " + signing_lines(counts))
    # Count all certificate SHA-256 claims before deciding attribution, including
    # source stamps and malformed or unfamiliar signer labels.
    digests = [line for line in lines if re.search(r"certificate[ \t]+SHA-256[ \t]+digest\b", line, re.IGNORECASE)]
    require(len(digests) == 1, "Expected exactly one APK signing certificate digest; " + signing_lines(digests))
    match = re.fullmatch(
        r"[ \t]*(?:Signer[ \t]+#1(?:[ \t]*:[ \t]*|[ \t]+)|V[0-9]+(?:\.[0-9]+)*[ \t]+Signer[ \t]*:[ \t]*)"
        r"certificate[ \t]+SHA-256[ \t]+digest[ \t]*:[ \t]*([0-9a-fA-F:]+)[ \t]*", digests[0])
    observed = signing_fingerprint(match.group(1)) if match else None
    require(observed is not None, "Unsupported signing certificate output; " + signing_lines(digests))
    expected = signing_fingerprint(certificate)
    require(expected is not None, "Invalid expected signing certificate fingerprint")
    require(observed == expected, f"Signing certificate mismatch: expected={expected}, observed={observed}")
    return expected


def verify_apk_signing_certificate(signer, apk, certificate):
    """Verify cryptographically before parsing identity, for both APK consumers."""
    try:
        output = subprocess.check_output([signer, "verify", "--verbose", "--print-certs", str(apk)],
                                         stderr=subprocess.PIPE).decode("utf-8")
        return verify_signing_certificate(output, certificate)
    except (OSError, subprocess.SubprocessError, UnicodeError, ValueError):
        # Diagnostics must never replace the original verification failure.
        version = "unavailable"
        try:
            raw = subprocess.check_output([signer, "version"], stderr=subprocess.DEVNULL, timeout=5)
            candidate = raw[:80].decode("ascii").strip()
            if len(raw) <= 80 and re.fullmatch(r"[0-9]+(?:\.[0-9]+)+(?:[-+][A-Za-z0-9.-]+)?", candidate):
                version = candidate
        except (OSError, subprocess.SubprocessError, UnicodeError):
            pass
        print(f"APK signing verification failed; tool={ascii(str(signer)[:200])}, version={version}", file=sys.stderr)
        raise


def verify(args):
    directory = args.directory
    metadata = json.loads((directory / "build.json").read_text())
    require(metadata["sourceSha"] == args.sha and metadata["workflowSha"] == args.workflow_sha, "Source/workflow mismatch")
    require(metadata["pr"] == args.pr and metadata["runId"] == args.run_id and metadata["runAttempt"] == args.run_attempt,
            "Run identity mismatch")
    require(metadata["runNumber"] == args.run_number and metadata["slot"] == args.slot, "Build sequence mismatch")
    require(metadata["applicationId"] == PACKAGE and metadata["variant"] == "debug-validation", "Wrong metadata identity")
    require(metadata["versionCode"] == allocate(args.run_number, args.slot), "Invalid allocated version")
    require(VERSION.fullmatch(metadata["versionName"]), "Invalid metadata version name")
    require(metadata["overlaySha256"] == digest(directory / "overlay.patch"), "Overlay digest mismatch")
    apk = directory / args.apk
    xml = subprocess.check_output([args.apkanalyzer, "manifest", "print", str(apk)])
    manifest_check(ET.fromstring(xml), metadata["versionCode"], metadata["versionName"])
    if args.expected_version:
        require(metadata["versionName"] == args.expected_version, "Unexpected source version")
    if not args.certificate:
        actual = digest(apk)
        if args.record_unsigned:
            metadata["unsignedApkSha256"] = actual
            (directory / "build.json").write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n")
        else:
            require(metadata["unsignedApkSha256"] == actual, "Unsigned APK digest mismatch")
    if args.certificate:
        expected = verify_apk_signing_certificate(args.apksigner, apk, args.certificate)
        metadata["signingCertificateSha256"] = expected
        metadata["apkSha256"] = digest(apk)
        metadata["apkName"] = apk.name
        (directory / "build.json").write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n")
    print(f"Verified {apk.name} source={args.sha} code={metadata['versionCode']}")


class ContractTest(unittest.TestCase):
    def test_signing_certificate_legacy_and_build_tools_37(self):
        expected = "ab" * 32
        for prefix in ("Signer #1 ", "V3.0 Signer: "):
            with self.subTest(prefix=prefix):
                output = (f"Verifies\nNumber of signers: 1\n{prefix}certificate SHA-256 digest: {expected.upper()}\n"
                          f"{prefix}public key SHA-256 digest: {'cd' * 32}\n")
                self.assertEqual(verify_signing_certificate(output, expected), expected)

    def test_signing_certificate_cosmetic_variations(self):
        # Synthetic variations of the historical legacy and V3.0 SDK output shape.
        expected = "ab" * 32
        colon_digest = ":".join(["AB"] * 32)
        for line in (
            f"  Signer #1: certificate SHA-256 digest: {expected}  ",
            f"\tV9.12 Signer :\tcertificate  SHA-256 digest : {colon_digest}\t",
            f"V10 Signer: certificate SHA-256 digest: {expected}",
        ):
            with self.subTest(line=line):
                self.assertEqual(verify_signing_certificate(
                    " \tNumber  of signers :\t1 \r\n" + line + "\r\n", colon_digest), expected)

    def test_signing_certificate_rejects_ambiguous_or_wrong_identity(self):
        expected = "ab" * 32
        count = "Number of signers: 1\n"
        legacy = f"Signer #1 certificate SHA-256 digest: {expected}\n"
        modern = f"V3.0 Signer: certificate SHA-256 digest: {expected}\n"
        cases = {
            "wrong certificate": (count + modern.replace(expected, "cd" * 32), expected),
            "invalid expected fingerprint": (count + modern, "ab"),
            "no signer count": (modern, expected),
            "duplicate signer count": (count + count + modern, expected),
            "multiple signers": ("Number of signers: 2\n" + modern, expected),
            "no certificate": (count, expected),
            "public key only": (count + modern.replace("certificate", "public key"), expected),
            "extra legacy signer": (count + legacy + legacy.replace("#1", "#2"), expected),
            "duplicate digest": (count + modern + modern, expected),
            "mixed format": (count + modern + legacy, expected),
            "unattributed certificate": (count + modern.replace("V3.0 Signer:", "Other:"), expected),
            "source stamp only": (count + modern.replace("V3.0 Signer:", "Source Stamp Signer:"), expected),
            "signer and source stamp": (count + modern + modern.replace("V3.0 Signer:", "Source Stamp Signer:"), expected),
            "cosmetic duplicate count": (count + " Number  of signers : 1 \n" + modern, expected),
            "contradictory count": (count + "Number of signers: 2\n" + modern, expected),
            "malformed count": (count + "Number of signers: unknown\n" + modern, expected),
            "invalid digest separators": (count + modern.replace(expected, "ab:" + expected[2:]), expected),
            "invalid expected separators": (count + modern, "ab:" + expected[2:]),
            "wrong signer number": (count + legacy.replace("#1", "#2"), expected),
            "unexpected control": (count + modern.rstrip() + "\x1b[0m\n", expected),
            "unknown extra certificate": (count + modern + modern.replace("V3.0", "V9.0"), expected),
            "invalid digest": (count + modern.replace(expected, "z" * 64), expected),
            "truncated digest": (count + modern.replace(expected, expected[:-1]), expected),
            "trailing garbage": (count + modern.rstrip() + " extra\n", expected),
        }
        for case, (output, certificate) in cases.items():
            with self.subTest(case=case), self.assertRaises(ValueError):
                verify_signing_certificate(output, certificate)

    def test_signing_verifier_requires_success(self):
        expected = "ab" * 32
        output = f"Number of signers: 1\nV3.0 Signer: certificate SHA-256 digest: {expected}\n".encode()
        with mock.patch.object(subprocess, "check_output", return_value=output) as command:
            self.assertEqual(verify_apk_signing_certificate("apksigner", Path("probe.apk"), expected), expected)
            command.assert_called_once_with(["apksigner", "verify", "--verbose", "--print-certs", "probe.apk"],
                                            stderr=subprocess.PIPE)
        failure = subprocess.CalledProcessError(1, ["apksigner", "verify"], output=output)
        with mock.patch.object(subprocess, "check_output", side_effect=[failure, OSError("version unavailable")]), \
                mock.patch("sys.stderr"):
            with self.assertRaises(subprocess.CalledProcessError) as error:
                verify_apk_signing_certificate("apksigner", Path("probe.apk"), expected)
            self.assertIs(error.exception, failure)

    def test_signing_diagnostics_are_bounded_and_escaped(self):
        expected = "ab" * 32
        output = "Number of signers: 1\nSigner #1 certificate SHA-256 digest: \x1b" + "x" * 1000
        with mock.patch.object(subprocess, "check_output", side_effect=[output.encode(), b"0.9\n"]), \
                mock.patch("sys.stderr") as log:
            with self.assertRaises(ValueError) as error:
                verify_apk_signing_certificate("apksigner", Path("probe.apk"), expected)
            message = str(error.exception)
            self.assertIn("Unsupported signing certificate output", message)
            self.assertIn("\\x1b", message)
            self.assertNotIn("\x1b", message)
            self.assertLess(len(message), 300)
            self.assertIn("version=0.9", str(log.write.call_args_list))

    def test_version_sequence(self):
        self.assertLess(allocate(1, 0), allocate(1, 1))
        self.assertLess(allocate(1, 1), allocate(2, 0))
        with self.assertRaises(ValueError):
            allocate(2_100_000_000, 1)

    def test_gradle_opt_in(self):
        source = """applicationId = 'org.noirero.miyorare'
buildConfigField 'boolean', 'SELF_UPDATE_SUPPORTED', 'false'
versionCode = 75
versionName = '1.2.0'
applicationIdSuffix = globalValidation ? '.debug.globalvalidation' : '.debug'
"""
        result = edit_gradle(source, 1000003, "1.2.0")
        self.assertIn("applicationIdSuffix = '.validation'", result)
        self.assertIn("signingConfig = null", result)
        self.assertIn("MIYORARE_VALIDATION", result)
        with self.assertRaises(ValueError):
            edit_gradle(source + source, 1000003, "1.2.0")

    def test_manifest_verification_rejects_wrong_identity_and_permission(self):
        root = ET.fromstring(f'''<manifest xmlns:android="{ANDROID}" package="{PACKAGE}"
            android:versionCode="1000003" android:versionName="1.2.0">
            <application android:label="{LABEL}" android:allowBackup="false" android:debuggable="true">
                <activity android:name="org.koitharu.kotatsu.main.ui.MainActivity">
                    <intent-filter><action android:name="android.intent.action.MAIN"/>
                    <category android:name="android.intent.category.LAUNCHER"/></intent-filter>
                </activity>
            </application></manifest>''')
        manifest_check(root, 1000003, "1.2.0")
        with self.assertRaises(ValueError):
            manifest_check(root, 1000004, "1.2.0")
        ET.SubElement(root, "uses-permission", {A + "name": "android.permission.MANAGE_EXTERNAL_STORAGE"})
        with self.assertRaises(ValueError):
            manifest_check(root, 1000003, "1.2.0")

    def test_manifest_isolation(self):
        root = ET.fromstring(f'''<manifest xmlns:android="{ANDROID}">
          <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/>
          <application android:allowBackup="true" android:backupAgent="Agent">
            <activity android:name="Main"><intent-filter><action android:name="android.intent.action.MAIN"/>
              <category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity>
            <activity android:name="Callback" android:exported="true"><intent-filter>
              <action android:name="android.intent.action.VIEW"/><data android:scheme="miyorare"/>
            </intent-filter></activity>
          </application>
        </manifest>''')
        isolate_manifest(ET.ElementTree(root), False)
        self.assertIsNone(root.find("uses-permission"))
        app = root.find("application")
        self.assertEqual(app.get(A + "allowBackup"), "false")
        self.assertEqual(app.get(A + "label"), LABEL)
        self.assertIsNone(app.get(A + "backupAgent"))
        self.assertIsNotNone(app[0].find("intent-filter"))
        self.assertIsNone(app[1].find("intent-filter"))
        self.assertEqual(app[1].get(A + "exported"), "false")


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("self-test")
    for name in ("prepare", "verify"):
        p = sub.add_parser(name)
        p.add_argument("--sha", required=True)
        p.add_argument("--workflow-sha", required=True)
        p.add_argument("--pr", type=int, required=True)
        p.add_argument("--run-id", type=int, required=True)
        p.add_argument("--run-number", type=int, required=True)
        p.add_argument("--run-attempt", type=int, required=True)
        p.add_argument("--slot", type=int, choices=(0, 1), required=True)
        if name == "prepare":
            p.add_argument("--root", type=Path, required=True)
            p.add_argument("--out", type=Path, required=True)
            p.add_argument("--version-name")
        else:
            p.add_argument("--directory", type=Path, required=True)
            p.add_argument("--apk", required=True)
            p.add_argument("--apkanalyzer", required=True)
            p.add_argument("--apksigner")
            p.add_argument("--certificate")
            p.add_argument("--expected-version")
            p.add_argument("--record-unsigned", action="store_true")
    args = parser.parse_args()
    if args.command == "self-test":
        result = unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(ContractTest))
        raise SystemExit(0 if result.wasSuccessful() else 1)
    (prepare if args.command == "prepare" else verify)(args)


if __name__ == "__main__":
    main()
