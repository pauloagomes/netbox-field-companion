#!/usr/bin/env bash
set -euo pipefail

api_level=${1:?Supply the Android API level}
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}
runner_temp=${RUNNER_TEMP:?Set RUNNER_TEMP to a writable directory}
system_image="system-images;android-$api_level;google_apis;x86_64"
avd_name="field-companion-api-$api_level"
emulator_log="$runner_temp/android-emulator.log"
cmdline_tools="$sdk/cmdline-tools/latest/bin"
export ANDROID_AVD_HOME
ANDROID_AVD_HOME=$(mktemp -d "$runner_temp/field-avd.XXXXXX")
export ANDROID_SERIAL=emulator-5554

if [[ ! -x "$cmdline_tools/sdkmanager" || ! -x "$cmdline_tools/avdmanager" ]]; then
    echo "::error::Android SDK command-line tools are missing from $cmdline_tools."
    exit 1
fi
"$cmdline_tools/sdkmanager" --licenses < <(yes) >/dev/null
"$cmdline_tools/sdkmanager" --install emulator platform-tools "$system_image"
"$cmdline_tools/avdmanager" create avd --name "$avd_name" --package "$system_image" <<< no

adb_cmd() {
    timeout 5s "$sdk/platform-tools/adb" -s "$ANDROID_SERIAL" "$@"
}

boot_ready() {
    local service
    [[ $(adb_cmd shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]] || return 1
    for service in input settings package; do
        adb_cmd shell service check "$service" 2>/dev/null | tr -d '\r' | grep -Fx "Service $service: found" >/dev/null || return 1
    done
}

# Quick Boot could restore the completed property before system services are usable.
gpu_mode=swiftshader_indirect
if [[ $api_level == 30 ]]; then
    gpu_mode=swiftshader
fi
"$sdk/emulator/emulator" -avd "$avd_name" -port 5554 -cores 2 \
    -no-window -gpu "$gpu_mode" -noaudio -no-boot-anim -camera-back none \
    -no-snapshot > "$emulator_log" 2>&1 </dev/null &
emulator_pid=$!
trap 'adb_cmd emu kill >/dev/null 2>&1 || kill "$emulator_pid" 2>/dev/null || true' EXIT

boot_deadline=$((SECONDS + 600))
until boot_ready; do
    if ! kill -0 "$emulator_pid" 2>/dev/null || (( SECONDS >= boot_deadline )); then
        echo "::error::Android API $api_level did not start with input, settings and package services ready."
        tail -n 100 "$emulator_log"
        adb_cmd shell service list || true
        adb_cmd logcat -d -b crash -t 80 || true
        exit 1
    fi
    sleep 2
done

prepare_adb_command() {
    local start=$SECONDS status=0
    printf 'Preparing Android API %s with adb %s\n' "$api_level" "$*"
    timeout 15s "$sdk/platform-tools/adb" -s "$ANDROID_SERIAL" "$@" || status=$?
    printf 'adb %s finished in %ss (exit %s)\n' "$*" "$((SECONDS - start))" "$status"
    return "$status"
}

prepare_device() {
    local setting
    prepare_adb_command shell input keyevent 82 || return
    for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
        prepare_adb_command shell settings put global "$setting" 0 || return
    done
}

if ! prepare_device; then
    echo '::warning::ADB preparation failed. Retrying once in 5 seconds.'
    sleep 5
    if ! prepare_device; then
        echo '::error::ADB preparation failed on both attempts.'
        adb_cmd shell service list || true
        adb_cmd logcat -d -b crash -t 80 || true
        exit 1
    fi
fi

./gradlew --no-daemon :app:connectedDebugAndroidTest
