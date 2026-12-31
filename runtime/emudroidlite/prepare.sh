#!/usr/bin/env bash
# Import a prepared EmuDroid Lite WebAssembly bundle into a local debug build.
set -euo pipefail
if [[ $# != 1 || ! -d "$1" ]]; then
    echo "Usage: $0 /path/to/emudroidlite/web/www" >&2
    exit 2
fi
bundle=$(cd "$1" && pwd)
cd "$(dirname "$0")/../.."

python3 - "$bundle" <<'PY'
import json
import sys
from pathlib import Path

bundle = Path(sys.argv[1])
required = ("device.js", "emudroid.wasm", "packs.json", "system.pack", "extra.pack",
            "LICENSE.txt", "NOTICE.txt", "NOTICE-android.txt")
for name in required:
    file = bundle / name
    if not file.is_file() or file.stat().st_size == 0:
        sys.exit(f"Missing or empty EmuDroid Lite asset: {file}")
with (bundle / "emudroid.wasm").open("rb") as wasm:
    if wasm.read(8) != b"\x00asm\x01\x00\x00\x00":
        sys.exit("Invalid WebAssembly header.")

manifest = json.loads((bundle / "packs.json").read_text())
packs = manifest["packs"]
if [pack["file"] for pack in packs] != ["system.pack", "extra.pack"] or manifest["apps"]:
    sys.exit("Prepare a web bundle containing only the system and extra packs.")
for pack in packs:
    if (bundle / pack["file"]).stat().st_size != pack["size"]:
        sys.exit(f"EmuDroid Lite pack size mismatch: {pack['file']}")
PY

output=build/emudroidlite-assets
mkdir -p "$output"
temp=$(mktemp -d build/emudroidlite.XXXXXXXX)
trap 'rm -rf "$temp"' EXIT
mkdir "$temp/emudroidlite"
for name in device.js emudroid.wasm packs.json system.pack extra.pack LICENSE.txt NOTICE.txt NOTICE-android.txt; do
    cp "$bundle/$name" "$temp/emudroidlite/$name"
done
if [[ -d "$output/emudroidlite" ]]; then
    mv "$output/emudroidlite" "$temp/previous"
fi
mv "$temp/emudroidlite" "$output/"
echo "EmuDroid Lite bundle ready in $output/emudroidlite"
