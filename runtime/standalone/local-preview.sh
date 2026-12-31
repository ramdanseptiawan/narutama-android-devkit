#!/usr/bin/env bash
# Build and verify a local developer preview without a device or release key.
set -euo pipefail
cd "$(dirname "$0")/../.."
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
tools="$sdk/build-tools/36.0.0"
if [[ $# != 1 || -z "$sdk" || ! -x "$tools/zipalign" || ! -x "$tools/apksigner" ]]; then
    echo "Set ANDROID_HOME with Build Tools 36.0.0 and pass a local base payload directory." >&2
    exit 2
fi
payload=$1
./gradlew --offline "-PnarutamaEmbeddedPayload=$payload" :app:assembleDebug
keystore="${ANDROID_USER_HOME:-$HOME/.android}/debug.keystore"
[[ -f "$keystore" ]] || { echo "Missing Android debug keystore." >&2; exit 1; }
mkdir -p build/previews
out=$(mktemp -d build/previews/local.XXXXXXXX)
tmp=$(mktemp -d "$out/.staging.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
apk="$tmp/Narutama-debug.apk"
python3 -B runtime/standalone/align_native_apk.py prepare app/build/outputs/apk/debug/app-debug.apk "$tmp/raw.apk"
"$tools/zipalign" -P 16 4 "$tmp/raw.apk" "$tmp/aligned.apk"
"$tools/apksigner" sign --ks "$keystore" --ks-key-alias androiddebugkey --ks-pass pass:android \
    --key-pass pass:android --v4-signing-enabled false --out "$apk" "$tmp/aligned.apk"
"$tools/zipalign" -c -P 16 4 "$apk"
python3 -B runtime/standalone/release_evidence.py "$apk" --build-tools "$tools" --base-preview --output "$out/evidence"
mv "$apk" "$out/"
echo "Verified local debug preview in $out"
