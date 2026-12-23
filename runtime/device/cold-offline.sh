#!/usr/bin/env bash
# Run on an empty, offline test device. Refuse to replace existing packages.
set -euo pipefail
serial=${1:?Pass an ARM64 test serial}
out=${2:?Pass a new report directory}
cd "$(dirname "$0")/../.."
mkdir -p "$(dirname "$out")"
mkdir "$out"
adb_cmd=(adb -s "$serial")
host=id.narutama.devkit.standalone.validation
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
signer=${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/36.0.0/apksigner
installed=()
cleanup() {
    local package
    if (( ${#installed[@]} == 0 )); then return 0; fi
    for package in "${installed[@]}"; do
        "${adb_cmd[@]}" uninstall "$package" >/dev/null || return 1
    done
    installed=()
}
trap cleanup EXIT
check_offline() {
    local state
    state=$("${adb_cmd[@]}" shell 'settings get global airplane_mode_on; settings get global wifi_on' | tr -d '\r')
    if [[ "$state" != $'1\n0' ]]; then
        echo "Enable airplane mode and disable Wi-Fi on the dedicated test device." >&2
        exit 1
    fi
}
check_offline
packages=$("${adb_cmd[@]}" shell pm list packages | tr -d '\r')
for package in "$host" "$host.test" dev.narutama.smoke.{java,compose}fixture; do
    if grep -Fxq "package:$package" <<<"$packages"; then
        echo "Use a clean device. Found $package" >&2
        exit 1
    fi
done
./gradlew -PnarutamaValidationInstall=true :app:assembleDebug :app:assembleDebugAndroidTest
shasum -a 256 "$apk" "$test_apk" > "$out/checksums.txt"
"${adb_cmd[@]}" shell 'getprop ro.build.fingerprint; getconf PAGE_SIZE; head -1 /proc/meminfo' > "$out/device.txt"
for label in java compose; do
    package=dev.narutama.smoke.${label}fixture
    "${adb_cmd[@]}" install "$apk"
    installed+=("$host")
    "${adb_cmd[@]}" install -t "$test_apk"
    installed+=("$host.test")
    check_offline
    "${adb_cmd[@]}" shell am instrument -w -r -e coldFixture "$label" \
        -e class id.narutama.devkit.EmbeddedJdkBuildTest \
        "$host.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/$label.txt"
    "${adb_cmd[@]}" exec-out run-as "$host" cat cache/arm64-smoke/timings.csv > "$out/$label.csv"
    check_offline
    grep -q '^OK (1 test)' "$out/$label.txt"
    "${adb_cmd[@]}" exec-out run-as "$host" cat "cache/arm64-smoke/$label.apk" > "$out/$label.apk"
    "$signer" verify "$out/$label.apk"
    "${adb_cmd[@]}" install "$out/$label.apk"
    installed+=("$package")
    "${adb_cmd[@]}" shell am start -W -n "$package/.MainActivity" | tee "$out/$label-launch.txt"
    grep -q '^Status: ok' "$out/$label-launch.txt"
    cleanup
done
