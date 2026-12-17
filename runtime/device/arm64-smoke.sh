#!/usr/bin/env bash
set -euo pipefail

if [[ $# -lt 2 || $# -gt 3 ]]; then
    echo "Usage: $0 DEVICE_SERIAL REPORT_DIR [WARM_RUNS]" >&2
    exit 2
fi

serial=$1
report=$2
warm_runs=${3:-2}
if [[ ! $warm_runs =~ ^([1-9]|[1-4][0-9]|50)$ ]]; then
    echo 'WARM_RUNS must be between 1 and 50.' >&2
    exit 2
fi

mkdir -p "$report"
report=$(cd "$report" && pwd)
cd "$(dirname "$0")/../.."
adb=("${ADB:-adb}" -s "$serial")
devkit=id.narutama.devkit.standalone.validation
fixture_prefix=dev.narutama.smoke
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
apksigner=${APKSIGNER:-${sdk:+$sdk/build-tools/36.0.0/apksigner}}
if [[ -z $apksigner ]]; then
    apksigner=apksigner
fi
command -v "$apksigner" >/dev/null
device_abis=$("${adb[@]}" shell getprop ro.product.cpu.abilist | tr -d '\r')
if [[ ,$device_abis, != *,arm64-v8a,* ]]; then
    echo 'Select an ARM64 Android device.' >&2
    exit 2
fi

android_user=$("${adb[@]}" shell am get-current-user | tr -d '\r')
if [[ ! $android_user =~ ^[0-9]+$ ]]; then
    echo 'Could not identify the active Android user.' >&2
    exit 2
fi

for label in java compose; do
    package="$fixture_prefix.${label}fixture"
    if "${adb[@]}" shell pm list packages --user "$android_user" "$package" | tr -d '\r' | grep -Fx "package:$package"; then
        echo "Fixture already installed on test device: $package" >&2
        exit 2
    fi
done

capture_device() {
    local stage=$1
    {
        for property in ro.product.model ro.build.fingerprint ro.build.version.sdk ro.product.cpu.abilist; do
            printf '%s=' "$property"
            "${adb[@]}" shell getprop "$property"
        done
        "${adb[@]}" shell getconf PAGE_SIZE
        "${adb[@]}" shell dumpsys battery
        "${adb[@]}" shell dumpsys meminfo "$devkit"
        "${adb[@]}" shell df -k /data
        "${adb[@]}" shell ps -A -o USER,PID,PPID,NAME
    } > "$report/device-$stage.txt"
}

installed=()
signing_dir=$(mktemp -d "$report/.signing.XXXXXXXX")
sampler_pid=
stop_sampler() {
    if [[ -n $sampler_pid ]]; then
        touch "$signing_dir/stop-sampling"
        wait "$sampler_pid" || true
        sampler_pid=
    fi
}

finish() {
    local status=$?
    trap - EXIT
    stop_sampler
    if (( ${#installed[@]} )); then
        for package in "${installed[@]}"; do
            "${adb[@]}" uninstall --user "$android_user" "$package" > /dev/null || status=1
        done
    fi
    rm -f "$signing_dir/fixture.p12" "$signing_dir/stop-sampling"
    rmdir "$signing_dir"
    "${adb[@]}" shell "run-as $devkit --user $android_user rm -f cache/arm64-smoke/fixture.p12" || status=1
    capture_device after || status=1
    exit "$status"
}

trap finish EXIT
./gradlew -PnarutamaValidationInstall=true :app:assembleDebug :app:assembleDebugAndroidTest
host_apk=app/build/outputs/apk/debug/app-debug.apk
python3 - "$host_apk" > "$report/host-apk.txt" <<'PYTHON'
import hashlib
import sys
from zipfile import ZipFile

with open(sys.argv[1], "rb") as apk:
    print("apk_sha256=" + hashlib.file_digest(apk, "sha256").hexdigest())
with ZipFile(sys.argv[1]) as apk:
    print("payload_version=" + apk.read("assets/narutama-embedded/version").decode("ascii").strip())
PYTHON
"${adb[@]}" install --user "$android_user" -r "$host_apk"
"${adb[@]}" install --user "$android_user" -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
capture_device before
keytool -genkeypair -storetype PKCS12 -keystore "$signing_dir/fixture.p12" -alias fixture \
    -storepass narutama-fixture -keypass narutama-fixture -keyalg RSA -keysize 2048 \
    -validity 7 -dname 'CN=Narutama Device Fixture'
"${adb[@]}" shell "run-as $devkit --user $android_user mkdir -p cache/arm64-smoke"
"${adb[@]}" shell -T "run-as $devkit --user $android_user sh -c 'umask 077; cat > cache/arm64-smoke/fixture.p12'" < "$signing_dir/fixture.p12"
app_uid=$("${adb[@]}" shell pm list packages --user "$android_user" -U "$devkit" |
    tr -d '\r' | awk -v package="package:$devkit" '$1 == package { sub(/^uid:/, "", $2); print $2 }')
if [[ ! $app_uid =~ ^[0-9]+$ ]]; then
    echo 'Could not identify the validation app UID.' >&2
    exit 2
fi
(
    echo 'epoch_s,pid,ppid,rss_kib,process'
    while [[ ! -f "$signing_dir/stop-sampling" ]]; do
        sampled_at=$(date +%s)
        "${adb[@]}" shell ps -A -o UID,PID,PPID,RSS,NAME |
            tr -d '\r' |
            awk -v uid="$app_uid" -v at="$sampled_at" '$1 == uid { print at "," $2 "," $3 "," $4 "," $5 }'
        sleep 3
    done
) > "$report/process-samples.csv" &
sampler_pid=$!
"${adb[@]}" shell am instrument --user "$android_user" -w -r \
    -e class id.narutama.devkit.EmbeddedJdkBuildTest -e warmRuns "$warm_runs" -e verifyRelease true \
    "$devkit.test/androidx.test.runner.AndroidJUnitRunner" | tee "$report/instrumentation.txt"
stop_sampler
"${adb[@]}" exec-out run-as "$devkit" --user "$android_user" cat cache/arm64-smoke/timings.csv > "$report/timings.csv"
grep -q '^OK (1 test)' "$report/instrumentation.txt"

for label in java compose; do
    package="$fixture_prefix.${label}fixture"
    apk="$report/$label.apk"
    "${adb[@]}" exec-out run-as "$devkit" --user "$android_user" cat "cache/arm64-smoke/$label.apk" > "$apk"
    "$apksigner" verify "$apk"
    "${adb[@]}" install --user "$android_user" "$apk"
    installed+=("$package")
    "${adb[@]}" shell pm path --user "$android_user" "$package" | tee -a "$report/installed.txt"
    "${adb[@]}" shell am start --user "$android_user" -W -n "$package/.MainActivity" | tee "$report/launch-$label.txt"
    grep -q '^Status: ok' "$report/launch-$label.txt"
done

for extension in apk aab; do
    "${adb[@]}" exec-out run-as "$devkit" --user "$android_user" cat "cache/arm64-smoke/release.$extension" > "$report/release.$extension"
done
"$apksigner" verify --print-certs "$report/release.apk" > "$report/signature-apk.txt"
jarsigner -J-Duser.language=en -verify "$report/release.aab" | tee "$report/signature-aab.txt"
grep -Fxq 'jar verified.' "$report/signature-aab.txt"
"${adb[@]}" uninstall --user "$android_user" "$fixture_prefix.javafixture"
installed=("$fixture_prefix.composefixture")
"${adb[@]}" install --user "$android_user" "$report/release.apk"
installed+=("$fixture_prefix.javafixture")
"${adb[@]}" shell am start --user "$android_user" -W -n "$fixture_prefix.javafixture/.MainActivity" | tee "$report/launch-release.txt"
grep -q '^Status: ok' "$report/launch-release.txt"
