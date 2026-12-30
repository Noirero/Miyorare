#!/usr/bin/env bash
set -euo pipefail

# History A/B performance is a standalone manual diagnostic, not a PR runtime gate.
# Reject accidental scheduling rather than silently skipping a selected test.
HISTORY_PERF_CLASS=org.koitharu.kotatsu.history.ui.HistoryScrollBenchmarkTest

reject_history_perf_class() {
  local classes=",${1:-},"
  if [[ "$classes" == *",$HISTORY_PERF_CLASS,"* ]]; then
    echo 'History performance benchmark cannot run inside PR Android runtime.' >&2
    return 1
  fi
}

if [[ "${1:-}" == --self-test ]]; then
  reject_history_perf_class 'test.A,test.B'
  if reject_history_perf_class "test.A,$HISTORY_PERF_CLASS,test.B" 2>/dev/null; then exit 1; fi
  if reject_history_perf_class "$HISTORY_PERF_CLASS" 2>/dev/null; then exit 1; fi
  echo 'History benchmark exclusion guard: PASS'
  python3 .github/scripts/check-exhentai-external-race.py --self-test
  python3 .github/scripts/check-discovery-focus-stall.py --self-test
  exit 0
fi

reject_history_perf_class "${RUNTIME_CLASSES:-}"

# Keep AGP's instrumentation, uninstall, XML and logcat handling. Only the
# packaging tasks are replaced by the checked APKs and their output metadata.
connected=(./gradlew connectedDebugAndroidTest)
if [[ "${ANDROID_PREBUILT_APKS:-false}" == true ]]; then
  connected+=(-x packageDebug -x packageDebugAndroidTest)
fi

if [[ "${RUN_RUNTIME_ISOLATION:-false}" == "true" ]]; then
  python3 .github/scripts/android_network_preflight.py
  bash .github/scripts/run-kotatsu-runtime-isolation-test.sh "${connected[@]}"
fi

if [[ "${RUN_MIGRATION_PERSISTENCE:-false}" == "true" ]]; then
  bash .github/scripts/check-migration-process-persistence.sh
fi

# Capture transport and window state independently. "dumpsys window windows" does
# not reliably expose mCurrentFocus on Android 15; query the full service.
preflight_dir=app/build/reports/android-runtime-diagnostics
mkdir -p "$preflight_dir"
printf '%s\n' "Preflight UTC: $(date -u +%FT%TZ)" | tee "$preflight_dir/preflight-status.txt"
adb devices -l | tee "$preflight_dir/adb-before.txt"
if ! adb shell true > "$preflight_dir/adb-shell-before.txt" 2>&1; then
  echo 'Preflight failed: ADB shell is unavailable.' >&2
  exit 1
fi
if ! adb shell dumpsys window > "$preflight_dir/window-before.txt" 2> "$preflight_dir/window-before.err"; then
  echo 'Preflight failed: dumpsys window returned nonzero.' >&2
  cat "$preflight_dir/window-before.err" >&2
  exit 1
fi
if ! adb logcat -d -b events -v time > "$preflight_dir/events-before.txt" 2> "$preflight_dir/events-before.err"; then
  echo 'Preflight failed: event logcat unavailable.' >&2
  cat "$preflight_dir/events-before.err" >&2
  exit 1
fi
focus_lines="$(grep -E 'mCurrentFocus=|mFocusedWindow=|mInputMethodTarget=' "$preflight_dir/window-before.txt" || true)"
printf 'Preflight focus records: %s\n' "${focus_lines:-<none>}" | tee -a "$preflight_dir/preflight-status.txt"
launcher_anr=false
if grep -Eiq 'am_anr.*com[.]google[.]android[.]apps[.]nexuslauncher' "$preflight_dir/events-before.txt"; then
  launcher_anr=true
