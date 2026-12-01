#!/usr/bin/env bash
# Resolve only the verifier toolchain; leave Gradle/AGP SDK selection alone.
set -euo pipefail

sdk="${ANDROID_HOME:?ANDROID_HOME is required}"
build_version=37.0.0
cmdline_version=20.0
build_dir="$sdk/build-tools/$build_version"
cmdline_dir="$sdk/cmdline-tools/$cmdline_version"

fail() { echo "::error::SDK verifier setup: $*" >&2; exit 1; }
missing=()
[[ -d "$build_dir" ]] || missing+=("build-tools;$build_version")
[[ -d "$cmdline_dir" ]] || missing+=("cmdline-tools;$cmdline_version")
if ((${#missing[@]})); then
  # The preinstalled sdkmanager is only an installer, never a verifier fallback.
  manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
  [[ -x "$manager" ]] || fail "Missing SDK packages (${missing[*]}); sdkmanager unavailable"
  printf 'Installing exact SDK packages: %s\n' "${missing[*]}"
  "$manager" --sdk_root="$sdk" --install "${missing[@]}" || fail "Exact SDK package installation failed"
fi

require_revision() {
  local dir="$1" expected="$2" actual
  [[ -f "$dir/source.properties" ]] || fail "Missing $dir/source.properties"
  actual="$(sed -n 's/^Pkg\.Revision[[:space:]]*=[[:space:]]*//p' "$dir/source.properties")"
  [[ "$actual" == "$expected" ]] || fail "Expected SDK package revision $expected at $dir (found $actual)"
  printf 'SDK package: %s (revision %s)\n' "$dir" "$actual"
}
require_revision "$build_dir" "$build_version"
require_revision "$cmdline_dir" "$cmdline_version"

for tool in "$build_dir/apksigner" "$build_dir/aapt2" "$build_dir/zipalign" "$cmdline_dir/bin/apkanalyzer"; do
  [[ -f "$tool" && -x "$tool" ]] || fail "Missing executable $tool"
  printf 'SDK executable: %s\n' "$tool"
done
"$build_dir/apksigner" version
"$build_dir/aapt2" version
{
  printf 'MIYORARE_APKSIGNER=%s\n' "$build_dir/apksigner"
  printf 'MIYORARE_AAPT2=%s\n' "$build_dir/aapt2"
  printf 'MIYORARE_ZIPALIGN=%s\n' "$build_dir/zipalign"
  printf 'MIYORARE_APKANALYZER=%s\n' "$cmdline_dir/bin/apkanalyzer"
} >> "${GITHUB_ENV:?GITHUB_ENV is required}"
