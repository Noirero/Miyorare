#!/usr/bin/env bash
set -euo pipefail

if (( $# == 0 )); then
    echo "Usage: $0 <runtime command and arguments>" >&2
    exit 2
fi

runtime_report_dir=app/build/reports/android-runtime-diagnostics
mkdir -p "$runtime_report_dir"
git rev-parse HEAD > "$runtime_report_dir/commit.txt"

start_runtime_logcat() {
    local output_file=$1
    adb logcat -b all -v threadtime > "$output_file" 2>&1 &
    runtime_logcat_pid=$!
}

stop_runtime_logcat() {
    set +e
    kill "$runtime_logcat_pid" 2>/dev/null
    wait "$runtime_logcat_pid" 2>/dev/null
    set -e
}

# Stream before instrumentation: after an emulator/ADB loss, pulling logcat is too late.
runtime_logcat_pid=0
start_runtime_logcat "$runtime_report_dir/device-logcat.txt"
(
    while true; do
        date -u
        free -m
        ps -eo pid,ppid,comm,rss --sort=-rss | head -18 || true
        if [[ -r /sys/fs/cgroup/memory.events ]]; then
            cat /sys/fs/cgroup/memory.events
        fi
        sleep 5
    done
) > "$runtime_report_dir/host-resources.txt" 2>&1 &
runtime_monitor_pid=$!

run_runtime_command() {
    local output_file=$1
    shift
    set +e
    "$@" 2>&1 | tee "$output_file"
    local status=${PIPESTATUS[0]}
    set -e
    return "$status"
}

is_incomplete_offline_run() {
    local output_file=$1
    grep -Fq "device offline" "$output_file" &&
        grep -Fq "Test run failed to complete. Expected" "$output_file" &&
        grep -Fq "received" "$output_file"
}

wait_for_android_device() {
    local deadline=$((SECONDS + 120))
    while (( SECONDS < deadline )); do
        if [[ "$(adb get-state 2>/dev/null || true)" == "device" ]] && adb shell true >/dev/null 2>&1; then
            return 0
        fi
        sleep 2
    done
    return 1
}

collect_runtime_diagnostics() {
    # Diagnostics must never replace the wrapped test command's exit status.
    set +e
    kill "$runtime_logcat_pid" "$runtime_monitor_pid" 2>/dev/null
    wait "$runtime_logcat_pid" "$runtime_monitor_pid" 2>/dev/null
    printf '%s\n' "$runtime_exit_status" > "$runtime_report_dir/command-exit-status.txt"
    timeout 10s adb devices -l > "$runtime_report_dir/adb-devices.txt" 2>&1
    timeout 10s adb shell cat /proc/meminfo > "$runtime_report_dir/device-memory.txt" 2>&1
    # Synthetic UI captures survive AGP uninstall via MediaStore Downloads.
    timeout 20s adb pull /sdcard/Download/miyorare-category-sets-ui "$runtime_report_dir/category-sets-ui"
    timeout 20s adb pull /sdcard/Download/miyorare-navigation-motion "$runtime_report_dir/navigation-motion"
    timeout 20s adb pull /sdcard/Download/miyorare-details-visual-fixture "$runtime_report_dir/details-visual-fixture"
    timeout 10s sudo -n dmesg --ctime > "$runtime_report_dir/host-kernel.txt" 2>&1
}
trap 'runtime_exit_status=$?; collect_runtime_diagnostics' EXIT

# Only the selected main runtime suite can opt in; preflight/other callers are unchanged.
discovery_class=org.koitharu.kotatsu.discovery.DiscoveryNavigationRuntimeTest
discovery_recovery=false
discovery_archive="$runtime_report_dir/discovery-focus"
runtime_results=app/build/outputs/androidTest-results/connected
runtime_html=app/build/reports/androidTests/connected
if [[ "${DISCOVERY_FOCUS_RECOVERY:-false}" != true ]]; then
    echo preflight > "$runtime_report_dir/phase.txt" || true
else
    echo main > "$runtime_report_dir/phase.txt" || true
fi
if [[ "${DISCOVERY_FOCUS_RECOVERY:-false}" == true && ",${RUNTIME_CLASSES:-}," == *",$discovery_class,"* ]]; then
    for arg in "$@"; do
        if [[ "$arg" == "-Pandroid.testInstrumentationRunnerArguments.class=${RUNTIME_CLASSES:-}" ]]; then
            discovery_recovery=true
        fi
    done
fi
if [[ "$discovery_recovery" == true ]]; then
    # Refuse stale evidence and ensure the first report belongs to this command.
    mkdir "$discovery_archive"
    if [[ -e "$runtime_results" ]]; then mv "$runtime_results" "$discovery_archive/pre-runtime-xml"; fi
    if [[ -e "$runtime_html" ]]; then mv "$runtime_html" "$discovery_archive/pre-runtime-html"; fi
fi

classify_discovery_stall() {
    local status=$1
    # Pull the same capture that the failing test's own log names, before any recovery.
    printf '%s\n' "$status" > "$discovery_archive/original-exit-status.txt" || return 1
    cp "$runtime_report_dir/commit.txt" "$discovery_archive/commit.txt" || return 1
    if ! timeout 20s adb pull /sdcard/Download/miyorare-navigation-motion/window-focus \
        "$discovery_archive/focus" > "$discovery_archive/adb-pull.txt" 2>&1; then
        echo 'Discovery focus recovery rejected: raw focus capture unavailable.' \
            | tee "$discovery_archive/classification.txt"
        return 1
    fi
    if python3 .github/scripts/check-discovery-focus-stall.py classify \
        "$runtime_results" "$runtime_report_dir/runtime-command-attempt-1.txt" \
        "$discovery_archive/focus" "${RUNTIME_CLASSES:-}" "$status" \
        > "$discovery_archive/classification.txt" 2>&1; then
        cat "$discovery_archive/classification.txt"
        return 0
    fi
    cat "$discovery_archive/classification.txt"
    return 1
}

runtime_exit_status=0
if run_runtime_command "$runtime_report_dir/runtime-command-attempt-1.txt" "$@"; then
    runtime_exit_status=0
else
    runtime_exit_status=$?
fi

# Share one recovery budget with the existing transport rule. The original failed XML
# is never edited or counted as a pass. A complete new execution of the identical
# selected scope must pass, including the failed method, or the mandatory gate stays red.
if (( runtime_exit_status != 0 )) && [[ "$discovery_recovery" == true ]] && \
    classify_discovery_stall "$runtime_exit_status"; then
    mv "$runtime_results" "$discovery_archive/xml"
    if [[ -e "$runtime_html" ]]; then mv "$runtime_html" "$discovery_archive/html"; fi
    echo 'Discovery infrastructure-incomplete: retrying the exact runtime command once.' \
        | tee "$runtime_report_dir/retry.txt"
    if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
        {
            echo '## Discovery focus stall - original actual failure'
            cat "$discovery_archive/classification.txt"
            echo 'Original XML/logcat, raw window/input captures, command output and exit status retained.'
            echo 'One recovery of the unchanged runtime command is allowed; no assertion is waived.'
        } >> "$GITHUB_STEP_SUMMARY"
    fi
    if wait_for_android_device; then
        stop_runtime_logcat
        start_runtime_logcat "$runtime_report_dir/device-logcat-retry.txt"
        if run_runtime_command "$runtime_report_dir/runtime-command-attempt-2.txt" "$@"; then
            runtime_exit_status=0
        else
            runtime_exit_status=$?
        fi
        printf '%s\n' "$runtime_exit_status" > "$discovery_archive/recovery-exit-status.txt"
        if ! python3 .github/scripts/check-discovery-focus-stall.py verify \
            "$discovery_archive/xml" "$runtime_report_dir/runtime-command-attempt-1.txt" \
            "$runtime_results" "$runtime_report_dir/runtime-command-attempt-2.txt" \
            "${RUNTIME_CLASSES:-}" "$runtime_exit_status" > "$discovery_archive/recovery-outcome.txt" 2>&1; then
            # A zero Gradle exit without complete matching evidence is not a valid recovery.
            if (( runtime_exit_status == 0 )); then runtime_exit_status=1; fi
        fi
        cat "$discovery_archive/recovery-outcome.txt"
    else
        echo 'Android device unavailable; original failure retained.' \
            | tee "$discovery_archive/recovery-outcome.txt"
    fi
    if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
        cat "$discovery_archive/recovery-outcome.txt" >> "$GITHUB_STEP_SUMMARY"
    fi
elif (( runtime_exit_status != 0 )) && is_incomplete_offline_run "$runtime_report_dir/runtime-command-attempt-1.txt"; then
    printf '%s\n' "Detected incomplete Android run caused by device offline; retrying the exact runtime command once." \
        | tee "$runtime_report_dir/retry.txt"
    if wait_for_android_device; then
        # Keep the first JUnit evidence before Gradle replaces it during transport recovery.
        mkdir -p "$runtime_report_dir/offline-xml" &&
            find "$runtime_results" -name 'TEST-*.xml' -exec cp {} "$runtime_report_dir/offline-xml/" \; || true
        stop_runtime_logcat
        start_runtime_logcat "$runtime_report_dir/device-logcat-retry.txt"
        if run_runtime_command "$runtime_report_dir/runtime-command-attempt-2.txt" "$@"; then
            runtime_exit_status=0
        else
            runtime_exit_status=$?
        fi
    else
        printf '%s\n' "Android device did not recover; keeping the original failure." \
            | tee -a "$runtime_report_dir/retry.txt"
    fi
fi

exit "$runtime_exit_status"