fi
# Focus can be null during a legitimate idle/boot transition; do not call it
# healthy when an ANR event is recorded and focus cannot be determined.
anr_window_pattern='Application Not Responding|Application Error|AppNotRespondingDialog|isn.t responding'
if [[ "$launcher_anr" == true ]]; then
  echo 'Preflight: Pixel Launcher ANR event found.' | tee -a "$preflight_dir/preflight-status.txt"
  if grep -Eiq "$anr_window_pattern" <<< "$focus_lines"; then
    echo 'Preflight: ANR dialog owns focus; attempting launcher recovery.'
    adb shell am force-stop com.google.android.apps.nexuslauncher
    sleep 5
    adb shell dumpsys window > "$preflight_dir/window-after.txt" 2> "$preflight_dir/window-after.err"
    after_focus="$(grep -E 'mCurrentFocus=|mFocusedWindow=' "$preflight_dir/window-after.txt" || true)"
    printf 'Post-recovery focus records: %s\n' "${after_focus:-<none>}" | tee -a "$preflight_dir/preflight-status.txt"
    if [[ -z "$after_focus" ]] || grep -Eiq "$anr_window_pattern" <<< "$after_focus"; then
      echo 'Preflight failed: cannot confirm ANR dialog focus cleared.' >&2
      exit 1
    fi
    echo 'Running targeted CategorySetsUiTest after launcher recovery.'
    bash .github/scripts/collect-android-runtime-diagnostics.sh \
      "${connected[@]}" --max-workers=4 --no-daemon --stacktrace \
      '-Pandroid.testInstrumentationRunnerArguments.class=org.koitharu.kotatsu.favourites.ui.CategorySetsUiTest'
  elif [[ -z "$focus_lines" ]]; then
    echo 'Preflight failed: launcher ANR event present but window focus is undiagnosable.' >&2
    exit 1
  else
    echo 'Preflight: historical Launcher ANR, no ANR dialog currently focused.'
  fi
elif [[ -z "$focus_lines" ]]; then
  echo 'Preflight: focus record unavailable; no Launcher ANR event found (not proof of healthy focus).' | tee -a "$preflight_dir/preflight-status.txt"
fi

# Run the original T01 separately whenever the required compatibility class is selected.
# Only its exact approved failure signature can be accepted; required suite exit remains unchanged.
EXHENTAI_REQUIRED_CLASS=org.koitharu.kotatsu.local.domain.ExhentaiTitleDownloadCompatibilityTest
EXHENTAI_DIAGNOSTIC=org.koitharu.kotatsu.local.domain.ExhentaiExternalRemovalRaceDiagnosticTest
if [[ ",${RUNTIME_CLASSES:-}," == *",$EXHENTAI_REQUIRED_CLASS,"* ]]; then
  diagnostic_dir="$preflight_dir/exhentai-external-race"
  mkdir -p "$diagnostic_dir"
  git rev-parse HEAD > "$diagnostic_dir/commit.txt"
  results=app/build/outputs/androidTest-results/connected
  # Preserve preflight results, and never classify stale XML.
  if [[ -e "$results" ]]; then mv "$results" "$diagnostic_dir/preflight-xml"; fi
  set +e
  "${connected[@]}" --max-workers=4 --no-daemon --stacktrace \
    "-Pandroid.testInstrumentationRunnerArguments.class=$EXHENTAI_DIAGNOSTIC#confirmedDeleteRejectsReplacementAtRemovalBoundary" \
    2>&1 | tee "$diagnostic_dir/gradle.log"
  diagnostic_status=("${PIPESTATUS[@]}")
  set -e
  printf "%s\n" "${diagnostic_status[0]}" > "$diagnostic_dir/exit-status.txt"
  [[ "${diagnostic_status[1]}" == 0 ]]
  [[ -d "$results" ]]
  mv "$results" "$diagnostic_dir/xml"
  python3 .github/scripts/check-exhentai-external-race.py "$diagnostic_dir" "$(git rev-parse HEAD)"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    {
      echo "## T01 external replacement diagnostic - actual outcome"
      cat "$diagnostic_dir/outcome.txt"
      echo "Raw XML, exact HEAD and Gradle exit are retained in this shard's Android evidence."
    } >> "$GITHUB_STEP_SUMMARY"
  fi
fi

if [[ -n "${RUNTIME_CLASSES:-}" ]]; then
  runtime_exit=0
  DISCOVERY_FOCUS_RECOVERY=true bash .github/scripts/collect-android-runtime-diagnostics.sh \
    "${connected[@]}" \
    --max-workers=4 \
    --no-daemon \
    --stacktrace \
    "-Pandroid.testInstrumentationRunnerArguments.class=${RUNTIME_CLASSES}" || runtime_exit=$?

  exit "$runtime_exit"
fi
